package com.huhutalk.core.social;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/** Explicit group interval; absence is represented by null, not a default preset. */
public record GroupRhythm(int minutes, boolean custom) {
    public GroupRhythm {
        if (minutes < 5 || minutes > 240) throw new IllegalArgumentException("Invalid group interval");
        if (!custom && minutes != 60 && minutes != 30 && minutes != 15)
            throw new IllegalArgumentException("Invalid group preset");
    }
    public static GroupRhythm preset(SocialPolicyStore.Rhythm rhythm) {
        if (rhythm == null || rhythm == SocialPolicyStore.Rhythm.CUSTOM) throw new IllegalArgumentException("Expected preset");
        return new GroupRhythm(rhythm.groupMinutes, false);
    }
    public static GroupRhythm load(Path root, UUID group) throws IOException {
        return GroupChatSchedulingSettings.rhythm(root, group);
    }
    public static Integer remembered(Path root, UUID group, UUID player) throws IOException {
        return GroupChatSchedulingSettings.rememberedMinutes(root, group, player);
    }
    public static int effective(GroupRhythm group, SocialPolicyStore.Controls controls, SocialPolicyStore.Activity activity) {
        int world = controls.groupMinutes();
        if (group != null && world == 0 && controls.rhythm() == null) {
            world = switch (activity) { case QUIET -> 60; case DAILY -> 30; case ACTIVE -> 15; case OFF -> 0; };
        }
        return Math.max(group == null ? 0 : group.minutes(), world);
    }
}
