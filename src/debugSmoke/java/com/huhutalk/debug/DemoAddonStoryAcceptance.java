package com.huhutalk.debug;

import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;
import static com.huhutalk.debug.DemoHostAcceptance.geometry;
import static com.huhutalk.debug.DemoHostAcceptance.read;

/** Tests the installed add-on's draft storage and playback through visible phone pages. */
final class DemoAddonStoryAcceptance {
    static final String CHECK = "ui-demo-addon-entry-stories";
    private static final String STORAGE = "com.huhutalkdemo.demo.DemoDraftStorage";
    private static final String PLAYBACK = "com.huhutalkdemo.demo.DemoPlayback";
    private static final UUID POST = UUID.fromString("00000000-0000-0000-0000-000000000014");
    private static final UUID FIRST = UUID.fromString("00000000-0000-0000-0000-000000000015");
    private static final UUID REPLY = UUID.fromString("00000000-0000-0000-0000-000000000017");

    private enum Step { START, PRESET, POST_ADDED, DETAIL, DISCUSSION_SHOT, CLOSE_PHONE,
        MANUAL_STAGE, WAIT_CLOSED, PRIVATE_MESSAGES, PRIVATE_SHOT, RESET, DONE }
    private Step step = Step.START;
    private long since = System.nanoTime();
    private long previousFrame = -1;
    private boolean automatic;
    private boolean ownsPlayback;
    private boolean enteredClosed;

