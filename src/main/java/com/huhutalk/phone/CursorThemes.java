package com.huhutalk.phone;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Client-only. The built-in dot has no texture. Pack IDs are relative to assets/huhutalk/cursors/. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class CursorThemes {
    private CursorThemes() {}

    record Theme(String name, ResourceLocation texture, int width, int height,
                 float hotspotX, float hotspotY, boolean mirror) {
        int width(boolean pressed) { return pressed ? Math.round(width * 8f / 9) : width; }
        int height(boolean pressed) { return pressed ? Math.round(height * 8f / 9) : height; }
    }

    private static final Theme FOX = new Theme("", ResourceLocation.parse("huhutalk:textures/gui/fox_cursor.png"),
            36, 36, 115f / 1254, 506f / 1254, true);
    private static volatile Map<String, Theme> themes = Map.of("fox", FOX);

    @SubscribeEvent
    public static void register(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) CursorThemes::reload);
    }

    private static void reload(ResourceManager manager) {
        Map<String, Theme> next = new LinkedHashMap<>();
        next.put("fox", FOX);
        var files = manager.listResources("cursors", key -> key.getNamespace().equals(HuhuTalk.MOD_ID)
                && key.getPath().endsWith(".json"));
        new TreeMap<>(files).forEach((key, resource) -> {
            String path = key.getPath();
            String id = path.substring("cursors/".length(), path.length() - ".json".length());
            try (var reader = resource.openAsReader()) {
                if (id.isBlank() || id.equals("dot")) throw new IllegalArgumentException("Reserved cursor ID");
                Theme theme = parse(JsonParser.parseReader(reader).getAsJsonObject());
                if (manager.getResource(theme.texture()).isEmpty()) throw new IllegalArgumentException("Missing texture");
                next.put(id, theme);
            } catch (Exception e) {
                HuhuTalk.LOGGER.warn("Skipping cursor {} ({})", key, e.getMessage());
            }
        });
        themes = Collections.unmodifiableMap(next);
        PhoneOverlay.requestRedraw();
    }

    static Theme parse(JsonObject json) {
        String name = json.get("name").getAsString().strip();
        ResourceLocation texture = ResourceLocation.parse(json.get("texture").getAsString());
        int w = json.get("width").getAsBigDecimal().intValueExact();
        int h = json.get("height").getAsBigDecimal().intValueExact();
        float x = json.get("hotspotX").getAsFloat();
        float y = json.get("hotspotY").getAsFloat();
        if (name.isEmpty() || name.length() > 32 || name.codePoints().anyMatch(Character::isISOControl)
                || !texture.getPath().startsWith("textures/") || !texture.getPath().endsWith(".png")
                || w < 4 || w > 96 || h < 4 || h > 96 || !(x >= 0 && x <= 1 && y >= 0 && y <= 1))
            throw new IllegalArgumentException("Invalid cursor name, texture, size or hotspot");
        return new Theme(name, texture, w, h, x, y, json.has("mirror") && json.get("mirror").getAsBoolean());
    }

    static Theme selected() {
        return themes.get(HuhuTalkClientSettings.getCursorTheme());
    }

    public static String label() {
        Theme theme = selected();
        if (theme == null) return PhoneText.tr("gui.huhutalk.cursor.dot");
        return theme == FOX ? PhoneText.tr("gui.huhutalk.cursor.fox") : theme.name();
    }

    public static void cycle() {
        var ids = themes.keySet().iterator();
        String current = HuhuTalkClientSettings.getCursorTheme();
        if (themes.containsKey(current)) {
            while (ids.hasNext() && !ids.next().equals(current)) { }
        }
        HuhuTalkClientSettings.setCursorTheme(ids.hasNext() ? ids.next() : "dot");
        PhoneOverlay.requestRedraw();
    }
}
