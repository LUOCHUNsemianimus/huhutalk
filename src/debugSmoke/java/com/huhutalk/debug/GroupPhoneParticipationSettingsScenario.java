package com.huhutalk.debug;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.phone.pages.GroupOutingPage;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupChatService.OrdinaryMode;
import com.huhutalk.network.GroupChatPayloads.Summary;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Request;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Snapshot;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.MessageListPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

final class GroupPhoneParticipationSettingsScenario {
    static final List<String> ORDINARY_SHOTS = List.of("group-ordinary-scope-initial", "group-ordinary-scope-selected",
            "group-ordinary-scope-reopened", "group-ordinary-scope-all-reopened", "group-ordinary-scope-restored");
    static final List<String> IDLE_SHOTS = List.of("group-idle-roster-initial", "group-idle-roster-selected",
            "group-idle-roster-reopened", "group-idle-roster-restored");

    private enum Stage {
        INITIAL, IDLE_INITIAL, SELECT_ORDINARY, ORDINARY_SAVED, SETTINGS_DESKTOP, SETTINGS_APP,
        PICK_GROUP, ORDINARY_REOPENED, SELECT_IDLE, IDLE_SAVED, REOPEN_PICKER, IDLE_REOPENED,
        SELECT_ALL, ALL_SAVED, REOPEN_ALL, ALL_REOPENED, RESTORE_ORDINARY, ORDINARY_RESTORED, RESTORE_IDLE, TALK_DESKTOP, INBOX, CHAT, MANAGE,
        SCHEDULING, RESTORED, DONE
    }

    private final Group group;
    private Stage stage = Stage.INITIAL;
    private Snapshot originalOrdinary;
    private Snapshot originalIdle;
    private Snapshot expectedOrdinary;
    private Snapshot expectedIdle;
    private List<Member> ordinaryMembers;
    private List<Member> idleMembers;
    private Request ordinaryRequest;
    private Request idleRequest;
    private JsonObject otherSettings;
    private Stage pickerDestination = Stage.ORDINARY_REOPENED;

    GroupPhoneParticipationSettingsScenario(Group group) {
        this.group = group;
    }

