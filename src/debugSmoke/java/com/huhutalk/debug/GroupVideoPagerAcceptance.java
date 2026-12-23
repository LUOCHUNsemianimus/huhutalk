package com.huhutalk.debug;

import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.voice.GroupVideoLayout;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.GroupVideoPayloads.Snapshot;
import com.huhutalk.network.GroupVideoPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

final class GroupVideoPagerAcceptance {
    static final String FLOATING = "group-video-pager-floating";
    static final String HELD = "group-video-pager-held";
    private static final long STEP_LIMIT = 5_000_000_000L;

    private enum Sample { MIDDLE, END }

    private record Step(String name, int direction, int target, boolean animate, Sample sample, boolean reverse) {}

    private static final List<Step> STEPS = List.of(
            new Step("initial", 0, 0, true, Sample.END, false),
            new Step("left-boundary", -1, 0, true, Sample.END, false),
            new Step("next-middle", 1, 1, true, Sample.MIDDLE, false),
            new Step("next-end", 0, 1, true, Sample.END, false),
            new Step("right-boundary", 1, 1, true, Sample.END, false),
            new Step("previous-middle", -1, 0, true, Sample.MIDDLE, false),
            new Step("previous-end", 0, 0, true, Sample.END, false),
            new Step("animation-off", 1, 1, false, Sample.END, false),
            new Step("before-reverse", -1, 0, true, Sample.MIDDLE, true),
            new Step("reverse-middle", 0, 1, true, Sample.MIDDLE, false),
            new Step("reverse-end", 0, 1, true, Sample.END, false));

    private record Button(int x, int y, int size) {}
    private record Geometry(int gridX, int gridY, int gridWidth, int gridHeight,
                            int pagerY, int pagerWidth, int pagerHeight, int rightX, int gap,
                            int titleX, int titleY, int titleWidth, int titleHeight,
                            List<Button> controls) {}

    private final Snapshot snapshot;
    private final Map<UUID, Snapshot> offers;
    private final PhoneOverlay.RenderMode originalMode;
    private final boolean originalAnimation;
    private final ItemStack originalStack;
    private final int slot;
    private final float originalPitch;
    private final Map<String, Object> before;
    private long deadline = System.nanoTime() + STEP_LIMIT;
    private boolean held;
    private boolean opened;
    private boolean stepStarted;
    private boolean done;
    private int index;
    private Geometry fixed;
    private VideoCallPage page;

    GroupVideoPagerAcceptance(Minecraft mc) throws ReflectiveOperationException {
        originalMode = PhoneOverlay.getRenderMode();
        originalAnimation = HuhuTalkClientSettings.isUiAnimationEnabled();
        originalPitch = mc.player.getXRot();
        slot = mc.player.getInventory().selected;
        originalStack = mc.player.getInventory().getItem(slot).copy();
        before = media();
        var members = new ArrayList<Member>();
        for (int i = 0; i < 16; i++) {
            members.add(new Member(Actor.player(UUID.randomUUID()), "Tile " + (i + 1), null));
        }
        snapshot = new Snapshot(UUID.randomUUID(), "Pager fixture", UUID.randomUUID(), mc.player.getUUID(),
                Status.JOINED, members, List.of(), List.of());
        offers = offers();
        require(offers.putIfAbsent(snapshot.group(), snapshot) == null, "fixture ID collision");
    }

    boolean done() { return done; }

    void checkDeadline(Minecraft mc) {
        if (!done && System.nanoTime() > deadline) {
            mark(id(), false, "timed out at step " + index);
            finish(mc);
        }
    }

    void frame(Minecraft mc) {
        if (done) return;
        try {
            advance(mc);
        } catch (Exception failure) {
            mark(id(), false, "step " + index + ": " + failure);
            finish(mc);
        }
    }

