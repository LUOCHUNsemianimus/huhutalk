package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.chat.PlayerTextMessageClient;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.PlayerVoiceRecorder;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.ContactPrivacy;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceModels.ReplyTarget;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession.State;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.ChatPage;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.imageio.ImageIO;
import javax.sound.sampled.Clip;
import javax.sound.sampled.TargetDataLine;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.resources.language.I18n;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

import static com.huhutalk.debug.NoMaidPlayerChatUiAcceptanceDriver.require;
import static com.huhutalk.debug.NoMaidPlayerChatUiAcceptanceDriver.staticField;

@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class PlayerSpaceMediaAcceptanceDriver {
    private static final String PROFILE = "no-maid-player-space-media";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long STEP_TIMEOUT = TimeUnit.SECONDS.toNanos(50);
    private static final long RUN_TIMEOUT = TimeUnit.SECONDS.toNanos(280);
    private static final int SAMPLE_RATE = 16_000;
    private static final int SAMPLE_FRAMES = 48_000;
    private static final String FORWARD_COMMENT = "这张照片很有意思。";
    private static final String FORWARD_REPLY = "谢谢，我也喜欢这一张。";
    private static final String FEED_BOUNDARY_SHOT = "space-feed-post-divider.png";
    private static final String FEED_DISCUSSION_SHOT = "space-feed-inline-discussion.png";
    private static PlayerSpaceMediaAcceptanceDriver driver;
    private static long started;
    private static boolean finished;

    private enum Scene {
        IMPORT(MediaKind.IMAGE), STICKER(MediaKind.STICKER), VOICE(MediaKind.VOICE), PRIVATE(MediaKind.VOICE);

        final MediaKind kind;
        Scene(MediaKind kind) { this.kind = kind; }
        String key() { return name().toLowerCase(Locale.ROOT); }
        String body() { return kind == MediaKind.VOICE ? "" : "Space media " + key(); }
        PlayerVisibility visibility() { return this == PRIVATE ? PlayerVisibility.PRIVATE : PlayerVisibility.PUBLIC; }
    }

    private enum Step {
        PHONE, TALK, FEED, OPEN_EDITOR, EDIT, FIRST_IMAGE, CANCEL_PICKER, REJECT_LARGE_IMAGE, REPLACE_IMAGE, VERIFY_IMAGE,
        PICK_STICKER, IMPORT_STICKER, REOPEN_STICKER, USE_STICKER,
        OPEN_STICKER_TO_DELETE, DELETE_STICKER, REOPEN_DELETED_STICKERS, CANCEL_STICKER_DRAFT, STICKER_DRAFT_CANCELLED, DELETE_DRAFT, STICKER_OWNER_RETURN,
        FOCUS, CANCEL_RECORDING, AFTER_CANCEL, RESTART_RECORDING, FINISH_RECORDING, ATTACHED,
        PREVIEW_PLAYING, PREVIEW_END, PUBLISH, PUBLISHED, OWNER_VOICE,
        WAIT_PUBLICATION, OPEN_DETAIL, DETAIL, DOWNLOAD_START, DOWNLOAD, PLAY, PLAYING, PAUSE, PAUSED, RESUMED, PLAY_ENDED,
        REPLAY, REPLAY_PLAYING, LEAVE_PLAYBACK, PLAYBACK_LEFT,
        LEAVE_FEED, RETURN_FEED, READBACK, PRIVATE_DETAIL, PRIVATE_VOICE, RECOVER, WAIT_PEER,
        FORWARD, PICK_RECIPIENT, OPEN_FORWARD_CHAT, OPEN_FORWARD_POST, READ_FORWARD,
        SELECT_REPLY, SEND_REPLY, READ_REPLY, LIKE_FEED_POST, CAPTURE_FEED_BOUNDARY, CAPTURE_FEED_DISCUSSION,
        REVOKE_FORWARD, DONE
    }

    private record Handoff(Scene scene, UUID alice, UUID bob, Post post, String reason) {}
    private record ForwardOpened(UUID postId, UUID replyId) {}
    private record Touch(String action, String page, double x, double y, long frame) {}
    private record Source(String file, int width, int height, String sha256) {}
    private record Shot(String page, int width, int height, double guiScale, long frame) {}

    private final String role;
    private final boolean alice;
    private final Path output;
    private final Map<Scene, Post> expected = new EnumMap<>(Scene.class);
    private final Map<Scene, List<String>> files = new EnumMap<>(Scene.class);
    private final Map<Scene, String> outcomes = new EnumMap<>(Scene.class);
    private final Map<Scene, Map<String, Object>> observations = new EnumMap<>(Scene.class);
    private final List<Touch> touches = new ArrayList<>();
    private final Map<String, Shot> shots = new LinkedHashMap<>();
    private UUID self;
    private UUID peer;
    private SpaceSubject author;
    private ClientPacketListener connection;
    private Scene scene = Scene.IMPORT;
    private Step step = Step.PHONE;
    private long stepAt = System.nanoTime();
    private long stepFrame;
    private long frame;
    private String pendingShot;
    private IOException shotError;
    private Source firstImage;
    private Source secondImage;
    private Source oversizedImage;
    private Path importedSticker;
    private final List<String> stickerPathRequests = new ArrayList<>();
    private byte[] pcm;
    private byte[] selected;
    private Object firstPreview;
    private VoiceMessageRef voiceRef;
    private PhoneVoicePlayer player;
    private Clip clip;
    private long pausedPosition;
    private SampleMic mic;
    private CompletableFuture<S2CSpacePacket.Result> result;
    private CompletableFuture<byte[]> audio;
    private Handoff handoff;
    private boolean forwardPassed;
    private Comment forwardComment;
    private boolean replyChecked;

    private PlayerSpaceMediaAcceptanceDriver(String role, Path output) {
        this.role = role;
        this.alice = "Alice".equals(role);
        this.output = output;
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || finished) return;
        var mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            if (driver == null) {
                String role = System.getProperty("huhutalk.playerChatSmokeRole", "");
                String directory = System.getProperty("huhutalk.playerChatSmokeOutput", "");
                require(!directory.isBlank(), "missing configured role output");
                driver = new PlayerSpaceMediaAcceptanceDriver(role, Path.of(directory));
                require("Alice".equals(role) || "Bob".equals(role), "unexpected fixture role " + role);
                require(ModList.get().isLoaded("huhutalk") && !ModList.get().isLoaded("touhou_little_maid"),
                        "expected HuhuTalk and no maid mod");
                Files.createDirectories(driver.output);
            }
            require(System.nanoTime() - started < RUN_TIMEOUT, "dual-client fixture timed out");
            if (driver.tick(mc)) driver.finish(mc, null);
        } catch (Exception | LinkageError error) {
            if (driver != null) driver.finish(mc, error);
            else {
                System.err.println("Space media fixture initialization failed: " + error);
                finished = true;
                mc.stop();
            }
        }
    }

    @SubscribeEvent
    public static void render(RenderFrameEvent.Post event) {
        if (driver == null || finished) return;
        driver.frame++;
        String file = driver.pendingShot;
        if (file == null) return;
        var mc = Minecraft.getInstance();
        try {
            driver.screenshot(mc, file);
            driver.pendingShot = null;
        } catch (Exception error) {
            driver.pendingShot = null;
            driver.shotError = new IOException("Screenshot failed: " + file, error);
        }
    }

    private boolean tick(Minecraft mc) throws Exception {
        if (mc.player == null || mc.level == null || mc.getConnection() == null) {
            require(connection == null, "client disconnected during the media scenario");
            return false;
        }
        if (connection == null) {
            require(mc.player.getGameProfile().getName().equals("Huhu" + role), "unexpected player name");
            connection = mc.getConnection();
            self = mc.player.getUUID();
        }
        require(connection == mc.getConnection() && self.equals(mc.player.getUUID()), "connection or player changed");
        if (peer == null) {
            String name = alice ? "HuhuBob" : "HuhuAlice";
            var info = connection.getOnlinePlayers().stream()
                    .filter(entry -> entry.getProfile().getName().equals(name)).findFirst();
            if (info.isEmpty()) return false;
            peer = info.get().getProfile().getId();
            require(!peer.equals(self), "players share an identity");
            author = SpaceSubject.player(alice ? self : peer);
            mc.options.guiScale().set(2);
            mc.getWindow().setWindowed(1920, 1200);
            call(mc, "resizeDisplay");
            advance(Step.PHONE);
        }
        if (step == Step.DONE) return pendingShot == null;
        try {
            runStep(mc);
        } catch (Exception | LinkageError error) {
            switch (step) {
                case PHONE, TALK, FEED, RECOVER, FORWARD, PICK_RECIPIENT, OPEN_FORWARD_CHAT, OPEN_FORWARD_POST,
                        READ_FORWARD, SELECT_REPLY, SEND_REPLY, READ_REPLY, LIKE_FEED_POST,
                        CAPTURE_FEED_BOUNDARY, CAPTURE_FEED_DISCUSSION, REVOKE_FORWARD -> throw error;
                default -> failScene(mc, error);
            }
        }
        return step == Step.DONE && pendingShot == null;
    }

    private void runStep(Minecraft mc) throws Exception {
        if (shotError != null) {
            IOException error = shotError;
            shotError = null;
            throw error;
        }
        require(System.nanoTime() - stepAt < STEP_TIMEOUT, "step timed out: " + step + " on " + pageName());
        if (pendingShot != null || frame <= stepFrame || !phoneReady()) return;

        switch (step) {
            case PHONE -> {
                if (mc.screen != null) break;
                if (!PhoneOverlay.isFloatingScreen()) KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                advance(Step.TALK);
            }
            case TALK -> {
                if (!PhoneOverlay.isFloatingScreen()) break;
                if (page() instanceof MainPage) {
                    int[] icon = MainPage.appIconCenterScreen(MainPage.SLOT_TALK);
                    require(icon != null, "Talk icon unavailable");
                    click(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY(), "open Talk");
                } else if (PhoneOverlay.isInChatApp() && !PhoneOverlay.isInSubPage()) {
                    tab(PhoneOverlay.Tab.FEED);
                    advance(Step.FEED);
                } else {
                    back();
                }
            }
            case FEED -> {
                if (!feedReady()) break;
                verifyTimeline();
                if (alice) {
                    if (Files.isRegularFile(otherOutput().resolve("feed-ready.signal"))) advance(Step.OPEN_EDITOR);
                } else {
                    Files.writeString(output.resolve("feed-ready.signal"), self.toString());
                    advance(Step.WAIT_PUBLICATION);
                }
            }
            case OPEN_EDITOR -> {
                if (!feedReady()) break;
                openEditor();
                advance(Step.EDIT);
            }
            case EDIT -> {
                expectPage("ComposePostPage");
                require(attachment() == null && body().value().isEmpty(), "new draft retained prior content");
                require(field(page(), "visibility").get(page()) == PlayerVisibility.PUBLIC, "new draft is not public");
                if (scene.kind != MediaKind.VOICE) editBody(mc, scene.body());
                if (scene == Scene.PRIVATE) {
                    editorClick("visibility",
                            "set private visibility");
                    require(field(page(), "visibility").get(page()) == PlayerVisibility.PRIVATE, "private toggle failed");
                }
                advance(switch (scene) {
                    case IMPORT -> Step.FIRST_IMAGE;
                    case STICKER -> Step.PICK_STICKER;
                    case VOICE, PRIVATE -> Step.FOCUS;
                });
            }
            case FIRST_IMAGE -> {
                prepareImages();
                note("firstSelection", chooseFile(output.resolve(firstImage.file())));
                selected = prepared(MediaKind.IMAGE);
                note("firstEncoded", verifyImport(selected, 480, 270, Color.RED));
                save("import-first-encoded.png", selected);
                firstPreview = call(draftPhotos().getFirst(), "texture");
                revealPreview();
                capture("import-first-preview.png");
                advance(Step.CANCEL_PICKER);
            }
            case CANCEL_PICKER -> {
                note("cancelSelection", chooseFile(null));
                checkOriginalImage("cancelled selection");
                require(status().isEmpty(), "cancelled selection reported an error");
                revealPreview();
                capture("import-cancel-preserved-preview.png");
                advance(Step.REJECT_LARGE_IMAGE);
            }
            case REJECT_LARGE_IMAGE -> {
                note("oversizedSelection", chooseFile(output.resolve(oversizedImage.file())));
                checkOriginalImage("oversized image rejection");
                String status = status();
                require(status.equals(I18n.get("gui.huhutalk.space.image_invalid")), "oversized image status: " + status);
                note("oversizedRejection", Map.of("status", status, "previousImageSha256", hash(selected)));
                revealPreview();
                capture("import-oversized-rejected.png");
                advance(Step.REPLACE_IMAGE);
            }
            case REPLACE_IMAGE -> {
                note("replacementSelection", chooseFile(output.resolve(secondImage.file())));
                advance(Step.VERIFY_IMAGE);
            }
            case VERIFY_IMAGE -> {
                var photos = draftPhotos();
                require(photos.size() == 2 && firstPreview == call(photos.getFirst(), "texture") && status().isEmpty(),
                        "adding a local image did not preserve the earlier photo");
                byte[] replacement = byte[].class.cast(call(photos.getLast(), "bytes"));
                require(!Arrays.equals(replacement, selected), "second local photo is identical");
                var removals = List.class.cast(call(call(page(), "editorLayout"), "removePhotos"));
                boxClick(removals.getFirst(), "remove first local photo");
                require(Arrays.equals(replacement, prepared(MediaKind.IMAGE)), "removing the first photo changed the second");
                note("replacementEncoded", verifyImport(replacement, 320, 480, Color.BLUE));
                selected = replacement;
                save("import-replacement-encoded.png", selected);
                revealPreview();
                capture("import-replacement-preview.png");
                advance(Step.PUBLISH);
            }
            case PICK_STICKER -> {
                Path game = mc.gameDirectory.toPath().toRealPath();
                Path result = output.toRealPath();
                require(game.getParent() != null && game.getParent().getParent() != null
                                && game.equals(game.getParent().getParent().resolve("game/alice"))
                                && result.equals(game.getParent().getParent().resolve("results/alice")),
                        "sticker import requires the registered isolated Alice game and results directories");
                Object editor = page();
                Field selector = field(editor, "localImagePath");
                Path source = output.resolve(firstImage.file());
                require(selector.get(editor) == null && Files.isRegularFile(source), "fixture PNG unavailable");
                Function<String, Path> choose = title -> {
                    stickerPathRequests.add(title);
                    return source;
                };
                selector.set(editor, choose);
                try {
                    editorClick("sticker", "open sticker selector");
                } finally {
                    selector.set(editor, null);
                }
                Object picker = stickerPicker();
                require(stickerFiles(picker).isEmpty() && pickerStatus(picker).isEmpty(),
                        "custom sticker picker must start empty and error-free");
                note("stickerEmpty", Map.of("customEntries", 0, "resourceEntries", 0,
                        "importLabel", stickerLabel("import"), "emptyLabel", stickerLabel("empty")));
                capture("sticker-selector.png");
                advance(Step.IMPORT_STICKER);
            }
            case IMPORT_STICKER -> {
                Object picker = stickerPicker();
                contentClick(center(), number(picker, "headerHeight") / 2.0, "import fixture PNG as sticker");
                require(stickerPathRequests.equals(List.of(stickerLabel("import"))),
                        "sticker import button did not request the fixture path exactly once: " + stickerPathRequests);
                var entries = stickerFiles(picker);
                require(entries.size() == 1 && pickerStatus(picker).equals(stickerLabel("imported")),
                        "sticker import did not create one entry: " + pickerStatus(picker));
                importedSticker = mc.gameDirectory.toPath().resolve("huhutalk/custom_stickers")
                        .resolve(String.class.cast(entries.getFirst()));
                byte[] png = Files.readAllBytes(importedSticker);
                note("stickerImport", Map.of("file", importedSticker.getFileName().toString(),
                        "normalized", verifyImport(png, 480, 270, Color.RED)));
                capture("sticker-imported.png");
                advance(Step.REOPEN_STICKER);
            }
            case REOPEN_STICKER -> {
                Object previous = stickerPicker();
                closeStickerPicker();
                editorClick("sticker", "reopen sticker selector");
                Object picker = stickerPicker();
                require(previous != picker && pickerStatus(picker).isEmpty()
                                && stickerFiles(picker).equals(List.of(importedSticker.getFileName().toString())),
                        "reopened sticker selector did not reload the imported entry");
                note("stickerReopened", importedSticker.getFileName().toString());
                capture("sticker-reopened.png");
                advance(Step.USE_STICKER);
            }
            case USE_STICKER -> {
                Object picker = stickerPicker();
                byte[] png = Files.readAllBytes(importedSticker);
                contentClick(center() / 2, stickerRowCenter(picker), "use imported sticker");
                require(field(page(), "stickers").get(page()) == null, "sticker selection did not close picker");
                selected = prepared(MediaKind.STICKER);
                require(Arrays.equals(png, selected), "draft sticker differs from the local copy");
                note("stickerDraft", imageInfo(selected));
                revealPreview();
                capture("sticker-draft-preview.png");
                advance(Step.PUBLISH);
            }
            case DELETE_DRAFT -> {
                expectPage("ComposePostPage");
                require(body().value().isEmpty() && attachment() == null, "expected a new empty deletion draft");
                editorClick("sticker", "open library in the unpublished draft");
                Object picker = stickerPicker();
                require(stickerFiles(picker).equals(List.of(importedSticker.getFileName().toString())),
                        "published sticker's local copy is missing");
                contentClick(center() / 2, stickerRowCenter(picker), "select the same sticker in the unpublished draft");
                require(Arrays.equals(selected, prepared(MediaKind.STICKER)), "second draft selected different bytes");
                advance(Step.OPEN_STICKER_TO_DELETE);
            }
            case OPEN_STICKER_TO_DELETE -> {
                editorClick("sticker", "reopen sticker selector to delete used entry");
                advance(Step.DELETE_STICKER);
            }
            case DELETE_STICKER -> {
                Object picker = stickerPicker();
                require(stickerFiles(picker).equals(List.of(importedSticker.getFileName().toString())),
                        "delete target differs from the selected entry");
                contentClick(center() * 1.5, stickerRowCenter(picker), "delete selected sticker from library");
                require(stickerFiles(picker).isEmpty() && pickerStatus(picker).equals(stickerLabel("deleted"))
                                && Files.notExists(importedSticker), "sticker deletion failed: " + pickerStatus(picker));
                Path original = output.resolve(firstImage.file());
                require(Files.isRegularFile(original) && firstImage.sha256().equals(hash(Files.readAllBytes(original))),
                        "sticker deletion affected the source PNG");
                require(Arrays.equals(selected, prepared(MediaKind.STICKER)), "sticker deletion changed draft bytes");
                note("stickerDeleted", Map.of("localCopyRemoved", true, "sourceSha256", firstImage.sha256(),
                        "retainedDraftSha256", hash(selected)));
                capture("sticker-deleted.png");
                note("stickerDeletionPhase", Map.of("postId", expected.get(scene).id(),
                        "atMillis", System.currentTimeMillis()));
                advance(Step.REOPEN_DELETED_STICKERS);
            }
            case REOPEN_DELETED_STICKERS -> {
                Object previous = stickerPicker();
                closeStickerPicker();
                editorClick("sticker", "reopen library after deletion");
                Object picker = stickerPicker();
                require(picker != previous && stickerFiles(picker).isEmpty() && pickerStatus(picker).isEmpty()
                                && Files.notExists(importedSticker), "reopened sticker library retained deleted entry");
                note("stickerLibraryEmptyAfterReopen", Map.of("postId", expected.get(scene).id(),
                        "customEntries", 0, "resourceEntries", 0, "atMillis", System.currentTimeMillis()));
                capture("sticker-reopened-empty.png");
                advance(Step.CANCEL_STICKER_DRAFT);
            }
            case CANCEL_STICKER_DRAFT -> {
                closeStickerPicker();
                top(false, "cancel the unpublished deletion draft");
                advance(Step.STICKER_DRAFT_CANCELLED);
            }
            case STICKER_DRAFT_CANCELLED -> {
                if (!feedReady()) break;
                verifyTimeline();
                handoff = new Handoff(scene, self, peer, expected.get(scene), "");
                publishHandoff("");
                advance(Step.LEAVE_FEED);
            }
            case FOCUS -> {
                if (GLFW.glfwGetWindowAttrib(mc.getWindow().getWindow(), GLFW.GLFW_FOCUSED) == 0) {
                    GLFW.glfwFocusWindow(mc.getWindow().getWindow());
                    break;
                }
                startRecording(mc);
                advance(scene == Scene.VOICE ? Step.CANCEL_RECORDING : Step.FINISH_RECORDING);
            }
            case CANCEL_RECORDING -> {
                if (!recordingReady()) break;
                editorClick("cancelRecording", "cancel first recording");
                advance(Step.AFTER_CANCEL);
            }
            case AFTER_CANCEL -> {
                require(captureState().equals("IDLE") && attachment() == null && status().isEmpty(),
                        "cancelled recording attached a sample or displayed an error: " + status());
                if (!mic.closedAndSettled()) break;
                note("cancelledRecording", Map.of("providedPcmBytes", pcm.length, "closed", true, "attachment", "empty"));
                capture("voice-cancelled-recording.png");
                advance(Step.RESTART_RECORDING);
            }
            case RESTART_RECORDING -> {
                startRecording(mc);
                advance(Step.FINISH_RECORDING);
            }
            case FINISH_RECORDING -> {
                if (!recordingReady()) break;
                editorClick("record", "finish recording");
                advance(Step.ATTACHED);
            }
            case ATTACHED -> {
                require(status().isEmpty(), "recorder status: " + status());
                if (attachment() == null) break;
                selected = prepared(MediaKind.VOICE);
                voiceRef = VoiceMessageRef.class.cast(call(attachment(), "voice"));
                note("recorded", verifyVoice(selected, voiceRef));
                save(scene.key() + "-recorded.wav", selected);
                if (scene == Scene.VOICE) {
                    player = PhoneVoicePlayer.class.cast(field(page(), "player").get(page()));
                    editorClick("play", "preview recorded voice");
                    advance(Step.PREVIEW_PLAYING);
                } else {
                    advance(Step.PUBLISH);
                }
            }
            case PREVIEW_PLAYING -> {
                if (!playing("draftPlayback")) break;
                capture("voice-draft-playing.png");
                advance(Step.PREVIEW_END);
            }
            case PREVIEW_END -> {
                if (!playbackEnded("draftPlaybackEnd")) break;
                advance(Step.PUBLISH);
            }
            case PUBLISH -> {
                expectPage("ComposePostPage");
                require(body().value().equals(scene.body()) && flag(page(), "canPublish"), "draft is not publishable");
                top(true, "publish " + scene.key());
                advance(Step.PUBLISHED);
            }
            case PUBLISHED -> published();
            case OWNER_VOICE -> {
                if (!audio.isDone()) break;
                note("ownerPrivateRead", verifyVoice(audio.join(), voiceRef));
                capture("private-owner-feed.png");
                advance(Step.LEAVE_FEED);
            }
            case WAIT_PUBLICATION -> {
                Path signal = otherOutput().resolve(scene.key() + "-publication.json");
                if (!Files.isRegularFile(signal)) break;
                var publication = JSON.fromJson(Files.readString(signal), Handoff.class);
                require(publication.scene() == scene && peer.equals(publication.alice()) && self.equals(publication.bob()),
                        "publication handoff has the wrong scene or identities");
                handoff = publication;
                Post post = handoff.post();
                if (post != null && scene != Scene.PRIVATE) expected.put(scene, post);
                if (!handoff.reason().isBlank()) {
                    note("alicePublicationFailure", handoff);
                    throw new IllegalStateException("Alice could not complete publication: " + handoff.reason());
                }
                require(post != null, "publication missing");
                verifyMetadata(post);
                if (scene == Scene.PRIVATE) {
                    advance(Step.LEAVE_FEED);
                } else {
                    advance(Step.OPEN_DETAIL);
                }
            }
            case OPEN_DETAIL -> {
                if (!feedReady() || currentRow() == null) break;
                verifyTimeline();
                openDetail();
                advance(Step.DETAIL);
            }
            case DETAIL -> readDetail();
            case DOWNLOAD_START -> {
                if (System.nanoTime() - stepAt < TimeUnit.MILLISECONDS.toNanos(500)) break;
                Post post = expected.get(scene);
                if (scene.kind == MediaKind.VOICE) audio = SpaceClient.voice(voiceRef);
                else result = SpaceClient.image(post.id(), post.image());
                advance(Step.DOWNLOAD);
            }
            case DOWNLOAD -> readDownload();
            case STICKER_OWNER_RETURN -> {
                if (pageName().equals("SpacePostPage")) {
                    back();
                    break;
                }
                if (feedReady()) advance(Step.WAIT_PEER);
            }
            case PLAY -> {
                VoiceMessageRef cardRef = VoiceMessageRef.class.cast(call(field(page(), "card").get(page()), "voice"));
                require(voiceRef.equals(cardRef), "voice control refers to a different attachment");
                clickVoice();
                advance(Step.PLAYING);
            }
            case PLAYING -> {
                if (!playing("remotePlayback")) break;
                capture("voice-remote-playing.png");
                advance(Step.PAUSE);
            }
            case PAUSE -> {
                clickVoice();
                pausedPosition = player.positionMillis();
                advance(Step.PAUSED);
            }
            case PAUSED -> {
                require(player.stateFor(voiceRef) == State.PAUSED && player.positionMillis() > 0,
                        "voice did not pause at a real playback position");
                if (System.nanoTime() - stepAt < TimeUnit.MILLISECONDS.toNanos(300)) break;
                require(player.positionMillis() == pausedPosition, "paused playback position changed");
                note("remotePaused", Map.of("state", "PAUSED", "positionMillis", pausedPosition));
                clickVoice();
                advance(Step.RESUMED);
            }
            case RESUMED -> {
                if (!playing("remoteResumed")) break;
                if (player.positionMillis() <= pausedPosition) break;
                advance(Step.PLAY_ENDED);
            }
            case PLAY_ENDED -> {
                if (!playbackEnded("remotePlaybackEnd")) break;
                capture("voice-remote-ended.png");
                advance(Step.REPLAY);
            }
            case REPLAY -> {
                clickVoice();
                advance(Step.REPLAY_PLAYING);
            }
            case REPLAY_PLAYING -> {
                if (!playing("remoteReplay")) break;
                advance(Step.LEAVE_PLAYBACK);
            }
            case LEAVE_PLAYBACK -> {
                require(player.stateFor(voiceRef) == State.PLAYING, "replay ended before leaving the page");
                back();
                advance(Step.PLAYBACK_LEFT);
            }
            case PLAYBACK_LEFT -> {
                if (!feedReady() || clip.isOpen()) break;
                require(player.stateFor(voiceRef) == State.IDLE && player.positionMillis() == 0,
                        "page exit left playback active");
                note("leftPlayback", Map.of("state", "IDLE", "clipOpen", false, "positionMillis", player.positionMillis()));
                capture("voice-after-page-exit.png");
                advance(Step.DOWNLOAD_START);
            }
            case LEAVE_FEED -> {
                if (pageName().equals("SpacePostPage")) {
                    back();
                    break;
                }
                if (!feedReady()) break;
                tab(PhoneOverlay.Tab.CONTACT);
                advance(Step.RETURN_FEED);
            }
            case RETURN_FEED -> {
                expectPage("ContactListPage");
                tab(PhoneOverlay.Tab.FEED);
                advance(Step.READBACK);
            }
            case READBACK -> {
                if (!feedReady()) break;
                verifyTimeline();
                if (scene == Scene.PRIVATE && !alice) {
                    require(currentRow() == null, "Bob's feed exposes the private voice post");
                    result = SpaceClient.detail(handoff.post().id());
                    capture("private-bob-feed.png");
                    advance(Step.PRIVATE_DETAIL);
                } else {
                    capture(scene.key() + "-feed-readback.png");
                    advance(alice && scene == Scene.STICKER ? Step.OPEN_DETAIL : Step.WAIT_PEER);
                }
            }
            case PRIVATE_DETAIL -> {
                if (!result.isDone()) break;
                var reply = result.join();
                require(reply instanceof S2CSpacePacket.Failure failure && failure.code() == ErrorCode.NOT_FOUND,
                        "Bob's direct private detail request returned " + reply);
                note("privateDetail", reply);
                voiceRef = SpaceClient.voiceRef(handoff.post().id(), handoff.post().voice());
                audio = SpaceClient.voice(voiceRef);
                advance(Step.PRIVATE_VOICE);
            }
            case PRIVATE_VOICE -> {
                if (!audio.isDone()) break;
                try {
                    throw new IllegalStateException("Bob downloaded private voice bytes: " + audio.join().length);
                } catch (CompletionException rejected) {
                    require(rejected.getCause() instanceof IllegalStateException failure
                            && "Space voice is unavailable".equals(failure.getMessage()), "unexpected private voice reply: " + rejected);
                    note("privateVoice", Map.of("mediaId", voiceRef.messageId(), "sha256", voiceRef.contentHash(),
                            "result", rejected.getCause().toString()));
                }
                advance(Step.WAIT_PEER);
            }
            case RECOVER -> recover(mc);
            case WAIT_PEER -> completeScene();
            case FORWARD, PICK_RECIPIENT, OPEN_FORWARD_CHAT, OPEN_FORWARD_POST,
                    READ_FORWARD, SELECT_REPLY, SEND_REPLY, READ_REPLY, LIKE_FEED_POST,
                    CAPTURE_FEED_BOUNDARY, CAPTURE_FEED_DISCUSSION, REVOKE_FORWARD -> checkForward(mc);
            case DONE -> { }
        }
    }

    private static Object stickerPicker() throws Exception {
        Object picker = field(page(), "stickers").get(page());
        require(picker != null && picker.getClass().getSimpleName().equals("CustomStickerPage"),
                "custom sticker selector did not open");
        require(List.of().equals(field(picker, "resources").get(picker)),
                "no-maid sticker selector exposed resource entries");
        return picker;
    }

    private static List<?> stickerFiles(Object picker) throws Exception {
        return List.class.cast(field(picker, "files").get(picker));
    }

    private static String pickerStatus(Object picker) throws Exception {
        return String.class.cast(field(picker, "status").get(picker));
    }

    private static String stickerLabel(String key) {
        return I18n.get("gui.huhutalk.custom_sticker." + key);
    }

    private static double stickerRowCenter(Object picker) throws Exception {
        return 2 * number(picker, "headerHeight") + number(picker, "rowHeight") / 2.0;
    }

    private void closeStickerPicker() throws Exception {
        back();
        expectPage("ComposePostPage");
        require(field(page(), "stickers").get(page()) == null, "sticker selector did not close");
    }

    private void openEditor() throws Exception {
        int half = number(page(), "headerButtonWidth");
        contentClick(2 * pad() + 1.5 * half,
                number(page(), "composeTop") + number(page(), "controlHeight") / 2.0, "new draft");
    }

    private void published() throws Exception {
        if (pageName().equals("ComposePostPage")) {
            require(status().isEmpty(), "publish status: " + status());
            return;
        }
        if (!feedReady()) return;
        List<Post> posts = feedPosts();
        Set<UUID> previous = new HashSet<>();
        expected.values().forEach(post -> previous.add(post.id()));
        List<Post> newPosts = posts.stream().filter(post -> !previous.contains(post.id())).toList();
        require(newPosts.size() == 1, "expected one new server post, got " + newPosts);
        Post post = newPosts.getFirst();
        expected.put(scene, post);
        verifyMetadata(post);
        String hash = post.voice() == null ? post.image().sha256() : post.voice().sha256();
        int size = post.voice() == null ? post.image().byteSize() : post.voice().byteSize();
        require(hash.equals(hash(selected)) && size == selected.length, "server attachment differs from editor bytes");
        verifyTimeline();
        note("publishedPost", post);
        if (scene == Scene.STICKER) {
            note("stickerPublicationVerified", Map.of("postId", post.id(),
                    "sha256", hash, "atMillis", System.currentTimeMillis()));
            openEditor();
            advance(Step.DELETE_DRAFT);
            return;
        }
        publishHandoff("");
        if (scene == Scene.PRIVATE) {
            voiceRef = SpaceClient.voiceRef(post.id(), post.voice());
            audio = SpaceClient.voice(voiceRef);
            advance(Step.OWNER_VOICE);
        } else {
            advance(Step.LEAVE_FEED);
        }
    }

    private void verifyMetadata(Post post) {
        require(author.equals(post.author()) && post.text().equals(scene.body()) && post.playerVisibility() == scene.visibility(),
                "wrong server post metadata " + post);
        if (scene.kind == MediaKind.VOICE) {
            require(post.image() == null && post.voice() != null && post.voice().durationMillis() == 3000,
                    "voice post must have only the fixed-duration voice attachment: " + post);
        } else {
            require(post.voice() == null && post.image() != null && post.image().sticker() == (scene.kind == MediaKind.STICKER),
                    "wrong image kind on server: " + post);
        }
    }

    private void readDetail() throws Exception {
        expectPage("SpacePostPage");
        Object current = page();
        require(field(current, "readError").get(current).equals(""), "detail request failed: " + field(current, "readError").get(current));
        var view = PostView.class.cast(field(current, "post").get(current));
        if (view == null || field(current, "card").get(current) == null) return;
        Post post = expected.get(scene);
        require(post.equals(view.post()), "independent detail differs from publication: " + view);
        note("independentDetail", view);
        Object cards = field(current, "cards").get(current);
        if (scene.kind == MediaKind.VOICE) {
            voiceRef = SpaceClient.voiceRef(post.id(), post.voice());
            player = PhoneVoicePlayer.class.cast(field(cards, "player").get(cards));
            advance(Step.PLAY);
        } else {
            var failed = Set.class.cast(field(cards, "failedImages").get(cards));
            for (Object key : failed) {
                require(!post.id().equals(call(key, "postId")), "visible attachment failed to load");
            }
            var textures = Map.class.cast(field(cards, "textures").get(cards));
            boolean ready = false;
            for (Object key : textures.keySet()) {
                if (post.id().equals(call(key, "postId")) && post.image().sha256().equals(call(key, "hash"))) ready = true;
            }
            if (!ready) return;
            capture(scene.key() + "-remote-render.png");
            advance(Step.DOWNLOAD_START);
        }
    }

    private void readDownload() throws Exception {
        Post post = expected.get(scene);
        if (scene.kind == MediaKind.VOICE) {
            if (!audio.isDone()) return;
            byte[] remote = audio.join();
            note("downloadedVoice", verifyVoice(remote, voiceRef));
            save("voice-received.wav", remote);
            advance(Step.LEAVE_FEED);
        } else if (result.isDone()) {
            var reply = result.join();
            require(reply instanceof S2CSpacePacket.ImageData, "remote image read returned " + reply);
            byte[] remote = S2CSpacePacket.ImageData.class.cast(reply).png();
            require(remote.length == post.image().byteSize() && hash(remote).equals(post.image().sha256()),
                    "downloaded image differs from Alice's published attachment");
            if (scene == Scene.IMPORT) verifyImport(remote, 320, 480, Color.BLUE);
            note("downloadedImage", imageInfo(remote));
            save(scene.key() + "-received.png", remote);
            if (scene == Scene.STICKER) {
                note("stickerHistoryRead", Map.of("postId", post.id(), "sha256", hash(remote),
                        "atMillis", System.currentTimeMillis()));
                if (!alice) verifyStickerArchive(post, remote);
            }
            advance(scene == Scene.STICKER && alice ? Step.STICKER_OWNER_RETURN : Step.LEAVE_FEED);
        }
    }

    private void verifyStickerArchive(Post post, byte[] remote) throws IOException {
        Path archive = output.getParent().getParent().resolve("game/pro-smoke/world/huhutalk_space");
        byte[] png = new ArchiveAssetStore(archive).read(post.image().sha256());
        require(Arrays.equals(remote, png), "server archive PNG differs from Bob's downloaded sticker");
        var snapshot = com.google.gson.JsonParser.parseString(Files.readString(archive.resolve("space.json")))
                .getAsJsonObject();
        int matches = 0;
        for (var entry : snapshot.getAsJsonArray("posts")) {
            Post stored = JSON.fromJson(entry.getAsJsonObject().get("post"), Post.class);
            if (!post.id().equals(stored.id())) continue;
            require(post.equals(stored), "archived sticker metadata differs from the publication");
            matches++;
        }
        require(matches == 1, "server archive must contain exactly one record for the sticker post");
        note("stickerArchive", Map.of("postId", post.id(), "sha256", hash(png), "bytes", png.length));
    }

    private void completeScene() throws Exception {
        String name = scene.key() + "-checked.json";
        if (alice) {
            Path reply = otherOutput().resolve(name);
            if (!Files.isRegularFile(reply)) return;
            var ack = JSON.fromJson(Files.readString(reply), Handoff.class);
            require(ack.scene() == scene && self.equals(ack.alice()) && peer.equals(ack.bob()),
                    "Bob confirmed a different scene or identities");
            if ("passed".equals(ack.reason()) || ack.post() != null) {
                require(Objects.equals(expected.get(scene), ack.post()), "Bob confirmed a different publication");
            }
            note("peerResult", ack);
            outcomes.putIfAbsent(scene, "passed");
        } else {
            outcomes.putIfAbsent(scene, "passed");
            Post post = handoff == null ? null : handoff.post();
            signal(output.resolve(name), new Handoff(scene, peer, self, post, outcomes.get(scene)));
            addFile(name);
        }
        advanceScene();
    }

    private void publishHandoff(String reason) throws IOException {
        String name = scene.key() + "-publication.json";
        signal(output.resolve(name), new Handoff(scene, self, peer, expected.get(scene), reason));
        addFile(name);
    }

    private void failScene(Minecraft mc, Throwable error) throws IOException {
        String reason = step + " on " + pageName() + ": " + error;
        outcomes.merge(scene, reason, (previous, next) -> previous + " | " + next);
        note("failure", outcomes.get(scene));
        error.printStackTrace(System.err);
        String file = scene.key() + "-failure.png";
        try {
            screenshot(mc, file);
            addFile(file);
        } catch (Exception shotFailure) {
            note("failureScreenshot", shotFailure.toString());
        }
        if (alice && !Files.isRegularFile(output.resolve(scene.key() + "-publication.json"))) {
            publishHandoff(outcomes.get(scene));
        }
        if (alice && step == Step.WAIT_PEER) advanceScene();
        else if (step == Step.WAIT_PEER) throw new IOException("Could not send scene result", error);
        else advance(Step.RECOVER);
    }

    private void recover(Minecraft mc) throws Exception {
        if (mc.screen instanceof PhoneTextCaptureScreen editor) {
            editor.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
            return;
        }
        switch (pageName()) {
            case "ComposePostPage" -> top(false, "leave failed draft");
            case "SpacePostPage" -> back();
            case "ContactListPage" -> tab(PhoneOverlay.Tab.FEED);
            case "FeedPage" -> {
                if (feedReady()) advance(Step.WAIT_PEER);
            }
            default -> throw new IllegalStateException("Cannot return to feed from " + pageName());
        }
    }

    private void advanceScene() {
        if (scene == Scene.PRIVATE) {
            result = null;
            advance(Step.FORWARD);
        } else {
            scene = Scene.values()[scene.ordinal() + 1];
            selected = null;
            firstPreview = null;
            handoff = null;
            voiceRef = null;
            player = null;
            clip = null;
            mic = null;
            result = null;
            audio = null;
            advance(alice ? Step.OPEN_EDITOR : Step.WAIT_PUBLICATION);
        }
    }

    private void checkForward(Minecraft mc) throws Exception {
        Post post = expected.get(Scene.IMPORT);
        require(post != null, "The forward fixture needs the imported public post");
        switch (step) {
            case FORWARD -> {
                if (!alice) {
                    if (PlayerTextMessageClient.messages(peer).stream().noneMatch(message -> post.id().equals(message.postId()))) return;
                    PhoneOverlay.pushPage(new ChatPage(peer, "HuhuAlice"));
                    advance(Step.OPEN_FORWARD_POST);
                    return;
                }
                if (!feedReady()) return;
                if (forwardComment == null) {
                    if (result == null) result = SpaceClient.comment(post.id(), SpaceClient.newDraft(), FORWARD_COMMENT);
                    if (!result.isDone()) return;
                    require(result.join() instanceof S2CSpacePacket.Commented, "Could not seed the forward discussion");
                    forwardComment = S2CSpacePacket.Commented.class.cast(result.join()).comment();
                    result = null;
                }
                int pad = pad();
                int top = number(page(), "listHeaderHeight") + pad;
                for (var row : List.class.cast(call(page(), "rows"))) {
                    PostView view = PostView.class.cast(call(row, "view"));
                    if (post.id().equals(view.post().id())) {
                        contentClick(actionX(row, "forward"), top + number(row, "actionTop") + 2, "forward public post");
                        advance(Step.PICK_RECIPIENT);
                        return;
                    }
                    top += number(row, "height") + pad;
                }
                throw new IllegalStateException("Forward post card is missing");
            }
            case PICK_RECIPIENT -> {
                expectPage("SpaceForwardPage");
                var rows = List.class.cast(field(page(), "recipients").get(page()));
                for (int i = 0; i < rows.size(); i++) {
                    if (SpaceSubject.player(peer).equals(call(rows.get(i), "identity"))) {
                        contentClick(center(), (i + 0.5) * number(page(), "rowHeight"), "select remote player");
                        advance(Step.OPEN_FORWARD_CHAT);
                        return;
                    }
                }
            }
            case OPEN_FORWARD_CHAT -> {
                if (!(page() instanceof ChatPage chat) || !chat.matchesPlayer(peer)) return;
                capture("forward-sent.png");
                advance(Step.LIKE_FEED_POST);
            }
            case OPEN_FORWARD_POST -> {
                if (!(page() instanceof ChatPage)) return;
                var references = PlayerTextMessageClient.messages(peer).stream().filter(message -> post.id().equals(message.postId())).toList();
                require(references.size() == 1 && references.getFirst().text() == null, "Expected a single reference without text");
                int input = Integer.class.cast(call(ChatPage.class, page(), "inputTop", int.class, 0));
                click(21, PhoneOverlay.getStatusBarHeight() + input - 9, "open forwarded chat bubble");
                advance(Step.READ_FORWARD);
            }
            case READ_FORWARD -> {
                expectPage("SpacePostPage");
                var opened = PostView.class.cast(field(page(), "post").get(page()));
                if (opened == null || !post.equals(opened.post())) return;
                var textures = Map.class.cast(field(field(page(), "cards").get(page()), "textures").get(field(page(), "cards").get(page())));
                if (textures.isEmpty()) return;
                capture("forward-opened.png");
                advance(Step.SELECT_REPLY);
            }
            case SELECT_REPLY -> {
                var rows = List.class.cast(field(page(), "commentRows").get(page()));
                if (rows.isEmpty()) return;
                Object row = rows.getFirst();
                forwardComment = Comment.class.cast(call(row, "comment"));
                require(forwardComment.author().equals(author) && forwardComment.text().equals(FORWARD_COMMENT),
                        "Expected Alice's original comment");
                contentClick(center(), number(row, "top") + 2, "select Alice's comment as reply target");
                var expectedTarget = new ReplyTarget(forwardComment.id(), author);
                require(expectedTarget.equals(field(page(), "replyTo").get(page()))
                        && mc.screen instanceof PhoneTextCaptureScreen, "Comment click did not select the original target");
                var editor = mc.screen;
                for (char ch : FORWARD_REPLY.toCharArray()) require(editor.charTyped(ch, 0), "reply text rejected " + ch);
                require(editor.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null, "Reply text did not commit");
                capture("forward-reply-target.png");
                advance(Step.SEND_REPLY);
            }
            case SEND_REPLY -> {
                click(PhoneOverlay.getPhoneWidth() - pad() - number(page(), "sendWidth") / 2.0,
                        contentTop() + number(page(), "layoutComposer") + 2, "publish the directed reply");
                advance(Step.READ_REPLY);
            }
            case READ_REPLY -> {
                var opened = PostView.class.cast(field(page(), "post").get(page()));
                var entries = List.class.cast(field(page(), "comments").get(page()));
                if (opened == null || opened.commentCount() != 2 || entries.size() != 2) return;
                var reply = Comment.class.cast(entries.getLast());
                verifyForwardReply(reply);
                require(opened.recentComments().contains(reply), "Detail preview did not read back the reply");
                note("directedReply", reply);
                capture("forward-reply-readback.png");
                signalForwardOpened(output.resolve("forward-opened.json"), new ForwardOpened(post.id(), reply.id()));
                replyChecked = true;
                advance(Step.REVOKE_FORWARD);
            }
            case LIKE_FEED_POST -> {
                var receipt = otherOutput().resolve("forward-opened.json");
                if (!Files.isRegularFile(receipt)) return;
                if (!replyChecked) {
                    if (result == null) result = SpaceClient.comments(post.id(), 0, 2);
                    if (!result.isDone()) return;
                    require(result.join() instanceof S2CSpacePacket.Comments, "Alice could not read the reply");
                    var entries = S2CSpacePacket.Comments.class.cast(result.join()).page().entries();
                    var opened = JSON.fromJson(Files.readString(receipt), ForwardOpened.class);
                    require(entries.size() == 2 && opened.postId().equals(post.id())
                            && opened.replyId().equals(entries.getLast().id())
                            && entries.getFirst().equals(forwardComment), "Forwarded discussion differs across clients");
                    verifyForwardReply(entries.getLast());
                    note("peerDirectedReply", entries.getLast());
                    replyChecked = true;
                    result = null;
                }
                if (result == null) result = SpaceClient.like(post.id(), true);
                if (!result.isDone()) return;
                require(result.join() instanceof S2CSpacePacket.Details liked && liked.view().likedByViewer(),
                        "Could not add a like to the feed screenshot post");
                result = null;
                PhoneOverlay.popPage();
                expectPage("FeedPage");
                advance(Step.CAPTURE_FEED_BOUNDARY);
            }
            case CAPTURE_FEED_BOUNDARY, CAPTURE_FEED_DISCUSSION -> captureFeed(post);
            case REVOKE_FORWARD -> {
                if (alice) {
                    if (result == null) result = SpaceClient.saveContactPrivacy(peer, new ContactPrivacy(false, true));
                    if (!result.isDone()) return;
                    require(result.join() instanceof S2CSpacePacket.ContactPreferences, "Could not revoke forward visibility");
                } else {
                    expectPage("SpacePostPage");
                    if (field(page(), "post").get(page()) != null || "".equals(field(page(), "readError").get(page()))) return;
                    Object cards = field(page(), "cards").get(page());
                    require(Map.class.cast(field(cards, "textures").get(cards)).isEmpty(), "Revocation left the post texture cached");
                    capture("forward-revoked.png");
                }
                forwardPassed = true;
                advance(Step.DONE);
            }
            default -> throw new IllegalStateException("Unexpected forward fixture step " + step);
        }
    }

    private void captureFeed(Post post) throws Exception {
        if (!feedReady()) return;
        var rows = List.class.cast(call(page(), "rows"));
        int pad = pad();
        int top = number(page(), "listHeaderHeight") + pad;
        int viewHeight = number(page(), "contentViewHeight");
        int scroll = number(page(), "scrollOffset");
        require(rows.size() >= 2 && number(page(), "contentHeight") > viewHeight,
                "Expected a scrollable feed with multiple posts");
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            var view = PostView.class.cast(call(row, "view"));
            if (!post.id().equals(view.post().id())) {
                top += number(row, "height") + pad;
                continue;
            }
            require(i > 0 && view.likeCount() > 0 && !view.likers().isEmpty() && view.recentComments().size() == 2
                    && view.recentComments().contains(forwardComment), "Feed lacks the expected discussion or liker preview");
            verifyForwardReply(view.recentComments().stream().filter(comment -> comment.replyTo() != null)
                    .findFirst().orElseThrow());
            int composerEnd = top + number(row, "composerTop") + number(page(), "controlHeight");
            boolean boundary = step == Step.CAPTURE_FEED_BOUNDARY;
            int wanted = boundary ? Math.max(0, top - 3 * pad - number(page(), "controlHeight"))
                    : Math.max(0, composerEnd + pad - viewHeight);
            wanted = Math.min(wanted, number(page(), "maxScroll"));
            if (scroll != wanted) {
                call(PhonePage.class, page(), "setScrollOffset", int.class, wanted);
                require(number(page(), "scrollOffset") == wanted, "Could not frame the feed screenshot");
                PhoneScreenTarget.markDirty();
                stepFrame = frame;
                return;
            }
            var cards = field(page(), "cards").get(page());
            if (top + number(row, "imageTop") < scroll + viewHeight
                    && top + number(row, "imageTop") + number(row, "imageHeight") > scroll
                    && Map.class.cast(field(cards, "textures").get(cards)).isEmpty()) return;
            capture(boundary ? FEED_BOUNDARY_SHOT : FEED_DISCUSSION_SHOT);
            advance(boundary ? Step.CAPTURE_FEED_DISCUSSION : Step.REVOKE_FORWARD);
            return;
        }
        throw new IllegalStateException("Forwarded post is missing from the screenshot feed");
    }

    private void verifyForwardReply(Comment reply) {
        require(reply.author().equals(SpaceSubject.player(alice ? peer : self)) && reply.text().equals(FORWARD_REPLY)
                && new ReplyTarget(forwardComment.id(), author).equals(reply.replyTo()),
                "Wrong author, text or target in directed reply: " + reply);
    }

    private static int actionX(Object card, String action) throws Exception {
        return pad() + number(call(call(card, "actions"), action), "center");
    }

    private void verifyTimeline() throws Exception {
        List<Post> actual = feedPosts();
        require(field(page(), "nextCursor").getLong(page()) == 0,
                "fixture feed paginated; cannot count every publish");
        require(actual.size() == expected.size() && new HashSet<>(actual).equals(new HashSet<>(expected.values())),
                "feed contains missing, duplicate or unexpected posts: " + actual + " expected " + expected.values());
        note(step.name() + "Timeline", actual);
    }

    private List<Post> feedPosts() throws Exception {
        Object value = field(page(), "posts").get(page());
        if (!(value instanceof List<?> posts)) throw new IllegalStateException("feed posts are missing");
        return posts.stream()
                .map(PostView.class::cast).map(PostView::post).filter(post -> author.equals(post.author())).toList();
    }

    private Post currentRow() throws Exception {
        if (handoff == null || handoff.post() == null) return null;
        return feedPosts().stream().filter(post -> post.id().equals(handoff.post().id())).findFirst().orElse(null);
    }

    private boolean feedReady() throws Exception {
        if (!pageName().equals("FeedPage")) return false;
        Object feed = page();
        String status = String.class.cast(field(feed, "status").get(feed));
        require(status.isEmpty(), "feed request failed: " + status);
        return field(feed, "loadedPages").getInt(feed) > 0 && !field(feed, "loading").getBoolean(feed)
                && !field(feed, "refresh").getBoolean(feed) && !field(feed, "refreshing").getBoolean(feed);
    }

    private void openDetail() throws Exception {
        int pad = pad();
        int top = number(page(), "listHeaderHeight") + pad;
        for (Object row : List.class.cast(call(page(), "rows"))) {
            PostView view = PostView.class.cast(call(row, "view"));
            if (view.post().id().equals(handoff.post().id())) {
                contentClick(actionX(row, "comments"), top + number(row, "actionTop") + 2, "open published post detail");
                return;
            }
            top += number(row, "height") + pad;
        }
        throw new IllegalStateException("published card has no feed layout");
    }

    private void clickVoice() throws Exception {
        Object card = field(page(), "card").get(page());
        contentClick(center(), pad() + number(card, "imageTop") + number(page(), "controlHeight") / 2.0,
                "play published voice");
    }

    private boolean playing(String observation) throws Exception {
        State state = player.stateFor(voiceRef);
        require(state != State.FAILED, "product player failed for " + voiceRef + "; see client audio log");
        if (state != State.PLAYING || player.positionMillis() <= 0) return false;
        Object session = field(player, "session").get(player);
        Object handle = field(session, "handle").get(session);
        clip = Clip.class.cast(field(handle, "clip").get(handle));
        int frames = clip.getFrameLength();
        int decodedBytes = frames * clip.getFormat().getFrameSize();
        require(frames == SAMPLE_FRAMES && decodedBytes == SAMPLE_FRAMES * 2 && clip.isOpen(),
                "unexpected decoded Clip geometry: frames=" + frames + " bytes=" + decodedBytes);
        note(observation, Map.of("mediaId", voiceRef.messageId(), "durationMillis", voiceRef.durationMillis(),
                "decodedFrames", frames, "decodedBytes", decodedBytes, "state", state, "positionMillis", player.positionMillis()));
        return true;
    }

    private boolean playbackEnded(String observation) {
        State state = player.stateFor(voiceRef);
        require(state != State.FAILED, "voice playback failed before its natural end: " + voiceRef);
        if (state != State.IDLE || clip.isOpen()) return false;
        note(observation, Map.of("state", state, "positionMillis", player.positionMillis(), "clipOpen", false));
        return true;
    }

    private void startRecording(Minecraft mc) throws Exception {
        if (pcm == null) preparePcm();
        addFile("inputs/microphone.pcm");
        var sample = new SampleMic(Files.readAllBytes(output.resolve("inputs/microphone.pcm")));
        mic = sample;
        Class<?> providerType = Class.forName(PlayerVoiceRecorder.class.getName() + "$LineProvider");
        Object provider = Proxy.newProxyInstance(providerType.getClassLoader(), new Class<?>[]{providerType},
                (proxy, method, args) -> {
                    require(method.getName().equals("open"), "unexpected recorder input method: " + method);
                    return sample.line();
                });
        var constructor = PlayerVoiceRecorder.class.getDeclaredConstructor(providerType, Consumer.class);
        constructor.setAccessible(true);
        Consumer<Runnable> dispatch = mc::execute;
        field(page(), "recorder").set(page(), constructor.newInstance(provider, dispatch));
        editorClick("record", "start recording");
        require(captureState().equals("RECORDING"), "record button did not start capture: " + status());
    }

    private static final class SampleMic {
        private final byte[] pcm;
        private final CountDownLatch closed = new CountDownLatch(1);
        private volatile boolean open;
        private volatile boolean drained;
        private volatile long closedAt;
        private int offset;

        SampleMic(byte[] pcm) { this.pcm = pcm; }

        TargetDataLine line() {
            return TargetDataLine.class.cast(Proxy.newProxyInstance(TargetDataLine.class.getClassLoader(),
                    new Class<?>[]{TargetDataLine.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "open" -> { open = true; yield null; }
                        case "start", "stop" -> null;
                        case "isOpen" -> open;
                        case "close" -> {
                            open = false;
                            closedAt = System.nanoTime();
                            closed.countDown();
                            yield null;
                        }
                        case "read" -> read(byte[].class.cast(args[0]), Integer.class.cast(args[1]), Integer.class.cast(args[2]));
                        default -> throw new UnsupportedOperationException(method.toString());
                    }));
        }

        private int read(byte[] target, int start, int size) throws InterruptedException {
            int count = Math.min(size, pcm.length - offset);
            if (count == 0) {
                drained = true;
                require(closed.await(20, TimeUnit.SECONDS), "recorder did not close the fixture microphone");
                return -1;
            }
            System.arraycopy(pcm, offset, target, start, count);
            offset += count;
            return count;
        }

        boolean closedAndSettled() {
            return closedAt != 0 && System.nanoTime() - closedAt >= TimeUnit.MILLISECONDS.toNanos(250);
        }
    }

    private boolean recordingReady() throws Exception {
        require(captureState().equals("RECORDING") && status().isEmpty(), "capture stopped early: " + status());
        return mic.drained;
    }

    private Map<String, Object> verifyVoice(byte[] wav, VoiceMessageRef ref) {
        var info = VoiceAudioInfo.parseWav(wav);
        require(info.durationMillis() == 3000 && info.sampleRate() == SAMPLE_RATE
                && info.channels() == 1 && info.bitsPerSample() == 16 && info.pcmLength() == SAMPLE_FRAMES * 2
                && ref.durationMillis() == info.durationMillis() && ref.byteSize() == wav.length
                && ref.contentHash().equals(hash(wav)), "voice bytes or metadata differ from fixed sample");
        if (alice) require(Arrays.equals(pcm, Arrays.copyOfRange(wav, info.pcmOffset(), info.pcmOffset() + info.pcmLength())),
                "recorded PCM differs from fixture microphone input");
        return Map.of("reference", ref, "wavBytes", wav.length, "decodedPcmBytes", info.pcmLength(), "rate", info.sampleRate());
    }

    private Map<String, Object> chooseFile(Path file) throws Exception {
        Object editor = page();
        expectPage("ComposePostPage");
        Field pathSelector = field(editor, "localImagePath");
        require(pathSelector.get(editor) == null, "draft already has a fixture path selector");
        var requests = new ArrayList<String>();
        Path selected = file == null ? null : file.toAbsolutePath().normalize();
        require(selected == null || selected.startsWith(output.toAbsolutePath().normalize().resolve("inputs"))
                && Files.isRegularFile(selected), "file choice must refer to an isolated fixture input");
        Function<String, Path> choose = title -> {
            requests.add(title);
            return selected;
        };
        pathSelector.set(editor, choose);
        try {
            editorClick("local",
                    file == null ? "choose local file and cancel" : "choose local " + file.getFileName());
        } finally {
            pathSelector.set(editor, null);
        }
        require(requests.equals(List.of(I18n.get("gui.huhutalk.space.choose_local"))),
                "local file button did not request a path exactly once: " + requests);
        return Map.of("title", requests.getFirst(), "choice", file == null ? "cancel" : file.getFileName().toString());
    }

    private void checkOriginalImage(String action) throws Exception {
        require(Arrays.equals(selected, prepared(MediaKind.IMAGE))
                && firstPreview == call(draftPhotos().getFirst(), "texture") && body().value().equals(scene.body()),
                action + " changed the existing draft");
    }

    private void prepareImages() throws IOException {
        Files.createDirectories(output.resolve("inputs"));
        firstImage = source("inputs/first.png", "png", 800, 450, Color.RED);
        secondImage = source("inputs/replacement.jpg", "jpg", 600, 900, Color.BLUE);
        oversizedImage = source("inputs/oversized.png", "png", 4097, 16, Color.GREEN);
        note("sourceFiles", List.of(firstImage, secondImage, oversizedImage));
        addFile(firstImage.file());
        addFile(secondImage.file());
        addFile(oversizedImage.file());
    }

    private void preparePcm() throws IOException {
        Files.createDirectories(output.resolve("inputs"));
        var samples = ByteBuffer.allocate(SAMPLE_FRAMES * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < SAMPLE_FRAMES; i++) {
            samples.putShort((short) Math.round(3000 * Math.sin(2 * Math.PI * 440 * i / SAMPLE_RATE)));
        }
        Files.write(output.resolve("inputs/microphone.pcm"), samples.array());
        pcm = samples.array();
    }

    private Source source(String file, String type, int width, int height, Color color) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(width / 8, height / 8, width / 4, height / 4);
        } finally {
            graphics.dispose();
        }
        require(ImageIO.write(image, type, output.resolve(file).toFile()), "missing source image encoder for " + type);
        return new Source(file, width, height, hash(Files.readAllBytes(output.resolve(file))));
    }

    private static BufferedImage decodeImage(byte[] bytes) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        require(image != null, "image bytes did not decode");
        return image;
    }

    private static Map<String, Object> imageInfo(byte[] bytes) throws IOException {
        var image = decodeImage(bytes);
        return Map.of("width", image.getWidth(), "height", image.getHeight(), "bytes", bytes.length, "sha256", hash(bytes));
    }

    private static Map<String, Object> verifyImport(byte[] bytes, int w, int h, Color expected) throws IOException {
        ArchiveAssetStore.validatePngBytes(bytes);
        var image = decodeImage(bytes);
        require(image.getWidth() == w && image.getHeight() == h, "local import normalization dimensions differ");
        var centerColor = new Color(image.getRGB(w / 2, h / 2));
        require(Math.abs(centerColor.getRed() - expected.getRed()) <= 5
                && Math.abs(centerColor.getGreen() - expected.getGreen()) <= 5
                && Math.abs(centerColor.getBlue() - expected.getBlue()) <= 5, "wrong imported image pixels: " + centerColor);
        return Map.of("width", w, "height", h, "bytes", bytes.length, "sha256", hash(bytes));
    }

    private static String hash(byte[] bytes) { return VoiceUploadProtocol.sha256Hex(bytes); }

    private void editBody(Minecraft mc, String text) throws Exception {
        editorClick("body", "edit draft body");
        require(mc.screen instanceof PhoneTextCaptureScreen, "draft text capture did not open");
        var editor = mc.screen;
        for (char ch : text.toCharArray()) require(editor.charTyped(ch, 0), "draft text rejected " + ch);
        require(editor.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null && body().value().equals(text),
                "draft body was not committed");
    }

    private static PhoneTextArea body() throws Exception {
        return PhoneTextArea.class.cast(field(page(), "body").get(page()));
    }

    private static Object attachment() throws Exception { return field(page(), "attachment").get(page()); }
    private static String captureState() throws Exception { return field(page(), "capture").get(page()).toString(); }
    private static String status() throws Exception { return field(page(), "status").get(page()).toString(); }

    private static List<?> draftPhotos() throws Exception {
        return List.class.cast(field(page(), "photos").get(page()));
    }

    private static byte[] prepared(MediaKind kind) throws Exception {
        if (kind == MediaKind.IMAGE) {
            var photos = draftPhotos();
            require(photos.size() == 1 && call(photos.getFirst(), "texture") != null,
                    "expected one local photo with a preview");
            return byte[].class.cast(call(photos.getFirst(), "bytes"));
        }
        Object media = attachment();
        require(media != null && call(media, "kind") == kind, "editor did not attach " + kind + "; status=" + status());
        if (kind != MediaKind.VOICE) require(field(page(), "preview").get(page()) != null, "editor has no image texture");
        return byte[].class.cast(call(media, "bytes"));
    }

    private void tab(PhoneOverlay.Tab tab) throws Exception {
        int slot = (PhoneOverlay.getPhoneWidth() - 16) / 3;
        int height = Integer.class.cast(call(PhoneOverlay.class, null, "bottomNavH"));
        int raise = Integer.class.cast(call(PhoneOverlay.class, null, "navRaise"));
        click(8 + slot * (tab.ordinal() + .5), PhoneOverlay.getStatusBarHeight() + PhoneOverlay.getPhoneHeight()
                - raise - height / 2.0, "switch to " + tab);
        require(PhoneOverlay.getActiveTab() == tab, "tab touch did not select " + tab);
    }

    private void editorClick(String part, String action) throws Exception {
        boxClick(call(call(page(), "editorLayout"), part), action);
    }

    private void boxClick(Object box, String action) throws Exception {
        contentClick(number(box, "x") + number(box, "width") / 2.0,
                middleY(box), action);
    }

    private static double middleY(Object box) throws Exception {
        return number(box, "y") + number(box, "height") / 2.0;
    }

    private void revealPreview() throws Exception {
        var layout = call(page(), "editorLayout");
        Object preview = call(layout, "preview");
        if (preview == null) preview = List.class.cast(call(layout, "photos")).getFirst();
        reveal(middleY(preview), "show draft preview");
    }

    private void top(boolean right, String action) throws Exception {
        click(right ? PhoneOverlay.getPhoneWidth() - pad() : pad(),
                PhoneOverlay.getStatusBarHeight() + number(page(), "contentTop") / 2.0, action);
    }

    private void back() { click(1, PhoneOverlay.getStatusBarHeight() + 2, "back"); }

    private void contentClick(double x, double y, String action) throws Exception {
        click(x, contentTop() + reveal(y, action), action);
    }

    private double reveal(double logical, String action) throws Exception {
        int view = number(page(), "contentViewHeight");
        double shown = logical - number(page(), "scrollOffset");
        if (shown < 0 || shown >= view) {
            double speed = Double.class.cast(call(page(), "scrollSpeed"));
            double x = center();
            double y = contentTop() + 2;
            touches.add(new Touch("scroll for " + action, pageName(), x, y, frame));
            int renderedY = Integer.class.cast(staticField(PhoneOverlay.class, "renderedPhoneY"));
            require(PhoneOverlay.handleMouseScroll(PhoneOverlay.getPhoneX() + x, renderedY + y, (view / 2.0 - shown) / speed),
                    "scroll touch was rejected: " + action);
            shown = logical - number(page(), "scrollOffset");
        }
        require(shown >= 0 && shown < view, "target outside phone content: " + action);
        return shown;
    }

    private void click(double x, double y, String action) {
        require(PhoneOverlay.isFloatingScreen() && x >= 0 && x < PhoneOverlay.getPhoneWidth()
                && y >= 0 && y < PhoneOverlay.getStatusBarHeight() + PhoneOverlay.getPhoneHeight(), "invalid phone touch: " + action);
        touches.add(new Touch(action, pageName(), x, y, frame));
        NoMaidPlayerChatUiAcceptanceDriver.click(x, y, action);
    }

    private double center() { return PhoneOverlay.getPhoneWidth() / 2.0; }
    private static int pad() throws Exception { return number(page(), "pad"); }
    private static int contentTop() throws Exception { return PhoneOverlay.getStatusBarHeight() + number(page(), "contentTop"); }

    private static boolean phoneReady() throws Exception {
        return staticField(PhoneOverlay.class, "transTween") == null
                && !Boolean.TRUE.equals(staticField(PhoneOverlay.class, "launchActive"))
                && staticField(PhoneOverlay.class, "containerAnim").toString().equals("IDLE");
    }

    private static Object page() { return PhoneOverlay.getCurrentPage(); }
    private static String pageName() { return page() == null ? "none" : page().getClass().getSimpleName(); }
    private static void expectPage(String name) { require(pageName().equals(name), "expected " + name + ", got " + pageName()); }
    private static int number(Object target, String name) throws Exception { return Integer.class.cast(call(target, name)); }
    private static boolean flag(Object target, String name) throws Exception { return Boolean.TRUE.equals(call(target, name)); }

    private static Field field(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (var member : type.getDeclaredFields()) {
                if (member.getName().equals(name)) {
                    member.setAccessible(true);
                    return member;
                }
            }
        }
        throw new NoSuchFieldException(target.getClass().getSimpleName() + "." + name);
    }

    private static Object call(Object target, String name) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (var member : type.getDeclaredMethods()) {
                if (member.getName().equals(name) && member.getParameterCount() == 0) {
                    member.setAccessible(true);
                    return member.invoke(target);
                }
            }
        }
        throw new NoSuchMethodException(target.getClass().getSimpleName() + "." + name);
    }

    private static Object call(Class<?> owner, Object target, String name) throws Exception {
        var member = owner.getDeclaredMethod(name);
        member.setAccessible(true);
        return member.invoke(target);
    }

    private static Object call(Class<?> owner, Object target, String name, Class<?> argument, Object value) throws Exception {
        var member = owner.getDeclaredMethod(name, argument);
        member.setAccessible(true);
        return member.invoke(target, value);
    }

    private void advance(Step next) {
        step = next;
        stepAt = System.nanoTime();
        stepFrame = frame;
    }

    private void note(String key, Object value) {
        observations.computeIfAbsent(scene, ignored -> new LinkedHashMap<>()).put(key, value);
    }

    private void addFile(String file) { files.computeIfAbsent(scene, ignored -> new ArrayList<>()).add(file); }

    private void save(String file, byte[] bytes) throws IOException {
        Files.write(output.resolve(file), bytes);
        addFile(file);
    }

    private void capture(String file) {
        require(pendingShot == null, "overlapping screenshot requests");
        pendingShot = file;
        addFile(file);
    }

    private void screenshot(Minecraft mc, String file) throws IOException {
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image != null, "screenshot unavailable");
            image.writeToFile(output.resolve(file));
            require(Files.size(output.resolve(file)) > 0, "empty screenshot " + file);
            shots.put(file, new Shot(pageName(), image.getWidth(), image.getHeight(), mc.getWindow().getGuiScale(), frame));
        }
    }

    private Path otherOutput() { return output.resolveSibling(alice ? "bob" : "alice"); }

    private static void signal(Path path, Handoff value) throws IOException {
        writeSignal(path, JSON.toJson(value));
    }

    private static void signalForwardOpened(Path path, ForwardOpened value) throws IOException {
        writeSignal(path, JSON.toJson(value));
    }

    private static void writeSignal(Path path, String json) throws IOException {
        Path pending = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(pending, json);
        Files.move(pending, path, StandardCopyOption.ATOMIC_MOVE);
    }

    private void finish(Minecraft mc, Throwable error) {
        finished = true;
        try {
            if (error != null) {
                note("failure", error.toString());
                error.printStackTrace(System.err);
                try {
                    screenshot(mc, "failure.png");
                    addFile("failure.png");
                } catch (Exception shotError) {
                    note("failureScreenshot", shotError.toString());
                }
            }
            var report = new LinkedHashMap<String, Object>();
            report.put("role", role);
            report.put("self", self);
            report.put("peer", peer);
            report.put("scene", scene);
            report.put("step", step);
            report.put("page", pageName());
            report.put("inputs", List.of("Alice: isolated file path or cancellation supplied at the draft's path selector",
                    "Alice: sticker import supplies the path selection result without automating the OS file dialog",
                    "Alice: isolated PCM file supplied at PlayerVoiceRecorder.LineProvider/TargetDataLine"));
            report.put("checks", observations);
            report.put("sceneOutcomes", outcomes);
            report.put("touches", touches);
            report.put("screenshots", shots);
            Files.writeString(output.resolve("space-media-observations.json"), JSON.toJson(report));
            var checks = new LinkedHashMap<String, Object>();
            receipt(checks, Scene.IMPORT, "import");
            receipt(checks, Scene.STICKER, "sticker");
            receipt(checks, Scene.VOICE, alice ? "record" : "playback");
            if (forwardPassed) checks.put(role.toLowerCase(Locale.ROOT) + "-space-forward", Map.of("status", "passed",
                    "evidence", alice ? List.of("forward-sent.png") : List.of("forward-opened.png", "forward-revoked.png")));
            if (replyChecked) checks.put(role.toLowerCase(Locale.ROOT) + "-space-directed-reply", Map.of("status", "passed",
                    "evidence", alice ? List.of("space-media-observations.json")
                            : List.of("forward-reply-target.png", "forward-reply-readback.png")));
            if (shots.containsKey(FEED_BOUNDARY_SHOT) && shots.containsKey(FEED_DISCUSSION_SHOT)) {
                checks.put("alice-space-inline-feed", Map.of("status", "passed",
                        "evidence", List.of(FEED_BOUNDARY_SHOT, FEED_DISCUSSION_SHOT)));
            }
            Files.writeString(output.resolve("acceptance.json"), JSON.toJson(
                    Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks)));
        } catch (Exception receiptError) {
            System.err.println("Could not save space media receipt: " + receiptError);
        } finally {
            mc.stop();
        }
    }

    private void receipt(Map<String, Object> checks, Scene check, String suffix) {
        var evidence = new ArrayList<String>();
        evidence.add("space-media-observations.json");
        evidence.addAll(files.getOrDefault(check, List.of()));
        if (check == Scene.VOICE) evidence.addAll(files.getOrDefault(Scene.PRIVATE, List.of()));
        evidence.removeIf(file -> !Files.isRegularFile(output.resolve(file)));
        String outcome = outcomes.getOrDefault(check, "Stopped at " + scene + "/" + step);
        if (check == Scene.VOICE && "passed".equals(outcome)) {
            outcome = outcomes.getOrDefault(Scene.PRIVATE, "Private voice check stopped at " + step);
        }
        checks.put(role.toLowerCase(Locale.ROOT) + "-space-" + suffix,
                Map.of("status", "passed".equals(outcome) ? "passed" : "failed", "reason", outcome, "evidence", evidence));
    }
}