    boolean tick(Minecraft mc, IPhonePage page) throws IOException, ReflectiveOperationException {
        switch (stage) {
            case SETTINGS_DESKTOP, TALK_DESKTOP -> {
                if (!(page instanceof MainPage)) {
                    back();
                    return false;
                }
                boolean settings = stage == Stage.SETTINGS_DESKTOP;
                var slot = MainPage.desktopSlots().stream().filter(entry ->
                        (settings ? MainPage.KEY_SETTINGS : MainPage.KEY_TALK).equals(entry.key)).findFirst().orElseThrow();
                var icon = MainPage.appIconCenterScreen(slot.slot);
                require(icon != null, "Missing phone desktop icon for " + stage);
                clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                stage = settings ? Stage.SETTINGS_APP : Stage.INBOX;
                return false;
            }
            case SETTINGS_APP -> {
                if (!(page instanceof SettingsAppPage settings)) return false;
                String title = field(settings, "titleKey", String.class);
                boolean root = title.equals("gui.huhutalk.settings.title");
                require(root || title.equals("gui.huhutalk.settings.autonomous"), "Unexpected autonomous entry " + title);
                var geometry = method(SettingsAppPage.class, "layout", Font.class).invoke(settings, mc.font);
                int y = Integer.class.cast(method(SettingsAppPage.class, "rowY", geometry.getClass(), int.class, int.class)
                        .invoke(null, geometry, root ? 1 : 0, root ? 0 : 2)) + layout(settings, "rowH") / 2;
                if (clickRow(settings, y, 0, layout(settings, "scrollOffset")) && !root) stage = Stage.PICK_GROUP;
                return false;
            }
            case PICK_GROUP -> {
                if (!(page instanceof GroupChatPage picker) || !view(picker, "GROUPS")) return false;
                require(field(picker, "selectForScheduling", Boolean.class), "Missing autonomous group picker");
                int index = List.copyOf(field(picker, "groups", Map.class).keySet()).indexOf(group.id());
                if (index >= 0 && clickSchedulingRow(picker, index, width() / 2)) {
                    stage = pickerDestination;
                }
                return false;
            }
            case INBOX -> {
                if (!(page instanceof MessageListPage inbox)) return false;
                List<?> rows = field(inbox, "conversationIds", List.class);
                for (int index = 0; index < rows.size(); index++) {
                    var row = rows.get(index);
                    var summary = field(row, "group", Summary.class);
                    if (summary != null && summary.group().id().equals(group.id())) {
                        int height = layout(inbox, "itemH");
                        int offset = layout(field(inbox, "list", Object.class), "scrollOffset");
                        if (clickRow(inbox, index * height + height / 2, 0, offset)) stage = Stage.CHAT;
                        break;
                    }
                }
                return false;
            }
            case CHAT, MANAGE, SCHEDULING -> {
                if (!(page instanceof GroupChatPage chat)) return false;
                if (stage == Stage.CHAT) {
                    if (!view(chat, "CHAT") || !field(chat, "historyLoaded", Boolean.class)) return false;
                    requireGroup(chat);
                    click(width() - layout(chat, "rowHeight") / 2, layout(chat, "topBarHeight") / 2);
                    stage = Stage.MANAGE;
                } else if (field(chat, "optionsLoaded", Boolean.class)
                        && clickGroupSetting(chat, stage == Stage.MANAGE ? "manage" : "scheduling")) {
                    stage = stage == Stage.MANAGE ? Stage.SCHEDULING : Stage.RESTORED;
                }
                return false;
            }
            case REOPEN_PICKER, REOPEN_ALL -> {
                back();
                pickerDestination = stage == Stage.REOPEN_PICKER ? Stage.IDLE_REOPENED : Stage.ALL_REOPENED;
                stage = Stage.PICK_GROUP;
                return false;
            }
            default -> { }
        }

        if (!(page instanceof GroupChatPage settings) || !view(settings, "SCHEDULING")) return false;
        requireGroup(settings);
        if (field(settings, "pendingOrdinary", Request.class) != null
                || field(settings, "pendingIdleRoster", Request.class) != null) return false;
        var ordinary = field(settings, "ordinarySnapshot", Snapshot.class);
        var idle = field(settings, "idleRoster", Snapshot.class);
        if (ordinary == null || idle == null) return false;
        require(ordinary.canEdit() && idle.canEdit(), "Group owner cannot edit both participation lists");

        var document = JsonParser.parseString(Files.readString(world(mc.getSingleplayerServer())
                .resolve("huhutalk_group_scheduling.json"))).getAsJsonObject();
        var ordinaryStored = entry(document, "ordinaryParticipation");
        var idleStored = entry(document, "idleParticipation");
        document.remove("ordinaryParticipation");
        document.remove("idleParticipation");
        if (otherSettings == null) otherSettings = document;
        require(otherSettings.equals(document), "Participation editing changed other scheduling settings");
        verifyStored(ordinary, ordinaryStored);
        verifyStored(idle, idleStored);

        switch (stage) {
            case INITIAL -> {
                originalOrdinary = expectedOrdinary = ordinary;
                originalIdle = expectedIdle = idle;
                require(idle.mode() == OrdinaryMode.ALL, "Expected default unattended roster");
                var maids = group.members().stream().filter(member -> member.actor().kind() == Kind.MAID).toList();
                require(maids.size() >= 2, "The phone group needs two named maid members");
                ordinaryMembers = maids.subList(0, 2);
                idleMembers = List.of(maids.getLast());
                require(!ordinaryMembers.getFirst().name().equals(idleMembers.getFirst().name()),
                        "Phone fixture needs distinguishable member names");
                shot(settings, false, ORDINARY_SHOTS.get(0), ordinary, idle, null, Stage.IDLE_INITIAL);
            }
            case IDLE_INITIAL -> shot(settings, true, IDLE_SHOTS.get(0), ordinary, idle, null, Stage.SELECT_ORDINARY);
            case SELECT_ORDINARY -> edit(settings, false, ordinary, OrdinaryMode.SELECTED, ordinaryMembers, Stage.ORDINARY_SAVED);
            case ORDINARY_SAVED -> {
                verifySave(ordinary, ordinaryRequest);
                require(expectedIdle.equals(idle), "Ordinary save changed the unattended roster");
                expectedOrdinary = ordinary;
                shot(settings, false, ORDINARY_SHOTS.get(1), ordinary, idle, ordinaryRequest, Stage.SETTINGS_DESKTOP);
            }
            case ORDINARY_REOPENED -> {
                verifyReadback(ordinary, idle);
                shot(settings, false, ORDINARY_SHOTS.get(2), ordinary, idle, null, Stage.SELECT_IDLE);
            }
            case SELECT_IDLE -> edit(settings, true, idle, OrdinaryMode.SELECTED, idleMembers, Stage.IDLE_SAVED);
            case IDLE_SAVED -> {
                verifySave(idle, idleRequest);
                require(expectedOrdinary.equals(ordinary), "Unattended save changed the ordinary scope");
                expectedIdle = idle;
                shot(settings, true, IDLE_SHOTS.get(1), ordinary, idle, idleRequest, Stage.REOPEN_PICKER);
            }
            case IDLE_REOPENED -> {
                verifyReadback(ordinary, idle);
                shot(settings, true, IDLE_SHOTS.get(2), ordinary, idle, null, Stage.SELECT_ALL);
            }
            case SELECT_ALL -> edit(settings, false, ordinary, OrdinaryMode.ALL, List.of(), Stage.ALL_SAVED);
            case ALL_SAVED -> {
                verifySave(ordinary, ordinaryRequest);
                require(expectedIdle.equals(idle), "Ordinary ALL changed the unattended roster");
                expectedOrdinary = ordinary;
                stage = Stage.REOPEN_ALL;
            }
            case ALL_REOPENED -> {
                verifyReadback(ordinary, idle);
                shot(settings, false, ORDINARY_SHOTS.get(3), ordinary, idle, ordinaryRequest, Stage.RESTORE_ORDINARY);
            }
            case RESTORE_ORDINARY -> {
                if (originalOrdinary.mode() == OrdinaryMode.ALL) stage = Stage.ORDINARY_RESTORED;
                else edit(settings, false, ordinary, originalOrdinary.mode(), group.members().stream()
                        .filter(member -> originalOrdinary.selected().contains(member.actor().id())).toList(),
                        Stage.ORDINARY_RESTORED);
            }
            case ORDINARY_RESTORED -> {
                verifySave(ordinary, ordinaryRequest);
                require(expectedIdle.equals(idle), "Ordinary restore changed the unattended roster");
                expectedOrdinary = ordinary;
                shot(settings, false, ORDINARY_SHOTS.get(4), ordinary, idle, ordinaryRequest, Stage.RESTORE_IDLE);
            }
            case RESTORE_IDLE -> edit(settings, true, idle, originalIdle.mode(), List.of(), Stage.TALK_DESKTOP);
            case RESTORED -> {
                verifySave(idle, idleRequest);
                require(expectedOrdinary.equals(ordinary), "Unattended restore changed the ordinary scope");
                shot(settings, true, IDLE_SHOTS.get(3), ordinary, idle, idleRequest, Stage.DONE);
            }
            case DONE -> { return true; }
            default -> throw new IllegalStateException("Unexpected participation step " + stage);
        }
        return false;
    }

