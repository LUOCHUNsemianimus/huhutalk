package com.huhutalk.common.voice;

import java.util.Set;
import java.util.regex.Pattern;

/** Built-in Wine Fox models that share the full-size video-call calibration. */
public final class MaidVideoCalibration {
    private static final Pattern EXTRA_TEXTURE_SUFFIX = Pattern.compile("[0-9a-f]{32}");
    private static final Set<String> SHARED_MODELS = Set.of(
            "geckolib:winefox",
            "geckolib:winefox_astronaut",
            "geckolib:winefox_blue",
            "geckolib:winefox_elf",
            "geckolib:winefox_hanfu",
            "geckolib:winefox_jk",
            "geckolib:winefox_kongfu",
            "geckolib:winefox_magical",
            "geckolib:winefox_matured",
            "geckolib:winefox_momo",
            "geckolib:winefox_new_year",
            "geckolib:winefox_nine_tailed",
            "geckolib:winefox_saint",
            "geckolib:winefox_salesperson",
            "geckolib:winefox_survivor",
            "geckolib:winefox_tactics",
            "geckolib:winefox_wedding");

    private MaidVideoCalibration() {}

    public static boolean usesSharedWineFoxPose(String modelId) {
        if (modelId == null) return false;
        if (SHARED_MODELS.contains(modelId)) return true;

        // Touhou Little Maid's CustomModelPack appends the MD5 of the extra texture path
        // to the registered model ID. These IDs still use the parent model's geometry.
        int separator = modelId.lastIndexOf('_');
        return separator > 0 && modelId.length() - separator - 1 == 32
                && SHARED_MODELS.contains(modelId.substring(0, separator))
                && EXTRA_TEXTURE_SUFFIX.matcher(modelId).region(separator + 1, modelId.length()).matches();
    }
}