    private void advance(Minecraft mc) throws ReflectiveOperationException {
        require(System.nanoTime() <= deadline, "timed out waiting for mode or rendered sample");
        if (!opened) {
            prepareMode(mc);
            return;
        }
        require(PhoneOverlay.getCurrentPage() == page && modeReady(), "fixture page or mode lost");
        require(before.equals(media()), "media state or counters changed");
        if (index == 0 && stepStarted && StyleProbe.sampleCall(held ? "group-held" : "group-floating")) return;
        Geometry geometry = geometry();
        if (fixed == null) fixed = geometry;
        require(fixed.equals(geometry), "fixed controls, title or grid geometry moved");
        Step step = STEPS.get(index);
        if (!stepStarted) {
            HuhuTalkClientSettings.setUiAnimation(step.animate());
            stepStarted = true;
            if (step.direction() != 0) {
                click(geometry, step.direction());
                require(page.groupPage() == step.target(), "pager button selected wrong page");
                require((pageField("groupSlide") != null) == (step.animate() && step.sample() == Sample.MIDDLE),
                        "unexpected tween state immediately after click");
            }
            return;
        }
        float drawn = drawnPage();
        boolean sliding = pageField("groupSlide") != null;
        require(page.groupPage() == step.target(), "selected page changed");
        if (step.sample() == Sample.MIDDLE) {
            if (!sliding || drawn <= 0 || drawn >= 1) return;
        } else {
            if (sliding || drawn != step.target()) return;
        }

        var coverage = new ArrayList<List<Integer>>();
        int left = (int) Math.floor(drawn);
        int offset = -Math.round((drawn - left) * geometry.gridWidth());
        collectFragments(geometry, left, offset, coverage);
        if (offset < 0) collectFragments(geometry, left + 1, offset + geometry.gridWidth(), coverage);
        require(coverage.stream().anyMatch(tile -> tile.getFirst() == left), "left page has no visible tiles");
        if (step.sample() == Sample.MIDDLE) {
            if (coverage.stream().noneMatch(tile -> tile.getFirst() == left + 1)) return;
        } else {
            require(coverage.size() == GroupVideoLayout.page(snapshot.members(), left).size(),
                    "terminal frame does not cover the selected page");
        }

        String shot = id() + "-" + step.name();
        Map<String, Object> receipt = new LinkedHashMap<>();
        require(captureAnimationShot(shot, id(), null, () -> receipt.put("screenshot", shot + ".png")),
                "screenshot readback or enqueue failed: " + shot);
        if (step.reverse()) {
            click(geometry, 1);
            require(page.groupPage() == 1 && pageField("groupSlide") != null
                    && Float.valueOf(drawn).equals(pageField("slideStart")),
                    "reverse did not resume from last rendered position");
        }
        receipt.putAll(Map.of("display", display(mc), "renderMode", PhoneOverlay.getRenderMode(),
                "selectedPage", step.target(), "drawnPage", drawn, "sliding", sliding,
                "derivedVisibleTileRects", coverage, "derivedGridMask", sliding, "media", media()));
        put(id(), step.name(), receipt);
        index++;
        stepStarted = step.reverse();
        deadline = System.nanoTime() + STEP_LIMIT;
        if (index == STEPS.size()) completeMode(mc);
    }

