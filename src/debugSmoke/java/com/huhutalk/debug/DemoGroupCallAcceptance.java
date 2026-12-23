package com.huhutalk.debug;

import com.huhutalk.api.phone.demo.DemoPhoneHost;
import com.huhutalk.api.phone.demo.DemoPhoneHost.*;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneOverlay.RenderMode;
import com.huhutalk.phone.pages.FeedPage;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.IncomingVideoCallScreen;
import com.huhutalk.phone.pages.VideoCallPage;
import io.netty.channel.Channel;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;
import static com.huhutalk.debug.DemoHostAcceptance.*;

final class DemoGroupCallAcceptance {
    static final String GROUP = "ui-demo-host-group";
    static final String CALL = "ui-demo-host-call";
    private static final String PROBE = "huhutalk_acceptance_demo_group_call";
    private static final UUID PLAYER = new UUID(0x4855485544454d4fL, 20);
    private static final UUID MAID = new UUID(PLAYER.getMostSignificantBits(), 21);
    private static final UUID GROUP_ID = new UUID(PLAYER.getMostSignificantBits(), 22);
    private static final boolean LAYOUT = "1".equals(System.getenv("HUHUTALK_GROUP_LAYOUT"));
    private static final List<String> NAMES = LAYOUT ? List.of("阿澈", "小雨") : List.of("Demo player", "Demo maid");
    private Boolean savedStyle;
    private long layoutAt;
    private static final Group DEFINITION = new Group(GROUP_ID, LAYOUT ? "周末野餐小队" : "Demo group", List.of(PLAYER, MAID));
    private static final long TIME = 1_790_000_000_000L;
    private static final long DEADLINE = 22_000_000_000L;
    private static final long HELD_MIN_MILLIS = 1500;
    private static final int HELD_MIN_FRAMES = 12;

    private final long started = System.nanoTime();
    private final Wire wire = new Wire(started);
    private final List<Boundary> boundaries = new ArrayList<>();
    private Channel channel;
    private Session session;
    private Object calls;
    private Object groupPage;
    private List<?> normalStack;
    private MainPage background;
    private List<?> demoBaseline;
    private long backgroundAt;
    private long closedAt;
    private boolean returnStarted;
    private long returnAt;
    private FeedPage returnedFeed;
    private CompletableFuture<Observation> demoFence;
    private List<?> realBefore;
    private RenderMode originalMode;
    private ItemStack originalItem;
    private float originalPitch;
    private int slot;
    private long afterFrame;
    private long heldAt;
    private long heldFrame;
    private Object lastModelDraw;
    private int stage;
    private String shot;
    private String shotScenario;
    private String failure;
    private CompletableFuture<Void> fence;
    private long cleanupAt;
    private boolean closed;
    private boolean restored;
    private boolean finished;
    private boolean groupSampled;
    private boolean callSampled;
    private boolean realStateStable = true;

    boolean tick(Minecraft mc, long frame) {
        try {
            if (cleanupAt != 0) {
                if (System.nanoTime() - cleanupAt >= 2_000_000_000L || restore(mc)) {
                    if (fence == null || fence.isDone()
                            || System.nanoTime() - cleanupAt >= 2_000_000_000L) {
                        finish(mc);
                        return true;
                    }
                }
                return false;
            }
            require(System.nanoTime() - started < DEADLINE, "stage timed out");
            if (!uiSettled() || frame <= afterFrame) return false;
            if (shot != null) {
                if (!isShotDone()) return false;
                require(hasScenarioEvidence(shotScenario, shot + ".png"), "screenshot missing: " + shot);
                shot = null;
            }
            if (realBefore != null && !realBefore.equals(formalState())) {
                realStateStable = false;
                put(ISOLATION, "groupCallFirstChangedStage", stage);
                throw new IllegalStateException("formal group, call or media state changed");
            }
            if (!advance(mc, frame)) return false;
            stage++;
            afterFrame = frame;
            lastModelDraw = readStatic(PhoneScreenTarget.class, "lastRedrawAt");
            PhoneOverlay.requestRedraw();
        } catch (Exception exception) {
            failure = "Stage " + stage + ": " + exception;
            if (cleanupAt == 0) beginCleanup();
            else {
                finish(mc);
                return true;
            }
        }
        return false;
    }

