package com.huhutalk.common.voice;

/**
 * 语音通话的纯 Java 阶段与合法迁移。
 *
 * <p>首版为自动分轮半双工：
 * {@link Phase#LISTENING} → {@link Phase#THINKING} → {@link Phase#SYNTHESIZING}
 * → {@link Phase#SPEAKING} → {@link Phase#LISTENING}。只有 LISTENING 接受新的
 * 用户转写；其余阶段必须等当前轮结束或被显式打断。</p>
 */
public final class VoiceCallState {

    public enum Phase {
        LISTENING,
        THINKING,
        SYNTHESIZING,
        SPEAKING
    }

    private VoiceCallState() {
    }

    /** 只有 LISTENING 可以接收新的 TRANSCRIPT。 */
    public static boolean acceptsTranscript(Phase phase) {
        return phase == Phase.LISTENING;
    }

    /**
     * TRANSCRIPT/INTERRUPT 携带的期望轮次是否仍是当前轮。初始 LISTENING 为 turn 0，
     * 因此两项都要求非负且严格相等；过期请求不得影响下一轮。
     */
    public static boolean expectedTurnMatches(int callTurn, int expectedTurn) {
        return callTurn >= 0 && expectedTurn >= 0 && callTurn == expectedTurn;
    }

    /** 通话是否仍处于可自动推进的活动阶段。 */
    public static boolean isActive(Phase phase) {
        return phase != null;
    }

    /**
     * 是否允许两个阶段直接相邻迁移。INTERRUPT/HANGUP 的强制回到 LISTENING 由
     * 服务层直接设置，不经过本方法。
     */
    public static boolean canTransition(Phase from, Phase to) {
        if (from == null || to == null) {
            return false;
        }
        return switch (from) {
            case LISTENING -> to == Phase.THINKING;
            case THINKING -> to == Phase.SYNTHESIZING || to == Phase.LISTENING;
            case SYNTHESIZING -> to == Phase.SPEAKING || to == Phase.LISTENING;
            case SPEAKING -> to == Phase.LISTENING;
        };
    }

    /** 该阶段是否还需要一个客户端 PLAYED 回执才能继续。 */
    public static boolean waitsForPlayed(Phase phase) {
        return phase == Phase.SPEAKING;
    }
}
