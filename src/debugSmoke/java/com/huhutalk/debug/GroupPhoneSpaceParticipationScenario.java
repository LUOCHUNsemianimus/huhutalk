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
import java.util.UUID;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

final class GroupPhoneSpaceParticipationScenario {
    static final String CHECK = "space-participation-mode-readback";
    static final List<String> SHOTS = List.of("participation-before-save", "participation-off",
            "participation-all", "participation-selector", "participation-after-save",
            "participation-reopened", "participation-restored");

    private enum Step {
        DESKTOP, SETTINGS, AUTONOMOUS, READ, SAVE_OFF, OFF, SAVE_ALL, ALL, OPEN_SELECTOR, SELECTOR,
        SAVE_SELECTED, SELECTED, BACK, REOPEN, READBACK, RESTORE, RESTORED, DONE
    }

    private Step step = Step.DESKTOP;
    private UUID exchange;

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
            case DONE -> { return true; }
            default -> {
                require(current instanceof PhonePage
                                && current.getClass().getSimpleName().equals("SpaceParticipationSettingsPage"),
                        "Space participation settings did not open at " + step);
                var page = (PhonePage) current;
                var result = field(page, "snapshot", Result.class);
                if (!SpaceClient.participationAvailable() || field(page, "pending", Object.class) != null
                        || result == null) return false;
                require(result.status() == Status.OK && result.settings() != null
                                && result.owner().equals(mc.player.getUUID()) && result.settings().selected().isEmpty(),
                        "Unexpected participation response at " + step + ": " + result);
                switch (step) {
                    case READ -> record(mc, page, result, ParticipationMode.SMART, 0, Step.SAVE_OFF);
                    case SAVE_OFF -> {
                        clickMode(page, ParticipationMode.OFF);
                        step = Step.OFF;
                    }
                    case OFF -> record(mc, page, result, ParticipationMode.OFF, 1, Step.SAVE_ALL);
                    case SAVE_ALL -> {
                        clickMode(page, ParticipationMode.ALL);
                        step = Step.ALL;
                    }
                    case ALL -> record(mc, page, result, ParticipationMode.ALL, 2, Step.OPEN_SELECTOR);
                    case OPEN_SELECTOR -> {
                        clickMode(page, ParticipationMode.SELECTED);
                        step = Step.SELECTOR;
                    }
                    case SELECTOR -> {
                        var selection = field(page, "selection", java.util.Set.class);
                        require(selection != null && selection.isEmpty(), "Expected an open selector with an empty list");
                        capture(page, SHOTS.get(3), details(mc, result));
                        step = Step.SAVE_SELECTED;
                    }
                    case SAVE_SELECTED -> {
                        clickLayoutRow(page, 3);
                        step = Step.SELECTED;
                    }
                    case SELECTED -> record(mc, page, result, ParticipationMode.SELECTED, 4, Step.BACK);
                    case BACK -> {
                        back();
                        step = Step.REOPEN;
                    }
                    case READBACK -> record(mc, page, result, ParticipationMode.SELECTED, 5, Step.RESTORE);
                    case RESTORE -> {
                        clickLayoutRow(page, 3 + ParticipationMode.values().length);
                        step = Step.RESTORED;
                    }
                    case RESTORED -> record(mc, page, result, ParticipationMode.SMART, 6, Step.DONE);
                    default -> throw new IllegalStateException(step.name());
                }
            }
        }
        return false;
    }

    private void record(Minecraft mc, PhonePage page, Result result, ParticipationMode mode, int shot, Step next) {
        require(result.settings().mode() == mode && !result.exchange().equals(exchange),
                "Expected a fresh " + mode + " response at " + step);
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
        var layout = page.getClass().getDeclaredMethod("layout");
        layout.setAccessible(true);
        var row = ((List<?>) layout.invoke(page)).getLast();
        int center = field(row, "top", Integer.class) + field(row, "height", Integer.class) / 2;
        return GroupPhoneSpaceTimingScenario.clickVisible(page, width() / 2, center);
    }

    private static void clickMode(PhonePage page, ParticipationMode mode) throws ReflectiveOperationException {
        clickLayoutRow(page, 2 + mode.ordinal());
    }

    private static void clickLayoutRow(PhonePage page, int index) throws ReflectiveOperationException {
        var layout = page.getClass().getDeclaredMethod("layout");
        layout.setAccessible(true);
        var rows = (List<?>) layout.invoke(page);
        var row = rows.get(index);
        clickRowCenter(page, field(row, "top", Integer.class) + field(row, "height", Integer.class) / 2);
    }

    private static void clickRowCenter(PhonePage page, int logicalY) throws ReflectiveOperationException {
        var scroll = PhonePage.class.getDeclaredMethod("setScrollOffset", int.class);
        scroll.setAccessible(true);
        scroll.invoke(page, Math.max(0, logicalY - 40));
        int offset = field(PhonePage.class, page, "scrollOffset", Integer.class);
        clickContent(page, width() / 2, logicalY - offset);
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
                case SELECT, PICK, SAVE, SAVED, REOPENED, ALL, ALL_SAVED -> {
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
                            clickMode(page, ParticipationMode.SELECTED);
                            phase = Phase.PICK;
                        }
                        case PICK -> {
                            var rows = (List<?>) method(page.getClass(), "layout").invoke(page);
                            for (int i = 0; i < rows.size(); i++) {
                                var contact = field(rows.get(i), "contact",
                                        com.huhutalk.common.space.SpaceModels.ParticipationContact.class);
                                if (contact != null && selected.equals(contact.id())) {
                                    clickLayoutRow(page, i);
                                    phase = Phase.SAVE;
                                    return false;
                                }
                            }
                            throw new IllegalStateException("D02 stable ID absent from selector: " + selected);
                        }
                        case SAVE -> {
                            require(java.util.Set.of(selected).equals(field(page, "selection", java.util.Set.class)),
                                    "D02 selector did not choose the stable ID");
                            clickLayoutRow(page, 3);
                            phase = Phase.SAVED;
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
                            clickMode(page, ParticipationMode.ALL);
                            phase = Phase.ALL_SAVED;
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