    private boolean advance(Minecraft mc, long frame) throws Exception {
        switch (stage) {
            case 0 -> {
                originalMode = PhoneOverlay.getRenderMode();
                slot = mc.player.getInventory().selected;
                originalItem = mc.player.getInventory().getItem(slot).copy();
                originalPitch = mc.player.getXRot();
                normalStack = stack();
                require(!normalStack.isEmpty(), "ordinary phone stack unavailable");
                if (originalMode != RenderMode.FLOATING) PhoneOverlay.toggle();
            }
            case 1 -> {
                if (!rendered(RenderMode.FLOATING)) return false;
                if (background == null) {
                    background = new MainPage();
                    PhoneOverlay.pushPage(background);
                    require(PhoneOverlay.getCurrentPage() == background, "temporary group desktop unavailable");
                    backgroundAt = System.nanoTime();
                    afterFrame = frame;
                    return false;
                }
                require(PhoneOverlay.getCurrentPage() == background, "temporary group desktop changed");
                if (System.nanoTime() - backgroundAt < OBSERVE_NANOS || !pendingSpace().isEmpty()) return false;
                demoBaseline = stack();
                put(ISOLATION, "groupCallOriginalStack", normalStack.stream().map(DemoHostAcceptance::pageId).toList());
                put(ISOLATION, "groupCallDemoBaseline", demoBaseline.stream().map(DemoHostAcceptance::pageId).toList());
                require(mc.getSingleplayerServer() != null && mc.getConnection() != null,
                        "integrated client unavailable");
                channel = mc.getConnection().getConnection().channel();
                require(channel.isActive() && channel.pipeline().get(PROBE) == null,
                        "active client probe unavailable");
                channel.pipeline().addBefore("packet_handler", PROBE, wire);
                realBefore = formalState();
                put(GROUP, "roles", List.of(Map.of("id", PLAYER.toString(), "name", NAMES.get(0), "kind", "PLAYER"),
                        Map.of("id", MAID.toString(), "name", NAMES.get(1), "kind", "MAID")));
                put(CALL, "caller", Map.of("id", MAID.toString(), "name", NAMES.get(1), "kind", "MAID"));
                boundary("group-open");
                session = DemoPhoneHost.open();
                calls = fieldValue(session, "calls");
                session.putActor(new Actor(PLAYER, ActorKind.PLAYER, NAMES.get(0), null));
                session.putActor(new Actor(MAID, ActorKind.MAID, NAMES.get(1), null));
                session.defineGroup(DEFINITION);
                session.addGroupMessage(message(1, PLAYER, "First message"));
                session.addGroupMessage(message(2, MAID, "Second message"));
                session.openGroup(GROUP_ID);
                groupPage = PhoneOverlay.getCurrentPage();
            }
            case 2 -> {
                bubbles(GROUP, "floatingMessages", false);
                capture(mc, frame, GROUP, "demo-group-floating");
            }
            case 3 -> {
                boundary("call-floating-invite");
                session.showIncomingCall(new IncomingCall(new UUID(0, 31), MAID, CallDisplay.OVERLAY, null));
            }
            case 4 -> {
                if (!VoiceCallHud.hasRenderedDemoBanner() || bannerTop() < 0) return false;
                requirePending(CallDisplay.OVERLAY, null);
                capture(mc, frame, CALL, "demo-call-floating-banner");
            }
            case 5 -> {
                boundary("call-floating-reject");
                int margin = PhoneStatusBanner.margin();
                int size = PhoneStatusBanner.button();
                click(CALL, "rejectClick", PhoneOverlay.getPhoneWidth() - 2 * margin - size / 2.0,
                        bannerTop() + (PhoneStatusBanner.height() - size) / 2 + size / 2.0);
                requireIdle();
                require(PhoneOverlay.getCurrentPage() == groupPage, "reject changed group page");
                put(CALL, "rejected", true);
            }
            case 6 -> {
                boundary("group-switch-to-held");
                PhoneOverlay.toggle();
            }
            case 7 -> {
                if (PhoneOverlay.isVisible()) return false;
                mc.player.getInventory().setItem(slot, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                mc.player.setXRot(65);
                PhoneOverlay.armHolderAutoOpen();
                heldAt = System.nanoTime();
                heldFrame = frame;
            }
            case 8 -> {
                long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - heldAt);
                long elapsedFrames = frame - heldFrame;
                if (elapsedMillis < HELD_MIN_MILLIS || elapsedFrames < HELD_MIN_FRAMES
                        || !rendered(RenderMode.MODEL)) return false;
                bubbles(GROUP, "heldMessages", false);
                put(GROUP, "heldSampling", Map.of("minimumMillis", HELD_MIN_MILLIS,
                        "minimumFrames", HELD_MIN_FRAMES, "elapsedMillis", elapsedMillis,
                        "elapsedFrames", elapsedFrames));
                capture(mc, frame, GROUP, "demo-group-held");
                groupSampled = true;
            }
            case 9 -> {
                boundary("call-held-group-invite");
                session.showIncomingCall(new IncomingCall(new UUID(0, 32), MAID,
                        CallDisplay.PHONE_FULLSCREEN, GROUP_ID));
            }
            case 10 -> {
                if (!rendered(RenderMode.MODEL)
                        || readStatic(PhoneOverlay.class, "renderedDemoFullscreen") == null) return false;
                requirePending(CallDisplay.PHONE_FULLSCREEN, GROUP_ID);
                if (StyleProbe.sampleCall("invite")) return false;
                capture(mc, frame, CALL, "demo-call-held-invite");
            }
            case 11 -> {
                boundary("call-held-answer");
                var method = IncomingVideoCallScreen.class.getDeclaredMethod("button", int.class, int.class, boolean.class);
                method.setAccessible(true);
                clickButton("answerClick", method.invoke(null, PhoneOverlay.getPhoneWidth(), totalHeight(), true));
            }
            case 12 -> {
                var current = PhoneOverlay.getCurrentPage();
                if (!rendered(RenderMode.MODEL) || !(current instanceof VideoCallPage video)
                        || readStatic(PhoneOverlay.class, "renderedDemoVideo") != current) return false;
                require(video.isDemoCall() && NAMES.equals(fieldValue(video, "demoMembers"))
                        && Boolean.TRUE.equals(fieldValue(calls, "connected"))
                        && readStatic(PhoneOverlay.class, "demoIncoming") == null, "group call did not connect locally");
                put(CALL, "connectedMembers", NAMES);
                capture(mc, frame, CALL, "demo-call-held-connected");
            }
            case 13 -> {
                boundary("call-held-hangup");
                var method = VideoCallPage.class.getDeclaredMethod("demoHangup", int.class, int.class);
                method.setAccessible(true);
                clickButton("hangupClick", method.invoke(PhoneOverlay.getCurrentPage(), PhoneOverlay.getPhoneWidth(), totalHeight()));
                requireIdle();
                require(PhoneOverlay.getCurrentPage() == groupPage, "hangup did not return to original group page");
                put(CALL, "hungUpToOriginalGroup", true);
                callSampled = true;
                boundary("group-append-after-hangup");
                var third = message(3, MAID, "Third message");
                session.addGroupMessage(third);
                session.addGroupMessage(third);
            }
            case 14 -> {
                if (!rendered(RenderMode.MODEL)) return false;
                bubbles(GROUP, "afterHangupMessages", true);
                capture(mc, frame, GROUP, "demo-group-held-appended");
            }
            case 15 -> {
                if (!LAYOUT) {
                    beginCleanup();
                    return true;
                }
                savedStyle = HuhuTalkClientSettings.isModernChat();
                String[] lines = {"明天去野餐吧？", "好呀！", "要带什么呢？", "我带三明治。", "还有冰红茶！",
                        "那我带水果和蛋糕。", "去上次那片白桦林怎么样？", "好，就在湖边。", "那里还能看日落。",
                        "我先去铺好野餐垫。", "别忘了带相机呀！", "收到，桥头见！"};
                String senders = "PMMPPMMPPMMP";
                for (int i = 0; i < lines.length; i++)
                    session.addGroupMessage(message(4 + i, senders.charAt(i) == 'P' ? PLAYER : MAID, lines[i]));
                layoutStyle(true);
            }
            case 16, 17 -> {
                if (System.nanoTime() - layoutAt < 650_000_000L || !rendered(RenderMode.MODEL)) return false;
                require(PhoneOverlay.getCurrentPage() == groupPage, "lost group page");
                StyleProbe.shot(stage == 16 ? "group-modern" : "group-classic");
                if (stage == 16) layoutStyle(false);
                else beginCleanup();
            }
            default -> throw new IllegalStateException("unknown stage");
        }
        return true;
    }

