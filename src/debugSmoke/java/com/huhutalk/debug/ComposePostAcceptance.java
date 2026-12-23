package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.SpaceLikersPayloads.Result;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.pages.FeedPage;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;
import static com.huhutalk.debug.MaidSpacePrivacyAcceptanceDriver.invoke;
import static com.huhutalk.debug.MaidSpacePrivacyAcceptanceDriver.number;

final class ComposePostAcceptance {
    static final String FLOATING = "compose-post-floating";
    static final String HELD = "compose-post-held";
    static final String PUBLISH = "compose-post-publish";

    private enum Step {
        PREPARE, CLASSIC_OPEN, CLASSIC_CANCEL, OPEN, EDIT, OPEN_GALLERY, SELECT, DESELECT, RESELECT, BACK, REMOVE,
        ADD_AGAIN, SELECT_AGAIN, RETURN, ORDER_SWAP, ORDER_RESTORE, ORDER_REMOVE, REMINDERS, REMINDER_BACK, PERMISSION, OVERFLOW_RESIZE, OVERFLOW_GALLERY, OVERFLOW_SCROLL,
        LEAVE, RECEIPT, CONFIRM_SHOT, DETAIL, DETAIL_SHOT, COMPLETE
    }

    private record Box(int x, int y, int width, int height) {
        double centerX() { return x + width / 2.0; }
        double centerY() { return y + height / 2.0; }
        int bottom() { return y + height; }
    }

    private final long deadline = System.nanoTime() + 30_000_000_000L;
    private final String token = UUID.randomUUID().toString();
    private final Path image = PhotoLibrary.photoDir().resolve("compose-fixture-" + token + ".png");
    private final SpaceVisualAcceptance visual = new SpaceVisualAcceptance();
    private final Path secondImage = image.resolveSibling("compose-second-" + token + ".png");
    private final List<Path> overflowImages = new ArrayList<>();
    private final boolean originalAnimation = HuhuTalkClientSettings.isUiAnimationEnabled();
    private final String originalAspect = HuhuTalkClientSettings.getPhoneAspect();
    private final float originalSize = HuhuTalkClientSettings.getPhoneSize();
    private final int slot;
    private final ItemStack originalStack;
    private final float originalPitch;
    private final PhoneOverlay.RenderMode originalMode = PhoneOverlay.getRenderMode();
    private Step step = Step.PREPARE;
    private boolean held;
    private String pendingShot;
    private String pendingScenario;
    private int galleryReturnOffset;
    private boolean imageCreated;
    private boolean secondImageCreated;
    private boolean finished;
    private Object editor;
    private String selectedHash;
    private UUID publishedId;
    private final UUID absentPostId = UUID.randomUUID();
    private long likersDeadline;
    private CompletableFuture<Result> ownLikers;
    private CompletableFuture<Result> absentLikers;
    private boolean pendingReminderReturn;

    ComposePostAcceptance(Minecraft mc) {
        slot = mc.player.getInventory().selected;
        originalStack = mc.player.getInventory().getItem(slot).copy();
        originalPitch = mc.player.getXRot();
        put(PUBLISH, "failureRetry", Map.of("status", "unverified", "reason",
                "The fixed fixture has no isolated publication rejection hook. Its call rejection targets dialing."));
        put(PUBLISH, "multiImageVariants", Map.of("status", "unverified", "reason",
                "Multiple images provide overflow; other combinations and multi-image publication are not exercised."));
        put(PUBLISH, "physicalRecording", Map.of("status", "unverified"));
    }

    boolean tick(Minecraft mc) {
        try {
            if (step == Step.COMPLETE) {
                boolean checked = verifyLikers(mc);
                if (checked) mark(PUBLISH, true, "private post receipt, detail and liker authorization verified");
                return checked;
            }
            require(System.nanoTime() < deadline, "timed out at " + step);
            if (pendingShot != null) {
                if (!isShotDone()) return false;
                require(hasScenarioEvidence(pendingScenario, pendingShot + ".png"), "missing screenshot " + pendingShot);
                SpaceVisualAcceptance.shot(pendingShot, pendingScenario);
                pendingShot = null;
            }
            if (uiSettled()) advance(mc);
            return false;
        } catch (Exception failure) {
            mark(step.ordinal() >= Step.RECEIPT.ordinal() ? PUBLISH : id(), false, step + ": " + failure);
            return true;
        }
    }

