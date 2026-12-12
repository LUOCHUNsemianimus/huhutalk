package com.huhutalk.common.voice;

import java.util.Set;

public final class MaidVideoCalibration {
    private static final Set<String> VARIANTS = Set.of("winefox", "winefox_astronaut", "winefox_blue",
            "winefox_elf", "winefox_hanfu", "winefox_jk", "winefox_kongfu", "winefox_magical",
            "winefox_matured", "winefox_momo", "winefox_new_year", "winefox_nine_tailed", "winefox_saint",
            "winefox_salesperson", "winefox_survivor", "winefox_tactics", "winefox_wedding");

    private MaidVideoCalibration() {}

    public static boolean usesSharedWineFoxPose(String id) {
        if (id == null || !id.startsWith("geckolib:")) return false;
        String path = id.substring("geckolib:".length());
        int suffix = path.lastIndexOf('_');
        if (suffix >= 0 && path.substring(suffix + 1).matches("[0-9a-f]{32}")) {
            path = path.substring(0, suffix);
        }
        return VARIANTS.contains(path);
    }
}