    private static GroupMessage message(int sequence, UUID actor, String text) {
        return new GroupMessage(new UUID(0, 40 + sequence), GROUP_ID, actor, TIME + sequence, text);
    }

    private void bubbles(String scenario, String key, boolean appended) throws Exception {
        require(PhoneOverlay.getCurrentPage() == groupPage && groupPage instanceof GroupChatPage page && page.isDemo(),
                "real demo group page unavailable");
        require(DEFINITION.equals(read(fieldValue(groupPage, "demo"), "definition")), "group member order differs");
        if (!(fieldValue(groupPage, "wraps") instanceof List<?> wraps)) {
            throw new IllegalStateException("rendered bubbles unavailable");
        }
        String[] texts = {"First message", "Second message", "Third message"};
        List<Map<String, Object>> actual = new ArrayList<>();
        require(wraps.size() == (appended ? 3 : 2), "rendered bubble count differs");
        for (int i = 0; i < wraps.size(); i++) {
            if (!(read(wraps.get(i), "message") instanceof Message message)) {
                throw new IllegalStateException("rendered group message unavailable");
            }
            UUID actor = i == 0 ? PLAYER : MAID;
            require(actor.equals(message.sender().id()) && texts[i].equals(message.text()),
                    "rendered author or message order differs at " + i);
            actual.add(Map.of("actor", message.sender().id().toString(), "text", message.text(),
                    "sequence", message.sequence(), "role", NAMES.get(i == 0 ? 0 : 1)));
        }
        put(scenario, key, actual);
    }

