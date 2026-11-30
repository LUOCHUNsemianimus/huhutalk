package com.huhutalk.client.voice;

import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import com.huhutalk.network.S2CPlayerCallMediaPacket;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Client-thread transport; only JPEG publication and generation access may run off-thread. */
public final class PlayerCallMediaClient {
    private static final PlayerCallPcmDevice DEVICE = new PlayerCallPcmDevice();
    private static final long PARTIAL_TIMEOUT = TimeUnit.SECONDS.toNanos(2);
    private static UUID call, peer;
    private static PlayerCallState.Kind kind;
    private static long generation, audioOut, videoOut, audioIn = -1, videoIn = -1, partialAt;
    private static int nextFragment, fragmentCount;
    private static ByteArrayOutputStream partial;
    private static byte[] published, received;
    private static boolean muted, playbackMuted;
    private PlayerCallMediaClient() {}

    public static boolean available() {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        return mc.player != null && connection != null && PlayerCallClient.available()
                && NetworkRegistry.hasChannel(connection, C2SPlayerCallMediaPacket.TYPE.id())
                && NetworkRegistry.hasChannel(connection, S2CPlayerCallMediaPacket.TYPE.id());
    }
    /** Opaque session generation to capture before starting asynchronous image work. */
    public static synchronized long generation() { return generation; }
    public static synchronized boolean publishJpeg(long token, byte[] jpeg) {
        if (token != generation || call == null || kind != PlayerCallState.Kind.VIDEO || jpeg == null
                || jpeg.length < 4 || jpeg.length > PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES
                || (jpeg[0] & 255) != 255 || (jpeg[1] & 255) != 216
                || (jpeg[jpeg.length - 2] & 255) != 255 || (jpeg[jpeg.length - 1] & 255) != 217) return false;
        published = jpeg.clone(); return true;
    }
    /** Returns and consumes the latest complete JPEG for this generation. */
    public static synchronized byte[] pollJpeg(long token) {
        if (token != generation || call == null) return null;
        byte[] result = received; received = null; return result;
    }
    public static synchronized void setMuted(boolean value) { muted = value; DEVICE.setMuted(value); }
    public static synchronized boolean isMuted() { return muted; }
    public static synchronized boolean isPlaybackMuted() { return playbackMuted; }
    public static synchronized void togglePlaybackMute() {
        if (call == null || kind != PlayerCallState.Kind.VIDEO) return;
        playbackMuted = !playbackMuted;
        DEVICE.setPlaybackMuted(playbackMuted);
    }
    public static PlayerCallPcmDevice.Failure failure(PlayerCallPcmDevice.Direction direction) { return DEVICE.failure(direction); }
    public static synchronized void reset() {
        generation++; call = null; peer = null; kind = null;
        DEVICE.stop(); published = null; received = null; partial = null;
        playbackMuted = false;
        DEVICE.setPlaybackMuted(false);
        audioOut = videoOut = 0; audioIn = videoIn = -1; nextFragment = fragmentCount = 0;
    }
    /** Reconcile immediately on signaling changes and periodically on channel changes. */
    public static synchronized void reconcile() {
        var state = PlayerCallClient.snapshot();
        var mc = Minecraft.getInstance();
        if (!available() || state == null || state.phase() != PlayerCallState.Phase.CONNECTED
                || !state.contains(new com.huhutalk.common.contact.PlayerIdentity(mc.player.getUUID()))) {
            if (call != null) reset();
            return;
        }
        UUID other = state.caller().uuid().equals(mc.player.getUUID()) ? state.recipient().uuid() : state.caller().uuid();
        if (state.callId().equals(call) && other.equals(peer) && kind == state.kind()) return;
        reset(); call = state.callId(); peer = other; kind = state.kind(); DEVICE.start();
    }
    public static synchronized void tick() {
        reconcile();
        if (call == null) return;
        if (partial != null && System.nanoTime() - partialAt >= PARTIAL_TIMEOUT) partial = null;
        byte[] pcm;
        while ((pcm = DEVICE.pollCapturedFrame()) != null) {
            if (muted) pcm = new byte[PlayerCallMediaFrame.AUDIO_FRAME_BYTES];
            send(new PlayerCallMediaFrame(call, peer, PlayerCallMediaFrame.Kind.AUDIO, audioOut++, 0, 1, pcm));
        }
        byte[] jpeg = published; published = null;
        if (jpeg != null && kind == PlayerCallState.Kind.VIDEO) {
            int size = PlayerCallMediaFrame.MAX_VIDEO_FRAGMENT_BYTES;
            int count = (jpeg.length + size - 1) / size;
            long sequence = videoOut++;
            for (int i = 0; i < count; i++)
                send(new PlayerCallMediaFrame(call, peer, PlayerCallMediaFrame.Kind.VIDEO, sequence, i, count,
                        Arrays.copyOfRange(jpeg, i * size, Math.min(jpeg.length, (i + 1) * size))));
        }
    }
    private static void send(PlayerCallMediaFrame frame) { PacketDistributor.sendToServer(new C2SPlayerCallMediaPacket(frame)); }
    public static synchronized void receive(S2CPlayerCallMediaPacket packet) {
        reconcile();
        PlayerCallMediaFrame f = packet.frame();
        if (call == null || !call.equals(f.callId()) || !peer.equals(f.peer())) return;
        if (f.kind() == PlayerCallMediaFrame.Kind.AUDIO) {
            if (f.sequence() > audioIn) { audioIn = f.sequence(); DEVICE.play(f.data()); }
            return;
        }
        if (kind != PlayerCallState.Kind.VIDEO) return;
        long now = System.nanoTime();
        if (partial != null && now - partialAt >= PARTIAL_TIMEOUT) partial = null;
        if (f.sequence() > videoIn && f.fragmentIndex() == 0) {
            // The last complete frame remains usable while its replacement is still arriving.
            videoIn = f.sequence(); partial = new ByteArrayOutputStream(); partialAt = now;
            nextFragment = 0; fragmentCount = f.fragmentCount();
        }
        if (partial == null || f.sequence() != videoIn || f.fragmentIndex() != nextFragment
                || f.fragmentCount() != fragmentCount) return;
        partial.writeBytes(f.data()); nextFragment++;
        if (nextFragment == fragmentCount) { received = partial.toByteArray(); partial = null; }
    }
}
