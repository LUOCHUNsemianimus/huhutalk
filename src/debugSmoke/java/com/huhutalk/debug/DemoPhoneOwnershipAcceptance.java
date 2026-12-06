package com.huhutalk.debug;

import com.huhutalk.api.phone.demo.DemoPhoneHost;
import com.huhutalk.client.render.ProPhoneHandRenderer;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneOverlay.RenderMode;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.FeedPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.SpacePhonePage;
import io.netty.channel.Channel;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.fieldValue;
import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.mark;
import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.put;
import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.uiSettled;
import static com.huhutalk.debug.DemoHostAcceptance.*;

final class DemoPhoneOwnershipAcceptance {
    static final String CHECK = "ui-demo-host-ownership";
    private static final String PROBE = "huhutalk_acceptance_demo_ownership";
    private static final List<String> ENTRIES = List.of("floating", "held", "immediate", "cancel", "fault", "covered");
    private static final IllegalStateException INTENTIONAL_FAILURE =
            new IllegalStateException("Intentional ownership smoke callback failure");

    private final long started = System.nanoTime();
    private final Wire wire = new Wire(started);
    private final List<Boundary> boundaries = new ArrayList<>();
    private final List<Outbound> ordinaryReads = new ArrayList<>();
    private Channel channel;
    private CompletableFuture<Void> fence;
    private long afterFrame = -1;
    private long markedAt;
    private int stage;
    private int round;
    private int callbacks;
    private RenderMode entryMode;
    private RenderMode originalMode;
    private List<?> originalStack;
    private List<?> formalState;
    private List<?> formalPosts;
    private FeedPage feed;
    private MainPage cover;
    private DemoPhoneHost.Session session;
    private ChatPage chat;
    private ItemStack main;
    private ItemStack off;
    private int slot;
    private float pitch;
    private CameraType camera;
    private String failure;

