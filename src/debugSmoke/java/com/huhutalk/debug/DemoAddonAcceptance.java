package com.huhutalk.debug;

import com.huhutalk.phone.PhoneOverlay;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.util.concurrent.Future;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

/** Runs add-on checks only in the paired game and records the wall-clock JFR window. */
final class DemoAddonAcceptance {
    static final String CHECK = "ui-demo-addon";
    private static final String HANDLER = "huhutalk_demo_addon_acceptance";
    private static final List<String> CHILDREN = List.of(DemoAddonEntryAcceptance.CHECK,
            DemoAddonCallAcceptance.CHECK, DemoAddonStoryAcceptance.CHECK, DemoAddonHistoryMediaAcceptance.CHECK);
    private final List<Map<String,Object>> packets = new CopyOnWriteArrayList<>();
    private final AtomicLong ordinary = new AtomicLong();
    private final List<String> modes = new ArrayList<>();
    private int slot;
    private ItemStack selected;
    private boolean visibleBefore;
    private final long started = System.nanoTime();
    private long settledSince;
    private volatile String phase = "setup";
    private final List<Map<String, Object>> stages = new ArrayList<>();
    private final Observer observer = new Observer();
    private Channel channel;
    private volatile long endEpochMillis;
    private List<?> baseline;
    private Future<?> fence;
    private DemoAddonEntryAcceptance group;
    private DemoAddonCallAcceptance calls;
    private DemoAddonStoryAcceptance stories;
    private DemoAddonHistoryMediaAcceptance history;
    private boolean done;

    private void advance(String next) {
        phase = next;
        stages.add(Map.of("stage", next, "epochMillis", System.currentTimeMillis()));
    }

