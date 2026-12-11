package com.huhutalk.client.voice;

import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.common.voice.VoiceDeviceSlots;

import javax.sound.sampled.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Independent PCM devices. Start, poll and stop on the owning client thread.
 * stop() invalidates both queues and failures; each start creates a new session. */
public final class PlayerCallPcmDevice {
    public static final int FRAME_BYTES = PlayerCallMediaFrame.AUDIO_FRAME_BYTES;
    private static final AudioFormat FORMAT = PlayerVoiceRecorder.FORMAT;
    private static final int QUEUE_FRAMES = 10;
    private static final ThreadPoolExecutor INPUT = executor("huhutalk-pcm-input", 1, 1);
    private static final ThreadPoolExecutor OUTPUT = executor("huhutalk-pcm-output", 1, 1);
    private static final ThreadPoolExecutor CLOSER = executor("huhutalk-pcm-close", 2, 4);

    public enum Direction { INPUT, OUTPUT }
    public enum Failure { BUSY, NO_DEVICE, DEVICE_ERROR }
    interface Provider {
        TargetDataLine input() throws LineUnavailableException;
        SourceDataLine output() throws LineUnavailableException;
    }
    private final Provider provider;
    private final Supplier<VoiceDeviceSlots.Lease> acquireSlot;
    private volatile Session session;
    private volatile boolean muted, playbackMuted;

    public PlayerCallPcmDevice() {
        this(false);
    }

    PlayerCallPcmDevice(boolean useConfiguredMicrophone) {
        this(new Provider() {
            public TargetDataLine input() throws LineUnavailableException {
                if (useConfiguredMicrophone && com.huhutalk.integration.maid.MaidModPresence.isLoaded()) {
                    var line = CallSpeechInput.configuredMicrophone();
                    if (line == null) throw new LineUnavailableException();
                    return line;
                }
                return AudioSystem.getTargetDataLine(FORMAT);
            }
            public SourceDataLine output() throws LineUnavailableException { return AudioSystem.getSourceDataLine(FORMAT); }
        });
    }
    PlayerCallPcmDevice(Provider provider) {
        this(provider, VoiceDeviceSlots::tryAcquire);
    }

    PlayerCallPcmDevice(Provider provider, Supplier<VoiceDeviceSlots.Lease> acquireSlot) {
        this.provider = provider;
        this.acquireSlot = acquireSlot;
    }

