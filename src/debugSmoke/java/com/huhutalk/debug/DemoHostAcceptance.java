package com.huhutalk.debug;

import com.huhutalk.api.phone.demo.DemoPhoneHost;
import com.huhutalk.api.phone.demo.DemoPhoneHost.*;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.SpaceLikersPayloads;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.FeedPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.SpacePhonePage;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

final class DemoHostAcceptance {
    static final String SPACE = "ui-demo-host-space";
    static final String ISOLATION = "ui-demo-host-isolation";
    private static final String PROBE = "huhutalk_acceptance_demo_space";
    private static final String AUTHOR_SHOT = "demo-space-author";
    private static final String MAID_SHOT = "demo-space-maid";
    private static final String DETAIL_SHOT = "demo-space-detail";
    private static final String CLEAN_SHOT = "demo-space-closed";
    private static final UUID PLAYER = id(1), MAID = id(2), POST = id(3), APPENDED = id(4);
    private static final UUID ROOT = id(5), REPLY = id(6), NESTED = id(7);
    private static final UUID MAID_POST = id(8);
    static final long OBSERVE_NANOS = 350_000_000L;
    private static final long TIME = 1_790_000_000_000L;

    private final long started = System.nanoTime();
    private final Wire wire = new Wire(started);
    private Session session;
    private Channel channel;
    private Object pages;
    private ResourceLocation skin;
    private List<?> baselineStack;
    private List<?> baselineReal;
    private long afterFrame;
    private int stage;
    private boolean feedReactivated;
    private boolean done;
    private final List<Boundary> boundaries = new ArrayList<>();
    private Object baselinePage;
    private List<?> desktopBaselineReal;
    private boolean feedRealRestored;
    private long boundaryAt;
    private UUID target;
    private CompletableFuture<Void> drained;
    private long failedAt;
    private boolean prepared;
    private final SpaceVisualAcceptance visual = new SpaceVisualAcceptance();
    private Object spaceModelDraw;
    private boolean openedPhone;
    private MainPage initialDesktop;
    private MainPage controlDesktop;
    private List<?> originalStack;
    private long restoringAt;
    private boolean stackRecovered;
    private long visualStarted;
    private long visualElapsed;
    private int likerStage;
    private boolean authorScrolled;
    private boolean scrollShotTaken;
    private final List<SpaceModels.Liker> expectedLikers = new ArrayList<>();

    private boolean restorePhone() throws Exception {
        if (controlDesktop != null && PhoneOverlay.getCurrentPage() == controlDesktop) PhoneOverlay.popPage();
        if (initialDesktop != null && PhoneOverlay.getCurrentPage() == initialDesktop) PhoneOverlay.popPage();
        stackRecovered = originalStack != null && originalStack.equals(stack());
        if (openedPhone && PhoneOverlay.isPhoneEntered()) PhoneOverlay.toggle();
        return stackRecovered && (!openedPhone || !PhoneOverlay.isVisible());
    }

