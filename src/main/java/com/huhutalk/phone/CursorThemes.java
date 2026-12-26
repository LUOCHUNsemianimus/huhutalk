package com.huhutalk.phone;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

/** Client-side catalog for assets/huhutalk/cursors/*.json. Dot needs no texture. */
@Mod.EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class CursorThemes {
    private static final String DOT = "dot";
    private static final String FOX_ID = "fox";
    private static final String DIRECTORY = "cursors";
    private static final Theme FOX = new Theme("", new ResourceLocation(HuhuTalk.MOD_ID, "textures/gui/fox_cursor.png"),
            36, 36, 115f / 1254, 506f / 1254, true);
    private static volatile Map<String, Theme> themes = Map.of(FOX_ID, FOX);

    private CursorThemes() {}

    record Theme(String name, ResourceLocation texture, int width, int height,
                 float hotspotX, float hotspotY, boolean mirror) {}

    @SubscribeEvent
    public static void register(RegisterClientReloadListenersEvent event) {
        ResourceManagerReloadListener listener = manager -> {
            themes = load(manager.listResources(DIRECTORY, CursorThemes::isDefinition),
                    texture -> manager.getResource(texture).isPresent());
            PhoneOverlay.requestRedraw();
        };
        event.registerReloadListener(listener);
    }

    private static boolean isDefinition(ResourceLocation key) {
        return HuhuTalk.MOD_ID.equals(key.getNamespace()) && key.getPath().endsWith(".json");
    }

    static Map<String, Theme> load(Map<ResourceLocation, Resource> definitions, Predicate<ResourceLocation> hasTexture) {
        Map<String, Theme> result = new LinkedHashMap<>();
        result.put(FOX_ID, FOX);
        new TreeMap<>(definitions).forEach((key, resource) -> {
            String path = key.getPath();
            String id = path.substring(DIRECTORY.length() + 1, path.length() - ".json".length());
            try (var reader = resource.openAsReader()) {
                if (id.isBlank() || DOT.equals(id)) {
                    throw new IllegalArgumentException("Reserved cursor ID");
                }
                Theme theme = parse(JsonParser.parseReader(reader).getAsJsonObject());
                if (!hasTexture.test(theme.texture())) {
                    throw new IllegalArgumentException("Missing cursor texture");
                }
                result.put(id, theme);
            } catch (IOException | RuntimeException e) {
                HuhuTalk.LOGGER.warn("Skipping cursor {} ({})", key, e.getMessage());
            }
        });
        return Collections.unmodifiableMap(result);
    }

    static Theme parse(JsonObject json) {
        String name = json.get("name").getAsString().strip();
        ResourceLocation texture = new ResourceLocation(json.get("texture").getAsString());
        int width = json.get("width").getAsBigDecimal().intValueExact();
        int height = json.get("height").getAsBigDecimal().intValueExact();
        float hotspotX = json.get("hotspotX").getAsFloat();
        float hotspotY = json.get("hotspotY").getAsFloat();
        if (name.isEmpty() || name.length() > 32 || name.codePoints().anyMatch(Character::isISOControl)
                || !texture.getPath().startsWith("textures/") || !texture.getPath().endsWith(".png")
                || width < 4 || width > 96 || height < 4 || height > 96
                || !(hotspotX >= 0 && hotspotX <= 1 && hotspotY >= 0 && hotspotY <= 1)) {
            throw new IllegalArgumentException("Invalid cursor name, texture, size or hotspot");
        }
        boolean mirror = json.has("mirror") && json.get("mirror").getAsBoolean();
        return new Theme(name, texture, width, height, hotspotX, hotspotY, mirror);
    }

    static Theme selected() {
        return themes.get(HuhuTalkClientSettings.getCursorTheme());
    }

    public static String label() {
        Theme selected = selected();
        if (selected == null) {
            return PhoneText.tr("gui.huhutalk.cursor.dot");
        }
        return selected == FOX ? PhoneText.tr("gui.huhutalk.cursor.fox") : selected.name();
    }

    public static void cycle() {
        HuhuTalkClientSettings.setCursorTheme(nextId(themes, HuhuTalkClientSettings.getCursorTheme()));
        PhoneOverlay.requestRedraw();
    }

    static String nextId(Map<String, Theme> catalog, String current) {
        boolean useNext = !catalog.containsKey(current);
        for (String id : catalog.keySet()) {
            if (useNext) {
                return id;
            }
            useNext = id.equals(current);
        }
        return DOT;
    }
}