    boolean tick(Minecraft mc, long frame) {
        if (step == Step.DONE) return true;
        if (frame == previousFrame) return false;
        previousFrame = frame;
        try {
            require(System.nanoTime() - since < 20_000_000_000L, "timed out at " + step);
            Object page = PhoneOverlay.getCurrentPage();
            switch (step) {
                case START -> {
                    require(ModList.get().isLoaded("huhutalk_demo") && mc.player != null, "missing add-on or player");
                    enteredClosed = !PhoneOverlay.isVisible();
                    startDraft("窗台花记", true);
                    next(Step.PRESET);
                }
                case PRESET -> {
                    if (!named(page, "AuthorSpacePage")) return false;
                    var posts = (List<?>) fieldValue(page, "posts");
                    if (posts.isEmpty()) return false;
                    require(posts.size() == 1 && ((SpaceModels.PostView) posts.get(0)).post().text().equals("早上的窗台。"),
                            "initial flower post missing or timed post already present");
                    next(Step.POST_ADDED);
                }
                case POST_ADDED -> {
                    if (!named(page, "AuthorSpacePage")) return false;
                    if (!clickNewPost(page)) return false;
                    next(Step.DETAIL);
                }
                case DETAIL -> {
                    if (!named(page, "SpacePostPage")) return false;
                    require(POST.equals(fieldValue(page, "postId")), "wrong discussion");
                    var values = (List<?>) fieldValue(page, "comments");
                    if (values.size() < 4) return false;
                    require(values.size() == 4, "duplicate comments");
                    var comments = values.stream().map(SpaceModels.Comment.class::cast).toList();
                    require(comments.stream().map(SpaceModels.Comment::text).toList().equals(List.of(
                            "左边还有一个花苞。", "我刚刚才看见。", "你看得真仔细。", "明天再一起看。")), "comment order or text changed");
                    require(comments.get(2).replyTo() != null && FIRST.equals(comments.get(2).replyTo().id())
                            && comments.get(3).replyTo() != null && REPLY.equals(comments.get(3).replyTo().id()),
                            "nested reply points to another comment");
                    if (((List<?>) fieldValue(page, "commentRows")).size() != 4) return false;
                    put(CHECK, "discussionIds", comments.stream().map(c -> c.id().toString()).toList());
                    requestShot("demo-addon-flower-discussion", CHECK);
                    next(Step.DISCUSSION_SHOT);
                }
                case DISCUSSION_SHOT -> {
                    if (!shot("demo-addon-flower-discussion")) return false;
                    cancel();
                    if (PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                    next(Step.CLOSE_PHONE);
                }
                case CLOSE_PHONE -> {
                    if (PhoneOverlay.isVisible()) return false;
                    next(Step.MANUAL_STAGE);
                }
                case MANUAL_STAGE -> {
                    startDraft("private-legacy", automatic);
                    next(automatic ? Step.PRIVATE_MESSAGES : Step.WAIT_CLOSED);
                }
                case WAIT_CLOSED -> {
                    require(!PhoneOverlay.isVisible() && !(page instanceof ChatPage), "manual playback opened the handset");
                    if (System.nanoTime() - since < 850_000_000L) return false;
                    PhoneOverlay.toggle();
                    next(Step.PRIVATE_MESSAGES);
                }
                case PRIVATE_MESSAGES -> {
                    if (!PhoneOverlay.isVisible() || !(page instanceof ChatPage chat) || chat.isSplitting()) return false;
                    var rows = (List<?>) fieldValue(chat, "messages");
                    if (rows.size() < 2) return false;
                    List<String> maid = new ArrayList<>();
                    List<String> player = new ArrayList<>();
                    for (Object row : rows) {
                        String text = (String) read(row, "text");
                        if ((boolean) read(row, "isPlayer")) player.add(text);
                        else maid.add(text);
                    }
                    List<String> expected = com.huhutalk.client.settings.HuhuTalkClientSettings.isMessageAnimationEnabled()
                            ? com.huhutalk.util.MessageSplitter.split("听到了，我在。") : List.of("听到了，我在。");
                    put(CHECK, "observedMaidBubbles", List.copyOf(maid));
                    if (!maid.equals(expected)) return false;
                    require(player.equals(List.of("点名开始。")), "private player row duplicated or lost");
                    String mode = automatic ? "auto" : "manual";
                    put(CHECK, "private-" + mode, List.of(player.get(0), List.copyOf(maid)));
                    requestShot("demo-addon-private-" + mode, CHECK);
                    next(Step.PRIVATE_SHOT);
                }
                case PRIVATE_SHOT -> {
                    if (!shot("demo-addon-private-" + (automatic ? "auto" : "manual"))) return false;
                    cancel();
                    if (PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                    next(Step.RESET);
                }
                case RESET -> {
                    if (PhoneOverlay.isVisible()) return false;
                    require(!(PhoneOverlay.getCurrentPage() instanceof ChatPage), "stopped private chat still current");
                    if (!automatic) {
                        automatic = true;
                        next(Step.MANUAL_STAGE);
                    } else {
                        if (!enteredClosed) PhoneOverlay.toggle();
                        mark(CHECK, true, "named space, timed nested discussion and unversioned private chat with manual and automatic opening");
                        next(Step.DONE);
                    }
                }
                case DONE -> {}
            }
        } catch (Exception e) {
            put(CHECK, "failureStage", step.name());
            mark(CHECK, false, e.toString());
            finish(mc);
        }
        return step == Step.DONE;
    }

    void finish(Minecraft mc) {
        if (step == Step.DONE) return;
        try {
            if (ownsPlayback) cancel();
        } catch (Exception e) {
            put(CHECK, "cleanupFailure", e.toString());
        }
        next(Step.DONE);
    }

    private static boolean clickNewPost(Object page) throws Exception {
        int pad = geometry(page, "pad");
        int top = geometry(page, "listHeaderHeight") + pad - geometry(page, "scrollOffset");
        for (Object row : (List<?>) fieldValue(page, "rows")) {
            var view = (SpaceModels.PostView) read(row, "view");
            if (POST.equals(view.post().id())) {
                require(view.post().text().equals("第一朵花开了。"), "new post text differs");
                Object action = read(read(row, "actions"), "comments");
                int x = pad + geometry(action, "left") + geometry(action, "width") / 2;
                int y = top + geometry(row, "actionTop") + geometry(page, "controlHeight") / 2;
                require(y >= 0 && y < geometry(page, "contentViewHeight"), "comment button outside viewport");
                clickPhoneLocal(x, y + geometry(page, "contentTop") + PhoneOverlay.getStatusBarHeight());
                return true;
            }
            top += geometry(row, "height") + pad;
        }
        return false;
    }

    private void startDraft(String name, boolean auto) throws Exception {
        require((boolean) Class.forName(STORAGE).getMethod("load", String.class).invoke(null, name), "load failed: " + name);
        require((boolean) Class.forName(PLAYBACK).getMethod("stage", boolean.class).invoke(null, auto), "stage failed: " + name);
        ownsPlayback = true;
    }

    private void cancel() throws Exception {
        Class.forName(PLAYBACK).getMethod("cancel").invoke(null);
        ownsPlayback = false;
    }

    private boolean shot(String name) {
        if (!isShotDone()) return false;
        require(hasScenarioEvidence(CHECK, name + ".png"), "missing screenshot " + name);
        return true;
    }

    private void next(Step value) { step = value; since = System.nanoTime(); }
    private static boolean named(Object page, String name) { return page != null && page.getClass().getSimpleName().equals(name); }
    private static void require(boolean ok, String reason) { if (!ok) throw new IllegalStateException(reason); }
}
