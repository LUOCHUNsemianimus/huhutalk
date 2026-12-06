package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.GroupPhoneSpaceTimingScenario.clickVisible;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneReminderComposerScenario {
    static final String CHECK = "d01-space-reminder-composer-delay";
    static final List<String> SHOTS = List.of("d01-reminder-zero", "d01-reminder-two",
            "d01-reminder-one", "d01-reminder-rate-limited", "d01-reminder-replied");
    private static final int FIRST = 5;
    private static final int INTERVAL = 3;

    private enum Step { SETTINGS, FEED, OPEN, TYPE, COUNT, OPEN_PICKER, PICK, CANCEL, FAIL, FAILED,
        CONTROL_DISK, PUBLISH, PUBLISHED, OBSERVE, RESTORE, DONE }
    private enum Draft { CANCEL, FAIL, SUCCESS }

    private final GroupPhoneSpaceParticipationFixtureServer fixture;
    private final List<String> targets;
    private final int baseline;
    private final UUID token = UUID.randomUUID();
    private Step step = Step.SETTINGS;
    private Draft draft = Draft.CANCEL;
    private PhonePage editor;
    private List<String> selection = List.of();
    private List<String> desired = List.of();
    private SpaceParticipationPayloads.Result originalMode;
    private SpaceInteractionTimingPayloads.Result originalTiming;
    private SpaceInteractionTimingPayloads.Result savedTiming;
    private CompletableFuture<?> settings;
    private CompletableFuture<?> controlDisk;
    private CompletableFuture<S2CSpacePacket.Result> control;
    private CompletableFuture<?> failure;
    private long controlSentAt;
    private long sentAt;
    private long receiptAt;
    private Post controlPost;
    private Post post;
    private Map<String, Long> due;
    private CompletableFuture<GroupPhoneSpaceParticipationFixtureServer.Receipt> disk;

    GroupPhoneReminderComposerScenario(GroupPhoneSpaceParticipationFixtureServer fixture) {
        this.fixture = fixture;
        targets = fixture.ids().stream().sorted().limit(2).toList();
        require(targets.size() == 2, "D01 requires two eligible maids");
        baseline = fixture.calls().size();
    }

    boolean tick(Minecraft mc) throws ReflectiveOperationException {
        var page = PhoneOverlay.getCurrentPage() instanceof PhonePage phone ? phone : null;
        if (post == null) require(calls().isEmpty(), "D01 model request before publish receipt: " + calls());
        switch (step) {
            case SETTINGS -> {
                if (settings == null) {
                    settings = configure(mc.player.getUUID());
                    return false;
                }
                if (!settings.isDone()) return false;
                settings.join();
                step = Step.FEED;
            }
            case FEED -> {
                if (PhoneOverlay.isInSubPage()) {
                    back();
                    return false;
                }
                PhoneOverlay.openChatApp();
                PhoneOverlay.switchTab(PhoneOverlay.Tab.FEED);
                step = Step.OPEN;
            }
            case OPEN -> {
                expect(page, "FeedPage");
                int pad = layout(page, "pad");
                int half = (width() - 3 * pad) / 2;
                clickContent(page, 2 * pad + half + half / 2,
                        layout(page, "composeTop") + layout(page, "controlHeight") / 2);
                step = Step.TYPE;
            }
            case TYPE -> {
                expect(page, "ComposePostPage");
                editor = page;
                if (!clickTile("body")) return false;
                require(mc.screen instanceof PhoneTextCaptureScreen, "D01 composer keyboard missing");
                var keyboard = mc.screen;
                for (char ch : body(draft).toCharArray()) require(keyboard.charTyped(ch, 0), "D01 input rejected");
                require(keyboard.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null, "D01 input did not commit");
                selection = List.of();
                step = Step.COUNT;
            }
            case COUNT -> {
                verifyEditor(page);
                if (draft == Draft.CANCEL) {
                    var count = tile("reminderCount");
                    var body = tile("body");
                    int x = layout(count, "x");
                    int y = layout(count, "y");
                    int w = layout(count, "width");
                    int h = layout(count, "height");
                    var card = tile("card");
                    require(y >= layout(body, "y") + layout(body, "height")
                                    && y + h <= layout(card, "y") + layout(card, "height")
                                    && x == layout(body, "x") && w == layout(body, "width"),
                            "D01 count is outside the editor beneath the input");
                    int visibleY = y - layout(page, "scrollOffset");
                    int viewport = layout(page, "contentViewHeight");
                    if (visibleY < 0 || visibleY + h > viewport) {
                        scroll(page, 0, viewport, visibleY < 0 ? 1 : -1);
                        require(layout(page, "scrollOffset") != y - visibleY, "Cannot reveal D01 reminder count");
                        return false;
                    }
                    String label = PhoneText.truncate(mc.font, PhoneText.tr(
                            "gui.huhutalk.space.reminder_composer_count", selection.size()), w, PhoneText.scale(0.9f));
                    capture(page, SHOTS.get(selection.isEmpty() ? 0 : selection.size() == 2 ? 1 : 2),
                            Map.of("label", label, "countTile", count, "bodyTile", body,
                                    "renderedY", visibleY, "ids", selection, "draft", body(draft)));
                    if (selection.size() == 1) {
                        step = Step.CANCEL;
                        return false;
                    }
                } else if (selection.equals(targets)) {
                    step = draft == Draft.FAIL ? Step.FAIL : Step.PUBLISH;
                    return false;
                }
                desired = selection.isEmpty() ? targets : targets.subList(0, 1);
                step = Step.OPEN_PICKER;
            }
            case OPEN_PICKER -> {
                if (clickTile("reminders")) step = Step.PICK;
            }
            case PICK -> {
                require(page == editor && field(editor, "choosingReminders", Boolean.class), "D01 picker missing");
                require(field(editor, "reminderError", String.class).isEmpty(), "D01 picker request failed");
                if (field(editor, "loadingReminders", Boolean.class)) return false;
                var rows = field(editor, "reminderRows", List.class);
                for (int i = 0; i < rows.size(); i++) {
                    var row = (S2CSpacePacket.ReminderRow) rows.get(i);
                    if (desired.contains(row.maid()) == selection.contains(row.maid())) continue;
                    // Add in target order so the persisted delay order is independently checkable.
                    if (desired.contains(row.maid()) && !row.maid().equals(desired.get(selection.size()))) continue;
                    if (clickVisible(editor, width() / 2, layout(editor, "pad")
                            + (2 * i + 1) * layout(editor, "reminderRowHeight") / 2)) {
                        var actual = selected();
                        var expected = new HashSet<>(selection);
                        if (desired.contains(row.maid())) expected.add(row.maid());
                        else expected.remove(row.maid());
                        require(actual.equals(expected), "D01 picker touch did not toggle " + row.maid());
                        selection = targets.stream().filter(actual::contains).toList();
                    }
                    return false;
                }
                require(selection.equals(desired), "D01 picker did not contain the expected stable IDs");
                top(false);
                step = Step.COUNT;
            }
            case CANCEL -> {
                top(false);
                expect((PhonePage) PhoneOverlay.getCurrentPage(), "FeedPage");
                draft = Draft.FAIL;
                step = Step.OPEN;
            }
            case FAIL -> {
                verifyEditor(page);
                controlSentAt = System.nanoTime();
                control = SpaceClient.publish(SpaceClient.newDraft(), "D01 control " + token, null);
                var pending = field(SpaceClient.class, null, "PENDING", Map.class);
                var prior = new HashSet<>(pending.keySet());
                top(true);
                var added = pending.keySet().stream().filter(id -> !prior.contains(id)).toList();
                require(added.size() == 1, "D01 publish touch did not send one request");
                failure = field(pending.get(added.getFirst()), "future", CompletableFuture.class);
                step = Step.FAILED;
            }
            case FAILED -> {
                if (!control.isDone() || !failure.isDone() || field(editor, "publishing", Boolean.class)) return false;
                verifyEditor(page);
                require(control.join() instanceof S2CSpacePacket.Published, "D01 throttle control failed: " + control.join());
                controlPost = ((S2CSpacePacket.Published) control.join()).post();
                require(failure.join() instanceof S2CSpacePacket.Failure rejected
                                && rejected.code() == ErrorCode.RATE_LIMITED,
                        "D01 expected real RATE_LIMITED receipt: " + failure.join());
                capture(page, SHOTS.get(3), Map.of("control", controlPost, "failure", failure.join(),
                        "draft", body(draft), "ids", selection, "status", field(editor, "status", String.class)));
                controlDisk = mc.getSingleplayerServer().submit(() -> verifyControls());
                step = Step.CONTROL_DISK;
            }
            case CONTROL_DISK -> {
                if (!controlDisk.isDone() || System.nanoTime() - controlSentAt <= 250_000_000L) return false;
                controlDisk.join();
                top(false);
                draft = Draft.SUCCESS;
                step = Step.OPEN;
            }
            case PUBLISH -> {
                verifyEditor(page);
                sentAt = System.currentTimeMillis();
                top(true);
                require(field(editor, "publishing", Boolean.class), "D01 success publish was not submitted");
                step = Step.PUBLISHED;
            }
            case PUBLISHED -> {
                require(page == editor, "D01 lost reminder publication page");
                if (field(editor, "publishing", Boolean.class)) return false;
                post = field(editor, "publishedPost", Post.class);
                receiptAt = System.currentTimeMillis();
                require(post != null && post.text().equals(body(draft))
                                && post.author().id().equals(mc.player.getUUID().toString()),
                        "D01 success receipt missing or mismatched");
                step = Step.OBSERVE;
            }
            case OBSERVE -> {
                if (disk == null) {
                    disk = mc.getSingleplayerServer().submit(() -> {
                        verifyControls();
                        return fixture.read(post);
                    });
                    return false;
                }
                if (!disk.isDone()) return false;
                var receipt = disk.join();
                disk = null;
                if (due == null) {
                    due = receipt.reminderPlan();
                    long firstDue = due.getOrDefault(targets.getFirst(), 0L);
                    long delay = savedTiming.firstSeconds() * 1000L;
                    require(due.keySet().equals(Set.copyOf(targets)) && firstDue >= sentAt + delay
                                    && firstDue <= receiptAt + delay
                                    && due.get(targets.getLast()) - firstDue == savedTiming.intervalSeconds() * 1000L,
                            "D01 persisted due times do not match saved settings: " + due);
                    require(receipt.comments().isEmpty() && calls().isEmpty(),
                            "D01 did not observe the saved plan before interaction");
                }
                var calls = calls();
                require(calls.size() <= targets.size(), "D01 unexpected model calls " + calls);
                for (int i = 0; i < calls.size(); i++) {
                    var call = calls.get(i);
                    String target = targets.get(i);
                    require(call.body().equals(post.text()) && call.maid().equals(target)
                                    && call.model().equals("d02-" + target) && call.receivedAt() >= due.get(target),
                            "D01 model call early or mismatched: " + call);
                }
                if (receipt.comments().size() < targets.size()) return false;
                require(calls.size() == targets.size() && receipt.comments().size() == targets.size(),
                        "D01 call/comment count mismatch");
                var comments = receipt.comments().stream()
                        .sorted(java.util.Comparator.comparingLong(com.huhutalk.common.space.SpaceModels.Comment::sequence)).toList();
                for (int i = 0; i < targets.size(); i++) {
                    var comment = comments.get(i);
                    String target = targets.get(i);
                    require(comment.author().id().equals(target)
                                    && comment.createdAtMillis() >= calls.get(i).receivedAt()
                                    && comment.text().equals(GroupPhoneSpaceParticipationFixtureServer.response(target)),
                            "D01 persisted comment early or mismatched: " + comment);
                }
                capture(page, SHOTS.get(4), Map.of("receipt", receipt, "settings", savedTiming,
                        "sentAt", sentAt, "receiptAt", receiptAt, "due", due, "calls", calls,
                        "absentDrafts", List.of(body(Draft.CANCEL), body(Draft.FAIL)), "control", controlPost));
                settings = restore(mc.player.getUUID());
                step = Step.RESTORE;
            }
            case RESTORE -> {
                if (!settings.isDone()) return false;
                settings.join();
                require(calls().size() == targets.size(), "Unexpected D01 calls during restoration");
                top(false);
                step = Step.DONE;
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private CompletableFuture<?> configure(UUID owner) {
        return participation(SpaceParticipationPayloads.Action.READ, ParticipationMode.OFF, List.of(), owner)
                .thenCompose(result -> {
                    originalMode = result;
                    require(result.contacts().stream().map(contact -> contact.id()).toList().containsAll(targets),
                            "D01 targets are missing from eligible contacts");
                    return participation(SpaceParticipationPayloads.Action.SAVE, ParticipationMode.OFF, List.of(), owner);
                }).thenCompose(result -> {
                    require(result.settings().mode() == ParticipationMode.OFF, "D01 participation OFF save failed");
                    return timing(false, 0, 0, owner);
                }).thenCompose(result -> {
                    originalTiming = result;
                    return timing(true, FIRST, INTERVAL, owner);
                }).thenCompose(result -> timing(false, 0, 0, owner)).thenAccept(result -> {
                    require(result.firstSeconds() == FIRST && result.intervalSeconds() == INTERVAL,
                            "D01 timing readback differs: " + result);
                    savedTiming = result;
                });
    }

    private CompletableFuture<?> restore(UUID owner) {
        var mode = originalMode.settings();
        return participation(SpaceParticipationPayloads.Action.SAVE, mode.mode(), mode.selected(), owner)
                .thenCompose(result -> {
                    require(result.settings().equals(mode), "D01 participation restoration failed");
                    return timing(true, originalTiming.firstSeconds(), originalTiming.intervalSeconds(), owner);
                }).thenAccept(result -> require(result.firstSeconds() == originalTiming.firstSeconds()
                                && result.intervalSeconds() == originalTiming.intervalSeconds(),
                        "D01 timing restoration failed"));
    }

    private static CompletableFuture<SpaceParticipationPayloads.Result> participation(
            SpaceParticipationPayloads.Action action, ParticipationMode mode, List<String> ids, UUID owner) {
        return SpaceClient.participation(action, mode, ids).thenApply(result -> {
            require(result.owner().equals(owner) && result.status() == SpaceParticipationPayloads.Status.OK,
                    "D01 participation request failed: " + result);
            return result;
        });
    }

    private static CompletableFuture<SpaceInteractionTimingPayloads.Result> timing(
            boolean save, int first, int interval, UUID owner) {
        return SpaceClient.interactionTiming(save, first, interval).thenApply(result -> {
            require(result.owner().equals(owner) && result.status() == SpaceInteractionTimingPayloads.Status.OK,
                    "D01 timing request failed: " + result);
            return result;
        });
    }

    private GroupPhoneSpaceParticipationFixtureServer.Receipt verifyControls() {
        fixture.requireAbsent(body(Draft.CANCEL), body(Draft.FAIL));
        var receipt = fixture.read(controlPost);
        require(controlPost.text().equals("D01 control " + token) && receipt.plan().isEmpty()
                        && receipt.comments().isEmpty(), "D01 ordinary publication control produced interaction: " + receipt);
        return receipt;
    }

    private List<GroupPhoneSpaceParticipationFixtureServer.Call> calls() {
        var calls = fixture.calls();
        return calls.subList(baseline, calls.size());
    }

    private String body(Draft value) { return "D01 " + value + " " + token; }

    private Set<?> selected() throws ReflectiveOperationException {
        return field(editor, "remindedMaids", Set.class);
    }

    private void verifyEditor(PhonePage page) throws ReflectiveOperationException {
        require(page == editor && !field(editor, "choosingReminders", Boolean.class)
                        && field(editor, "body", PhoneTextArea.class).value().equals(body(draft))
                        && selected().equals(Set.copyOf(selection)), "D01 original editor, draft or selection changed");
    }

    private Object tile(String name) throws ReflectiveOperationException {
        var geometry = method(editor.getClass(), "editorLayout").invoke(editor);
        return method(geometry.getClass(), name).invoke(geometry);
    }

    private boolean clickTile(String name) throws ReflectiveOperationException {
        var box = tile(name);
        return clickVisible(editor, layout(box, "x") + layout(box, "width") / 2,
                layout(box, "y") + layout(box, "height") / 2);
    }

    private void top(boolean publish) throws ReflectiveOperationException {
        clickLocal(width() * (publish ? 85 : 15) / 100,
                PhoneOverlay.getStatusBarHeight() + layout(editor, "contentTop") / 2);
    }

    private static void expect(PhonePage page, String name) {
        require(page != null && page.getClass().getSimpleName().equals(name), "D01 expected " + name + ", got " + page);
    }
}