    /** Starts both directions asynchronously; failure of either does not stop the other. */
    public synchronized boolean start() {
        if (session != null) return false;
        Session next = new Session();
        session = next;
        submit(INPUT, next, Direction.INPUT, () -> capture(next));
        submit(OUTPUT, next, Direction.OUTPUT, () -> playback(next));
        return true;
    }
    /** Returns the oldest captured frame, or null immediately when none is available. */
    public synchronized byte[] pollCapturedFrame() {
        Session s = session;
        if (s == null) return null;
        synchronized (s) { return s.captured.poll(); }
    }
    /** Returns the current session's failure for the given direction, or null. */
    public synchronized Failure failure(Direction direction) {
        if (direction == null || session == null) return null;
        synchronized (session) {
            return direction == Direction.INPUT ? session.inputFailure : session.outputFailure;
        }
    }
    /** Mute sends zero-filled frames while keeping capture timing. */
    public void setMuted(boolean muted) { this.muted = muted; }
    void setPlaybackMuted(boolean muted) { playbackMuted = muted; }
    /** Enqueue one frame without blocking; when full, discard the oldest frame. */
    public boolean play(byte[] pcm) {
        if (pcm == null || pcm.length != FRAME_BYTES) return false;
        Session s = session;
        if (s == null) return false;
        synchronized (s) {
            if (!s.active || s.outputFailure != null) return false;
            byte[] copy = pcm.clone();
            if (!s.playback.offer(copy)) { s.playback.poll(); s.playback.offer(copy); }
            return true;
        }
    }
    public synchronized void stop() {
        Session s = session;
        session = null;
        if (s == null) return;
        Handle input, output;
        synchronized (s) {
            s.active = false;
            s.playback.clear();
            s.captured.clear();
            input = s.input; s.input = null;
            output = s.output; s.output = null;
        }
        closeAsync(input); closeAsync(output);
    }
    private void submit(ThreadPoolExecutor worker, Session s, Direction direction, Runnable task) {
        try { worker.execute(task); }
        catch (RejectedExecutionException e) { fail(s, direction, Failure.BUSY); }
    }
    private void capture(Session s) {
        Handle h = open(s, Direction.INPUT);
        if (h == null) return;
        try {
            TargetDataLine line = (TargetDataLine) h.line;
            byte[] frame = new byte[FRAME_BYTES];
            int offset = 0;
            while (s.active) {
                int n = line.read(frame, offset, FRAME_BYTES - offset);
                if (n <= 0) throw new IllegalStateException("microphone read returned no data");
                offset += n;
                if (offset == FRAME_BYTES) {
                    synchronized (s) {
                        if (s.active) {
                            byte[] copy = muted ? new byte[FRAME_BYTES] : frame.clone();
                            if (!s.captured.offer(copy)) { s.captured.poll(); s.captured.offer(copy); }
                        }
                    }
                    offset = 0;
                }
            }
        } catch (RuntimeException e) { fail(s, Direction.INPUT, Failure.DEVICE_ERROR); }
        finally { release(s, Direction.INPUT, h); }
    }
    private void playback(Session s) {
        Handle h = open(s, Direction.OUTPUT);
        if (h == null) return;
        try {
            SourceDataLine line = (SourceDataLine) h.line;
            byte[] silence = new byte[FRAME_BYTES];
            boolean wasMuted = false;
            while (s.active) {
                byte[] frame = s.playback.poll(20, TimeUnit.MILLISECONDS);
                if (!s.active) break;
                boolean mutedNow = playbackMuted;
                if (mutedNow != wasMuted) {
                    line.flush();
                    wasMuted = mutedNow;
                }
                if (frame == null) continue;
                int offset = 0;
                while (s.active && offset < frame.length) {
                    int n = line.write(playbackMuted ? silence : frame, offset, frame.length - offset);
                    if (n <= 0) throw new IllegalStateException("speaker write returned no data");
                    offset += n;
                }
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); fail(s, Direction.OUTPUT, Failure.DEVICE_ERROR); }
        catch (RuntimeException e) { fail(s, Direction.OUTPUT, Failure.DEVICE_ERROR); }
        finally { release(s, Direction.OUTPUT, h); }
    }
    private Handle open(Session s, Direction direction) {
        VoiceDeviceSlots.Lease lease = acquireSlot.get();
        if (lease == null) { fail(s, direction, Failure.BUSY); return null; }
        DataLine line = null;
        try {
            if (!s.active) return null;
            line = direction == Direction.INPUT ? provider.input() : provider.output();
            if (line instanceof TargetDataLine input) input.open(FORMAT);
            else ((SourceDataLine) line).open(FORMAT);
            line.start();
            Handle h = new Handle(line, lease);
            synchronized (s) {
                if (!s.active) return null;
                if (direction == Direction.INPUT) s.input = h; else s.output = h;
                line = null; lease = null;
            }
            return h;
        } catch (LineUnavailableException | IllegalArgumentException e) {
            fail(s, direction, Failure.NO_DEVICE); return null;
        } catch (RuntimeException e) {
            fail(s, direction, Failure.DEVICE_ERROR); return null;
        } finally {
            if (line != null) closeAsync(new Handle(line, lease));
            else if (lease != null) lease.close();
        }
    }
    private void fail(Session s, Direction direction, Failure failure) {
        synchronized (s) {
            if (!s.active) return;
            if (direction == Direction.INPUT) s.inputFailure = failure;
            else { s.outputFailure = failure; s.playback.clear(); }
        }
    }
    private void release(Session s, Direction direction, Handle h) {
        synchronized (s) {
            if (direction == Direction.INPUT && s.input == h) s.input = null;
            if (direction == Direction.OUTPUT && s.output == h) s.output = null;
        }
        closeAsync(h);
    }
    private static void closeAsync(Handle h) {
        if (h == null || !h.closing.compareAndSet(false, true)) return;
        try { CLOSER.execute(h::close); }
        catch (RejectedExecutionException e) { System.err.println("[HuhuTalk] PCM close rejected; slot retained"); }
    }
    private static ThreadPoolExecutor executor(String name, int threads, int queue) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queue), r -> {
            Thread t = new Thread(r, name); t.setDaemon(true); return t;
        }, new ThreadPoolExecutor.AbortPolicy());
    }
    private static final class Session {
        final ArrayBlockingQueue<byte[]> captured = new ArrayBlockingQueue<>(QUEUE_FRAMES);
        final ArrayBlockingQueue<byte[]> playback = new ArrayBlockingQueue<>(QUEUE_FRAMES);
        volatile boolean active = true;
        Failure inputFailure, outputFailure;
        Handle input, output;
    }
    private static final class Handle {
        final DataLine line; final VoiceDeviceSlots.Lease lease;
        final AtomicBoolean closing = new AtomicBoolean();
        Handle(DataLine line, VoiceDeviceSlots.Lease lease) { this.line = line; this.lease = lease; }
        void close() {
            try { line.stop(); } catch (RuntimeException e) { System.err.println("[HuhuTalk] PCM stop failed: " + e); }
            try { line.flush(); } catch (RuntimeException e) { System.err.println("[HuhuTalk] PCM flush failed: " + e); }
            try { line.close(); } catch (RuntimeException e) { System.err.println("[HuhuTalk] PCM close failed: " + e); }
            try {
                if (!line.isOpen()) lease.close();
                else System.err.println("[HuhuTalk] PCM device still open; slot retained");
            } catch (RuntimeException e) { System.err.println("[HuhuTalk] PCM state unavailable; slot retained: " + e); }
        }
    }
}
