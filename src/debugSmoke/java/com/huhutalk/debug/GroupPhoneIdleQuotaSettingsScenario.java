package com.huhutalk.debug;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.network.GroupAutonomyPayloads.IdleSnapshot;
import com.huhutalk.network.GroupAutonomyPayloads.IdleSource;
import com.huhutalk.network.GroupChatPayloads.Summary;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.MessageListPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

final class GroupPhoneIdleQuotaSettingsScenario {
    private static final TextProfile NORMAL = new TextProfile(1, 1);
    private static final TextProfile IDLE = new TextProfile(2, 2);
    private enum Stage {
        INITIAL, NORMAL_EDIT, NORMAL_SAVED, IDLE_EDIT, SAVED, DESKTOP, SETTINGS, AUTONOMOUS,
        PICKER, REOPENED, CANCEL_EDIT, CANCEL_REOPEN, CANCELLED, RESTORE, RESTORED,
        RETURN_DESKTOP, TALK, INBOX, CHAT, MANAGE, SCHEDULING, FALLBACK, NORMAL_RESTORE, CLEAN, SPONSOR_CONFIGURE, SPONSOR_PICKER, SPONSOR_CLEAN
    }

    private final Group group;
    private final GroupPhoneSponsorSourceScenario sponsor;
    private boolean sponsorRouting;
    private final List<String> receipts = new ArrayList<>();
    private Stage stage = Stage.INITIAL;
    private TextProfileSnapshot originalText;
    private IdleSnapshot originalIdle;
    private Object originalAutonomy;
    private Object originalScheduling;
    private JsonObject originalOtherSettings;

    GroupPhoneIdleQuotaSettingsScenario(Group group, GroupPhoneSponsorSourceScenario sponsor) {
        this.group = group;
        this.sponsor = sponsor;
    }

    void startSponsor() {
        sponsorRouting = true;
        stage = Stage.SPONSOR_CONFIGURE;
    }

    List<String> receipts() {
        return List.copyOf(receipts);
    }

