package com.huhutalk.core.social;

import com.huhutalk.common.chat.PaceProfile;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;

/** Shared by one autonomous judgment, its replies and any replanning. */
final class GroupPaceRuntime {
    record Cadence(int minutes, boolean bypass) {
        static final Cadence LEGACY = new Cadence(0, false);

        static Cadence from(GroupRhythm rhythm, SocialPolicyStore policy, long day) {
            var controls = policy.controls();
            return new Cadence(GroupRhythm.effective(rhythm, controls, policy.world().activity()),
                    controls.unlimited() || controls.resetDay() == day);
        }
    }

    private final GroupPacePolicy.Slot slot;
    private final GroupPacePolicy.Hint hint;
    private final long started;
    private final SocialPolicyStore policy;
    private final Cadence cadence;
    private int requests;
    private int replies;

    GroupPaceRuntime(GroupPacePolicy.Slot slot, GroupPacePolicy.Hint hint, long started) {
        this(slot, hint, started, null);
    }

    GroupPaceRuntime(GroupPacePolicy.Slot slot, GroupPacePolicy.Hint hint, long started, SocialPolicyStore policy) {
        this(slot, hint, started, policy, Cadence.LEGACY);
    }

    GroupPaceRuntime(GroupPacePolicy.Slot slot, GroupPacePolicy.Hint hint, long started,
                     SocialPolicyStore policy, Cadence cadence) {
        this.policy = policy;
        this.cadence = cadence;
        this.slot = slot;
        this.hint = hint;
        this.started = started;
    }

    void holdReply(UUID request, long now) {
        policy.holdReply(request, now);
    }

    void releaseReply(UUID request) {
        if (policy != null) policy.releaseReply(request);
    }

    PaceProfile profile() {
        return slot.profile();
    }

    GroupPacePolicy.Hint hint() {
        return hint;
    }

    String topicInstruction() {
        return " Consider the observed topic " + hint.kind()
                + (hint.sequence() == 0 ? "." : " at visible message " + hint.sequence() + ".");
    }

    boolean current(long day, long now, PaceProfile configured) {
        return current(day, now, configured, Cadence.LEGACY);
    }

    boolean current(long day, long now, PaceProfile configured, Cadence effective) {
        return day == slot.day() && configured == profile() && cadence.equals(effective)
                && now - started < Duration.ofSeconds(profile().seconds).toNanos();
    }

    boolean canRequest(boolean reply) {
        return replies < profile().replies && requests < profile().replies + (reply ? 1 : 0);
    }

    boolean charge(GroupPaceStore store, UUID group, long day, boolean reply) throws IOException {
        if (!canRequest(reply) || !store.charge(group, day, slot, hint, requests == 0,
                reply && replies == 0, !reply, cadence.bypass(), cadence.minutes())) return false;
        requests++;
        if (reply) replies++;
        return true;
    }
}
