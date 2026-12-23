package com.huhutalk.debug;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;
import static com.huhutalk.debug.DemoHostAcceptance.geometry;
import static com.huhutalk.debug.DemoHostAcceptance.read;

final class SpaceVisualAcceptance {
    private String originalLanguage;
    private boolean originalModern;

    void begin(Minecraft mc) {
        if (originalLanguage != null) return;
        originalLanguage = mc.getLanguageManager().getSelected();
        originalModern = HuhuTalkClientSettings.isModernChat();
        language(mc, "zh_cn");
        HuhuTalkClientSettings.setModernChat(true);
        PhoneOverlay.requestRedraw();
    }

    void restore(Minecraft mc) {
        if (originalLanguage == null) return;
        HuhuTalkClientSettings.setModernChat(originalModern);
        language(mc, originalLanguage);
        PhoneOverlay.requestRedraw();
        originalLanguage = null;
    }

    private static void language(Minecraft mc, String code) {
        var manager = mc.getLanguageManager();
        if (code.equals(manager.getSelected())) return;
        manager.setSelected(code);
        manager.onResourceManagerReload(mc.getResourceManager());
    }

    static void shot(String name, String scenario) throws Exception {
        String key = "space22-" + name;
        StyleProbe.shot(key);
        addEvidence(scenario, "style-" + key + ".png");
    }

    static Object invoke(Object target, String name, Class<?>[] types, Object... args)
            throws ReflectiveOperationException {
        var method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    static Map<String, Integer> discuss(Object page, UUID postId) throws Exception {
        int pad = geometry(page, "pad");
        int top = geometry(page, "listHeaderHeight") + pad;
        for (Object row : List.class.cast(fieldValue(page, "rows"))) {
            if (read(row, "view") instanceof PostView view && postId.equals(view.post().id())) {
                Object action = read(read(row, "actions"), "comments");
                int x = pad + geometry(action, "left") + geometry(action, "width") / 2;
                int logical = top + geometry(row, "actionTop") + geometry(page, "controlHeight") / 2;
                return clickContent(page, x, logical, "discussion");
            }
            top += geometry(row, "height") + pad;
        }
        throw new IllegalStateException("Selected post was not laid out");
    }

    // A scroll consumes this frame. Call again after rendering before clicking.
    static Map<String, Integer> clickContent(Object page, int x, int logical, String action) throws Exception {
        int view = geometry(page, "contentViewHeight");
        int offset = geometry(page, "scrollOffset");
        int y = logical - offset;
        if (y < 0 || y >= view) {
            scrollContent(page, logical - view / 2 - offset);
            if (geometry(page, "scrollOffset") == offset) {
                throw new IllegalStateException(action + " is clipped and scroll did not move");
            }
            return null;
        }
        clickPhoneLocal(x, screenTop(page) + y);
        return Map.of("x", x, "y", y);
    }

    static void scrollContent(Object page, int distance) throws Exception {
        var scroll = PhoneOverlay.class.getDeclaredMethod("handlePhoneLocalScroll",
                double.class, double.class, double.class);
        scroll.setAccessible(true);
        double speed = Number.class.cast(MaidSpacePrivacyAcceptanceDriver.invoke(page, "scrollSpeed")).doubleValue();
        if (!Boolean.TRUE.equals(scroll.invoke(null, PhoneOverlay.getPhoneWidth() / 2.0,
                screenTop(page) + geometry(page, "contentViewHeight") / 2.0, -distance / speed))) {
            throw new IllegalStateException("Space scroll was rejected");
        }
        PhoneOverlay.requestRedraw();
    }

    private static int screenTop(Object page) throws Exception {
        return geometry(page, "contentTop") + PhoneOverlay.getStatusBarHeight();
    }
}
