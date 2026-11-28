package com.huhutalk.integration.maid;

import net.neoforged.fml.ModList;

public final class MaidModPresence {
    private MaidModPresence() {}

    public static boolean isLoaded() {
        return ModList.get().isLoaded("touhou_little_maid");
    }
}
