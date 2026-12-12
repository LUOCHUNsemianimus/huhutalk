package com.huhutalk.client.voice;

import com.huhutalk.common.voice.VoiceDeviceSlots;
import com.huhutalk.core.voice.VoiceAudioInfo;
import net.minecraft.client.Minecraft;

import javax.sound.sampled.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Client-side push-to-talk capture. Call start, finish and cancel on the client thread.
 * Listener callbacks run on the client thread; cancel invalidates even queued callbacks. */
public final class PlayerVoiceRecorder {
    static final AudioFormat FORMAT = new AudioFormat(16_000f, 16, 1, true, false);
    static final int MAX_PCM_BYTES = 19 * 32_000;
    private static final ThreadPoolExecutor WORKER = executor("huhutalk-player-mic", 1);
    private static final ThreadPoolExecutor CLOSER = executor("huhutalk-player-mic-close", 4);
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "huhutalk-player-mic-timer"); t.setDaemon(true); return t;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }

    public enum Failure { BUSY, NO_DEVICE, NO_SAMPLES, DEVICE_ERROR, CALL_ACTIVE }
    public interface Listener {
        void onAudio(byte[] wav);
        void onFailure(Failure failure);
    }
    interface LineProvider { TargetDataLine open() throws LineUnavailableException; }
    private final LineProvider provider;
    private final java.util.function.Consumer<Runnable> dispatch;
    private Job current;

    public PlayerVoiceRecorder() { this(() -> AudioSystem.getTargetDataLine(FORMAT), task -> Minecraft.getInstance().execute(task)); }
    PlayerVoiceRecorder(LineProvider provider, java.util.function.Consumer<Runnable> dispatch) { this.provider = provider; this.dispatch = dispatch; }

    /** Returns false if this recorder is busy, a call is active, or the worker is saturated. */
    public synchronized boolean start(Listener listener) {
        if (listener == null || current != null || VoiceAudioFocus.isCallActive()) return false;
        Job job = new Job(listener);
        current = job;
        try {
            job.watch = TIMER.scheduleAtFixedRate(() -> watch(job), 100, 100, TimeUnit.MILLISECONDS);
            WORKER.execute(() -> record(job));
            return true;
        } catch (RejectedExecutionException e) {
            cancelWatch(job);
            current = null;
            return false;
        }
    }

    /** Finish asynchronously. If no samples were captured, reports NO_SAMPLES. */
    public void finish() { Job job; synchronized (this) { job = current; } if (job != null) stop(job); }

    /** For page close or world change. No callback is delivered for the cancelled session. */
    public void cancel() {
        Job job;
        synchronized (this) { job = current; current = null; if (job != null) job.done = true; }
        if (job != null) { cancelWatch(job); release(job); }
    }

    private void watch(Job job) {
        if (VoiceAudioFocus.isCallActive()) { complete(job, null, Failure.CALL_ACTIVE); return; }
        if (System.nanoTime() >= job.deadline) stop(job);
        if (job.stopping && System.nanoTime() >= job.stopDeadline) complete(job, null, Failure.DEVICE_ERROR);
    }

    private void stop(Job job) {
        synchronized (this) {
            if (current != job || job.done || job.stopping) return;
            job.stopping = true;
            job.stopDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        }
        release(job);
    }

    private void record(Job job) {
        VoiceDeviceSlots.Lease lease = null;
        TargetDataLine line = null;
        try {
            synchronized (this) { if (current != job || job.done || job.stopping) { complete(job, null, Failure.NO_SAMPLES); return; } }
            lease = VoiceDeviceSlots.tryAcquire();
            if (lease == null) { complete(job, null, Failure.BUSY); return; }
            line = provider.open();
            line.open(FORMAT);
            synchronized (this) { if (current != job || job.done || job.stopping || VoiceAudioFocus.isCallActive()) { complete(job, null, VoiceAudioFocus.isCallActive() ? Failure.CALL_ACTIVE : Failure.NO_SAMPLES); return; } }
            line.start();
            synchronized (this) {
                if (current != job || job.done || job.stopping || VoiceAudioFocus.isCallActive()) {
                    complete(job, null, VoiceAudioFocus.isCallActive() ? Failure.CALL_ACTIVE : Failure.NO_SAMPLES);
                    return;
                }
                job.handle = new Handle(line, lease);
                line = null; lease = null;
            }
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            byte[] buffer = new byte[3200];
            while (!job.stopping && !job.done && pcm.size() < MAX_PCM_BYTES) {
                Handle handle = job.handle;
                if (handle == null) break;
                int n;
                try { n = handle.line.read(buffer, 0, Math.min(buffer.length, MAX_PCM_BYTES - pcm.size())); }
                catch (RuntimeException e) { if (job.stopping || job.done) break; throw e; }
                if (n > 0) pcm.write(buffer, 0, n);
                else if (!job.stopping && !job.done) throw new IllegalStateException("microphone read returned no data");
            }
            byte[] samples = pcm.toByteArray();
            if (samples.length == 0) complete(job, null, Failure.NO_SAMPLES);
            else complete(job, wav(samples), null);
        } catch (LineUnavailableException | IllegalArgumentException e) {
            complete(job, null, Failure.NO_DEVICE);
        } catch (Exception e) {
            if (job.stopping) complete(job, null, Failure.NO_SAMPLES);
            else complete(job, null, Failure.DEVICE_ERROR);
        } finally {
            if (line != null) closeAsync(new Handle(line, lease));
            else if (lease != null) lease.close();
            release(job);
        }
    }

    static byte[] wav(byte[] pcm) throws IOException {
        if (pcm.length == 0 || pcm.length > MAX_PCM_BYTES || (pcm.length & 1) != 0)
            throw new IllegalArgumentException("invalid PCM length");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (AudioInputStream input = new AudioInputStream(new ByteArrayInputStream(pcm), FORMAT, pcm.length / 2)) {
            AudioSystem.write(input, AudioFileFormat.Type.WAVE, out);
        }
        byte[] wav = out.toByteArray();
        VoiceAudioInfo.parseWav(wav);
        return wav;
    }

    private void complete(Job job, byte[] wav, Failure failure) {
        synchronized (this) {
            if (current != job || job.done) return;
            job.done = true;
        }
        cancelWatch(job);
        release(job);
        dispatch.accept(() -> {
            synchronized (PlayerVoiceRecorder.this) {
                if (current != job) return;
                current = null;
                if (VoiceAudioFocus.isCallActive()) { job.listener.onFailure(Failure.CALL_ACTIVE); return; }
                if (failure != null) job.listener.onFailure(failure); else job.listener.onAudio(wav);
            }
        });
    }

    private void release(Job job) {
        Handle handle;
        synchronized (this) { handle = job.handle; job.handle = null; }
        if (handle != null) closeAsync(handle);
    }
    private static void cancelWatch(Job job) { ScheduledFuture<?> watch = job.watch; if (watch != null) watch.cancel(false); }
    private static void closeAsync(Handle handle) {
        try { CLOSER.execute(handle::close); }
        catch (RejectedExecutionException e) { System.err.println("[HuhuTalk] player microphone close rejected; slot retained"); }
    }
    private static ThreadPoolExecutor executor(String name, int queue) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queue), r -> {
            Thread t = new Thread(r, name); t.setDaemon(true); return t;
        }, new ThreadPoolExecutor.AbortPolicy());
    }
    static final class Handle {
        final TargetDataLine line; final VoiceDeviceSlots.Lease lease; final AtomicBoolean closed = new AtomicBoolean();
        Handle(TargetDataLine line, VoiceDeviceSlots.Lease lease) { this.line = line; this.lease = lease; }
        void close() {
            if (!closed.compareAndSet(false, true)) return;
            try { line.stop(); } catch (RuntimeException e) { System.err.println("[HuhuTalk] player microphone stop failed: " + e); }
            try { line.close(); } catch (RuntimeException e) { System.err.println("[HuhuTalk] player microphone close failed: " + e); }
            try { if (!line.isOpen()) lease.close(); else System.err.println("[HuhuTalk] player microphone still open; slot retained"); }
            catch (RuntimeException e) { System.err.println("[HuhuTalk] player microphone state unavailable; slot retained: " + e); }
        }
    }
    private static final class Job {
        final Listener listener; final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(19);
        volatile boolean stopping, done; volatile long stopDeadline; volatile Handle handle; volatile ScheduledFuture<?> watch;
        Job(Listener listener) { this.listener = listener; }
    }
}
