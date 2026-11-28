package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.api.phone.ui.PhoneGrid;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.init.HuhuTalkBlocks;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.FileTransferPage;
import com.huhutalk.phone.pages.MainPage;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.lwjgl.glfw.GLFW;

/** Two clients exchange a real starter-kit item through the shared phone pages. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidPlayerItemAcceptanceDriver {
    private static final String PROFILE = "no-maid-player-item";
    private static final Class<?>[] NO_ARGS = new Class<?>[0];
    private static final Class<?>[] INT_ARG = {int.class};
    private static int phase, wait, sourceSlot = -1;
    private static UUID peer;
    private static ChatPage chat;
    private static boolean finished;
    private static long started;

    private NoMaidPlayerItemAcceptanceDriver() {}

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (finished || !PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile"))) return;
        var mc = Minecraft.getInstance();
        boolean alice = "Alice".equals(System.getProperty("huhutalk.playerChatSmokeRole"));
        if (started == 0) started = System.nanoTime();
        try {
            require(System.nanoTime() - started < 155_000_000_000L, "timeout at phase " + phase);
            if (mc.player == null || mc.getConnection() == null || wait-- > 0) return;
            if (peer == null) {
                String name = alice ? "HuhuBob" : "HuhuAlice";
                var info = mc.getConnection().getPlayerInfo(name);
                if (info == null || count(mc) != 1) return;
                peer = info.getProfile().getId();
            }
            if (phase == 0) {
                if (!PhoneOverlay.isVisible()) KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                advance();
            } else if (phase == 1 && PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof MainPage) {
                chat = new ChatPage(peer, alice ? "HuhuBob" : "HuhuAlice");
                PhoneOverlay.pushPage(chat);
                advance();
            } else if (alice) {
                send(mc);
            } else {
                receive(mc);
            }
        } catch (Throwable problem) {
            finish(mc, alice, false, "phase " + phase + ": " + problem);
        }
    }

    private static void send(Minecraft mc) throws Exception {
        var page = PhoneOverlay.getCurrentPage();
        if (phase == 2 && page == chat) {
            var open = ChatPage.class.getDeclaredMethod("openExtraTool", int.class);
            open.setAccessible(true);
            open.invoke(chat, 0);
            advance();
        } else if (phase == 3 && page instanceof FileTransferPage file) {
            for (int i = 0; i < 36; i++) {
                if (mc.player.getInventory().getItem(i).is(HuhuTalkBlocks.WIFI_BLOCK_ITEM.get())) { sourceSlot = i; break; }
            }
            require(sourceSlot >= 0 && sourceSlot < 5, "starter Wi-Fi block missing from first inventory row");
            var grid = (PhoneGrid<?>) field(file, "backpackGrid");
            int half = getInt(FileTransferPage.class, file, "cell", NO_ARGS) / 2;
            int top = getInt(PhonePage.class, file, "contentTop", NO_ARGS);
            click(grid.cellX(sourceSlot) + half, top + grid.cellY(sourceSlot) + half);
            require(chat.transferSlot(0) == sourceSlot, "shared file page did not queue the item");
            click(2, 2);
            advance();
        } else if (phase == 4 && page == chat) {
            int x = getInt(ChatPage.class, chat, "sendX", INT_ARG, 0);
            int y = getInt(ChatPage.class, chat, "sendY", INT_ARG, 0);
            click(x + 1, y + 1);
            click(x + 1, y + 1);
            advance();
        } else if (phase == 5 && delivered() != null && !delivered().pending()) {
            if (count(mc) != 0 || chat.transferSlot(0) >= 0) return;
            require(PlayerConversationClient.timeline(peer).stream().filter(row -> row.item() != null).count() == 1,
                    "repeat send produced multiple attachments");
            finish(mc, true, true, delivered().messageId().toString());
        }
    }

    private static void receive(Minecraft mc) throws Exception {
        if (PhoneOverlay.getCurrentPage() != chat) return;
        var message = delivered();
        if (phase == 2 && message != null && message.pending()) {
            if (((List<?>) field(chat, "messages")).isEmpty()) return;
            require(count(mc) == 1, "receiver inventory changed before claim");
            int y = getInt(ChatPage.class, chat, "inputTop", INT_ARG, 0);
            click(PhoneOverlay.getPhoneWidth() / 3, y - 12);
            click(PhoneOverlay.getPhoneWidth() / 3, y - 12);
            advance();
        } else if (phase == 3 && message != null && !message.pending()) {
            if (count(mc) < 2) return;
            require(count(mc) == 2, "claim was applied more than once");
            finish(mc, false, true, message.messageId().toString());
        }
    }

    private static PlayerItemMessage delivered() {
        for (var row : PlayerConversationClient.timeline(peer)) {
            if (row.item() != null) return row.item();
        }
        return null;
    }

    private static int count(Minecraft mc) {
        return mc.player.getInventory().items.stream().filter(stack -> stack.is(HuhuTalkBlocks.WIFI_BLOCK_ITEM.get()))
                .mapToInt(stack -> stack.getCount()).sum();
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static int getInt(Class<?> type, Object owner, String name, Class<?>[] params, Object... args) throws ReflectiveOperationException {
        var method = type.getDeclaredMethod(name, params);
        method.setAccessible(true);
        return (int) method.invoke(owner, args);
    }

    private static void click(double x, double pageY) {
        double y = PhoneOverlay.getStatusBarHeight() + pageY;
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }

    private static void advance() { phase++; wait = 9; }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static void finish(Minecraft mc, boolean alice, boolean ok, String diagnostic) {
        finished = true;
        String check = alice ? "alice-file-send" : "bob-file-claim";
        Path path = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput"));
        var gson = new GsonBuilder().setPrettyPrinting().create();
        try {
            Files.createDirectories(path);
            Files.writeString(path.resolve(check + ".json"), gson.toJson(Map.of("success", ok, "detail", diagnostic)));
            Files.writeString(path.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "completed", true,
                    "profile", PROFILE, "checks", Map.of(check,
                    Map.of("status", ok ? "passed" : "failed", "evidence", List.of(check + ".json"))))));
        } catch (Exception error) {
            System.err.println("Player item receipt failed: " + error);
        } finally {
            mc.stop();
        }
    }
}
