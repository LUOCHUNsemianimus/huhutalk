package com.huhutalk.debug;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.ChatPop;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

/** Opt-in fixture only. Use the normal chat renderer and local, unsent test rows. */
final class StyleProbe {
    private static final boolean ENABLED = "1".equals(System.getenv("HUHUTALK_STYLE_PROBE"));
    private static final boolean[] MODERN = {false,true,true,false,true,false,false,true};
    private static final boolean CURSORS = "1".equals(System.getenv("HUHUTALK_CURSOR_PROBE"));
    private static java.lang.reflect.Field nx, ny;
    private static float savedX, savedY;
    private static String savedTheme;

    private static void cursor(int block) throws Exception {
        if (nx == null) {
            nx = PhoneOverlay.class.getDeclaredField("cursorNX");
            ny = PhoneOverlay.class.getDeclaredField("cursorNY");
            nx.setAccessible(true);
            ny.setAccessible(true);
            savedX = nx.getFloat(null);
            savedY = ny.getFloat(null);
            savedTheme = HuhuTalkClientSettings.getCursorTheme();
        }
        boolean fox = block >= 2 && block <= 4;
        HuhuTalkClientSettings.setFoxCursor(fox);
        nx.setFloat(null, block == 4 ? .975f : .45f);
        ny.setFloat(null, .32f);
        PhoneOverlay.requestRedraw();
    }

    private static ChatPage page;
    private static List<Object> rows, saved;
    private static Constructor<?> constructor;
    private static int frame;
    private static long previous;
    private static boolean done;

    private static boolean checkInbox = "1".equals(System.getenv("HUHUTALK_INBOX_PROBE"));

    static boolean running() {
        if (done && checkInbox && PhoneOverlay.getCurrentPage() instanceof com.huhutalk.phone.pages.MessageListPage list
                && list.modernList() && !com.huhutalk.client.ChatHistoryStorage.getConversationIds().isEmpty()
                && com.huhutalk.client.MaidListCache.getList().stream().anyMatch(m -> m.name() != null && m.name().contains("小雨"))) {
            checkInbox = false;
            try {
                verifyFilter(new com.huhutalk.phone.pages.ContactListPage(), "refreshRows", "rows");
                verifyFilter(new com.huhutalk.phone.pages.MessageListPage(), "refreshConversations", "conversationIds");
            } catch (Exception failure) {
                failure.printStackTrace();
            }
        }
        return page != null;
    }

    @SuppressWarnings("unchecked")
    static boolean hold(ChatPage chat) {
        if (!ENABLED || done) return false;
        if (running()) return true;
        try {
            if (HuhuTalkClientSettings.isModernChat()) throw new IllegalStateException("Expected pixel default");
            page = chat;
            var f = ChatPage.class.getDeclaredField("messages");
            f.setAccessible(true);
            rows = (List<Object>) f.get(page);
            saved = new ArrayList<>(rows);
            var type = Class.forName(ChatPage.class.getName() + "$ChatMessage");
            constructor = type.getDeclaredConstructor(String.class, boolean.class, boolean.class,
                    boolean.class, long.class, String.class, String.class);
            constructor.setAccessible(true);
            rows.clear();
            add("今天想去哪儿？", true);
            add("去湖边吧！我找到了一个好地方。", false);
            add("就在白桦林旁边，能看见日落。", false);
            add("那我们去野餐？", true);
            add("好呀，我带上蛋糕和红茶。", false);
            add("我来准备野餐垫。", true);
            add("记得带相机，今天的云很好看！", false);
            add("好，桥头见！", true);
            System.out.println("STYLE default=pixel");
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            finish();
            return false;
        }
    }

    private static void add(String s, boolean own) throws Exception {
        rows.add(constructor.newInstance(s, own, false, false, 0L, null, null));
        PhoneOverlay.requestRedraw();
    }

    private static final boolean CALL_STYLES = "1".equals(System.getenv("HUHUTALK_CALL_STYLES"));
    private static final java.util.Set<String> sampledCalls = new java.util.HashSet<>();
    private static int callStep;
    private static long callTime;
    private static boolean savedCallStyle;

    static boolean sampleCall(String name) {
        if (!CALL_STYLES || sampledCalls.contains(name)) return false;
        if (callStep > 0 && System.nanoTime() - callTime < 180_000_000L) return true;
        try {
            if (callStep == 0) {
                savedCallStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setModernChat(false);
            } else if (callStep == 1) {
                shot("calls-" + name + "-classic");
                HuhuTalkClientSettings.setModernChat(true);
            } else {
                shot("calls-" + name + "-modern");
                HuhuTalkClientSettings.setModernChat(savedCallStyle);
                sampledCalls.add(name);
                callStep = 0;
                PhoneOverlay.requestRedraw();
                return false;
            }
            callStep++;
            callTime = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        } catch (Exception ex) {
            HuhuTalkClientSettings.setModernChat(savedCallStyle);
            throw new IllegalStateException(name, ex);
        }
    }

