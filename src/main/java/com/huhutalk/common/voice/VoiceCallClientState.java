package com.huhutalk.common.voice;

import java.util.Objects;

/**
 * 纯 Java 的客户端通话包序状态。
 *
 * <p>只做连接 epoch、nonce、callId、maid、turn/part 与已播放标记的严格校验；不碰
 * Minecraft、网络或音频。取消/重置后旧 STATE/AUDIO 不能再复活通话，晚到的旧轮次也
 * 不能覆盖新轮次。可单独测试。</p>
 */
public final class VoiceCallClientState {

    public enum Status {
        IDLE,
        DIALING,
        ACTIVE
    }

    /** 单个响应的归类。 */
    public enum Accept {
        ACCEPTED,
        DUPLICATE,
        STALE
    }

    private long epoch = -1L;
    private Status status = Status.IDLE;
    private String nonce;
    private String callId;
    private String maidId;
    private int turn;
    private int part;
    private VoiceCallState.Phase phase;
    private boolean muted;
    private int playedTurn = -1;
    private int playedPart = -1;

    public synchronized void reset() {
        epoch = -1L;
        status = Status.IDLE;
        nonce = null;
        callId = null;
        maidId = null;
        turn = 0;
        part = 0;
        phase = null;
        muted = false;
        playedTurn = -1;
        playedPart = -1;
    }

    /** 发起新拨号；旧状态先作废，之后只接受相同 epoch + nonce 的响应。 */
    public synchronized boolean begin(long epoch, String nonce, String maidId) {
        if (nonce == null || nonce.isBlank() || maidId == null || maidId.isBlank()) {
            return false;
        }
        reset();
        this.epoch = epoch;
        this.nonce = nonce;
        this.maidId = maidId;
        this.status = Status.DIALING;
        return true;
    }

    public synchronized boolean isDialing(long epoch, String nonce) {
        return status == Status.DIALING && this.epoch == epoch
                && Objects.equals(this.nonce, nonce);
    }

    /** 接受一个 STATE；重复完全相同状态返回 DUPLICATE，旧包返回 STALE。 */
    public synchronized Accept acceptState(long epoch, String nonce, String callId,
                                           String maidId, int turn, int part,
                                           VoiceCallState.Phase phase, boolean muted) {
        if (!identityMatches(epoch, nonce, callId, maidId)
                || status == Status.IDLE || phase == null
                || turn < 0 || part < 0) {
            return Accept.STALE;
        }
        if (turn < this.turn || (turn == this.turn && part < this.part)) {
            return Accept.STALE;
        }
        boolean duplicate = status == Status.ACTIVE
                && turn == this.turn && part == this.part
                && phase == this.phase && muted == this.muted;
        status = Status.ACTIVE;
        this.callId = callId;
        this.turn = turn;
        this.part = part;
        this.phase = phase;
        this.muted = muted;
        return duplicate ? Accept.DUPLICATE : Accept.ACCEPTED;
    }

    /** 该音频块是否属于当前未播放的 SPEAKING piece。 */
    public synchronized boolean acceptAudio(long epoch, String nonce, String callId,
                                            String maidId, int turn, int part,
                                            VoiceMessageRef ref) {
        return identityMatches(epoch, nonce, callId, maidId)
                && status == Status.ACTIVE
                && ref != null
                && phase == VoiceCallState.Phase.SPEAKING
                && turn == this.turn && part == this.part
                && !isPlayedInternal(turn, part);
    }

    public synchronized boolean canPlay(int turn, int part) {
        return status == Status.ACTIVE
                && phase == VoiceCallState.Phase.SPEAKING
                && turn == this.turn && part == this.part
                && !isPlayedInternal(turn, part);
    }

    /** 记录客户端已自然播放完成并发送 PLAYED 的同一 turn/part。 */
    public synchronized boolean markPlayed(int turn, int part) {
        if (status != Status.ACTIVE
                || turn != this.turn || part != this.part
                || isPlayedInternal(turn, part)) {
            return false;
        }
        playedTurn = turn;
        playedPart = part;
        return true;
    }

    public synchronized boolean isPlayed(int turn, int part) {
        return isPlayedInternal(turn, part);
    }

    public synchronized long epoch() {
        return epoch;
    }

    public synchronized Status status() {
        return status;
    }

    public synchronized String nonce() {
        return nonce;
    }

    public synchronized String callId() {
        return callId;
    }

    public synchronized String maidId() {
        return maidId;
    }

    public synchronized int turn() {
        return turn;
    }

    public synchronized int part() {
        return part;
    }

    public synchronized VoiceCallState.Phase phase() {
        return phase;
    }

    public synchronized boolean muted() {
        return muted;
    }

    private boolean identityMatches(long epoch, String nonce, String callId, String maidId) {
        if (this.epoch != epoch
                || !Objects.equals(this.nonce, nonce)
                || !Objects.equals(this.maidId, maidId)) {
            return false;
        }
        if (this.callId == null) {
            // 拨号阶段只接受第一条带服务端 callId 的 STATE；之后 callId 必须完全一致。
            return status == Status.DIALING && callId != null;
        }
        return Objects.equals(this.callId, callId);
    }

    private boolean isPlayedInternal(int turn, int part) {
        return playedTurn == turn && playedPart == part;
    }
}