    boolean tick(Minecraft mc, long frame) {
        if (restoringAt != 0) {
            try {
                if (!restorePhone() && System.nanoTime() - restoringAt < 2_000_000_000L) return false;
                boolean recovered = stackRecovered && (!openedPhone || !PhoneOverlay.isVisible());
                put(SPACE, "originalPhoneRestored", recovered);
                if (!recovered) mark(SPACE, false, "Original phone stack or visibility did not restore");
            } catch (Exception cleanup) {
                mark(SPACE, false, "Original phone restoration failed: " + cleanup);
            }
            return true;
        }
        if (failedAt != 0) {
            if (drained != null && !drained.isDone() && System.nanoTime() - failedAt < OBSERVE_NANOS) return false;
            finish(mc);
            return false;
        }
        try {
            long now = System.nanoTime();
            if (visualStarted == 0) {
                require(now - started - visualElapsed < 22_000_000_000L, "space stage timed out at " + stage);
            } else {
                require(now - visualStarted < 5_000_000_000L, "additional visual checks timed out at " + stage);
            }
            if (stage == 0) {
                if (!prepared) {
                    originalStack = stack();
                    prepared = true;
                    openedPhone = !PhoneOverlay.isVisible();
                    if (openedPhone) PhoneOverlay.toggle();
                    spaceModelDraw = readStatic(com.huhutalk.client.render.PhoneScreenTarget.class, "lastRedrawAt");
                    PhoneOverlay.requestRedraw();
                    afterFrame = frame;
                    return false;
                }
                if (frame <= afterFrame || !PhoneOverlay.isPhoneEntered() || PhoneOverlay.getPhoneWidth() <= 0 || !uiSettled()) return false;
                if (PhoneOverlay.getRenderMode() == PhoneOverlay.RenderMode.MODEL
                        && java.util.Objects.equals(spaceModelDraw, readStatic(
                                com.huhutalk.client.render.PhoneScreenTarget.class, "lastRedrawAt"))) return false;
                visual.begin(mc);
                start(mc);
            } else if (frame <= afterFrame || !uiSettled()) {
                return false;
            } else {
                switch (stage) {
                    case 1 -> {
                        require(PhoneOverlay.getCurrentPage() instanceof MainPage, "ordinary desktop page unavailable");
                        if (!observedInterval()) return false;
                        boundary("open-feed-control");
                        PhoneOverlay.popPage();
                        require(PhoneOverlay.getCurrentPage() instanceof FeedPage, "ordinary Feed unavailable");
                        boundary("feed-control");
                    }
                    case 2 -> {
                        if (!observedInterval() || !pendingSpace().isEmpty()) return false;
                        if (!(fieldValue(PhoneOverlay.getCurrentPage(), "loadedPages") instanceof Integer count)
                                || count <= 0) return false;
                        controlPage = PhoneOverlay.getCurrentPage();
                        controlImages = loadedFeedImages(controlPage);
                        if (controlImages.isEmpty()) return false;
                        if (controlFence == null) {
                            controlFence = new CompletableFuture<>();
                            channel.eventLoop().execute(() -> controlFence.complete(null));
                            return false;
                        }
                        if (!controlFence.isDone()) return false;
                        controlPosts = List.copyOf((List<?>) fieldValue(controlPage, "posts"));
                        controlTextures = feedTextures(controlPage);
                        controlScroll = geometry(controlPage, "scrollOffset");
                        controlPages = count;
                        controlCursor = fieldValue(controlPage, "nextCursor");
                        put(ISOLATION, "controlFeedState", Map.of("page", pageId(controlPage),
                                "postCount", controlPosts.size(), "imageCount", controlImages.size(),
                                "scrollOffset", controlScroll, "loadedPages", controlPages));
                        put(ISOLATION, "ordinaryFeedLoaded", true);
                        enter("feed", PLAYER);
                    }
                    case 3 -> {
                        boundary("feed-demo-update");
                        var author = authorPage();
                        requirePosts(author, PLAYER, POST);
                        require(fieldValue(author, "posts") instanceof List<?> posts
                                && posts.getFirst() instanceof SpaceModels.PostView view && view.commentCount() == 2,
                                "preset comments were not loaded with the post");
                        put(SPACE, "presetRendered", true);
                        var extra = new Post(APPENDED, PLAYER, TIME + 10, "散步回来了");
                        session.putPost(extra);
                        session.putPost(extra);
                        var nested = new Comment(NESTED, POST, MAID, TIME + 3, "桥头见", REPLY);
                        session.putComment(nested);
                        session.putComment(nested);
                    }
                    case 4 -> {
                        var author = authorPage();
                        requirePosts(author, PLAYER, APPENDED, POST);
                        require(checkSkin(mc), "registered avatar head or hat pixels differ");
                        put(SPACE, "avatar", Map.of("texture", skin.toString(), "headAndHatPixels", true));
                        put(SPACE, "appendedPostDeduplicated", true);
                        requireDefaultCover(author);
                        requestShot(AUTHOR_SHOT, SPACE);
                    }
                    case 5 -> {
                        var author = authorPage();
                        int solidOffset = Math.max(1, geometry(fieldValue(author, "cover"), "bannerHeight")
                                - geometry(author, "navHeight"));
                        if (visualStarted == 0) {
                            requireShot(AUTHOR_SHOT);
                            SpaceVisualAcceptance.shot(AUTHOR_SHOT, SPACE);
                            visualStarted = System.nanoTime();
                            if (geometry(author, "maxScroll") < solidOffset) {
                                session.putPost(new Post(id(9), PLAYER, TIME - 1, "沿湖散步\n桥边喝茶\n在码头看夕阳\n绕过柳树回家"));
                                afterFrame = frame;
                                return false;
                            }
                        }
                        if (!authorScrolled) {
                            int offset = geometry(author, "scrollOffset");
                            if (offset < solidOffset) SpaceVisualAcceptance.scrollContent(author, solidOffset - offset + 1);
                            authorScrolled = true;
                            afterFrame = frame;
                            return false;
                        }
                        if (!scrollShotTaken) {
                            require(geometry(author, "scrollOffset") >= solidOffset, "author navigation is not solid");
                            SpaceVisualAcceptance.shot("demo-space-scroll", SPACE);
                            scrollShotTaken = true;
                            target = POST;
                            boundary("feed-demo-discussion");
                        }
                        var click = SpaceVisualAcceptance.discuss(author, POST);
                        if (click == null) {
                            afterFrame = frame;
                            return false;
                        }
                        put(SPACE, "detailClickContent", click);
                        finishVisualWindow();
                        boundary("feed-demo-detail");
                    }
                    case 6 -> {
                        var current = PhoneOverlay.getCurrentPage();
                        require(current != null && current.getClass().getName().equals("com.huhutalk.phone.pages.SpacePostPage"), "discussion click did not open detail");
                        require(POST.equals(fieldValue(current, "postId")), "detail opened the wrong post");
                        require(fieldValue(current, "post") instanceof SpaceModels.PostView view
                                && POST.equals(view.post().id()), "detail did not load the selected post");
                        require(fieldValue(current, "comments") instanceof List<?> comments
                                && comments.size() == 3
                                && comment(comments.get(0), ROOT, PLAYER, null, null)
                                && comment(comments.get(1), REPLY, MAID, ROOT, PLAYER)
                                && comment(comments.get(2), NESTED, MAID, REPLY, MAID),
                                "detail comments have incorrect identity, author, target or count");
                        require(fieldValue(current, "commentRows") instanceof List<?> rows && rows.size() == 3,
                                "detail reply layout was not rendered");
                        put(SPACE, "detailAndReplyChainDeduplicated", true);
                        requestShot(DETAIL_SHOT, SPACE);
                    }
                    case 7 -> {
                        if (visualStarted == 0) {
                            requireShot(DETAIL_SHOT);
                            require(fieldValue(fieldValue(PhoneOverlay.getCurrentPage(), "likers"), "open") == null,
                                    "detail must start with the liker list collapsed");
                            SpaceVisualAcceptance.shot(DETAIL_SHOT, SPACE);
                            visualStarted = System.nanoTime();
                            boundary("feed-demo-likers");
                        }
                        if (!exerciseLikers()) {
                            afterFrame = frame;
                            return false;
                        }
                        finishVisualWindow();
                        target = MAID;
                        boundary("feed-demo-open-maid");
                        session.openSpace(MAID);
                        boundary("feed-demo-maid");
                    }
                    case 8 -> {
                        var author = authorPage();
                        require(SpaceSubject.maid(MAID.toString()).equals(fieldValue(author, "author")),
                                "maid author target differs");
                        requirePosts(author, MAID, MAID_POST);
                        put(SPACE, "maidPresetOnly", true);
                        requireDefaultCover(author);
                        requestShot(MAID_SHOT, SPACE);
                    }
                    case 9 -> {
                        requireShot(MAID_SHOT);
                        SpaceVisualAcceptance.shot(MAID_SHOT, SPACE);
                        close("feed");
                        boundary("feed-closed-handle-check");
                        require(fieldValue(pages, "avatars") instanceof Map<?, ?> avatars && avatars.isEmpty()
                                && mc.getTextureManager().getTexture(skin, null) == null, "demo texture remains");
                        try {
                            session.openSpace(PLAYER);
                            throw new IllegalStateException("closed handle accepted openSpace");
                        } catch (IllegalStateException closed) {
                            require("Demo phone session is closed".equals(closed.getMessage()), closed.getMessage());
                        }
                        try (var next = DemoPhoneHost.open()) {
                            next.putActor(new Actor(PLAYER, ActorKind.PLAYER, "Reused actor key", null));
                        }
                        put(SPACE, "cleanup", Map.of("stackRestored", true, "textureReleased", true,
                                "closedHandleRejected", true, "newSessionUsable", true));
                    }
                    case 10 -> {
                        if (!feedReactivated) {
                            if (readStatic(SpacePhonePage.class, "activePage") != baselinePage) return false;
                            requireRestoredFeed();
                            boundary("feed-restored");
                            requestShot(CLEAN_SHOT, SPACE);
                            feedReactivated = true;
                            return false;
                        }
                        if (!observedInterval() || !pendingSpace().isEmpty()) return false;
                        requireShot(CLEAN_SHOT);
                        requireRestoredFeed();
                        require(fieldValue(baselinePage, "loadedPages") instanceof Integer count
                                && count > 0, "restored Feed did not load");
                        require(baselinePage == controlPage, "restored Feed differs from control instance");
                        require(controlPosts.equals(fieldValue(baselinePage, "posts"))
                                && controlTextures.equals(feedTextures(baselinePage))
                                && loadedFeedImages(baselinePage).containsAll(controlImages)
                                && Integer.valueOf(controlPages).equals(fieldValue(baselinePage, "loadedPages"))
                                && controlCursor.equals(fieldValue(baselinePage, "nextCursor"))
                                && controlScroll == geometry(baselinePage, "scrollOffset"),
                                "restored Feed lost posts, textures, pagination or scroll");
                        put(ISOLATION, "sameFeedStateRetained", true);
                        boundary("feed-restored-stable");
                        feedRealRestored = baselineReal.equals(realState());
                        put(ISOLATION, "feedRealStateUnchanged", feedRealRestored);
                        boundary("open-desktop-control");
                        controlDesktop = new MainPage();
                        PhoneOverlay.pushPage(controlDesktop);
                        require(PhoneOverlay.getCurrentPage() instanceof MainPage, "ordinary desktop page unavailable");
                        baselinePage = PhoneOverlay.getCurrentPage();
                        boundary("desktop-control");
                    }
                    case 11 -> {
                        if (!observedInterval() || !pendingSpace().isEmpty()) return false;
                        require(PhoneOverlay.getCurrentPage() == baselinePage, "message control page changed");
                        desktopBaselineReal = realState();
                        enter("desktop", PLAYER);
                    }
                    case 12 -> {
                        requirePosts(authorPage(), PLAYER, POST);
                        close("desktop");
                        boundary("desktop-restored");
                    }
                    case 13 -> {
                        if (!observedInterval() || !pendingSpace().isEmpty()) return false;
                        require(stack().equals(baselineStack), "ordinary desktop stack changed after restoration");
                        boundary("observation-end");
                        drain();
                    }
                    case 14 -> {
                        if (!drained.isDone()) return false;
                        mark(SPACE, true, "Player and maid author pages, discussion, avatar and session cleanup observed");
                        addEvidence(ISOLATION, CLEAN_SHOT + ".png");
                        finish(mc);
                        return false;
                    }
                    default -> throw new IllegalStateException("Unknown space stage " + stage);
                }
            }
            afterFrame = frame;
            stage++;
            return false;
        } catch (Exception failure) {
            mark(SPACE, false, "Stage " + stage + ": " + failure);
            failedAt = System.nanoTime();
            if (channel != null && channel.isActive() && channel.pipeline().get(PROBE) == wire) {
                try {
                    closeAfterFailure();
                } catch (Exception cleanup) {
                    put(ISOLATION, "cleanupError", cleanup.toString());
                } finally {
                    drain();
                }
                return false;
            }
            finish(mc);
            return false;
        }
    }