    private void requirePending(CallDisplay form, UUID group) throws Exception {
        require(fieldValue(calls, "current") instanceof IncomingCall incoming
                && incoming.display() == form && MAID.equals(incoming.callerId())
                && java.util.Objects.equals(group, incoming.groupId())
                && Boolean.FALSE.equals(fieldValue(calls, "connected")), "pending invitation did not match");
    }

    private void requireIdle() throws Exception {
        require(fieldValue(calls, "current") == null && Boolean.FALSE.equals(fieldValue(calls, "connected"))
                && readStatic(PhoneOverlay.class, "demoIncoming") == null, "local call still active");
    }

    private static int bannerTop() throws Exception {
        if (fieldValue(readStatic(VoiceCallHud.class, "demoBanner"), "y") instanceof Integer top) return top;
        throw new IllegalStateException("Rendered banner position unavailable");
    }

    private static int totalHeight() throws Exception {
        if (readStatic(PhoneOverlay.class, "phoneTotalHeight") instanceof Integer height && height > 0) return height;
        throw new IllegalStateException("Rendered phone height unavailable");
    }

    private void clickButton(String key, Object button) throws Exception {
        double half = geometry(button, "size") / 2.0;
        click(CALL, key, geometry(button, "x") + half, geometry(button, "y") + half);
    }

    private void click(String scenario, String key, double x, double y) throws Exception {
        require(x >= 0 && x < PhoneOverlay.getPhoneWidth() && y >= 0 && y < totalHeight(), "button clipped");
        put(scenario, key, Map.of("x", x, "y", y, "mode", PhoneOverlay.getRenderMode().name()));
        clickPhoneLocal(x, y);
    }

    private boolean rendered(RenderMode mode) throws Exception {
        return PhoneOverlay.isPhoneEntered() && PhoneOverlay.getRenderMode() == mode
                && PhoneOverlay.getPhoneWidth() > 0
                && (mode != RenderMode.MODEL
                || !java.util.Objects.equals(lastModelDraw, readStatic(PhoneScreenTarget.class, "lastRedrawAt")));
    }