    boolean tick(Minecraft mc, IPhonePage current) throws IOException, ReflectiveOperationException {
        switch (stage) {
            case SPONSOR_CONFIGURE -> {
                if (sponsor.configure(mc, current)) stage = Stage.DESKTOP;
                return false;
            }
            case SPONSOR_PICKER -> {
                if (sponsor.observe(mc, requireGroup(PhonePage.class.cast(current)), true, "autonomous-ready"))
                    stage = Stage.RETURN_DESKTOP;
                return false;
            }
            case SPONSOR_CLEAN -> {
                return sponsor.restore(mc, current);
            }
            case DESKTOP, RETURN_DESKTOP -> {
                if (current instanceof MainPage) stage = stage == Stage.DESKTOP ? Stage.SETTINGS : Stage.TALK;
                else back();
                return false;
            }
            case SETTINGS, TALK -> {
                var slot = MainPage.desktopSlots().stream().filter(entry ->
                        (stage == Stage.SETTINGS ? MainPage.KEY_SETTINGS : MainPage.KEY_TALK).equals(entry.key))
                        .findFirst().orElseThrow();
                var icon = MainPage.appIconCenterScreen(slot.slot);
                clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                stage = stage == Stage.SETTINGS ? Stage.AUTONOMOUS : Stage.INBOX;
                return false;
            }
            default -> { }
        }
        if (!(current instanceof PhonePage page)) return false;
        switch (stage) {
            case AUTONOMOUS -> {
                require(page instanceof SettingsAppPage, "Settings icon did not open Settings");
                String title = field(page, "titleKey", String.class);
                boolean root = title.equals("gui.huhutalk.settings.title");
                require(root || title.equals("gui.huhutalk.settings.autonomous"), "Unexpected Settings page " + title);
                int section = root ? 1 : 0;
                int row = root ? 0 : 2;
                var font = method(PhonePage.class, "font").invoke(page);
                var geometry = method(page.getClass(), "layout", net.minecraft.client.gui.Font.class).invoke(page, font);
                int y = (Integer) method(page.getClass(), "rowY", geometry.getClass(), int.class, int.class)
                        .invoke(null, geometry, section, row) + layout(page, "rowH") / 2;
                if (clickRow(page, y, 0, layout(page, "scrollOffset")) && !root) stage = Stage.PICKER;
                return false;
            }
            case PICKER, CANCEL_REOPEN -> {
                require(page instanceof GroupChatPage && field(page, "selectForScheduling", Boolean.class),
                        "Autonomous settings did not open the production group picker");
                var groups = new ArrayList<>(field(page, "groups", Map.class).values());
                for (int i = 0; i < groups.size(); i++) {
                    if (groups.get(i) instanceof Group candidate && candidate.id().equals(group.id())) {
                        int top = layout(page, "rowsTop");
                        int height = layout(page, "rowHeight");
                        if (clickRow(page, top + i * height + height / 2, top, layout(page, "scrollOffset"))) {
                            stage = sponsorRouting ? Stage.SPONSOR_PICKER
                                    : stage == Stage.PICKER ? Stage.REOPENED : Stage.CANCELLED;
                        }
                        break;
                    }
                }
                return false;
            }
            case INBOX -> {
                require(page instanceof MessageListPage, "Talk icon did not open the phone inbox");
                List<?> rows = field(page, "conversationIds", List.class);
                for (int i = 0; i < rows.size(); i++) {
                    Object row = rows.get(i);
                    if (method(row.getClass(), "group").invoke(row) instanceof Summary summary
                            && summary.group().id().equals(group.id())) {
                        int height = layout(page, "itemH");
                        if (clickRow(page, i * height + height / 2, 0,
                                layout(field(page, "list", Object.class), "scrollOffset"))) stage = Stage.CHAT;
                        break;
                    }
                }
                return false;
            }
            case CHAT, MANAGE, SCHEDULING -> {
                var groupPage = requireGroup(page);
                if (stage == Stage.CHAT) {
                    click(width() - layout(page, "rowHeight") / 2, layout(page, "topBarHeight") / 2);
                    stage = Stage.MANAGE;
                } else if (stage == Stage.MANAGE && !field(page, "optionsLoaded", Boolean.class)) {
                    return false;
                } else if (clickGroupSetting(groupPage, stage == Stage.MANAGE ? "manage" : "scheduling")) {
                    stage = stage == Stage.MANAGE ? Stage.SCHEDULING
                            : sponsorRouting ? Stage.SPONSOR_CLEAN : Stage.FALLBACK;
                }
                return false;
            }
            default -> { }
        }

        var settings = requireGroup(page);
        require("SCHEDULING".equals(field(settings, "view", Enum.class).name()), "Expected the production scheduling page");
        if (field(settings, "pendingTextScheduling", Object.class) != null
                || field(settings, "pendingIdleQuota", Object.class) != null
                || field(settings, "pendingAutonomy", Object.class) != null
                || field(settings, "pending", Object.class) != null) return false;
        var text = field(settings, "textSnapshot", TextProfileSnapshot.class);
        var idle = field(settings, "idleQuotaSnapshot", IdleSnapshot.class);
        var autonomy = field(settings, "autonomySnapshot", Object.class);
        var scheduling = field(settings, "savedScheduling", Object.class);
        if (text == null || idle == null || autonomy == null || scheduling == null) return false;
        require(field(settings, "idleQuotaEditable", Boolean.class) && field(settings, "textCanEdit", Boolean.class),
                "Actual group owner could not edit both quotas");
        int idleRows = layout(settings, "idleQuotaRows");
        int first = layout(settings, "rowCount") - idleRows;
        require(first >= 0 && idleRows == 9, "Expected the complete idle quota section at the end");
        var otherSettings = readOtherSettings(mc);
        if (originalOtherSettings == null) originalOtherSettings = otherSettings;
        require(originalOtherSettings.equals(otherSettings), "Quota editing changed other persisted group settings");
        int pad = layout(settings, "pad");
        int width = layout(settings, "rowWidth");
        switch (stage) {
            case INITIAL -> {
                originalText = text;
                originalIdle = idle;
                originalAutonomy = autonomy;
                originalScheduling = scheduling;
                require(idle.source() != IdleSource.IDLE_OVERRIDE, "Fresh group already has an idle override");
                if (observe(mc, settings, first, text, idle, "initial", null)) stage = Stage.NORMAL_EDIT;
            }
            case NORMAL_EDIT -> {
                if (NORMAL.equals(text.profile())) stage = Stage.NORMAL_SAVED;
                else if (edit(settings, false, first, NORMAL)
                        && clickTextProfileRow(settings, 7, pad + width / 4)) stage = Stage.NORMAL_SAVED;
            }
            case NORMAL_SAVED -> {
                require(NORMAL.equals(text.profile()), "Ordinary 1/1 save did not return its receipt");
                if (observe(mc, settings, first, text, idle, "normal-saved", null)) stage = Stage.IDLE_EDIT;
            }
            case IDLE_EDIT -> {
                if (edit(settings, true, first, IDLE)
                        && clickSchedulingRow(settings, first + 8, pad + width / 4)) stage = Stage.SAVED;
            }
            case SAVED, REOPENED, CANCELLED -> {
                require(NORMAL.equals(text.profile()) && IDLE.equals(idle.profile())
                                && idle.source() == IdleSource.IDLE_OVERRIDE,
                        "Expected independent 1/1 and 2/2 at " + stage + ", got " + text + " and " + idle);
                String receipt = switch (stage) {
                    case SAVED -> "saved";
                    case REOPENED -> "reopened";
                    default -> "cancelled";
                };
                if (stage == Stage.REOPENED && !sponsor.observeDisabledPicker(mc, settings)) return false;
                if (observe(mc, settings, first, text, idle, receipt, IDLE)) {
                    stage = switch (stage) {
                        case SAVED -> Stage.DESKTOP;
                        case REOPENED -> Stage.CANCEL_EDIT;
                        default -> Stage.RESTORE;
                    };
                }
            }
            case CANCEL_EDIT -> {
                if (edit(settings, true, first, NORMAL)) {
                    verifyOverride(mc, "groupIdleTextOverrides", IDLE);
                    back();
                    stage = Stage.CANCEL_REOPEN;
                }
            }
            case RESTORE -> {
                if (clickSchedulingRow(settings, first + 8, pad + 3 * width / 4)) stage = Stage.RESTORED;
            }
            case RESTORED, FALLBACK -> {
                require(NORMAL.equals(text.profile()) && NORMAL.equals(idle.profile())
                                && idle.source() == IdleSource.TEXT_FALLBACK,
                        "Idle restore did not return the ordinary 1/1 fallback at " + stage);
                if (observe(mc, settings, first, text, idle,
                        stage == Stage.RESTORED ? "restored" : "first-entry-fallback", null)) {
                    stage = stage == Stage.RESTORED ? Stage.RETURN_DESKTOP : Stage.NORMAL_RESTORE;
                }
            }
            case NORMAL_RESTORE -> {
                if (originalText.equals(text)) stage = Stage.CLEAN;
                else if (originalText.source() != TextProfileSource.GROUP_OVERRIDE) {
                    if (clickTextProfileRow(settings, 7, pad + 3 * width / 4)) stage = Stage.CLEAN;
                } else if (edit(settings, false, first, originalText.profile())
                        && clickTextProfileRow(settings, 7, pad + width / 4)) stage = Stage.CLEAN;
            }
            case CLEAN -> {
                require(originalText.equals(text) && originalIdle.equals(idle), "Original scheduling sources were not restored");
                return observe(mc, settings, first, text, idle, "cleanup", null);
            }
            default -> throw new IllegalStateException("Unexpected idle quota stage " + stage);
        }
        return false;
    }

