package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import net.minecraft.client.Minecraft;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Map;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneWorldBudgetScenario {
    static final String CHECK = "s01-s02-world-budget-phone";
    static final List<String> SHOTS = List.of("world-budget-initial", "world-budget-zero",
            "world-budget-custom", "world-budget-unlimited", "world-budget-paused",
            "world-budget-reopened", "world-budget-restored");

    private static final int CUSTOM_LIMIT = 137;

    private enum Step {
        DESKTOP, SETTINGS, AUTONOMOUS, INITIAL, ZERO, ZERO_SAVE, ZERO_READ,
        CUSTOM, CUSTOM_SAVE, CUSTOM_READ, UNLIMITED, UNLIMITED_READ,
        PAUSE, PAUSE_READ, CLOSE, REOPEN, REOPEN_READ,
        RESTORE, RESTORE_SAVE, RESTORE_MODE, RESTORE_PAUSE, RESTORED, EXIT
    }

    private Step step = Step.DESKTOP;
    private WorldPolicy original;
    private PhonePage firstPage;
    private String editValue;
    private String originalText;

    boolean tick(Minecraft mc) throws ReflectiveOperationException {
        var current = PhoneOverlay.getCurrentPage();
        switch (step) {
            case DESKTOP -> {
                if (!(current instanceof MainPage)) {
                    back();
                    return false;
                }
                var settings = MainPage.desktopSlots().stream()
                        .filter(slot -> MainPage.KEY_SETTINGS.equals(slot.key)).findFirst().orElseThrow();
                var icon = MainPage.appIconCenterScreen(settings.slot);
                require(icon != null, "Phone Settings route is missing");
                clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                step = Step.SETTINGS;
                return false;
            }
            case SETTINGS, AUTONOMOUS, REOPEN -> {
                require(current instanceof SettingsAppPage, "Autonomous model Settings hierarchy is missing at " + step);
                if (step == Step.SETTINGS) {
                    GroupPhoneSpaceParticipationScenario.settingsRow((PhonePage) current, mc.font, 1, 0);
                    step = Step.AUTONOMOUS;
                } else {
                    GroupPhoneSpaceParticipationScenario.settingsRow((PhonePage) current, mc.font, 0, 0);
                    step = step == Step.REOPEN ? Step.REOPEN_READ : Step.INITIAL;
                }
                return false;
            }
            default -> require(current instanceof PhonePage
                    && current.getClass().getSimpleName().equals("SocialSettingsPage"),
                    "Expected world autonomous settings at " + step);
        }

        var page = (PhonePage) current;
        if (field(page, "pending", Object.class) != null) return false;
        var snapshot = field(page, "snapshot", Snapshot.class);
        if (snapshot == null) {
            String status = field(page, "status", String.class);
            require(status.isEmpty(), "World setting request failed: " + status);
            return false;
        }
        require(snapshot.canEditWorld(), "Isolated world host cannot edit its world budget");
        WorldPolicy budget = snapshot.world();
        switch (step) {
            case INITIAL -> {
                firstPage = page;
                original = budget;
                record(mc, page, snapshot, 0);
                step = Step.ZERO;
            }
            case ZERO -> edit(page, 0, Step.ZERO_SAVE);
            case ZERO_SAVE -> press(page, "budget_save_limited", Step.ZERO_READ);
            case ZERO_READ -> {
                expect(budget, 0, false, original.budgetPaused());
                record(mc, page, snapshot, 1);
                step = Step.CUSTOM;
            }
            case CUSTOM -> edit(page, CUSTOM_LIMIT, Step.CUSTOM_SAVE);
            case CUSTOM_SAVE -> press(page, "budget_save_limited", Step.CUSTOM_READ);
            case CUSTOM_READ -> {
                expect(budget, CUSTOM_LIMIT, false, original.budgetPaused());
                record(mc, page, snapshot, 2);
                step = Step.UNLIMITED;
            }
            case UNLIMITED -> chooseUnlimited(page, Step.UNLIMITED_READ);
            case UNLIMITED_READ -> {
                expect(budget, CUSTOM_LIMIT, true, original.budgetPaused());
                record(mc, page, snapshot, 3);
                step = budget.budgetPaused() ? Step.PAUSE_READ : Step.PAUSE;
            }
            case PAUSE -> press(page, "budget_enabled", Step.PAUSE_READ);
            case PAUSE_READ -> {
                expect(budget, CUSTOM_LIMIT, true, true);
                record(mc, page, snapshot, 4);
                step = Step.CLOSE;
            }
            case CLOSE -> {
                back();
                step = Step.REOPEN;
            }
            case REOPEN_READ -> {
                require(page != firstPage, "World budget did not use a new settings page");
                expect(budget, CUSTOM_LIMIT, true, true);
                record(mc, page, snapshot, 5);
                step = Step.RESTORE;
            }
            case RESTORE -> edit(page, original.dailyLimit(), Step.RESTORE_SAVE);
            case RESTORE_SAVE -> press(page, "budget_save_limited", Step.RESTORE_MODE);
            case RESTORE_MODE -> {
                expect(budget, original.dailyLimit(), false, true);
                if (original.unlimited()) chooseUnlimited(page, Step.RESTORE_PAUSE);
                else step = Step.RESTORE_PAUSE;
            }
            case RESTORE_PAUSE -> {
                expect(budget, original.dailyLimit(), original.unlimited(), true);
                if (original.budgetPaused()) step = Step.RESTORED;
                else press(page, "budget_enabled", Step.RESTORED);
            }
            case RESTORED -> {
                require(original.equals(budget), "World policy was not restored exactly");
                record(mc, page, snapshot, 6);
                step = Step.EXIT;
            }
            case EXIT -> {
                back();
                return true;
            }
            default -> throw new IllegalStateException("Unexpected world budget step " + step);
        }
        return false;
    }

    private void edit(PhonePage page, int limit, Step next) throws ReflectiveOperationException {
        Object row = rows(page).stream().filter(GroupPhoneWorldBudgetScenario::isLimit).findFirst().orElseThrow();
        originalText = field(page, "limit", PhoneTextInput.class).value();
        if (click(page, row)) {
            editValue = Integer.toString(limit);
            step = next;
        }
    }

    void enterLimit(Minecraft mc) throws ReflectiveOperationException {
        require(editValue != null && mc.screen instanceof PhoneTextCaptureScreen,
                "World budget did not open the real text editor");
        var editor = mc.screen;
        editor.keyPressed(GLFW.GLFW_KEY_END, 0, 0);
        for (int i = 0; i < originalText.length(); i++) editor.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0);
        for (char character : editValue.toCharArray()) {
            require(editor.charTyped(character, 0), "World budget editor rejected numeric input");
        }
        require(editor.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null
                && editValue.equals(field(PhoneOverlay.getCurrentPage(), "limit", PhoneTextInput.class).value()),
                "World budget editor did not commit the typed number");
        editValue = null;
    }

    private void chooseUnlimited(PhonePage page, Step next) throws ReflectiveOperationException {
        var menu = field(page, "budgetMenu", PhoneDropdown.class);
        for (Object row : rows(page)) {
            if (field(row, "dropdown", PhoneDropdown.class) == menu) {
                if (GroupPhoneSpaceTimingScenario.chooseDropdown(page, menu, width() / 2,
                        field(row, "top", Integer.class), menu.preferredHeight(Minecraft.getInstance().font), 1)) {
                    step = next;
                }
                return;
            }
        }
        throw new IllegalStateException("World budget dropdown missing");
    }

    private void press(PhonePage page, String label, Step next) throws ReflectiveOperationException {
        String expected = compact(PhoneText.tr("gui.huhutalk.social." + label));
        Object row = null;
        for (Object candidate : rows(page)) {
            if (compact(rowText(candidate)).equals(expected)) {
                row = candidate;
                break;
            }
        }
        require(row != null && field(row, "action", Object.class) != null, "World budget control missing: " + label);
        if (click(page, row)) step = next;
    }

    private static List<?> rows(PhonePage page) throws ReflectiveOperationException {
        var method = page.getClass().getDeclaredMethod("layout");
        method.setAccessible(true);
        return List.class.cast(method.invoke(page));
    }

    private static boolean isLimit(Object row) {
        try {
            return field(row, "lines", List.class).isEmpty() && field(row, "dropdown", Object.class) == null;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String rowText(Object row) throws ReflectiveOperationException {
        var text = new StringBuilder();
        for (Object raw : field(row, "lines", List.class)) {
            ((FormattedCharSequence) raw).accept((index, style, codePoint) -> {
                text.appendCodePoint(codePoint);
                return true;
            });
        }
        return text.toString();
    }

    private static String compact(String text) {
        return text.replaceAll("\\s+", "");
    }

    private static boolean click(PhonePage page, Object row) throws ReflectiveOperationException {
        int center = field(row, "top", Integer.class) + field(row, "height", Integer.class) / 2;
        int x = width() / 2;
        if (field(row, "checked", Boolean.class) != null) {
            var toggle = field(page, "toggle", PhoneSwitch.class);
            x = width() - 2 * layout(page, "pad") - toggle.preferredWidth(Minecraft.getInstance().font) / 2;
        }
        return GroupPhoneSpaceTimingScenario.clickVisible(page, x, center);
    }

    private static void expect(WorldPolicy budget, int limit, boolean unlimited, boolean paused) {
        require(budget.dailyLimit() == limit && budget.unlimited() == unlimited && budget.budgetPaused() == paused,
                "Unexpected acknowledged world budget: " + budget);
    }

    private static void record(Minecraft mc, PhonePage page, Snapshot snapshot, int shot) {
        capture(page, SHOTS.get(shot), Map.of("owner", mc.player.getUUID(),
                "canEditWorld", snapshot.canEditWorld(), "worldPolicy", snapshot.world(), "usedToday", snapshot.usedToday()));
    }
}
