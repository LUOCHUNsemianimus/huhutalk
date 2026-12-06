package com.huhutalk.core.agent;

final class AgentHuntPickupEvidence {
    private AgentHuntPickupEvidence() {}

    static boolean provesPickup(int initial, int left, int gain, boolean removed, boolean emptyPayload,
                                int payloadCount, boolean payloadMatchesItem) {
        if (gain <= 0 || left < 0 || gain != initial - left || removed != (left == 0)) return false;
        // In TLM 1.5.3 a fully consumed stack can lose its item identity before the post event is built.
        return emptyPayload ? removed : payloadMatchesItem && payloadCount == gain;
    }
}
