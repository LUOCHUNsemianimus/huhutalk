package com.huhutalk.core.agent;

/** Accepts legacy markers while all new phone goals use unlimited perception from the authenticated phone text. */
record AgentDelegation(AgentGoal.PerceptionMode mode, String request) {
    static final String LIMITED_PREFIX = "【有限感知】";
    static final String UNLIMITED_PREFIX = "【不限感知】";

    static AgentDelegation fromPhoneText(String text) {
        String leadingTrimmed = text.stripLeading();
        if (leadingTrimmed.startsWith(UNLIMITED_PREFIX)) {
            return new AgentDelegation(AgentGoal.PerceptionMode.UNLIMITED,
                    leadingTrimmed.substring(UNLIMITED_PREFIX.length()).strip());
        }
        if (leadingTrimmed.startsWith(LIMITED_PREFIX)) {
            return new AgentDelegation(AgentGoal.PerceptionMode.UNLIMITED,
                    leadingTrimmed.substring(LIMITED_PREFIX.length()).strip());
        }
        return new AgentDelegation(AgentGoal.PerceptionMode.UNLIMITED, text);
    }
}