    private void finishVisualWindow() {
        visualElapsed += System.nanoTime() - visualStarted;
        visualStarted = 0;
    }

    private boolean exerciseLikers() throws Exception {
        var detail = PhoneOverlay.getCurrentPage();
        require(POST.equals(fieldValue(detail, "postId")), "liker interaction left the selected detail");
        Object state = fieldValue(detail, "likers");
        int pageSize = SpaceModels.LIKER_PAGE_SIZE;
        switch (likerStage) {
            case 0 -> {
                if (!clickLikers(detail, false)) return false;
            }
            case 1 -> {
                require(POST.equals(fieldValue(state, "open"))
                        && expectedLikers.subList(0, pageSize).equals(fieldValue(state, "entries"))
                        && Integer.valueOf(pageSize).equals(fieldValue(state, "next")), "incorrect first liker page");
                SpaceVisualAcceptance.shot("demo-likes-open", SPACE);
            }
            case 2 -> {
                if (!clickLikers(detail, true)) return false;
            }
            case 3 -> {
                require(POST.equals(fieldValue(state, "open"))
                        && expectedLikers.subList(pageSize, expectedLikers.size()).equals(fieldValue(state, "entries"))
                        && Integer.valueOf(0).equals(fieldValue(state, "next")), "incorrect final liker page");
                int offset = geometry(detail, "scrollOffset");
                if (offset > 0) {
                    SpaceVisualAcceptance.scrollContent(detail, -offset - 1);
                    require(geometry(detail, "scrollOffset") < offset, "could not reveal the final liker page");
                    return false;
                }
                SpaceVisualAcceptance.shot("demo-likes-next", SPACE);
            }
            case 4 -> {
                if (!clickLikers(detail, false)) return false;
            }
            case 5 -> {
                require(fieldValue(state, "open") == null && List.of().equals(fieldValue(state, "entries"))
                        && Integer.valueOf(0).equals(fieldValue(state, "next")), "liker list did not collapse");
                put(SPACE, "likerPages", Map.of("first", pageSize, "last", expectedLikers.size() - pageSize,
                        "collapsed", true));
                return true;
            }
            default -> throw new IllegalStateException("Unknown liker stage " + likerStage);
        }
        likerStage++;
        return false;
    }