    private void edit(GroupChatPage page, boolean idle, Snapshot before, OrdinaryMode mode,
            List<Member> members, Stage next) throws ReflectiveOperationException {
        String prefix = idle ? "idleRoster" : "ordinary";
        var draft = field(page, prefix + "Mode", OrdinaryMode.class);
        if (draft != mode) {
            chooseMode(page, idle, mode);
            return;
        }
        var selected = field(page, idle ? "idleRosterSelected" : "ordinarySelected", java.util.Set.class);
        var ids = members.stream().map(member -> member.actor().id()).toList();
        if (mode == OrdinaryMode.SELECTED) {
            for (var member : group.members()) {
                if (member.actor().kind() != Kind.MAID) continue;
                UUID id = member.actor().id();
                boolean chosen = selected.contains(id);
                if (chosen != ids.contains(id)) {
                    clickAction(page, idle, label(chosen ? "ordinary_member_selected" : "ordinary_member_available",
                            member.name(), label(before.eligible().contains(id) ? "ordinary_eligible" : "ordinary_ineligible")));
                    return;
                }
            }
        }
        if (!clickAction(page, idle, label("ordinary_save"))) return;
        var request = field(page, idle ? "pendingIdleRoster" : "pendingOrdinary", Request.class);
        require(request != null && request.group().equals(group.id()) && request.change() != null
                && request.change().expectedVersion() == before.version() && request.change().mode() == mode
                && request.change().selected().equals(ids), "Phone sent an unexpected participation request");
        if (idle) idleRequest = request;
        else ordinaryRequest = request;
        stage = next;
    }

    private static void chooseMode(GroupChatPage page, boolean idle, OrdinaryMode mode)
            throws ReflectiveOperationException {
        var menu = field(page, idle ? "idleMenu" : "ordinaryMenu", PhoneDropdown.class);
        var rows = rows(page);
        for (int index = 0; index < rows.size(); index++) {
            if (field(rows.get(index), "menu", PhoneDropdown.class) != menu) continue;
            int height = layout(page, "rowHeight");
            int top = layout(page, "rowsTop") + (firstRow(page) + index) * height;
            if (top - layout(page, "scrollOffset") < layout(page, "rowsTop")) {
                positionScheduling(page, firstRow(page) + index);
                return;
            }
            int option = idle ? mode == OrdinaryMode.ALL ? 0 : 1 : mode.ordinal();
            GroupPhoneSpaceTimingScenario.chooseDropdown(page, menu, width() / 2, top, height, option);
            return;
        }
        throw new IllegalStateException("Expected a participation dropdown");
    }