    private void prepareMode(Minecraft mc) {
        HuhuTalkClientSettings.setUiAnimation(false);
        if (!modeReady()) {
            if (held) {
                if (PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
                mc.player.getInventory().setItem(slot, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                mc.player.setXRot(65);
                PhoneOverlay.armHolderAutoOpen();
                PhoneOverlay.onHolderTick();
            } else {
                PhoneOverlay.toggle();
            }
        }
        if (!modeReady() || !uiSettled()) return;
        page = VideoCallPage.forGroup(snapshot.group(), snapshot.name());
        PhoneOverlay.pushPage(page);
        opened = true;
        put(id(), "mediaBefore", before);
        put(id(), "staticReview", "Grid-only scissor and intersecting-tile draws; no added capture or subscription.");
        put(id(), "derivedCoverage", "Tile rectangles are intersected with the grid using drawnPage. "
                + "Random remote actors have no group textures, so the grid uses placeholders.");
        put(id(), "unmeasured", List.of("draw calls", "capture invocations", "subscription packets",
                "GPU time and frame time"));
    }

    private boolean modeReady() {
        return held ? PhoneOverlay.isModelScreen() : PhoneOverlay.isFloatingScreen();
    }

    private void completeMode(Minecraft mc) throws ReflectiveOperationException {
        require(before.equals(media()), "media changed at mode completion");
        put(id(), "fixedGeometry", fixed);
        PhoneOverlay.popPage();
        page = null;
        if (held) {
            finish(mc);
        } else {
            mark(FLOATING, true, "all pager frames and button clicks recorded");
            held = true;
            index = 0;
            opened = false;
            fixed = null;
            stepStarted = false;
        }
    }

    void finish(Minecraft mc) {
        if (done) return;
        done = true;
        try {
            HuhuTalkClientSettings.setUiAnimation(false);
            if (page != null && PhoneOverlay.getCurrentPage() == page) PhoneOverlay.popPage();
            boolean removed = offers.remove(snapshot.group(), snapshot);
            if (mc.player != null) {
                mc.player.getInventory().setItem(slot, originalStack);
                mc.player.setXRot(originalPitch);
            }
            if (PhoneOverlay.getRenderMode() != originalMode) {
                if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
                if (PhoneOverlay.isFloatingScreen() && originalMode != PhoneOverlay.RenderMode.FLOATING) {
                    PhoneOverlay.toggle();
                }
                if (originalMode == PhoneOverlay.RenderMode.FLOATING && !PhoneOverlay.isVisible()) {
                    PhoneOverlay.toggle();
                }
                if (originalMode == PhoneOverlay.RenderMode.MODEL) {
                    PhoneOverlay.armHolderAutoOpen();
                    PhoneOverlay.onHolderTick();
                }
            }
            require(removed && GroupVideoClient.state(snapshot.group()) == null, "fixture snapshot cleanup mismatch");
            Map<String, Object> after = media();
            put(id(), "mediaAfterCleanup", after);
            require(before.equals(after), "media changed after cleanup");
            require(PhoneOverlay.getRenderMode() == originalMode, "original mode was not restored");
            if (held && index == STEPS.size()) {
                mark(HELD, true, "all pager frames and button clicks recorded");
            } else if (scenarioValue(id(), "ok") == null) {
                mark(id(), false, "interrupted at step " + index);
            }
        } catch (Exception failure) {
            mark(id(), false, "cleanup: " + failure);
        } finally {
            HuhuTalkClientSettings.setUiAnimation(originalAnimation);
        }
    }

    private String id() { return held ? HELD : FLOATING; }

    private void click(Geometry geometry, int direction) {
        int buttonX = direction < 0 ? geometry.gridX() : geometry.rightX();
        clickPhoneLocal(buttonX + geometry.pagerWidth() / 2.0, geometry.pagerY() + geometry.pagerHeight() / 2.0);
    }

    private Object pageField(String name) throws ReflectiveOperationException {
        return field(VideoCallPage.class, name).get(page);
    }

    private float drawnPage() throws ReflectiveOperationException {
        return field(VideoCallPage.class, "drawnPage").getFloat(page);
    }

    private void collectFragments(Geometry g, int source, int offset, List<List<Integer>> coverage) {
        if (source >= GroupVideoLayout.pageCount(snapshot.members().size())) return;
        var members = GroupVideoLayout.page(snapshot.members(), source);
        for (int i = 0; i < members.size(); i++) {
            var tile = GroupVideoLayout.tile(i, GroupVideoLayout.PAGE_SIZE, g.gridWidth(), g.gridHeight(), g.gap());
            int x = Math.max(0, tile.x() + offset);
            int end = Math.min(g.gridWidth(), tile.x() + offset + tile.width());
            if (end > x) coverage.add(List.of(source, i, g.gridX() + x, g.gridY() + tile.y(), end - x, tile.height()));
        }
    }

    private Geometry geometry() throws ReflectiveOperationException {
        int width = PhoneOverlay.getPhoneWidth();
        int height = field(PhoneOverlay.class, "phoneTotalHeight").getInt(null);
        Class<?> icon = Class.forName("com.huhutalk.phone.pages.VideoCallControls$Icon");
        Method buttonMethod = VideoCallPage.class.getDeclaredMethod("controlButton", icon, int.class, int.class);
        buttonMethod.setAccessible(true);
        List<Button> controls = new ArrayList<>();
        for (String name : List.of("MINIMIZE", "FLIP", "MIC", "SPEAKER", "HANGUP")) {
            Object button = buttonMethod.invoke(page, field(icon, name).get(null), width, height);
            Class<?> type = button.getClass();
            controls.add(new Button(field(type, "x").getInt(button), field(type, "y").getInt(button),
                    field(type, "size").getInt(button)));
        }
        int margin = px(8);
        int titleX = 2 * margin + controls.get(1).size();
        int controlsY = controls.getLast().y();
        int pagerWidth = px(24);
        require(width > 2 * margin && controlsY - px(30) > titleX, "empty render grid");
        return new Geometry(margin, titleX, width - 2 * margin, controlsY - px(30) - titleX,
                controlsY - px(26), pagerWidth, px(18), width - margin - pagerWidth,
                px(4), titleX, margin, Math.max(1, width - 2 * titleX),
                controls.get(1).size(), controls);
    }

    private int px(int value) throws ReflectiveOperationException {
        Method method = VideoCallPage.class.getDeclaredMethod("px", int.class);
        method.setAccessible(true);
        return Integer.class.cast(method.invoke(page, value));
    }

    private static Map<String, Object> media() throws ReflectiveOperationException {
        int subscribed = field(GroupVideoClient.class, "subscribedPage").getInt(null);
        require(GroupVideoClient.callId() == null && GroupVideoClient.floorState() == null && subscribed == -1,
                "active group media or subscription");
        Object groupFeeds = field(PlayerCallRemoteVideoTexture.class, "GROUP").get(null);
        int feeds = Map.class.cast(groupFeeds).size();
        require(feeds == 0, "group video textures already present");
        return Map.of("groupActive", false, "subscribedPage", subscribed, "groupTextureEntries", feeds,
                "groupCameras", GroupVideoClient.cameras().size(),
                "previewTextureSequence", field(PlayerCallVideoCapture.class, "textureSequence").getLong(null));
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Snapshot> offers() throws ReflectiveOperationException {
        return (Map<UUID, Snapshot>) field(GroupVideoClient.class, "OFFERS").get(null);
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