    private void capture(Minecraft mc, long frame, String scenario, String name) {
        var details = display(mc);
        details.put("frame", frame);
        details.put("mode", PhoneOverlay.getRenderMode().name());
        details.put("page", pageId(PhoneOverlay.getCurrentPage()));
        put(scenario, name, details);
        shot = name;
        shotScenario = scenario;
        requestShot(name, scenario);
    }

    private static List<?> formalState() throws Exception {
        if (!(readStatic(GroupInboxClient.class, "ROWS") instanceof Map<?, ?> rows)) {
            throw new IllegalStateException("formal group inbox unavailable");
        }
        return Arrays.asList(realState(), Map.copyOf(rows), GroupVideoClient.callId(),
                GroupVideoClient.visibleMembers(), GroupVideoClient.floorState(), PlayerIncomingCallUi.fullscreen(),
                PlayerIncomingCallUi.bubble());
    }

    private void boundary(String phase) {
        if (channel == null) return;
        var marker = new Boundary(phase + "/" + PhoneOverlay.getRenderMode().name(),
                System.nanoTime() - started, pageId(PhoneOverlay.getCurrentPage()),
                normalStack == null || normalStack.isEmpty() ? "" : pageId(normalStack.getFirst()), GROUP_ID.toString());
        boundaries.add(marker);
        wire.mark(channel, marker);
    }

    private void layoutStyle(boolean modern) throws Exception {
        HuhuTalkClientSettings.setModernChat(modern);
        var cache = GroupChatPage.class.getDeclaredField("wraps");
        cache.setAccessible(true);
        cache.set(groupPage, null);
        layoutAt = System.nanoTime();
        PhoneOverlay.requestRedraw();
    }

    private void beginCleanup() {
        if (savedStyle != null) {
            HuhuTalkClientSettings.setModernChat(savedStyle);
            savedStyle = null;
        }
        cleanupAt = System.nanoTime();
        boundary("group-call-cleanup");
    }

    private boolean restore(Minecraft mc) throws Exception {
        if (!closed) {
            if (session != null) session.close();
            closed = true;
            closedAt = System.nanoTime();
            boundary("group-call-session-closed");
        }
        if (!returnStarted) {
            if (channel != null && channel.pipeline().get(PROBE) == wire) {
                if (System.nanoTime() - closedAt < OBSERVE_NANOS) return false;
                if (demoFence == null) {
                    demoFence = new CompletableFuture<>();
                    channel.eventLoop().execute(() -> demoFence.complete(wire.snapshot()));
                    return false;
                }
                if (!demoFence.isDone()) return false;
            }
            if (demoBaseline != null && (!demoBaseline.equals(stack()) || realBefore == null || !realBefore.equals(formalState()))) {
                realStateStable = false;
            }
            returnStarted = true;
            Object originalPage = normalStack == null || normalStack.isEmpty() ? null : normalStack.getFirst();
            if (channel != null) {
                String phase = PhoneOverlay.getCurrentPage() == background && originalPage instanceof FeedPage
                        ? "group-call-ordinary-feed-return" : "group-call-ordinary-return";
                if (PhoneOverlay.getCurrentPage() == background && originalPage instanceof FeedPage feed) {
                    returnedFeed = feed;
                }
                var marker = new Boundary(phase, System.nanoTime() - started,
                        pageId(originalPage), pageId(originalPage), "");
                boundaries.add(marker);
                wire.mark(channel, marker);
            }
            if (background != null && PhoneOverlay.getCurrentPage() == background) PhoneOverlay.popPage();
            returnAt = System.nanoTime();
        }
        if (originalMode != null && mc.player != null) {
            mc.player.getInventory().setItem(slot, originalItem);
            mc.player.setXRot(originalPitch);
            if (!uiSettled()) return false;
            var mode = PhoneOverlay.getRenderMode();
            if (mode != originalMode) {
                if (mode == RenderMode.NONE && originalMode == RenderMode.MODEL) PhoneOverlay.armHolderAutoOpen();
                else PhoneOverlay.toggle();
                return false;
            }
        }
        if (channel != null && (System.nanoTime() - returnAt < OBSERVE_NANOS
                || !pendingSpace().isEmpty())) return false;
        restored = true;
        if (channel != null && fence == null) {
            var drained = new CompletableFuture<Void>();
            fence = drained;
            channel.eventLoop().execute(() -> drained.complete(null));
        }
        return true;
    }