    private boolean clickAction(GroupChatPage page, boolean idle, String text) throws ReflectiveOperationException {
        var rows = rows(page);
        int start = idle ? ordinaryRows(page) : 0;
        int end = idle ? rows.size() : ordinaryRows(page);
        for (int index = start; index < end; index++) {
            var row = rows.get(index);
            if (text.equals(field(row, "text", String.class)) && field(row, "click", Runnable.class) != null) {
                int x = field(row, "checked", Boolean.class) == null ? width() / 2 : groupScheduleSwitchCenter(page);
                return clickSchedulingRow(page, firstRow(page) + index, x);
            }
        }
        throw new IllegalStateException("Missing participation action at " + stage + " for " + text);
    }

    private void shot(GroupChatPage page, boolean idleSection, String name, Snapshot ordinary,
            Snapshot idle, Request request, Stage next) throws ReflectiveOperationException {
        if (!positionScheduling(page, firstRow(page) + (idleSection ? ordinaryRows(page) : 0))) return;
        var details = new LinkedHashMap<String, Object>();
        details.put("group", group.id());
        details.put("entry", stage == Stage.INITIAL || stage == Stage.IDLE_INITIAL || stage == Stage.ORDINARY_SAVED
                || stage == Stage.RESTORED ? "group-settings" : "autonomous-settings");
        details.put("ordinary", ordinary);
        details.put("idleRoster", idle);
        details.put("members", group.members().stream()
                .map(member -> Map.of("id", member.actor().id(), "name", member.name())).toList());
        if (request != null) details.put("request", request);
        capture(page, name, details);
        stage = next;
    }

    private static List<?> rows(GroupChatPage page) throws ReflectiveOperationException {
        return List.class.cast(method(GroupChatPage.class, "schedulingParticipationRows").invoke(page));
    }

    private static int ordinaryRows(GroupChatPage page) throws ReflectiveOperationException {
        return List.class.cast(method(GroupChatPage.class, "ordinaryRows").invoke(page)).size();
    }

    private static int firstRow(GroupChatPage page) throws ReflectiveOperationException {
        int outing = Boolean.TRUE.equals(method(GroupOutingPage.class, "available").invoke(null)) ? 1 : 0;
        return outing + layout(page, "historyRows") + layout(page, "autonomyRows") + layout(page, "textProfileRows");
    }

    private void verifyReadback(Snapshot ordinary, Snapshot idle) {
        require(expectedOrdinary.equals(ordinary) && expectedIdle.equals(idle),
                "Reopening group settings changed a participation snapshot");
    }

    private static void verifySave(Snapshot snapshot, Request request) {
        var change = request.change();
        require(snapshot.version() == change.expectedVersion() + 1 && snapshot.mode() == change.mode()
                && snapshot.selected().equals(change.selected()), "Participation save did not apply the requested scope");
    }

    private JsonObject entry(JsonObject document, String key) {
        var entries = document.getAsJsonObject(key);
        return entries == null ? null : entries.getAsJsonObject(group.id().toString());
    }

    private static void verifyStored(Snapshot snapshot, JsonObject stored) {
        if (snapshot.version() == 0) {
            require(stored == null, "Version zero unexpectedly has a stored participation scope");
            return;
        }
        require(stored != null && stored.get("version").getAsLong() == snapshot.version()
                && stored.get("mode").getAsString().equals(snapshot.mode().name())
                && stored.getAsJsonArray("selected").asList().stream()
                .map(id -> UUID.fromString(id.getAsString())).toList().equals(snapshot.selected()),
                "Persisted participation differs from the applied snapshot");
    }

    private void requireGroup(GroupChatPage page) throws ReflectiveOperationException {
        require(group.id().equals(field(page, "group", Group.class).id()), "Wrong group on phone");
    }

    private static boolean view(GroupChatPage page, String view) throws ReflectiveOperationException {
        return view.equals(field(page, "view", Enum.class).name());
    }

    private static boolean clickRow(PhonePage page, int logicalY, int top, int offset) throws ReflectiveOperationException {
        int bottom = layout(page, "contentViewHeight");
        int y = logicalY - offset;
        if (y < top || y >= bottom) {
            scroll(page, top, bottom, y < top ? 1 : -1);
            return false;
        }
        clickContent(page, width() / 2, y);
        return true;
    }

    private static String label(String key, Object... args) {
        return Component.translatable("gui.huhutalk.group_chat." + key, args).getString();
    }
}
