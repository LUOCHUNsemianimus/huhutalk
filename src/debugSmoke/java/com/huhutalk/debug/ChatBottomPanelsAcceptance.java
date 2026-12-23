package com.huhutalk.debug;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.FileTransferPage;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

final class ChatBottomPanelsAcceptance {
    static final String FLOATING = "chat-bottom-panels-floating";
    static final String HELD = "chat-bottom-panels-held";
    static final String INPUT = "chat-bottom-panels-anchor-input";

    private static final int CLOSED = -1;
    private static final int VOICE = 0;
    private static final int EMOTE = 1;
    private static final int GALLERY = 2;
    private static final int TOOLS = 4;
    private static final int FIXTURE_MESSAGE_COUNT = 64;
    private static final int[] FLOATING_SEQUENCE = {
            VOICE, CLOSED, EMOTE, CLOSED, GALLERY, CLOSED, TOOLS, CLOSED,
            VOICE, EMOTE, VOICE, CLOSED
    };
    private static final int[] HELD_SEQUENCE = {VOICE, EMOTE, VOICE, CLOSED};

    private final Minecraft mc;
    private final String stableId;
    private final String name;
    private final boolean animation = HuhuTalkClientSettings.isUiAnimationEnabled();
    private final PhoneOverlay.RenderMode originalMode = PhoneOverlay.getRenderMode();
    private final int slot;
    private final ItemStack stack;
    private final float pitch;
    private final long started = System.nanoTime();
    private boolean held;
    private boolean finished;
    private boolean prepared;
    private ChatPage page;
    private Object anchor;
    private int anchorRow;
    private int anchorDistance;
    private int step;
    private int activeIcon = CLOSED;
    private int startHeight;
    private int previousHeight;
    private int targetHeight;
    private int expectedAnchor;
    private boolean offBottom;
    private boolean moving;
    private boolean middle;
    private Sample baseline;
    private boolean anchorPassed;
    private int inputStep;

    ChatBottomPanelsAcceptance(Minecraft mc, String stableId, String name) {
        this.mc = mc;
        this.stableId = stableId;
        this.name = name;
        slot = mc.player.getInventory().selected;
        stack = mc.player.getInventory().getItem(slot).copy();
        pitch = mc.player.getXRot();
    }

    boolean done() {
        if (!finished && System.nanoTime() - started > 26_000_000_000L) {
            fail("deadline exceeded");
        }
        return finished;
    }

    void frame() {
        if (done()) return;
        try {
            if (!prepared) {
                prepareMode();
                return;
            }
            if (baseline == null) {
                if (!uiSettled() || !correctMode() || !PhoneOverlay.isOperatingPhone()) return;
                if (!held && !mediaFrame()) return;
                if (page == null) {
                    openChat();
                    return;
                }
                chooseAnchor();
                Sample frame = sample();
                put(id(), "baselinePanelHeight", frame.height);
                put(id(), "baselineScrollOffset", frame.offset);
                put(id(), "baselineMaxScrollOffset", frame.maxOffset);
                put(id(), "baselineMessageCount", messages().size());
                require(frame.height == 0 && frame.offset == 0 && frame.maxOffset >= 48,
                        "closed page lacks a scrollable message fixture");
                baseline = frame;

                shot("baseline", frame, id());
                return;
            }
            int[] sequence = held ? HELD_SEQUENCE : FLOATING_SEQUENCE;
            Sample frame = sample();
            if (moving) {
                observe(frame);
            } else if (step < sequence.length) {
                if (!offBottom && (held || step == 8)) {
                    beginOffBottom();
                    frame = sample();
                }
                start(sequence[step], frame);
            } else if (held) {
                mark(HELD, true, "model-screen open, cross-height reversal and close");
                finished = true;
            } else {
                if (!verifyInput(frame)) return;
                anchorPassed = true;
                mark(FLOATING, true, "four animated opens and closes, cross-height reversal and synchronous toggles");
                PhoneOverlay.popPage();
                page = null;
                held = true;
                prepared = false;
                baseline = null;
                step = 0;
                offBottom = false;
            }
        } catch (Exception failure) {
            fail(failure.toString());
        }
    }

    private final SpaceVisualAcceptance mediaStyle = new SpaceVisualAcceptance();
    private final java.util.List<String> sampleFiles = new java.util.ArrayList<>();
    private com.huhutalk.phone.IPhonePage mediaPage;
    private int mediaStage;