    boolean tick(Minecraft mc, long frame) {
        if (done) return true;
        try {
            if (System.nanoTime() - started > 180_000_000_000L) throw new IllegalStateException("joint probe timed out at " + phase);
            String mode = PhoneOverlay.getRenderMode().name();
            if (!modes.contains(mode)) modes.add(mode);
            switch (phase) {
                case "setup" -> {
                    if (!ModList.get().isLoaded("huhutalk_demo") || mc.player == null || mc.getConnection() == null)
                        throw new IllegalStateException("missing installed add-on or connected client");
                    slot = mc.player.getInventory().selected;
                    selected = mc.player.getInventory().getItem(slot).copy();
                    visibleBefore = PhoneOverlay.isVisible();
                    mc.player.getInventory().setItem(slot, ItemStack.EMPTY);
                    advance("close-before-group");
                }
                case "close-before-group", "close-before-calls", "close-before-stories", "close-before-history" -> {
                    if (mc.screen != null) throw new IllegalStateException("unexpected screen before " + phase + ": " + mc.screen.getClass().getName());
                    if (PhoneOverlay.isVisible()) {
                        settledSince = 0;
                        PhoneOverlay.toggle();
                        return false;
                    }
                    if (settledSince == 0) settledSince = System.nanoTime();
                    if (System.nanoTime() - settledSince < 500_000_000L) return false;
                    settledSince = 0;
                    if (phase.equals("close-before-group")) {
                        baseline = DemoHostAcceptance.realState();
                        channel = mc.getConnection().getConnection().channel();
                        if (!channel.isActive() || channel.pipeline().get(HANDLER) != null) throw new IllegalStateException("channel unavailable");
                        channel.pipeline().addBefore("packet_handler", HANDLER, observer);
                        put(CHECK, "startEpochMillis", System.currentTimeMillis());
                        group = new DemoAddonEntryAcceptance();
                        advance("group");
                    } else if (phase.equals("close-before-calls")) {
                        calls = new DemoAddonCallAcceptance();
                        advance("calls");
                    } else if (phase.equals("close-before-stories")) {
                        stories = new DemoAddonStoryAcceptance();
                        advance("stories");
                    } else {
                        history = new DemoAddonHistoryMediaAcceptance();
                        advance("history");
                    }
                }
                case "group" -> { if (group.tick(mc, frame)) advance("close-before-calls"); }
                case "calls" -> { if (calls.tick(mc, frame)) advance("close-before-stories"); }
                case "stories" -> { if (stories.tick(mc, frame)) advance("close-before-history"); }
                case "history" -> {
                    if (history.tick(mc, frame)) {
                        advance("restore");
                        mc.player.getInventory().setItem(slot, selected);
                        if (visibleBefore != PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                        selected = null;
                        settledSince = System.nanoTime();
                    }
                }
                case "restore" -> {
                    if (PhoneOverlay.isVisible() != visibleBefore || System.nanoTime() - settledSince < 750_000_000L) return false;
                    advance("settle");
                    settledSince = System.nanoTime();
                }
                case "settle" -> {
                    if (System.nanoTime() - settledSince < 900_000_000L) return false;
                    advance("drain");
                    fence = channel.eventLoop().submit(this::endObservation);
                }
                case "drain" -> {
                    if (!fence.isDone()) return false;
                    boolean stable = baseline.equals(DemoHostAcceptance.realState());
                    boolean active = mc.getConnection().getConnection().channel() == channel && channel.isActive();
                    List<String> failures = CHILDREN.stream().filter(c -> !Boolean.TRUE.equals(scenarioValue(c, "ok"))).toList();
                    put(CHECK, "failedChildren", failures);
                    put(CHECK, "sameClientChannel", active);
                    put(CHECK, "observationFencePassed", fence.isSuccess());
                    put(CHECK, "realSpaceAndMediaStateUnchanged", stable);
                    boolean ok = failures.isEmpty() && active && fence.isSuccess() && stable && packets.isEmpty() && ordinary.get() > 0;
                    mark(CHECK, ok, ok ? "four add-on checks passed; active channel observed and no HuhuTalk payloads"
                            : "inspect failedChildren, actual outbound payloads, channel activity and real state");
                    finish(mc);
                }
                default -> throw new IllegalStateException("unknown stage " + phase);
            }
        } catch (Exception e) {
            mark(CHECK, false, phase + ": " + e);
            finish(mc);
        }
        return done;
    }

    void finish(Minecraft mc) {
        if (done) return;
        done = true;
        if (scenarioValue(CHECK, "ok") == null) {
            mark(CHECK, false, "joint driver stopped at " + phase);
        }
        try {
            if (group != null) group.finish(mc);
            if (calls != null) calls.finish(mc);
            if (stories != null) stories.finish(mc);
            if (history != null) history.finish(mc);
        } finally {
            try {
                if (selected != null && mc.player != null) {
                    advance("restore-after-failure");
                    mc.player.getInventory().setItem(slot, selected);
                    selected = null;
                    if (visibleBefore != PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                }
            } finally {
                if (endEpochMillis == 0) endObservation();
                put(CHECK, "endEpochMillis", endEpochMillis);
                put(CHECK, "ordinaryOutbound", ordinary.get());
                put(CHECK, "huhutalkOutbound", List.copyOf(packets));
                put(CHECK, "renderModes", List.copyOf(modes));
                put(CHECK, "stages", List.copyOf(stages));
            }
        }
    }

    private void endObservation() {
        if (channel != null && channel.pipeline().context(observer) != null) {
            channel.pipeline().remove(observer);
        }
        endEpochMillis = System.currentTimeMillis();
    }

    private final class Observer extends ChannelOutboundHandlerAdapter {
        @Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) throws Exception {
            if (message instanceof ServerboundCustomPayloadPacket p && p.payload().type().id().getNamespace().equals("huhutalk")) {
                String operation = p.payload() instanceof com.huhutalk.network.C2SSpacePacket space
                        ? space.operation().getClass().getSimpleName() : p.payload().getClass().getSimpleName();
                packets.add(Map.of("id", p.payload().type().id().toString(), "operation", operation,
                        "stage", phase, "epochMillis", System.currentTimeMillis()));
            } else if (message instanceof Packet<?>) {
                ordinary.incrementAndGet();
            }
            super.write(ctx, message, promise);
        }
    }
}
