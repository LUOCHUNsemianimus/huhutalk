package com.huhutalk.client.voice;

import com.huhutalk.client.voice.MaidLipSyncManager;
import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceCueTimeline;
import com.huhutalk.network.S2CVoiceCallCuesPacket;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import net.minecraft.client.Minecraft;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * 实时通话中单个女仆音频 piece 的组装、播放与 PLAYED 回执。
 *
 * <p>只持有一个 ≤2 MiB 的当前 piece；STATE 里的 ref 必须与 chunk 完全一致，
 * {@link VoiceChunkAssembler} 负责 hash/块长度校验。播放复用
 * {@link ClipVoiceBackend} 与 {@link VoicePlaybackSession}，自然播放完成才通知
 * {@link Listener#onPlayed(int, int)}；中断/挂断会 reset，晚到的解码结果由状态机关闭。</p>
 */
public final class CallAudioPlayer {

    public static final long CHUNK_TIMEOUT_MILLIS = 15_000L;

    public interface Listener {
        void onPlayed(int turn, int part);

        default void onPlayed(int turn, int part, VoiceExpression.Visual expression) {
            onPlayed(turn, part);
        }

        void onFailure();
    }

    record DeviceClosure(Object room, CallAudioPlayer owner, CompletableFuture<ClipVoiceBackend.Terminal> result) {}
    private static final java.util.List<DeviceClosure> DEVICES = new java.util.ArrayList<>();
    private final Object room;
    private final boolean tracked;
    private CompletableFuture<ClipVoiceBackend.Terminal> terminal;
    private final Listener listener;
    private final VoicePlaybackSession session;
    private VoiceChunkAssembler assembler;
    private VoiceMessageRef ref;
    private String maidId;
    private int turn;
    private int part;
    private VoiceExpression.Visual expression;
    private long chunkDeadlineNanos;
    private boolean activePiece;
    private boolean wasPlaying;
    private boolean playing;
    private byte[] waitingForDevice;
    private S2CVoiceCallCuesPacket.Data cues;
    private VoiceCueTimeline timeline;

    public CallAudioPlayer(Listener listener) {
        this(listener, false, null);
    }

    CallAudioPlayer(Listener listener, boolean tracked, Object room) {
        this.room = room;
        this.tracked = tracked;
        this.listener = listener;
        Executor callbacks = command -> Minecraft.getInstance().execute(command);
        this.session = new VoicePlaybackSession(callbacks);
    }

    /** 收到 SPEAKING STATE 的 ref；同一 turn/part/ref 重复 STATE 不会重开组装/播放。 */
    public boolean beginPiece(String maidId, int turn, int part, VoiceMessageRef ref,
                              long nowNanos) {
        return beginPiece(maidId, turn, part, ref, null, nowNanos);
    }

    /**
     * 同 {@link #beginPiece(String, int, int, VoiceMessageRef, long)}，并把本轮可选的视觉
     * 表情绑定到该实际片段；表情随 reset/播完/失败一起清除。
     */
    public boolean beginPiece(String maidId, int turn, int part, VoiceMessageRef ref,
                              VoiceExpression.Visual expression, long nowNanos) {
        if (ref == null || maidId == null || maidId.isBlank() || turn < 1 || part < 0) {
            return false;
        }
        if (activePiece && this.turn == turn && this.part == part
                && ref.equals(this.ref)) {
            return false;
        }
        reset();
        this.maidId = maidId;
        this.turn = turn;
        this.part = part;
        this.ref = ref;
        this.expression = expression;
        this.assembler = new VoiceChunkAssembler(ref);
        this.chunkDeadlineNanos = nowNanos + TimeUnit.MILLISECONDS.toNanos(CHUNK_TIMEOUT_MILLIS);
        this.activePiece = true;
        return true;
    }

    /**
     * 接收一个音频块。重复块/旧 piece 返回 false；组装完成时开始播放并返回 true。
     * 任何协议/组装错误只结束当前 piece，由通话层发固定错误并挂断。
     */
    public boolean acceptChunk(int turn, int part, VoiceMessageRef ref, int index, int count,
                               byte[] data, long nowNanos) {
        if (!activePiece || this.turn != turn || this.part != part
                || !this.ref.equals(ref) || assembler == null) {
            return false;
        }
        VoiceChunkAssembler.Result result;
        try {
            result = assembler.accept(index, count, ref, data);
        } catch (RuntimeException exception) {
            failPiece();
            return false;
        }
        if (result == VoiceChunkAssembler.Result.COMPLETE) {
            byte[] audio = assembler.audio();
            startPlayback(audio);
            return true;
        }
        return false;
    }

    /** 每客户端 tick：推进播放、发布口型、检测块超时和自然结束。 */
    public void tick(long nowNanos) {
        if (!activePiece) {
            return;
        }
        if (assembler != null && !assembler.isComplete()
                && nowNanos >= chunkDeadlineNanos) {
            failPiece();
            return;
        }
        if (waitingForDevice != null) {
            if (nowNanos >= chunkDeadlineNanos || tracked && playbackMuted) failPiece();
            else if (barrierReady()) startPlayback(waitingForDevice);
            return;
        }
        if (tracked && playbackMuted && terminal == null) {
            failPiece();
            return;
        }
        if (tracked && terminal != null && terminal.isDone()) {
            boolean played = terminal.join() == ClipVoiceBackend.Terminal.PLAYED && !playbackMuted;
            int finishedTurn = turn;
            reset();
            if (played) listener.onPlayed(finishedTurn, 0);
            else listener.onFailure();
            return;
        }
        VoicePlaybackSession.State state = tracked ? session.state() : session.tick();
        if (state == VoicePlaybackSession.State.PLAYING) {
            wasPlaying = true;
            playing = true;
            MaidLipSyncManager.publish(this, maidId, session.levelDbfs(),
                    session.positionMillis(), session.envelope());
            return;
        }
        playing = false;
        MaidLipSyncManager.clear(this);
        if (state == VoicePlaybackSession.State.FAILED) {
            failPiece();
            return;
        }
        if (state == VoicePlaybackSession.State.IDLE && wasPlaying) {
            int playedTurn = turn;
            int playedPart = part;
            VoiceExpression.Visual playedExpression = expression;
            reset();
            listener.onPlayed(playedTurn, playedPart, playedExpression);
        }
    }

    public boolean hasActivePiece() {
        return activePiece;
    }

    public int turn() {
        return turn;
    }

    public int part() {
        return part;
    }

    /** 当前片段绑定的女仆 stableId；无活动片段返回 null。 */
    public String maidId() {
        return activePiece ? maidId : null;
    }

    /** 仅实际本地播放中的活动片段可见的视觉表情；未开始/已播完/已清音返回 null。 */
    public VoiceExpression.Visual currentExpression() {
        return activePiece && playing ? expression : null;
    }

    public void setCues(S2CVoiceCallCuesPacket.Data data) {
        if (cues == null) cues = data;
    }
    public long positionMillis() { return playing ? session.positionMillis() : -1L; }
    public boolean hasCues() { return cues != null; }
    public VoiceCueTimeline timeline() {
        if (timeline == null && cues != null && session.envelope() != null)
            timeline = new VoiceCueTimeline(cues.cues(), cues.textLength(), session.envelope());
        return timeline;
    }

    /** 中断/挂断/新 turn：立即释放音频并撤销口型，不发送 PLAYED。 */
    public void reset() {
        MaidLipSyncManager.clear(this);
        session.reset();
        terminal = null;
        waitingForDevice = null;
        assembler = null;
        ref = null;
        maidId = null;
        turn = 0;
        part = 0;
        expression = null;
        chunkDeadlineNanos = 0L;
        activePiece = false;
        wasPlaying = false;
        playing = false;
        cues = null;
        timeline = null;
    }

    private void failPiece() {
        reset();
        listener.onFailure();
    }

    private volatile boolean playbackMuted;

    boolean isPlaybackMuted() { return playbackMuted; }
    void setPlaybackMuted(boolean muted) {
        playbackMuted = muted;
        if (tracked && muted && activePiece) failPiece();
    }

    private boolean barrierReady() {
        return room == null || barrierReady(DEVICES, room, this, tracked);
    }

    static boolean barrierReady(java.util.List<DeviceClosure> devices, Object room,
                                CallAudioPlayer owner, boolean tracked) {
        devices.removeIf(device -> device.result().isDone()
                && device.result().join() != ClipVoiceBackend.Terminal.UNCONFIRMED);
        return devices.stream().noneMatch(device -> tracked || device.room() != room
                || device.owner() == owner || device.result().isDone());
    }

    private void startPlayback(byte[] audio) {
        assembler = null;
        if (!barrierReady()) {
            waitingForDevice = audio;
            return;
        }
        waitingForDevice = null;
        String key = turn + ":" + part + ":" + ref.contentHash();
        session.toggle(key, ignored -> openBytes(audio));
    }

    private CompletableFuture<VoicePlaybackSession.AudioHandle> openBytes(byte[] audio) {
        CompletableFuture<VoicePlaybackSession.AudioHandle> output = new CompletableFuture<>();
        float gain = ClipVoiceBackend.currentGain();
        try {
            if (room != null) {
                terminal = new CompletableFuture<>();
                DEVICES.add(new DeviceClosure(room, this, terminal));
                ClipVoiceBackend.openObserved(audio, gain, output, this::isPlaybackMuted, terminal, tracked);
            } else {
                ClipVoiceBackend.openAsync(audio, gain, output, this::isPlaybackMuted);
            }
        } catch (RuntimeException exception) {
            output.completeExceptionally(exception);
        }
        return output;
    }
}
