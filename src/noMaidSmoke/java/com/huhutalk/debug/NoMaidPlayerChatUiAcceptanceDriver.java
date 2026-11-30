package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.render.PhoneMessageNotificationHud;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.common.contact.PlayerContactProtocol.Entry;
import com.huhutalk.common.space.SpaceModels.ContactPrivacy;
import com.huhutalk.phone.PhoneOverlay;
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
    private static long noticeQueuedAt;
    private static String role;
    private static UUID self, peer;
    private static ContactListPage aliceContacts;
    private static PlayerSpaceUiAcceptance space;

    private NoMaidPlayerChatUiAcceptanceDriver() {}
    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        if (!enabled() || finished) return;
        frames++;
        if (space != null) space.render(Minecraft.getInstance());
        if (!notificationProfile() || !"Bob".equals(role) || peer == null) return;
        try {
            Object current = staticField(PhoneMessageNotificationHud.class, "current");
            if (current instanceof NotificationManager.NewNotification n && n.type() == NotificationManager.ContactType.PLAYER && n.contactId().equals(peer.toString())) {
                long visible = (long) staticField(PhoneMessageNotificationHud.class, "visibleNanos");
                if (!PhoneOverlay.isVisible()) { require(visible == 0, "notification rendered before opening handset"); return; }
                if (visible > 0 && visible < 250_000_000L && !entered) { entered = true; trace.add("frame " + frames + " phone banner entering"); }
                if (visible >= 250_000_000L && visible < 4_000_000_000L && !held) { held = true; trace.add("frame " + frames + " phone banner held name=" + staticField(PhoneMessageNotificationHud.class, "currentName")); }
                if (visible >= 4_000_000_000L && !exited) { exited = true; trace.add("frame " + frames + " phone banner exiting"); }
            } else if (entered && held && exited && current == null && !disappeared) {
                disappeared = true; trace.add("frame " + frames + " bubble disappeared");
            }
        } catch (ReflectiveOperationException | IllegalStateException e) { trace.add("frame inspection failed: " + e); finish(Minecraft.getInstance(), e.toString()); }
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
            if (spaceRestart()) {
                if (runSpace(mc)) finish(mc, "completed");
                return;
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
                if (!PlayerConversationClient.discoveryComplete()) return;
                String group = contactGroup(p, peer);
                if (group == null) return;
                require(group.endsWith("strangers"), "untouched peer is not a stranger");
                if (!contactClick(p, peer)) return;
                aliceContacts = p; next();
            } else if (phase == 4 && isPage("ContactInfoPage") && ready()) {
                click(number(PhoneOverlay.getCurrentPage(), "gearX") + 1,
                        PhoneOverlay.getStatusBarHeight() + 2, "contact settings");
                next();
            } else if (phase == 5 && isPage("ContactSettingsPage") && ready()) {
                Object settings = PhoneOverlay.getCurrentPage();
                Object privacy = field(settings, "privacy");
                if (privacy == null) return;
                require(ContactPrivacy.DEFAULT.equals(privacy), "new contact privacy should default off");
                contactSetting(0, "mute contact");
                contactSetting(1, "pin conversation");
                HuhuTalkClientSettings.load();
                var preferences = NotificationManager.preferences(NotificationManager.ContactType.PLAYER, peer.toString());
                require(preferences.muted() && preferences.pinned(), "contact preferences were lost after reloading");
                var notifications = new ArrayList<NotificationManager.NewNotification>();
                java.util.function.Consumer<NotificationManager.NewNotification> listener = notifications::add;
                NotificationManager.addNotificationListener(listener);
                try {
                    NotificationManager.addPlayerUnread(peer, 1);
                    require(notifications.isEmpty() && NotificationManager.getPlayerUnread(peer) == 1,
                            "muted contact should keep unread counts and suppress reminders");
                } finally {
                    NotificationManager.clearPlayerUnread(peer);
                    NotificationManager.removeNotificationListener(listener);
                }
                contactSetting(0, "unmute contact");
                contactSetting(1, "unpin conversation");
                preferences = NotificationManager.preferences(NotificationManager.ContactType.PLAYER, peer.toString());
                require(!preferences.muted() && !preferences.pinned(), "contact preferences did not switch off");
                click(1, PhoneOverlay.getStatusBarHeight() + 2, "back to contact info");
                next();
            } else if (phase == 6 && isPage("ContactInfoPage") && ready()) {
                contactOk = true;
                contactAction(2, "message from contact info");
                phase = 8; frameAt = frames;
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
            } else if (phase == 11 && isPage("ContactInfoPage") && ready()) {
                click(1, PhoneOverlay.getStatusBarHeight() + 2, "back to contacts");
                frameAt = frames;
            } else if (phase == 11 && PhoneOverlay.getCurrentPage() instanceof ContactListPage p && ready()) {
                require(p == aliceContacts, "returned to different contacts page");
                if (!notificationProfile()) {
                    trace.add("returned to original contacts after chat");
                    next();
                } else {
                    checkOffline(mc, p);
                }
            } else if (phase == 12 && runSpace(mc)) {
                next();
            } else if (phase == 13 && PhoneOverlay.getCurrentPage() instanceof ContactListPage p && ready()) {
                checkOffline(mc, p);
            }
        } catch (Throwable e) {
            trace.add("failure phase=" + phase + " page=" + page() + " " + e); finish(mc, e.toString());
        }
    }
    private static void checkOffline(Minecraft mc, ContactListPage p) throws ReflectiveOperationException {
        if (mc.getConnection().getPlayerInfo(peer) != null) return;
        if (space != null && !PlayerConversationClient.discoveryComplete()) return;
        String group = contactGroup(p, peer);
        require(group != null && group.endsWith("players"), "offline peer disappeared from the player group");
        trace.add("offline peer retained in players group");
        chatOk = true; trace.add("returned page=" + page()); finish(mc, "completed");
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
                    if (noticeQueuedAt == 0) noticeQueuedAt = System.nanoTime();
                    if (System.nanoTime() - noticeQueuedAt < 750_000_000L) return;
                    require(staticField(PhoneMessageNotificationHud.class, "current") != null, "closed handset lost queued notification");
                    trace.add("received with phone closed unread=1; opening handset to display banner");
                }
                if (!PhoneOverlay.isFloatingScreen()) KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                next(); return;
            }
            if (phase == 1 && PhoneOverlay.isFloatingScreen() && PhoneOverlay.getCurrentPage() instanceof MainPage && ready()) {
                if (notificationProfile() && !disappeared) return;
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
                if (!PlayerConversationClient.discoveryComplete()) return;
                if (contactClick(p, peer)) next();
                return;
            }
            if (phase == 4 && isPage("ContactInfoPage") && ready()) {
                contactAction(2, "Bob message from contact info");
                phase = 7; frameAt = frames;
                return;
            }
            if (phase == 7 && PhoneOverlay.getCurrentPage() instanceof ChatPage p && ready()) {
                require(p.matchesPlayer(peer), "Bob chat peer mismatch");
                if (notificationProfile()) { require(NotificationManager.getPlayerUnread(peer) == 0, "Bob unread did not clear"); notificationOk = true; trace.add("Bob opened conversation unread=0"); }
                chatInput(p, mc, BOB); next(); return;
            }
            if (phase == 8 && PhoneOverlay.getCurrentPage() instanceof ChatPage p && ready()) { chatSend(p); bobSent = true; return; }
        }
        if (bobSent && messages.stream().anyMatch(m -> m.sender().equals(self) && m.text().equals(BOB))) {
            if (!peerOk) {
                peerOk = true; trace.add("sent from=" + self + " text=" + BOB + " messages=" + messages);
            }
            if (notificationProfile() || runSpace(mc)) finish(mc, "completed");
        }
    }
    private static boolean spaceRestart() {
        return !notificationProfile() && Boolean.getBoolean("huhutalk.spaceSmokeRestart");
    }
    private static boolean runSpace(Minecraft mc) throws Exception {
        if (space == null) {
            space = new PlayerSpaceUiAcceptance(role, self, peer, spaceRestart(),
                    Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")));
        }
        return space.tick(mc, frames, ready());
    }
    private static boolean notificationProfile() { return NOTIFICATION_PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")); }
    private static Path readinessSignal() { return Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")).getParent().resolve("bob-phone-ready.signal"); }
    private static boolean enabled() { return PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || notificationProfile(); }
    static Object staticField(Class<?> type, String name) throws ReflectiveOperationException {
        Field f = type.getDeclaredField(name); f.setAccessible(true); return f.get(null);
    }
    private static Object call(Object obj, String name, Class<?>[] types, Object... args) throws ReflectiveOperationException {
        var method = obj.getClass().getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(obj, args);
    }
    private static Object call(Object obj, String name) throws ReflectiveOperationException { return call(obj, name, new Class<?>[0]); }
    private static int layout(ChatPage p, String name) throws ReflectiveOperationException { return (int) call(p, name, new Class<?>[] { int.class }, 0); }
    private static boolean isPage(String name) {
        return PhoneOverlay.getCurrentPage() != null && PhoneOverlay.getCurrentPage().getClass().getSimpleName().equals(name);
    }
    private static int number(Object object, String method) throws ReflectiveOperationException {
        return (int) call(object, method);
    }
    private static void contactAction(int index, String label) throws ReflectiveOperationException {
        Object info = PhoneOverlay.getCurrentPage();
        int x = (int) call(info, "actionX", new Class<?>[] { int.class }, index);
        click(x + 2, contentTop() + number(info, "actionsY") + 2, label);
    }
    private static void contactSetting(int index, String label) throws ReflectiveOperationException {
        Object row = ((List<?>) call(PhoneOverlay.getCurrentPage(), "layout")).get(index);
        click(PhoneText.px(10), contentTop() + number(row, "top") + number(row, "height") / 2.0, label);
    }
    private static void chatInput(ChatPage p, Minecraft mc, String text) throws ReflectiveOperationException {
        click(layout(p, "inputLeft") + 2, PhoneOverlay.getStatusBarHeight() + layout(p, "inputTop") + 2, "chat input");
        require(mc.screen instanceof PhoneInputScreen, "chat input screen missing");
        for (char ch : text.toCharArray()) require(mc.screen.charTyped(ch, 0), "character rejected: " + ch);
        mc.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0); trace.add("typed chat draft=" + text);
    }
    private static void chatSend(ChatPage p) throws ReflectiveOperationException {
        click(layout(p, "sendX") + 1, PhoneOverlay.getStatusBarHeight() + layout(p, "sendY") + 1, "send");
    }
    private static String contactGroup(ContactListPage page, UUID peer) throws ReflectiveOperationException {
        String group = null;
        for (Object row : (List<?>) field(page, "rows")) {
            if ((boolean) call(row, "header")) group = (String) call(row, "group");
            else if (call(row, "player") instanceof Entry entry && entry.id().equals(peer)) return group;
        }
        return null;
    }
    private static boolean contactClick(ContactListPage p, UUID id) throws ReflectiveOperationException {
        List<?> rows = (List<?>) field(p, "rows"); PhoneList<?> list = (PhoneList<?>) field(p, "list");
        for (int i = 0; i < rows.size(); i++) {
            Object row = rows.get(i); Entry player = (Entry) call(row, "player");
            if (player == null || !player.id().equals(id)) continue;
            int height = (int) call(list, "itemHeight", new Class<?>[] { int.class }, i);
            click(PhoneText.px(10), contentTop() + list.itemY(i) + height / 2.0, "contact UUID=" + id);
            return true;
        }
        return false;
    }
    private static Object field(Object instance, String name) throws ReflectiveOperationException {
        Field f = instance.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(instance);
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
    static void click(double x, double y, String action) {
        trace.add(action + " page=" + page() + " local=" + x + "," + y);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }
    static void require(boolean ok, String why) { if (!ok) throw new IllegalStateException(why); }
    private static void finish(Minecraft mc, String reason) {
        if (finished) return; finished = true;
        try {
            Path dir = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); Files.createDirectories(dir);
            var gson = new GsonBuilder().setPrettyPrinting().create(); Map<String, Object> checks = new LinkedHashMap<>();
            Map<String, Boolean> outcomes = spaceRestart() ? Map.of() : "Alice".equals(role)
                    ? Map.of("alice-contact-ui", contactOk, "alice-chat-ui", chatOk) : Map.of("bob-ui-peer", peerOk);
            if (notificationProfile() && "Bob".equals(role)) {
                outcomes = new LinkedHashMap<>(outcomes); outcomes.put("bob-notification", notificationOk);
            }
            for (var e : outcomes.entrySet()) {
                String file = e.getKey() + ".json";
                Files.writeString(dir.resolve(file), gson.toJson(Map.of("ok", e.getValue(), "reason", reason, "trace", trace)));
                checks.put(e.getKey(), Map.of("status", e.getValue() ? "passed" : "failed", "evidence", List.of(file)));
            }
            if (space != null) space.writeReceipt(mc, reason, checks);
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", System.getProperty("huhutalk.playerChatSmokeProfile"), "completed", true, "checks", checks)));
        } catch (Throwable e) { System.err.println("UI acceptance receipt failed: " + e); } finally { mc.stop(); }
    }
}