    boolean tick(Minecraft mc, long frame) {
        try {
            if (stage == 10) return finish(mc);
            require(System.nanoTime() - started < 24_000_000_000L,
                    "ownership timed out at " + stage + " / " + name());
            if (frame <= afterFrame) return false;
            switch (stage) {
                case 0 -> start(mc);
                case 1 -> {
                    if (!ordinaryRead("baseline-feed")) return false;
                    formalState = realState();
                    boundary("baseline-ended");
                    PhoneOverlay.toggle();
                }
                case 2 -> {
                    if (PhoneOverlay.isVisible() || ProPhoneHandRenderer.isActive()
                            || Boolean.TRUE.equals(readStatic(PhoneOverlay.class, "holderWasActive"))) return false;
                    requireFormal();
                    prepare();
                }
                case 3 -> {
                    if (!settled()) return false;
                    boolean warm = name().equals("covered");
                    require(callbacks == 0 && PhoneOverlay.isPhoneEntered() == warm,
                            "prepare changed phone entry or ran callback");
                    requireFormal();
                    put(CHECK, name() + "Prepared", Map.of("callbacks", callbacks,
                            "visible", PhoneOverlay.isVisible(), "mode", PhoneOverlay.getRenderMode().name(),
                            "page", pageId(PhoneOverlay.getCurrentPage())));
                    switch (name()) {
                        case "held" -> mc.player.getInventory().setItem(slot, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                        case "immediate", "covered" -> {
                            session.openPreparedPhone();
                            session.openPreparedPhone();
                        }
                        case "cancel" -> {
                            session.close();
                            requireClosed();
                            boundary("cancel-closed");
                            stage = 6;
                            return false;
                        }
                        case "fault" -> {
                            boundary("fault-trigger");
                            PhoneOverlay.toggle();
                            boundary("fault-ordinary-fallback");
                        }
                        default -> PhoneOverlay.toggle();
                    }
                }
                case 4 -> {
                    if (name().equals("fault")) {
                        require(callbacks == 1 && entryMode == RenderMode.FLOATING && PhoneOverlay.isFloatingScreen(),
                                "fault callback or normal fallback did not run");
                        requireClosed();
                        require(PhoneOverlay.getCurrentPage() == feed && stack().equals(originalStack),
                                "fault fallback retained the failed demo page");
                        stage = 7;
                        return false;
                    }
                    if (callbacks == 0 || !uiSettled()) return false;
                    var expected = name().equals("held") ? RenderMode.MODEL : RenderMode.FLOATING;
                    require(callbacks == 1 && entryMode == expected && PhoneOverlay.getRenderMode() == expected
                            && PhoneOverlay.getCurrentPage() == chat, "wrong callback count, mode or private page");
                    put(CHECK, name() + "Opened", Map.of("callbacks", callbacks, "mode", entryMode.name(),
                            "page", pageId(chat)));
                    if (name().equals("covered")) {
                        cover = new MainPage();
                        PhoneOverlay.pushPage(cover);
                        require(PhoneOverlay.getCurrentPage() == cover && stack().contains(chat), "ordinary cover unavailable");
                    }
                    boundary(name() + "-opened");
                }
                case 5 -> {
                    if (!settled()) return false;
                    session.close();
                    if (name().equals("held")) mc.player.getInventory().setItem(slot, ItemStack.EMPTY);
                    boundary(name() + "-restoring");
                }
                case 6 -> {
                    if (!settled()) return false;
                    requireClosed();
                    boolean covered = name().equals("covered");
                    if (covered) {
                        var expected = new ArrayList<Object>(originalStack);
                        expected.add(cover);
                        var actual = stack();
                        put(CHECK, "coveredStack", Map.of(
                                "expected", expected.stream().map(DemoHostAcceptance::pageId).toList(),
                                "actual", actual.stream().map(DemoHostAcceptance::pageId).toList(),
                                "page", pageId(PhoneOverlay.getCurrentPage()),
                                "mode", PhoneOverlay.getRenderMode().name()));
                        require(PhoneOverlay.isFloatingScreen() && PhoneOverlay.getCurrentPage() == cover
                                && actual.equals(expected), "closing private chat changed the ordinary cover or stack");
                        require(formalState.equals(realState()), "covered close changed formal state");
                    } else {
                        require(!PhoneOverlay.isVisible() && PhoneOverlay.getRenderMode() == RenderMode.NONE,
                                "cold phone did not return to closed");
                        requireFormal();
                    }
                    put(CHECK, name() + "Closed", Map.of("callbacks", callbacks, "sessionClosed", true,
                            "visible", PhoneOverlay.isVisible(), "mode", PhoneOverlay.getRenderMode().name(),
                            "page", pageId(PhoneOverlay.getCurrentPage())));
                    if (covered) {
                        boundary("observation-ended");
                        stage = 9;
                    } else if (name().equals("cancel")) {
                        require(callbacks == 0, "cancelled callback ran");
                        boundary("cancel-ordinary-open");
                        PhoneOverlay.toggle();
                        stage = 7;
                    } else {
                        round++;
                        stage = 2;
                    }
                    return false;
                }
                case 7 -> {
                    if (!ordinaryRead(name().equals("fault") ? "fault-ordinary-fallback" : "cancel-ordinary-open")) return false;
                    require(callbacks == (name().equals("fault") ? 1 : 0), "ordinary opening ran an extra callback");
                    requireFormal();
                    put(CHECK, name() + "Ordinary", Map.of("callbacks", callbacks,
                            "mode", PhoneOverlay.getRenderMode().name(), "page", pageId(feed),
                            "sessionClosed", true));
                    boundary(name() + "-ordinary-ended");
                    if (name().equals("cancel")) {
                        PhoneOverlay.toggle();
                        round++;
                        stage = 2;
                    } else {
                        round++;
                        prepare();
                        stage = 3;
                    }
                    return false;
                }
                case 9 -> {
                    if (!settled()) return false;
                    verifyTraffic(mc);
                }
                default -> throw new IllegalStateException("Unknown ownership stage " + stage);
            }
            stage++;
            afterFrame = frame;
            return false;
        } catch (Exception problem) {
            failure = "Stage " + stage + " / " + name() + ": " + problem;
            return finish(mc);
        }
    }

    private void start(Minecraft mc) throws Exception {
        require(mc.player != null && mc.getSingleplayerServer() != null && mc.getConnection() != null,
                "connected integrated client required");
        if (!(PhoneOverlay.getCurrentPage() instanceof FeedPage page)) {
            throw new IllegalStateException("Formal publication Feed required");
        }
        require(fieldValue(page, "demo") == null, "formal publication Feed required");
        feed = page;
        originalStack = stack();
        originalMode = PhoneOverlay.isPhoneEntered() ? PhoneOverlay.getRenderMode() : RenderMode.NONE;
        require(originalMode != RenderMode.MODEL, "expected floating or closed phone from space acceptance");
        slot = mc.player.getInventory().selected;
        main = mc.player.getMainHandItem().copy();
        off = mc.player.getOffhandItem().copy();
        pitch = mc.player.getXRot();
        camera = mc.options.getCameraType();
        channel = mc.getConnection().getConnection().channel();
        require(channel.isActive() && channel.pipeline().get(PROBE) == null, "active channel unavailable");
        channel.pipeline().addBefore("packet_handler", PROBE, wire);
        if (ProPhoneHandRenderer.heldPhoneHand(mc.player) != null) {
            mc.player.getInventory().setItem(slot, ItemStack.EMPTY);
            mc.player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        }
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        mc.player.setXRot(65);
        if (!PhoneOverlay.isPhoneEntered()) {
            boundary("baseline-await-closed");
        } else {
            cover = new MainPage();
            PhoneOverlay.pushPage(cover);
            require(PhoneOverlay.getCurrentPage() == cover, "ordinary desktop cover unavailable");
            PhoneOverlay.popPage();
            boundary("baseline-feed");
            cover = null;
        }
    }

    private boolean ordinaryRead(String phase) throws Exception {
        if (phase.equals("baseline-feed") && boundaries.getLast().phase().equals("baseline-await-closed")) {
            if (PhoneOverlay.isVisible()) return false;
            boundary(phase);
            PhoneOverlay.toggle();
            return false;
        }
        if (!settled() || !uiSettled() || !pendingSpace().isEmpty()
                || readStatic(SpacePhonePage.class, "activePage") != feed
                || !(fieldValue(feed, "loadedPages") instanceof Integer count) || count <= 0) return false;
        var images = loadedFeedImages(feed);
        if (images.isEmpty()) return false;
        require(PhoneOverlay.isFloatingScreen() && PhoneOverlay.getCurrentPage() == feed, "ordinary Feed entry failed");
        var packets = wire.snapshot().modPackets().stream()
                .filter(packet -> packet.boundary() != null && phase.equals(packet.boundary().phase())).toList();
        require(!packets.isEmpty() && packets.getFirst().feedIn(phase)
                && packets.stream().filter(packet -> packet.feedIn(phase)).count() == 1
                && packets.stream().anyMatch(packet -> packet.imageIn(phase))
                && packets.stream().skip(1).allMatch(packet -> packet.imageIn(phase) && images.contains(packet.image())),
                "expected real Feed and attachment reads in " + phase);
        if (!(fieldValue(feed, "posts") instanceof List<?> posts)) {
            throw new IllegalStateException("Formal Feed posts unavailable");
        }
        if (formalPosts == null) formalPosts = List.copyOf(posts);
        require(formalPosts.equals(posts), "ordinary Feed contents changed in " + phase);
        ordinaryReads.addAll(packets);
        put(CHECK, phase, packets.stream().map(Outbound::evidence).toList());
        return true;
    }

    private void prepare() {
        String entry = name();
        boundary(entry + "-prepare");
        callbacks = 0;
        entryMode = RenderMode.NONE;
        chat = new ChatPage("ownership-smoke-" + entry, "Ownership smoke", true);
        session = DemoPhoneHost.open();
        session.preparePhone(() -> {
            callbacks++;
            entryMode = PhoneOverlay.getRenderMode();
            session.openPrivateChat(chat);
            if (entry.equals("fault")) {
                put(CHECK, "faultOpened", Map.of("callbacks", callbacks, "mode", entryMode.name(),
                        "page", pageId(PhoneOverlay.getCurrentPage())));
                require(PhoneOverlay.getCurrentPage() == chat, "fault callback did not mount its chat");
                throw INTENTIONAL_FAILURE;
            }
        });
    }

    private void requireFormal() throws Exception {
        require(PhoneOverlay.getCurrentPage() == feed && stack().equals(originalStack)
                && formalState.equals(realState()), "formal Feed stack or formal session/media state changed");
    }

    private void requireClosed() {
        try {
            session.openPreparedPhone();
        } catch (IllegalStateException closed) {
            require("Demo phone session is closed".equals(closed.getMessage()), closed.toString());
            return;
        }
        throw new IllegalStateException("Session remained active");
    }

    private String name() {
        return ENTRIES.get(round);
    }

    private void boundary(String phase) {
        markedAt = System.nanoTime() - started;
        var marker = new Boundary(phase, markedAt, pageId(PhoneOverlay.getCurrentPage()), pageId(feed), "");
        boundaries.add(marker);
        wire.mark(channel, marker);
        fence = new CompletableFuture<>();
        var queued = fence;
        channel.eventLoop().execute(() -> queued.complete(null));
    }

    private boolean settled() {
        return System.nanoTime() - started - markedAt >= OBSERVE_NANOS && fence.isDone();
    }

    private void verifyTraffic(Minecraft mc) {
        var observation = wire.snapshot();
        require(channel.isActive() && mc.getConnection() != null
                && channel == mc.getConnection().getConnection().channel()
                && channel.pipeline().get(PROBE) == wire && observation.ordinary() > 0,
                "same active channel with ordinary traffic was not observed");
        require(observation.modPackets().equals(ordinaryReads), "extra HuhuTalk outbound during ownership observation");
    }

    private boolean finish(Minecraft mc) {
        try {
            if (stage != 10) {
                if (session != null) session.close();
                if (channel != null && channel.pipeline().get(PROBE) == wire) boundary("failure-cleanup");
                stage = 10;
                return false;
            }
            if (channel != null && channel.pipeline().get(PROBE) == wire) {
                if (!fence.isDone() && System.nanoTime() - started < 25_000_000_000L) return false;
                channel.pipeline().remove(PROBE);
            }
            var observation = wire.snapshot();
            if (failure == null && !observation.modPackets().equals(ordinaryReads)) {
                failure = "Additional HuhuTalk outbound before probe removal";
            }
            put(CHECK, "boundaries", boundaries.stream().map(Boundary::evidence).toList());
            put(CHECK, "ordinaryOutboundCount", observation.ordinary());
            put(CHECK, "ordinaryOutboundTypes", observation.ordinaryTypes());
            put(CHECK, "huhutalkOutbound", observation.modPackets().stream().map(Outbound::evidence).toList());
            if (cover != null && PhoneOverlay.getCurrentPage() == cover) PhoneOverlay.popPage();
            if (main != null && mc.player != null) {
                mc.player.getInventory().setItem(slot, main);
                mc.player.setItemInHand(InteractionHand.OFF_HAND, off);
                mc.player.setXRot(pitch);
                mc.options.setCameraType(camera);
                main = null;
            }
            if (originalStack != null && originalMode != RenderMode.MODEL) {
                if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
                boolean wantOpen = originalMode == RenderMode.FLOATING;
                if (PhoneOverlay.isPhoneEntered() != wantOpen) {
                    if (!wantOpen || !PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                }
                if (PhoneOverlay.isVisible() != wantOpen && System.nanoTime() - started < 26_000_000_000L) return false;
                require(stack().equals(originalStack) && PhoneOverlay.getRenderMode() == originalMode,
                        "original phone failed to restore");
            }
        } catch (Exception problem) {
            failure = failure == null ? problem.toString() : failure + "; cleanup: " + problem;
        }
        mark(CHECK, failure == null, failure == null
                ? "Phone entry, cold recovery, ordinary fallback and covered private ownership observed" : failure);
        return true;
    }
}