    void finish(Minecraft mc) {
        if (finished) return;
        finished = true;
        try {
            if (!restored && !restore(mc) && !returnStarted) {
                // Preserve bounded failure evidence even if the event loop never drains.
                if (background != null && PhoneOverlay.getCurrentPage() == background) PhoneOverlay.popPage();
                if (originalItem != null && mc.player != null) {
                    mc.player.getInventory().setItem(slot, originalItem);
                    mc.player.setXRot(originalPitch);
                    if (PhoneOverlay.getRenderMode() != originalMode) PhoneOverlay.toggle();
                }
            }
            var observation = wire.snapshot();
            put(ISOLATION, "groupCallBoundaries", boundaries.stream().map(Boundary::evidence).toList());
            put(ISOLATION, "groupCallHuhutalkOutbound", observation.modPackets().stream().map(Outbound::evidence).toList());
            put(ISOLATION, "groupCallOrdinaryOutbound", observation.ordinary());
            put(ISOLATION, "groupCallUnobserved", List.of("server persistent group history and memberships",
                    "external sockets and model providers", "microphone device and media worker side effects"));
            var demoObservation = demoFence == null ? null : demoFence.getNow(null);
            var traffic = observation.modPackets();
            boolean feedReturned = returnedFeed != null && PhoneOverlay.getCurrentPage() == returnedFeed;
            var ordinaryReturn = traffic.stream().filter(packet -> feedReturned
                    && (packet.feedIn("group-call-ordinary-feed-return")
                    || packet.imageIn("group-call-ordinary-feed-return"))).toList();
            var unexpected = traffic.stream().filter(packet -> !ordinaryReturn.contains(packet)).toList();
            put(ISOLATION, "groupCallDemoOrdinaryOutbound", demoObservation == null ? 0 : demoObservation.ordinary());
            put(ISOLATION, "groupCallDemoOrdinaryTypes", demoObservation == null ? List.of() : demoObservation.ordinaryTypes());
            put(ISOLATION, "groupCallOrdinaryReturnOutbound", ordinaryReturn.stream().map(Outbound::evidence).toList());
            if (demoObservation != null) {
                put(ISOLATION, "groupCallOrdinaryReturnPacketCount", observation.ordinary() - demoObservation.ordinary());
            }
            put(ISOLATION, "groupCallUnexpectedOutbound", unexpected.stream().map(Outbound::evidence).toList());
            boolean same = realStateStable && realBefore != null && demoObservation != null;
            boolean recovered = restored && normalStack != null && normalStack.equals(stack());
            boolean covered = demoObservation != null && demoObservation.ordinary() > 0 && fence != null && fence.isDone() && channel.isActive() && mc.getConnection() != null
                    && channel == mc.getConnection().getConnection().channel();
            put(ISOLATION, "groupCallRealStateUnchanged", same);
            put(ISOLATION, "groupCallWindowComplete", covered);
            put(GROUP, "normalPhoneRestored", recovered);
            boolean isolated = covered && same && unexpected.isEmpty();
            boolean passed = failure == null && recovered && isolated;
            String result = failure != null ? failure : !recovered ? "normal phone restoration incomplete"
                    : !covered ? "group/call outbound coverage unverified"
                    : !isolated ? "group/call outbound or real-state isolation failed" : "actual phone states observed";
            mark(GROUP, passed && groupSampled, result);
            mark(CALL, passed && callSampled, result);
        } catch (Exception exception) {
            mark(GROUP, false, "Cleanup or observation failed: " + exception);
            mark(CALL, false, "Cleanup or observation failed: " + exception);
        } finally {
            if (channel != null && channel.pipeline().get(PROBE) == wire) channel.pipeline().remove(PROBE);
        }
    }
}