    private void advance(Minecraft mc) throws Exception {
        switch (step) {
            case PREPARE -> {
                require(mc.getSingleplayerServer() != null, "requires the fixture integrated server");
                HuhuTalkClientSettings.setUiAnimation(false);
                if (!imageCreated) {
                    Files.createDirectories(image.getParent());
                    Files.createFile(image);
                    imageCreated = true;
                    var png = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
                    for (int y = 0; y < png.getHeight(); y++) {
                        for (int x = 0; x < png.getWidth(); x++) png.setRGB(x, y, x < 16 ? 0x305480 : 0xd48a42);
                    }
                    require(ImageIO.write(png, "png", image.toFile()), "PNG encoder unavailable");
                }
                if (held) {
                    if (PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
                    mc.player.getInventory().setItem(slot, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                    mc.player.setXRot(65);
                    PhoneOverlay.armHolderAutoOpen();
                    PhoneOverlay.onHolderTick();
                } else {
                    HuhuTalkClientSettings.setPhoneAspect("20:9");
                    HuhuTalkClientSettings.setPhoneSize(0.5F);
                    if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
                    if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                }
                if (!modeReady()) return;
                while (PhoneOverlay.isInSubPage()) PhoneOverlay.popPage();
                if (!PhoneOverlay.isInChatApp()) PhoneOverlay.openChatApp();
                PhoneOverlay.switchTab(PhoneOverlay.Tab.FEED);
                visual.begin(mc);
                HuhuTalkClientSettings.setModernChat(false);
                PhoneOverlay.requestRedraw();
                step = Step.CLASSIC_OPEN;
            }
            case CLASSIC_OPEN -> {
                openComposer(false);
                shot("classic-editor");
                step = Step.CLASSIC_CANCEL;
            }
            case CLASSIC_CANCEL -> {
                top(false, "cancel classic draft");
                require(PhoneOverlay.getCurrentPage() instanceof FeedPage, "classic cancel did not return to feed");
                HuhuTalkClientSettings.setModernChat(true);
                PhoneOverlay.requestRedraw();
                step = Step.OPEN;
            }
            case OPEN -> {
                openComposer(true);
                step = Step.EDIT;
            }
            case EDIT -> {
                require(modeReady() && fieldValue(editor, "visibility") == PlayerVisibility.PUBLIC
                        && body().value().isEmpty(), "unexpected new draft state");
                Object layout = layout();
                Box card = box(invoke(layout, "card"));
                Box body = box(invoke(layout, "body"));
                Box add = box(invoke(layout, "addImage"));
                Box visibility = box(invoke(layout, "visibility"));
                Box record = box(invoke(layout, "record"));
                require(add.width() == add.height() && add.width() > 0
                        && card.y() <= body.y() && body.bottom() <= add.y()
                        && add.bottom() <= record.y() && record.bottom() <= card.bottom()
                        && card.bottom() < visibility.y(), "editor geometry does not match the card and permission layout");
                require(invoke(layout, "play") == null && "IDLE".equals(fieldValue(editor, "capture").toString())
                        && Boolean.FALSE.equals(invoke(editor, "canPublish")), "empty draft voice or publish state differs");
                put(id(), "display", display(mc));
                put(id(), "phone", Map.of("width", PhoneOverlay.getPhoneWidth(),
                        "height", PhoneOverlay.getPhoneHeight(), "renderMode", PhoneOverlay.getRenderMode(),
                        "aspectSetting", HuhuTalkClientSettings.getPhoneAspect(),
                        "sizeSetting", HuhuTalkClientSettings.getPhoneSize()));
                put(id(), "initialGeometry", Map.of("topBar", new Box(0, PhoneOverlay.getStatusBarHeight(),
                                PhoneOverlay.getPhoneWidth(), number(editor, "contentTop")),
                        "card", card, "body", body, "addImage", add, "record", record, "visibility", visibility,
                        "viewportHeight", number(editor, "contentViewHeight"), "scrollOffset", number(editor, "scrollOffset")));
                shot("editor");
                step = Step.OPEN_GALLERY;
            }
            case OPEN_GALLERY -> {
                clickBox(part("body"), "focus body");
                require(mc.screen instanceof PhoneTextCaptureScreen, "text capture did not open");
                var input = mc.screen;
                for (char ch : draftText().toCharArray()) require(input.charTyped(ch, 0), "text input rejected");
                require(input.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null
                        && body().value().equals(draftText()), "body did not commit");
                Box add = part("addImage");
                galleryReturnOffset = reveal(editor, add.centerX(), add.centerY(), "open gallery");
                click(add.centerX(), topOf(editor) + add.centerY() - galleryReturnOffset, "open gallery");
                step = Step.SELECT;
            }
            case SELECT -> {
                pickImage();
                checkSelected();
                shot("selected");
                step = Step.DESELECT;
            }
            case DESELECT -> {
                pickImage();
                require(photos().isEmpty(), "click on selected tile did not deselect");
                step = Step.RESELECT;
            }
            case RESELECT -> {
                pickImage();
                checkSelected();
                if (!Files.exists(secondImage)) {
                    Files.createFile(secondImage);
                    secondImageCreated = true;
                    var png = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
                    for (int y = 0; y < 32; y++) {
                        for (int x = 0; x < 32; x++) png.setRGB(x, y, y < 16 ? 0x278b65 : 0x94255f);
                    }
                    require(ImageIO.write(png, "png", secondImage.toFile()), "PNG encoder unavailable");
                }
                step = Step.BACK;
            }
            case BACK -> {
                top(false, "return from gallery");
                require(PhoneOverlay.getCurrentPage() == editor && fieldValue(editor, "gallery") == null,
                        "gallery back did not restore editor");
                require(number(editor, "scrollOffset") == galleryReturnOffset, "gallery back changed editor offset");
                checkSelected();
                put(id(), "media", box(partList("photos").getFirst()));
                shot("media");
                step = Step.REMOVE;
            }
            case REMOVE -> {
                clickBox(box(partList("removePhotos").getFirst()), "remove draft thumbnail");
                require(photos().isEmpty(), "thumbnail removal left a selected photo");
                step = held ? Step.ADD_AGAIN : Step.PERMISSION;
            }
            case ADD_AGAIN -> {
                clickBox(part("addImage"), "open gallery again");
                step = Step.SELECT_AGAIN;
            }
            case SELECT_AGAIN -> {
                pickImage();
                checkSelected();
                step = Step.RETURN;
            }
            case RETURN -> {
                top(false, "return with publish image");
                checkSelected();
                step = Step.ORDER_SWAP;
            }
            case ORDER_SWAP -> {
                clickBox(part("addImage"), "open gallery for second image");
                pickImage(secondImage);
                top(false, "return with two images");
                checkOrder(image, secondImage);
                order(1, -1);
                checkOrder(secondImage, image);
                shot("order-swapped");
                step = Step.ORDER_RESTORE;
            }
            case ORDER_RESTORE -> {
                order(0, 1);
                checkOrder(image, secondImage);
                shot("order-restored");
                step = Step.ORDER_REMOVE;
            }
            case ORDER_REMOVE -> {
                clickBox(box(partList("removePhotos").get(1)), "remove second photo");
                checkSelected();
                step = Step.REMINDERS;
            }
            case REMINDERS -> {
                clickBox(part("reminders"), "open reminder picker");
                require(Boolean.TRUE.equals(fieldValue(editor, "choosingReminders")), "reminder picker did not open");
                step = Step.REMINDER_BACK;
            }
            case REMINDER_BACK -> {
                if (Boolean.TRUE.equals(fieldValue(editor, "loadingReminders"))) return;
                require("".equals(fieldValue(editor, "reminderError")), "reminder picker failed to load");
                if (pendingReminderReturn) {
                    top(false, "return without choosing reminders");
                    require(Boolean.FALSE.equals(fieldValue(editor, "choosingReminders")), "reminder picker stayed open");
                    checkSelected();
                    step = Step.PERMISSION;
                } else {
                    pendingReminderReturn = true;
                    shot("reminders");
                }
            }
            case PERMISSION -> {
                checkPermission("permission", PlayerVisibility.PUBLIC, PlayerVisibility.PRIVATE, false);
                shot("permission");
                step = held ? Step.LEAVE : Step.OVERFLOW_RESIZE;
            }
            case OVERFLOW_RESIZE -> {
                HuhuTalkClientSettings.setPhoneAspect("4:3");
                step = Step.OVERFLOW_GALLERY;
            }
            case OVERFLOW_GALLERY -> {
                for (int i = 0; i < SpaceModels.MAX_POST_IMAGES; i++) {
                    Path extra = image.resolveSibling("compose-overflow-" + token + "-" + i + ".png");
                    Files.copy(image, extra);
                    overflowImages.add(extra);
                }
                clickBox(part("addImage"), "open gallery for overflow");
                for (Path extra : overflowImages) pickImage(extra);
                top(false, "return with overflow images");
                require(photos().size() == SpaceModels.MAX_POST_IMAGES, "overflow photos did not attach");
                step = Step.OVERFLOW_SCROLL;
            }
            case OVERFLOW_SCROLL -> {
                checkPermission("overflowPermission", PlayerVisibility.PRIVATE, PlayerVisibility.PUBLIC, true);
                shot("overflow-permission");
                step = Step.LEAVE;
            }
            case LEAVE -> {
                if (held) {
                    checkSelected();
                    mark(HELD, true, "model screen editor, gallery selection, removal and private draft");
                    require(mc.getSingleplayerServer() != null, "publication requires the fixture integrated server");
                    step = Step.RECEIPT;
                    top(true, "publish private fixture post");
                    require(Boolean.TRUE.equals(fieldValue(editor, "publishing"))
                            && Boolean.FALSE.equals(invoke(editor, "canPublish")), "submission did not enter busy state");
                    put(PUBLISH, "voiceControls", "During publication, the editor render disables record and the content handler rejects input. Recorder was not started.");
                } else {
                    top(false, "cancel draft to feed");
                    require(PhoneOverlay.getCurrentPage() instanceof FeedPage, "cancel did not return to feed");
                    mark(FLOATING, true, "editor layout, gallery selection, removal, scroll and cancel");
                    held = true;
                    step = Step.PREPARE;
                }
            }
            case RECEIPT -> {
                if (PhoneOverlay.getCurrentPage() == editor) {
                    require(Boolean.TRUE.equals(fieldValue(editor, "publishing")),
                            "publish returned to draft: " + fieldValue(editor, "status"));
                    return;
                }
                require(PhoneOverlay.getCurrentPage() instanceof FeedPage, "publication did not return to feed");
                var posts = List.class.cast(fieldValue(PhoneOverlay.getCurrentPage(), "posts"));
                for (Object item : posts) {
                    var post = PostView.class.cast(item).post();
                    if (!post.text().equals(draftText())) continue;
                    require(post.author().id().equals(mc.player.getUUID().toString())
                            && post.playerVisibility() == PlayerVisibility.PRIVATE && post.images().size() == 1
                            && post.images().getFirst().sha256().equals(selectedHash), "published post payload differs from draft");
                    if (DemoHostAcceptance.loadedFeedImages(PhoneOverlay.getCurrentPage()).stream()
                            .noneMatch(key -> post.id().equals(key.postId()) && selectedHash.equals(key.hash()))) return;
                    publishedId = post.id();
                    put(PUBLISH, "post", post);
                    shot(PUBLISH, PUBLISH);
                    step = Step.CONFIRM_SHOT;
                    return;
                }
            }
            case CONFIRM_SHOT -> {
                Object feed = PhoneOverlay.getCurrentPage();
                if (SpaceVisualAcceptance.discuss(feed, publishedId) == null) return;
                step = Step.DETAIL;
            }
            case DETAIL -> {
                Object detail = PhoneOverlay.getCurrentPage();
                require(publishedId.equals(fieldValue(detail, "postId")), "wrong published detail");
                if (!(fieldValue(detail, "post") instanceof PostView view)) return;
                require(publishedId.equals(view.post().id())
                        && view.post().author().id().equals(mc.player.getUUID().toString())
                        && view.post().images().size() == 1
                        && selectedHash.equals(view.post().images().getFirst().sha256()), "detail payload differs");
                var textures = Map.class.cast(fieldValue(fieldValue(detail, "cards"), "textures"));
                boolean photoReady = false;
                for (Object key : textures.keySet()) {
                    if (publishedId.equals(invoke(key, "postId")) && selectedHash.equals(invoke(key, "hash"))) {
                        photoReady = true;
                        break;
                    }
                }
                if (!photoReady) return;
                shot("compose-post-detail", PUBLISH);
                step = Step.DETAIL_SHOT;
            }
            case DETAIL_SHOT -> {
                step = Step.COMPLETE;
            }
            case COMPLETE -> { }
        }
    }

    private boolean verifyLikers(Minecraft mc) {
        require(mc.getSingleplayerServer() != null && mc.getConnection() != null
                && mc.getConnection().getConnection().isMemoryConnection(), "liker checks require the integrated connection");
        if (ownLikers == null) {
            likersDeadline = System.nanoTime() + 5_000_000_000L;
            ownLikers = SpaceClient.likers(publishedId, 0);
            absentLikers = SpaceClient.likers(absentPostId, 0);
            return false;
        }
        require(System.nanoTime() < likersDeadline, "liker authorization timed out");
        if (!ownLikers.isDone() || !absentLikers.isDone()) return false;
        var own = ownLikers.join();
        var absent = absentLikers.join();
        require(own.allowed() && publishedId.equals(own.postId()) && own.cursor() == 0
                && own.nextCursor() == 0 && own.entries().isEmpty(), "private owner did not receive an authorized empty list");
        require(!absent.allowed() && absentPostId.equals(absent.postId()) && absent.cursor() == 0
                && absent.nextCursor() == 0 && absent.entries().isEmpty(), "absent post did not receive an empty denial");
        put(PUBLISH, "likerAuthorization", Map.of("privateOwner", own, "absentPost", absent));
        return true;
    }

    private void openComposer(boolean modern) throws Exception {
        require(modeReady() && PhoneOverlay.getCurrentPage() instanceof FeedPage, "feed or render mode missing");
        Object feed = PhoneOverlay.getCurrentPage();
        int pad = number(feed, "pad");
        int width = PhoneOverlay.getPhoneWidth();
        if (modern) {
            int button = Integer.class.cast(SpaceVisualAcceptance.invoke(feed, "composeWidth", new Class<?>[]{int.class}, width));
            click(width - pad - button / 2.0,
                    PhoneOverlay.getStatusBarHeight() + number(feed, "contentTop") / 2.0, "open modern composer");
        } else {
            int half = (width - 3 * pad) / 2;
            clickAt(feed, 2 * pad + 1.5 * half,
                    number(feed, "composeTop") + number(feed, "controlHeight") / 2.0, "open classic composer");
        }
        editor = PhoneOverlay.getCurrentPage();
        require(editor.getClass().getSimpleName().equals("ComposePostPage"), "feed did not open composer");
    }

    private void order(int index, int direction) throws Exception {
        Object tile = partList("photos").get(index);
        clickBox(box(SpaceVisualAcceptance.invoke(editor, "photoOrderButton",
                new Class<?>[]{tile.getClass(), int.class}, tile, direction)), "move draft photo");
    }

    private void checkOrder(Path first, Path second) throws Exception {
        var selected = photos();
        require(selected.size() == 2
                && first.getFileName().toString().equals(invoke(selected.get(0), "albumKey"))
                && second.getFileName().toString().equals(invoke(selected.get(1), "albumKey")),
                "photo order differs from draft");
    }

    private void pickImage() throws Exception {
        pickImage(image);
    }

    private void pickImage(Path photo) throws Exception {
        var gallery = List.class.cast(fieldValue(editor, "gallery"));
        int index = gallery.indexOf(photo.getFileName().toString());
        require(index >= 0, "generated image missing from gallery");
        int pad = number(editor, "pad");
        int tile = number(editor, "tile");
        int stride = pad + tile;
        clickAt(editor, pad + index % 3 * stride + tile / 2.0,
                pad + index / 3 * stride + tile / 2.0, "toggle generated image");
    }

    private void checkPermission(String evidence, PlayerVisibility initial, PlayerVisibility target,
                                 boolean requireOverflow) throws Exception {
        Object tile = invoke(layout(), "visibility");
        Box row = box(SpaceVisualAcceptance.invoke(editor, "visibilityToggle", new Class<?>[]{tile.getClass()}, tile));
        int before = number(editor, "scrollOffset");
        int view = number(editor, "contentViewHeight");
        Box beforeRect = new Box(row.x(), row.y() - before, row.width(), row.height());
        require(fieldValue(editor, "visibility") == initial, "unexpected initial permission");
        boolean visible = beforeRect.centerY() >= 0 && beforeRect.centerY() < view
                && beforeRect.centerX() >= 0 && beforeRect.centerX() < PhoneOverlay.getPhoneWidth();
        put(id(), evidence + "Before", Map.of("value", initial, "offset", before, "rect", beforeRect,
                "viewportHeight", view, "viewportWidth", PhoneOverlay.getPhoneWidth(), "clickable", visible));
        if (requireOverflow) require(beforeRect.centerY() >= view, "overflow permission already reachable");
        clickBox(row, "switch permission to " + target);
        int after = number(editor, "scrollOffset");
        Box afterRect = new Box(row.x(), row.y() - after, row.width(), row.height());
        require(visible ? after == before : after != before, "permission scroll did not match target geometry");
        if (requireOverflow) require(after > before, "wheel did not scroll down to overflow permission");
        require(fieldValue(editor, "visibility") == target && body().value().equals(draftText()),
                "permission or draft text incorrect after click");
        put(id(), evidence, Map.of("value", target, "offset", after, "rect", afterRect,
                "wheelScrolled", after != before, "draftPreserved", true));
    }

    private void checkSelected() throws Exception {
        require(photos().size() == 1, "expected one selected photo");
        Object photo = photos().getFirst();
        require(image.getFileName().toString().equals(invoke(photo, "albumKey"))
                && invoke(photo, "texture") != null, "selected photo or texture differs");
        selectedHash = VoiceUploadProtocol.sha256Hex(byte[].class.cast(invoke(photo, "bytes")));
        put(id(), "selectedImage", Map.of("name", image.getFileName().toString(), "sha256", selectedHash));
    }

    private void clickAt(Object page, double x, double logicalY, String action) throws Exception {
        int offset = reveal(page, x, logicalY, action);
        click(x, topOf(page) + logicalY - offset, action);
    }

    private int reveal(Object page, double x, double logicalY, String action) throws Exception {
        int view = number(page, "contentViewHeight");
        int top = topOf(page);
        double y = logicalY - number(page, "scrollOffset");
        if (y < 0 || y >= view) {
            double speed = Number.class.cast(invoke(page, "scrollSpeed")).doubleValue();
            var scroll = PhoneOverlay.class.getDeclaredMethod("handlePhoneLocalScroll",
                    double.class, double.class, double.class);
            scroll.setAccessible(true);
            require(Boolean.TRUE.equals(scroll.invoke(null, x, top + view / 2.0, (view / 2.0 - y) / speed)),
                    "phone rejected scroll for " + action);
            y = logicalY - number(page, "scrollOffset");
        }
        require(y >= 0 && y < view, "target outside viewport: " + action);
        return number(page, "scrollOffset");
    }

    private void clickBox(Box box, String action) throws Exception {
        clickAt(editor, box.centerX(), box.centerY(), action);
    }

    private void top(boolean right, String action) throws Exception {
        click(PhoneOverlay.getPhoneWidth() * (right ? .85 : .15),
                PhoneOverlay.getStatusBarHeight() + number(editor, "contentTop") / 2.0, action);
    }

    private void click(double x, double y, String action) {
        int top = PhoneOverlay.getStatusBarHeight();
        recordClick(id(), action, x, y - top);
        clickPhoneLocal(x, y);
    }

    private void shot(String name) {
        shot(id() + "-" + name, id());
    }

    private void shot(String name, String scenario) {
        pendingShot = name;
        pendingScenario = scenario;
        requestShot(name, scenario);
    }

    private Object layout() throws Exception { return invoke(editor, "editorLayout"); }
    private Box part(String name) throws Exception { return box(invoke(layout(), name)); }
    private List<?> partList(String name) throws Exception { return List.class.cast(invoke(layout(), name)); }
    private List<?> photos() throws Exception { return List.class.cast(fieldValue(editor, "photos")); }
    private PhoneTextArea body() throws Exception { return PhoneTextArea.class.cast(fieldValue(editor, "body")); }
    private boolean modeReady() { return held ? PhoneOverlay.isModelScreen() : PhoneOverlay.isFloatingScreen(); }
    private String id() { return held ? HELD : FLOATING; }
    private String draftText() { return "湖边散步，拍下了晚霞。 " + (held ? "手持 " : "浮窗 ") + token.substring(0, 13); }

    private static int topOf(Object page) throws ReflectiveOperationException {
        return PhoneOverlay.getStatusBarHeight() + number(page, "contentTop");
    }

    private static Box box(Object tile) throws ReflectiveOperationException {
        return new Box(number(tile, "x"), number(tile, "y"), number(tile, "width"), number(tile, "height"));
    }

    void finish(Minecraft mc) {
        if (finished) return;
        finished = true;
        if (ownLikers != null) ownLikers.cancel(false);
        if (absentLikers != null) absentLikers.cancel(false);
        if (editor != null && PhoneOverlay.getCurrentPage() == editor) PhoneOverlay.popPage();
        if (publishedId != null && PhoneOverlay.getCurrentPage() != null && PhoneOverlay.getCurrentPage().getClass().getSimpleName().equals("SpacePostPage"))
            PhoneOverlay.popPage();
        HuhuTalkClientSettings.setPhoneAspect(originalAspect);
        HuhuTalkClientSettings.setPhoneSize(originalSize);
        if (mc.player != null) {
            mc.player.getInventory().setItem(slot, originalStack);
            mc.player.setXRot(originalPitch);
        }
        if (PhoneOverlay.getRenderMode() != originalMode) {
            if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
            if (PhoneOverlay.isFloatingScreen() && originalMode != PhoneOverlay.RenderMode.FLOATING) PhoneOverlay.toggle();
            if (originalMode == PhoneOverlay.RenderMode.FLOATING && !PhoneOverlay.isVisible()) PhoneOverlay.toggle();
            if (originalMode == PhoneOverlay.RenderMode.MODEL) {
                PhoneOverlay.armHolderAutoOpen();
                PhoneOverlay.onHolderTick();
            }
        }
        visual.restore(mc);
        HuhuTalkClientSettings.setUiAnimation(originalAnimation);
        if (imageCreated) overflowImages.add(image);
        if (secondImageCreated) overflowImages.add(secondImage);
        for (Path path : overflowImages) {
            try {
                Files.deleteIfExists(path);
            } catch (java.io.IOException failure) {
                put(id(), "cleanupError", failure.toString());
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
