package com.huhutalk.debug;

import com.google.gson.Gson;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWMouseButtonCallback;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Records physical mouse edges and playback transitions in the isolated manual fixture. */
final class VoiceBubbleManualProbe {
    private static final Gson JSON = new Gson();
    private static Path output;
    private static List<VoiceMessageRef> references;
    private static GLFWMouseButtonCallback previous;
    private static GLFWMouseButtonCallback observer;
    private static long click;
    private static String lastState = "";
    private static boolean ready;

    private VoiceBubbleManualProbe() {}

    static void install(Minecraft mc, Path directory, List<VoiceMessageRef> refs) {
        output = directory;
        references = List.copyOf(refs);
        observer = GLFWMouseButtonCallback.create((window, button, action, modifiers) -> {
            boolean capture = PhoneOverlay.isVisible()
                    && (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_RELEASE);
            if (capture) {
                if (action == GLFW.GLFW_PRESS) click++;
                record(mc, "before", button, action);
            }
            if (previous != null) previous.invoke(window, button, action, modifiers);
            if (capture) record(mc, "after", button, action);
        });
        previous = GLFW.glfwSetMouseButtonCallback(mc.getWindow().getWindow(), observer);
    }

    static void tick(Minecraft mc) {
        try {
            if (!ready && PhoneOverlay.getCurrentPage() instanceof ChatPage page
                    && field(page, "renderedVoiceHits") instanceof List<?> hits && !hits.isEmpty()) {
                Files.writeString(output.resolve("manual-ready.json"), JSON.toJson(Map.of(
                        "status", "ready", "mode", PhoneOverlay.getRenderMode().toString(),
                        "voiceBubbles", hits.size())));
                ready = true;
            }
            String states = states();
            if (!lastState.equals(states)) {
                lastState = states;
                record(mc, "playback", -1, -1);
            }
        } catch (IOException | ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not monitor the voice bubble fixture", failure);
        }
    }

    private static String states() throws ReflectiveOperationException {
        if (!(PhoneOverlay.getCurrentPage() instanceof ChatPage page)) return "outside_chat";
        var player = (PhoneVoicePlayer) field(page, "voicePlayer");
        return references.stream().map(ref -> player.stateFor(ref).name()).toList().toString();
    }

    private static void record(Minecraft mc, String phase, int button, int action) {
        try {
            var row = new LinkedHashMap<String, Object>();
            row.put("at", Instant.now().toString());
            row.put("click", click);
            row.put("phase", phase);
            row.put("button", button);
            row.put("action", action);
            row.put("confirm", ClientModEvents.isPhoneClickButton(button));
            row.put("control", PhoneOverlay.isScreenControl());
            row.put("operating", PhoneOverlay.isOperatingPhone());
            row.put("mode", PhoneOverlay.getRenderMode().toString());
            row.put("screen", mc.screen == null ? "world" : mc.screen.getClass().getSimpleName());
            row.put("hold", staticField("primaryHoldOwner") != null);
            row.put("drag", staticField("dragIsScroll"));
            double x = ((Number) staticField("cursorNX")).doubleValue() * PhoneOverlay.getPhoneWidth();
            double y = ((Number) staticField("cursorNY")).doubleValue()
                    * ((Number) staticField("phoneTotalHeight")).doubleValue()
                    - com.huhutalk.api.phone.ui.PhoneText.px((int) staticField("STATUSBAR_H"));
            row.put("cursor", List.of(x, y));
            if (PhoneOverlay.getCurrentPage() instanceof ChatPage page) {
                row.put("heldMessage", field(page, "heldMessage") != null);
                var targets = new ArrayList<Map<String, Object>>();
                for (Object hit : (List<?>) field(page, "renderedVoiceHits")) {
                    var message = invoke(hit, "message");
                    var ref = (VoiceMessageRef) invoke(message, "voice");
                    int left = (int) invoke(hit, "left");
                    int top = (int) invoke(hit, "top");
                    int width = (int) invoke(hit, "width");
                    int height = (int) invoke(hit, "height");
                    targets.add(Map.of("index", references.indexOf(ref) + 1,
                            "rect", List.of(left, top, width, height),
                            "hit", x >= left && x < left + width && y >= top && y < top + height));
                }
                row.put("bubbles", targets);
                row.put("positionMs", ((PhoneVoicePlayer) field(page, "voicePlayer")).positionMillis());
            }
            row.put("states", states());
            Files.writeString(output.resolve("manual-voice-clicks.jsonl"), JSON.toJson(row) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not record the test mouse input", failure);
        }
    }

    private static Object staticField(String name) throws ReflectiveOperationException {
        Field field = PhoneOverlay.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Object invoke(Object target, String name) throws ReflectiveOperationException {
        Method method = target.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(target);
    }
}