    private boolean clickLikers(Object detail, boolean next) throws Exception {
        Object card = fieldValue(detail, "card");
        Object layout = read(card, "likers");
        int pad = geometry(detail, "pad");
        int control = geometry(detail, "controlHeight");
        int line = geometry(detail, "lineHeight");
        int width = geometry(layout, next ? "nextWidth" : "toggleWidth");
        require(width > 0, "missing liker control");
        int top = pad + geometry(card, "actionTop") + control
                + (List.class.cast(read(layout, "lines")).size() - 1) * line;
        int hitTop = top + (next ? line : 0);
        int hitHeight = next ? control : line;
        int right = PhoneOverlay.getPhoneWidth() - 2 * pad;
        int left = right - width;
        int logicalY = hitTop + hitHeight / 2;
        var click = SpaceVisualAcceptance.clickContent(detail, left + width / 2, logicalY,
                next ? "next liker page" : "liker toggle");
        if (click == null) return false;
        String action = next ? "nextLikerClick" : likerStage == 0 ? "openLikerClick" : "collapseLikerClick";
        put(SPACE, action, Map.of("content", click, "logicalY", logicalY, "scrollOffset", logicalY - click.get("y"),
                "left", left, "right", right, "top", hitTop, "bottom", hitTop + hitHeight));
        return true;
    }