    private GroupChatPage requireGroup(PhonePage page) throws ReflectiveOperationException {
        require(page instanceof GroupChatPage && group.id().equals(field(page, "group", Group.class).id()),
                "Phone opened a different group");
        return GroupChatPage.class.cast(page);
    }

    private static boolean clickRow(PhonePage page, int logicalY, int top, int offset)
            throws ReflectiveOperationException {
        int y = logicalY - offset;
        int bottom = layout(page, "contentViewHeight");
        if (y < top || y >= bottom) {
            scroll(page, top, bottom, y < top ? 1 : -1);
            return false;
        }
        clickContent(page, width() / 2, y);
        return true;
    }

    private static boolean edit(GroupChatPage page, boolean idle, int first, TextProfile target)
            throws ReflectiveOperationException {
        var draft = field(page, idle ? "idleQuotaDraft" : "textDraft", TextProfile.class);
        if (target.equals(draft)) return true;
        boolean participants = draft.participants() != target.participants();
        boolean increase = participants ? draft.participants() < target.participants()
                : draft.repliesPerParticipant() < target.repliesPerParticipant();
        int pad = layout(page, "pad");
        int x = increase ? pad + layout(page, "rowWidth") - 2 : pad + 2;
        int row = participants ? 0 : 1;
        if (idle) clickSchedulingRow(page, first + 6 + row, x);
        else clickTextProfileRow(page, 5 + row, x);
        return false;
    }

