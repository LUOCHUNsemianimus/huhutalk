package com.huhutalk.client;

import com.huhutalk.integration.maid.MaidModPresence;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

public final class PlayerStickerCatalog {
    private static final String MAID_EMOJI_DIR = "textures/chat_bubble/maid_emoji";
    private static final Pattern SIZE = Pattern.compile("^.*?-(\\d+)x(\\d+)\\.png$");

    private PlayerStickerCatalog() {}

    public record Entry(ResourceLocation loc, int w, int h) {}

    // Retain the selector signature used by the existing smoke sources.
    public static List<Entry> list(boolean allowPlayerFallback) {
        var resources = Minecraft.getInstance().getResourceManager();
        List<Entry> entries = new ArrayList<>();
        for (ResourceLocation location : resources.listResources(MAID_EMOJI_DIR,
                path -> path.getPath().endsWith(".png")).keySet()) {
            var size = SIZE.matcher(location.getPath());
            entries.add(size.matches()
                    ? new Entry(location, side(size.group(1)), side(size.group(2)))
                    : new Entry(location, 24, 24));
        }
        if (allowPlayerFallback && entries.isEmpty() && MaidModPresence.isLoaded()) {
            for (String path : List.of("textures/huhutalk_symbol_legacy.png", "textures/heart.png")) {
                var location = ResourceLocation.fromNamespaceAndPath("huhutalk", path);
                if (resources.getResource(location).isPresent()) entries.add(new Entry(location, 32, 32));
            }
        }
        entries.sort(Comparator.comparing(entry -> entry.loc().toString()));
        return List.copyOf(entries);
    }

    private static int side(String digits) {
        String significant = digits.replaceFirst("^0+(?!$)", "");
        if (significant.length() > 3) return 256;
        return Math.clamp(Integer.parseInt(significant), 8, 256);
    }
}