    private void drain() {
        var fence = new CompletableFuture<Void>();
        drained = fence;
        channel.eventLoop().execute(() -> fence.complete(null));
    }

    private void closeAfterFailure() {
        if (session == null) return;
        boundary("failure-cleanup");
        session.close();
        boundary("failure-cleanup-returned");
    }

    private void start(Minecraft mc) throws Exception {
        put(SPACE, "scope", "Standalone host, space phase");
        put(ISOLATION, "scope", "Standalone host, space phase outbound window");
        mark(ISOLATION, false, "Observation pending");
        require(mc.getSingleplayerServer() != null && mc.getConnection() != null, "integrated client unavailable");
        channel = mc.getConnection().getConnection().channel();
        require(channel.isActive() && channel.pipeline().get(PROBE) == null, "active client pipeline unavailable");
        channel.pipeline().addBefore("packet_handler", PROBE, wire);
        put(ISOLATION, "installedAtNanos", System.nanoTime() - started);
        put(ISOLATION, "coverage", "All HuhuTalk custom payload IDs and aggregate ordinary outbound packet count");
        boundary("ordinary-preparation");
        require(PhoneOverlay.getCurrentPage() instanceof FeedPage, "expected Feed after ordinary publication");
        initialDesktop = new MainPage();
        PhoneOverlay.pushPage(initialDesktop);
        boundary("initial-desktop");
        var screen = display(mc);
        screen.put("phoneMode", PhoneOverlay.getRenderMode().name());
        put(SPACE, "display", screen);
        put(SPACE, "presetTimeMillis", TIME);
    }

    private void enter(String scenario, UUID actor) throws Exception {
        baselineStack = stack();
        baselinePage = PhoneOverlay.getCurrentPage();
        if ("feed".equals(scenario)) baselineReal = realState();
        target = actor;
        boundary(scenario + "-demo-enter");
        session = DemoPhoneHost.open();
        pages = fieldValue(session, "pages");
        session.putActor(new Actor(PLAYER, ActorKind.PLAYER, "Demo player", avatarPng()));
        session.putActor(new Actor(MAID, ActorKind.MAID, "Demo maid", null));
        session.putPost(new Post(POST, PLAYER, TIME, "湖边的晚霞"));
        session.putPost(new Post(MAID_POST, MAID, TIME, "今天的茶会"));
        session.putComment(new Comment(ROOT, POST, PLAYER, TIME + 1, "照片真好看", null));
        session.putComment(new Comment(REPLY, POST, MAID, TIME + 2, "下次一起去", ROOT));
        if ("feed".equals(scenario)) {
            for (int i = 0; i < SpaceModels.LIKER_PAGE_SIZE + 3; i++) {
                UUID likerId = id(100 + i);
                String name = "访客" + (i + 1);
                session.putActor(new Actor(likerId, ActorKind.PLAYER, name, null));
                session.like(POST, likerId);
                expectedLikers.add(new SpaceModels.Liker(SpaceSubject.player(likerId), name));
            }
        }
        session.openSpace(actor);
        boundary(scenario + "-demo-author");
    }

    private void close(String scenario) throws Exception {
        boundary(scenario + "-closing");
        session.close();
        require(stack().equals(baselineStack), "demo pages remain or ordinary stack changed");
        target = null;
        boundary(scenario + "-close-returned");
    }

    private List<C2SSpacePacket.ReadImage> controlImages = List.of();
    private CompletableFuture<Void> controlFence;
    private List<?> controlPosts;
    private Map<?, ?> controlTextures;
    private int controlScroll;
    private int controlPages;
    private Object controlCursor;

    private static Map<?, ?> feedTextures(Object page) throws Exception {
        return Map.copyOf((Map<?, ?>) fieldValue(fieldValue(page, "cards"), "textures"));
    }
    private Object controlPage;

    static List<C2SSpacePacket.ReadImage> loadedFeedImages(Object page) throws Exception {
        require(page instanceof FeedPage && fieldValue(page, "demo") == null
                && readStatic(SpacePhonePage.class, "activePage") == page, "ordinary active Feed unavailable");
        var cards = fieldValue(page, "cards");
        if (!(fieldValue(cards, "textures") instanceof Map<?, ?> textures)
                || !(fieldValue(page, "rows") instanceof List<?> rows)) {
            throw new IllegalStateException("Formal Feed card textures unavailable");
        }
        var images = new ArrayList<C2SSpacePacket.ReadImage>();
        for (Object key : textures.keySet()) {
            if (!(read(key, "postId") instanceof UUID postId) || !(read(key, "hash") instanceof String hash)
                    || List.of(POST, MAID_POST, APPENDED).contains(postId)) continue;
            for (Object row : rows) {
                if (read(row, "view") instanceof SpaceModels.PostView view
                        && postId.equals(view.post().id())
                        && view.post().images().stream().anyMatch(image -> hash.equals(image.sha256()))) {
                    images.add(new C2SSpacePacket.ReadImage(postId, hash));
                    break;
                }
            }
        }
        return List.copyOf(images);
    }