    private boolean observe(Minecraft mc, GroupChatPage page, int first, TextProfileSnapshot text,
                            IdleSnapshot idle, String name, TextProfile storedIdle)
            throws IOException, ReflectiveOperationException {
        verifyOverride(mc, "groupIdleTextOverrides", storedIdle);
        verifyOverride(mc, "groupTextOverrides", text.source() == TextProfileSource.GROUP_OVERRIDE ? text.profile() : null);
        require(originalAutonomy.equals(field(page, "autonomySnapshot", Object.class))
                        && originalScheduling.equals(field(page, "savedScheduling", Object.class)),
                "Quota editing changed other group scheduling");
        if (!positionScheduling(page, first)) return false;
        int top = layout(page, "rowsTop") + first * layout(page, "rowHeight") - layout(page, "scrollOffset");
        int bottom = top + layout(page, "idleQuotaRows") * layout(page, "rowHeight");
        require(top >= layout(page, "rowsTop") && bottom <= layout(page, "contentViewHeight"),
                "Idle quota section was clipped");
        var profile = idle.profile();
        List<String> idleLabels = List.of(
                label("idle_quota_title"),
                label(switch (idle.source()) {
                    case IDLE_OVERRIDE -> "idle_quota_override";
                    case TEXT_FALLBACK -> "idle_quota_fallback";
                    case LEGACY_SINGLE -> "idle_quota_legacy";
                }),
                label("idle_quota_n", profile == null ? 1 : profile.participants()),
                label("idle_quota_r", profile == null ? 1 : profile.repliesPerParticipant()),
                label(idle.disabled() ? "idle_quota_disabled" : !idle.enabled() ? "idle_quota_off"
                        : profile != null && profile.participants() == 0 ? "idle_quota_zero" : "idle_quota_on"),
                label("idle_quota_restore_hint"));
        List<String> textLabels = List.of(
                label("text_profile_applied_n", text.profile().participants()),
                label("text_profile_applied_r", text.profile().repliesPerParticipant()));
        var font = Font.class.cast(method(PhonePage.class, "font").invoke(page));
        int available = layout(page, "rowWidth") - layout(page, "pad") - PhoneText.px(4);
        for (var rowLabels : List.of(idleLabels, textLabels)) {
            for (String value : rowLabels) {
                require(!value.isBlank() && !value.startsWith("gui.huhutalk.group_chat.")
                                && value.equals(PhoneText.truncate(font, value, available, PhoneText.scale(0.85f))),
                        "Scheduling label is missing or clipped: " + value);
            }
        }
        String receipt = "g03-idle-quota-" + name;
        capture(page, receipt, Map.of("group", group.id(), "name", group.name(), "text", text, "idle", idle,
                "autonomy", originalAutonomy, "scheduling", originalScheduling, "visibleRows", List.of(top, bottom),
                "locale", mc.getLanguageManager().getSelected(),
                "idleLabels", idleLabels, "textLabels", textLabels));
        receipts.add(receipt);
        return true;
    }

    private JsonObject readOtherSettings(Minecraft mc) throws IOException {
        var file = world(mc.getSingleplayerServer()).resolve("huhutalk_group_scheduling.json");
        var document = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        for (String key : List.of("groupTextOverrides", "groupIdleTextOverrides")) {
            var overrides = document.getAsJsonObject(key);
            if (overrides != null) overrides.remove(group.id().toString());
        }
        for (String key : List.of("groupOverrides", "groupTextOverrides", "groupAutonomyOverrides",
                "groupGreetingOverrides", "groupIdleTextOverrides")) {
            var overrides = document.getAsJsonObject(key);
            if (overrides != null && overrides.size() == 0) document.remove(key);
        }
        return document;
    }

    private static String label(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.group_chat." + key, args);
    }
}
