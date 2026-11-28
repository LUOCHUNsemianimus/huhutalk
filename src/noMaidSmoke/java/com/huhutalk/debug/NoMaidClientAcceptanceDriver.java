package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MainPage;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Isolated client fixture. Launch with -PnoMaidSmoke, an isolated game directory
 * (-PnoMaidSmokeGameDir), and an output directory (-PnoMaidSmokeOutput). The host
 * must arrange a real world or server connection; no world is created here.
 * The run sets -Dhuhutalk.noMaidSmoke=true and -Dhuhutalk.noMaidSmokeOutput.
 * Normal runs and the distribution jar do not contain this source set.
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidClientAcceptanceDriver {
    private static final String[] IDS = {"maid-absent", "player-ready", "floating-phone", "held-phone"};
    private static final Map<String, Map<String, Object>> RESULTS = new LinkedHashMap<>();
    private static final long TIMEOUT = 120_000_000_000L;
    private static long started;
    private static long baselineRedraw;
    private static int phase;
    private static boolean finished;
    private static ItemStack mainHand;
    private static ItemStack offHand;
    private static CameraType camera;

    private NoMaidClientAcceptanceDriver() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!Boolean.getBoolean("huhutalk.noMaidSmoke") || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            if (System.nanoTime() - started > TIMEOUT) {
                failPending("timed out waiting for phase " + phase);
                finish(mc);
                return;
            }
            if (phase == 0) {
                boolean huhu = ModList.get().isLoaded("huhutalk");
                boolean maid = ModList.get().isLoaded("touhou_little_maid");
                record("maid-absent", huhu && !maid, "HuhuTalk must be loaded and touhou_little_maid absent",
                        Map.of("huhutalkLoaded", huhu, "maidLoaded", maid));
                if (!huhu || maid) { failPending("mod list precondition failed"); finish(mc); return; }
                phase = 1;
            }
            if (phase == 1 && mc.player != null && mc.level != null && mc.screen == null) {
                record("player-ready", true, "player and world available", Map.of("player", true, "world", true));
                mainHand = mc.player.getMainHandItem().copy();
                offHand = mc.player.getOffhandItem().copy();
                camera = mc.options.getCameraType();
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                mc.player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                mc.options.setCameraType(CameraType.FIRST_PERSON);
                PhoneOverlay.resetForNewWorld();
                KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                phase = 2;
            } else if (phase == 2 && PhoneOverlay.isFloatingScreen()) {
                boolean desktop = PhoneOverlay.getCurrentPage() instanceof MainPage;
                record("floating-phone", desktop && PhoneOverlay.isVisible(), "floating desktop must be visible",
                        observations());
                KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                phase = 3;
            } else if (phase == 3 && !PhoneOverlay.isVisible()) {
                baselineRedraw = redrawTime();
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                phase = 4;
            }
        } catch (Throwable error) {
            failPending("client tick error: " + error);
            finish(mc);
        }
    }

    @SubscribeEvent
    public static void frame(RenderFrameEvent.Post event) {
        if (!Boolean.getBoolean("huhutalk.noMaidSmoke") || finished || phase != 4) return;
        try {
            long redraw = redrawTime();
            if (redraw > baselineRedraw && PhoneOverlay.hasModelScreen()) {
                Map<String, Object> seen = observations();
                seen.put("redrawBefore", baselineRedraw);
                seen.put("redrawAfter", redraw);
                seen.put("frameCompleted", true);
                boolean ok = PhoneOverlay.isVisible() && PhoneOverlay.isModelScreen()
                        && PhoneOverlay.getCurrentPage() instanceof MainPage && PhoneOverlay.hasModelScreen();
                record("held-phone", ok, "held Pro model desktop must be visible after a redraw frame", seen);
                finish(Minecraft.getInstance());
            }
        } catch (Throwable error) {
            failPending("render observation error: " + error);
            finish(Minecraft.getInstance());
        }
    }

    private static long redrawTime() throws ReflectiveOperationException {
        Field field = PhoneScreenTarget.class.getDeclaredField("lastRedrawAt");
        field.setAccessible(true);
        return field.getLong(null);
    }

    private static Map<String, Object> observations() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("visible", PhoneOverlay.isVisible());
        values.put("floating", PhoneOverlay.isFloatingScreen());
        values.put("model", PhoneOverlay.isModelScreen());
        values.put("hasModelScreen", PhoneOverlay.hasModelScreen());
        values.put("page", PhoneOverlay.getCurrentPage() == null ? null
                : PhoneOverlay.getCurrentPage().getClass().getName());
        return values;
    }

    private static void record(String id, boolean ok, String reason, Map<String, Object> values) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", ok);
        result.put("reason", ok ? "" : reason);
        result.put("observations", values);
        RESULTS.put(id, result);
    }

    private static void failPending(String reason) {
        for (String id : IDS) {
            if (!RESULTS.containsKey(id)) record(id, false, reason, Map.of("phase", phase));
        }
    }

    private static void finish(Minecraft mc) {
        if (finished) return;
        finished = true;
        try {
            if (mainHand != null && mc.player != null) {
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, mainHand);
                mc.player.setItemInHand(InteractionHand.OFF_HAND, offHand);
                mc.options.setCameraType(camera);
                PhoneOverlay.resetForNewWorld();
            }
            failPending("not reached");
            String output = System.getProperty("huhutalk.noMaidSmokeOutput");
            if (output == null || output.isBlank()) throw new IllegalStateException("missing huhutalk.noMaidSmokeOutput");
            Path dir = Path.of(output);
            Files.createDirectories(dir);
            var gson = new GsonBuilder().setPrettyPrinting().create();
            Map<String, Object> checks = new LinkedHashMap<>();
            for (String id : IDS) {
                String name = id + ".json";
                Files.writeString(dir.resolve(name), gson.toJson(RESULTS.get(id)));
                checks.put(id, Map.of("status", Boolean.TRUE.equals(RESULTS.get(id).get("ok")) ? "passed" : "failed",
                        "evidence", List.of(name)));
            }
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1,
                    "profile", "no-maid-client", "completed", true, "checks", checks)));
        } catch (Throwable error) {
            System.err.println("No-maid acceptance cleanup or receipt failed: " + error);
        } finally {
            mc.stop();
        }
    }
}