    private void requireRestoredFeed() throws Exception {
        require(baselinePage instanceof FeedPage && PhoneOverlay.getCurrentPage() == baselinePage
                && fieldValue(baselinePage, "demo") == null
                && fieldValue(baselinePage, "subscription") != null
                && readStatic(SpacePhonePage.class, "activePage") == baselinePage, "ordinary Feed restoration unverified");
    }

    private boolean observedInterval() {
        return System.nanoTime() - started - boundaryAt >= OBSERVE_NANOS;
    }

    private void boundary(String phase) {
        boundaryAt = System.nanoTime() - started;
        var boundary = new Boundary(phase, boundaryAt, pageId(PhoneOverlay.getCurrentPage()),
                pageId(baselinePage), target == null ? "" : target.toString());
        boundaries.add(boundary);
        // Connection writes and these markers share the integrated channel's event-loop queue.
        wire.mark(channel, boundary);
    }

    static String pageId(Object page) {
        return page == null ? "" : page.getClass().getSimpleName() + "@" + Integer.toHexString(System.identityHashCode(page));
    }

    void finish(Minecraft mc) {
        if (done) return;
        done = true;
        try {
            if (stage < 14 && failedAt == 0 && channel != null) closeAfterFailure();
            boolean restored = feedRealRestored && desktopBaselineReal != null && desktopBaselineReal.equals(realState());
            put(ISOLATION, "realStateUnchanged", restored);
            boolean sameChannel = channel != null && channel.isActive() && mc.getConnection() != null
                    && channel == mc.getConnection().getConnection().channel();
            if (channel != null && channel.pipeline().get(PROBE) == wire) channel.pipeline().remove(PROBE);
            var observation = wire.snapshot();
            put(ISOLATION, "removedAtNanos", System.nanoTime() - started);
            boolean removed = channel != null && channel.pipeline().get(PROBE) == null;
            put(ISOLATION, "probeRemoved", removed);
            put(ISOLATION, "sameActiveClientChannel", sameChannel);
            put(ISOLATION, "ordinaryOutboundCount", observation.ordinary());
            put(ISOLATION, "ordinaryOutboundTypes", observation.ordinaryTypes());
            put(ISOLATION, "realStateCoverage", "Space session and pending requests, real call state, video capture and remote dimensions, group media read/upload");
            put(ISOLATION, "boundaries", boundaries.stream().map(Boundary::evidence).toList());
            var traffic = observation.modPackets();
            put(ISOLATION, "huhutalkOutbound", traffic.stream().map(Outbound::evidence).toList());
            var controls = traffic.stream().filter(packet -> packet.feedIn("feed-control")).toList();
            var controlReads = traffic.stream().filter(packet -> packet.imageIn("feed-control")).toList();
            boolean matchedImages = !controlReads.isEmpty() && controlReads.stream()
                    .allMatch(packet -> controlImages.contains(packet.image()));
            var unexpected = traffic.stream()
                    .filter(packet -> !controls.contains(packet) && !controlReads.contains(packet)).toList();
            boolean sequence = controls.size() == 1 && matchedImages && unexpected.isEmpty()
                    && traffic.getFirst().equals(controls.getFirst());
            put(ISOLATION, "ordinaryFeedControl", controls.stream().map(Outbound::evidence).toList());
            put(ISOLATION, "ordinaryImageControl", controlReads.stream().map(Outbound::evidence).toList());
            put(ISOLATION, "exactOrdinaryReadSequence", sequence);
            put(ISOLATION, "unexpectedOutbound", unexpected.stream().map(Outbound::evidence).toList());
            boolean covered = stage == 14 && failedAt == 0 && drained.isDone() && sameChannel && removed && observation.ordinary() > 0;
            mark(ISOLATION, covered && restored && sequence,
                    !covered ? "Space window coverage unverified"
                            : !restored ? "Formal space or real media state changed"
                            : !sequence ? "Ordinary Feed and image sequence unverified or extra outbound traffic"
                            : "Ordinary Feed and image reads observed before demo; no additional HuhuTalk outbound through recovery");
        } catch (Exception failure) {
            mark(ISOLATION, false, "Cleanup or observation failed: " + failure);
        } finally {
            if (channel != null && channel.pipeline().get(PROBE) == wire) channel.pipeline().remove(PROBE);
            visual.restore(mc);
            restoringAt = System.nanoTime();
            try {
                restorePhone();
            } catch (Exception cleanup) {
                mark(SPACE, false, "Original phone restoration failed: " + cleanup);
            }
        }
    }

