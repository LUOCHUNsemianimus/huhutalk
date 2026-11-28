package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.render.PhoneMessageNotificationHud;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.phone.anim.AnimTween;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.common.contact.PlayerContactProtocol.Entry;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.PhoneInputScreen;
import com.huhutalk.phone.pages.*;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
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
import org.lwjgl.glfw.GLFW;

/** Two-client phone UI fixture. Page-owned event queues are never drained here. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidPlayerChatUiAcceptanceDriver {
    private static final String PROFILE = "no-maid-player-ui";
    private static final String NOTIFICATION_PROFILE = "no-maid-player-notification";
    private static final String ALICE = "你好 Bob，测试私聊。", BOB = "Bob 回复：收到！";
    private static final List<String> trace = new ArrayList<>();
    private static long started, frames, frameAt;
    private static int phase;
    private static boolean finished, contactOk, chatOk, peerOk, bobSent, notificationOk;
    private static boolean entered, held, exited, disappeared;
    private static boolean bobHandsCleared, bobCloseRequested, bobReady, unreadObserved, aliceReadyLogged;
    private static String role;
    private static String pickerState = "";
    private static UUID self, peer;
    private static ContactListPage aliceContacts;

    private NoMaidPlayerChatUiAcceptanceDriver() {}
    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        if (!enabled() || finished) return;
        frames++;
        if (!notificationProfile() || !"Bob".equals(role) || peer == null) return;
        try {
            Object current = staticField(PhoneMessageNotificationHud.class, "current");
            if (current instanceof NotificationManager.NewNotification n && n.type() == NotificationManager.ContactType.PLAYER && n.contactId().equals(peer.toString())) {
                boolean leaving = (boolean) staticField(PhoneMessageNotificationHud.class, "leaving");
                AnimTween tween = (AnimTween) staticField(PhoneMessageNotificationHud.class, "transition");
                float progress = tween.raw();
                if (!leaving && progress > 0 && progress < 1 && !entered) { entered = true; trace.add("frame " + frames + " bubble entering progress=" + progress); }
                if (!leaving && progress >= 1 && !held) { held = true; trace.add("frame " + frames + " bubble held name=" + staticField(PhoneMessageNotificationHud.class, "currentName")); }
                if (leaving && progress > 0 && progress < 1 && !exited) { exited = true; trace.add("frame " + frames + " bubble exiting progress=" + progress); }
            } else if (entered && held && exited && current == null && !disappeared) {
                disappeared = true; trace.add("frame " + frames + " bubble disappeared");
            }
        } catch (ReflectiveOperationException e) { trace.add("frame inspection failed: " + e); finish(Minecraft.getInstance(), e.toString()); }
    }
    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!enabled() || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            require(System.nanoTime() - started < 180_000_000_000L, "timeout role=" + role + " phase=" + phase + " page=" + page()
                + " visible=" + PhoneOverlay.isVisible() + " bobReady=" + bobReady + " unreadWait=" + unreadObserved);
            if (role == null) {
                role = System.getProperty("huhutalk.playerChatSmokeRole");
                require("Alice".equals(role) || "Bob".equals(role), "invalid role=" + role);
                require(ModList.get().isLoaded("huhutalk") && !ModList.get().isLoaded("touhou_little_maid"), "mod precondition");
            }
            if (mc.player == null || mc.level == null || mc.getConnection() == null) return;
            if (self == null) {
                require(mc.player.getGameProfile().getName().equals("Huhu" + role), "unexpected identity");
                if (notificationProfile()) require(HuhuTalkClientSettings.isUiAnimationEnabled() && !HuhuTalkClientSettings.isDndEnabled(), "notification settings precondition");
                self = mc.player.getUUID(); trace.add("connected " + role + " UUID=" + self);
            }
            if (peer == null) {
                String name = role.equals("Alice") ? "HuhuBob" : "HuhuAlice";
                var info = mc.getConnection().getOnlinePlayers().stream().filter(p -> p.getProfile().getName().equals(name)).findFirst();
                if (info.isEmpty()) return;
                peer = info.get().getProfile().getId(); trace.add("peer " + name + " UUID=" + peer);
            }
            if (role.equals("Bob")) { bob(mc); return; }
            if (phase == 0 && mc.screen == null) {
                KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey()); next();
            } else if (phase == 1 && PhoneOverlay.isFloatingScreen() && PhoneOverlay.getCurrentPage() instanceof MainPage && ready()) {
                int[] icon = MainPage.appIconCenterScreen(MainPage.SLOT_TALK);
                require(icon != null, "Talk icon unavailable");
                click(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY(), "Talk"); next();
            } else if (phase == 2 && PhoneOverlay.getCurrentPage() instanceof MessageListPage && ready()) {
                int navH = Math.round(mc.font.lineHeight * PhoneText.scale(1.5f));
                int raise = Math.round(mc.font.lineHeight * PhoneText.scale(.25f));
                click(PhoneOverlay.getPhoneWidth() / 2.0, PhoneOverlay.getStatusBarHeight() + PhoneOverlay.getPhoneHeight() - raise - navH / 2.0, "contact tab"); next();
            } else if (phase == 3 && PhoneOverlay.getCurrentPage() instanceof ContactListPage p && ready()) {
                if (!contactsReady(p)) return;
                if (contactClick(p, null)) { phase = 5; frameAt = frames; }
            } else if (phase == 5 && PhoneOverlay.getCurrentPage() instanceof PlayerContactPickerPage && ready()) {
                click(10, contentTop() + PhoneText.px(13), "search input");
                type(mc, "HuhuBob"); next();
            } else if (phase == 6 && PhoneOverlay.getCurrentPage() instanceof PlayerContactPickerPage p && ready()) {
                if (!"HuhuBob".equals(field(p, "prefix")) || field(p, "onlineRequest") != null || (long) field(p, "searchAt") != 0) return;
                List<?> rows = (List<?>) field(p, "rows");
                int index = indexOf(rows, peer);
                if (index < 0) return;
                click(PhoneOverlay.getPhoneWidth() - PhoneText.px(25), contentTop() + PhoneText.px(26 + 32 * index + 16), "candidate add UUID=" + peer);
                require(peer.equals(field(p, "addTarget")) && field(p, "addRequest") != null, "candidate add request missing: " + pickerState(p));
                recordPickerState(p); next();
            } else if (phase == 7 && PhoneOverlay.getCurrentPage() instanceof PlayerContactPickerPage p) {
                recordPickerState(p);
                if (field(p, "addRequest") == null && (long) field(p, "addRetryAt") == 0) {
                    require(((String) field(p, "error")).isEmpty(), "candidate add failed: " + pickerState(p));
                    require(false, "candidate add has no request, retry, or error: " + pickerState(p));
                }
            } else if (phase == 7 && PhoneOverlay.getCurrentPage() instanceof ContactListPage p && ready()) {
                if (!contactsReady(p) || !contactClick(p, peer)) return;
                aliceContacts = p; contactOk = true; next();
            } else if (phase == 8 && PhoneOverlay.getCurrentPage() instanceof ChatPage p && ready()) {
                require(p.matchesPlayer(peer), "chat peer mismatch");
                chatInput(p, mc, ALICE); next();
            } else if (phase == 9 && PhoneOverlay.getCurrentPage() instanceof ChatPage p && ready()) {
                if (notificationProfile() && !Files.exists(readinessSignal())) return;
                if (notificationProfile() && !aliceReadyLogged) { trace.add("Bob closed-phone readiness signal received"); aliceReadyLogged = true; }
                chatSend(p); next();
            } else if (phase == 10 && PhoneOverlay.getCurrentPage() instanceof ChatPage p && ready()) {
                List<?> rows = (List<?>) field(p, "playerRows");
                List<?> bubbles = (List<?>) field(p, "messages");
                var messages = PlayerConversationClient.messages(peer);
                if (messages.size() != 2 || rows.size() != 2 || bubbles.size() != 2) return;
                require(messages.get(0).sender().equals(self) && messages.get(0).text().equals(ALICE)
                    && messages.get(1).sender().equals(peer) && messages.get(1).text().equals(BOB) && rows.equals(PlayerConversationClient.timeline(peer))
                    && rows.stream().allMatch(row -> row instanceof PlayerConversationClient.TimelineRow timelineRow && timelineRow.text() != null) && ALICE.equals(call(bubbles.get(0), "text")) && BOB.equals(call(bubbles.get(1), "text")), "rendered conversation mismatch " + messages);
                if (notificationProfile()) require(NotificationManager.getPlayerUnread(peer) == 0, "Alice active conversation unread");
                trace.add("rendered chat page=" + page() + " peer=" + peer + " messages=" + messages);
                click(1, PhoneOverlay.getStatusBarHeight() + 2, "back"); next();
            } else if (phase == 11 && PhoneOverlay.getCurrentPage() instanceof ContactListPage p && ready()) {
                require(p == aliceContacts, "returned to different contacts page");
                chatOk = true; trace.add("returned page=" + page()); finish(mc, "completed");
            }
        } catch (Throwable e) {
            if (PhoneOverlay.getCurrentPage() instanceof PlayerContactPickerPage p) {
                try { recordPickerState(p); } catch (ReflectiveOperationException diagnostic) { trace.add("picker diagnostic failed: " + diagnostic); }
            }
            trace.add("failure phase=" + phase + " page=" + page() + " " + e); finish(mc, e.toString());
        }
    }
    private static void bob(Minecraft mc) throws Exception {
        if (notificationProfile() && !bobReady) {
            if (!bobHandsCleared) {
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                mc.player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                bobHandsCleared = true; frameAt = frames;
                trace.add("Bob cleared held items; waiting for holder state");
                return;
            }
            if (!bobCloseRequested) {
                if (frames <= frameAt) return;
                if (PhoneOverlay.isVisible()) {
                    KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                    trace.add("Bob requested phone close");
                } else trace.add("Bob phone already closed after clearing hands");
                bobCloseRequested = true; frameAt = frames;
                return;
            }
            if (PhoneOverlay.isVisible() || !ready()) return;
            Files.createDirectories(readinessSignal().getParent());
            Files.writeString(readinessSignal(), "closed\n");
            bobReady = true; trace.add("Bob phone invisible and animation idle; readiness signal written");
        }
        var messages = PlayerConversationClient.messages(peer);
        boolean received = messages.stream().anyMatch(m -> m.sender().equals(peer) && m.text().equals(ALICE));
        if (received && !bobSent) {
            if (phase == 0) {
                if (notificationProfile()) {
                    require(!PhoneOverlay.isVisible(), "Bob phone should be closed on receipt");
                    int unread = NotificationManager.getPlayerUnread(peer);
                    require(unread <= 1, "Bob expected one unread on receipt, got " + unread);
                    if (unread == 0) { if (!unreadObserved) { trace.add("message received; waiting for unread=1"); unreadObserved = true; } return; }
                    if (!disappeared) return;
                    trace.add("received with phone closed unread=1; bubble entered, held, exited and disappeared");
                }
                if (!PhoneOverlay.isFloatingScreen()) KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                next(); return;
            }
            if (phase == 1 && PhoneOverlay.isFloatingScreen() && PhoneOverlay.getCurrentPage() instanceof MainPage && ready()) {
                int[] icon = MainPage.appIconCenterScreen(MainPage.SLOT_TALK);
                require(icon != null, "Talk icon unavailable");
                click(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY(), "Bob Talk"); next(); return;
            }
            if (phase == 2 && PhoneOverlay.getCurrentPage() instanceof MessageListPage && ready()) {
                int navH = Math.round(mc.font.lineHeight * PhoneText.scale(1.5f));
                int raise = Math.round(mc.font.lineHeight * PhoneText.scale(.25f));
                click(PhoneOverlay.getPhoneWidth() / 2.0, PhoneOverlay.getStatusBarHeight() + PhoneOverlay.getPhoneHeight() - raise - navH / 2.0, "Bob contact tab"); next(); return;
            }
            if (phase == 3 && PhoneOverlay.getCurrentPage() instanceof ContactListPage p && ready()) {
                if (!contactsReady(p)) return;
                if (contactClick(p, peer)) { phase = 7; frameAt = frames; return; }
                if (contactClick(p, null)) next(); return;
            }
            if (phase == 4 && PhoneOverlay.getCurrentPage() instanceof PlayerContactPickerPage && ready()) {
                click(10, contentTop() + PhoneText.px(13), "Bob search input"); type(mc, "HuhuAlice"); next(); return;
            }
            if (phase == 5 && PhoneOverlay.getCurrentPage() instanceof PlayerContactPickerPage p && ready()) {
                if (!"HuhuAlice".equals(field(p, "prefix")) || field(p, "onlineRequest") != null || (long) field(p, "searchAt") != 0) return;
                int index = indexOf((List<?>) field(p, "rows"), peer);
                if (index < 0) return;
                click(PhoneOverlay.getPhoneWidth() - PhoneText.px(25), contentTop() + PhoneText.px(26 + 32 * index + 16), "Bob candidate add UUID=" + peer);
                require(peer.equals(field(p, "addTarget")) && field(p, "addRequest") != null, "Bob candidate add request missing: " + pickerState(p));
                recordPickerState(p); next(); return;
            }
            if (phase == 6 && PhoneOverlay.getCurrentPage() instanceof PlayerContactPickerPage p) {
                recordPickerState(p);
                if (field(p, "addRequest") == null && (long) field(p, "addRetryAt") == 0) {
                    require(((String) field(p, "error")).isEmpty(), "Bob candidate add failed: " + pickerState(p));
                    require(false, "Bob candidate add has no request, retry, or error: " + pickerState(p));
                }
                return;
            }
            if (phase == 6 && PhoneOverlay.getCurrentPage() instanceof ContactListPage p && ready()) {
                if (!contactsReady(p) || !contactClick(p, peer)) return;
                next(); return;
            }
            if (phase == 7 && PhoneOverlay.getCurrentPage() instanceof ChatPage p && ready()) {
                require(p.matchesPlayer(peer), "Bob chat peer mismatch");
                if (notificationProfile()) { require(NotificationManager.getPlayerUnread(peer) == 0, "Bob unread did not clear"); notificationOk = true; trace.add("Bob opened conversation unread=0"); }
                chatInput(p, mc, BOB); next(); return;
            }
            if (phase == 8 && PhoneOverlay.getCurrentPage() instanceof ChatPage p && ready()) { chatSend(p); bobSent = true; return; }
        }
        if (bobSent && messages.stream().anyMatch(m -> m.sender().equals(self) && m.text().equals(BOB))) {
            peerOk = true; trace.add("sent from=" + self + " text=" + BOB + " messages=" + messages); finish(mc, "completed");
        }
    }
    private static boolean notificationProfile() { return NOTIFICATION_PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")); }
    private static Path readinessSignal() { return Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")).getParent().resolve("bob-phone-ready.signal"); }
    private static boolean enabled() { return PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || notificationProfile(); }
    private static Object staticField(Class<?> type, String name) throws ReflectiveOperationException {
        Field f = type.getDeclaredField(name); f.setAccessible(true); return f.get(null);
    }
    private static int indexOf(List<?> rows, UUID id) {
        for (int i = 0; i < rows.size(); i++) if (rows.get(i) instanceof Entry e && e.id().equals(id)) return i;
        return -1;
    }
    private static Object call(Object obj, String name, Class<?>[] types, Object... args) throws ReflectiveOperationException {
        var method = obj.getClass().getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(obj, args);
    }
    private static Object call(Object obj, String name) throws ReflectiveOperationException { return call(obj, name, new Class<?>[0]); }
    private static int layout(ChatPage p, String name) throws ReflectiveOperationException { return (int) call(p, name, new Class<?>[] { int.class }, 0); }
    private static void chatInput(ChatPage p, Minecraft mc, String text) throws ReflectiveOperationException {
        click(layout(p, "inputLeft") + 2, PhoneOverlay.getStatusBarHeight() + layout(p, "inputTop") + 2, "chat input");
        require(mc.screen instanceof PhoneInputScreen, "chat input screen missing");
        for (char ch : text.toCharArray()) require(mc.screen.charTyped(ch, 0), "character rejected: " + ch);
        mc.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0); trace.add("typed chat draft=" + text);
    }
    private static void chatSend(ChatPage p) throws ReflectiveOperationException {
        click(layout(p, "sendX") + 1, PhoneOverlay.getStatusBarHeight() + layout(p, "sendY") + 1, "send");
    }
    private static boolean contactsReady(ContactListPage p) throws ReflectiveOperationException {
        return field(p, "savedRequest") == null && (long) field(p, "refreshAt") == 0 && (boolean) field(p, "playerInitialized");
    }
    private static boolean contactClick(ContactListPage p, UUID id) throws ReflectiveOperationException {
        List<?> rows = (List<?>) field(p, "rows"); PhoneList<?> list = (PhoneList<?>) field(p, "list");
        for (int i = 0; i < rows.size(); i++) {
            Object row = rows.get(i); Entry player = (Entry) call(row, "player");
            boolean target = id == null ? !(boolean) call(row, "header") && call(row, "group") == null && call(row, "maid") == null && player == null : player != null && player.id().equals(id);
            if (!target) continue;
            int height = (int) call(list, "itemHeight", new Class<?>[] { int.class }, i);
            click(id == null ? PhoneOverlay.getPhoneWidth() - PhoneText.px(10) : PhoneText.px(10), contentTop() + list.itemY(i) + height / 2.0, id == null ? "add contact" : "saved contact UUID=" + id);
            return true;
        }
        return false;
    }
    private static Object field(Object instance, String name) throws ReflectiveOperationException {
        Field f = instance.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(instance);
    }
    private static String pickerState(PlayerContactPickerPage p) throws ReflectiveOperationException {
        return "target=" + field(p, "addTarget") + " request=" + field(p, "addRequest")
            + " attempts=" + field(p, "addAttempts") + " retryAt=" + field(p, "addRetryAt")
            + " onlineRequest=" + field(p, "onlineRequest") + " searchAt=" + field(p, "searchAt") + " error=" + field(p, "error");
    }
    private static void recordPickerState(PlayerContactPickerPage p) throws ReflectiveOperationException {
        String state = pickerState(p);
        if (!state.equals(pickerState)) { pickerState = state; trace.add("picker " + state); }
    }
    private static int contentTop() throws ReflectiveOperationException {
        var method = PhonePage.class.getDeclaredMethod("contentTop"); method.setAccessible(true);
        return PhoneOverlay.getStatusBarHeight() + (int) method.invoke(PhoneOverlay.getCurrentPage());
    }
    private static boolean ready() throws ReflectiveOperationException {
        Field t = PhoneOverlay.class.getDeclaredField("transTween"), a = PhoneOverlay.class.getDeclaredField("launchActive"), c = PhoneOverlay.class.getDeclaredField("containerAnim");
        t.setAccessible(true); a.setAccessible(true); c.setAccessible(true);
        return frames > frameAt && t.get(null) == null && !(boolean) a.get(null) && c.get(null).toString().equals("IDLE");
    }
    private static void next() { phase++; frameAt = frames; }
    private static String page() { return PhoneOverlay.getCurrentPage() == null ? "null" : PhoneOverlay.getCurrentPage().getClass().getName(); }
    private static void click(double x, double y, String action) {
        trace.add(action + " page=" + page() + " local=" + x + "," + y);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }
    private static void type(Minecraft mc, String text) {
        require(mc.screen instanceof PhoneTextCaptureScreen, "text capture screen missing");
        for (char ch : text.toCharArray()) require(mc.screen.charTyped(ch, 0), "character rejected: " + ch);
        mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0); trace.add("typed and committed=" + text);
    }
    private static void require(boolean ok, String why) { if (!ok) throw new IllegalStateException(why); }
    private static void finish(Minecraft mc, String reason) {
        if (finished) return; finished = true;
        try {
            Path dir = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); Files.createDirectories(dir);
            var gson = new GsonBuilder().setPrettyPrinting().create(); Map<String, Object> checks = new LinkedHashMap<>();
            Map<String, Boolean> outcomes = "Alice".equals(role) ? Map.of("alice-contact-ui", contactOk, "alice-chat-ui", chatOk) : Map.of("bob-ui-peer", peerOk);
            if (notificationProfile() && "Bob".equals(role)) {
                outcomes = new LinkedHashMap<>(outcomes); outcomes.put("bob-notification", notificationOk);
            }
            for (var e : outcomes.entrySet()) {
                String file = e.getKey() + ".json";
                Files.writeString(dir.resolve(file), gson.toJson(Map.of("ok", e.getValue(), "reason", reason, "trace", trace)));
                checks.put(e.getKey(), Map.of("status", e.getValue() ? "passed" : "failed", "evidence", List.of(file)));
            }
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", System.getProperty("huhutalk.playerChatSmokeProfile"), "completed", true, "checks", checks)));
        } catch (Throwable e) { System.err.println("UI acceptance receipt failed: " + e); } finally { mc.stop(); }
    }
}
