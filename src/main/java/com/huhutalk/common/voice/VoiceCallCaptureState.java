package com.huhutalk.common.voice;

/**
 * 纯 Java 的单次通话采集令牌/阶段状态机。
 *
 * <p>每次 {@link #begin()} 得到新的 token，只有该 token 能把 CAPTURING 推进到
 * PREPARING/RECOGNIZING；旧的 worker、超时任务或晚到回调持旧 token，既不能推进也不能
 * 清除新采集。{@link #isBusy()} 把 PREPARING 也算作忙，因此一句 VAD 结束后到 STT
 * 真正开始之间不存在“idle 空窗”，tick 不会误开第二路录音。</p>
 */
public final class VoiceCallCaptureState {

    public enum Phase {
        IDLE,
        CAPTURING,
        PREPARING,
        RECOGNIZING
    }

    private long nextToken = 1L;
    private long token;
    private Phase phase = Phase.IDLE;

    /** 仅在 IDLE 时开新采集；返回 0 表示正忙，调用方按失败处理。 */
    public synchronized long begin() {
        if (phase != Phase.IDLE) {
            return 0L;
        }
        token = nextToken++;
        phase = Phase.CAPTURING;
        return token;
    }

    public synchronized boolean isCurrent(long token) {
        return phase != Phase.IDLE && this.token == token;
    }

    public synchronized long token() {
        return token;
    }

    public synchronized Phase phase() {
        return phase;
    }

    public synchronized boolean isBusy() {
        return phase != Phase.IDLE;
    }

    /** CAPTURING -> PREPARING；旧 token 或错误阶段返回 false，不改变当前状态。 */
    public synchronized boolean prepare(long token) {
        if (!isCurrent(token) || phase != Phase.CAPTURING) {
            return false;
        }
        phase = Phase.PREPARING;
        return true;
    }

    /** PREPARING -> RECOGNIZING；旧 token 或错误阶段返回 false，不改变当前状态。 */
    public synchronized boolean recognize(long token) {
        if (!isCurrent(token) || phase != Phase.PREPARING) {
            return false;
        }
        phase = Phase.RECOGNIZING;
        return true;
    }

    /** 正常完成；只接受当前 token，幂等。 */
    public synchronized boolean finish(long token) {
        if (!isCurrent(token)) {
            return false;
        }
        phase = Phase.IDLE;
        this.token = 0L;
        return true;
    }

    /** 取消指定采集；旧 token 不能取消新采集，幂等。 */
    public synchronized boolean cancel(long token) {
        return finish(token);
    }

    /** 取消当前采集；IDLE 时无操作。 */
    public synchronized boolean cancel() {
        if (phase == Phase.IDLE) {
            return false;
        }
        phase = Phase.IDLE;
        token = 0L;
        return true;
    }
}