    static List<?> realState() throws Exception {
        var voice = VoiceCallClient.snapshot();
        return Arrays.asList(readStatic(SpaceClient.class, "session"),
                pendingSpace(), Map.copyOf(Map.class.cast(readStatic(SpaceClient.class, "LIKERS"))),
                PlayerCallClient.snapshot(), voice.active(), voice.maidId(), voice.phase(), voice.muted(),
                readStatic(PlayerCallVideoCapture.class, "callId"), PlayerCallVideoCapture.isRear(),
                readStatic(PlayerCallRemoteVideoTexture.class, "groupCall"),
                PlayerCallRemoteVideoTexture.width(), PlayerCallRemoteVideoTexture.height(),
                readStatic(GroupMediaClient.class, "upload"), readStatic(GroupMediaClient.class, "read"));
    }

    static Map<?, ?> pendingSpace() throws Exception {
        if (readStatic(SpaceClient.class, "PENDING") instanceof Map<?, ?> pending) return Map.copyOf(pending);
        throw new IllegalStateException("Formal space requests unavailable");
    }

    private static Object authorPage() {
        var current = PhoneOverlay.getCurrentPage();
        if (current != null && current.getClass().getName().equals("com.huhutalk.phone.pages.AuthorSpacePage")) return current;
        throw new IllegalStateException("Expected real author space page");
    }

    private static void requirePosts(Object author, UUID actor, UUID... expected) throws Exception {
        require(fieldValue(author, "posts") instanceof List<?> posts
                && posts.stream().map(row -> row instanceof SpaceModels.PostView view
                && actor.toString().equals(view.post().author().id()) ? view.post().id() : null)
                .toList().equals(List.of(expected)), "author posts differ from expected IDs/order");
        require(fieldValue(author, "rows") instanceof List<?> rows && rows.size() == expected.length,
                "author row layout was not rendered");
    }

    private static boolean comment(Object value, UUID id, UUID author, UUID target, UUID targetAuthor) {
        if (!(value instanceof SpaceModels.Comment comment) || !id.equals(comment.id())
                || !author.toString().equals(comment.author().id())) return false;
        var reply = comment.replyTo();
        return target == null ? reply == null : reply != null && target.equals(reply.id())
                && targetAuthor.toString().equals(reply.author().id());
    }

    private static void requireDefaultCover(Object author) throws Exception {
        Object cover = fieldValue(author, "cover");
        require(fieldValue(cover, "photo") == null && fieldValue(cover, "texture") == null,
                "demo author must use the default cover");
    }

    private boolean checkSkin(Minecraft mc) throws Exception {
        if (!(fieldValue(pages, "avatars") instanceof Map<?, ?> avatars)
                || avatars.get(PLAYER) == null || !(read(avatars.get(PLAYER), "id") instanceof ResourceLocation id)) {
            return false;
        }
        skin = id;
        if (!(mc.getTextureManager().getTexture(id, null) instanceof DynamicTexture texture)) return false;
        var pixels = texture.getPixels();
        return pixels != null && pixels.getWidth() == 64 && pixels.getHeight() == 64
                && pixels.getPixelRGBA(8, 8) == 0xff2050ef
                && pixels.getPixelRGBA(42, 10) == 0xff50dd22
                && pixels.getPixelRGBA(40, 8) == 0;
    }

    private static byte[] avatarPng() throws Exception {
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        for (int y = 8; y < 16; y++) {
            for (int x = 8; x < 16; x++) image.setRGB(x, y, 0xffef5020);
        }
        for (int y = 10; y < 14; y++) {
            for (int x = 42; x < 46; x++) image.setRGB(x, y, 0xff22dd50);
        }
        var bytes = new ByteArrayOutputStream();
        require(ImageIO.write(image, "png", bytes), "PNG encoder unavailable");
        return bytes.toByteArray();
    }

    static List<?> stack() throws Exception {
        if (readStatic(PhoneOverlay.class, "pageStack") instanceof Collection<?> stack) return List.copyOf(stack);
        throw new IllegalStateException("Phone page stack unavailable");
    }

