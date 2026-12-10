package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.network.SpaceParticipationPayloads.Result;
import com.huhutalk.network.SpaceParticipationPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

final class GroupPhoneSpaceParticipationScenario {
    static final String CHECK = "space-participation-mode-readback";
    static final List<String> SHOTS = List.of("participation-before-save", "participation-off",
            "participation-all", "participation-selector", "participation-after-save",
            "participation-reopened", "participation-restored");

    private enum Step {
        DESKTOP, SETTINGS, AUTONOMOUS, READ, SAVE_OFF, OFF, SAVE_ALL, ALL,
        OPEN_CANCEL, CANCEL_SELECT, CANCEL_READY, CANCEL_DONE,
        OPEN_SELECTOR, SELECT_SELECT, SELECT_READY, SUBMIT_SELECTED, SAVE_SELECTED, SELECTED,
        BACK, REOPEN, READBACK, RESTORE, RESTORED, DONE
    }

    private Step step = Step.DESKTOP;
    private UUID exchange;
    /** 本轮名单要切换的联系人；固定世界没有合资格联系人时为 null，用真实空名单验证。 */
    private String chosen;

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
                clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                step = Step.SETTINGS;
            }
            case SETTINGS -> {
                require(current instanceof SettingsAppPage, "Desktop settings did not open");
                settingsRow((PhonePage) current, mc.font, 1, 0);
                step = Step.AUTONOMOUS;
            }
            case AUTONOMOUS, REOPEN -> {
                require(current instanceof SettingsAppPage, "Autonomous scheduling settings did not open");
                settingsRow((PhonePage) current, mc.font, 0, 1);
                step = step == Step.REOPEN ? Step.READBACK : Step.READ;
            }
            case DONE -> {
                return true;
            }
            case OPEN_CANCEL, OPEN_SELECTOR -> {
                var page = settingsPage(current, step);
                if (!ready(page)) return false;
                accept(mc, page, ParticipationMode.ALL, List.of());
                if (GroupPhoneSpaceSettingsControls.chooseMode(page, ParticipationMode.SELECTED)) {
                    step = step == Step.OPEN_CANCEL ? Step.CANCEL_SELECT : Step.SELECT_SELECT;
                }
            }
            case CANCEL_SELECT, SELECT_SELECT -> {
                var page = rosterPage(current, step);
                if (!GroupPhoneSpaceSettingsControls.rosterReady(page)) return false;
                chosen = GroupPhoneSpaceSettingsControls.rosterContactIds(page).stream()
                        .sorted().findFirst().orElse(null);
                require(GroupPhoneSpaceSettingsControls.rosterSelection(page).isEmpty(),
                        "Expected the roster to open with the saved ALL selection");
                if (chosen != null && !GroupPhoneSpaceSettingsControls.toggleRosterContact(page, chosen)) return false;
                step = step == Step.CANCEL_SELECT ? Step.CANCEL_READY : Step.SELECT_READY;
            }
            case CANCEL_READY, SELECT_READY -> {
                var page = rosterPage(current, step);
                if (!GroupPhoneSpaceSettingsControls.rosterReady(page)) return false;
                var expected = expectedSelection();
                assertRosterDraft(page, expected);
                if (step == Step.CANCEL_READY) {
                    // 从已保存 ALL 进入名单、改草稿后取消；随后用新回执确认保存模式未变。
                    GroupPhoneSpaceSettingsControls.clickRosterAction(page, false);
                    step = Step.CANCEL_DONE;
                } else {
                    capture(page, SHOTS.get(3), rosterDetails(mc, page, expected));
                    step = Step.SUBMIT_SELECTED;
                }
            }
            case SUBMIT_SELECTED -> {
                var page = rosterPage(current, step);
                GroupPhoneSpaceSettingsControls.clickRosterAction(page, true);
                step = Step.SAVE_SELECTED;
            }
            case CANCEL_DONE -> {
                var page = settingsPage(current, step);
                if (!ready(page)) return false;
                var result = accept(mc, page, ParticipationMode.ALL, List.of());
                require(!result.exchange().equals(exchange), "Cancel returned a stale participation receipt");
                exchange = result.exchange();
                step = Step.OPEN_SELECTOR;
            }
            case SAVE_SELECTED -> {
                // 名单页保存只提交网络请求，成功后生产页才返回父页并重新读回；先等真实回执。
                var rosterSave = rosterSaveState(current);
                if (rosterSave != null) {
                    if (rosterSave) return false;
                    reportRosterSaveStuck((PhonePage) current, step.name());
                }
                var page = settingsPage(current, step);
                if (!ready(page)) return false;
                var result = accept(mc, page, ParticipationMode.SELECTED, expectedSelection());
                record(mc, page, result, ParticipationMode.SELECTED, expectedSelection(), 4, Step.BACK);
            }
            case BACK -> {
                back();
                step = Step.REOPEN;
            }
            case READBACK -> {
                var page = settingsPage(current, step);
                if (!ready(page)) return false;
                var result = accept(mc, page, ParticipationMode.SELECTED, expectedSelection());
                record(mc, page, result, ParticipationMode.SELECTED, expectedSelection(), 5, Step.RESTORE);
            }
            case RESTORE -> {
                var page = settingsPage(current, step);
                if (!ready(page)) return false;
                if (GroupPhoneSpaceSettingsControls.clickRestore(page)) step = Step.RESTORED;
            }
            case RESTORED -> {
                var page = settingsPage(current, step);
                if (!ready(page)) return false;
                var result = accept(mc, page, ParticipationMode.SMART, List.of());
                record(mc, page, result, ParticipationMode.SMART, List.of(), 6, Step.DONE);
            }
            default -> {
                var page = settingsPage(current, step);
                if (!ready(page)) return false;
                var result = field(page, "snapshot", Result.class);
                switch (step) {
                    case READ -> record(mc, page, result, ParticipationMode.SMART, List.of(), 0, Step.SAVE_OFF);
                    case SAVE_OFF -> {
                        if (clickMode(page, ParticipationMode.OFF)) step = Step.OFF;
                    }
                    case OFF -> record(mc, page, result, ParticipationMode.OFF, List.of(), 1, Step.SAVE_ALL);
                    case SAVE_ALL -> {
                        if (clickMode(page, ParticipationMode.ALL)) step = Step.ALL;
                    }
                    case ALL -> record(mc, page, result, ParticipationMode.ALL, List.of(), 2, Step.OPEN_CANCEL);
                    default -> throw new IllegalStateException(step.name());
                }
            }
        }
        return false;
    }

    private static PhonePage settingsPage(Object current, Step step) {
        require(current instanceof PhonePage page
                        && page.getClass().getSimpleName().equals("SpaceParticipationSettingsPage"),
                "Space participation settings did not open at " + step);
        return (PhonePage) current;
    }

    private static PhonePage rosterPage(Object current, Step step) {
        require(current instanceof PhonePage page
                        && page.getClass().getSimpleName().equals("SpaceParticipationRosterPage"),
                "Space participation roster did not open at " + step);
        return (PhonePage) current;
    }

    /**
     * 名单保存的异步边界：{@code null} 表示已不在名单页；{@code true} 表示保存请求仍在等；
     * {@code false} 表示还停在名单页但请求已结束（失败或没开始），由调用方报告真实状态。
     */
    private static Boolean rosterSaveState(Object current) throws ReflectiveOperationException {
        if (current == null || !current.getClass().getSimpleName().equals("SpaceParticipationRosterPage")) {
            return null;
        }
        return field((PhonePage) current, "pending", Object.class) != null;
    }

    private static void reportRosterSaveStuck(PhonePage page, String step) throws ReflectiveOperationException {
        throw new IllegalStateException("Roster save is still on the roster page at " + step
                + ": pending=null, saving=" + field(page, "saving", Boolean.class)
                + ", failure=" + field(page, "failure", String.class)
                + ", overflow=" + field(page, "overflow", Boolean.class)
                + ", loaded=" + field(page, "loaded", Boolean.class)
                + ", selection=" + GroupPhoneSpaceSettingsControls.rosterSelection(page));
    }

    private static boolean ready(PhonePage page) throws ReflectiveOperationException {
        return SpaceClient.participationAvailable()
                && field(page, "pending", Object.class) == null
                && field(page, "snapshot", Result.class) != null;
    }

    private static Result accept(Minecraft mc, PhonePage page, ParticipationMode mode, List<String> selected)
            throws ReflectiveOperationException {
        var result = field(page, "snapshot", Result.class);
        require(result.status() == Status.OK && result.settings() != null
                        && result.owner().equals(mc.player.getUUID())
                        && result.settings().mode() == mode
                        && sameSelection(selected, result.settings().selected()),
                "Unexpected participation response at " + mode + ": " + result);
        return result;
    }

    private List<String> expectedSelection() {
        return chosen == null ? List.of() : List.of(chosen);
    }

    private static boolean sameSelection(List<String> expected, List<String> actual) {
        return expected.size() == actual.size() && Set.copyOf(expected).equals(Set.copyOf(actual));
    }

    private static void assertRosterDraft(PhonePage page, List<String> expected)
            throws ReflectiveOperationException {
        var selection = GroupPhoneSpaceSettingsControls.rosterSelection(page);
        require(sameSelection(expected, List.copyOf(selection)),
                "Roster draft differs from the intended selection: " + selection);
        require(selection.size() == expected.size(), "Roster selected count differs: " + selection.size());
        var states = GroupPhoneSpaceSettingsControls.rosterSwitchStates(page);
        // 长名单只为渲染或操作过的行创建开关：只断言实际已实例化的开关，不要求屏外行。
        for (var id : expected) {
            require(states.containsKey(id), "Clicked roster switch is missing: " + id + " in " + states.keySet());
        }
        var rowIds = new java.util.LinkedHashSet<String>();
        for (var row : GroupPhoneSpaceSettingsControls.rosterRows(page)) {
            rowIds.add(GroupPhoneSpaceSettingsControls.rosterEntryId(row));
        }
        require(rowIds.containsAll(states.keySet()),
                "Roster switches contain unknown rows: " + states.keySet());
        for (var state : states.entrySet()) {
            require(state.getValue() == selection.contains(state.getKey()),
                    "Roster switch state differs from the draft for " + state.getKey());
        }
    }

    private static Map<String, ?> rosterDetails(Minecraft mc, PhonePage page, List<String> expected)
            throws ReflectiveOperationException {
        var contacts = GroupPhoneSpaceSettingsControls.rosterContactIds(page);
        var selection = GroupPhoneSpaceSettingsControls.rosterSelection(page);
        return Map.of("player", mc.player.getUUID(), "world", world(mc.getSingleplayerServer()).toString(),
                "parentMode", ParticipationMode.ALL, "selection", List.copyOf(selection),
                "expected", expected, "contacts", contacts,
                "switches", GroupPhoneSpaceSettingsControls.rosterSwitchStates(page));
    }

    private void record(Minecraft mc, PhonePage page, Result result, ParticipationMode mode,
                        List<String> selected, int shot, Step next) {
        require(result.status() == Status.OK && result.settings() != null
                        && result.owner().equals(mc.player.getUUID())
                        && result.settings().mode() == mode
                        && sameSelection(selected, result.settings().selected())
                        && !result.exchange().equals(exchange),
                "Expected a fresh " + mode + " response at " + step + ": " + result);
        exchange = result.exchange();
        capture(page, SHOTS.get(shot), details(mc, result));
        step = next;
    }

    private static Map<String, ?> details(Minecraft mc, Result result) {
        return Map.of("player", mc.player.getUUID(), "world", world(mc.getSingleplayerServer()).toString(),
                "exchange", result.exchange(), "owner", result.owner(), "status", result.status(),
                "settings", result.settings(), "contacts", result.contacts());
    }

    static void settingsRow(PhonePage page, Font font, int section, int index)
            throws ReflectiveOperationException {
        var layout = page.getClass().getDeclaredMethod("layout", Font.class);
        layout.setAccessible(true);
        var geometry = layout.invoke(page, font);
        var rowY = page.getClass().getDeclaredMethod("rowY", geometry.getClass(), int.class, int.class);
        rowY.setAccessible(true);
        clickRowCenter(page, (int) rowY.invoke(null, geometry, section, index) + 1);
    }

    static boolean openTiming(PhonePage page) throws ReflectiveOperationException {
        require(page.getClass().getSimpleName().equals("SpaceParticipationSettingsPage"),
                "Timing must open from the participation settings");
        return GroupPhoneSpaceSettingsControls.clickTimingEntry(page);
    }

    private static boolean clickMode(PhonePage page, ParticipationMode mode) throws ReflectiveOperationException {
        return GroupPhoneSpaceSettingsControls.chooseMode(page, mode);
    }

    private static void clickRowCenter(PhonePage page, int logicalY) throws ReflectiveOperationException {
        clickRowCenter(page, width() / 2, logicalY);
    }

    private static void clickRowCenter(PhonePage page, int x, int logicalY) throws ReflectiveOperationException {
        var scroll = PhonePage.class.getDeclaredMethod("setScrollOffset", int.class);
        scroll.setAccessible(true);
        scroll.invoke(page, Math.max(0, logicalY - 40));
        int offset = field(PhonePage.class, page, "scrollOffset", Integer.class);
        clickContent(page, x, logicalY - offset);
    }
    static final class Results {
        static final String CHECK = "d02-participation-results";
        static final List<String> SHOTS = List.of("d02-selected-saved", "d02-selected-reopened",
                "d02-selected-results", "d02-selected-results-reopened", "d02-all-results",
                "d02-all-results-reopened");

        private enum Phase { DESKTOP, SETTINGS, AUTONOMOUS, SELECT, PICK, SAVE, SAVED, OPEN_AGAIN,
            REOPENED, EXIT_SAVED, ALL, ALL_SAVED, FEED, COMPOSE, PUBLISH, DETAIL, WAIT_REPLIES, RESULTS,
            OPEN_RESULTS, EXIT_RESULTS, REOPEN_RESULTS, DONE }

        private static final long RESULTS_OPEN_TIMEOUT = java.time.Duration.ofSeconds(10).toNanos();

        private final GroupPhoneSpaceParticipationFixtureServer server;
        private final String selected;
        private final String token = UUID.randomUUID().toString();
        private final String selectedBody = "D02 selected " + token;
        private final String allBody = "D02 all " + token;
        private Phase phase = Phase.DESKTOP;
        private Phase settingsTarget = Phase.SELECT;
        private UUID savedExchange;
        private final List<GroupPhoneSpaceParticipationFixtureServer.Receipt> completed = new java.util.ArrayList<>();

        List<GroupPhoneSpaceParticipationFixtureServer.Receipt> completed() { return List.copyOf(completed); }
        private boolean all;
        private boolean reopened;
        private long publicationClick;
        private long resultsOpenSince;
        private com.huhutalk.common.space.SpaceModels.Post post;
        private java.util.concurrent.CompletableFuture<GroupPhoneSpaceParticipationFixtureServer.Receipt> disk;
        private GroupPhoneSpaceParticipationFixtureServer.Receipt receipt;

        Results(GroupPhoneSpaceParticipationFixtureServer server) {
            this.server = server;
            require(server.ids().size() >= 3, "D02 requires at least three distinct maids");
            selected = server.ids().stream().sorted().findFirst().orElseThrow();
        }

        boolean tick(Minecraft mc) throws ReflectiveOperationException {
            var current = PhoneOverlay.getCurrentPage();
            var page = current instanceof PhonePage phone ? phone : null;
            if (phase == Phase.SAVED) {
                // 名单保存后可能仍停在名单页：pending 活跃就等真实回执，已结束仍停留则报告实际状态。
                var rosterSave = rosterSaveState(current);
                if (rosterSave != null) {
                    if (rosterSave) return false;
                    reportRosterSaveStuck((PhonePage) current, phase.name());
                }
            }
            switch (phase) {
                case DESKTOP -> {
                    if (!(current instanceof MainPage)) {
                        back();
                        return false;
                    }
                    var settings = MainPage.desktopSlots().stream()
                            .filter(slot -> MainPage.KEY_SETTINGS.equals(slot.key)).findFirst().orElseThrow();
                    var icon = MainPage.appIconCenterScreen(settings.slot);
                    clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                    phase = Phase.SETTINGS;
                }
                case SETTINGS -> {
                    require(current instanceof SettingsAppPage, "D02 desktop settings missing");
                    settingsRow(page, mc.font, 1, 0);
                    phase = Phase.AUTONOMOUS;
                }
                case AUTONOMOUS, OPEN_AGAIN -> {
                    require(current instanceof SettingsAppPage, "D02 autonomous settings missing");
                    settingsRow(page, mc.font, 0, 1);
                    phase = phase == Phase.OPEN_AGAIN ? Phase.REOPENED : settingsTarget;
                }
                case SELECT, SAVED, REOPENED, ALL, ALL_SAVED -> {
                    expect(page, "SpaceParticipationSettingsPage");
                    var result = field(page, "snapshot", Result.class);
                    if (field(page, "pending", Object.class) != null || result == null) return false;
                    require(result.status() == Status.OK && result.owner().equals(mc.player.getUUID()),
                            "D02 settings failed: " + result);
                    var candidates = result.contacts().stream().map(contact -> contact.id())
                            .collect(java.util.stream.Collectors.toSet());
                    require(candidates.equals(server.ids()), "D02 eligible contacts differ: " + candidates);
                    switch (phase) {
                        case SELECT -> {
                            if (clickMode(page, ParticipationMode.SELECTED)) phase = Phase.PICK;
                        }
                        case SAVED, REOPENED -> {
                            require(result.settings().mode() == ParticipationMode.SELECTED
                                            && result.settings().selected().equals(List.of(selected))
                                            && !result.exchange().equals(savedExchange),
                                    "D02 selection was not persisted: " + result);
                            savedExchange = result.exchange();
                            capture(page, SHOTS.get(phase == Phase.SAVED ? 0 : 1), details(mc, result));
                            if (phase == Phase.SAVED) {
                                phase = Phase.EXIT_SAVED;
                            } else {
                                phase = Phase.FEED;
                            }
                        }
                        case ALL -> {
                            if (clickMode(page, ParticipationMode.ALL)) phase = Phase.ALL_SAVED;
                        }
                        case ALL_SAVED -> {
                            require(result.settings().mode() == ParticipationMode.ALL
                                            && result.settings().selected().isEmpty(), "D02 ALL was not saved");
                            all = true;
                            reopened = false;
                            post = null;
                            phase = Phase.FEED;
                        }
                        default -> throw new IllegalStateException(phase.name());
                    }
                }
                case PICK -> {
                    expect(page, "SpaceParticipationRosterPage");
                    if (!GroupPhoneSpaceSettingsControls.rosterReady(page)) return false;
                    require(GroupPhoneSpaceSettingsControls.rosterSelection(page).isEmpty(),
                            "D02 roster did not open with the saved ALL selection");
                    if (!GroupPhoneSpaceSettingsControls.toggleRosterContact(page, selected)) return false;
                    phase = Phase.SAVE;
                }
                case SAVE -> {
                    expect(page, "SpaceParticipationRosterPage");
                    if (!GroupPhoneSpaceSettingsControls.rosterReady(page)) return false;
                    require(java.util.Set.of(selected)
                                    .equals(GroupPhoneSpaceSettingsControls.rosterSelection(page)),
                            "D02 selector did not choose the stable ID");
                    GroupPhoneSpaceSettingsControls.clickRosterAction(page, true);
                    phase = Phase.SAVED;
                }
                case EXIT_SAVED -> {
                    back();
                    phase = Phase.OPEN_AGAIN;
                }
                case FEED -> {
                    if (PhoneOverlay.isInSubPage()) {
                        back();
                        return false;
                    }
                    PhoneOverlay.openChatApp();
                    PhoneOverlay.switchTab(PhoneOverlay.Tab.FEED);
                    phase = Phase.COMPOSE;
                }
                case COMPOSE -> {
                    expect(page, "FeedPage");
                    int pad = layout(page, "pad");
                    int half = (width() - 3 * pad) / 2;
                    clickContent(page, 2 * pad + half + half / 2,
                            layout(page, "composeTop") + layout(page, "controlHeight") / 2);
                    phase = Phase.PUBLISH;
                }
                case PUBLISH -> {
                    expect(page, "ComposePostPage");
                    var geometry = method(page.getClass(), "editorLayout").invoke(page);
                    var body = method(geometry.getClass(), "body").invoke(geometry);
                    int x = layout(body, "x") + layout(body, "width") / 2;
                    int y = layout(body, "y") + layout(body, "height") / 2;
                    if (!GroupPhoneSpaceTimingScenario.clickVisible(page, x, y)) return false;
                    require(mc.screen instanceof com.huhutalk.phone.PhoneTextCaptureScreen, "D02 keyboard missing");
                    var keyboard = mc.screen;
                    for (char ch : body().toCharArray()) require(keyboard.charTyped(ch, 0), "D02 input rejected");
                    require(keyboard.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null,
                            "D02 keyboard did not commit");
                    verifyCalls(false);
                    publicationClick = System.currentTimeMillis();
                    clickLocal(width() * 85 / 100,
                            PhoneOverlay.getStatusBarHeight() + layout(page, "contentTop") / 2);
                    require(field(page, "publishing", Boolean.class), "D02 publish click did not submit");
                    phase = Phase.DETAIL;
                }
                case DETAIL -> {
                    if (page != null && page.getClass().getSimpleName().equals("ComposePostPage")) {
                        require(field(page, "publishing", Boolean.class), "D02 publish failed");
                        return false;
                    }
                    expect(page, "FeedPage");
                    if (!openDetail(page)) return false;
                    phase = Phase.WAIT_REPLIES;
                }
                case WAIT_REPLIES -> {
                    expect(page, "SpacePostPage");
                    var view = field(page, "post", com.huhutalk.common.space.SpaceModels.PostView.class);
                    if (view == null) return false;
                    require(view.post().equals(post) && post.author().id().equals(mc.player.getUUID().toString()), "D02 detail does not match published post");
                    if (disk == null) {
                        var published = post;
                        disk = mc.getSingleplayerServer().submit(() -> server.read(published));
                        return false;
                    }
                    if (!disk.isDone()) return false;
                    receipt = disk.join();
                    disk = null;
                    require(receipt.plan().equals(targets()), "D02 persisted plan differs: " + receipt);
                    if (receipt.comments().size() < targets().size()) {
                        verifyCalls(false);
                        return false;
                    }
                    require(receipt.comments().size() == targets().size()
                                    && receipt.comments().stream().map(comment -> comment.author().id())
                                            .collect(java.util.stream.Collectors.toSet()).equals(targets())
                                    && receipt.comments().stream().allMatch(comment ->
                                            comment.text().equals(GroupPhoneSpaceParticipationFixtureServer.response(comment.author().id()))),
                            "D02 persisted replies differ: " + receipt);
                    verifyCalls(true);
                    resultsOpenSince = System.nanoTime();
                    phase = Phase.OPEN_RESULTS;
                }
                case RESULTS -> {
                    expect(page, "SpaceParticipationOutcomePage");
                    require(field(page, "postId", UUID.class).equals(post.id()), "D02 result belongs to another post");
                    if (field(page, "read", Boolean.class) || field(page, "pending", Object.class) != null) return false;
                    var rows = (List<?>) field(page, "rows", List.class);
                    if (field(page, "nextCursor", Integer.class) != 0) {
                        GroupPhoneSpaceTimingScenario.clickVisible(page, width() / 2,
                                layout(page, "rowsEnd") + layout(page, "controlHeight") / 2);
                        return false;
                    }
                    var ids = new java.util.HashSet<String>();
                    for (var row : rows) {
                        var result = com.huhutalk.network.S2CSpacePacket.ReminderRow.class.cast(row);
                        require(ids.add(result.maid()) && result.outcome()
                                        == com.huhutalk.network.S2CSpacePacket.ReminderOutcome.REPLIED,
                                "D02 result status differs: " + row);
                    }
                    require(ids.equals(targets()), "D02 result page has unexpected IDs: " + rows);
                    verifyCalls(true);
                    capture(page, SHOTS.get((all ? 4 : 2) + (reopened ? 1 : 0)), Map.of(
                            "post", post, "rows", List.copyOf(rows), "persisted", receipt,
                            "modelCalls", server.calls(), "publicationClick", publicationClick,
                            "reopened", reopened));
                    phase = Phase.EXIT_RESULTS;
                }
                case EXIT_RESULTS -> {
                    back();
                    if (reopened) completed.add(receipt);
                    if (!reopened) {
                        reopened = true;
                        resultsOpenSince = System.nanoTime();
                        phase = Phase.REOPEN_RESULTS;
                    } else if (!all) {
                        settingsTarget = Phase.ALL;
                        phase = Phase.DESKTOP;
                    } else {
                        phase = Phase.DONE;
                    }
                }
                case OPEN_RESULTS, REOPEN_RESULTS -> openResults(page);
                case DONE -> { return true; }
            }
            return false;
        }

        private String body() { return all ? allBody : selectedBody; }

        private java.util.Set<String> targets() { return all ? server.ids() : java.util.Set.of(selected); }

        private void verifyCalls(boolean complete) {
            var seen = new java.util.HashSet<String>();
            for (var call : server.calls()) {
                if (all && call.body().equals(selectedBody)) {
                    require(call.maid().equals(selected) && seen.add(selectedBody), "Unexpected SELECTED model call: " + call);
                } else {
                    require(post != null && call.body().equals(body()) && call.model().equals("d02-" + call.maid()) && targets().contains(call.maid())
                                    && call.receivedAt() >= publicationClick && seen.add(call.maid()),
                            "Unexpected D02 model call: " + call);
                }
            }
            require(!all || seen.contains(selectedBody), "Missing SELECTED call before ALL");
            if (complete) require(seen.containsAll(targets()), "Missing D02 model calls: " + seen);
        }

        private boolean openDetail(PhonePage page) throws ReflectiveOperationException {
            var rows = (List<?>) method(page.getClass().getSuperclass(), "rows").invoke(page);
            int pad = layout(page, "pad");
            int top = layout(page, "listHeaderHeight") + pad;
            for (var row : rows) {
                var view = field(row, "view", com.huhutalk.common.space.SpaceModels.PostView.class);
                if (view.post().text().equals(body())) {
                    post = view.post();
                    var actions = field(row, "actions", Object.class);
                    var comments = field(actions, "comments", Object.class);
                    return GroupPhoneSpaceTimingScenario.clickVisible(page,
                            pad + layout(comments, "left") + layout(comments, "width") / 2,
                            top + layout(row, "actionTop") + layout(page, "controlHeight") / 2);
                }
                top += layout(row, "height") + pad;
            }
            return false;
        }

        private void openResults(PhonePage page) throws ReflectiveOperationException {
            if (!resultsControlReady(page)) return;
            if (!GroupPhoneSpaceTimingScenario.clickVisible(page, width() / 2,
                    layout(page, "participationTop") + layout(page, "controlHeight") / 2)) return;
            var result = PhoneOverlay.getCurrentPage();
            require(result instanceof PhonePage resultPage
                            && resultPage.getClass().getSimpleName().equals("SpaceParticipationOutcomePage")
                            && post.id().equals(field(resultPage, "postId", UUID.class)),
                    "D02 results touch did not open the target results page for " + post.id() + ", page=" + result);
            phase = Phase.RESULTS;
        }

        private boolean resultsControlReady(PhonePage page) throws ReflectiveOperationException {
            boolean timedOut = System.nanoTime() - resultsOpenSince >= RESULTS_OPEN_TIMEOUT;
            var current = PhoneOverlay.getCurrentPage();
            if (page == null || page != current || !page.getClass().getSimpleName().equals("SpacePostPage")) {
                require(!timedOut, "D02 " + phase + " timed out waiting for detail of " + post.id()
                        + ", current page=" + current);
                return false;
            }
            var postId = field(page, "postId", UUID.class);
            var view = field(page, "post", com.huhutalk.common.space.SpaceModels.PostView.class);
            var card = field(page, "card", Object.class);
            var cardView = card == null ? null
                    : field(card, "view", com.huhutalk.common.space.SpaceModels.PostView.class);
            var demo = field(page.getClass().getSuperclass(), page, "demo", Object.class);
            boolean readDetail = field(page, "readDetail", Boolean.class);
            boolean loadingDetail = field(page, "loadingDetail", Boolean.class);
            boolean readComments = field(page, "readComments", Boolean.class);
            boolean loadingComments = field(page, "loadingComments", Boolean.class);
            var readError = field(page, "readError", String.class);
            var status = field(page, "status", String.class);
            boolean ready = demo == null && post.id().equals(postId)
                    && view != null && view.post().equals(post) && cardView == view
                    && !readDetail && !loadingDetail && !readComments && !loadingComments
                    && readError.isEmpty() && status.isEmpty()
                    && Boolean.TRUE.equals(method(page.getClass(), "showParticipationOutcomes").invoke(page));
            if (timedOut) {
                throw new IllegalStateException("D02 " + phase + " timed out opening results for " + post.id()
                        + ", page=" + current + ", postId=" + postId + ", post=" + view
                        + ", cardPresent=" + (card != null) + ", cardView=" + cardView + ", demo=" + (demo != null)
                        + ", readDetail=" + readDetail + ", loadingDetail=" + loadingDetail
                        + ", readComments=" + readComments + ", loadingComments=" + loadingComments
                        + ", readError=" + readError + ", status=" + status + ", ready=" + ready);
            }
            return ready;
        }

        private static void expect(PhonePage page, String name) {
            require(page != null && page.getClass().getSimpleName().equals(name), "D02 expected " + name + ", got " + page);
        }
    }
}
