package com.huhutalk.debug;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;

import java.util.List;

import static com.huhutalk.debug.DemoHostAcceptance.geometry;

/** Optional read-only captures on the real phone surface. */
final class RestSettingsVisual {
    private static final List<String> PAGES = List.of("SettingsAppPage", "VisionModelSettingsPage",
            "SocialSettingsPage", "SpacePrivacySettingsPage", "MaidSocialSettingsPickerPage",
            "PhoneCasePickerPage", "DesktopIconPage", "autonomous");
    private final Minecraft mc;
    private final IPhonePage origin;
    private final String mode;
    private String originalLanguage;
    private boolean originalStyle;
    private final long started = System.nanoTime();
    private long at;
    private int step;
    private IPhonePage page;

    RestSettingsVisual(Minecraft mc, IPhonePage origin, String mode) {
        this.mc = mc;
        this.origin = origin;
        this.mode = mode;
    }

    long elapsed() { return System.nanoTime() - started; }

    boolean frame(boolean settled) throws Exception {
        if (elapsed() >= 35_000_000_000L) throw new IllegalStateException("rest settings timeout");
        if (!settled || (at != 0 && System.nanoTime() - at < 700_000_000L)) return false;
        if (step == 0) {
            if (mc.getSingleplayerServer() == null) throw new IllegalStateException("isolated local server required");
            originalLanguage = mc.getLanguageManager().getSelected();
            originalStyle = HuhuTalkClientSettings.isModernChat();
            language("zh_cn");
            style(true);
            PhoneOverlay.openSettingsDrawer();
            page = PhoneOverlay.getCurrentPage();
            if (!PhoneOverlay.isSettingsDrawer(page)) throw new IllegalStateException("settings drawer did not open");
        } else if (step == 1) {
            requirePage();
            shot("drawer-top");
            style(false);
        } else if (step == 2) {
            requirePage();
            shot("drawer-classic");
            style(true);
        } else if (step == 3) {
            requirePage();
            SpaceVisualAcceptance.scrollContent(page, geometry(page, "maxScroll") / 2 - geometry(page, "scrollOffset"));
        } else if (step == 4) {
            requirePage();
            shot("drawer-mid");
            int before = geometry(page, "scrollOffset");
            SpaceVisualAcceptance.scrollContent(page, 100000);
            int after = geometry(page, "scrollOffset");
            if (after <= before || after != geometry(page, "maxScroll"))
                throw new IllegalStateException("settings drawer did not scroll to bottom");
        } else if (step == 5) {
            requirePage();
            shot("drawer-bottom");
            PhoneOverlay.popPage();
            page = null;
        } else if (step == 6) {
            requireOrigin();
            page = create("SettingsAppPage");
            PhoneOverlay.pushPage(page);
        } else if (step == 7) {
            requirePage();
            shot("directory");
            style(false);
        } else if (step == 8) {
            requirePage();
            shot("directory-classic");
            style(true);
            PhoneOverlay.popPage();
            page = null;
        } else {
            int index = (step - 9) / 2 + 1;
            if (index >= PAGES.size()) {
                requireOrigin();
                close();
                return true;
            }
            if ((step - 9) % 2 == 0) {
                requireOrigin();
                page = create(PAGES.get(index));
                PhoneOverlay.pushPage(page);
            } else {
                requirePage();
                shot(PAGES.get(index).equals("autonomous") ? "autonomous" : PAGES.get(index));
                PhoneOverlay.popPage();
                page = null;
            }
        }
        step++;
        at = System.nanoTime();
        PhoneOverlay.requestRedraw();
        return false;
    }

    private IPhonePage create(String name) throws Exception {
        Class<?> type = Class.forName("com.huhutalk.phone.pages." + (name.equals("autonomous") ? "SettingsAppPage" : name));
        if (name.equals("autonomous")) {
            var field = type.getDeclaredField("AUTONOMOUS_SECTIONS");
            field.setAccessible(true);
            var constructor = type.getDeclaredConstructor(String.class, List.class);
            constructor.setAccessible(true);
            return (IPhonePage) constructor.newInstance("gui.huhutalk.settings.autonomous", field.get(null));
        }
        var constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        return (IPhonePage) constructor.newInstance();
    }

    private void shot(String name) throws Exception { StyleProbe.shot("rest-" + mode + "-" + name); }
    private void requirePage() {
        if (PhoneOverlay.getCurrentPage() != page) throw new IllegalStateException("rest settings page changed");
    }
    private void requireOrigin() {
        if (PhoneOverlay.getCurrentPage() != origin) throw new IllegalStateException("rest settings return failed");
    }
    private void language(String code) {
        var manager = mc.getLanguageManager();
        if (!code.equals(manager.getSelected())) {
            manager.setSelected(code);
            manager.onResourceManagerReload(mc.getResourceManager());
        }
    }
    private void style(boolean modern) throws ReflectiveOperationException {
        var field = HuhuTalkClientSettings.class.getDeclaredField("modernChat");
        field.setAccessible(true);
        field.setBoolean(null, modern);
        PhoneOverlay.requestRedraw();
    }
    void close() {
        if (page != null && PhoneOverlay.getCurrentPage() == page) PhoneOverlay.popPage();
        page = null;
        if (originalLanguage != null) {
            try {
                style(originalStyle);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("restore rest settings style", failure);
            } finally {
                language(originalLanguage);
                originalLanguage = null;
            }
        }
    }
}