    static Object readStatic(Class<?> type, String name) throws Exception {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    static Object read(Object target, String name) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            for (var method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == 0) {
                    method.setAccessible(true);
                    return method.invoke(target);
                }
            }
            type = type.getSuperclass();
        }
        throw new NoSuchMethodException(name);
    }

    static int geometry(Object target, String name) throws Exception {
        if (read(target, name) instanceof Integer value) return value;
        throw new IllegalStateException("Missing geometry " + name);
    }

    private static void requireShot(String name) {
        require(isShotDone() && hasScenarioEvidence(SPACE, name + ".png"), "Screenshot missing: " + name);
    }

    private static UUID id(long key) {
        return new UUID(0x4855485544454d4fL, key);
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    record Boundary(String phase, long at, String current, String restore, String target) {
        Map<String, ?> evidence() {
            return Map.of("phase", phase, "clientNanos", at, "page", current,
                    "restorePage", restore, "demoTarget", target);
        }
    }

    record Outbound(long at, String type, String operation, String target,
                            C2SSpacePacket.Feed feed, C2SSpacePacket.ReadImage image, Boundary boundary) {
        boolean feedIn(String phase) {
            return feed != null && feed.cursor() == 0 && feed.limit() == 12 && in(phase);
        }

        boolean imageIn(String phase) {
            return image != null && in(phase);
        }

        private boolean in(String phase) {
            return type.equals(C2SSpacePacket.TYPE.id().toString())
                    && boundary != null && at >= boundary.at() && phase.equals(boundary.phase())
                    && boundary.current().startsWith("FeedPage@") && boundary.target().isEmpty();
        }

        Map<String, ?> evidence() {
            return Map.of("outboundNanos", at, "type", type, "operation", operation,
                    "operationTarget", target, "feedPageSize", feed == null ? 0 : feed.limit(),
                    "feedFirstPage", feed != null && feed.cursor() == 0,
                    "boundary", boundary == null ? Map.of() : boundary.evidence());
        }
    }

    record Observation(int ordinary, List<String> ordinaryTypes, List<Outbound> modPackets) {}

    private static String operationTarget(C2SSpacePacket.Operation operation) {
        return switch (operation) {
            case C2SSpacePacket.Feed ignored -> "global-feed";
            case C2SSpacePacket.Author op -> subjectTarget(op.author());
            case C2SSpacePacket.Detail op -> postTarget(op.postId());
            case C2SSpacePacket.Comments op -> postTarget(op.postId());
            case C2SSpacePacket.Like op -> postTarget(op.postId());
            case C2SSpacePacket.Comment op -> postTarget(op.postId());
            case C2SSpacePacket.Forward op -> postTarget(op.postId()) + "/" + subjectTarget(op.recipient());
            case C2SSpacePacket.ReadImage op -> postTarget(op.postId());
            case C2SSpacePacket.ReadVoice op -> postTarget(op.postId());
            case C2SSpacePacket.ProfileOperation op -> subjectTarget(op.subject());
            case null, default -> "";
        };
    }

    private static String subjectTarget(SpaceSubject subject) {
        return PLAYER.toString().equals(subject.id()) || MAID.toString().equals(subject.id())
                ? subject.id() : "ordinary-" + subject.kind().name();
    }

    private static String postTarget(UUID post) {
        return List.of(POST, MAID_POST, APPENDED).contains(post) ? post.toString() : "ordinary-post";
    }

    static final class Wire extends ChannelOutboundHandlerAdapter {
        private final long started;

        Wire(long started) {
            this.started = started;
        }

        void mark(Channel channel, Boundary marker) {
            channel.eventLoop().execute(() -> boundary = marker);
        }
        private int ordinary;
        private final java.util.Set<String> ordinaryTypes = new java.util.LinkedHashSet<>();
        private final List<Outbound> modPackets = new ArrayList<>();
        // Only the channel event loop accesses this marker.
        private Boundary boundary;

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            try {
                observe(msg);
            } finally {
                ctx.write(msg, promise);
            }
        }

        private synchronized void observe(Object msg) {
            if (msg instanceof ServerboundCustomPayloadPacket packet
                    && "huhutalk".equals(packet.payload().type().id().getNamespace())) {
                long at = System.nanoTime() - started;
                var operation = switch (packet.payload()) {
                    case C2SSpacePacket space -> space.operation();
                    case C2SSpacePacket.PrivacyPacket privacy -> privacy.request().operation();
                    case C2SSpacePacket.ProfilePacket profile -> profile.request().operation();
                    default -> null;
                };
                var likerRequest = packet.payload() instanceof SpaceLikersPayloads.Request request ? request : null;
                modPackets.add(new Outbound(at, packet.payload().type().id().toString(),
                        likerRequest != null ? "Likers" : operation == null ? "unknown" : operation.getClass().getSimpleName(),
                        likerRequest != null ? postTarget(likerRequest.postId()) : operationTarget(operation), operation instanceof C2SSpacePacket.Feed feed ? feed : null,
                        operation instanceof C2SSpacePacket.ReadImage image ? image : null, boundary));
            } else if (msg instanceof net.minecraft.network.protocol.Packet<?>) {
                ordinary++;
                ordinaryTypes.add(msg.getClass().getSimpleName());
            }
        }

        synchronized Observation snapshot() {
            return new Observation(ordinary, List.copyOf(ordinaryTypes), List.copyOf(modPackets));
        }
    }
}