    // Exercise real UI with isolated, easily identifiable pictures. No player messages are sent.
    private boolean mediaFrame() throws Exception {
        if (mediaStage == 10) return true;
        switch (mediaStage) {
            case 0 -> {
                mediaStyle.begin(mc);
                var dir = com.huhutalk.client.PhotoLibrary.photoDir();
                java.nio.file.Files.createDirectories(dir);
                String token = java.util.UUID.randomUUID().toString();
                for (int i = 0; i < 7; i++) {
                    var file = dir.resolve("zz-ui-" + token + "-" + i + ".png");
                    var image = new java.awt.image.BufferedImage(48, 32, java.awt.image.BufferedImage.TYPE_INT_RGB);
                    for (int y = 0; y < 32; y++) for (int x = 0; x < 48; x++)
                        image.setRGB(x, y, x < 24 ? 0x127e91 : 0xff9d34);
                    try (var stream = java.nio.file.Files.newOutputStream(file, java.nio.file.StandardOpenOption.CREATE_NEW)) {
                        sampleFiles.add(file.getFileName().toString());
                        require(javax.imageio.ImageIO.write(image, "png", stream), "PNG encoder unavailable");
                    }
                }
                mediaPage = new com.huhutalk.phone.pages.MainPage();
                PhoneOverlay.pushPage(mediaPage);
            }
            case 1 -> {
                mediaShot("desktop");
                PhoneOverlay.popPage();
                mediaPage = new com.huhutalk.phone.pages.GalleryPage();
                PhoneOverlay.pushPage(mediaPage);
            }
            case 2 -> {
                mediaShot("gallery");
                PhoneOverlay.popPage();
                mediaPage = new ChatPage(stableId, name, true);
                PhoneOverlay.pushPage(mediaPage);
            }
            case 3 -> {
                mediaShot("idle");
                toggle(GALLERY, "media gallery");
            }
            case 4 -> {
                mediaShot("photos");
                var chat = (ChatPage) mediaPage;
                int top = geometry(chat, "panelTop", 0);
                int side = geometry(chat, "galleryItemSize");
                int dx = com.huhutalk.api.phone.ui.PhoneText.px(12) + side
                        - com.huhutalk.api.phone.ui.PhoneText.px(2) - side / 8;
                int dy = top + com.huhutalk.api.phone.ui.PhoneText.px(6)
                        + com.huhutalk.api.phone.ui.PhoneText.px(2) + side / 8;
                require(sampleFiles.getLast().equals(read(chat, "galleryDisplayItems") instanceof java.util.List<?> items
                        ? items.getFirst() : null), "expected isolated photo first");
                require((boolean) SpaceVisualAcceptance.invoke(chat, "hitGalleryDot",
                        new Class<?>[]{double.class, double.class}, (double) dx, (double) dy)
                        && sampleFiles.getLast().equals(fieldValue(chat, "selectedImageKey")), "gallery dot missed");
                require(chat.mouseScrolled(24, top + side / 2, -1), "photo scroll rejected");
            }
            case 5 -> {
                mediaShot("photos-scroll");
                toggle(EMOTE, "media stickers");
            }
            case 6 -> {
                mediaShot("stickers");
                var chat = (ChatPage) mediaPage;
                require(chat.mouseScrolled(24, geometry(chat, "panelTop", 0) + 30, -1), "sticker scroll rejected");
            }
            case 7 -> {
                mediaShot("stickers-scroll");
                toggle(TOOLS, "media tools");
            }
            case 8 -> {
                mediaShot("tools");
                toggle(TOOLS, "media tools close");
            }
            case 9 -> {
                mediaShot("closed");
                closeMedia();
            }
        }
        PhoneOverlay.requestRedraw();
        mediaStage++;
        return false;
    }

    private void mediaShot(String key) throws Exception {
        require(PhoneOverlay.getCurrentPage() == mediaPage, "unexpected media page " + key);
        StyleProbe.shot("six-" + key);
        addEvidence(FLOATING, "style-six-" + key + ".png");
    }