    static void shot(String name) throws Exception {
        var mc = Minecraft.getInstance();
        int scale = (int) mc.getWindow().getGuiScale();
        int left = Math.max(0, (PhoneOverlay.getPhoneX() - 6) * scale);
        int top = Math.max(0, (PhoneOverlay.getPhoneY() - 6) * scale);
        var target = mc.getMainRenderTarget();
        if (PhoneOverlay.hasModelScreen()) {
            var field = com.huhutalk.client.render.PhoneScreenTarget.class.getDeclaredField("fbo");
            field.setAccessible(true);
            target = (com.mojang.blaze3d.pipeline.RenderTarget) field.get(null);
            try (var phone = Screenshot.takeScreenshot(target)) {
                phone.writeToFile(ChatCallUiAcceptanceDriver.outputDirectory().resolve("style-" + name + ".png"));
                int bottom = Math.min(phone.getHeight(), (PhoneOverlay.getPhoneHeight() + PhoneOverlay.getStatusBarHeight()) * scale);
                int topRow = Math.max(0, bottom - 240 * scale);
                try (var detail = new NativeImage(phone.getWidth(), bottom - topRow, false)) {
                    for (int y = topRow; y < bottom; y++) for (int x = 0; x < phone.getWidth(); x++)
                        detail.setPixelRGBA(x, y - topRow, phone.getPixelRGBA(x, y));
                    detail.writeToFile(ChatCallUiAcceptanceDriver.outputDirectory().resolve("detail-" + name + ".png"));
                }
            }
            return;
        }
        try (var screen = Screenshot.takeScreenshot(target)) {
            int w = Math.min(screen.getWidth() - left, (PhoneOverlay.getPhoneWidth() + 12) * scale);
            int h = Math.min(screen.getHeight() - top, (int) Math.round(screen.getHeight() * .75) + 12 * scale);
            try (var crop = new NativeImage(w, h, false)) {
                for (int y = 0; y < h; y++) for (int x = 0; x < w; x++)
                    crop.setPixelRGBA(x, y, screen.getPixelRGBA(left + x, top + y));
                crop.writeToFile(ChatCallUiAcceptanceDriver.outputDirectory().resolve("style-" + name + ".png"));
            }
        }
    }

    static void frame() {
        try {
            if (PhoneOverlay.getCurrentPage() != page) throw new IllegalStateException("Page changed");
            PhoneOverlay.requestRedraw();
            long now = System.nanoTime();
            if (frame < 1440) {
                int block = frame / 180;
                int index = frame % 180;
                if (index == 0) {
                    HuhuTalkClientSettings.setModernChat(MODERN[block]);
                    if (CURSORS) cursor(block);
                    PhoneOverlay.requestRedraw();
                }
                if (index == 18 && block <= 1) shot(block == 0 ? "pixel" : "modern");
                if (CURSORS && index == 20) {
                    shot("cursor-" + block);
                    System.out.println("CURSOR " + block + " " + HuhuTalkClientSettings.isModernChat()
                            + " " + HuhuTalkClientSettings.isFoxCursor() + " " + nx.getFloat(null) + " " + ny.getFloat(null));
                }
                if (index >= 40) System.out.println("STYLE_SAMPLE " + block + " " + (now - previous));
                previous = now;
            } else if (frame == 1440) {
                if (ChatPop.active()) throw new IllegalStateException("History replayed");
                add("我已经在桥头等你啦。", false);
            } else if (frame == 1441) {
                System.out.println("STYLE entry=" + ChatPop.active());
                shot("entry");
            } else if (frame >= 1465 && !ChatPop.active()) {
                shot("settled");
                System.out.println("STYLE complete");
                finish();
            }
            frame++;
        } catch (Exception e) {
            e.printStackTrace();
            finish();
        }
    }

    private static void verifyFilter(Object list, String refreshName, String rowsName) throws Exception {
        var type = list.getClass();
        var refresh = type.getDeclaredMethod(refreshName);
        var data = type.getDeclaredField(rowsName);
        var controller = type.getDeclaredField("inbox");
        refresh.setAccessible(true);
        data.setAccessible(true);
        controller.setAccessible(true);
        var inbox = controller.get(list);
        var field = inbox.getClass().getDeclaredField("field");
        field.setAccessible(true);
        var input = (com.huhutalk.api.phone.ui.PhoneTextArea) field.get(inbox);
        refresh.invoke(list);
        int count = ((List<?>) data.get(list)).size();
        input.value("__absent_inbox_probe__");
        refresh.invoke(list);
        if (!((List<?>) data.get(list)).isEmpty()) throw new IllegalStateException("Search did not filter");
        input.value("小雨");
        refresh.invoke(list);
        int matches = ((List<?>) data.get(list)).size();
        if (matches == 0 || (count > 1 && matches >= count)) throw new IllegalStateException("Expected a nonempty subset: " + matches + "/" + count);
        var click = type.getDeclaredMethod("onContentClick", double.class, double.class, int.class, int.class);
        click.setAccessible(true);
        int inset = com.huhutalk.api.phone.ui.PhoneText.px(15);
        click.invoke(list, (double) PhoneOverlay.getPhoneWidth()-inset, (double) inset, 0, 1);
        refresh.invoke(list);
        if (!input.value().isEmpty() || count != ((List<?>) data.get(list)).size())
            throw new IllegalStateException("Search clear did not restore rows");
        System.out.println("INBOX " + rowsName + " count=" + count + " matches=" + matches + " clear=passed");
    }

    private static void finish() {
        if (CURSORS && nx != null && ny != null) {
            try {
                nx.setFloat(null, savedX);
                ny.setFloat(null, savedY);
                HuhuTalkClientSettings.setCursorTheme(savedTheme);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        if (rows != null && saved != null) {
            rows.clear();
            rows.addAll(saved);
        }
        HuhuTalkClientSettings.setModernChat("1".equals(System.getenv("HUHUTALK_MODERN_REGRESSION")));
        PhoneOverlay.requestRedraw();
        page = null;
        rows = saved = null;
        done = true;
    }
}
