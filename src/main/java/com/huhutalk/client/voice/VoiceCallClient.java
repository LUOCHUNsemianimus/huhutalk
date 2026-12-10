package com.huhutalk.client.voice;

import com.huhutalk.HuhuTalk;
import com.huhutalk.client.render.MaidCallExpression;
import com.huhutalk.network.S2CVoiceCallCuesPacket;
import com.huhutalk.common.voice.VoiceCallCanceledDials;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.network.C2SVideoCameraModePacket;
import com.huhutalk.network.S2CVideoCameraAnglesPacket;
import com.huhutalk.network.S2CMaidVideoCameraFacingPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import com.huhutalk.common.voice.VoiceCallClientState;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.network.C2SVoiceCallPacket;
import com.huhutalk.phone.voice.VoiceInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 独立于手机页面的单连接实时语音通话客户端。
 *
 * <p>通话由 {@link #dial(String, String)} 明确发起，服务端 STATE 才代表接通；页面收起/
 * 切页/普通 Screen 不会结束通话。协议只使用 03 的 C2S/S2C 语义：客户端维护 nonce、
 * callId、turn/part，服务端 phase 是唯一轮次事实；本地 RECOGNIZING 仅作 substatus。</p>
 *
 * <p>麦克风由 {@link CallSpeechInput} 管理，播放/口型由 {@link CallAudioPlayer} 管理，
 * 普通手机语音由 {@link VoiceAudioFocus} 让路。所有状态在主线程读写，迟到包用
 * connection epoch + nonce/callId/maid + turn/part 丢弃。</p>
 */
public final class VoiceCallClient {

    public enum Substatus {
        IDLE,
        DIALING,
        LISTENING,
        RECOGNIZING,
        WAITING_STATE,
        THINKING,
        SYNTHESIZING,
        SPEAKING,
        ENDED
    }

    /** 下一张 UI 卡可直接消费的不可变快照。 */
    public record Snapshot(boolean active, String maidId, String displayName,
                           VoiceCallClientState.Status status, VoiceCallState.Phase phase,
                           Substatus substatus, boolean muted, long elapsedMillis,
                           String statusKey, String errorKey, List<String> transcripts) {
        public Snapshot {
            transcripts = List.copyOf(transcripts);
        }
    }

    public static final long DIAL_TIMEOUT_MILLIS = 10_000L;
    public static final long HEARTBEAT_MILLIS = 5_000L;
    public static final long SERVER_SILENCE_TIMEOUT_MILLIS = 20_000L;
    public static final long TIMEOUT_STATE_WAIT_MILLIS = 2_000L;
    public static final int MAX_TRANSCRIPTS = 20;

    private static final VoiceCallClientState STATE = new VoiceCallClientState();
    /** 拨号取消/超时的 nonce 短时缓存；只用于清理服务端晚到的 accepted。 */
    private static final VoiceCallCanceledDials CANCELED_DIALS = new VoiceCallCanceledDials();
    private static final CallSpeechInput SPEECH = new CallSpeechInput();
    private static boolean manualPressUsed;
    private static boolean microphoneManual;

    public static int microphoneLevel() { return SPEECH.microphoneLevel(); }

    private static boolean speechKeyHeld() {
        return Minecraft.getInstance().screen == null && com.huhutalk.event.ClientModEvents.QUICK_VOICE.isDown();
    }
    private static final List<String> TRANSCRIPTS = new ArrayList<>();
    private static final CallAudioPlayer AUDIO = new CallAudioPlayer(new CallAudioPlayer.Listener() {
        @Override
        public void onPlayed(int turn, int part) {
            onPiecePlayed(turn, part, null);
        }

        @Override
        public void onPlayed(int turn, int part, VoiceExpression.Visual expression) {
            onPiecePlayed(turn, part, expression);
        }

        @Override
        public void onFailure() {
            finish("message.huhutalk.voice_call.audio_failed", true);
        }
    });

    private static UUID cameraCallId;
    private static int cameraRevision;
    private static VideoCallPage cameraPage;
    private static boolean cameraSynced;
    private static VideoCameraAngles cameraAngles = VideoCameraAngles.ZERO;
    private static boolean maidRearCamera;

    private static VideoCallPage visibleCameraPage() {
        if (STATE.status() != VoiceCallClientState.Status.ACTIVE || STATE.callId() == null
                || !PhoneOverlay.isVisible() || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page)
                || page.isVoiceCall() || !Objects.equals(page.callMaidId(), STATE.maidId())) return null;
        return page;
    }

    private static void updateVideoCamera() {
        UUID callId = STATE.callId() == null ? null : UUID.fromString(STATE.callId());
        if (!Objects.equals(cameraCallId, callId)) {
            cameraCallId = callId;
            cameraRevision = 0;
            cameraPage = null;
            cameraSynced = false;
            cameraAngles = VideoCameraAngles.ZERO;
            maidRearCamera = false;
        }
        VideoCallPage page = visibleCameraPage();
        if (page != cameraPage) {
            cameraPage = page;
            cameraAngles = VideoCameraAngles.ZERO;
            maidRearCamera = false;
            cameraSynced = false;
            if (callId != null && cameraRevision < Integer.MAX_VALUE) cameraRevision++;
        }
        var connection = Minecraft.getInstance().getConnection();
        if (callId != null && cameraRevision > 0 && !cameraSynced && connection != null
                && NetworkRegistry.hasChannel(connection, C2SVideoCameraModePacket.TYPE.id())) {
            PacketDistributor.sendToServer(new C2SVideoCameraModePacket(callId, cameraRevision, page != null));
            cameraSynced = true;
        }
    }

    public static synchronized void onVideoCameraAngles(S2CVideoCameraAnglesPacket packet) {
        if (cameraSynced && cameraPage != null && cameraPage == visibleCameraPage()
                && packet.callId().equals(cameraCallId) && packet.callId().toString().equals(STATE.callId())
                && packet.revision() == cameraRevision) cameraAngles = packet.angles();
    }

    public static synchronized VideoCameraAngles videoCameraAngles(String maidStableId) {
        return cameraSynced && cameraPage != null && cameraPage == visibleCameraPage()
                && Objects.equals(maidStableId, STATE.maidId()) ? cameraAngles : VideoCameraAngles.ZERO;
    }

    public static synchronized void onMaidVideoCameraFacing(S2CMaidVideoCameraFacingPacket packet) {
        if (cameraSynced && cameraPage != null && cameraPage == visibleCameraPage()
                && packet.callId().equals(cameraCallId) && packet.callId().toString().equals(STATE.callId())
                && packet.revision() == cameraRevision) maidRearCamera = packet.rear();
    }

    public static synchronized boolean maidRearCamera() {
        return cameraSynced && cameraPage != null && cameraPage == visibleCameraPage() && maidRearCamera;
    }

    private static void clearVideoCamera() {
        cameraPage = null;
        cameraSynced = false;
        cameraAngles = VideoCameraAngles.ZERO;
        maidRearCamera = false;
    }

    private static long connectionEpoch;
    private static long pausedShiftNanos;
    private static long lastTickNanos;
    private static long dialSentAtNanos;
    private static long acceptedAtNanos;

    public record OutgoingDial(CallEndSnapshot.Session session, long sentAtNanos, long acceptedAtNanos) {}

    public static synchronized OutgoingDial outgoingDial(String maidId) {
        var session = endSession(maidId);
        return session == null || dialSentAtNanos == 0L ? null
                : new OutgoingDial(session, dialSentAtNanos, acceptedAtNanos);
    }
    private static long endedAtNanos;
    private static CallEndSnapshot lastEnd;

    public static synchronized CallEndSnapshot lastEnd() { return lastEnd; }

    public static synchronized CallEndSnapshot.Session endSession(String maid) {
        if (!isActive() || !maid.equals(STATE.maidId())) return null;
        return CallEndSnapshot.Session.maid(maid, STATE.nonce(), STATE.epoch());
    }
    private static long dialDeadlineNanos;
    private static long lastServerPacketNanos;
    private static long lastHeartbeatNanos;
    private static long timeoutWaitDeadlineNanos;
    private static long retryAtNanos;
    private static String displayName;
    private static String errorKey;
    private static Substatus substatus = Substatus.IDLE;
    private static boolean muted;
    private static boolean waitingForState;
    private static boolean paused;
    private static int recognitionFailures;

    private VoiceCallClient() {
    }

    /** 明确由用户操作发起；旧 VoiceInput/麦克风忙碌或 STT 不支持时拒绝。 */
    public static synchronized boolean dial(String maidId, String displayName) {
        String nonce = UUID.randomUUID().toString();
        if (!beginCall(maidId, displayName, nonce)) return false;
        if (send(VoiceCallProtocol.Request.dial(nonce, maidId))) {
            dialSentAtNanos = System.nanoTime();
        }
        return true;
    }

    static synchronized boolean prepareInvitation(UUID invitationId, String maidId, String displayName) {
        return beginCall(maidId, displayName, invitationId.toString());
    }

    static synchronized boolean completeInvitation(UUID invitationId) {
        if (!invitationId.toString().equals(STATE.nonce())) return false;
        if (STATE.status() == VoiceCallClientState.Status.ACTIVE) return true;
        if (STATE.status() == VoiceCallClientState.Status.DIALING) {
            finish("message.huhutalk.voice_call.dial_timeout", false);
        }
        return false;
    }

    private static boolean beginCall(String maidId, String displayName, String nonce) {
        if (isActive()) {
            setError("message.huhutalk.voice_call.busy");
            return false;
        }
        if (maidId == null || maidId.isBlank()) {
            setError("message.huhutalk.voice_call.maid_offline");
            return false;
        }
        if (VoiceInput.isBusy()) {
            setError("message.huhutalk.voice_call.voice_input_busy");
            return false;
        }
        if (!VoiceInput.supportsOriginalAudio()) {
            setError("message.huhutalk.voice_call.stt_unavailable");
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null || minecraft.getConnection() == null) {
            setError("message.huhutalk.voice_call.no_world");
            return false;
        }

        SPEECH.cancel();
        AUDIO.reset();
        stagedCues = null;
        cueRef = null;
        AUDIO.setPlaybackMuted(false);
        // 新通话不复用上一次通话已消费的动作 cue 身份。
        MaidCallExpression.resetGestureState();
        VoiceAudioFocus.release();
        clearVideoCamera();
        STATE.reset();
        dialSentAtNanos = 0L;
        TRANSCRIPTS.clear();
        errorKey = null;
        muted = false;
        waitingForState = false;
        paused = false;
        recognitionFailures = 0;
        // 修正参数遮蔽：写入会话快照字段；实体的 stableId 只用于路由，不能当显示名。
        String requestedName = displayName == null ? "" : displayName.strip();
        VoiceCallClient.displayName = requestedName.equals(maidId) ? "" : requestedName;
        acceptedAtNanos = 0L;
        endedAtNanos = 0L;
        timeoutWaitDeadlineNanos = 0L;
        retryAtNanos = 0L;
        lastEnd = null;
        if (!STATE.begin(connectionEpoch, nonce, maidId)) {
            setError("message.huhutalk.voice_call.internal");
            return false;
        }
        // DIALING 也占用录音/音频焦点：等待接通的整段时间普通 VoiceInput 都不能插入，
        // 否则接通后会出现两路录音。失败/超时走 finish，统一 release。
        VoiceAudioFocus.acquire();
        substatus = Substatus.DIALING;
        long now = effectiveNow();
        dialDeadlineNanos = now + millis(DIAL_TIMEOUT_MILLIS);
        lastServerPacketNanos = now;
        lastHeartbeatNanos = now;
        return true;
    }

    public static synchronized boolean isActive() {
        return STATE.status() != VoiceCallClientState.Status.IDLE;
    }

    public static synchronized String maidId() {
        return STATE.maidId();
    }

    public static synchronized String connectedCallId() {
        return STATE.status() == VoiceCallClientState.Status.ACTIVE ? STATE.callId() : null;
    }

    public static synchronized String displayName() {
        return displayName == null ? "" : displayName;
    }

    public static synchronized VoiceCallClientState.Status status() {
        return STATE.status();
    }

    public static synchronized VoiceCallState.Phase phase() {
        return STATE.phase();
    }

    public static synchronized Substatus substatus() {
        return substatus;
    }

    public static synchronized boolean muted() {
        return muted;
    }

    /**
     * 渲染器可读的当前可见视觉表情：必须同时满足通话已校验、SPEAKING、当前女仆及
     * 当前 turn/part 与本地实际播放片段一致。无片段/已播完/清音/挂断/错误/断线立即为
     * null，迟到旧包不会复活。
     */
    public static synchronized VoiceExpression.Visual currentExpression() {
        if (!isPlayingState()) {
            return null;
        }
        if (AUDIO.hasCues()) {
            var timeline = AUDIO.timeline();
            long position = AUDIO.positionMillis();
            if (timeline != null && position >= 0) for (var cue : timeline.cues())
                if (!cue.action().isGesture() && position >= cue.startMillis() && position < cue.endMillis()) return cue.action();
            return null;
        }
        return AUDIO.currentExpression();
    }

    /**
     * 当前实际播放片段的稳定身份：通话 callId + turn + part。
     *
     * <p>与 {@link #currentExpression()} 使用同一组已校验字段，但不依赖本片段是否带表情；
     * 渲染层用它区分“同一 cue 的多帧采样”和“后续 cue”。返回 null 表示此刻没有与通话
     * 状态一致的实际播放片段。</p>
     */
    public static synchronized String currentPlaybackCueId() {
        if (!isPlayingState() || STATE.callId() == null) {
            return null;
        }
        return STATE.callId() + "#" + STATE.turn() + "#" + STATE.part();
    }

    public record GesturePlayback(VoiceExpression.Visual action, String id, long elapsedMillis) {}
    public static synchronized long playbackPositionMillis() { return isPlayingState() ? AUDIO.positionMillis() : -1L; }
    public static synchronized boolean hasPlaybackCues() { return isPlayingState() && AUDIO.hasCues(); }
    public static synchronized GesturePlayback currentGesturePlayback() {
        if (!hasPlaybackCues()) return null;
        var timeline = AUDIO.timeline();
        long position = AUDIO.positionMillis();
        var cue = timeline != null && position >= 0 ? timeline.gestureAt(position) : null;
        if (cue != null)
            return new GesturePlayback(cue.action(), currentPlaybackCueId() + "#" + cue.index(), position - cue.startMillis());
        return null;
    }

    private static boolean isPlayingState() {
        if (STATE.status() != VoiceCallClientState.Status.ACTIVE
                || STATE.phase() != VoiceCallState.Phase.SPEAKING) {
            return false;
        }
        return AUDIO.turn() == STATE.turn() && AUDIO.part() == STATE.part()
                && Objects.equals(AUDIO.maidId(), STATE.maidId());
    }

    public static synchronized long elapsedMillis() {
        if (acceptedAtNanos <= 0L) {
            return 0L;
        }
        long end = endedAtNanos > 0L ? endedAtNanos : System.nanoTime();
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(end - acceptedAtNanos));
    }

    public static synchronized String statusKey() {
        return switch (substatus) {
            case DIALING -> "message.huhutalk.voice_call.dialing";
            case LISTENING -> "message.huhutalk.voice_call.listening";
            case RECOGNIZING -> "message.huhutalk.voice_call.recognizing";
            case WAITING_STATE -> "message.huhutalk.voice_call.waiting";
            case THINKING -> "message.huhutalk.voice_call.thinking";
            case SYNTHESIZING -> "message.huhutalk.voice_call.synthesizing";
            case SPEAKING -> "message.huhutalk.voice_call.speaking";
            case ENDED -> errorKey != null ? errorKey : "message.huhutalk.voice_call.ended";
            case IDLE -> "message.huhutalk.voice_call.idle";
        };
    }

    public static synchronized String errorKey() {
        return errorKey;
    }

    public static synchronized Snapshot snapshot() {
        return new Snapshot(isActive(), maidId(), displayName(), status(), phase(), substatus,
                muted, elapsedMillis(), statusKey(), errorKey, TRANSCRIPTS);
    }

    /** UI 只为固定错误码显示本地化文本；未映射/未知一律回退到通用说明。 */
    public static synchronized String localizedErrorKey() {
        if (errorKey == null || errorKey.isBlank()) {
            return null;
        }
        return switch (errorKey) {
            case "message.huhutalk.voice_call.no_permission",
                 "message.huhutalk.voice_call.no_phone",
                 "message.huhutalk.voice_call.maid_offline",
                 "message.huhutalk.voice_call.llm_disabled",
                 "message.huhutalk.voice_call.no_credentials",
                 "message.huhutalk.voice_call.busy",
                 "message.huhutalk.voice_call.stale_call",
                 "message.huhutalk.voice_call.stale_turn",
                 "message.huhutalk.voice_call.stale_state",
                 "message.huhutalk.voice_call.muted",
                 "message.huhutalk.voice_call.text_too_long",
                 "message.huhutalk.voice_call.synthesis_failed",
                 "message.huhutalk.voice_call.timeout",
                 "message.huhutalk.voice_call.chat_failed",
                 "message.huhutalk.voice_call.internal",
                 "message.huhutalk.voice_call.audio_failed",
                 "message.huhutalk.voice_call.dial_timeout",
                 "message.huhutalk.voice_call.connection_lost",
                 "message.huhutalk.voice_call.voice_input_busy",
                 "message.huhutalk.voice_call.stt_unavailable",
                 "message.huhutalk.voice_call.no_world",
                 "message.huhutalk.voice_call.no_mic",
                 "message.huhutalk.voice_call.mic_busy",
                 "message.huhutalk.voice_call.recognition_failed",
                 "message.huhutalk.voice_call.recognition_timeout",
                 "message.huhutalk.voice_call.recognition_empty" -> errorKey;
            default -> "message.huhutalk.voice_call.generic";
        };
    }

    public static synchronized void mute(boolean shouldMute) {
        if (!isActive() || STATE.callId() == null) {
            return;
        }
        muted = shouldMute;
        send(VoiceCallProtocol.Request.mute(STATE.nonce(), STATE.callId(),
                STATE.maidId(), muted));
        if (muted) {
            SPEECH.cancel();
        } else if (phase() == VoiceCallState.Phase.LISTENING && !waitingForState) {
            startListening();
        }
    }

    public static boolean isPlaybackMuted() {
        return AUDIO.isPlaybackMuted();
    }

    public static synchronized void togglePlaybackMute() {
        if (isActive()) AUDIO.setPlaybackMuted(!AUDIO.isPlaybackMuted());
    }

    public static synchronized void toggleMute() {
        mute(!muted);
    }

    public static synchronized void interrupt() {
        if (!isActive() || STATE.callId() == null) {
            return;
        }
        send(VoiceCallProtocol.Request.interrupt(STATE.nonce(), STATE.callId(),
                STATE.maidId(), STATE.turn()));
        SPEECH.cancel();
        AUDIO.reset();
        stagedCues = null;
        cueRef = null;
        // 主动打断立即停止正在播放/待播的手势，不等待下一次渲染帧。
        MaidCallExpression.resetGestureState();
        waitingForState = true;
        substatus = Substatus.WAITING_STATE;
    }

    public static synchronized void hangup() {
        if (!isActive()) {
            return;
        }
        if (STATE.callId() != null) {
            send(VoiceCallProtocol.Request.hangup(STATE.nonce(), STATE.callId(),
                    STATE.maidId()));
        }
        finish(null, false);
    }

    /** 由 ClientCacheEvents 每 tick 驱动，不受 PhoneOverlay 是否可见影响。 */
    public static synchronized void tick() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        updateVideoCamera();
        long rawNow = System.nanoTime();
        boolean nowPaused = minecraft.isPaused();
        if (lastTickNanos != 0L && nowPaused) {
            // 单人暂停会同时暂停集成 server：把暂停时长从所有本地 deadline 中扣除。
            pausedShiftNanos += rawNow - lastTickNanos;
        }
        lastTickNanos = rawNow;
        long now = rawNow - pausedShiftNanos;
        if (!isActive()) {
            return;
        }
        if (nowPaused) {
            if (!paused) {
                paused = true;
                // 暂停立即取消整段采集/识别，避免旧识别或计时器在恢复后累计失败。
                SPEECH.cancel();
                AUDIO.reset();
                stagedCues = null;
                cueRef = null;
                MaidCallExpression.resetGestureState();
            }
            return;
        }
        if (paused) {
            paused = false;
            // 恢复后先重同步；不要直接按旧 phase 重开 mic。
            waitingForState = true;
            lastHeartbeatNanos = 0L;
            if (STATE.callId() != null) {
                sendHeartbeat();
            }
        }

        if (STATE.status() == VoiceCallClientState.Status.DIALING) {
            if (now >= dialDeadlineNanos) {
                finish("message.huhutalk.voice_call.dial_timeout", false);
            }
            return;
        }
        if (now - lastServerPacketNanos > millis(SERVER_SILENCE_TIMEOUT_MILLIS)) {
            finish("message.huhutalk.voice_call.connection_lost", true);
            return;
        }
        if (timeoutWaitDeadlineNanos > 0L && now >= timeoutWaitDeadlineNanos) {
            finish("message.huhutalk.voice_call.timeout", true);
            return;
        }
        if (SPEECH.isRecognitionTimedOut(rawNow)) {
            SPEECH.failRecognitionTimeout();
        }
        AUDIO.tick(now);
        boolean manual = !com.huhutalk.client.settings.HuhuTalkClientSettings.callMicrophone().automatic();
        if (manual != microphoneManual) {
            SPEECH.cancel();
            microphoneManual = manual;
            manualPressUsed = false;
        }
        if (!speechKeyHeld()) {
            SPEECH.releasePushToTalk();
            manualPressUsed = false;
        } else if (manual && !manualPressUsed && !muted && !waitingForState && phase() == VoiceCallState.Phase.SPEAKING) {
            interrupt();
        }
        if (!waitingForState && phase() == VoiceCallState.Phase.LISTENING
                && !muted && !SPEECH.isBusy() && now >= retryAtNanos) {
            startListening();
        }
        if (now - lastHeartbeatNanos >= millis(HEARTBEAT_MILLIS)) {
            sendHeartbeat();
        }
    }

    /** S2C 包入口；解析错误由 ClientPayloadSetup 固定处理，不在这里重试。 */
    private static S2CVoiceCallCuesPacket.Data stagedCues;
    private static com.huhutalk.common.voice.VoiceMessageRef cueRef;

    /** One bounded current-piece slot for the later playback scheduler. */
    public static synchronized void onCues(S2CVoiceCallCuesPacket packet) {
        var data = packet.data();
        if (STATE.status() == VoiceCallClientState.Status.ACTIVE && data.callId().toString().equals(STATE.callId())
                && data.turn() == STATE.turn() && data.part() == STATE.part() && cueRef != null
                && cueRef.messageId().equals(data.messageId()) && cueRef.contentHash().equals(data.hash()) && stagedCues == null) { stagedCues = data; AUDIO.setCues(data); }
    }

    public static synchronized S2CVoiceCallCuesPacket.Data stagedCues() { return stagedCues; }

    public static synchronized void onResponse(VoiceCallProtocol.Response response) {
        if (response == null) {
            return;
        }
        // 已取消拨号的迟到 accepted：必须在 !isActive() 早退之前处理，且只补发一次
        // HANGUP；不创建/恢复 STATE，也不开 mic 或播放。
        if (response.type() == VoiceCallProtocol.Type.STATE && hangupCanceledDial(response)) {
            return;
        }
        if (!isActive()) {
            return;
        }
        switch (response.type()) {
            case STATE -> handleState(response);
            case AUDIO_CHUNK -> handleAudio(response);
            case ERROR -> handleError(response);
        }
    }

    /**
     * 若 STATE 命中本连接已取消且带服务端 callId 的拨号，只发一次旧 call 的 HANGUP。
     * 新 call 正在活跃时也走这里：旧 nonce 只清旧 call，不会挂断新 call。
     */
    private static boolean hangupCanceledDial(VoiceCallProtocol.Response response) {
        String nonce = response.dialNonce();
        String maidId = response.maidStableId();
        String callId = response.callId();
        if (nonce == null || maidId == null || callId == null || callId.isBlank()) {
            return false;
        }
        if (!CANCELED_DIALS.consume(connectionEpoch, nonce, maidId, effectiveNow())) {
            return false;
        }
        send(VoiceCallProtocol.Request.hangup(nonce, callId, maidId));
        return true;
    }

    /** 登录/登出/换世界：先作废 epoch 与定时，再释放 mic/播放/focus。 */
    public static synchronized void onConnectionReset() {
        lastEnd = null;
        connectionEpoch++;
        stagedCues = null;
        cueRef = null;
        CANCELED_DIALS.clear();
        SPEECH.cancel();
        AUDIO.reset();
        stagedCues = null;
        cueRef = null;
        AUDIO.setPlaybackMuted(false);
        MaidCallExpression.resetGestureState();
        VoiceAudioFocus.release();
        clearVideoCamera();
        STATE.reset();
        dialSentAtNanos = 0L;
        TRANSCRIPTS.clear();
        pausedShiftNanos = 0L;
        lastTickNanos = 0L;
        acceptedAtNanos = 0L;
        endedAtNanos = 0L;
        dialDeadlineNanos = 0L;
        lastServerPacketNanos = 0L;
        lastHeartbeatNanos = 0L;
        timeoutWaitDeadlineNanos = 0L;
        retryAtNanos = 0L;
        displayName = null;
        errorKey = null;
        substatus = Substatus.IDLE;
        muted = false;
        waitingForState = false;
        paused = false;
        recognitionFailures = 0;
    }

    // ------------------------------------------------------------------
    // 响应处理
    // ------------------------------------------------------------------

    private static void handleState(VoiceCallProtocol.Response response) {
        VoiceCallClientState.Status before = STATE.status();
        int previousTurn = STATE.turn();
        VoiceCallClientState.Accept accepted = STATE.acceptState(connectionEpoch,
                response.dialNonce(), response.callId(), response.maidStableId(),
                response.turn(), response.part(), response.phase(), response.muted());
        if (accepted == VoiceCallClientState.Accept.STALE) {
            return;
        }
        lastServerPacketNanos = effectiveNow();
        timeoutWaitDeadlineNanos = 0L;
        if (accepted == VoiceCallClientState.Accept.DUPLICATE) {
            return;
        }
        stagedCues = null;
        cueRef = response.ref();
        boolean first = before == VoiceCallClientState.Status.DIALING;
        waitingForState = false;
        errorKey = null;
        muted = response.muted();
        if (first) {
            acceptedAtNanos = System.nanoTime();
            endedAtNanos = 0L;
            VoiceAudioFocus.acquire();
            PhoneVoicePlayer.resetAll();
            lastServerPacketNanos = effectiveNow();
        }

        VoiceCallState.Phase serverPhase = response.phase();
        boolean turnChanged = response.turn() != previousTurn;
        switch (serverPhase) {
            case LISTENING -> {
                if (turnChanged) {
                    // 新 turn 先取消旧采集/识别，再开新 job。
                    SPEECH.cancel();
                }
                AUDIO.reset();
                substatus = Substatus.LISTENING;
                if (!muted && !paused && !waitingForState && !SPEECH.isBusy()) {
                    startListening();
                }
            }
            case THINKING -> {
                AUDIO.reset();
                SPEECH.cancel();
                substatus = Substatus.THINKING;
            }
            case SYNTHESIZING -> {
                AUDIO.reset();
                SPEECH.cancel();
                substatus = Substatus.SYNTHESIZING;
            }
            case SPEAKING -> {
                SPEECH.cancel();
                substatus = Substatus.SPEAKING;
                if (response.ref() != null && STATE.canPlay(response.turn(), response.part())) {
                    AUDIO.beginPiece(STATE.maidId(), response.turn(), response.part(),
                            response.ref(), response.expression(), effectiveNow());
                }
            }
        }
    }

    private static void handleAudio(VoiceCallProtocol.Response response) {
        if (!STATE.acceptAudio(connectionEpoch, response.dialNonce(), response.callId(),
                response.maidStableId(), response.turn(), response.part(), response.ref())) {
            return;
        }
        lastServerPacketNanos = effectiveNow();
        AUDIO.acceptChunk(response.turn(), response.part(), response.ref(),
                response.index(), response.count(), response.data(), effectiveNow());
    }

    private static void handleError(VoiceCallProtocol.Response response) {
        if (!matchesError(response)) {
            return;
        }
        lastServerPacketNanos = effectiveNow();
        VoiceCallProtocol.ErrorCode code = response.errorCode();
        if (code == null) {
            return;
        }
        if (code == VoiceCallProtocol.ErrorCode.TIMEOUT) {
            // 可能是 turn 超时（随后 STATE）或心跳断开：短暂等待 STATE，期间不采集。
            SPEECH.cancel();
            AUDIO.reset();
            stagedCues = null;
            cueRef = null;
            MaidCallExpression.resetGestureState();
            waitingForState = true;
            timeoutWaitDeadlineNanos = effectiveNow() + millis(TIMEOUT_STATE_WAIT_MILLIS);
            substatus = Substatus.WAITING_STATE;
            errorKey = key(code);
            return;
        }
        if (isRecoverable(code)) {
            SPEECH.cancel();
            AUDIO.reset();
            stagedCues = null;
            cueRef = null;
            MaidCallExpression.resetGestureState();
            waitingForState = true;
            substatus = Substatus.WAITING_STATE;
            errorKey = key(code);
            return;
        }
        finish(key(code), false);
    }

    private static boolean matchesError(VoiceCallProtocol.Response response) {
        if (STATE.status() == VoiceCallClientState.Status.IDLE
                || STATE.epoch() != connectionEpoch
                || !Objects.equals(STATE.nonce(), response.dialNonce())
                || !Objects.equals(STATE.maidId(), response.maidStableId())) {
            return false;
        }
        if (STATE.callId() == null) {
            return response.callId() == null;
        }
        return STATE.callId().equals(response.callId());
    }

    private static boolean isRecoverable(VoiceCallProtocol.ErrorCode code) {
        return switch (code) {
            case CHAT_FAILED, SYNTHESIS_FAILED, TEXT_TOO_LONG, STALE_TURN, STALE_STATE, MUTED -> true;
            default -> false;
        };
    }

    // ------------------------------------------------------------------
    // 本地麦克风/播放
    // ------------------------------------------------------------------

    private static final CallSpeechInput.Listener SPEECH_LISTENER = new CallSpeechInput.Listener() {
        @Override
        public void onSpeechStarted() {
            if (isActive() && phase() == VoiceCallState.Phase.LISTENING
                    && !muted && !paused && !waitingForState) {
                substatus = Substatus.RECOGNIZING;
            }
        }

        @Override
        public void onTranscript(String text, int turn, long epoch) {
            onRecognized(text, turn, epoch);
        }

        @Override
        public void onFailure(String reasonKey, int turn, long epoch) {
            onSpeechFailure(reasonKey, turn, epoch);
        }
    };

    private static void startListening() {
        if (!isActive() || phase() != VoiceCallState.Phase.LISTENING || muted
                || paused || waitingForState || SPEECH.isBusy()) {
            return;
        }
        boolean manual = !com.huhutalk.client.settings.HuhuTalkClientSettings.callMicrophone().automatic();
        if (manual && (!speechKeyHeld() || manualPressUsed)) return;
        microphoneManual = manual;
        if (SPEECH.start(STATE.epoch(), STATE.turn(), SPEECH_LISTENER, manual)) {
            manualPressUsed = manual;
            substatus = Substatus.LISTENING;
        } else {
            onSpeechFailure("message.huhutalk.voice_call.recognition_failed",
                    STATE.turn(), STATE.epoch());
        }
    }

    private static void onRecognized(String text, int turn, long epoch) {
        if (!isActive() || epoch != STATE.epoch() || turn != STATE.turn()
                || phase() != VoiceCallState.Phase.LISTENING || muted
                || waitingForState || paused || STATE.callId() == null) {
            return;
        }
        send(VoiceCallProtocol.Request.transcript(STATE.nonce(), STATE.callId(),
                STATE.maidId(), turn, text));
        addTranscript(text);
        recognitionFailures = 0;
        errorKey = null;
        waitingForState = true;
        substatus = Substatus.WAITING_STATE;
    }

    private static void onSpeechFailure(String reasonKey, int turn, long epoch) {
        if (!isActive() || epoch != STATE.epoch() || turn != STATE.turn()
                || phase() != VoiceCallState.Phase.LISTENING
                || waitingForState || paused) {
            return;
        }
        recognitionFailures++;
        errorKey = reasonKey;
        if (recognitionFailures >= 3) {
            finish(reasonKey, true);
            return;
        }
        // 本轮恢复 LISTENING；短暂退避后重新开 mic，避免坏设备忙循环。
        retryAtNanos = effectiveNow() + millis(1_000L);
        substatus = Substatus.LISTENING;
    }

    private static void onPiecePlayed(int turn, int part, VoiceExpression.Visual expression) {
        if (!isActive() || STATE.callId() == null || !STATE.canPlay(turn, part)) {
            return;
        }
        if (STATE.markPlayed(turn, part)) {
            if (expression == VoiceExpression.Visual.YAWN) {
                MaidCallExpression.onYawnPlayed(STATE.maidId(),
                        STATE.callId() + "#" + turn + "#" + part);
            }
            send(VoiceCallProtocol.Request.played(STATE.nonce(), STATE.callId(),
                    STATE.maidId(), turn, part));
        }
    }

    private static void sendHeartbeat() {
        if (!isActive() || STATE.callId() == null) {
            return;
        }
        send(VoiceCallProtocol.Request.heartbeat(STATE.nonce(), STATE.callId(),
                STATE.maidId()));
        lastHeartbeatNanos = effectiveNow();
    }

    private static void finish(String reasonKey, boolean notifyServer) {
        long terminalNanos = System.nanoTime();
        String videoMaid = cameraCallId != null && cameraRevision > 0
                && cameraCallId.toString().equals(STATE.callId()) ? STATE.maidId() : null;
        if (isActive()) {
            lastEnd = new CallEndSnapshot(endSession(STATE.maidId()), STATE.callId(), terminalNanos,
                    reasonKey == null ? "message.huhutalk.voice_call.ended" : reasonKey);
        }
        // DIALING 挂断/超时还没有 callId，服务端可能稍后才 accepted；先记下本连接
        // 这次取消，迟到 STATE 才能在 onResponse 顶部只补发一次 HANGUP。
        if (STATE.status() == VoiceCallClientState.Status.DIALING && STATE.callId() == null) {
            CANCELED_DIALS.remember(STATE.epoch(), STATE.nonce(), STATE.maidId(),
                    effectiveNow());
        }
        if (notifyServer && isActive() && STATE.callId() != null) {
            send(VoiceCallProtocol.Request.hangup(STATE.nonce(), STATE.callId(),
                    STATE.maidId()));
        }
        SPEECH.cancel();
        AUDIO.reset();
        stagedCues = null;
        cueRef = null;
        AUDIO.setPlaybackMuted(false);
        // 显式手势是渲染层短寿命状态；挂断/断线/错误结束时立即清掉，不等下一帧。
        MaidCallExpression.resetGestureState();
        VoiceAudioFocus.release();
        endedAtNanos = terminalNanos;
        clearVideoCamera();
        STATE.reset();
        dialSentAtNanos = 0L;
        substatus = Substatus.ENDED;
        errorKey = reasonKey;
        muted = false;
        waitingForState = false;
        timeoutWaitDeadlineNanos = 0L;
        paused = false;
        if (videoMaid != null && PhoneOverlay.getCurrentPage() instanceof ChatPage chat) {
            chat.refreshVideoCallHistory(videoMaid);
        }
    }

    private static void addTranscript(String text) {
        TRANSCRIPTS.add(text);
        while (TRANSCRIPTS.size() > MAX_TRANSCRIPTS) {
            TRANSCRIPTS.remove(0);
        }
    }

    private static void setError(String key) {
        errorKey = key;
    }

    private static boolean send(VoiceCallProtocol.Request request) {
        try {
            PacketDistributor.sendToServer(new C2SVoiceCallPacket(request.toJson()));
            return true;
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] failed to send voice call request: {}",
                    exception.getClass().getSimpleName());
            return false;
        }
    }

    private static long effectiveNow() {
        return System.nanoTime() - pausedShiftNanos;
    }

    private static long millis(long value) {
        return TimeUnit.MILLISECONDS.toNanos(value);
    }

    private static String key(VoiceCallProtocol.ErrorCode code) {
        return switch (code) {
            case NO_PERMISSION -> "message.huhutalk.voice_call.no_permission";
            case NO_PHONE -> "message.huhutalk.voice_call.no_phone";
            case MAID_OFFLINE -> "message.huhutalk.voice_call.maid_offline";
            case LLM_DISABLED -> "message.huhutalk.voice_call.llm_disabled";
            case NO_CREDENTIALS -> "message.huhutalk.voice_call.no_credentials";
            case BUSY -> "message.huhutalk.voice_call.busy";
            case STALE_CALL -> "message.huhutalk.voice_call.stale_call";
            case STALE_TURN -> "message.huhutalk.voice_call.stale_turn";
            case STALE_STATE -> "message.huhutalk.voice_call.stale_state";
            case MUTED -> "message.huhutalk.voice_call.muted";
            case TEXT_TOO_LONG -> "message.huhutalk.voice_call.text_too_long";
            case SYNTHESIS_FAILED -> "message.huhutalk.voice_call.synthesis_failed";
            case TIMEOUT -> "message.huhutalk.voice_call.timeout";
            case CHAT_FAILED -> "message.huhutalk.voice_call.chat_failed";
            case INVALID_REQUEST, INTERNAL -> "message.huhutalk.voice_call.internal";
        };
    }
}