    private void closeMedia() {
        if (mediaPage != null && PhoneOverlay.getCurrentPage() == mediaPage) PhoneOverlay.popPage();
        mediaPage = null;
        for (String file : sampleFiles) com.huhutalk.client.PhotoLibrary.deleteGallery(file);
        sampleFiles.clear();
        mediaStyle.restore(mc);
    }

    private void prepareMode() {
        HuhuTalkClientSettings.setUiAnimation(false);
        if (held) {
            if (PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
            mc.player.getInventory().setItem(slot, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            mc.player.setXRot(65);
            PhoneOverlay.armHolderAutoOpen();
        } else if (!PhoneOverlay.isFloatingScreen()) {
            if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
            PhoneOverlay.toggle();
        }
        prepared = true;
    }

    private void openChat() {
        page = new ChatPage(stableId, name, true);
        for (int row = 1; row <= FIXTURE_MESSAGE_COUNT; row++) {
            page.demoAddPlayerText("Panel fixture " + row + " / scroll anchor");
        }
        PhoneOverlay.pushPage(page);
        HuhuTalkClientSettings.setUiAnimation(true);
        put(id(), "display", display(mc));
        put(id(), "fixture", "isolated ChatPage, " + FIXTURE_MESSAGE_COUNT + " in-memory player messages");
    }

    private boolean correctMode() {
        return held ? PhoneOverlay.hasModelScreen() : PhoneOverlay.isFloatingScreen();
    }

    private void beginOffBottom() throws Exception {
        scroll(1);
        Sample frame = sample();
        require(frame.offset == 12 && frame.anchorVisible, "scroll did not establish the same visible anchor");
        offBottom = true;
        expectedAnchor = frame.screenAnchor();
        put(id(), "off-bottom-scroll", frame);
    }

    private void start(int icon, Sample frame) throws Exception {
        String label = label();
        startHeight = previousHeight = frame.height;
        toggle(icon == CLOSED ? activeIcon : icon, label);
        activeIcon = icon;
        targetHeight = geometry(page, "targetPanelHeight");
        put(id(), label + "-retarget", Map.of("elapsedNanos", System.nanoTime() - started,
                "lastDrawnHeight", startHeight, "startHeight", fieldValue(page, "panelStartHeight"),
                "targetHeight", targetHeight, "targetIcon", icon));
        require(targetHeight != startHeight && fieldValue(page, "panelTween") != null
                && fieldValue(page, "panelStartHeight").equals(startHeight)
                && fieldValue(page, "drawnPanelHeight").equals(startHeight), "retarget lost the last drawn height");
        middle = false;
        moving = true;
    }

    private void observe(Sample frame) throws Exception {
        String label = label();
        put(id(), label + "-latest", frame);
        require(frame.inputTop + frame.height == baseline.inputTop
                && frame.sendY + frame.height == baseline.sendY, "composer did not track panel height");
        require((offBottom
                ? frame.screenAnchor() == expectedAnchor && frame.offset > 0 && frame.offset < frame.maxOffset
                : frame.offset == 0 && frame.anchorBottom + frame.height == baseline.anchorBottom),
                "message lost its bottom or screen anchor");
        require(frame.height >= Math.min(previousHeight, targetHeight)
                && frame.height <= Math.max(previousHeight, targetHeight), "height moved outside transition");
        previousHeight = frame.height;
        boolean reverse = activeIcon == EMOTE && offBottom;
        if (frame.height != startHeight && frame.height != targetHeight && !middle
                && (!reverse || Math.abs(frame.height - startHeight) >= 6)) {
            if (offBottom || step == 0) require(frame.anchorVisible, "anchor was clipped at the sampled height");
            shot(label + "-middle", frame, id());
            middle = true;
            if (reverse) {
                step++;
                start(VOICE, frame);
                return;
            }
        }
        if (frame.height == targetHeight && fieldValue(page, "panelTween") == null) {
            require(middle && !reverse && frame.icon == activeIcon, "missing intermediate frame or reversal");
            shot(label + "-end", frame, id());
            step++;
            moving = false;
        }
    }

    private boolean verifyInput(Sample frame) throws Exception {
        if (inputStep == 5 && fieldValue(page, "panelTween") != null) return false;
        switch (inputStep++) {
            case 0 -> prepareInput();
            case 1 -> checkComposer(frame);
            case 2 -> checkTools(frame);
            case 3 -> {
                require(PhoneOverlay.getCurrentPage() == page && frame.height == 0 && frame.icon == CLOSED,
                        "return from file transfer did not close the panel");
                toggle(TOOLS, "reopen-tools-after-file-transfer");
            }
            case 4 -> checkClosingTools(frame);
            case 5 -> {
                require(frame.height == 0 && frame.icon == CLOSED, "hidden panel was still drawn");
                click(INPUT, "hidden-file-transfer", fileTool.x, fileTool.y);
                require(PhoneOverlay.getCurrentPage() == page, "hidden tool accepted click");
                closeInput();
                put(INPUT, "covered", "real input focus and file-transfer navigation; isolated voice and send clicks; "
                        + "call business covered by attachment-audio and attachment-video; no media or synthesis invoked");
                return true;
            }
            default -> throw new IllegalStateException("unexpected input step");
        }
        return false;
    }

    private record ToolPoint(int x, int y) {}

    private ToolPoint fileTool;
    private int visibleToolsHeight;

    private void prepareInput() throws Exception {
        put(INPUT, "anchor", "Panel fixture " + (anchorRow + 1) + " / scroll anchor");
        put(INPUT, "bottomAndOffBottomEvidence", FLOATING + ".json");
        scroll(10000);
        Sample max = sample();
        put(INPUT, "upperClamp", max);
        require(max.maxOffset > 0 && max.offset == max.maxOffset, "upper scroll clamp missed");
        scroll(-10000);
        Sample min = sample();
        put(INPUT, "lowerClamp", min);
        require(min.offset == 0 && min.anchorBottom == baseline.anchorBottom, "lower scroll clamp missed");

        HuhuTalkClientSettings.setUiAnimation(false);
        for (int icon : new int[]{VOICE, EMOTE, GALLERY, TOOLS}) {
            toggle(icon, "instant-open-" + icon);
            require(geometry(page, "targetPanelHeight") > 0
                    && fieldValue(page, "drawnPanelHeight").equals(geometry(page, "targetPanelHeight"))
                    && fieldValue(page, "panelTween") == null, "animation-off open was asynchronous");
            toggle(icon, "instant-close-" + icon);
            require(fieldValue(page, "drawnPanelHeight").equals(0)
                    && fieldValue(page, "panelTween") == null, "animation-off close was asynchronous");
        }

        toggle(VOICE, "safe-voice-open");
    }

    private void checkComposer(Sample frame) throws Exception {
        require(frame.icon == VOICE && frame.height > 0, "voice control was not drawn");
        shot("raised-composer", frame, INPUT);
        click(INPUT, "isolated-voice-control", PhoneOverlay.getPhoneWidth() / 2, geometry(page, "voiceBtnCy"));
        require(Boolean.FALSE.equals(fieldValue(page, "voiceActive")), "isolated voice activated");
        require(page.beginPrimaryHold(PhoneOverlay.getPhoneWidth() / 2, geometry(page, "voiceBtnCy"))
                && page.primaryHoldTracksRelease(), "side button did not capture the voice control on press");
        require(page.updatePrimaryHold(0, 0, true), "moving off the control interrupted the voice hold");
        page.endPrimaryHold(false, true);
        require(!page.primaryHoldTracksRelease(), "side button release left the voice control captured");
        put(INPUT, "sideButtonVoiceHold", true);
        int inputX = (at("inputLeft") + at("inputRight")) / 2;
        int inputY = (at("inputTop") + at("inputBottom")) / 2;
        click(INPUT, "raised-input", inputX, inputY);
        require(Boolean.TRUE.equals(fieldValue(page, "inputActive")) && mc.screen != null, "raised input missed");
        mc.screen.onClose();
        require(Boolean.FALSE.equals(fieldValue(page, "inputActive")), "input did not close");
        page.onInputChanged("isolated send");
        click(INPUT, "raised-isolated-send", at("sendX") + geometry(page, "sendW") / 2,
                at("sendY") + geometry(page, "sendH") / 2);
        require(fieldValue(page, "currentInput").equals("isolated send") && messages().size() == FIXTURE_MESSAGE_COUNT,
                "isolated send changed the fixture");
        page.onInputChanged("");

        toggle(TOOLS, "instant-visible-tools");
    }

    private void checkTools(Sample frame) throws Exception {
        require(frame.icon == TOOLS && frame.height > 0, "tool grid was not drawn");
        shot("visible-tools", frame, INPUT);
        visibleToolsHeight = frame.height;
        fileTool = fileToolPoint();
        click(INPUT, "visible-file-transfer", fileTool.x, fileTool.y);
        require(PhoneOverlay.getCurrentPage() instanceof FileTransferPage, "visible file-transfer tool missed");
        PhoneOverlay.popPage();
    }

    private ToolPoint fileToolPoint() throws Exception {
        Object layout = read(page, "extraToolLayout");
        int tile = ((Number) fieldValue(layout, "tileS")).intValue();
        int x = geometry(layout, "gridX", 0) + tile / 2;
        int y = geometry(layout, "gridY", 0, at("panelTop")) + tile / 2;
        require(y < at("extBarTop") && y >= at("panelTop"), "first tool outside panel");
        return new ToolPoint(x, y);
    }

    private void checkClosingTools(Sample frame) throws Exception {
        require(frame.icon == TOOLS && frame.height == visibleToolsHeight && fileTool.equals(fileToolPoint()),
                "reopened tool grid did not match the visible file-transfer tool");
        shot("reopened-tools", frame, INPUT);
        HuhuTalkClientSettings.setUiAnimation(true);
        toggle(TOOLS, "close-with-old-tool-still-drawn");
        require(fieldValue(page, "drawnPanelIcon").equals(TOOLS)
                && fieldValue(page, "extPanelIcon").equals(CLOSED)
                && fieldValue(page, "panelTween") != null, "old tool was already removed");
        click(INPUT, "old-file-transfer", fileTool.x, fileTool.y);
        require(PhoneOverlay.getCurrentPage() == page && mc.screen == null, "old tool accepted click");
    }

    private void closeInput() {
        if (mc.screen instanceof com.huhutalk.phone.PhoneInputScreen) mc.screen.onClose();
    }

    private java.util.List<?> messages() throws Exception {
        return (java.util.List<?>) fieldValue(page, "messages");
    }

    private void chooseAnchor() throws Exception {
        var rows = messages();
        int[] groups = (int[]) read(page, "computeGroupStart");
        int depth = (at("historyBottom") - geometry(page, "navH")) / 2;
        anchorDistance = 0;
        anchorRow = rows.size() - 1;
        Object message = rows.get(anchorRow);
        var height = ChatPage.class.getDeclaredMethod("bubbleHeight", net.minecraft.client.gui.Font.class,
                message.getClass(), int.class, boolean.class);
        height.setAccessible(true);
        while (anchorRow > 0 && anchorDistance < depth) {
            anchorDistance += (Integer) height.invoke(page, mc.font, rows.get(anchorRow),
                    PhoneOverlay.getPhoneWidth(), groups[anchorRow] == anchorRow) + 4;
            anchorRow--;
        }
        anchor = rows.get(anchorRow);
        put(id(), "anchorRow", anchorRow + 1);
    }

    private Sample sample() throws Exception {
        require(correctMode() && PhoneOverlay.getCurrentPage() == page, "active phone or page changed");
        var rows = messages();
        require(rows.size() == FIXTURE_MESSAGE_COUNT, "fixture message count changed");
        require(anchor == rows.get(anchorRow), "fixture anchor message changed");
        int top = geometry(page, "navH");
        int bottom = at("historyBottom");
        int offset = ((Number) fieldValue(page, "scrollOffset")).intValue();
        int anchorBottom = bottom - 4 + offset - anchorDistance;
        var bounds = ChatPage.class.getDeclaredMethod("bubbleBounds", net.minecraft.client.gui.Font.class,
                int.class, int.class, int.class, anchor.getClass());
        bounds.setAccessible(true);
        Object box = bounds.invoke(page, mc.font, 0, PhoneOverlay.getPhoneWidth(), anchorBottom, anchor);
        int anchorTop = geometry(box, "top");
        return new Sample(System.nanoTime() - started, PhoneOverlay.getPhoneWidth(), PhoneOverlay.getPhoneHeight(),
                PhoneOverlay.getStatusBarHeight(), staticInt(PhoneOverlay.class, "renderedPhoneY"),
                ((Number) fieldValue(page, "drawnPanelHeight")).intValue(),
                ((Number) fieldValue(page, "drawnPanelIcon")).intValue(),
                at("inputTop"), at("sendY"), top, bottom, offset,
                Math.max(0, geometry(page, "totalBubbleHeight") - Math.max(0, bottom - top)),
                anchorTop, anchorBottom, anchorTop < bottom && anchorBottom > top);
    }

    private record Sample(long elapsedNanos, int width, int heightOfPhone, int statusHeight, int renderedY,
                          int height, int icon, int inputTop, int sendY, int viewTop, int viewBottom,
                          int offset, int maxOffset, int anchorTop, int anchorBottom, boolean anchorVisible) {
        int screenAnchor() { return renderedY + statusHeight + anchorBottom; }
    }

    private void shot(String label, Sample sample, String scenario) {
        String file = scenario + "-" + label;
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("sample", sample);
        require(captureAnimationShot(file, scenario, null, () -> receipt.put("screenshot", file + ".png"),
                        FLOATING.equals(scenario) ? failure -> markAnimationShotFailure(INPUT, file + ".png", failure)
                                : null),
                "screenshot readback or enqueue failed: " + file);
        put(scenario, label, receipt);
    }

    private void scroll(int delta) throws Exception {
        int x = PhoneOverlay.getPhoneX() + PhoneOverlay.getPhoneWidth() / 2;
        int y = staticInt(PhoneOverlay.class, "renderedPhoneY") + PhoneOverlay.getStatusBarHeight()
                + (geometry(page, "navH") + at("historyBottom")) / 2;
        PhoneOverlay.handleMouseScroll(x, y, delta);
        put(id(), "scroll-" + delta, Map.of("x", x, "y", y, "delta", delta));
    }

    private void toggle(int icon, String label) {
        require(icon >= 0, "no panel toggle selected");
        int slotWidth = PhoneOverlay.getPhoneWidth() / 5;
        click(id(), label, (icon + 0.5) * slotWidth, PhoneOverlay.getPhoneHeight() - 3);
    }

    private void click(String scenario, String label, double x, double y) {
        recordClick(scenario, label, x, y);
        clickContent(x, y);
    }

    private int at(String method) throws Exception { return geometry(page, method, 0); }

    private static int geometry(Object receiver, String name, Integer... args) throws Exception {
        return ((Number) read(receiver, name, args)).intValue();
    }

    private static Object read(Object receiver, String name, Integer... args) throws Exception {
        Class<?>[] types = new Class<?>[args.length];
        java.util.Arrays.fill(types, int.class);
        var method = receiver.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(receiver, (Object[]) args);
    }

    private String id() { return held ? HELD : FLOATING; }
    private String label() { return "step-" + step; }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }

    private void fail(String reason) {
        Map<String, Object> context = new LinkedHashMap<>(display(mc));
        context.put("elapsedNanos", System.nanoTime() - started);
        context.put("step", step);
        context.put("targetIcon", activeIcon);
        context.put("previousHeight", previousHeight);
        context.put("phoneWidth", PhoneOverlay.getPhoneWidth());
        context.put("phoneHeight", PhoneOverlay.getPhoneHeight());
        put(id(), "failureContext", context);
        mark(id(), false, reason);
        finished = true;
    }

    void finish() {
        if (!finished) fail("interrupted");
        mark(INPUT, anchorPassed, anchorPassed ? "floating bottom, off-bottom and real input checks"
                : "floating anchor or input sequence incomplete");
        try {
            HuhuTalkClientSettings.setUiAnimation(false);
            closeMedia();
            closeInput();
            if (PhoneOverlay.getCurrentPage() == page && page != null) PhoneOverlay.popPage();
            if (mc.player != null) {
                mc.player.getInventory().setItem(slot, stack.copy());
                mc.player.setXRot(pitch);
            }
            if (PhoneOverlay.getRenderMode() != originalMode) {
                if (PhoneOverlay.isModelScreen() || PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
                if (originalMode == PhoneOverlay.RenderMode.FLOATING) PhoneOverlay.toggle();
                if (originalMode == PhoneOverlay.RenderMode.MODEL && mc.player != null) {
                    PhoneOverlay.armHolderAutoOpen();
                    PhoneOverlay.onHolderTick();
                }
            }
        } finally {
            HuhuTalkClientSettings.setUiAnimation(animation);
        }
    }
}
