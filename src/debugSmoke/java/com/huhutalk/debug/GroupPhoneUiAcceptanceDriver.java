package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneGrid;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.voice.CallEndSnapshot;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.init.HuhuTalkItems;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.network.GroupVideoPayloads;
import com.huhutalk.network.GroupItemPayloads;
import com.huhutalk.network.GroupItemPayloads.State;
import com.huhutalk.network.GroupItemPayloads.TransferResult;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.phone.pages.ConversationArchivePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.AutonomySnapshot;
import com.huhutalk.common.chat.GroupChat.AutonomySource;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.network.ConversationArchivePayloads.Read;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.FileTransferPage;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.GroupItemPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.MessageListPage;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import org.lwjgl.glfw.GLFW;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class GroupPhoneUiAcceptanceDriver {
    private static final String PROFILE = "group-phone-ui";
    private static final String MOTION_CHECK = "group-composer-panel-motion";
    private static final String FIRST_MAID = "酒狐";
    private static final String SECOND_MAID = "禾苗";
    private static final String INCOMING = "野餐篮准备好了。";
    private static final UUID OFFLINE_PLAYER = UUID.fromString("d7c983f3-a889-4c3a-959a-a82762ce0e40");
    private static final String PROFILE_NAME = "Field Explorer";
    private static final String PROFILE_SIGNATURE = "Photos from the overworld";
    private static final String CONTACT_NICKNAME = "Trail Partner";
    private static final String MEDIA_CAPTION = "Photo from the picnic trail";
    private static final int ITEM_SLOT = 8;
    private static final long STEP_TIMEOUT = Duration.ofSeconds(45).toNanos();
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static LiveAnimation liveAnimation;
    private static final List<String> MENU_FRAMES = new ArrayList<>();
    private static final List<String> PICKER_FRAMES = new ArrayList<>();
    private static final String LIVE_ANIMATION = "group-live-message-animation";
    private static final String COVER_ANIMATION = "group-covered-playback";
    private static final String MENU_ANIMATION = "group-member-menu-animation";
    private static final String PICKER_ANIMATION = "group-member-picker-animation";

    private static final List<String> CHECKS = List.of("inbox-menu", "create-picker", "group-chat",
            "group-settings", "group-avatar-gestures", "recipient-picker", "group-file-home",
            "self-profile-cover", "profile-cover-drawer", "profile-model-drag", "profile-settings-navigation",
            "group-avatar-drawer", "maid-single-settings",
            "profile-album-edit", "contact-photo-entries", "contact-local-nickname", "group-mention-escape",
            "group-autonomy", "group-text-profile", "g03-idle-quota-settings", GroupPhoneSponsorSourceScenario.CHECK, "group-archive-navigation", "group-media-inline", "private-media-layout",
            "group-voice-connected", "group-voice-selected-roster", "group-voice-resume-session",
            "group-voice-terminal-return", "group-video-selected-order", "group-video-no-duplicate-resume",
            "group-video-terminal-return", "group-file-delivery", "group-player-invite", "group-player-file-claim", MOTION_CHECK, LIVE_ANIMATION, COVER_ANIMATION, MENU_ANIMATION, PICKER_ANIMATION);
    private static final List<EntityMaid> FIXTURE_MAIDS = new ArrayList<>();
    private static final Map<String, Object> PASSED = new LinkedHashMap<>();

    private static final boolean LEGACY_CREATE = Boolean.getBoolean("huhutalk.acceptanceLegacyGroupCreate");
    private static final boolean DIRECTOR_VISUAL = Boolean.getBoolean("huhutalk.acceptanceDirectorVisual");
    private static final String DIRECTOR_VISUAL_CHECK = "group-director-visual";
    private static CompletableFuture<com.huhutalk.core.social.DirectorVisualSmokeAccess.Scene> directorVisual;
    private static final boolean GROUP_SETTINGS_ONLY = Boolean.getBoolean("huhutalk.acceptancePerGroupSettings");
    private static GroupPhonePerGroupSettingsScenario settingsScenario;
    private static final boolean SPACE_SETTINGS_ONLY = Boolean.getBoolean("huhutalk.acceptanceSpaceSettingsOnly");
    private static final GroupPhoneLegacyCreationScenario LEGACY_SCENARIO = new GroupPhoneLegacyCreationScenario();

    private enum Step {
        DIRECTOR_VISUAL_SETUP, DIRECTOR_LONG_START, DIRECTOR_LONG_END, DIRECTOR_OPEN_STICKER,
        DIRECTOR_STICKER, DIRECTOR_VISUAL_DONE,
        LEGACY_CREATE,
        SETUP, OPEN_PHONE, OPEN_TALK, SELF_PROFILE, SELF_EDIT, SELF_COVER, COVER_DRAWER_CHANGE, COVER_CAPTURES, COVER_SELECT,
        PROFILE_CAPTURE, COVER_DRAWER_OPEN, COVER_DRAWER_VIEW, COVER_DRAWER_SAVE, PROFILE_DRAG_CLOSE, PROFILE_DRAG, PROFILE_ROTATION, PROFILE_SETTINGS, PROFILE_SETTINGS_BACK,
        ALBUM_OPEN, ALBUM_WAIT, ALBUM_DELETE, ALBUM_REMOVED, OFFLINE_CONTACT, OFFLINE_SETTINGS, OFFLINE_NICKNAME,
        OFFLINE_NICKNAME_CLEAR, OFFLINE_BACK, OPEN_MENU, OPEN_NEARBY, BACK_TO_MENU, CREATE_PICKER, CREATE_PICKER_CLICK,
        SELECT_CONTACTS, CREATE_GROUP, CHAT_READY, CHAT_AVATAR, MAID_SEED, MAID_PREVIEWS, MAID_SPACE_ENTRY, MAID_SETTINGS,
        MAID_ALBUM_ENTRY, MAID_CONTACT_BACK, CHAT_PROFILE_BACK,
        TYPE_MENTION, SELECT_MENTION, EDIT_MENTION_DRAFT, SEND_MESSAGE, CHAT_CAPTURE, LIVE_ANIMATION, OPEN_SETTINGS, SETTINGS_CAPTURE,
        GROUP_AVATAR_CHANGE, GROUP_AVATAR_CHOOSE, GROUP_AVATAR_GALLERY, GROUP_AVATAR_SELECT, GROUP_AVATAR_WAIT,
        GROUP_AVATAR_OPEN_DRAWER, GROUP_AVATAR_VIEW, GROUP_AVATAR_SAVE,
        PREVIEW_HOLD, PREVIEW_CANCEL, PREVIEW_RELEASE, PREVIEW_MENU_BACK, PREVIEW_TAP, PREVIEW_PROFILE_BACK,
        OPEN_MEMBERS, SEARCH_MEMBERS, MEMBER_TAP, MEMBER_PROFILE_BACK, COLLAPSE_MEMBERS,
        AUTONOMY_INITIAL, AUTONOMY_EDIT, AUTONOMY_SAVED, AUTONOMY_EXIT, AUTONOMY_BACK,
        AUTONOMY_REOPENED, AUTONOMY_RESTORE, AUTONOMY_RESTORED,
        TEXT_MANAGE, TEXT_OPEN, TEXT_INITIAL, TEXT_EDIT, TEXT_SAVED, TEXT_EXIT, TEXT_BACK, TEXT_REOPENED,
        TEXT_RESTORE, TEXT_RESTORED, PARTICIPATION_SETTINGS, TEXT_DONE, TEXT_OVERVIEW, IDLE_QUOTA, SPONSOR_SOURCE, IDLE_QUOTA_DONE,
        OPEN_ARCHIVE, ARCHIVE_SEARCH_BODY, ARCHIVE_SEARCH_AUTHOR, ARCHIVE_OPEN_RESULT, ARCHIVE_SELECT_RESULT, ARCHIVE_FOCUS, ARCHIVE_HOLD,
        ARCHIVE_RELEASE, ARCHIVE_SEND, ARCHIVE_DELIVERED, ARCHIVE_REJECT_FOREIGN, ARCHIVE_FOREIGN_REJECTED,
        ARCHIVE_RETURN, ARCHIVE_RETURNED, ARCHIVE_SETTINGS_RETURN, BACK_TO_CHAT,
        GROUP_PANEL_MOTION, OPEN_ATTACHMENTS, OPEN_GROUP_VOICE, GROUP_VOICE_SELECT, GROUP_VOICE_DIAL, GROUP_VOICE_CONNECTED, GROUP_VOICE_MINIMIZE, GROUP_VOICE_MINIMIZED, GROUP_VOICE_RESUMED, GROUP_VOICE_HANGUP, GROUP_VOICE_ENDED, OPEN_ITEM_TOOL, PICK_ITEM, OPEN_RECIPIENTS, SEARCH_RECIPIENTS, SELECT_RECIPIENT,
        RECIPIENT_CAPTURE, APPLY_RECIPIENT, FILE_HOME_CAPTURE, FILE_SEND, FILE_OPEN, FILE_DETAIL, FILE_CLAIMED, FILE_REOPENED,
        MEDIA_SEND, MEDIA_INLINE, MEDIA_ORIGINAL,
        STICKER_SEND, STICKER_INLINE, PLAYER_MEDIA_OPEN, PLAYER_MEDIA_INLINE, MAID_MEDIA_INLINE, SPACE_PARTICIPATION, SPACE_TIMING, WORLD_BUDGET, PLAYER_INVITE, PLAYER_FILE, PLAYER_FILE_UNAVAILABLE, SPACE_FORWARD, PRIVATE_FILE, PRIVATE_SPACE_FORWARD, SPACE_PARTICIPATION_RESULTS, SPACE_REMINDER_COMPOSER, SPACE_SMART_TIMING, SPACE_RANDOM_LIKE, SPACE_MODEL_SOURCE,
        PER_GROUP_SETTINGS, VIDEO_SETUP, VIDEO_CHAT, VIDEO_TOOL, VIDEO_PICKER, VIDEO_CONFIRM, VIDEO_DIAL, VIDEO_JOINED,
        VIDEO_MINIMIZE, VIDEO_MINIMIZED, VIDEO_RESUMED, VIDEO_ENDED
    }

    private record Fixture(Actor first, Actor second) {}
    private record Shot(IPhonePage page, String file, Map<String, ?> details) {}

    private static Step step = Step.SETUP;
    private static long stepSince = System.nanoTime();
    private static boolean finished;
    private static GroupVideoScenario videoScenario;
    private static GroupPhoneInviteScenario inviteScenario;
    private static GroupPhonePrivateAttachmentsScenario privateAttachments;
    private static CompletableFuture<GroupPhoneInviteScenario> invitePreparation;
    private static GroupPhoneSpaceParticipationScenario participationScenario;
    private static java.util.concurrent.CompletableFuture<GroupPhoneSpaceParticipationFixtureServer> participationPreparation;
    private static GroupPhoneSpaceParticipationScenario.Results participationResults;
    private static GroupPhoneSpaceSmartTimingScenario smartTiming;
    private static GroupPhoneSpaceModelSourceScenario modelSource;
    private static GroupPhoneReminderComposerScenario reminderComposer;
    private static GroupPhoneSpaceTimingScenario timingScenario;
    private static GroupPhoneWorldBudgetScenario worldBudget;
    private static GroupPhoneSpaceForwardScenario forwardScenario;
    private static GroupPhonePrivateSpaceForwardScenario privateForwardScenario;
    private static GroupPhoneIdleQuotaSettingsScenario idleQuota;
    private static volatile GroupPhoneSponsorSourceScenario.Fixture sponsorFixture;
    private static GroupPhoneSponsorSourceScenario sponsorSource;
    private static boolean phoneLayerRendered;
    private static boolean phoneRenderedLastFrame;
    private static Throwable tickFailure;
    private static GroupPanelMotion panelMotion;
    private static Shot shot;
    private static int stableShotFrames;
    private static CompletableFuture<Fixture> setup;
    private static CompletableFuture<Message> incoming;
    private static Fixture fixture;
    private static final AutonomyProfile AUTONOMY_DEFAULT = new AutonomyProfile(30, false, 0);
    private static final AutonomyProfile AUTONOMY_OVERRIDE = new AutonomyProfile(35, true, 1);
    private static final TextProfile TEXT_DEFAULT = new TextProfile(0, 1);
    private static final TextProfile TEXT_OVERRIDE = new TextProfile(5, 3);
    private static Group group;
    private static long beforeFileSequence;
    private static Message sentFile;
    private static GroupChatPage fileSourceChat;
    private static CompletableFuture<FileInventory> fileInventory;

    private record FileInventory(boolean senderSlotEmpty, int firstBread, int secondBread) {}
    record FileBubble(int x, int y, String status) {}
    private static Request sent;
    private static Quote mentionQuote;
    private static GroupChatPage groupSettings;
    private static GroupPhoneParticipationSettingsScenario participationSettings;
    private static GroupChatPage voiceReturnChat;
    private static UUID voiceGroup;
    private static long voiceDialFrame;
    private static UUID voiceCall;
    private static List<Member> voiceRoster;
    private static int voicePacketBaseline;
    private static long voiceJoinedAt, voiceBeforeMinimize, voiceMinimizedElapsed;
    private static TerminalRender terminalRender;
    private static CompletableFuture<Map<String, Map<String, Object>>> voiceEligibility;
    private static final List<Map<String, Object>> VOICE_OUTGOING = new CopyOnWriteArrayList<>();
    private static final List<Map<String, Object>> VOICE_SNAPSHOTS = new CopyOnWriteArrayList<>();
    private static String groupAvatarPhoto;
    private static byte[] expectedGroupAvatar;
    private static List<String> galleryBeforeAvatarSave;
    private static ConversationArchivePage archivePage;
    private static ConversationArchive.Page archiveSearchBefore;
    private static ConversationArchive.Page authorSearch;
    private static Read archiveRead;
    private static int archiveScroll;
    private static CompletableFuture<Void> mediaUpload;
    private static byte[] groupPhoto;
    private static byte[] groupSticker;
    private static CompletableFuture<?> playerPhoto;
    private static final String ARCHIVE_REPLY = "Reply from archive navigation";
    private static final String FOREIGN_REPLY = "Archive quote across group scopes";
    private static long shakeStarted;
    private static NativeHold nativeHold;
    private static Object previewTarget;
    private static CompletableFuture<S2CSpacePacket.Result> maidSeed;
    private static int maidPhotos;
    private static long nextMaidSeed;
    private static float initialYaw;
    private static float releasedYaw;
    private static long coverViewRotationAt;
    private static int galleryCount;
    private static boolean maidFeatured;
    private static final String OVERVIEW_CLASS = "com.huhutalk.phone.pages.ProfileOverviewPage";

    private GroupPhoneUiAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onJoin(EntityJoinLevelEvent event) {
        if (!enabled() || !(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof EntityMaid maid)) return;
        var server = level.getServer();
        if (!server.isDedicatedServer() && world(server).equals(expectedWorld()) && !FIXTURE_MAIDS.contains(maid)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onTick(ClientTickEvent.Post event) {
        if (!enabled() || finished || tickFailure != null) return;
        var mc = Minecraft.getInstance();
        try {
            if (nativeHold != null) nativeHold.observe(mc);
            if (System.nanoTime() - stepSince >= STEP_TIMEOUT) {
                throw new IllegalStateException("Timed out waiting for " + step
                        + (videoScenario == null ? "" : videoScenario.diagnostics()));
            }
            var server = mc.getSingleplayerServer();
            if (shot != null || mc.player == null || mc.level == null || server == null
                    || !world(server).equals(expectedWorld())) return;
            if (step == Step.SPONSOR_SOURCE && mc.screen != null) {
                sponsorSource.enterLimit(mc);
                return;
            }
            if (step == Step.WORLD_BUDGET && mc.screen != null) {
                worldBudget.enterLimit(mc);
                return;
            }
            if (step == Step.PER_GROUP_SETTINGS && settingsScenario != null && settingsScenario.settingsTextEditing()
                    && mc.screen instanceof PhoneTextCaptureScreen) {
                tick(mc);
                return;
            }
            if (step == Step.PER_GROUP_SETTINGS && settingsScenario != null && settingsScenario.paymentEditing()
                    && mc.screen instanceof PhoneTextCaptureScreen) {
                settingsScenario.typePaymentInput(mc);
                return;
            }
            if (step != Step.SETUP && mc.screen != null) return;
            if (step != Step.SETUP && step != Step.OPEN_PHONE && !phoneReady()) return;
            tick(mc);
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            tickFailure = failure;
        }
    }

    @SubscribeEvent
    public static void onHudRender(RenderGuiEvent.Post event) {
        if (enabled() && !finished && PhoneOverlay.isFloatingScreen()) {
            phoneLayerRendered = true;
        }
    }

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Post event) {
        if (!enabled() || finished) return;
        phoneRenderedLastFrame = phoneLayerRendered;
        phoneLayerRendered = false;
        var mc = Minecraft.getInstance();
        if (tickFailure != null) {
            finish(mc, tickFailure);
            return;
        }
        if (shot == null && step != Step.GROUP_PANEL_MOTION && step != Step.GROUP_VOICE_ENDED && step != Step.VIDEO_ENDED
                && step != Step.LIVE_ANIMATION && step != Step.PREVIEW_MENU_BACK && step != Step.PREVIEW_TAP
                && step != Step.VIDEO_PICKER && step != Step.VIDEO_DIAL) return;
        try {
            if (phoneRenderedLastFrame) {
                switch (step) {
                    case LIVE_ANIMATION -> {
                        if (shot != null) break;
                        if (liveAnimation.frame(mc)) {
                            liveAnimation.restore();
                            liveAnimation = null;
                            advance(Step.OPEN_SETTINGS);
                        }
                        return;
                    }
                    case PREVIEW_MENU_BACK, PREVIEW_TAP -> observeMenuFrame(mc);
                    case VIDEO_PICKER, VIDEO_DIAL -> observePickerFrame(mc);
                    default -> { }
                }
            }
            if (shot == null && step != Step.VIDEO_ENDED && step != Step.GROUP_PANEL_MOTION
                    && step != Step.GROUP_VOICE_ENDED) return;
            if (step == Step.VIDEO_ENDED) {
                if (phoneRenderedLastFrame && videoScenario.frame()) {
                    var missing = CHECKS.stream().filter(check -> !PASSED.containsKey(check)).toList();
                    require(missing.isEmpty(), "Group phone UI did not complete these checks: " + missing);
                    finish(mc, null);
                }
                return;
            }
            if (step == Step.GROUP_VOICE_ENDED) {
                if (phoneRenderedLastFrame) observeVoiceEnd();
                return;
            }
            if (step == Step.GROUP_PANEL_MOTION) {
                if (mc.screen == null && phoneReady() && panelMotion != null && panelMotion.frame(mc)) {
                    panelMotion = null;
                    advance(Step.OPEN_ATTACHMENTS);
                }
                return;
            }
            if (!phoneReady()) {
                stableShotFrames = 0;
                return;
            }
            require(mc.screen == null && PhoneOverlay.isFloatingScreen()
                    && PhoneOverlay.getCurrentPage() == shot.page(), "Phone page changed before screenshot");
            if (++stableShotFrames < 2) return;
            saveShot(mc, shot);
            shot = null;
            stepSince = System.nanoTime();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            finish(mc, failure);
        }
    }

    private static boolean phoneReady() throws ReflectiveOperationException {
        // Only wait for animations that gate input on the phone itself.
        return phoneRenderedLastFrame && PhoneOverlay.isFloatingScreen()
                && PlayerIncomingCallUi.fullscreen() == null
                && field(PhoneOverlay.class, null, "containerTween", Object.class) == null
                && field(PhoneOverlay.class, null, "transTween", Object.class) == null
                && !field(PhoneOverlay.class, null, "launchActive", Boolean.class);
    }

    private static void tick(Minecraft mc) throws IOException, ReflectiveOperationException {
        var page = PhoneOverlay.getCurrentPage();
        switch (step) {
            case SETUP -> {
                if (mc.screen != null || !GroupChatPage.available()) return;
                var server = mc.getSingleplayerServer();
                if (setup == null) {
                    UUID owner = mc.player.getUUID();
                    setup = CompletableFuture.supplyAsync(() -> prepare(server.getPlayerList().getPlayer(owner)), server);
                }
                if (!setup.isDone()) return;
                fixture = setup.join();
                Files.createDirectories(output());
                int guiScale = GROUP_SETTINGS_ONLY
                        ? Integer.getInteger("huhutalk.acceptancePerGroupGuiScale", 2) : 2;
                mc.options.guiScale().set(guiScale);
                mc.options.fov().set(70);
                mc.options.hideGui = false;
                mc.getWindow().setWindowed(1920, 1200);
                method(Minecraft.class, "resizeDisplay").invoke(mc);
                mc.player.setXRot(0);
                require(PhotoLibrary.saveToGallery(fixturePhoto(5)) != null, "Could not prepare in-game cover photo");
                advance(Step.OPEN_PHONE);
            }
            case OPEN_PHONE -> {
                // The isolated world's first phone session should start on the normal desktop.
                if (page != null && !(page instanceof MainPage)) PhoneOverlay.resetForNewWorld();
                if (!PhoneOverlay.isFloatingScreen()) KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                advance(Step.OPEN_TALK);
            }
            case OPEN_TALK -> {
                if (!(page instanceof MainPage)) return;
                if (DIRECTOR_VISUAL) {
                    advance(Step.DIRECTOR_VISUAL_SETUP);
                    return;
                }
                if (GROUP_SETTINGS_ONLY) {
                    settingsScenario = new GroupPhonePerGroupSettingsScenario(fixture.first(), fixture.second());
                    advance(Step.PER_GROUP_SETTINGS);
                    return;
                }
                if (SPACE_SETTINGS_ONLY) {
                    participationScenario = new GroupPhoneSpaceParticipationScenario();
                    advance(Step.SPACE_PARTICIPATION);
                    return;
                }
                var icon = MainPage.appIconCenterScreen(MainPage.SLOT_TALK);
                require(icon != null, "HuhuTalk desktop icon is missing");
                clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                require(PhoneOverlay.getCurrentPage() instanceof MessageListPage,
                        "HuhuTalk desktop icon did not open the inbox");
                advance(LEGACY_CREATE ? Step.LEGACY_CREATE : Step.SELF_PROFILE);
            }
            case DIRECTOR_VISUAL_SETUP -> {
                if (directorVisual == null) {
                    var input = Path.of(System.getenv("HUHUTALK_DIRECTOR_REPLAY_FILE"));
                    var transcript = new ArrayList<String>();
                    for (var entry : JsonParser.parseString(Files.readString(input)).getAsJsonArray()) {
                        transcript.add(entry.getAsString());
                    }
                    var entry = com.huhutalk.client.PlayerStickerCatalog.list(true).getFirst();
                    try (var bytes = mc.getResourceManager().getResourceOrThrow(entry.loc()).open()) {
                        groupSticker = bytes.readAllBytes();
                    }
                    var server = mc.getSingleplayerServer();
                    UUID owner = mc.player.getUUID();
                    directorVisual = CompletableFuture.supplyAsync(() -> {
                        try {
                            return com.huhutalk.core.social.DirectorVisualSmokeAccess.prepare(
                                    server.getPlayerList().getPlayer(owner), List.copyOf(FIXTURE_MAIDS), transcript, groupSticker);
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    }, server);
                }
                if (!directorVisual.isDone()) return;
                openVisualGroup(directorVisual.join().replayGroup());
                advance(Step.DIRECTOR_LONG_START);
            }
            case DIRECTOR_LONG_START, DIRECTOR_LONG_END -> {
                if (!(page instanceof GroupChatPage chat) || !field(chat, "historyLoaded", Boolean.class)) return;
                for (var row : directorVisual.join().replay()) {
                    if (!hasMessage(chat, row)) return;
                }
                var message = directorVisual.join().replay().getLast();
                boolean start = step == Step.DIRECTOR_LONG_START;
                captureDirectorReply(chat, message, start);
                advance(start ? Step.DIRECTOR_LONG_END : Step.DIRECTOR_OPEN_STICKER);
            }
            case DIRECTOR_OPEN_STICKER -> {
                openVisualGroup(directorVisual.join().stickerGroup());
                advance(Step.DIRECTOR_STICKER);
            }
            case DIRECTOR_STICKER -> {
                if (!(page instanceof GroupChatPage chat)) return;
                var scene = directorVisual.join();
                if (!hasMessage(chat, scene.sticker()) || groupImagePoint(chat, MessageType.STICKER, groupSticker, "",
                        scene.sticker()) == null) return;
                capture(chat, "director-maid-sticker", Map.of("sender", scene.sticker().sender(),
                        "sequence", scene.sticker().sequence(), "attachment", scene.sticker().attachment(),
                        "usedEvents", scene.usedEvents()));
                advance(Step.DIRECTOR_VISUAL_DONE);
            }
            case DIRECTOR_VISUAL_DONE -> finish(mc, null);
            case PER_GROUP_SETTINGS -> {
                if (!settingsScenario.tick(mc, page)) return;
                markPassed(GroupPhonePerGroupSettingsScenario.CHECK, GroupPhonePerGroupSettingsScenario.SHOTS);
                finish(mc, null);
            }
            case LEGACY_CREATE -> {
                if (!LEGACY_SCENARIO.tick(mc, fixture.first())) return;
                markPassed(GroupPhoneLegacyCreationScenario.CHECK, GroupPhoneLegacyCreationScenario.SHOTS);
                finish(mc, null);
            }
            case SELF_PROFILE -> {
                if (!(page instanceof MessageListPage inbox) || !SpaceClient.profileAlbumAvailable()) return;
                click(7, layout(inbox, "topBarHeight") / 2);
                requirePage("SelfProfilePage");
                advance(Step.SELF_EDIT);
            }
            case SELF_EDIT -> {
                PhonePage profile = requirePage("SelfProfilePage");
                if (profileView(profile) == null) return;
                int pad = layout(profile, "pad");
                int control = layout(profile, "controlHeight");
                if (!field(profile, "editing", Boolean.class)) {
                    clickContent(profile, width() * 3 / 4, layout(profile, "cardTop") + pad);
                    require(field(profile, "editing", Boolean.class), "Profile editor did not open");
                    return;
                }
                clickContent(profile, width() / 2, pad + 3);
                searchFor(mc, PROFILE_NAME);
                clickContent(profile, width() / 2, layout(profile, "signatureTop") + 3);
                searchFor(mc, PROFILE_SIGNATURE);
                clickContent(profile, width() / 2, layout(profile, "editActions") + control / 2);
                advance(Step.SELF_COVER);
            }
            case SELF_COVER -> {
                PhonePage profile = requirePage("SelfProfilePage");
                var view = profileView(profile);
                if (view == null || !view.details().name().equals(PROFILE_NAME)) return;
                require(view.details().signature().equals(PROFILE_SIGNATURE), "Signature did not persist");
                clickContent(profile, layout(profile, "pad") + 3, layout(profile, "pad") + 3);
                requireDrawer(profile, "coverDrawer", "open");
                capture(profile, "cover-drawer-change", Map.of("coverExists", false));
                advance(Step.COVER_DRAWER_CHANGE);
            }
            case COVER_DRAWER_CHANGE -> {
                PhonePage profile = requirePage("SelfProfilePage");
                if (!drawerReady(profile, "coverDrawer")) return;
                clickDrawerRow(profile, "controlHeight", 0);
                requirePage("ProfileAlbumPage");
                advance(Step.COVER_CAPTURES);
            }
            case COVER_CAPTURES -> {
                PhonePage picker = requirePage("ProfileAlbumPage");
                if (profileView(picker) == null) return;
                clickContent(picker, width() / 2, layout(picker, "pad") + layout(picker, "step")
                        + layout(picker, "controlHeight") / 2);
                require(!field(picker, "gallery", List.class).isEmpty(), "In-game photo picker is empty");
                advance(Step.COVER_SELECT);
            }
            case COVER_SELECT -> {
                PhonePage picker = requirePage("ProfileAlbumPage");
                int edge = layout(picker, "tile") / 2;
                clickContent(picker, layout(picker, "pad") + edge, layout(picker, "galleryTop") + edge);
                advance(Step.PROFILE_CAPTURE);
            }
            case PROFILE_CAPTURE -> {
                if (!page.getClass().getSimpleName().equals("SelfProfilePage")) return;
                PhonePage profile = requirePage("SelfProfilePage");
                var view = profileView(profile);
                if (view == null || view.details().cover() == null || pictureCount(profile) < 1) return;
                require(view.details().name().equals(PROFILE_NAME) && view.details().signature().equals(PROFILE_SIGNATURE),
                        "Profile text was lost after changing the cover");
                require(field(profile, "model", Object.class) != null, "Player model was not rendered");
                int modelWidth = layout(profile, "modelWidth");
                int modelSize = layout(profile, "modelSize");
                require(modelWidth * 4 <= width() && modelWidth * 5 >= width() && modelSize < modelWidth,
                        "Model is not contained in the left quarter of the card");
                require(Math.abs(layout(profile, "coverHeight") * 4 - layout(profile, "contentViewHeight")) <= 3,
                        "Cover height is not one quarter of the viewport");
                capture(profile, "self-profile-cover", Map.of("name", view.details().name(),
                        "cover", view.details().cover(), "modelWidth", modelWidth, "modelSize", modelSize));
                advance(Step.COVER_DRAWER_OPEN);
            }
            case COVER_DRAWER_OPEN -> {
                PhonePage profile = requirePage("SelfProfilePage");
                clickContent(profile, width() / 2, layout(profile, "pad"));
                requireDrawer(profile, "coverDrawer", "open");
                advance(Step.COVER_DRAWER_VIEW);
            }
            case COVER_DRAWER_VIEW -> {
                PhonePage profile = requirePage("SelfProfilePage");
                if (!drawerReady(profile, "coverDrawer")) return;
                clickDrawerRow(profile, "controlHeight", 1);
                requireDrawer(profile, "coverDrawer", "viewing");
                coverViewRotationAt = field(profile, "rotationAt", Long.class);
                capture(profile, "cover-drawer-view", Map.of("viewing", true));
                advance(Step.COVER_DRAWER_SAVE);
            }
            case COVER_DRAWER_SAVE -> {
                PhonePage profile = requirePage("SelfProfilePage");
                require(field(profile, "rotationAt", Long.class) == coverViewRotationAt,
                        "The player model was rendered while viewing the cover image");
                back();
                galleryCount = PhotoLibrary.listGallery().size();
                clickDrawerRow(profile, "controlHeight", 2);
                advance(Step.PROFILE_DRAG_CLOSE);
            }
            case PROFILE_DRAG_CLOSE -> {
                PhonePage profile = requirePage("SelfProfilePage");
                if (PhotoLibrary.listGallery().size() <= galleryCount) return;
                markPassed("profile-cover-drawer", List.of("cover-drawer-change", "cover-drawer-view"));
                requireDrawer(profile, "coverDrawer", "open");
                back();
                advance(Step.PROFILE_DRAG);
            }
            case PROFILE_DRAG -> {
                PhonePage profile = requirePage("SelfProfilePage");
                Object drawer = field(profile, "coverDrawer", Object.class);
                if ((Boolean) method(drawer.getClass(), "active").invoke(drawer)) return;
                initialYaw = field(profile, "yaw", Float.class);
                pressAtContent(profile, layout(profile, "modelWidth") / 2, layout(profile, "cardTop") + 10);
                method(PhoneOverlay.class, "moveCursor", float.class, float.class).invoke(null, 23f, 5f);
                releasePrimary();
                float yaw = field(profile, "yaw", Float.class);
                require(PhoneOverlay.getCurrentPage() == profile && yaw != initialYaw, "Dragging did not rotate the profile model");
                releasedYaw = yaw;
                require(!field(profile, "rotatingByMouse", Boolean.class), "Drag release did not restore automatic model motion");
                capture(profile, "profile-model-drag", Map.of("initialYaw", initialYaw, "rotatedYaw", yaw));
                advance(Step.PROFILE_ROTATION);
            }
            case PROFILE_ROTATION -> {
                PhonePage profile = requirePage("SelfProfilePage");
                if (System.nanoTime() - stepSince < Duration.ofMillis(500).toNanos()) return;
                float yaw = field(profile, "yaw", Float.class);
                require(yaw != releasedYaw, "Model did not resume automatic rotation");
                capture(profile, "profile-model-auto", Map.of("releasedYaw", releasedYaw, "automaticYaw", yaw));
                advance(Step.PROFILE_SETTINGS);
            }
            case PROFILE_SETTINGS -> {
                PhonePage profile = requirePage("SelfProfilePage");
                if (!PASSED.containsKey("profile-settings-gear")) {
                    capture(profile, "profile-settings-gear", Map.of("entry", "self-profile", "labelRetained", true));
                    return;
                }
                clickContent(profile, width() / 4, layout(profile, "settingsY") + layout(profile, "controlHeight") / 2);
                require(PhoneOverlay.isSettingsDrawer(PhoneOverlay.getCurrentPage()), "Profile settings did not open the existing drawer");
                capture(requirePage("SettingsPage"), "profile-settings-navigation", Map.of("entry", "self-profile"));
                advance(Step.PROFILE_SETTINGS_BACK);
            }
            case PROFILE_SETTINGS_BACK -> {
                back();
                requirePage("SelfProfilePage");
                advance(Step.ALBUM_OPEN);
            }
            case ALBUM_OPEN -> {
                PhonePage profile = requirePage("SelfProfilePage");
                int albumY = layout(profile, "albumTop") + layout(profile, "controlHeight") / 2;
                clickProfileEntry(profile, albumY, layout(profile, "settingsY") - layout(profile, "pad"));
                if (!"ProfileAlbumPage".equals(PhoneOverlay.getCurrentPage().getClass().getSimpleName())) return;
                advance(Step.ALBUM_WAIT);
            }
            case ALBUM_WAIT -> {
                PhonePage album = requirePage("ProfileAlbumPage");
                var view = profileView(album);
                if (view == null || view.photos().isEmpty() || pictureCount(album) == 0) return;
                int edge = layout(album, "tile") / 2;
                clickContent(album, layout(album, "pad") + edge, layout(album, "galleryTop") + edge);
                require(field(album, "selected", UUID.class) != null, "Album photo did not open");
                capture(album, "profile-album-view", Map.of("photos", view.photos().size()));
                advance(Step.ALBUM_DELETE);
            }
            case ALBUM_DELETE -> {
                PhonePage album = requirePage("ProfileAlbumPage");
                int y = layout(album, "controlsTop") + layout(album, "step") + layout(album, "controlHeight") / 2;
                y -= layout(album, "scrollOffset");
                if (y >= layout(album, "contentViewHeight")) {
                    scroll(album, 0, layout(album, "contentViewHeight"), -1);
                    return;
                }
                clickContent(album, width() / 2, y);
                clickContent(album, width() / 2, y);
                advance(Step.ALBUM_REMOVED);
            }
            case ALBUM_REMOVED -> {
                PhonePage album = requirePage("ProfileAlbumPage");
                var view = profileView(album);
                if (view == null || !view.photos().isEmpty()) return;
                require(view.details().cover() == null, "Deleting the album photo did not clear the cover");
                capture(album, "profile-album-delete", Map.of("remainingPhotos", 0));
                advance(Step.OFFLINE_CONTACT);
            }
            case OFFLINE_CONTACT -> {
                if ("ProfileAlbumPage".equals(page.getClass().getSimpleName())) {
                    back();
                    return;
                }
                PhonePage profile = requirePage("SelfProfilePage");
                click(width() - 5, layout(profile, "topBarHeight") / 2);
                requirePage("MessageListPage");
                require(mc.getConnection().getPlayerInfo(OFFLINE_PLAYER) == null, "Offline fixture unexpectedly logged in");
                var constructor = Class.forName("com.huhutalk.phone.pages.ContactInfoPage")
                        .asSubclass(PhonePage.class).getDeclaredConstructor(SpaceSubject.class, String.class);
                constructor.setAccessible(true);
                PhoneOverlay.pushPage(constructor.newInstance(SpaceSubject.player(OFFLINE_PLAYER), "Offline explorer"));
                advance(Step.OFFLINE_SETTINGS);
            }
            case OFFLINE_SETTINGS -> {
                PhonePage info = requirePage("ContactInfoPage");
                if (profileView(info) == null) return;
                require(profileView(info).details().name().isEmpty(), "Offline fixture unexpectedly has a public name override");
                click(width() - 5, layout(info, "topBarHeight") / 2);
                requirePage("ContactSettingsPage");
                advance(Step.OFFLINE_NICKNAME);
            }
            case OFFLINE_NICKNAME -> {
                PhonePage settings = requirePage("ContactSettingsPage");
                if (!field(settings, "editingNickname", Boolean.class)) {
                    openNickname(settings);
                    return;
                }
                clickContent(settings, width() / 2, layout(settings, "pad") + 3);
                searchFor(mc, CONTACT_NICKNAME);
                clickContent(settings, width() / 2, layout(settings, "nicknameActionsTop") + 3);
                require(NotificationManager.playerDisplayName(OFFLINE_PLAYER, "Offline explorer").equals(CONTACT_NICKNAME),
                        "Offline contact nickname was not applied");
                capture(settings, "offline-contact-nickname", Map.of("nickname", CONTACT_NICKNAME));
                advance(Step.OFFLINE_NICKNAME_CLEAR);
            }
            case OFFLINE_NICKNAME_CLEAR -> {
                PhonePage settings = requirePage("ContactSettingsPage");
                openNickname(settings);
                clickContent(settings, width() / 2, layout(settings, "nicknameActionsTop")
                        + layout(settings, "controlHeight") + layout(settings, "pad") + 3);
                require(NotificationManager.playerDisplayName(OFFLINE_PLAYER, "Offline explorer").equals("Offline explorer"),
                        "Clearing the nickname did not restore the contact name");
                capture(settings, "offline-contact-nickname-cleared", Map.of("nickname", ""));
                advance(Step.OFFLINE_BACK);
            }
            case OFFLINE_BACK -> {
                if ("ContactSettingsPage".equals(page.getClass().getSimpleName())) {
                    back();
                    requirePage("ContactInfoPage");
                    return;
                }
                if ("ContactInfoPage".equals(page.getClass().getSimpleName())) {
                    if (profileView((PhonePage) page) == null) return;
                    require(profileView((PhonePage) page).details().name().isEmpty(), "Nickname changed the public profile");
                    back();
                    return;
                }
                requirePage("MessageListPage");
                advance(Step.OPEN_MENU);
            }
            case OPEN_MENU -> {
                if (!(page instanceof MessageListPage inbox)) return;
                int bar = layout(inbox, "topBarHeight");
                click(width() - bar / 2, bar / 2);
                require(field(field(inbox, "createMenu", Object.class), "open", Boolean.class), "Inbox plus did not open the group menu");
                capture(inbox, "inbox-menu", Map.of("entries", List.of(
                        Component.translatable("gui.huhutalk.group_chat.create").getString(),
                        Component.translatable("gui.huhutalk.group_chat.nearby").getString())));
                advance(Step.OPEN_NEARBY);
            }
            case OPEN_NEARBY -> {
                if (!(page instanceof MessageListPage inbox)) return;
                Object menu = field(inbox, "createMenu", Object.class);
                if (field(menu, "visible", Object.class) == null || field(menu, "tween", Object.class) != null) return;
                clickContent(inbox, width() - layout(inbox, "menuWidth") / 2, 3 * layout(inbox, "menuRowHeight") / 2);
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage nearby
                        && field(nearby, "view", Enum.class).name().equals("NEARBY"),
                        "Second menu entry did not open nearby group creation");
                advance(Step.BACK_TO_MENU);
            }
            case BACK_TO_MENU -> {
                int y = PhoneOverlay.getStatusBarHeight() + 2;
                PhoneOverlay.handlePhoneLocalMouse(2, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_PRESS);
                PhoneOverlay.handlePhoneLocalMouse(2, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_RELEASE);
                require(PhoneOverlay.getCurrentPage() instanceof MessageListPage, "Back did not return to the inbox");
                advance(Step.CREATE_PICKER);
            }
            case CREATE_PICKER -> {
                if (!(page instanceof MessageListPage inbox)) return;
                int bar = layout(inbox, "topBarHeight");
                click(width() - bar / 2, bar / 2);
                require(field(field(inbox, "createMenu", Object.class), "open", Boolean.class), "Inbox plus did not reopen the group menu");
                advance(Step.CREATE_PICKER_CLICK);
            }
            case CREATE_PICKER_CLICK -> {
                if (!(page instanceof MessageListPage inbox)) return;
                Object menu = field(inbox, "createMenu", Object.class);
                if (field(menu, "visible", Object.class) == null || field(menu, "tween", Object.class) != null) return;
                clickContent(inbox, width() - layout(inbox, "menuWidth") / 2, layout(inbox, "menuRowHeight") / 2);
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage picker
                        && field(picker, "view", Enum.class).name().equals("CONTACT_CREATE"),
                        "Create menu entry did not open the group contact picker");
                advance(Step.SELECT_CONTACTS);
            }
            case SELECT_CONTACTS -> {
                if (!(page instanceof GroupChatPage picker)) return;
                var candidates = members(picker, "visibleCandidates");
                int first = indexOf(candidates, fixture.first());
                int second = indexOf(candidates, fixture.second());
                if (first < 0 || second < 0) return;
                clickRow(picker, "rowsTop", first);
                clickRow(picker, "rowsTop", second);
                require(field(picker, "selected", Set.class).equals(Set.of(fixture.first(), fixture.second())),
                        "Contact picker did not keep both selections");
                capture(picker, "create-picker", Map.of("selected", List.of(FIRST_MAID, SECOND_MAID)));
                advance(Step.CREATE_GROUP);
            }
            case CREATE_GROUP -> {
                if (!(page instanceof GroupChatPage picker) || field(picker, "pending", Request.class) != null) return;
                clickContent(picker, width() / 2,
                        layout(picker, "contentViewHeight") - layout(picker, "pad") - layout(picker, "rowHeight") / 2);
                var request = field(picker, "pending", Request.class);
                require(request != null && request.action() == Action.CREATE_FROM_CONTACTS,
                        "Create button did not submit the selected contacts");
                advance(Step.CHAT_READY);
            }
            case CHAT_READY -> {
                if (!(page instanceof GroupChatPage chat) || !field(chat, "historyLoaded", Boolean.class)
                        || !field(chat, "optionsLoaded", Boolean.class)) return;
                group = field(chat, "group", Group.class);
                require(group.members().size() == 3 && group.member(fixture.first()) != null
                        && group.member(fixture.second()) != null
                        && group.member(Actor.player(mc.player.getUUID())) != null,
                        "The created group does not contain the player and both selected maids");
                var server = mc.getSingleplayerServer();
                UUID id = group.id();
                incoming = CompletableFuture.supplyAsync(() -> {
                    try {
                        return GroupChatService.sendAsMaid(server, FIXTURE_MAIDS.getFirst(), id, UUID.randomUUID(), INCOMING);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }, server);
                advance(Step.CHAT_AVATAR);
            }
            case CHAT_AVATAR -> {
                if (!(page instanceof GroupChatPage chat) || !incoming.isDone() || !hasMessage(chat, incoming.join())
                        || field(chat, "pending", Request.class) != null) return;
                int avatarSize = field(ChatPage.class, null, "AVATAR", Integer.class);
                int left = (int) method(ChatPage.class, "textAvatarLeft", int.class, int.class, boolean.class)
                        .invoke(null, 0, width(), false);
                int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class)
                        .invoke(chat, layout(chat, "contentViewHeight")) + layout(chat, "authorHeight") + avatarSize / 2;
                pressAtContent(chat, left + avatarSize - 1, y);
                var move = method(PhoneOverlay.class, "moveCursor", float.class, float.class);
                move.invoke(null, 2f, 0f);
                move.invoke(null, -2f, 0f);
                releasePrimary();
                require(PhoneOverlay.getCurrentPage() == chat, "Leaving the avatar hitbox opened a profile");
                pressAtContent(chat, left + avatarSize / 2, y);
                move.invoke(null, 5f, 0f);
                releasePrimary();
                require(PhoneOverlay.getCurrentPage() == chat, "Dragging an avatar opened a profile");
                pressAtContent(chat, left + avatarSize / 2, y);
                releasePrimary();
                requireProfile(SpaceSubject.maid(fixture.first().id().toString()));
                advance(Step.MAID_SEED);
            }
            case MAID_SEED -> {
                PhonePage info = requirePage("ContactInfoPage");
                var view = profileView(info);
                if (view == null || System.nanoTime() < nextMaidSeed) return;
                if (maidSeed != null) {
                    if (!maidSeed.isDone()) return;
                    var result = maidSeed.join();
                    require(result instanceof S2CSpacePacket.Profile || result instanceof S2CSpacePacket.Published,
                            "Maid seed write failed: " + result);
                    maidSeed = null;
                }
                if (!view.maidPublishing()) {
                    maidSeed = SpaceClient.setMaidAlbumPublishing(view.subject(), true);
                } else if (maidPhotos < 4) {
                    maidSeed = SpaceClient.publishMaidPhotoPost(view.subject(), SpaceClient.newDraft(),
                            "Maid field photo " + (maidPhotos + 1), fixturePhoto(maidPhotos++), true);
                } else if (!maidFeatured) {
                    if (view.photos().size() != 4) return;
                    var details = view.details();
                    maidSeed = SpaceClient.saveProfile(view.subject(), new ProfileAlbum.Details(
                            details.name(), details.signature(), details.cover(),
                            view.photos().stream().map(ProfileAlbum.Photo::id).toList()));
                    maidFeatured = true;
                } else {
                    advance(Step.MAID_PREVIEWS);
                }
                nextMaidSeed = System.nanoTime() + Duration.ofMillis(700).toNanos();
            }
            case MAID_PREVIEWS -> {
                PhonePage info = requirePage("ContactInfoPage");
                var view = profileView(info);
                if (view == null || view.details().featured().size() < 4
                        || field(Class.forName(OVERVIEW_CLASS), info, "spacePhotos", List.class).size() < 4) return;
                int height = layout(info, "contentViewHeight");
                int wanted = layout(info, "previewsBottom") - 1;
                if (wanted - layout(info, "scrollOffset") >= height) {
                    scroll(info, 0, height, -1);
                    return;
                }
                if (pictureCount(info) < 8) return;
                capture(info, "contact-photo-entries", Map.of("contact", FIRST_MAID, "spacePhotos", 4, "featuredPhotos", 4));
                advance(Step.MAID_SPACE_ENTRY);
            }
            case MAID_SPACE_ENTRY -> {
                if ("AuthorSpacePage".equals(page.getClass().getSimpleName())) {
                    back();
                    requirePage("ContactInfoPage");
                    advance(Step.MAID_ALBUM_ENTRY);
                } else {
                    PhonePage info = requirePage("ContactInfoPage");
                    clickProfileEntry(info, layout(info, "spaceTop") + layout(info, "controlHeight") / 2,
                            layout(info, "contentViewHeight"));
                }
            }
            case MAID_ALBUM_ENTRY -> {
                if ("ProfileAlbumPage".equals(page.getClass().getSimpleName())) {
                    back();
                    requirePage("ContactInfoPage");
                    markPassed("contact-photo-entries", List.of("contact-photo-entries"));
                    advance(Step.MAID_SETTINGS);
                } else {
                    PhonePage info = requirePage("ContactInfoPage");
                    if (profileView(info) == null) return;
                    clickProfileEntry(info, layout(info, "albumTop") + layout(info, "controlHeight") / 2,
                            layout(info, "contentViewHeight"));
                }
            }
            case MAID_SETTINGS -> {
                PhonePage info = requirePage("ContactInfoPage");
                click(width() - 5, layout(info, "topBarHeight") / 2);
                PhonePage settings = requirePage("MaidInfoPage");
                capture(settings, "maid-single-settings", Map.of("entry", "contact-info"));
                advance(Step.MAID_CONTACT_BACK);
            }
            case MAID_CONTACT_BACK -> {
                back();
                requireProfile(SpaceSubject.maid(fixture.first().id().toString()));
                markPassed("maid-single-settings", List.of("maid-single-settings"));
                advance(Step.CHAT_PROFILE_BACK);
            }
            case CHAT_PROFILE_BACK -> {
                back();
                advance(Step.TYPE_MENTION);
            }
            case TYPE_MENTION -> {
                if (!(page instanceof GroupChatPage chat) || !incoming.isDone() || !hasMessage(chat, incoming.join())) return;
                clickComposer(chat, layout(chat, "composerLeft") + layout(chat, "composerWidth") / 2);
                require(mc.screen instanceof PhoneTextCaptureScreen, "Group composer did not open the keyboard");
                require(mc.screen.charTyped('@', 0) && mc.screen == null
                        && field(chat, "mentionStart", Integer.class) == 0, "Typing @ did not open the mention picker");
                capture(chat, "group-mention", Map.of("choices", List.of(FIRST_MAID, SECOND_MAID)));
                advance(Step.SELECT_MENTION);
            }
            case SELECT_MENTION -> {
                if (!(page instanceof GroupChatPage chat)) return;
                selectMention(chat, fixture.first());
                advance(Step.EDIT_MENTION_DRAFT);
            }
            case EDIT_MENTION_DRAFT -> {
                if (!(page instanceof GroupChatPage chat) || field(chat, "pending", Request.class) != null) return;
                exerciseMentionEscape(mc, chat);
                advance(Step.SEND_MESSAGE);
            }
            case SEND_MESSAGE -> {
                if (!(page instanceof GroupChatPage chat)) return;
                editComposerEnd(mc, chat);
                String expected = "note @" + FIRST_MAID + " ok!";
                require(field(chat, "input", PhoneTextArea.class).value().equals(expected),
                        "Refocusing changed the saved draft");
                confirmKeyboard(mc);
                sent = field(chat, "pending", Request.class);
                require(sent != null && sent.action() == Action.SEND_QUOTE && sent.text().equals(expected)
                        && sent.mentions().equals(List.of(new Mention(fixture.first(), "note ".length())))
                        && mentionQuote.id().equals(sent.quoteId()),
                        "Enter did not submit only the surviving mention and the original quote");
                advance(Step.CHAT_CAPTURE);
            }
            case CHAT_CAPTURE -> {
                if (!(page instanceof GroupChatPage chat) || field(chat, "pending", Request.class) != null) return;
                Map<?, ?> messages = field(chat, "messages", Map.class);
                var self = Actor.player(mc.player.getUUID());
                var outgoing = messages.values().stream().filter(Message.class::isInstance).map(Message.class::cast)
                        .filter(message -> message.sender().equals(self) && message.text().equals(sent.text())).findFirst();
                if (outgoing.isEmpty() || field(chat, "renderedThrough", Long.class) < outgoing.get().sequence()) return;
                require(hasMessage(chat, incoming.join()) && field(chat, "historyLoaded", Boolean.class),
                        "Chat history is missing the fixed incoming message");
                require(mentionQuote.equals(outgoing.get().quote()), "Delivered message lost the original quote");
                var viewport = exerciseGroupViewport(chat, incoming.join(), outgoing.get());
                capture(chat, "group-chat", Map.of("viewport", viewport,"group", group.name(), "incoming", incoming.join(),
                        "outgoing", outgoing.get(), "mentions", sent.mentions(), "removedTarget", fixture.second()));
                liveAnimation = new LiveAnimation(chat);
                advance(Step.LIVE_ANIMATION);
            }
            case LIVE_ANIMATION -> { }
            case OPEN_SETTINGS -> {
                if (!(page instanceof GroupChatPage chat)) return;
                click(width() - layout(chat, "rowHeight") / 2, layout(chat, "topBarHeight") / 2);
                if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage settings) || settings == chat) {
                    throw new IllegalStateException("Group settings button did not open the member page");
                }
                groupSettings = settings;
                advance(Step.SETTINGS_CAPTURE);
            }
            case SETTINGS_CAPTURE -> {
                if (!(page instanceof GroupChatPage settings) || !field(settings, "optionsLoaded", Boolean.class)) return;
                var members = field(settings, "group", Group.class).members();
                require(members.size() == 3 && indexOf(members, fixture.first()) >= 0 && indexOf(members, fixture.second()) >= 0,
                        "Settings did not receive the created group's members");
                require(mode(settings, "OVERVIEW") && layout(settings, "previewCount") == 3,
                        "Settings did not open with the compact member preview");
                if (!GroupMediaClient.avatarsAvailable() || field(settings, "avatarRevision", Long.class) < 0) return;
                require(field(settings, "avatarBytes", byte[].class) == null, "New group should start with its default avatar");
                capture(settings, "group-settings", Map.of("preview", members));
                advance(Step.GROUP_AVATAR_CHANGE);
            }
            case GROUP_AVATAR_CHANGE -> {
                PhonePage settings = requirePage("GroupChatPage");
                int avatar = layout(settings, "avatarSize");
                clickContent(settings, layout(settings, "avatarX") + avatar / 2, layout(settings, "avatarY") + avatar / 2);
                requireDrawer(settings, "groupAvatarDrawer", "open");
                capture(settings, "group-avatar-change", Map.of("customAvatar", false));
                advance(Step.GROUP_AVATAR_CHOOSE);
            }
            case GROUP_AVATAR_CHOOSE -> {
                PhonePage settings = requirePage("GroupChatPage");
                if (!drawerReady(settings, "groupAvatarDrawer")) return;
                clickDrawerRow(settings, "settingsRowHeight", 0);
                require(field(settings, "avatarSources", Boolean.class), "Group avatar did not offer photo sources");
                clickContent(settings, width() / 2, layout(settings, "contentViewHeight") - layout(settings, "settingsRowHeight") / 2);
                requirePage("GalleryPage");
                advance(Step.GROUP_AVATAR_GALLERY);
            }
            case GROUP_AVATAR_GALLERY -> {
                PhonePage picker = requirePage("GalleryPage");
                List<?> items = field(picker, "items", List.class);
                if (items.isEmpty()) return;
                String key = String.class.cast(items.getFirst());
                if (PhotoLibrary.getOrLoadTexture(key) == null) return;
                byte[] source = PhotoLibrary.readBytes(key);
                require(source != null && source.length > 0, "The first gallery photo could not be read");
                groupAvatarPhoto = key;
                expectedGroupAvatar = PhotoLibrary.downscalePng(source, 480);
                capture(picker, "group-avatar-gallery", Map.of("photo", key, "gallerySize", items.size()));
                advance(Step.GROUP_AVATAR_SELECT);
            }
            case GROUP_AVATAR_SELECT -> {
                PhonePage picker = requirePage("GalleryPage");
                int index = field(picker, "items", List.class).indexOf(groupAvatarPhoto);
                require(index >= 0, "The displayed gallery photo disappeared before selection");
                int edge = layout(picker, "cellSize") / 2;
                int x = (int) method(picker.getClass(), "cellX", int.class).invoke(picker, index) + edge;
                int y = (int) method(picker.getClass(), "cellY", int.class).invoke(picker, index)
                        - layout(picker, "scrollOffset") + edge;
                clickContent(picker, x, y);
                require(PhoneOverlay.getCurrentPage() == groupSettings, "Gallery selection did not return to the same group settings");
                advance(Step.GROUP_AVATAR_WAIT);
            }
            case GROUP_AVATAR_WAIT -> {
                require(page == groupSettings, "Avatar upload left the group settings");
                byte[] avatar = field(groupSettings, "avatarBytes", byte[].class);
                if (avatar == null || !field(groupSettings, "optionsLoaded", Boolean.class)) return;
                require(Arrays.equals(expectedGroupAvatar, avatar)
                                && field(groupSettings, "groupAvatarTexture", Object.class) != null,
                        "Group settings did not load the selected photo as the avatar");
                capture(groupSettings, "group-avatar-upload", Map.of("group", group.id(), "photo", groupAvatarPhoto,
                        "sha256", VoiceUploadProtocol.sha256Hex(avatar)));
                advance(Step.GROUP_AVATAR_OPEN_DRAWER);
            }
            case GROUP_AVATAR_OPEN_DRAWER -> {
                PhonePage settings = requirePage("GroupChatPage");
                int avatar = layout(settings, "avatarSize");
                clickContent(settings, layout(settings, "avatarX") + avatar / 2, layout(settings, "avatarY") + avatar / 2);
                requireDrawer(settings, "groupAvatarDrawer", "open");
                capture(settings, "group-avatar-drawer", Map.of("customAvatar", true));
                advance(Step.GROUP_AVATAR_VIEW);
            }
            case GROUP_AVATAR_VIEW -> {
                PhonePage settings = requirePage("GroupChatPage");
                if (!drawerReady(settings, "groupAvatarDrawer")) return;
                clickDrawerRow(settings, "settingsRowHeight", 1);
                requireDrawer(settings, "groupAvatarDrawer", "viewing");
                capture(settings, "group-avatar-view", Map.of("viewing", true));
                advance(Step.GROUP_AVATAR_SAVE);
            }
            case GROUP_AVATAR_SAVE -> {
                PhonePage settings = requirePage("GroupChatPage");
                Object drawer = field(settings, "groupAvatarDrawer", Object.class);
                if (field(drawer, "viewing", Boolean.class)) {
                    back();
                    galleryBeforeAvatarSave = PhotoLibrary.listGallery();
                    clickDrawerRow(settings, "settingsRowHeight", 2);
                }
                var saved = PhotoLibrary.listGallery().stream()
                        .filter(key -> !galleryBeforeAvatarSave.contains(key)).toList();
                if (saved.isEmpty()) return;
                require(saved.stream().anyMatch(key -> Arrays.equals(expectedGroupAvatar, PhotoLibrary.readBytes(key))),
                        "Saving the avatar did not add the displayed photo to the gallery");
                back();
                markPassed("group-avatar-drawer", List.of("group-avatar-change", "group-avatar-gallery", "group-avatar-upload",
                        "group-avatar-drawer", "group-avatar-view"));
                advance(Step.PREVIEW_HOLD);
            }
            case PREVIEW_HOLD -> {
                if (PhoneOverlay.hasActiveAnimation() || !(page instanceof GroupChatPage settings) || !phoneReady()) return;
                if (!acquireHold(mc, settings, "group-avatar-gestures")) return;
                pressPreviewHold(settings, "drag");
                advance(Step.PREVIEW_CANCEL);
            }
            case PREVIEW_CANCEL -> {
                var settings = nativeHold.page;
                requirePreviewTarget(settings);
                dragOffAvatar(mc);
                boolean cancelled = holdCancelled();
                nativeHold.facts.put("dragCancelled", cancelled);
                nativeHold.facts.put("dragTotalX", field(PhoneOverlay.class, null, "dragTotalX", Float.class));
                nativeHold.facts.put("dragOwnerRetained", holdOwner() == settings);
                require(cancelled && holdOwner() == settings && field(settings, "heldMember", Object.class) == null,
                        "Preview drag did not cancel the owned hold");
                nativeHold.release("drag");
                boolean untouched = PhoneOverlay.getCurrentPage() == settings
                        && field(settings, "memberMenu", Member.class) == null
                        && holdOwner() == null && !field(PhoneOverlay.class, null, "cursorPressing", Boolean.class);
                nativeHold.facts.put("dragReleaseUntouched", untouched);
                require(untouched, "Cancelled preview release opened a menu or profile");
                pressPreviewHold(settings, "hold");
                shakeStarted = 0;
                advance(Step.PREVIEW_RELEASE);
            }
            case PREVIEW_RELEASE -> {
                var settings = nativeHold.page;
                requirePreviewTarget(settings);
                long started = field(settings, "avatarShakeStarted", Long.class);
                if (started == 0) return;
                if (shakeStarted == 0) {
                    shakeStarted = started;
                    nativeHold.facts.put("feedbackNanos", started);
                }
                require(shakeStarted == started, "Avatar feedback restarted during the same hold");
                if (System.nanoTime() - started < Duration.ofMillis(250).toNanos()) return;
                nativeHold.release("hold");
                require(group.member(fixture.first()).equals(field(settings, "memberMenu", Member.class)),
                        "Member menu did not open for the held avatar after release");
                closeHold(mc, "passed");
                capture(settings, "group-member-hold", Map.of("member", fixture.first()));
                advance(Step.PREVIEW_MENU_BACK);
            }
            case PREVIEW_MENU_BACK -> { }
            case PREVIEW_TAP -> {
                if (!(page instanceof GroupChatPage settings) || !phoneReady()) return;
                Object motion = field(settings, "memberMenuMotion", Object.class);
                if (field(motion, "open", Boolean.class) || field(motion, "tween", Object.class) != null) return;
                if (!MENU_FRAMES.contains("group-member-menu-exit")) return;
                markPassed(MENU_ANIMATION, MENU_FRAMES);
                pressPreview(settings, Actor.player(mc.player.getUUID()));
                releasePrimary();
                requireProfile(SpaceSubject.player(mc.player.getUUID()));
                advance(Step.PREVIEW_PROFILE_BACK);
            }
            case PREVIEW_PROFILE_BACK -> {
                back();
                advance(Step.OPEN_MEMBERS);
            }
            case OPEN_MEMBERS -> {
                if (!(page instanceof GroupChatPage settings) || !field(settings, "optionsLoaded", Boolean.class)) return;
                int x = (layout(settings, "memberLinkX") + width() - layout(settings, "settingsInset")) / 2;
                clickContent(settings, x, layout(settings, "memberHeaderY") + layout(settings, "settingsRowHeight") / 2);
                require(mode(settings, "ALL_MEMBERS") && members(settings, "matchingMembers").size() == 3,
                        "View members did not reveal the full member list");
                advance(Step.SEARCH_MEMBERS);
            }
            case SEARCH_MEMBERS -> {
                if (!(page instanceof GroupChatPage settings)) return;
                int top = layout(settings, "settingsTop");
                clickContent(settings, width() / 2, (top + layout(settings, "settingsListY")) / 2);
                searchFor(mc, FIRST_MAID);
                var matches = members(settings, "matchingMembers");
                require(matches.size() == 1 && indexOf(matches, fixture.first()) == 0,
                        "The full group member list did not filter by search");
                capture(settings, "group-members-search", Map.of("query", FIRST_MAID, "results", matches));
                advance(Step.MEMBER_TAP);
            }
            case MEMBER_TAP -> {
                if (!(page instanceof GroupChatPage settings) || !phoneReady()) return;
                pressAtContent(settings, width() / 2, layout(settings, "settingsListY")
                        + layout(settings, "settingsRowHeight") / 2);
                releasePrimary();
                requireProfile(SpaceSubject.maid(fixture.first().id().toString()));
                capture(requirePage("ContactInfoPage"), "group-member-profile", Map.of("member", fixture.first()));
                advance(Step.MEMBER_PROFILE_BACK);
            }
            case MEMBER_PROFILE_BACK -> {
                back();
                PASSED.put("group-avatar-gestures", Map.of("status", "passed", "evidence", List.of(
                        "group-member-hold.png", "group-member-hold.json",
                        "group-member-profile.png", "group-member-profile.json",
                        "group-avatar-gestures-input.json")));
                advance(Step.COLLAPSE_MEMBERS);
            }
            case COLLAPSE_MEMBERS -> {
                if (!(page instanceof GroupChatPage settings)) return;
                back();
                require(PhoneOverlay.getCurrentPage() == page && mode(settings, "OVERVIEW"),
                        "Back did not return to the compact group settings");
                markPassed("group-settings", List.of("group-settings", "group-members-search"));
                advance(Step.TEXT_MANAGE);
            }
            case TEXT_MANAGE -> {
                if (!(page instanceof GroupChatPage settings) || !mode(settings, "OVERVIEW")) return;
                if (clickGroupSetting(settings, "manage")) advance(Step.TEXT_OPEN);
            }
            case TEXT_OPEN, AUTONOMY_BACK, TEXT_BACK -> {
                if (!(page instanceof GroupChatPage settings) || !mode(settings, "MANAGE")) return;
                if (clickGroupSetting(settings, "scheduling")) {
                    advance(switch (step) {
                        case TEXT_OPEN -> Step.AUTONOMY_INITIAL;
                        case AUTONOMY_BACK -> Step.AUTONOMY_REOPENED;
                        default -> Step.TEXT_REOPENED;
                    });
                }
            }
            case AUTONOMY_INITIAL, AUTONOMY_SAVED, AUTONOMY_REOPENED, AUTONOMY_RESTORED -> {
                if (!(page instanceof GroupChatPage settings)
                        || !"SCHEDULING".equals(field(settings, "view", Enum.class).name())
                        || field(settings, "pendingAutonomy", Object.class) != null) return;
                var snapshot = field(settings, "autonomySnapshot", AutonomySnapshot.class);
                if (snapshot == null) return;
                boolean overridden = step == Step.AUTONOMY_SAVED || step == Step.AUTONOMY_REOPENED;
                var expected = overridden ? AUTONOMY_OVERRIDE : AUTONOMY_DEFAULT;
                var source = overridden ? AutonomySource.GROUP_OVERRIDE : AutonomySource.LEGACY_WORLD;
                require(expected.equals(snapshot.profile()) && source == snapshot.source()
                                && !snapshot.disabled(),
                        "Unexpected applied autonomy at " + step + ": " + snapshot);
                verifyOverride(mc, "groupAutonomyOverrides", overridden ? AUTONOMY_OVERRIDE : null);
                if (layout(settings, "scrollOffset") != 0) {
                    scroll(settings, layout(settings, "rowsTop"), layout(settings, "contentViewHeight"), 1);
                    return;
                }
                String receipt = switch (step) {
                    case AUTONOMY_INITIAL -> "group-autonomy-initial";
                    case AUTONOMY_SAVED -> "group-autonomy-saved";
                    case AUTONOMY_REOPENED -> "group-autonomy-reopened";
                    case AUTONOMY_RESTORED -> "group-autonomy-restored";
                    default -> throw new IllegalStateException("Unexpected autonomy step " + step);
                };
                capture(settings, receipt, Map.of("group", group.id(), "profile", snapshot.profile(),
                        "source", snapshot.source(), "disabled", snapshot.disabled(), "storedOverride", overridden,
                        "entry", "group settings > manage > scheduling"));
                advance(switch (step) {
                    case AUTONOMY_INITIAL -> Step.AUTONOMY_EDIT;
                    case AUTONOMY_SAVED -> Step.AUTONOMY_EXIT;
                    case AUTONOMY_REOPENED -> Step.AUTONOMY_RESTORE;
                    case AUTONOMY_RESTORED -> Step.TEXT_INITIAL;
                    default -> throw new IllegalStateException("Unexpected autonomy step " + step);
                });
            }
            case AUTONOMY_EDIT -> {
                if (!(page instanceof GroupChatPage settings)) return;
                var draft = field(settings, "autonomyDraft", AutonomyProfile.class);
                int pad = layout(settings, "pad");
                int rowWidth = layout(settings, "rowWidth");
                int plus = pad + rowWidth - layout(settings, "textStepperWidth") / 2 - 1;
                if (draft.openingIdleSeconds() < AUTONOMY_OVERRIDE.openingIdleSeconds()) {
                    clickSchedulingRow(settings, 7, plus);
                } else if (!draft.greeting()) {
                    clickSchedulingRow(settings, 8, groupScheduleSwitchCenter(settings));
                } else if (draft.existingMembers() < AUTONOMY_OVERRIDE.existingMembers()) {
                    clickSchedulingRow(settings, 9, plus);
                } else {
                    require(AUTONOMY_OVERRIDE.equals(draft), "Autonomy controls produced " + draft);
                    if (clickSchedulingRow(settings, 10, pad + rowWidth / 4)) advance(Step.AUTONOMY_SAVED);
                }
            }
            case AUTONOMY_EXIT -> {
                back();
                advance(Step.AUTONOMY_BACK);
            }
            case AUTONOMY_RESTORE -> {
                if (!(page instanceof GroupChatPage settings)) return;
                int restore = layout(settings, "pad") + 3 * layout(settings, "rowWidth") / 4;
                if (clickSchedulingRow(settings, 10, restore)) advance(Step.AUTONOMY_RESTORED);
            }
            case TEXT_INITIAL, TEXT_SAVED, TEXT_REOPENED, TEXT_RESTORED -> {
                if (!(page instanceof GroupChatPage settings)
                        || !"SCHEDULING".equals(field(settings, "view", Enum.class).name())
                        || field(settings, "pendingTextScheduling", Object.class) != null
                        || field(settings, "pendingAutonomy", Object.class) != null
                        || field(settings, "autonomySnapshot", AutonomySnapshot.class) == null) return;
                var snapshot = field(settings, "textSnapshot", TextProfileSnapshot.class);
                if (snapshot == null) return;
                boolean overridden = step == Step.TEXT_SAVED || step == Step.TEXT_REOPENED;
                var expected = overridden ? TEXT_OVERRIDE : TEXT_DEFAULT;
                var source = overridden ? TextProfileSource.GROUP_OVERRIDE : TextProfileSource.LEGACY_WORLD;
                require(expected.equals(snapshot.profile()) && source == snapshot.source()
                                && snapshot.disabled() == !overridden,
                        "Unexpected applied text profile at " + step + ": " + snapshot);
                verifyTextOverride(mc, overridden);
                if (!positionScheduling(settings, layout(settings, "autonomyRows"))) return;
                String receipt = switch (step) {
                    case TEXT_INITIAL -> "group-text-profile-initial";
                    case TEXT_SAVED -> "group-text-profile-saved";
                    case TEXT_REOPENED -> "group-text-profile-reopened";
                    case TEXT_RESTORED -> "group-text-profile-restored";
                    default -> throw new IllegalStateException("Unexpected text profile step " + step);
                };
                capture(settings, receipt, Map.of("group", group.id(), "participants", snapshot.profile().participants(),
                        "repliesPerParticipant", snapshot.profile().repliesPerParticipant(),
                        "source", snapshot.source(), "disabled", snapshot.disabled(), "storedOverride", overridden));
                advance(switch (step) {
                    case TEXT_INITIAL -> Step.TEXT_EDIT;
                    case TEXT_SAVED -> Step.TEXT_EXIT;
                    case TEXT_REOPENED -> Step.TEXT_RESTORE;
                    case TEXT_RESTORED -> Step.PARTICIPATION_SETTINGS;
                    default -> throw new IllegalStateException("Unexpected text profile step " + step);
                });
            }
            case TEXT_EDIT -> {
                if (!(page instanceof GroupChatPage settings)) return;
                var draft = field(settings, "textDraft", TextProfile.class);
                int plus = layout(settings, "pad") + layout(settings, "rowWidth")
                        - layout(settings, "textStepperWidth") / 2 - 1;
                if (draft.participants() < TEXT_OVERRIDE.participants()) {
                    clickTextProfileRow(settings, 5, plus);
                } else if (draft.repliesPerParticipant() < TEXT_OVERRIDE.repliesPerParticipant()) {
                    clickTextProfileRow(settings, 6, plus);
                } else {
                    require(TEXT_OVERRIDE.equals(draft), "Text profile steppers produced " + draft);
                    int save = layout(settings, "pad") + layout(settings, "rowWidth") / 4;
                    if (clickTextProfileRow(settings, 7, save)) advance(Step.TEXT_SAVED);
                }
            }
            case TEXT_EXIT -> {
                back();
                advance(Step.TEXT_BACK);
            }
            case TEXT_RESTORE -> {
                if (!(page instanceof GroupChatPage settings)) return;
                int restore = layout(settings, "pad") + 3 * layout(settings, "rowWidth") / 4;
                if (clickTextProfileRow(settings, 7, restore)) advance(Step.TEXT_RESTORED);
            }
            case PARTICIPATION_SETTINGS -> {
                if (participationSettings == null) participationSettings = new GroupPhoneParticipationSettingsScenario(group);
                if (participationSettings.tick(mc, page)) {
                    groupSettings = GroupChatPage.class.cast(page);
                    markPassed("group-ordinary-scope-settings", GroupPhoneParticipationSettingsScenario.ORDINARY_SHOTS);
                    markPassed("group-idle-roster-settings", GroupPhoneParticipationSettingsScenario.IDLE_SHOTS);
                    participationSettings = null;
                    advance(Step.TEXT_DONE);
                }
            }
            case TEXT_DONE -> {
                sponsorSource = new GroupPhoneSponsorSourceScenario(group, sponsorFixture);
                idleQuota = new GroupPhoneIdleQuotaSettingsScenario(group, sponsorSource);
                advance(Step.IDLE_QUOTA);
            }
            case IDLE_QUOTA -> {
                if (!idleQuota.tick(mc, page)) return;
                markPassed("g03-idle-quota-settings", idleQuota.receipts());
                idleQuota.startSponsor();
                advance(Step.SPONSOR_SOURCE);
            }
            case SPONSOR_SOURCE -> {
                if (!idleQuota.tick(mc, page)) return;
                markPassed(GroupPhoneSponsorSourceScenario.CHECK, sponsorSource.receipts());
                advance(Step.IDLE_QUOTA_DONE);
            }
            case IDLE_QUOTA_DONE -> {
                back();
                groupSettings = GroupChatPage.class.cast(PhoneOverlay.getCurrentPage());
                advance(Step.TEXT_OVERVIEW);
            }
            case TEXT_OVERVIEW -> {
                if (!(page instanceof GroupChatPage settings) || !mode(settings, "MANAGE")) return;
                back();
                require(mode(settings, "OVERVIEW"), "Back did not leave group management");
                markPassed("group-text-profile", List.of("group-text-profile-initial", "group-text-profile-saved",
                        "group-text-profile-reopened", "group-text-profile-restored"));
                advance(Step.OPEN_ARCHIVE);
            }
            case OPEN_ARCHIVE -> {
                if (!(page instanceof GroupChatPage settings)) return;
                openArchiveSetting(settings);
                require(PhoneOverlay.getCurrentPage() instanceof ConversationArchivePage, "Settings did not open the archive");
                archivePage = (ConversationArchivePage) PhoneOverlay.getCurrentPage();
                observeArchiveRead("");
                advance(Step.ARCHIVE_SEARCH_BODY);
            }
            case ARCHIVE_SEARCH_BODY -> {
                if (!archiveReady(page)) return;
                typeArchiveQuery(mc, INCOMING.substring(0, 4));
                advance(Step.ARCHIVE_SEARCH_AUTHOR);
            }
            case ARCHIVE_SEARCH_AUTHOR -> {
                if (!archiveReady(page)) return;
                var rows = archiveResults().rows();
                require(rows.stream().anyMatch(row -> row.id().equals(mentionQuote.id())
                        && row.text().equals(INCOMING)), archiveSearchDetails(rows));
                typeArchiveQuery(mc, FIRST_MAID);
                advance(Step.ARCHIVE_OPEN_RESULT);
            }
            case ARCHIVE_OPEN_RESULT -> {
                if (!archiveReady(page)) return;
                authorSearch = archiveResults();
                var rows = authorSearch.rows();
                require(rows.stream().anyMatch(row -> row.id().equals(mentionQuote.id())
                        && row.author().equals(FIRST_MAID)), archiveSearchDetails(rows));
                capture(archivePage, "group-archive-author-search", Map.of("query", archiveRead.query(),
                        "expectedId", mentionQuote.id(), "rows", archiveRowIdentities(rows)));
                advance(Step.ARCHIVE_SELECT_RESULT);
            }
            case ARCHIVE_SELECT_RESULT -> {
                require(page == archivePage && archiveResults() == authorSearch, "Author results changed before selection");
                var archiveLayout = method(ConversationArchivePage.class, "layout").invoke(archivePage);
                for (var bubble : (List<?>) method(archiveLayout.getClass(), "bubbles").invoke(archiveLayout)) {
                    var row = (ConversationArchive.Row) method(bubble.getClass(), "row").invoke(bubble);
                    if (!row.id().equals(mentionQuote.id())) continue;
                    archiveScroll = layout(archivePage, "scrollOffset");
                    clickContent(archivePage, width() / 2, layout(bubble, "top") - archiveScroll
                            + layout(bubble, "height") / 2);
                    advance(Step.ARCHIVE_FOCUS);
                    return;
                }
                throw new IllegalStateException("Original archive result did not have a clickable bubble");
            }
            case ARCHIVE_FOCUS -> {
                if (!(page instanceof GroupChatPage chat) || !field(chat, "historyLoaded", Boolean.class)
                        || field(chat, "centerFocus", Boolean.class)) return;
                require(chat != groupSettings && field(chat, "focusedSequence", Long.class) == incoming.join().sequence()
                        && hasMessage(chat, incoming.join()), "Search did not focus the persisted message on its source page");
                capture(chat, "group-archive-focus", Map.of("message", incoming.join(), "source", mentionQuote.id()));
                advance(Step.ARCHIVE_HOLD);
            }
            case ARCHIVE_HOLD -> {
                if (!(page instanceof GroupChatPage chat) || field(chat, "pending", Request.class) != null) return;
                if (!acquireHold(mc, chat, "group-archive-hold")) return;
                nativeHold.press("hold");
                pressArchiveSource(chat, incoming.join().sequence());
                require(mentionQuote.equals(field(chat, "heldQuote", Quote.class))
                        && field(PhoneOverlay.class, null, "primaryHoldOwner", Object.class) == chat
                        && field(chat, "draftQuote", Quote.class) == null,
                        "The source bubble did not accept the real hold gesture");
                advance(Step.ARCHIVE_RELEASE);
            }
            case ARCHIVE_RELEASE -> {
                if (!(boolean) method(PhoneOverlay.class, "reachedLongPress").invoke(null)) return;
                nativeHold.release("hold");
                require(page instanceof GroupChatPage chat && mentionQuote.equals(field(chat, "draftQuote", Quote.class)),
                        "Holding the source bubble did not select its canonical quote");
                closeHold(mc, "passed");
                advance(Step.ARCHIVE_SEND);
            }
            case ARCHIVE_SEND -> {
                if (!(page instanceof GroupChatPage chat)) return;
                editComposerEnd(mc, chat);
                typeComposer(mc, ARCHIVE_REPLY);
                confirmKeyboard(mc);
                requireQuoteSend(chat, ARCHIVE_REPLY, mentionQuote.id());
                advance(Step.ARCHIVE_DELIVERED);
            }
            case ARCHIVE_DELIVERED -> {
                if (!(page instanceof GroupChatPage chat) || field(chat, "pending", Request.class) != null) return;
                Map<?, ?> windowMessages = field(chat, "messages", Map.class);
                var reply = windowMessages.values().stream().filter(Message.class::isInstance)
                        .map(Message.class::cast).filter(message -> ARCHIVE_REPLY.equals(message.text())
                                && message.sender().equals(Actor.player(mc.player.getUUID()))).findFirst();
                if (reply.isEmpty() || field(chat, "renderedThrough", Long.class) < reply.get().sequence()) return;
                require(mentionQuote.equals(reply.get().quote()) && FIRST_MAID.equals(reply.get().quote().author())
                        && INCOMING.equals(reply.get().quote().preview()), "Rendered reply lost the original author or text");
                capture(chat, "group-archive-reply", Map.of("reply", reply.get()));
                advance(Step.ARCHIVE_REJECT_FOREIGN);
            }
            case ARCHIVE_REJECT_FOREIGN -> {
                if (!(page instanceof GroupChatPage chat)) return;
                // Inject a foreign reference at the compose boundary, then submit through the real phone input.
                var field = GroupChatPage.class.getDeclaredField("draftQuote");
                field.setAccessible(true);
                String foreignId = UUID.randomUUID() + ":" + mentionQuote.sequence();
                field.set(chat, new Quote(foreignId, mentionQuote.sequence(), mentionQuote.author(), mentionQuote.preview()));
                editComposerEnd(mc, chat);
                typeComposer(mc, FOREIGN_REPLY);
                confirmKeyboard(mc);
                requireQuoteSend(chat, FOREIGN_REPLY, foreignId);
                advance(Step.ARCHIVE_FOREIGN_REJECTED);
            }
            case ARCHIVE_FOREIGN_REJECTED -> {
                if (!(page instanceof GroupChatPage chat) || field(chat, "pending", Request.class) != null) return;
                String status = field(chat, "status", String.class);
                Map<?, ?> windowMessages = field(chat, "messages", Map.class);
                var messages = windowMessages.values();
                require(status.equals(PhoneText.tr("gui.huhutalk.group_chat.denied"))
                        && messages.stream().filter(Message.class::isInstance).map(Message.class::cast)
                                .noneMatch(message -> FOREIGN_REPLY.equals(message.text())),
                        "Server did not reject the cross-group quote");
                capture(chat, "group-archive-foreign", Map.of("status", status));
                advance(Step.ARCHIVE_RETURN);
            }
            case ARCHIVE_RETURN -> {
                back();
                advance(Step.ARCHIVE_RETURNED);
            }
            case ARCHIVE_RETURNED -> {
                require(PhoneOverlay.getCurrentPage() == archivePage
                        && FIRST_MAID.equals(field(archivePage, "queried", String.class))
                        && layout(archivePage, "scrollOffset") == archiveScroll
                        && archiveResults() == authorSearch,
                        "Back did not restore the same search and scroll position");
                capture(archivePage, "group-archive-return", Map.of("query", FIRST_MAID, "scroll", archiveScroll));
                advance(Step.ARCHIVE_SETTINGS_RETURN);
            }
            case ARCHIVE_SETTINGS_RETURN -> {
                back();
                require(PhoneOverlay.getCurrentPage() == groupSettings, "Archive back did not restore the same settings page");
                markPassed("group-archive-navigation", List.of("group-archive-author-search", "group-archive-focus",
                        "group-archive-reply", "group-archive-foreign", "group-archive-return"));
                advance(Step.BACK_TO_CHAT);
            }
            case BACK_TO_CHAT -> {
                back();
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage && PhoneOverlay.getCurrentPage() != page,
                        "Back click did not return from group settings");
                advance(Step.GROUP_PANEL_MOTION);
            }
            case GROUP_PANEL_MOTION -> {
                if (panelMotion != null || !(page instanceof GroupChatPage chat)
                        || !field(chat, "historyLoaded", Boolean.class)) return;
                if (!GroupMediaClient.available()) {
                    PASSED.put(MOTION_CHECK, Map.of("status", "unavailable", "evidence", List.of()));
                    advance(Step.OPEN_ATTACHMENTS);
                } else {
                    panelMotion = new GroupPanelMotion(chat);
                }
            }
            case OPEN_ATTACHMENTS -> {
                if (!(page instanceof GroupChatPage chat) || !field(chat, "historyLoaded", Boolean.class)) return;
                if (GroupMediaClient.available()) {
                    var extensions = field(chat, "extensions", ChatPage.class);
                    int columns = field(ChatPage.class, null, "BOTTOM_ICONS", String[].class).length;
                    int slotWidth = width() / columns;
                    if (field(extensions, "extPanelIcon", Integer.class) != columns - 1) {
                        clickContent(chat, slotWidth * (columns - 1) + slotWidth / 2,
                                layout(chat, "contentViewHeight") - layout(extensions, "singleLineH") / 2);
                    }
                    require(field(extensions, "extPanelIcon", Integer.class) == columns - 1, "Chat plus did not open attachment tools");
                    advance(voiceCall == null ? Step.OPEN_GROUP_VOICE : Step.OPEN_ITEM_TOOL);
                } else {
                    clickComposer(chat, layout(chat, "pad") + layout(chat, "toolsWidth") / 2);
                    require(PhoneOverlay.getCurrentPage() instanceof GroupItemPage,
                            "Group composer did not open the item picker");
                    advance(Step.PICK_ITEM);
                }
            }
            case OPEN_GROUP_VOICE -> {
                if (!(page instanceof GroupChatPage chat)) return;
                if (!attachmentToolVisible(chat, "EXTRA_TOOL_AUDIO_CALL")) return;
                voiceReturnChat = chat;
                var group = field(chat, "group", Group.class);
                voiceGroup = group.id();
                observeVoiceWire(mc, voiceGroup);
                var server = mc.getSingleplayerServer();
                voiceEligibility = server.submit(() -> Map.of(
                        "selected", prepareVoiceMaid(server, group, fixture.first()),
                        "excluded", prepareVoiceMaid(server, group, fixture.second())));
                clickAttachmentTool(chat, "EXTRA_TOOL_AUDIO_CALL");
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage
                        && PhoneOverlay.getCurrentPage() != chat, "Group audio tile did not open member selection");
                advance(Step.GROUP_VOICE_SELECT);
            }
            case GROUP_VOICE_SELECT -> {
                if (PhoneOverlay.hasActiveAnimation() || !(page instanceof GroupChatPage picker)) return;
                if (!voiceEligibility.isDone()) return;
                var eligibility = voiceEligibility.join();
                writeVoiceRosterEvidence(GroupVideoClient.state(voiceGroup));
                require(eligibility.values().stream().allMatch(row -> Boolean.TRUE.equals(row.get("eligible"))),
                        "Group audio fixture maids are unavailable: " + eligibility);
                var candidates = members(picker, "matchingMembers");
                int selectedRow = indexOf(candidates, fixture.first());
                require(selectedRow >= 0 && indexOf(candidates, fixture.second()) >= 0,
                        "Group audio picker is missing an eligible fixture maid: " + candidates);
                int row = layout(picker, "settingsRowHeight");
                int x = width() / 2;
                int selectedY = layout(picker, "settingsListY") + selectedRow * row + row / 2
                        - layout(picker, "scrollOffset");
                clickContent(picker, x, selectedY);
                var selection = field(picker, "callSelection", Set.class);
                require(selection.equals(Set.of(fixture.first().id())), "Mouse selection chose the wrong member");
                pressAtContent(picker, x, selectedY);
                releasePrimary();
                require(selection.isEmpty() && PhoneOverlay.getCurrentPage() == picker,
                        "Side button did not cancel selection or opened a profile");
                pressAtContent(picker, x, selectedY);
                releasePrimary();
                require(selection.equals(Set.of(fixture.first().id())) && PhoneOverlay.getCurrentPage() == picker,
                        "Side button did not reselect the member");
                clickContent(picker, x, layout(picker, "settingsListY") - row / 2);
                require(PhoneOverlay.getCurrentPage() == voiceReturnChat, "Group audio dial did not return to its chat");
                advance(Step.GROUP_VOICE_DIAL);
            }
            case GROUP_VOICE_DIAL -> {
                if (page == voiceReturnChat) {
                    voiceDialFrame = field(voiceReturnChat, "groupDialFirstFrame", Long.class);
                    return;
                }
                require(page instanceof VideoCallPage call && call.matchesGroup(voiceGroup)
                        && call.isVoiceCall(), "Group audio tile did not open voice layout");
                require(voiceDialFrame != 0L && System.nanoTime() - voiceDialFrame >= 1_000_000_000L,
                        "Group audio dial was visible for less than one second");
                advance(Step.GROUP_VOICE_CONNECTED);
            }
            case GROUP_VOICE_CONNECTED -> {
                var state = GroupVideoClient.state(voiceGroup);
                var expected = Set.of(Actor.player(mc.player.getUUID()), fixture.first());
                boolean selectedJoined = state != null && state.status() == GroupVideoPayloads.Status.JOINED
                        && state.members().size() == expected.size()
                        && state.members().stream().map(Member::actor).allMatch(expected::contains);
                if (!selectedJoined || GroupVideoClient.elapsedMillis() < 1000 || !voiceEligibility.isDone()) {
                    if (System.nanoTime() - stepSince < Duration.ofSeconds(8).toNanos()) return;
                    writeVoiceRosterEvidence(state);
                    throw new IllegalStateException("Timed out waiting for the selected maid in the actual group voice roster");
                }
                writeVoiceRosterEvidence(state);
                var selections = VOICE_OUTGOING.stream().filter(packet -> packet.get("type").equals("Selection")).toList();
                require(selections.size() == 1 && Boolean.TRUE.equals(selections.getFirst().get("voice"))
                        && List.of(fixture.first().id()).equals(selections.getFirst().get("members")),
                        "Wrong group voice Selection packets: " + selections);
                require(VOICE_SNAPSHOTS.stream().anyMatch(snapshot ->
                                state.call().equals(snapshot.get("call")) && state.status().equals(snapshot.get("status"))
                                        && state.members().equals(snapshot.get("members"))),
                        "The selected roster was not observed on the wire");
                require(page instanceof VideoCallPage call && call.isVoiceCall() && call.hasActiveCall()
                        && call.matchesGroup(voiceGroup) && !call.hasActiveVideo()
                        && GroupVideoClient.isActiveVoice() && GroupVideoClient.cameras().isEmpty()
                        && GroupVideoClient.visibleMembers().isEmpty()
                        && state.members().stream().anyMatch(member -> member.actor().id().equals(mc.player.getUUID())),
                        "Joined group voice layout, roster identity or media state was incorrect");
                voiceCall = state.call();
                voiceRoster = List.copyOf(state.members());
                var call = (VideoCallPage) page;
                clickVoiceControl(call, "MIC");
                require(GroupVideoClient.isMuted(), "Group voice microphone control did not mute");
                clickVoiceControl(call, "SPEAKER");
                require(GroupVideoClient.isPlaybackMuted(), "Group voice speaker control did not mute");
                capture(call, "group-voice-connected", Map.of("group", voiceGroup, "call", voiceCall,
                        "elapsedMillis", GroupVideoClient.elapsedMillis(), "members", state.members().toString()));
                markVoicePassed("group-voice-selected-roster");
                advance(Step.GROUP_VOICE_MINIMIZE);
            }
            case GROUP_VOICE_MINIMIZE -> {
                requireVoiceSession();
                require(page instanceof VideoCallPage, "Group voice page was missing before minimize");
                voicePacketBaseline = VOICE_OUTGOING.size();
                voiceJoinedAt = field(GroupVideoClient.class, null, "joinedAt", Long.class);
                voiceBeforeMinimize = GroupVideoClient.elapsedMillis();
                clickVoiceControl((VideoCallPage) page, "MINIMIZE");
                advance(Step.GROUP_VOICE_MINIMIZED);
            }
            case GROUP_VOICE_MINIMIZED -> {
                requireVoiceSession();
                requireVoiceClock();
                require(page == voiceReturnChat, "Minimize did not return to the original group chat");
                long elapsed = GroupVideoClient.elapsedMillis();
                if (elapsed < voiceBeforeMinimize + 500
                        || field(VoiceCallHud.class, null, "suspendedBounds", ScreenRectangle.class) == null) return;
                voiceMinimizedElapsed = elapsed;
                clickDrawnResume();
                advance(Step.GROUP_VOICE_RESUMED);
            }
            case GROUP_VOICE_RESUMED -> {
                requireVoiceSession();
                requireVoiceClock();
                require(page instanceof VideoCallPage call && call.matchesGroup(voiceGroup) && call.isVoiceCall(),
                        "Group chat resume did not restore the active voice layout");
                long elapsed = GroupVideoClient.elapsedMillis();
                if (System.nanoTime() - stepSince < Duration.ofMillis(750).toNanos()
                        || elapsed < voiceMinimizedElapsed + 500) return;
                write("group-voice-resume-session.json", Map.of("group", voiceGroup, "call", voiceCall,
                        "membersBefore", voiceRoster, "membersAfter", GroupVideoClient.state(voiceGroup).members(),
                        "joinedAtNanos", voiceJoinedAt, "elapsedMillis",
                        List.of(voiceBeforeMinimize, voiceMinimizedElapsed, elapsed),
                        "resumeObservationNanos", System.nanoTime() - stepSince,
                        "packetCountBefore", voicePacketBaseline, "outgoingAfter", List.copyOf(VOICE_OUTGOING)));
                markVoicePassed("group-voice-resume-session");
                advance(Step.GROUP_VOICE_HANGUP);
            }
            case GROUP_VOICE_HANGUP -> {
                require(page instanceof VideoCallPage && voiceCall.equals(GroupVideoClient.callId()),
                        "Group voice changed before hangup");
                watchTerminalRender(voiceGroup, voiceCall);
                clickVoiceControl((VideoCallPage) page, "HANGUP");
                advance(Step.GROUP_VOICE_ENDED);
            }
            case GROUP_VOICE_ENDED -> { } // The render callback observes the terminal card and chat return.
            case OPEN_ITEM_TOOL -> {
                if (!(page instanceof GroupChatPage chat)) return;
                if (!attachmentToolVisible(chat, "EXTRA_TOOL_FILE_TRANSFER")) return;
                fileSourceChat = chat;
                clickAttachmentTool(chat, "EXTRA_TOOL_FILE_TRANSFER");
                require(PhoneOverlay.getCurrentPage() instanceof GroupItemPage,
                        "Attachment tool did not open the item picker");
                advance(Step.PICK_ITEM);
            }
            case PICK_ITEM -> {
                if (!(page instanceof GroupItemPage items)) return;
                var grid = field(FileTransferPage.class, items, "backpackGrid", PhoneGrid.class);
                int cell = layout(items, "cell");
                int y = grid.cellY(ITEM_SLOT) + cell / 2;
                int top = layout(items, "backpackGridTop");
                int bottom = layout(items, "queueBarTop");
                if (y < top || y >= bottom) {
                    int offset = grid.scrollOffset();
                    scroll(items, top, bottom, y < top ? 1 : -1);
                    require(grid.scrollOffset() != offset, "Could not scroll the shared inventory grid to the fixture slot");
                    return;
                }
                clickContent(items, grid.cellX(ITEM_SLOT) + cell / 2, y);
                var queue = field(items, "composer", ChatPage.class);
                require(queue.transferCount() == 1 && queue.transferSlot(0) == ITEM_SLOT,
                        "Clicking the backpack grid did not place the item in the send queue");
                advance(Step.OPEN_RECIPIENTS);
            }
            case OPEN_RECIPIENTS -> {
                if (!(page instanceof GroupItemPage items)) return;
                require(field(items, "targets", Set.class).isEmpty(), "Group files did not default to all members");
                clickRecipientHeader(items);
                require(field(items, "selectingTargets", Boolean.class), "Attachment audience control did not open");
                advance(Step.SEARCH_RECIPIENTS);
            }
            case SEARCH_RECIPIENTS -> {
                if (!(page instanceof GroupItemPage items)) return;
                int top = layout(items, "pad") + layout(items, "rowHeight");
                clickContent(items, width() / 2, (top + layout(items, "header") - layout(items, "pad")) / 2);
                searchFor(mc, SECOND_MAID);
                var matches = members(items, "matchingMembers");
                require(matches.size() == 1 && indexOf(matches, fixture.second()) == 0,
                        "File recipient search did not filter by member name");
                advance(Step.SELECT_RECIPIENT);
            }
            case SELECT_RECIPIENT -> {
                if (!(page instanceof GroupItemPage items)) return;
                int row = indexOf(members(items, "matchingMembers"), fixture.second());
                require(row >= 0, "Attachment picker is missing " + SECOND_MAID);
                if (!clickItemRow(items, row + 1)) return;
                require(field(items, "targets", Set.class).equals(Set.of(fixture.second())),
                        "Attachment recipient selection did not keep " + SECOND_MAID);
                advance(Step.RECIPIENT_CAPTURE);
            }
            case RECIPIENT_CAPTURE -> {
                if (!(page instanceof GroupItemPage items)) return;
                capture(items, "recipient-picker", Map.of("recipient", SECOND_MAID, "inventorySlot", ITEM_SLOT));
                advance(Step.APPLY_RECIPIENT);
            }
            case APPLY_RECIPIENT -> {
                if (!(page instanceof GroupItemPage items)) return;
                clickRecipientHeader(items);
                require(!field(items, "selectingTargets", Boolean.class)
                        && field(items, "targets", Set.class).equals(Set.of(fixture.second())),
                        "Confirming the attachment audience did not retain the chosen recipient");
                var queue = field(items, "composer", ChatPage.class);
                require(queue.transferCount() == 1 && queue.transferSlot(0) == ITEM_SLOT,
                        "Recipient selection changed the queued inventory slot");
                markPassed("recipient-picker", List.of("recipient-picker"));
                advance(Step.FILE_HOME_CAPTURE);
            }
            case FILE_HOME_CAPTURE -> {
                if (!(page instanceof GroupItemPage items)) return;
                capture(items, "group-file-home", Map.of("recipient", SECOND_MAID, "inventorySlot", ITEM_SLOT));
                advance(Step.FILE_SEND);
            }
            case FILE_SEND -> {
                if (!(page instanceof GroupItemPage items)) return;
                var stack = mc.player.getInventory().getItem(ITEM_SLOT);
                require(stack.is(Items.BREAD) && stack.getCount() == 3, "File send slot did not contain three bread");
                require(group.id().equals(field(items, "group", Group.class).id()), "Wrong file source group");
                require(field(items, "targets", Set.class).equals(Set.of(fixture.second())), "Wrong file recipient");
                var chat = fileSourceChat;
                var messages = field(chat, "messages", Map.class);
                beforeFileSequence = ((java.util.Collection<?>) messages.values()).stream().map(Message.class::cast)
                        .mapToLong(Message::sequence).max().orElse(0);
                if (!fileRequestReady()) return;
                int x = (layout(items, "sendX") + width() - layout(items, "pad")) / 2;
                int y = layout(items, "contentViewHeight") - layout(items, "pad") - layout(items, "rowHeight") / 2;
                clickContent(items, x, y);
                advance(Step.FILE_OPEN);
            }
            case FILE_OPEN -> {
                if (page != fileSourceChat || !field(fileSourceChat, "historyLoaded", Boolean.class)) return;
                var messages = field(fileSourceChat, "messages", Map.class);
                var files = ((java.util.Collection<?>) messages.values()).stream().map(Message.class::cast)
                        .filter(message -> message.sequence() > beforeFileSequence && message.type() == MessageType.ITEM)
                        .toList();
                if (files.isEmpty()) return;
                require(files.size() == 1, "Expected one newly delivered group ITEM");
                sentFile = files.getFirst();
                var bubble = fileBubble(mc, fileSourceChat, State.OPEN);
                if (bubble == null) return;
                capture(fileSourceChat, "group-file-sent", fileEvidence(State.OPEN, bubble));
                advance(Step.FILE_DETAIL);
            }
            case FILE_DETAIL -> {
                if (page == fileSourceChat) {
                    var bubble = fileBubble(mc, fileSourceChat, State.OPEN);
                    if (bubble != null) clickContent(fileSourceChat, bubble.x(), bubble.y());
                    return;
                }
                if (!(page instanceof GroupItemPage items)) return;
                requireFileDetails(items);
                var details = field(items, "details", TransferResult.class);
                if (details == null || !fileRequestReady()) return;
                requireFileResult(details, State.OPEN);
                require(details.claimants().stream().map(Member::actor).toList().equals(List.of(fixture.second())),
                        "Authorized file detail did not offer exactly the selected maid");
                if (fileInventory == null) {
                    fileInventory = readFileInventory(mc);
                    return;
                }
                if (!fileInventory.isDone()) return;
                require(fileInventory.join().equals(new FileInventory(true, 0, 0)),
                        "File send did not debit exactly the seeded slot, or a maid already has bread");
                if (!clickItemRow(items, details.previews().size())) return;
                fileInventory = null;
                advance(Step.FILE_CLAIMED);
            }
            case FILE_CLAIMED -> {
                if (!(page instanceof GroupItemPage items)) return;
                requireFileDetails(items);
                var details = field(items, "details", TransferResult.class);
                if (details == null || details.state() == State.OPEN) return;
                requireFileResult(details, State.CLAIMED);
                require(details.claimants().isEmpty(), "Claimed attachment still offers pickup");
                back();
                advance(Step.FILE_REOPENED);
            }
            case FILE_REOPENED -> {
                if (page != fileSourceChat || !field(fileSourceChat, "historyLoaded", Boolean.class)) return;
                var bubble = fileBubble(mc, fileSourceChat, State.CLAIMED);
                if (bubble == null) return;
                if (fileInventory == null) {
                    fileInventory = readFileInventory(mc);
                    return;
                }
                if (!fileInventory.isDone()) return;
                var inventory = fileInventory.join();
                require(inventory.equals(new FileInventory(true, 0, 3)), "File claim did not deliver exactly three bread once");
                var evidence = new LinkedHashMap<>(fileEvidence(State.CLAIMED, bubble));
                evidence.put("senderSlotEmpty", inventory.senderSlotEmpty());
                evidence.put("firstMaidBread", inventory.firstBread());
                evidence.put("recipientBread", inventory.secondBread());
                capture(fileSourceChat, "group-file-claimed", evidence);
                advance(Step.MEDIA_SEND);
            }
            case MEDIA_SEND -> {
                if (page instanceof GroupItemPage) {
                    PhoneOverlay.popPage();
                    return;
                }
                if (!(page instanceof GroupChatPage chat) || !field(chat, "historyLoaded", Boolean.class)) return;
                groupPhoto = fixturePhoto(3);
                mediaUpload = GroupMediaClient.send(group.id(), MessageType.IMAGE, MEDIA_CAPTION, groupPhoto);
                advance(Step.MEDIA_INLINE);
            }
            case MEDIA_INLINE -> {
                if (!(page instanceof GroupChatPage chat) || !mediaUpload.isDone()) return;
                mediaUpload.join();
                var point = groupImagePoint(chat, MessageType.IMAGE, groupPhoto, MEDIA_CAPTION);
                if (point == null) return;
                capture(chat, "group-media-inline", Map.of("caption", MEDIA_CAPTION, "openedBeforeCapture", false));
                advance(Step.MEDIA_ORIGINAL);
            }
            case MEDIA_ORIGINAL -> {
                var chat = (GroupChatPage) page;
                var point = groupImagePoint(chat, MessageType.IMAGE, groupPhoto, MEDIA_CAPTION);
                require(point != null, "Rendered group photo disappeared before opening the original");
                clickContent(chat, point[0], point[1]);
                var media = field(chat, "media", Object.class);
                String key = field(media, "originalKey", String.class);
                require(key != null && Arrays.equals(groupPhoto, PhotoLibrary.readBytes(key)),
                        "Tapping the inline group photo did not open its original bytes");
                capture(chat, "group-media-original", Map.of("caption", MEDIA_CAPTION));
                advance(Step.STICKER_SEND);
            }
            case STICKER_SEND -> {
                var chat = (GroupChatPage) page;
                require(chat.onBackPressed(), "The group original viewer did not handle Back");
                var entry = com.huhutalk.client.PlayerStickerCatalog.list(true).getFirst();
                try (var stream = mc.getResourceManager().getResourceOrThrow(entry.loc()).open()) {
                    groupSticker = stream.readAllBytes();
                }
                mediaUpload = GroupMediaClient.send(group.id(), MessageType.STICKER, "", groupSticker);
                advance(Step.STICKER_INLINE);
            }
            case STICKER_INLINE -> {
                if (!(page instanceof GroupChatPage chat) || !mediaUpload.isDone()) return;
                mediaUpload.join();
                if (groupImagePoint(chat, MessageType.STICKER, groupSticker, "") == null) return;
                capture(chat, "group-sticker-inline", Map.of("openedBeforeCapture", false));
                advance(Step.PLAYER_MEDIA_OPEN);
            }
            case PLAYER_MEDIA_OPEN -> {
                var server = mc.getSingleplayerServer();
                UUID local = mc.player.getUUID();
                byte[] photo = fixturePhoto(4);
                playerPhoto = CompletableFuture.supplyAsync(() -> {
                    try {
                        var store = new PlayerTextMessageStore(server.getWorldPath(LevelResource.ROOT));
                        return store.sendImage(local, OFFLINE_PLAYER, UUID.randomUUID(), MEDIA_CAPTION, photo);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }, server);
                advance(Step.PLAYER_MEDIA_INLINE);
            }
            case PLAYER_MEDIA_INLINE -> {
                if (!playerPhoto.isDone()) return;
                playerPhoto.join();
                if (!(page instanceof ChatPage chat)) {
                    PhoneOverlay.pushPage(new ChatPage(OFFLINE_PLAYER, "Offline explorer"));
                    return;
                }
                if (!privateImageReady(chat)) return;
                capture(chat, "player-media-inline", Map.of("caption", MEDIA_CAPTION));
                String maid = fixture.first().id().toString();
                String key = PhotoLibrary.persistChatImage(fixturePhoto(2));
                require(key != null, "Could not persist the maid chat fixture image");
                ChatHistoryStorage.appendMessage(maid, MEDIA_CAPTION, false, false);
                ChatHistoryStorage.appendMessage(maid, "", null, key, false, false);
                advance(Step.MAID_MEDIA_INLINE);
            }
            case MAID_MEDIA_INLINE -> {
                if (!(page instanceof ChatPage chat) || !fixture.first().id().toString().equals(field(chat, "stableId", String.class))) {
                    PhoneOverlay.pushPage(new ChatPage(fixture.first().id().toString(), FIRST_MAID));
                    return;
                }
                if (!privateImageReady(chat)) return;
                capture(chat, "maid-media-inline", Map.of("caption", MEDIA_CAPTION));
                participationScenario = new GroupPhoneSpaceParticipationScenario();
                advance(Step.SPACE_PARTICIPATION);
            }
            case SPACE_PARTICIPATION -> {
                if (!SPACE_SETTINGS_ONLY && invitePreparation == null) {
                    var server = mc.getSingleplayerServer();
                    var owner = mc.player.getUUID();
                    invitePreparation = server.submit(() -> new GroupPhoneInviteScenario(server, owner, fixture.first()));
                }
                if (invitePreparation != null && invitePreparation.isDone() && !invitePreparation.isCompletedExceptionally()) {
                    invitePreparation.join().observeReadiness();
                }
                if (!participationScenario.tick(mc)) return;
                markPassed(GroupPhoneSpaceParticipationScenario.CHECK, GroupPhoneSpaceParticipationScenario.SHOTS);
                timingScenario = new GroupPhoneSpaceTimingScenario();
                advance(Step.SPACE_TIMING);
            }
            case SPACE_TIMING -> {
                if (!timingScenario.tick(mc)) return;
                markPassed(GroupPhoneSpaceTimingScenario.CHECK, GroupPhoneSpaceTimingScenario.SHOTS);
                if (SPACE_SETTINGS_ONLY) {
                    advance(Step.SPACE_PARTICIPATION_RESULTS);
                    return;
                }
                if (Boolean.getBoolean("huhutalk.fixture.worldBudgetAdmin")) {
                    worldBudget = new GroupPhoneWorldBudgetScenario();
                    advance(Step.WORLD_BUDGET);
                } else {
                    advance(Step.PLAYER_INVITE);
                }
            }
            case WORLD_BUDGET -> {
                if (!worldBudget.tick(mc)) return;
                markPassed(GroupPhoneWorldBudgetScenario.CHECK, GroupPhoneWorldBudgetScenario.SHOTS);
                advance(Step.PLAYER_INVITE);
            }
            case PLAYER_INVITE -> {
                if (!invitePreparation.isDone()) return;
                if (inviteScenario == null) inviteScenario = invitePreparation.join();
                if (!inviteScenario.tick()) return;
                PASSED.put("group-player-invite", Map.of("status", "passed", "evidence", List.of(
                        "invite-players-unselected.png", "invite-players-unselected.json",
                        "invite-players-selected.png", "invite-players-selected.json", "invite-player-delivery.json")));
                advance(Step.PLAYER_FILE);
            }
            case PLAYER_FILE -> {
                if (!inviteScenario.tickIncomingFile()) return;
                PASSED.put("group-player-file-claim", Map.of("status", "passed", "evidence", List.of(
                        "group-player-file-open.png", "group-player-file-open.json",
                        "group-player-file-claimed.png", "group-player-file-claimed.json", "group-player-file-receipts.json")));
                advance(Step.PLAYER_FILE_UNAVAILABLE);
            }
            case PLAYER_FILE_UNAVAILABLE -> {
                if (!inviteScenario.tickUnavailableFile()) return;
                PASSED.put(GroupPhoneFileUnavailableScenario.CHECK, Map.of("status", "passed", "evidence", List.of(
                        "group-player-file-before-leave.png", "group-player-file-before-leave.json",
                        "group-player-file-unavailable.png", "group-player-file-unavailable.json",
                        "group-player-file-unavailable-receipts.json")));
                forwardScenario = inviteScenario.spaceForward();
                advance(Step.SPACE_FORWARD);
            }
            case SPACE_FORWARD -> {
                if (!forwardScenario.tick(mc)) return;
                var evidence = new ArrayList<>(List.of("d04-original.json", "d04-protocol-history.json",
                        "d04-protocol-detail.json", "d04-revoked-detail.json"));
                for (String file : List.of("d04-submission", "d04-message", "d04-detail",
                        "d04-history", "d04-history-detail", "d04-revoked")) {
                    evidence.add(file + ".png");
                    evidence.add(file + ".json");
                }
                PASSED.put(GroupPhoneSpaceForwardScenario.CHECK, Map.of("status", "passed", "evidence", evidence));
                privateAttachments = inviteScenario.privateAttachments();
                advance(Step.PRIVATE_FILE);
            }
            case PRIVATE_FILE -> {
                if (!privateAttachments.tick()) return;
                privateForwardScenario = inviteScenario.privateSpaceForward();
                advance(Step.PRIVATE_SPACE_FORWARD);
            }
            case PRIVATE_SPACE_FORWARD -> {
                if (!privateForwardScenario.tick(mc)) return;
                var evidence = new ArrayList<>(List.of("d04-private-original.json", "d04-private-forward.json",
                        "d04-private-server-history.json", "d04-private-revoke.json", "d04-private-denied.json",
                        "d04-private-revoked-click.json", "d04-private-restored.json"));
                for (String file : List.of("d04-private-message", "d04-private-detail", "d04-private-history",
                        "d04-private-history-detail", "d04-private-revoked")) {
                    evidence.add(file + ".png"); evidence.add(file + ".json");
                }
                PASSED.put(GroupPhonePrivateSpaceForwardScenario.CHECK, Map.of("status", "passed", "evidence", evidence));
                advance(Step.SPACE_PARTICIPATION_RESULTS);
            }
            case SPACE_PARTICIPATION_RESULTS -> {
                var server = mc.getSingleplayerServer();
                if (participationPreparation == null) {
                    var owner = mc.player.getUUID();
                    participationPreparation = server.submit(() -> {
                        try {
                            var player = server.getPlayerList().getPlayer(owner);
                            spawn(player, "D02 Third Maid", 3.0);
                            return new GroupPhoneSpaceParticipationFixtureServer(player, List.copyOf(FIXTURE_MAIDS));
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                    return;
                }
                if (!participationPreparation.isDone()) return;
                if (participationResults == null) {
                    participationResults = new GroupPhoneSpaceParticipationScenario.Results(participationPreparation.join());
                }
                if (!participationResults.tick(mc)) return;
                markPassed(GroupPhoneSpaceParticipationScenario.Results.CHECK, GroupPhoneSpaceParticipationScenario.Results.SHOTS);
                if (SPACE_SETTINGS_ONLY) {
                    randomLikeScenario = new GroupPhoneSpaceRandomLikeScenario(participationPreparation.join(),
                            participationResults.completed(), List.copyOf(FIXTURE_MAIDS));
                    advance(Step.SPACE_RANDOM_LIKE);
                    return;
                }
                reminderComposer = new GroupPhoneReminderComposerScenario(participationPreparation.join());
                advance(Step.SPACE_REMINDER_COMPOSER);
            }
            case SPACE_REMINDER_COMPOSER -> {
                if (!reminderComposer.tick(mc)) return;
                markPassed(GroupPhoneReminderComposerScenario.CHECK, GroupPhoneReminderComposerScenario.SHOTS);
                smartTiming = new GroupPhoneSpaceSmartTimingScenario(participationPreparation.join());
                advance(Step.SPACE_SMART_TIMING);
            }
            case SPACE_SMART_TIMING -> {
                if (!smartTiming.tick(mc)) return;
                markPassed(GroupPhoneSpaceSmartTimingScenario.CHECK, GroupPhoneSpaceSmartTimingScenario.SHOTS);
                randomLikeScenario = new GroupPhoneSpaceRandomLikeScenario(participationPreparation.join(),
                        participationResults.completed(), List.copyOf(FIXTURE_MAIDS));
                advance(Step.SPACE_RANDOM_LIKE);
            }
            case SPACE_RANDOM_LIKE -> {
                if (!randomLikeScenario.tick(mc)) return;
                markPassed(GroupPhoneSpaceRandomLikeScenario.CHECK, GroupPhoneSpaceRandomLikeScenario.SHOTS);
                if (SPACE_SETTINGS_ONLY) {
                    finish(mc, null);
                    return;
                }
                modelSource = new GroupPhoneSpaceModelSourceScenario(participationPreparation.join());
                advance(Step.SPACE_MODEL_SOURCE);
            }
            case SPACE_MODEL_SOURCE -> {
                if (!modelSource.tick(mc)) return;
                markPassed(GroupPhoneSpaceModelSourceScenario.CHECK, GroupPhoneSpaceModelSourceScenario.SHOTS);
                videoScenario = new GroupVideoScenario();
                advance(Step.VIDEO_SETUP);
            }
            case VIDEO_SETUP, VIDEO_CHAT, VIDEO_TOOL, VIDEO_PICKER, VIDEO_CONFIRM, VIDEO_DIAL, VIDEO_JOINED,
                    VIDEO_MINIMIZE, VIDEO_MINIMIZED, VIDEO_RESUMED, VIDEO_ENDED -> videoScenario.tick(mc, page);
        }
    }


    private static final class GroupVideoScenario {
        private CompletableFuture<List<Actor>> actors;
        private CompletableFuture<List<Map<String, Object>>> eligibility;
        private final List<Map<String, Object>> outgoing = new CopyOnWriteArrayList<>();
        private final List<GroupVideoPayloads.Snapshot> snapshots = new CopyOnWriteArrayList<>();
        private final List<GroupVideoPayloads.VoiceMode> modes = new CopyOnWriteArrayList<>();
        private GroupChatPage origin;
        private GroupChatPage setup;
        private Request creation;
        private UUID groupId;
        private UUID callId;
        private List<Member> candidates;
        private List<UUID> selected;
        private List<Member> roster;
        private long dialFrame, joinedAt, beforeMinimize, minimizedElapsed;
        private int packetBaseline;

        void tick(Minecraft mc, IPhonePage page) throws IOException, ReflectiveOperationException {
            var server = mc.getSingleplayerServer();
            switch (step) {
                case VIDEO_SETUP -> {
                    if (actors == null) {
                        UUID owner = mc.player.getUUID();
                        actors = server.submit(() -> List.of(fixture.first(), fixture.second(),
                                spawn(server.getPlayerList().getPlayer(owner), "Video Fixture Maid", 3)));
                        setup = new GroupChatPage();
                        PhoneOverlay.pushPage(setup);
                    }
                    if (!actors.isDone() || field(setup, "pending", Request.class) != null) return;
                    method(GroupChatPage.class, "request", Action.class, UUID.class, long.class,
                            String.class, List.class, boolean.class).invoke(setup, Action.CREATE, null, 0L,
                            "Video Selection Fixture", actors.join(), true);
                    creation = field(setup, "pending", Request.class);
                    if (creation != null) advance(Step.VIDEO_CHAT);
                }
                case VIDEO_CHAT -> {
                    if (!(page instanceof GroupChatPage chat) || chat == setup
                            || !field(chat, "historyLoaded", Boolean.class)
                            || !field(chat, "optionsLoaded", Boolean.class)) return;
                    Group videoGroup = field(chat, "group", Group.class);
                    var expected = new java.util.HashSet<>(actors.join());
                    expected.add(Actor.player(mc.player.getUUID()));
                    require(!videoGroup.id().equals(group.id()) && memberActors(videoGroup.members()).equals(expected),
                            "Video CREATE " + creation.id() + " returned wrong group: " + videoGroup);
                    origin = chat;
                    groupId = videoGroup.id();
                    observeWire(mc);
                    eligibility = server.submit(() -> actors.join().stream()
                            .map(actor -> prepareVoiceMaid(server, videoGroup, actor)).toList());
                    var extensions = field(chat, "extensions", ChatPage.class);
                    int columns = field(ChatPage.class, null, "BOTTOM_ICONS", String[].class).length;
                    int slotWidth = width() / columns;
                    clickContent(chat, slotWidth * (columns - 1) + slotWidth / 2,
                            layout(chat, "contentViewHeight") - layout(extensions, "singleLineH") / 2);
                    advance(Step.VIDEO_TOOL);
                }
                case VIDEO_TOOL -> {
                    if (!eligibility.isDone() || !attachmentToolVisible(origin, "EXTRA_TOOL_VIDEO_CALL")) return;
                    require(eligibility.join().stream().allMatch(row -> Boolean.TRUE.equals(row.get("eligible"))),
                            "Video candidates unavailable: " + eligibility.join());
                    require(page == origin, "Video attachment panel left the original group");
                    clickAttachmentTool(origin, "EXTRA_TOOL_VIDEO_CALL");
                    advance(Step.VIDEO_PICKER);
                }
                case VIDEO_PICKER -> {
                    if (PhoneOverlay.hasActiveAnimation()) return;
                    require(page instanceof GroupChatPage picker && field(picker, "callOrigin", GroupChatPage.class) == origin
                            && !field(picker, "callVoice", Boolean.class), "Video tool did not open its member picker");
                    var picker = (GroupChatPage) page;
                    candidates = List.copyOf(members(picker, "matchingMembers"));
                    require(memberActors(candidates).equals(Set.copyOf(actors.join())) && candidates.size() == 3,
                            "Video picker eligibility mismatch: " + candidates);
                    UUID first = candidates.get(0).actor().id();
                    UUID second = candidates.get(1).actor().id();
                    selected = List.of(second, first);
                    int height = layout(picker, "settingsRowHeight");
                    int top = layout(picker, "settingsListY");
                    int x = width() / 2;
                    int firstY = top + height / 2 - layout(picker, "scrollOffset");
                    clickContent(picker, x, firstY + height);
                    requireChecked(picker, List.of(second));
                    clickContent(picker, x, firstY);
                    requireChecked(picker, selected);
                    pressAtContent(picker, x, firstY);
                    releasePrimary();
                    requireChecked(picker, List.of(second));
                    pressAtContent(picker, x, firstY);
                    releasePrimary();
                    requireChecked(picker, selected);
                    capture(picker, "group-video-picker", Map.of("group", groupId, "rows", candidates, "checked", selected));
                    advance(Step.VIDEO_CONFIRM);
                }
                case VIDEO_CONFIRM -> {
                    require(page instanceof GroupChatPage picker && field(picker, "callOrigin", GroupChatPage.class) == origin,
                            "Video picker changed before confirm");
                    var picker = (GroupChatPage) page;
                    clickContent(picker, width() / 2,
                            layout(picker, "settingsListY") - layout(picker, "settingsRowHeight") / 2);
                    require(PhoneOverlay.getCurrentPage() == origin, "Video confirm did not return to original chat");
                    advance(Step.VIDEO_DIAL);
                }
                case VIDEO_DIAL -> {
                    if (!PICKER_FRAMES.contains("group-picker-enter") || !PICKER_FRAMES.contains("group-picker-exit")) return;
                    markPassed(PICKER_ANIMATION, List.of("group-picker-enter", "group-video-picker", "group-picker-exit"));
                    if (page == origin) {
                        dialFrame = field(origin, "groupDialFirstFrame", Long.class);
                        return;
                    }
                    require(videoPage(page) && dialFrame != 0L, "Video dial did not render on its original chat");
                    advance(Step.VIDEO_JOINED);
                }
                case VIDEO_JOINED -> {
                    Actor host = Actor.player(mc.player.getUUID());
                    var expected = Set.of(host, Actor.maid(selected.get(0)), Actor.maid(selected.get(1)));
                    var state = GroupVideoClient.state(groupId);
                    if (!(page instanceof VideoCallPage call) || !videoPage(page) || !call.hasActiveVideo()
                            || state == null || !memberActors(state.members()).equals(expected)
                            || !memberActors(GroupVideoClient.visibleMembers()).equals(expected)
                            || GroupVideoClient.elapsedMillis() < 1000) return;
                    callId = state.call();
                    roster = List.copyOf(state.members());
                    var selections = packets("Selection");
                    require(selections.size() == 1 && Boolean.FALSE.equals(selections.getFirst().get("voice"))
                                    && selected.equals(selections.getFirst().get("members"))
                                    && (Long) selections.getFirst().get("nanos") - dialFrame >= 1_000_000_000L,
                            "Wrong video Selection or rendered dial duration: " + selections + " frame=" + dialFrame);
                    var joins = List.copyOf(snapshots).stream().filter(s -> s.status() == GroupVideoPayloads.Status.JOINED).toList();
                    var joinedActors = new ArrayList<Set<Actor>>();
                    for (var snapshot : joins) {
                        var actorsInSnapshot = memberActors(snapshot.members());
                        if (joinedActors.isEmpty() || !joinedActors.getLast().equals(actorsInSnapshot)) {
                            joinedActors.add(actorsInSnapshot);
                        }
                    }
                    require(joinedActors.equals(List.of(Set.of(host), Set.of(host, Actor.maid(selected.getFirst())), expected))
                                    && joins.stream().allMatch(s -> callId.equals(s.call()) && host.id().equals(s.host()))
                                    && joins.getLast().members().equals(roster) && modes.isEmpty(),
                            "Unexpected video wire join sequence: " + joins + " modes=" + modes);
                    requireSession();
                    write("group-video-selected-order.json", Map.of("group", groupId, "call", callId,
                            "create", creation, "candidates", candidates, "eligibility", eligibility.join(),
                            "dialFirstFrameNanos", dialFrame, "outgoing", List.copyOf(outgoing),
                            "snapshots", List.copyOf(snapshots), "visibleMembers", GroupVideoClient.visibleMembers()));
                    markVoicePassed("group-video-selected-order");
                    capture(call, "group-video-active", Map.of("group", groupId, "call", callId, "members", roster));
                    advance(Step.VIDEO_MINIMIZE);
                }
                case VIDEO_MINIMIZE -> {
                    requireSession();
                    require(videoPage(page), "Video page missing before minimize");
                    packetBaseline = outgoing.size();
                    joinedAt = field(GroupVideoClient.class, null, "joinedAt", Long.class);
                    beforeMinimize = GroupVideoClient.elapsedMillis();
                    clickVoiceControl((VideoCallPage) page, "MINIMIZE");
                    advance(Step.VIDEO_MINIMIZED);
                }
                case VIDEO_MINIMIZED -> {
                    requireResume();
                    require(page == origin, "Video minimize left the original chat");
                    long elapsed = GroupVideoClient.elapsedMillis();
                    if (elapsed < beforeMinimize + 500
                            || field(VoiceCallHud.class, null, "suspendedBounds", ScreenRectangle.class) == null) return;
                    minimizedElapsed = elapsed;
                    clickDrawnResume();
                    advance(Step.VIDEO_RESUMED);
                }
                case VIDEO_RESUMED -> {
                    requireResume();
                    require(page instanceof VideoCallPage call && videoPage(page) && call.hasActiveVideo(),
                            "Group banner did not restore active video");
                    long elapsed = GroupVideoClient.elapsedMillis();
                    if (elapsed < minimizedElapsed + 500
                            || !memberActors(GroupVideoClient.visibleMembers()).equals(memberActors(roster))
                            || System.nanoTime() - stepSince < Duration.ofMillis(750).toNanos()) return;
                    write("group-video-no-duplicate-resume.json", Map.of("group", groupId, "call", callId,
                            "members", roster, "joinedAtNanos", joinedAt, "elapsedMillis",
                            List.of(beforeMinimize, minimizedElapsed, elapsed), "packetCountBefore", packetBaseline,
                            "outgoing", List.copyOf(outgoing)));
                    markVoicePassed("group-video-no-duplicate-resume");
                    watchTerminalRender(groupId, callId);
                    clickVoiceControl((VideoCallPage) page, "HANGUP");
                    advance(Step.VIDEO_ENDED);
                }
                case VIDEO_ENDED -> { } // Measured on rendered frames.
                default -> throw new IllegalStateException("Unexpected video step " + step);
            }
        }

        private String diagnostics() {
            return ", creation=" + creation + ", group=" + groupId + ", call=" + callId
                    + ", page=" + PhoneOverlay.getCurrentPage() + ", candidates=" + candidates
                    + ", selected=" + selected + ", dial frame=" + dialFrame
                    + ", elapsed ms=" + GroupVideoClient.elapsedMillis()
                    + ", outgoing=" + outgoing + ", snapshots=" + snapshots + ", modes=" + modes;
        }

        private static Set<Actor> memberActors(List<Member> members) {
            return members.stream().map(Member::actor).collect(java.util.stream.Collectors.toSet());
        }

        private static void requireChecked(GroupChatPage picker, List<UUID> expected) throws ReflectiveOperationException {
            var checked = field(picker, "callSelection", Set.class);
            require(PhoneOverlay.getCurrentPage() == picker && Arrays.asList(checked.toArray()).equals(expected),
                    "Video picker opened a profile or checked the wrong rows: " + checked + " expected " + expected);
        }

        private boolean videoPage(IPhonePage page) {
            return page instanceof VideoCallPage call && call.matchesGroup(groupId) && !call.isVoiceCall();
        }

        private void requireSession() {
            var state = GroupVideoClient.state(groupId);
            require(state != null && state.status() == GroupVideoPayloads.Status.JOINED
                            && callId.equals(state.call()) && callId.equals(GroupVideoClient.callId())
                            && roster.equals(state.members()) && !GroupVideoClient.isActiveVoice(),
                    "Video call or roster changed: " + state);
        }

        private void requireResume() throws ReflectiveOperationException {
            requireSession();
            require(joinedAt == field(GroupVideoClient.class, null, "joinedAt", Long.class)
                            && GroupVideoClient.elapsedMillis() >= beforeMinimize && outgoing.size() == packetBaseline,
                    "Video resume reset the timer or emitted another setup packet: " + outgoing);
        }

        private List<Map<String, Object>> packets(String type) {
            return outgoing.stream().filter(packet -> type.equals(packet.get("type"))).toList();
        }

        private void observeWire(Minecraft mc) {
            mc.getConnection().getConnection().channel().pipeline().addBefore(HandlerNames.PACKET_HANDLER,
                    PROFILE + "-video", new ChannelDuplexHandler() {
                        @Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                            if (message instanceof ServerboundCustomPayloadPacket wrapper) {
                                var payload = wrapper.payload();
                                long now = System.nanoTime();
                                if (payload instanceof GroupVideoPayloads.Selection selection && groupId.equals(selection.group())) {
                                    outgoing.add(Map.of("type", "Selection", "group", groupId, "nanos", now,
                                            "voice", selection.voice(), "members", selection.members()));
                                } else if (payload instanceof GroupVideoPayloads.VoiceMode mode && groupId.equals(mode.group())) {
                                    outgoing.add(Map.of("type", "VoiceMode", "group", groupId, "nanos", now));
                                } else if (payload instanceof GroupVideoPayloads.Request request && groupId.equals(request.group())
                                        && request.action() != GroupVideoPayloads.Action.SUBSCRIBE) {
                                    var packet = new LinkedHashMap<String, Object>();
                                    packet.put("type", request.action().name());
                                    packet.put("group", groupId);
                                    packet.put("call", request.call());
                                    packet.put("nanos", now);
                                    outgoing.add(packet);
                                }
                            }
                            ctx.write(message, promise);
                        }

                        @Override public void channelRead(ChannelHandlerContext ctx, Object message) {
                            if (message instanceof ClientboundCustomPayloadPacket wrapper) {
                                if (wrapper.payload() instanceof GroupVideoPayloads.Snapshot snapshot && groupId.equals(snapshot.group())) {
                                    snapshots.add(snapshot);
                                } else if (wrapper.payload() instanceof GroupVideoPayloads.VoiceMode mode && groupId.equals(mode.group())) {
                                    modes.add(mode);
                                }
                            }
                            ctx.fireChannelRead(message);
                        }
                    });
        }

        boolean frame() throws IOException, ReflectiveOperationException {
            var evidence = terminalRender.frame(origin);
            if (evidence == null) return false;
            var hangups = packets("HANGUP");
            var ended = snapshots.stream().filter(snapshot -> callId.equals(snapshot.call())
                    && snapshot.status() == GroupVideoPayloads.Status.ENDED).toList();
            evidence.put("outgoing", List.copyOf(outgoing));
            evidence.put("endedSnapshots", ended);
            write("group-video-terminal-return.json", evidence);
            require(outgoing.size() == packetBaseline + 1 && hangups.size() == 1
                            && callId.equals(hangups.getFirst().get("call"))
                            && modes.isEmpty()
                            && snapshots.stream().noneMatch(snapshot -> snapshot.members().stream().anyMatch(
                                    member -> member.actor().equals(candidates.getLast().actor())))
                            && !ended.isEmpty(),
                    "Wrong video terminal packets: " + outgoing + " snapshots=" + snapshots);
            terminalRender.requireReturn(evidence);
            restoreTerminalRender();
            markVoicePassed("group-video-terminal-return");
            return true;
        }
    }

    private static final class LiveAnimation {
        private enum Phase { FIRST, COVER, RETURN, DISABLED }
        private static final String TEXT = "April rain falls on the garden. Morning birds sing from the trees. Lanterns glow beside the quiet doorway.";
        private final GroupChatPage chat;
        private final boolean animation = HuhuTalkClientSettings.isMessageAnimationEnabled();
        private final boolean uiAnimation = HuhuTalkClientSettings.isUiAnimationEnabled();
        private GroupChatPage settings;
        private Request returnHistory;
        private final long charMillis = HuhuTalkClientSettings.getCharTypingMs();
        private final long maxMillis = HuhuTalkClientSettings.getMaxTypingMs();
        private final List<String> liveFrames = new ArrayList<>();
        private final List<String> coverFrames = new ArrayList<>();
        private Phase phase = Phase.FIRST;
        private CompletableFuture<Message> source;
        private UUID requestId;
        private List<?> deadlines;
        private List<Integer> composer;
        private long coverAt;
        private long coverClock;
        private boolean popped;

        private LiveAnimation(GroupChatPage chat) {
            this.chat = chat;
            HuhuTalkClientSettings.setUiAnimation(true);
            HuhuTalkClientSettings.setMessageAnimation(true);
            HuhuTalkClientSettings.setCharTypingMs(50);
            HuhuTalkClientSettings.setMaxTypingMs(1900);
        }

        private void restore() {
            HuhuTalkClientSettings.setUiAnimation(uiAnimation);
            HuhuTalkClientSettings.setMessageAnimation(animation);
            HuhuTalkClientSettings.setCharTypingMs(charMillis);
            HuhuTalkClientSettings.setMaxTypingMs(maxMillis);
        }

        private void send(Minecraft mc) {
            var server = mc.getSingleplayerServer();
            UUID id = group.id();
            UUID request = UUID.randomUUID();
            requestId = request;
            source = server.submit(() -> {
                try {
                    return GroupChatService.sendAsMaid(server, FIXTURE_MAIDS.getFirst(), id, request, TEXT);
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            });
        }

        private List<String> paintedSlices(int view, int bottom, long sequence) throws ReflectiveOperationException {
            int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class).invoke(chat, view);
            int top = layout(chat, "historyTop");
            var slices = new ArrayList<String>();
            for (var bubble : (List<?>) method(GroupChatPage.class, "bubbles").invoke(chat)) {
                int height = (int) method(GroupChatPage.class, "bubbleRowHeight", bubble.getClass()).invoke(chat, bubble);
                var sourceRow = field(bubble, "message", Message.class);
                if (sourceRow.sequence() == sequence && y + height > top && y < bottom) {
                    var metrics = field(bubble, "metrics", Object.class);
                    var text = new StringBuilder();
                    for (var line : field(metrics, "lines", List.class)) {
                        ((net.minecraft.util.FormattedCharSequence) line).accept((index, style, codePoint) -> {
                            text.appendCodePoint(codePoint);
                            return true;
                        });
                    }
                    slices.add(text.toString());
                }
                y += height;
            }
            return slices;
        }

        private void captureTransition(Minecraft mc, boolean push) throws ReflectiveOperationException, IOException {
            String file = push ? "group-animation-cover-middle" : "group-animation-return-middle";
            if (coverFrames.contains(file)
                    || field(PhoneOverlay.class, null, "transIsPush", Boolean.class) != push
                    || field(PhoneOverlay.class, null, "transFrom", Object.class) != (push ? chat : settings)
                    || field(PhoneOverlay.class, null, "transTo", Object.class) != (push ? settings : chat)) return;
            float progress = field(PhoneOverlay.class, null, "transRenderedProgress", Float.class);
            int movingX = field(PhoneOverlay.class, null, "transRenderedMoveX", Integer.class);
            int bubbleLeft = (int) method(ChatPage.class, "textBubbleLeft", int.class, int.class, int.class, boolean.class)
                    .invoke(null, 0, width(), 0, false);
            if (!(progress > 0 && progress < 1 && movingX > bubbleLeft + width() / 4 && movingX < width())) return;
            var playback = field(chat, "playback", Object.class);
            var message = source.join();
            if (field(playback, "active", Long.class) != message.sequence()) return;
            int view = layout(chat, "contentViewHeight");
            int bottom = (int) method(GroupChatPage.class, "historyBottom", int.class).invoke(chat, view);
            var slices = paintedSlices(view, bottom, message.sequence());
            if (slices.isEmpty() || slices.size() >= deadlines.size()) return;
            require(deadlines.equals(field(playback, "schedule", List.class))
                            && composer.equals(List.of(layout(chat, "composerLeft"), composerY(chat))),
                    "Transition changed the original deadlines or composer geometry");
            var details = new LinkedHashMap<String, Object>();
            details.put("progress", progress);
            details.put("movingX", movingX);
            details.put("sequence", message.sequence());
            details.put("paintedSlices", slices);
            details.put("schedule", deadlines);
            details.put("clockMillis", method(playback.getClass(), "now").invoke(playback));
            details.put("scrollOffset", layout(chat, "scrollOffset"));
            details.put("maxScroll", layout(chat, "maxScroll"));
            details.put("composer", composer);
            if (!push) details.put("historyRequest", returnHistory.id());
            saveShot(mc, new Shot(chat, file, details));
            coverFrames.add(file);
        }

        private boolean frame(Minecraft mc) throws ReflectiveOperationException, IOException {
            var current = PhoneOverlay.getCurrentPage();
            if (phase == Phase.RETURN && !popped && current != chat) {
                require(current == settings, "Group settings cover lost its bound page");
                captureTransition(mc, true);
                if (System.nanoTime() - coverAt >= Duration.ofMillis(420).toNanos() && phoneReady()) {
                    require(coverFrames.contains("group-animation-cover-middle"), "Missing drawn group cover interior");
                    back();
                    popped = true;
                    returnHistory = field(chat, "openingHistory", Request.class);
                    require(returnHistory != null && returnHistory == field(chat, "pending", Request.class)
                                    && returnHistory.action() == Action.HISTORY && returnHistory.cursor() == 0
                                    && returnHistory.group().equals(group.id()) && !hasMessage(chat, source.join()),
                            "Return did not request current group history with its prior rows discarded");
                }
                return false;
            }
            if (phase == Phase.RETURN && popped && current != chat) {
                throw new IllegalStateException("Group History return lost the original page");
            }
            if (current != chat) return false;
            if (!field(chat, "historyLoaded", Boolean.class)) {
                String status = field(chat, "status", String.class);
                require(status.isEmpty() || field(chat, "pending", Request.class) != null
                                || field(chat, "historyRetryGroup", UUID.class) != null,
                        "Group History did not authorize playback return: " + status);
                return false;
            }
            if (source == null) {
                if (!phoneReady()) return false;
                composer = List.of(layout(chat, "composerLeft"), composerY(chat));
                saveShot(mc, new Shot(chat, "group-animation-before", Map.of("composer", composer)));
                liveFrames.add("group-animation-before");
                send(mc);
                return false;
            }
            if (!source.isDone() || !hasMessage(chat, source.join())) return false;
            Message message = source.join();
            var playback = field(chat, "playback", Object.class);
            long active = field(playback, "active", Long.class);
            var schedule = field(playback, "schedule", List.class);
            int view = layout(chat, "contentViewHeight");
            int bottom = (int) method(GroupChatPage.class, "historyBottom", int.class).invoke(chat, view);
            var visible = visibleGroupSequences(chat, view, layout(chat, "historyTop"), bottom);
            int count = Collections.frequency(visible, message.sequence());
            require(composer.equals(List.of(layout(chat, "composerLeft"), composerY(chat))),
                    "Message playback moved the composer anchor");
            var facts = new LinkedHashMap<String, Object>();
            facts.put("request", requestId);
            facts.put("source", message);
            facts.put("composer", composer);
            facts.put("visibleSequences", visible);
            facts.put("visibleParts", count);
            var slices = paintedSlices(view, bottom, message.sequence());
            facts.put("paintedSlices", slices);
            int offset = layout(chat, "scrollOffset");
            int maxOffset = layout(chat, "maxScroll");
            facts.put("scrollOffset", offset);
            facts.put("maxScroll", maxOffset);
            require(offset == maxOffset, "Playback displaced the bottom-following group timeline");
            if (active == message.sequence()) {
                require(schedule.size() >= 3, "Shared splitter yielded fewer than three segments");
                if (count <= 0 || count >= schedule.size()) return false;
                facts.put("schedule", List.copyOf(schedule));
                if (phase == Phase.FIRST && !liveFrames.contains("group-animation-partial")) {
                    saveShot(mc, new Shot(chat, "group-animation-partial", facts));
                    liveFrames.add("group-animation-partial");
                } else if (phase == Phase.COVER && phoneReady()) {
                    deadlines = List.copyOf(schedule);
                    saveShot(mc, new Shot(chat, "group-animation-cover-before", facts));
                    coverFrames.add("group-animation-cover-before");
                    coverAt = System.nanoTime();
                    coverClock = (long) method(playback.getClass(), "now").invoke(playback);
                    click(width() - layout(chat, "rowHeight") / 2, layout(chat, "topBarHeight") / 2);
                    require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage && PhoneOverlay.getCurrentPage() != chat,
                            "Playback witness could not cover the chat via settings");
                    settings = (GroupChatPage) PhoneOverlay.getCurrentPage();
                    phase = Phase.RETURN;
                } else if (phase == Phase.RETURN && !coverFrames.contains("group-animation-resumed")) {
                    captureTransition(mc, false);
                    if (!phoneReady()) return false;
                    long elapsed = System.nanoTime() - coverAt;
                    long expectedClock = coverClock + Duration.ofNanos(elapsed).toMillis();
                    int due = 0;
                    for (Object deadline : deadlines) if ((long) deadline <= expectedClock) due++;
                    int displayed = field(playback, "visible", Integer.class);
                    // A render can land between the deadline and the following client tick.
                    if (displayed != due) return false;
                    require(deadlines.equals(schedule) && count == displayed,
                            "Authorized return restarted the clock or showed different slices");
                    facts.put("historyRequest", returnHistory.id());
                    facts.put("elapsedNanos", elapsed);
                    facts.put("clockMillis", expectedClock);
                    facts.put("due", due);
                    saveShot(mc, new Shot(chat, "group-animation-resumed", facts));
                    coverFrames.add("group-animation-resumed");
                }
                return false;
            }
            if (count == 0) return false;
            switch (phase) {
                case FIRST -> {
                    require(liveFrames.contains("group-animation-partial") && count >= 3,
                            "Live message reached full display without a drawn interior frame");
                    saveShot(mc, new Shot(chat, "group-animation-terminal", facts));
                    liveFrames.add("group-animation-terminal");
                    HuhuTalkClientSettings.setMessageAnimation(false);
                    phase = Phase.DISABLED;
                    send(mc);
                }
                case COVER -> throw new IllegalStateException("Covered message completed before settings could open");
                case RETURN -> {
                    require(coverFrames.contains("group-animation-resumed")
                                    && coverFrames.contains("group-animation-return-middle") && count == deadlines.size(),
                            "Authorized History did not restore the same source with interior progress");
                    saveShot(mc, new Shot(chat, "group-animation-cover-terminal", facts));
                    coverFrames.add("group-animation-cover-terminal");
                    markPassed(COVER_ANIMATION, coverFrames);
                    return true;
                }
                case DISABLED -> {
                    require(count == 1 && active == 0 && slices.size() == 1
                                    && slices.getFirst().replace(" ", "").equals(TEXT.replace(" ", "")),
                            "Disabled message animation did not immediately paint the complete reply in one bubble");
                    saveShot(mc, new Shot(chat, "group-animation-disabled", facts));
                    liveFrames.add("group-animation-disabled");
                    markPassed(LIVE_ANIMATION, liveFrames);
                    HuhuTalkClientSettings.setMessageAnimation(true);
                    phase = Phase.COVER;
                    send(mc);
                }
            }
            return false;
        }
    }

    private static void observeMenuFrame(Minecraft mc) throws ReflectiveOperationException, IOException {
        if (PhoneOverlay.getCurrentPage() != groupSettings) return;
        var motion = field(groupSettings, "memberMenuMotion", Object.class);
        var geometry = field(motion, "visible", Object.class);
        if (geometry == null) return;
        float progress = field(motion, "drawn", Float.class);
        boolean open = field(motion, "open", Boolean.class);
        String file = open ? (progress == 1 ? "group-member-menu-steady" : "group-member-menu-enter")
                : "group-member-menu-exit";
        if (MENU_FRAMES.contains(file)) return;
        int row = layout(groupSettings, "rowHeight");
        int view = layout(groupSettings, "contentViewHeight");
        float left = field(geometry, "left", Float.class);
        float top = field(geometry, "top", Float.class);
        float scale = field(geometry, "scale", Float.class);
        int w = field(geometry, "width", Integer.class);
        double hitX = left + w * scale / 2;
        double hitY = top + row * scale * 1.5;
        var hit = method(motion.getClass(), "rowAt", double.class, double.class, int.class, int.class, int.class);
        int inside = (int) hit.invoke(motion, hitX, hitY, row, width(), view);
        require(inside == (open ? 1 : -1), "Painted member menu row hit differs from its drawn bounds");
        saveShot(mc, new Shot(groupSettings, file, Map.of("progress", progress, "left", left, "top", top,
                "scale", scale, "width", w, "rowHeight", row, "hit", inside)));
        MENU_FRAMES.add(file);
        if (open && progress == 1) {
            require(MENU_FRAMES.contains("group-member-menu-enter"), "Missing drawn member menu entrance");
            int outsideX = left >= 2 ? (int) left - 1 : (int) Math.ceil(left + w * scale);
            require(outsideX >= 0 && outsideX < width()
                    && (int) hit.invoke(motion, outsideX, hitY, row, width(), view) == -1,
                    "Outside point hit the painted member menu");
            clickContent(groupSettings, outsideX, (int) hitY);
            require(PhoneOverlay.getCurrentPage() == groupSettings, "Outside menu click opened a profile");
            advance(Step.PREVIEW_TAP);
        }
    }

    private static void observePickerFrame(Minecraft mc) throws ReflectiveOperationException, IOException {
        boolean push = step == Step.VIDEO_PICKER;
        String file = push ? "group-picker-enter" : "group-picker-exit";
        if (PICKER_FRAMES.contains(file)) return;
        var tween = field(PhoneOverlay.class, null, "transTween", Object.class);
        if (tween == null || field(PhoneOverlay.class, null, "transIsPush", Boolean.class) != push) return;
        var moving = field(PhoneOverlay.class, null, push ? "transTo" : "transFrom", PhonePage.class);
        if (!(moving instanceof GroupChatPage picker) || field(picker, "callOrigin", GroupChatPage.class) == null) return;
        float raw = field(PhoneOverlay.class, null, "transRenderedProgress", Float.class);
        if (!(raw > 0 && raw < 1)) return;
        var selection = field(picker, "callSelection", Set.class);
        var before = List.copyOf(selection);
        var current = PhoneOverlay.getCurrentPage();
        int y = layout(picker, "settingsListY") + layout(picker, "settingsRowHeight") / 2;
        clickContent(picker, width() / 2, y);
        require(current == PhoneOverlay.getCurrentPage() && before.equals(List.copyOf(selection)),
                "Click during picker transition changed navigation or selected a row");
        saveShot(mc, new Shot(picker, file, Map.of("progress", raw, "push", push, "selection", before, "guardY", y)));
        PICKER_FRAMES.add(file);
    }

    private static final class GroupPanelMotion {
        private enum Phase { PREPARE, BASELINE, BOTTOM_OPEN, BOTTOM_CLOSE, ANCHOR, OPEN, REVERSE, DONE }

        private final GroupChatPage chat;
        private final boolean animation = HuhuTalkClientSettings.isUiAnimationEnabled();
        private final List<PanelFrame> frames = new ArrayList<>();
        private Phase phase = Phase.PREPARE;
        private CompletableFuture<List<Message>> seed;
        private String fixtureStatus = "observing";
        private int fixtureRows;
        private int attempt;
        private int closedComposer;
        private int anchorY;
        private long anchorSequence;
        private long started;
        private long priorFrame;
        private boolean clippedClick;
        private List<Integer> closingClick = List.of();

        private record PanelFrame(String phase, int attempt, long nanos, long frameGapNanos, long clickAgeNanos,
                                  int height, int target, int composerX, int composerY, int panelTop,
                                  int toolbarY, int offset, int maxOffset, List<Long> visible) {}

        private GroupPanelMotion(GroupChatPage chat) {
            this.chat = chat;
            HuhuTalkClientSettings.setUiAnimation(true);
        }

        private void prepare(Minecraft mc) throws ReflectiveOperationException {
            if (seed == null && layout(chat, "maxScroll") < 180) {
                fixtureStatus = "seed_pending";
                var server = mc.getSingleplayerServer();
                UUID id = group.id();
                var maid = FIXTURE_MAIDS.getFirst();
                seed = CompletableFuture.supplyAsync(() -> {
                    var rows = new ArrayList<Message>();
                    try {
                        for (int row = 1; row <= 24; row++) {
                            rows.add(GroupChatService.sendAsMaid(server, maid, id, UUID.randomUUID(),
                                    "Group panel motion history row " + row));
                        }
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                    return rows;
                }, server);
            }
            if (seed != null) {
                if (!seed.isDone()) return;
                fixtureStatus = "waiting_for_persisted_rows";
                var rows = seed.join();
                fixtureRows = 0;
                for (var row : rows) {
                    require(row != null, "Group panel fixture send did not persist a message");
                    if (hasMessage(chat, row)) fixtureRows++;
                }
                if (fixtureRows != rows.size()) return;
            }
            fixtureStatus = seed == null ? "existing_history_loaded" : "seeded_history_loaded";
            int view = layout(chat, "contentViewHeight");
            scroll(chat, layout(chat, "historyTop"), historyBottom(view), -10000);
            phase = Phase.BASELINE;
        }

        private int historyBottom(int view) throws ReflectiveOperationException {
            return (int) method(GroupChatPage.class, "historyBottom", int.class).invoke(chat, view);
        }

        private void toggle(int toolbarY) throws ReflectiveOperationException {
            int columns = field(ChatPage.class, null, "BOTTOM_ICONS", String[].class).length;
            int slotWidth = width() / columns;
            started = System.nanoTime();
            clickContent(chat, slotWidth * (columns - 1) + slotWidth / 2, toolbarY);
        }

        private boolean frame(Minecraft mc) throws IOException, ReflectiveOperationException {
            require(PhoneOverlay.getCurrentPage() == chat, "Group panel probe changed pages");
            if (phase == Phase.PREPARE) {
                prepare(mc);
                return false;
            }
            var extensions = field(chat, "extensions", ChatPage.class);
            int view = layout(chat, "contentViewHeight");
            int height = field(extensions, "drawnPanelHeight", Integer.class);
            int translation = view - layout(extensions, "phoneH");
            int panelTop = translation + (int) method(ChatPage.class, "panelTop", int.class).invoke(extensions, 0);
            int barTop = view - layout(extensions, "singleLineH");
            int toolbarY = (barTop + view) / 2;
            int composer = composerY(chat);
            int screenY = PhoneOverlay.getPhoneY() + PhoneOverlay.getStatusBarHeight() + layout(chat, "contentTop");
            int inputX = layout(chat, "composerLeft") + layout(chat, "composerWidth") / 2;
            int inputY = composer + layout(chat, "composerHeight") / 2;
            int top = layout(chat, "historyTop");
            int bottom = historyBottom(view);
            int offset = layout(chat, "scrollOffset");
            int maxOffset = layout(chat, "maxScroll");
            var visible = visibleGroupSequences(chat, view, top, bottom);
            long now = System.nanoTime();
            int target = layout(extensions, "targetPanelHeight");
            var sample = new PanelFrame(phase.name(), attempt, now, priorFrame == 0 ? 0 : now - priorFrame,
                    started == 0 ? 0 : now - started, height, target, PhoneOverlay.getPhoneX() + inputX,
                    screenY + inputY, screenY + panelTop, screenY + toolbarY, offset, maxOffset, visible);
            frames.add(sample);
            priorFrame = now;
            require(barTop - panelTop == height
                    && composer + layout(chat, "composerHeight") + layout(chat, "pad") == panelTop,
                    "Group composer and drawn extension separated: " + sample);
            if (phase == Phase.BASELINE || phase == Phase.BOTTOM_OPEN || phase == Phase.BOTTOM_CLOSE) {
                require(offset == maxOffset && !visible.isEmpty(), "Group history lost latest follow: " + sample);
            }
            if (phase == Phase.OPEN || phase == Phase.REVERSE) {
                int first = (int) method(GroupChatPage.class, "firstBubbleY", int.class).invoke(chat, view);
                require(first == anchorY && visible.contains(anchorSequence),
                        "Group scroll anchor moved during panel motion: " + sample);
            }
            switch (phase) {
                case BASELINE -> {
                    require(height == 0, "Group panel was already open before probe");
                    closedComposer = composer;
                    anchorSequence = visible.getLast();
                    toggle(toolbarY);
                    phase = Phase.BOTTOM_OPEN;
                }
                case BOTTOM_OPEN -> {
                    require(visible.getLast() == anchorSequence, "Group latest message disappeared during opening");
                    if (height == 0 || height != target) return false;
                    saveShot(mc, new Shot(chat, MOTION_CHECK + "-open", Map.of("frame", sample)));
                    var grid = method(ChatPage.class, "extraToolLayout").invoke(extensions);
                    int tile = layout(grid, "tileS");
                    int x = (int) method(grid.getClass(), "gridX", int.class).invoke(grid, 0) + tile / 2;
                    int y = (int) method(grid.getClass(), "gridY", int.class, int.class)
                            .invoke(grid, 0, panelTop - translation) + translation + tile / 2;
                    require(y >= panelTop && y < barTop, "Closing probe tool was outside the drawn panel");
                    require((int) method(ChatPage.class, "hitExtraTool", double.class, double.class)
                            .invoke(extensions, (double) x, (double) (y - translation)) >= 0,
                            "Closing probe tool was not hittable before close");
                    toggle(toolbarY);
                    require(field(extensions, "drawnPanelHeight", Integer.class) == height,
                            "Close lost the last rendered height");
                    clickContent(chat, x, y);
                    require(PhoneOverlay.getCurrentPage() == chat && mc.screen == null
                                    && field(extensions, "extPanelIcon", Integer.class) == -1,
                            "Closing panel forwarded a click on its old tool");
                    closingClick = List.of(PhoneOverlay.getPhoneX() + x, screenY + y);
                    phase = Phase.BOTTOM_CLOSE;
                }
                case BOTTOM_CLOSE -> {
                    require(visible.getLast() == anchorSequence, "Group latest message disappeared during closing");
                    if (height != 0) return false;
                    require(composer == closedComposer, "Composer did not return to its default position");
                    scroll(chat, top, bottom, Math.max(1, Math.min(maxOffset / 20, (bottom - top) / 36)));
                    phase = Phase.ANCHOR;
                }
                case ANCHOR -> {
                    require(offset > 0 && offset < maxOffset && visible.size() >= 3,
                            "Real wheel input did not establish an interior group history viewport");
                    fixtureStatus = seed == null ? "existing_anchor_observed" : "seeded_anchor_observed";
                    anchorY = (int) method(GroupChatPage.class, "firstBubbleY", int.class).invoke(chat, view);
                    anchorSequence = visible.get(1);
                    attempt++;
                    toggle(toolbarY);
                    phase = Phase.OPEN;
                }
                case OPEN -> {
                    if (height == 0) return false;
                    if (height == target) {
                        require(attempt < 6, "No usable partial group panel frame after " + attempt + " attempts");
                        toggle(toolbarY);
                        phase = Phase.REVERSE;
                        return false;
                    }
                    var grid = method(ChatPage.class, "extraToolLayout").invoke(extensions);
                    int tile = layout(grid, "tileS");
                    int y = (int) method(grid.getClass(), "gridY", int.class, int.class)
                            .invoke(grid, 0, panelTop - translation) + translation;
                    if (y >= barTop || y + tile <= barTop) return false;
                    int x = (int) method(grid.getClass(), "gridX", int.class).invoke(grid, 0) + tile / 2;
                    clickContent(chat, x, y);
                    require(PhoneOverlay.getCurrentPage() == chat && mc.screen == null,
                            "Clipped group tool activated");
                    var input = field(chat, "input", PhoneTextArea.class);
                    require(!input.focused(), "Composer already had focus before the partial-frame click");
                    clickContent(chat, inputX, inputY);
                    require(input.focused() && mc.screen instanceof PhoneTextCaptureScreen,
                            "Visible composer did not receive focus during partial panel draw");
                    mc.screen.onClose();
                    toggle(toolbarY);
                    require(field(extensions, "drawnPanelHeight", Integer.class) == height
                                    && field(extensions, "extPanelIcon", Integer.class) == -1,
                            "Partial reversal did not start at the last drawn height");
                    clippedClick = true;
                    phase = Phase.REVERSE;
                    saveShot(mc, new Shot(chat, MOTION_CHECK + "-partial",
                            Map.of("frame", sample, "clippedToolClick", List.of(x, y), "composerFocused", true)));
                }
                case REVERSE -> {
                    if (height != 0) return false;
                    require(composer == closedComposer, "Reversed group panel did not restore default composer geometry");
                    if (!clippedClick) {
                        attempt++;
                        toggle(toolbarY);
                        phase = Phase.OPEN;
                        return false;
                    }
                    saveShot(mc, new Shot(chat, MOTION_CHECK + "-closed", Map.of("frame", sample)));
                    scroll(chat, top, bottom, -10000);
                    phase = Phase.DONE;
                }
                case DONE -> {
                    require(height == 0 && offset == maxOffset, "Group composer did not settle closed at latest");
                    report("passed", "");
                    return true;
                }
                default -> throw new IllegalStateException("Unexpected group panel phase " + phase);
            }
            return false;
        }

        private void report(String status, String failure) throws IOException {
            HuhuTalkClientSettings.setUiAnimation(animation);
            write(MOTION_CHECK + ".json", Map.of("status", status, "failure", failure, "fixture", fixtureStatus,
                    "fixtureRowsObserved", fixtureRows, "attempts", attempt, "frames", frames,
                    "closingToolClick", closingClick, "anchorSequence", anchorSequence, "anchorFirstY", anchorY));
            var evidence = new ArrayList<>(List.of(MOTION_CHECK + ".json"));
            for (String suffix : List.of("-open", "-partial", "-closed")) {
                if (Files.exists(output().resolve(MOTION_CHECK + suffix + ".json"))) {
                    evidence.add(MOTION_CHECK + suffix + ".json");
                    evidence.add(MOTION_CHECK + suffix + ".png");
                }
            }
            PASSED.put(MOTION_CHECK, Map.of("status", status, "evidence", evidence));
        }
    }

    private static Map<String, Object> exerciseGroupViewport(GroupChatPage chat, Message incoming, Message outgoing)
            throws ReflectiveOperationException {
        var setScroll = method(PhonePage.class, "setScrollOffset", int.class);
        var messagesField = GroupChatPage.class.getDeclaredField("messages");
        var wraps = GroupChatPage.class.getDeclaredField("wraps");
        var status = GroupChatPage.class.getDeclaredField("status");
        messagesField.setAccessible(true);
        wraps.setAccessible(true);
        status.setAccessible(true);
        @SuppressWarnings("unchecked")
        var messages = (Map<Long, Message>) messagesField.get(chat);
        var saved = new LinkedHashMap<>(messages);
        int offset = layout(chat, "scrollOffset");
        String savedStatus = (String) status.get(chat);
        int view = layout(chat, "contentViewHeight");
        var firstY = method(GroupChatPage.class, "firstBubbleY", int.class);
        int bottom = (int) method(GroupChatPage.class, "historyBottom", int.class).invoke(chat, view);
        int top = layout(chat, "historyTop");
        int rows = layout(chat, "chatRowsHeight");
        require(top == 0, "An empty group status occupied a row");
        if (rows <= bottom) {
            require(offset == 0 && (int) firstY.invoke(chat, view) + rows == bottom,
                    "Short group history was not bottom aligned");
        }
        var observed = new LinkedHashMap<String, Object>();
        observed.put("top", top);
        observed.put("bottom", bottom);
        observed.put("scrollOffset", offset);
        observed.put("visibleSequences", visibleGroupSequences(chat, view, top, bottom));

        try {
            messages.clear();
            for (long sequence = 10_001; sequence <= 10_064; sequence++) {
                messages.put(sequence, new Message(sequence, incoming.sender(), "Viewport fixture", incoming.timestampMillis()));
            }
            wraps.set(chat, null);
            setScroll.invoke(chat, 0);
            require(layout(chat, "historyTop") == 0 && (int) firstY.invoke(chat, view) == 0,
                    "Earliest group message did not start at the empty status edge");
            require(visibleGroupSequences(chat, view, 0, bottom).getFirst() == 10_001L,
                    "Earliest group message was missing");
            int max = layout(chat, "maxScroll");
            require(max > bottom, "Fixed group history did not overflow the viewport");
            int body = layout(chat, "authorHeight");
            int avatar = (int) method(ChatPage.class, "textAvatarLeft", int.class, int.class, boolean.class)
                    .invoke(null, 0, width(), false);
            var target = method(GroupChatPage.class, "memberTargetAt", double.class, double.class);
            setScroll.invoke(chat, body + 1);
            require((int) firstY.invoke(chat, view) == -body - 1
                    && target.invoke(chat, avatar + 1.0, -1.0) == null
                    && target.invoke(chat, avatar + 1.0, 0.0) != null,
                    "Partially clipped group avatar did not honor the viewport edge");
            setScroll.invoke(chat, Integer.MAX_VALUE);
            require(layout(chat, "scrollOffset") == max
                    && visibleGroupSequences(chat, view, 0, bottom).getLast() == 10_064L,
                    "Latest group message was unreachable");
            status.set(chat, "Viewport fixture status");
            setScroll.invoke(chat, 0);
            int statusTop = layout(chat, "historyTop");
            require(statusTop == layout(chat, "rowHeight") && (int) firstY.invoke(chat, view) == statusTop,
                    "Visible status did not reserve its row");
            status.set(chat, "");
            setScroll.invoke(chat, body + 1);
            var before = visibleGroupSequences(chat, view, 0, bottom);
            var older = new Message(1, outgoing.sender(), "Earlier viewport fixture", incoming.timestampMillis());
            method(GroupChatPage.class, "mergeMessages", List.class, boolean.class, boolean.class, boolean.class)
                    .invoke(chat, List.of(older), false, true, false);
            require(before.equals(visibleGroupSequences(chat, view, 0, bottom)),
                    "Prepending group history moved the visible messages");
            observed.put("statusTop", statusTop);
            observed.put("longHistoryMax", max);
            observed.put("prependedVisibleSequences", before);
        } finally {
            messages.clear();
            messages.putAll(saved);
            wraps.set(chat, null);
            status.set(chat, savedStatus);
            setScroll.invoke(chat, offset);
        }
        require(hasMessage(chat, outgoing), "Restoring the viewport fixture lost the sent message");
        return observed;
    }

    private static List<Long> visibleGroupSequences(GroupChatPage chat, int view, int top, int bottom)
            throws ReflectiveOperationException {
        int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class).invoke(chat, view);
        var visible = new java.util.ArrayList<Long>();
        for (var bubble : (List<?>) method(GroupChatPage.class, "bubbles").invoke(chat)) {
            int height = (int) method(GroupChatPage.class, "bubbleRowHeight", bubble.getClass()).invoke(chat, bubble);
            if (y + height > top && y < bottom) {
                visible.add(((Message) method(bubble.getClass(), "message").invoke(bubble)).sequence());
            }
            y += height;
        }
        return visible;
    }

    static boolean fileRequestReady() throws ReflectiveOperationException {
        return System.nanoTime() - field(GroupItemPage.class, null, "lastRequestTime", Long.class)
                >= Duration.ofMillis(150).toNanos();
    }

    private static void requireFileDetails(GroupItemPage items) throws ReflectiveOperationException {
        require(group.id().equals(field(items, "group", Group.class).id())
                        && sentFile.attachment().equals(field(items, "attachment", UUID.class)),
                "File click opened details for a different group or attachment");
    }

    private static void requireFileResult(TransferResult result, State state) {
        require(group.id().equals(result.group()) && result.result() == GroupItemPayloads.Result.OK
                        && result.state() == state
                        && result.previews().equals(List.of(new GroupItemPayloads.Preview("minecraft:bread", 3))),
                "Wrong authoritative group file response: " + result);
    }

    private static FileBubble fileBubble(Minecraft mc, GroupChatPage chat, State state)
            throws ReflectiveOperationException {
        require(group.id().equals(field(chat, "group", Group.class).id()), "Wrong GROUP history source");
        require(sentFile.attachment() != null && Actor.player(mc.player.getUUID()).equals(sentFile.sender()),
                "Timeline ITEM is missing its attachment or outgoing sender");
        if (!hasMessage(chat, sentFile)) return null;
        var result = TransferResult.class.cast(method(GroupChatPage.class, "itemResult", Message.class)
                .invoke(chat, sentFile));
        if (result == null || result.state() != state) return null;
        requireFileResult(result, state);
        return visibleFileBubble(chat, sentFile, result.previews().getFirst(), Items.BREAD, true);
    }

    static FileBubble visibleFileBubble(GroupChatPage chat, Message file, GroupItemPayloads.Preview preview,
                                        net.minecraft.world.item.Item item, boolean outgoing)
            throws ReflectiveOperationException {
        var stack = ItemStack.class.cast(method(GroupChatPage.class, "fileStack", GroupItemPayloads.Preview.class)
                .invoke(null, preview));
        require(stack.is(item) && stack.getCount() == preview.count(), "Group file card did not resolve the item icon and count");

        int viewHeight = layout(chat, "contentViewHeight");
        int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class).invoke(chat, viewHeight);
        int bottom = (int) method(GroupChatPage.class, "historyBottom", int.class).invoke(chat, viewHeight);
        var bubbles = (List<?>) method(GroupChatPage.class, "bubbles").invoke(chat);
        for (var row : bubbles) {
            var message = method(row.getClass(), "message").invoke(row);
            int height = (int) method(GroupChatPage.class, "bubbleRowHeight", row.getClass()).invoke(chat, row);
            if (file.equals(message)) {
                int top = y + layout(chat, "authorHeight");
                if (top < layout(chat, "historyTop") || y + height > bottom) return null;
                var metrics = method(GroupChatPage.class, "fileMetrics", row.getClass(), int.class, int.class,
                        boolean.class).invoke(chat, row, 0, width(), outgoing);
                int left = layout(metrics, "left");
                int bodyWidth = layout(metrics, "width");
                String status = field(metrics, "status", String.class);
                require(layout(metrics, "shown") == 1 && !status.isBlank(), "File card lacks its preview or status");
                int incomingLeft = (int) method(ChatPage.class, "textBubbleLeft", int.class, int.class, int.class,
                        boolean.class).invoke(null, 0, width(), bodyWidth, false);
                require(outgoing ? left > incomingLeft : left == incomingLeft, "Incorrect file bubble alignment");
                return new FileBubble(left + bodyWidth / 2, top + 2, status);
            }
            y += height;
        }
        return null;
    }

    private static Map<String, Object> fileEvidence(State state, FileBubble bubble) {
        return Map.of("source", "GROUP", "group", group.id(), "attachment", sentFile.attachment(),
                "sequence", sentFile.sequence(), "item", "minecraft:bread", "count", 3,
                "recipient", SECOND_MAID, "direction", "outgoing", "state", state.name(), "status", bubble.status());
    }

    private static CompletableFuture<FileInventory> readFileInventory(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        UUID owner = mc.player.getUUID();
        return CompletableFuture.supplyAsync(() -> {
            var player = server.getPlayerList().getPlayer(owner);
            return new FileInventory(player.getInventory().getItem(ITEM_SLOT).isEmpty(),
                    backpackBread(FIXTURE_MAIDS.get(0)), backpackBread(FIXTURE_MAIDS.get(1)));
        }, server);
    }

    private static int backpackBread(EntityMaid maid) {
        var backpack = MaidGroupChatMembers.pickupBackpack(maid);
        int count = 0;
        for (int slot = 0; slot < backpack.getSlots(); slot++) {
            var stack = backpack.getStackInSlot(slot);
            if (stack.is(Items.BREAD)) count += stack.getCount();
        }
        return count;
    }

    private static int[] groupImagePoint(GroupChatPage chat, MessageType type, byte[] expected, String caption)
            throws ReflectiveOperationException {
        return groupImagePoint(chat, type, expected, caption, null);
    }

    private static int[] groupImagePoint(GroupChatPage chat, MessageType type, byte[] expected, String caption,
                                         Message expectedMessage) throws ReflectiveOperationException {
        var media = field(chat, "media", Object.class);
        var images = field(media, "images", Map.class);
        int viewHeight = layout(chat, "contentViewHeight");
        int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class).invoke(chat, viewHeight);
        int bottom = (int) method(GroupChatPage.class, "historyBottom", int.class).invoke(chat, viewHeight);
        var bubbles = (List<?>) method(GroupChatPage.class, "bubbles").invoke(chat);
        for (var bubble : bubbles) {
            var message = (Message) method(bubble.getClass(), "message").invoke(bubble);
            var preview = images.get(message.attachment());
            if ((expectedMessage == null || expectedMessage.equals(message))
                    && message.type() == type && message.text().equals(caption) && preview != null
                    && Arrays.equals(expected, field(preview, "original", byte[].class))) {
                require(PhotoLibrary.getOrLoadTexture(field(preview, "key", String.class)) != null,
                        "Group media did not upload a texture");
                int imageY = y + layout(chat, "authorHeight")
                        + (int) method(GroupChatPage.class, "imageOffset", bubble.getClass()).invoke(chat, bubble);
                var box = method(media.getClass(), "imageLayout", Message.class, int.class, int.class, int.class,
                        boolean.class).invoke(media, message, 0, imageY, width(), true);
                int visibleTop = Math.max(imageY, layout(chat, "historyTop"));
                int visibleBottom = Math.min(imageY + layout(box, "height"), bottom);
                if (visibleTop < visibleBottom) {
                    return new int[]{layout(box, "left") + layout(box, "width") / 2, (visibleTop + visibleBottom) / 2};
                }
            }
            y += (int) method(GroupChatPage.class, "bubbleRowHeight", bubble.getClass()).invoke(chat, bubble);
        }
        return null;
    }

    private static void openVisualGroup(Group group) throws ReflectiveOperationException {
        var chat = (GroupChatPage) method(GroupChatPage.class, "chat", Group.class).invoke(null, group);
        PhoneOverlay.pushPage(chat);
    }

    private static void captureDirectorReply(GroupChatPage chat, Message target, boolean start)
            throws ReflectiveOperationException {
        int view = layout(chat, "contentViewHeight");
        int top = layout(chat, "historyTop");
        int bottom = (int) method(GroupChatPage.class, "historyBottom", int.class).invoke(chat, view);
        int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class).invoke(chat, view)
                + layout(chat, "scrollOffset");
        int first = Integer.MAX_VALUE;
        int last = Integer.MIN_VALUE;
        var bubbles = (List<?>) method(GroupChatPage.class, "bubbles").invoke(chat);
        for (var bubble : bubbles) {
            int height = (int) method(GroupChatPage.class, "bubbleRowHeight", bubble.getClass()).invoke(chat, bubble);
            if (target.equals(method(bubble.getClass(), "message").invoke(bubble))) {
                first = Math.min(first, y);
                last = y + height;
            }
            y += height;
        }
        require(first <= last, "Could not find the true model reply in the rendered history");
        int offset = start ? first - top - 5 : last - bottom + 5;
        method(PhonePage.class, "setScrollOffset", int.class).invoke(chat, offset);
        capture(chat, start ? "director-long-reply-start" : "director-long-reply-end",
                Map.of("sender", target.sender(), "characters", target.text().codePointCount(0, target.text().length()),
                        "replyHeight", last - first, "historyHeight", bottom - top,
                        "scrollOffset", layout(chat, "scrollOffset"), "sequence", target.sequence()));
    }

    private static boolean privateImageReady(ChatPage chat) throws ReflectiveOperationException {
        boolean caption = false;
        for (var message : field(chat, "messages", List.class)) {
            caption |= MEDIA_CAPTION.equals(method(message.getClass(), "text").invoke(message));
            String key = field(message, "image", String.class);
            if (caption && key != null && !key.startsWith("player_loading_") && PhotoLibrary.getOrLoadTexture(key) != null) {
                var image = method(ChatPage.class, "chatImage", message.getClass()).invoke(chat, message);
                require(Arrays.equals(field(image, "size", int[].class), new int[]{144, 92}),
                        "Unexpected private-chat image dimensions");
                return true;
            }
        }
        return false;
    }

    private static PhonePage requirePage(String simpleName) {
        var page = PhoneOverlay.getCurrentPage();
        if (page instanceof PhonePage phone && simpleName.equals(phone.getClass().getSimpleName())) return phone;
        throw new IllegalStateException("Expected " + simpleName + ", got " + page);
    }

    private static ProfileAlbum.View profileView(PhonePage page) throws ReflectiveOperationException {
        return field(Class.forName("com.huhutalk.phone.pages.ProfileMediaPage"), page, "profile", ProfileAlbum.View.class);
    }

    private static int pictureCount(PhonePage page) throws ReflectiveOperationException {
        return field(Class.forName("com.huhutalk.phone.pages.ProfileMediaPage"), page, "textures", Map.class).size();
    }

    private static void openNickname(PhonePage settings) throws ReflectiveOperationException {
        var row = method(settings.getClass(), "nicknameRow").invoke(settings);
        int top = layout(row, "top");
        require(top == layout(settings, "pad"), "Nickname is not the first settings row");
        clickContent(settings, width() / 2, top + layout(row, "height") / 2 - layout(settings, "scrollOffset"));
        require(field(settings, "editingNickname", Boolean.class), "Nickname editor did not open");
    }

    private static byte[] fixturePhoto(int seed) throws IOException {
        var image = new BufferedImage(144, 92, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(new java.awt.Color(38 + 21 * seed, 96 + 12 * seed, 153 - 14 * seed));
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setColor(java.awt.Color.WHITE);
            graphics.fillRect(12 + 15 * seed, 14, 31, 54);
            graphics.setColor(java.awt.Color.BLACK);
            graphics.drawString("Field " + seed, 13, 85);
        } finally {
            graphics.dispose();
        }
        var png = new ByteArrayOutputStream();
        require(ImageIO.write(image, "PNG", png), "Could not encode the fixture photo");
        return png.toByteArray();
    }

    private static GroupPhoneSpaceRandomLikeScenario randomLikeScenario;

    private static Fixture prepare(ServerPlayer owner) {
        require(owner != null, "Local player did not join the integrated server");
        var server = owner.getServer();
        require(!server.isDedicatedServer() && world(server).equals(expectedWorld()), "Unexpected fixture world");
        var level = owner.serverLevel();
        server.setDifficulty(Difficulty.PEACEFUL, true);
        owner.setGameMode(GameType.SURVIVAL);
        level.setDayTime(6000);
        owner.getInventory().setItem(ITEM_SLOT, new ItemStack(Items.BREAD, 3));
        try {
            // Disable both automatic openings and model replies to player messages in the isolated world.
            Files.writeString(world(server).resolve("huhutalk_group_scheduling.json"),
                    JSON.toJson(Map.of("autonomousEnabled", false, "playerRounds", 0, "autonomousRounds", 0,
                            "autonomousGroups", List.of(), "disabledGroups", List.of(), "disabledMaids", List.of())));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        try {
            if (!DIRECTOR_VISUAL && !LEGACY_CREATE && !GROUP_SETTINGS_ONLY) {
                sponsorFixture = GroupPhoneSponsorSourceScenario.Fixture.install(owner);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return new Fixture(spawn(owner, FIRST_MAID, -1.5), spawn(owner, SECOND_MAID, 1.5));
    }

    static Actor spawn(ServerPlayer owner, String name, double offset) {
        var maid = new EntityMaid(owner.serverLevel());
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.setNoAi(true);
        maid.setCustomName(Component.literal(name));
        maid.setPos(owner.getX() + offset, owner.getY(), owner.getZ() + 2.5);
        String id = MaidStableIdHelper.getOrCreateStableId(maid);
        FIXTURE_MAIDS.add(maid);
        require(owner.serverLevel().addFreshEntity(maid), "Could not spawn " + name);
        return Actor.maid(UUID.fromString(id));
    }

    private static void clickRecipientHeader(GroupItemPage items) throws ReflectiveOperationException {
        clickContent(items, width() / 2, layout(items, "pad") + layout(items, "rowHeight") / 2);
    }

    static void clickRow(PhonePage page, String top, int row) throws ReflectiveOperationException {
        int height = layout(page, "rowHeight");
        int y = layout(page, top) + row * height - layout(page, "scrollOffset") + height / 2;
        clickContent(page, width() / 2, y);
    }

    static boolean clickItemRow(GroupItemPage page, int row) throws ReflectiveOperationException {
        int top = layout(page, "header");
        int bottom = layout(page, "contentViewHeight") - layout(page, "footer");
        int offset = layout(page, "scrollOffset");
        int rowHeight = layout(page, "rowHeight");
        int y = top + row * rowHeight - offset + rowHeight / 2;
        require(top < bottom, "Item picker list has no visible rows");
        if (y >= top && y < bottom) {
            clickContent(page, width() / 2, y);
            return true;
        }
        scroll(page, top, bottom, y < top ? 1 : -1);
        require(layout(page, "scrollOffset") != offset, "Could not scroll the item picker to row " + row);
        return false;
    }

    static void scroll(PhonePage page, int top, int bottom, double delta) throws ReflectiveOperationException {
        int y = PhoneOverlay.getPhoneY() + PhoneOverlay.getStatusBarHeight() + layout(page, "contentTop");
        PhoneOverlay.handleMouseScroll(PhoneOverlay.getPhoneX() + width() / 2.0, y + (top + bottom) / 2.0, delta);
        phoneRenderedLastFrame = false;
    }

    static void back() {
        int y = PhoneOverlay.getStatusBarHeight() + 2;
        require(PhoneOverlay.handlePhoneLocalMouse(2, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_PRESS),
                "Phone did not handle the back click");
        PhoneOverlay.handlePhoneLocalMouse(2, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_RELEASE);
    }

    private static boolean mode(GroupChatPage settings, String expected) throws ReflectiveOperationException {
        return expected.equals(field(settings, "settingsView", Enum.class).name());
    }

    static void searchFor(Minecraft mc, String query) {
        require(mc.screen instanceof PhoneTextCaptureScreen, "Search did not open the keyboard");
        for (char character : query.toCharArray()) require(mc.screen.charTyped(character, 0), "Search did not accept input");
        confirmKeyboard(mc);
    }

    private static void confirmKeyboard(Minecraft mc) {
        require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null,
                "Enter did not confirm and close the keyboard");
    }

    private static void exerciseMentionEscape(Minecraft mc, GroupChatPage chat) throws ReflectiveOperationException {
        var input = field(chat, "input", PhoneTextArea.class);
        editComposerEnd(mc, chat);
        mc.screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0); // trailing space
        mc.screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0); // structured mention
        require(input.value().isEmpty(), "Backspace did not remove the whole mention");
        escape(mc);
        require(input.value().isEmpty() && draftMentions(chat).isEmpty(), "Escape restored the deleted mention");

        editComposerEnd(mc, chat);
        require(input.value().isEmpty(), "Refocusing restored the deleted mention");
        typeComposer(mc, "note @");
        require(mc.screen == null && field(chat, "mentionStart", Integer.class) >= 0, "Mention picker did not open");
        escape(mc);
        require(PhoneOverlay.getCurrentPage() == chat && field(chat, "mentionStart", Integer.class) == -1
                        && input.value().equals("note @"), "Escape did not close the picker and keep the draft");
        editComposerEnd(mc, chat);
        mc.screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0);
        typeComposer(mc, "@");
        back();
        require(PhoneOverlay.getCurrentPage() == chat && field(chat, "mentionStart", Integer.class) == -1
                        && input.value().equals("note @"), "Phone Back did not close the picker and keep the draft");
        editComposerEnd(mc, chat);
        mc.screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0);
        escape(mc);

        quoteIncoming(chat);
        var groupField = GroupChatPage.class.getDeclaredField("group");
        groupField.setAccessible(true);
        var original = field(chat, "group", Group.class);
        // Give the second picker row the same label while retaining its distinct actor.
        var members = original.members().stream().map(member -> member.actor().equals(fixture.second())
                ? new Member(member.actor(), original.member(fixture.first()).name(), member.owner()) : member).toList();
        groupField.set(chat, new Group(original.id(), original.name(), members));
        try {
            editComposerEnd(mc, chat);
            typeComposer(mc, "@");
            selectMention(chat, fixture.first());
            editComposerEnd(mc, chat);
            typeComposer(mc, "@");
            selectMention(chat, fixture.second());
            String kept = "note @" + FIRST_MAID + " ";
            require(input.value().equals(kept + "@" + FIRST_MAID + " ")
                            && draftMentions(chat).equals(List.of(new Mention(fixture.first(), "note ".length()),
                            new Mention(fixture.second(), kept.length()))),
                    "Picker did not insert two same-name members with distinct identities");
            editComposerEnd(mc, chat);
            // Vanilla reads Shift from the live GLFW state, so select on the real widget.
            var box = field(PhoneTextCaptureScreen.class, mc.screen, "box", EditBox.class);
            box.moveCursor(-1, true);
            box.moveCursor(-1, true);
            mc.screen.keyPressed(GLFW.GLFW_KEY_DELETE, 0, 0);
            require(input.value().equals(kept), "Selection deletion did not remove only the second mention");
            typeComposer(mc, "ok!");
            escape(mc);
            require(input.value().equals(kept + "ok!")
                            && draftMentions(chat).equals(List.of(new Mention(fixture.first(), "note ".length())))
                            && mentionQuote.equals(field(chat, "draftQuote", Quote.class))
                            && field(chat, "pending", Request.class) == null,
                    "Escape changed the edited text, mentions, quote, or sent the draft");
            capture(chat, "group-mention-escape", Map.of("draft", input.value(), "mentions", draftMentions(chat),
                    "removedTarget", fixture.second(), "quote", mentionQuote));
        } finally {
            groupField.set(chat, original);
        }
    }

    static boolean clickGroupSetting(GroupChatPage settings, String key) throws ReflectiveOperationException {
        int top = layout(settings, "sectionsY");
        int height = layout(settings, "settingsRowHeight");
        String title = PhoneText.tr("gui.huhutalk.group_chat." + key);
        for (var section : (List<?>) method(GroupChatPage.class, "settingsSections").invoke(settings)) {
            top += (int) method(GroupChatPage.class, "sectionTitleHeight", section.getClass()).invoke(settings, section);
            for (var row : (List<?>) method(section.getClass(), "rows").invoke(section)) {
                if (((String) method(row.getClass(), "label").invoke(row)).endsWith(title)) {
                    return clickVisibleTextRow(settings, width() / 2, top + height / 2, 0);
                }
                top += height;
            }
            top += layout(settings, "settingsGap");
        }
        throw new IllegalStateException("Group settings did not list " + key);
    }

    static boolean positionScheduling(GroupChatPage settings, int firstRow) throws ReflectiveOperationException {
        int target = Math.min(firstRow * layout(settings, "rowHeight"), layout(settings, "maxScroll"));
        int distance = layout(settings, "scrollOffset") - target;
        if (distance == 0) return true;
        double speed = Double.class.cast(method(settings.getClass(), "scrollSpeed").invoke(settings));
        scroll(settings, layout(settings, "rowsTop"), layout(settings, "contentViewHeight"),
                (distance + Math.copySign(0.25, distance)) / speed);
        return false;
    }

    static boolean clickTextProfileRow(GroupChatPage settings, int row, int x) throws ReflectiveOperationException {
        return clickSchedulingRow(settings, layout(settings, "autonomyRows") + row, x);
    }

    static int groupScheduleSwitchCenter(GroupChatPage settings) throws ReflectiveOperationException {
        int left = layout(settings, "scheduleSwitchLeft");
        return left + (layout(settings, "rowWidth") - left + layout(settings, "pad")) / 2;
    }

    static boolean clickSchedulingRow(GroupChatPage settings, int row, int x) throws ReflectiveOperationException {
        int top = layout(settings, "rowsTop");
        int height = layout(settings, "rowHeight");
        return clickVisibleTextRow(settings, x, top + row * height + height / 2, top);
    }

    private static boolean clickVisibleTextRow(GroupChatPage settings, int x, int logicalY, int top)
            throws ReflectiveOperationException {
        int bottom = layout(settings, "contentViewHeight");
        int y = logicalY - layout(settings, "scrollOffset");
        if (y < top || y >= bottom) {
            scroll(settings, top, bottom, y < top ? 1 : -1);
            return false;
        }
        clickContent(settings, x, y);
        return true;
    }

    private static void verifyTextOverride(Minecraft mc, boolean overridden) throws IOException {
        verifyOverride(mc, "groupTextOverrides", overridden ? TEXT_OVERRIDE : null);
    }

    static void verifyOverride(Minecraft mc, String key, Object expected) throws IOException {
        var file = world(mc.getSingleplayerServer()).resolve("huhutalk_group_scheduling.json");
        var document = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var overrides = document.getAsJsonObject(key);
        var stored = overrides == null ? null : overrides.get(group.id().toString());
        require(expected == null ? stored == null : JSON.toJsonTree(expected).equals(stored),
                "Unexpected on-disk " + key + " entry for " + group.id() + ": " + stored);
    }

    private static void openArchiveSetting(GroupChatPage settings) throws ReflectiveOperationException {
        int top = layout(settings, "sectionsY");
        int height = layout(settings, "settingsRowHeight");
        String title = PhoneText.tr("gui.huhutalk.conversation_archive.title");
        for (var section : (List<?>) method(GroupChatPage.class, "settingsSections").invoke(settings)) {
            top += (int) method(GroupChatPage.class, "sectionTitleHeight", section.getClass()).invoke(settings, section);
            for (var row : (List<?>) method(section.getClass(), "rows").invoke(section)) {
                if (((String) method(row.getClass(), "label").invoke(row)).endsWith(title)) {
                    int view = layout(settings, "contentViewHeight");
                    if (top + height / 2 >= view) {
                        settings.mouseScrolled(width() / 2.0, layout(settings, "contentTop") + view / 2.0, -100);
                    }
                    clickContent(settings, width() / 2, top + height / 2 - layout(settings, "scrollOffset"));
                    return;
                }
                top += height;
            }
            top += layout(settings, "settingsGap");
        }
        throw new IllegalStateException("Group settings did not list the archive");
    }

    private static boolean archiveReady(Object page) throws ReflectiveOperationException {
        if (page != archivePage || field(archivePage, "pending", Read.class) != null) return false;
        var status = field(archivePage, "status", Status.class);
        var result = archiveResults();
        require(status == Status.OK && result != archiveSearchBefore
                        && archiveRead.query().equals(field(archivePage, "queried", String.class)),
                "Archive request " + archiveRead.id() + " completed with " + status + ". "
                        + archiveSearchDetails(result.rows()));
        // Keep consecutive searches outside the server's 150 ms read limit.
        return System.nanoTime() - stepSince >= Duration.ofMillis(250).toNanos();
    }

    private static void observeArchiveRead(String query) throws ReflectiveOperationException {
        archiveSearchBefore = archiveResults();
        archiveRead = field(archivePage, "pending", Read.class);
        require(archiveRead != null && query.equals(archiveRead.query()) && archiveRead.before() == 0
                        && archiveRead.target() == null,
                "Expected archive query '" + query + "', got " + archiveRead);
    }

    private static ConversationArchive.Page archiveResults() throws ReflectiveOperationException {
        return field(archivePage, "search", ConversationArchive.Page.class);
    }

    private static List<Map<String, String>> archiveRowIdentities(List<ConversationArchive.Row> rows) {
        return rows.stream().map(row -> Map.of("id", row.id(), "author", row.author())).toList();
    }

    private static String archiveSearchDetails(List<ConversationArchive.Row> rows) {
        return "Archive search '" + archiveRead.query() + "' expected id=" + mentionQuote.id()
                + ", author=" + mentionQuote.author() + "; returned " + archiveRowIdentities(rows);
    }

    private static void typeArchiveQuery(Minecraft mc, String query) throws ReflectiveOperationException {
        var input = field(archivePage, "input", PhoneTextArea.class);
        clickContent(archivePage, layout(archivePage, "pad") * 2,
                layout(archivePage, "pad") + layout(archivePage, "controlHeight") / 2);
        require(mc.screen instanceof PhoneTextCaptureScreen, "Archive search did not open the keyboard");
        // The vanilla Ctrl+A shortcut reads physical modifier keys, so replace the text with plain key events.
        require(mc.screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "Archive search did not move the caret");
        int characters = input.value().codePointCount(0, input.value().length());
        for (int index = 0; index < characters; index++) {
            require(mc.screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0), "Archive search did not erase the old query");
        }
        typeComposer(mc, query);
        require(query.equals(input.value()), "Expected archive input '" + query + "', got '" + input.value() + "'");
        confirmKeyboard(mc);
        observeArchiveRead(query);
    }

    private static void requireQuoteSend(GroupChatPage chat, String text, String quoteId) throws ReflectiveOperationException {
        var request = field(chat, "pending", Request.class);
        require(request != null && request.action() == Action.SEND_QUOTE && text.equals(request.text())
                        && quoteId.equals(request.quoteId()),
                "Composer did not submit the quote " + quoteId + " with '" + text + "'");
    }

    private static void pressArchiveSource(GroupChatPage chat, long sequence) throws ReflectiveOperationException {
        int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class)
                .invoke(chat, layout(chat, "contentViewHeight"));
        for (var bubble : (List<?>) method(GroupChatPage.class, "bubbles").invoke(chat)) {
            var message = (Message) method(bubble.getClass(), "message").invoke(bubble);
            if (message.sequence() == sequence) {
                var metrics = method(bubble.getClass(), "metrics").invoke(bubble);
                int bubbleWidth = layout(metrics, "bubbleWidth");
                int left = (int) method(ChatPage.class, "textBubbleLeft", int.class, int.class, int.class, boolean.class)
                        .invoke(null, 0, width(), bubbleWidth, false);
                pressAtContent(chat, left + bubbleWidth / 2, y + layout(chat, "authorHeight")
                        + layout(metrics, "bubbleHeight") / 2);
                return;
            }
            y += (int) method(GroupChatPage.class, "bubbleRowHeight", bubble.getClass()).invoke(chat, bubble);
        }
        throw new IllegalStateException("Focused source bubble was missing");
    }

    private static void quoteIncoming(GroupChatPage chat) throws ReflectiveOperationException {
        var bubble = ((List<?>) method(GroupChatPage.class, "bubbles").invoke(chat)).getFirst();
        var metrics = method(bubble.getClass(), "metrics").invoke(bubble);
        int bubbleWidth = layout(metrics, "bubbleWidth");
        int left = (int) method(ChatPage.class, "textBubbleLeft", int.class, int.class, int.class, boolean.class)
                .invoke(null, 0, width(), bubbleWidth, false);
        int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class)
                .invoke(chat, layout(chat, "contentViewHeight"));
        y += layout(chat, "contentTop") + layout(chat, "authorHeight") + layout(metrics, "bubbleHeight") / 2;
        require(chat.beginPrimaryHold(left + bubbleWidth / 2, y), "Incoming bubble did not accept a quote gesture");
        chat.endPrimaryHold(false, true);
        mentionQuote = field(chat, "draftQuote", Quote.class);
        require(mentionQuote != null && mentionQuote.sequence() == incoming.join().sequence(),
                "Long press did not quote the incoming message");
    }

    private static List<?> draftMentions(GroupChatPage chat) throws ReflectiveOperationException {
        var draft = field(chat, "mentions", Object.class);
        return (List<?>) method(draft.getClass(), "mentions", Group.class)
                .invoke(draft, field(chat, "group", Group.class));
    }

    private static void selectMention(GroupChatPage chat, Actor actor) throws ReflectiveOperationException {
        var choices = members(chat, "mentionChoices");
        int row = indexOf(choices, actor) - field(chat, "mentionOffset", Integer.class);
        require(row >= 0, "Mention picker is missing " + actor);
        int top = (int) method(chat.getClass(), "mentionPickerTop", int.class, int.class)
                .invoke(chat, composerY(chat), choices.size());
        int height = layout(chat, "rowHeight");
        clickContent(chat, width() / 2, top + height * row + height / 2);
        require(field(chat, "mentionStart", Integer.class) == -1, "Mention picker did not close on selection");
    }

    private static void editComposerEnd(Minecraft mc, GroupChatPage chat) throws ReflectiveOperationException {
        clickComposer(chat, layout(chat, "composerLeft") + layout(chat, "composerWidth") / 2);
        require(mc.screen instanceof PhoneTextCaptureScreen, "Group draft did not open for editing");
        mc.screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0);
    }

    private static void typeComposer(Minecraft mc, String text) {
        for (char character : text.toCharArray()) {
            require(mc.screen instanceof PhoneTextCaptureScreen && mc.screen.charTyped(character, 0),
                    "Group composer did not accept input");
        }
    }

    private static void escape(Minecraft mc) {
        mc.keyboardHandler.keyPress(mc.getWindow().getWindow(), GLFW.GLFW_KEY_ESCAPE, 0, GLFW.GLFW_PRESS, 0);
        require(mc.screen == null, "Escape did not leave the group page visible");
    }

    private static void clickComposer(GroupChatPage chat, int x) throws ReflectiveOperationException {
        clickContent(chat, x, composerY(chat) + layout(chat, "composerHeight") / 2);
    }

    private static int composerY(GroupChatPage chat) throws ReflectiveOperationException {
        return (int) method(chat.getClass(), "composerY", int.class).invoke(chat, layout(chat, "contentViewHeight"));
    }

    private static boolean attachmentToolVisible(GroupChatPage chat, String toolName) throws ReflectiveOperationException {
        var extensions = field(chat, "extensions", ChatPage.class);
        int toolId = field(ChatPage.class, null, toolName, Integer.class);
        int[] tools = (int[]) method(ChatPage.class, "visibleExtraTools").invoke(extensions);
        int index = 0;
        while (index < tools.length && tools[index] != toolId) index++;
        require(index < tools.length, "Attachment panel did not show the requested tool");
        var grid = method(ChatPage.class, "extraToolLayout").invoke(extensions);
        int size = layout(grid, "tileS");
        int panelTop = (int) method(ChatPage.class, "panelTop", int.class).invoke(extensions, 0);
        int x = (int) method(grid.getClass(), "gridX", int.class).invoke(grid, index);
        int y = (int) method(grid.getClass(), "gridY", int.class, int.class).invoke(grid, index, panelTop);
        int centerX = x + size / 2;
        int centerY = y + size / 2;
        int panelBottom = (int) method(ChatPage.class, "extBarTop", int.class).invoke(extensions, 0);
        return field(extensions, "drawnPanelIcon", Integer.class) == 4
                && x >= 0 && x + size <= width() && y >= panelTop && y + size <= panelBottom
                && (int) method(ChatPage.class, "hitExtraTool", double.class, double.class)
                .invoke(extensions, (double) centerX, (double) centerY) == toolId;
    }

    private static void clickAttachmentTool(GroupChatPage chat, String toolName) throws ReflectiveOperationException {
        var extensions = field(chat, "extensions", ChatPage.class);
        int toolId = field(ChatPage.class, null, toolName, Integer.class);
        int[] tools = (int[]) method(ChatPage.class, "visibleExtraTools").invoke(extensions);
        int index = 0;
        while (index < tools.length && tools[index] != toolId) index++;
        require(index < tools.length && attachmentToolVisible(chat, toolName), "Attachment tool is not drawn and hittable");
        var grid = method(ChatPage.class, "extraToolLayout").invoke(extensions);
        int size = layout(grid, "tileS");
        int panelTop = (int) method(ChatPage.class, "panelTop", int.class).invoke(extensions, 0);
        int centerX = (int) method(grid.getClass(), "gridX", int.class).invoke(grid, index) + size / 2;
        int centerY = (int) method(grid.getClass(), "gridY", int.class, int.class).invoke(grid, index, panelTop) + size / 2;
        clickContent(chat, centerX, layout(chat, "contentViewHeight") - layout(extensions, "phoneH") + centerY);
    }

    private static void observeVoiceWire(Minecraft mc, UUID group) {
        mc.getConnection().getConnection().channel().pipeline().addBefore(HandlerNames.PACKET_HANDLER,
                PROFILE + "-voice", new ChannelDuplexHandler() {
                    @Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                        if (message instanceof ServerboundCustomPayloadPacket wrapper) {
                            var payload = wrapper.payload();
                            long now = System.nanoTime();
                            if (payload instanceof GroupVideoPayloads.Selection selection && group.equals(selection.group())) {
                                VOICE_OUTGOING.add(Map.of("type", "Selection", "nanos", now,
                                        "voice", selection.voice(), "members", selection.members()));
                            } else if (payload instanceof GroupVideoPayloads.VoiceMode mode && group.equals(mode.group())) {
                                VOICE_OUTGOING.add(Map.of("type", "VoiceMode", "nanos", now));
                            } else if (payload instanceof GroupVideoPayloads.Request request && group.equals(request.group())
                                    && (request.action() == GroupVideoPayloads.Action.OPEN
                                    || request.action() == GroupVideoPayloads.Action.JOIN)) {
                                VOICE_OUTGOING.add(Map.of("type", request.action().name(), "nanos", now));
                            }
                        }
                        ctx.write(message, promise);
                    }

                    @Override public void channelRead(ChannelHandlerContext ctx, Object message) {
                        if (message instanceof ClientboundCustomPayloadPacket wrapper
                                && wrapper.payload() instanceof GroupVideoPayloads.Snapshot snapshot
                                && group.equals(snapshot.group())) {
                            var sample = new LinkedHashMap<String, Object>();
                            sample.put("nanos", System.nanoTime());
                            sample.put("call", snapshot.call());
                            sample.put("status", snapshot.status());
                            sample.put("members", snapshot.members());
                            sample.put("ownedMaids", snapshot.ownedMaids());
                            VOICE_SNAPSHOTS.add(sample);
                        }
                        ctx.fireChannelRead(message);
                    }
                });
    }

    private static Map<String, Object> prepareVoiceMaid(MinecraftServer server, Group group, Actor actor) {
        var details = new LinkedHashMap<String, Object>();
        details.put("actorUuid", actor.id());
        var member = group.member(actor);
        var maid = MaidStableIdHelper.findMaid(server, actor.id().toString());
        boolean fixtureMaid = maid != null && FIXTURE_MAIDS.contains(maid);
        details.put("entityUuid", maid == null ? null : maid.getUUID());
        details.put("fixtureMaid", fixtureMaid);
        if (fixtureMaid) {
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        }
        boolean watch = maid != null && maid.getMaidBauble().getStackInSlot(0).is(HuhuTalkItems.PHONE_WATCH.get());
        boolean hasPhone = maid != null && PhoneHelper.hasPhone(maid);
        var contact = member == null ? null : MaidGroupChatMembers.replyContact(server, member);
        var owner = member == null ? null : server.getPlayerList().getPlayer(member.owner());
        boolean ownerMatches = owner != null && maid != null && maid.isOwnedBy(owner);
        Double distanceSquared = ownerMatches && owner.level() == maid.level() ? maid.distanceToSqr(owner) : null;
        boolean inRange = distanceSquared != null && distanceSquared <= 64 * 64;
        Boolean busy = member != null && maid != null ? MaidGroupChatMembers.busy(server, member, maid) : null;
        boolean privateCall = VoiceCallService.hasActiveCallForMaid(actor.id().toString());
        boolean maidFound = maid != null && contact != null && contact.maid() == maid;
        details.put("watch", watch);
        details.put("hasPhone", hasPhone);
        details.put("maidFound", maidFound);
        details.put("replyContactUnavailableReason", contact == null ? "group_member_missing" : contact.unavailableReason());
        details.put("memberOwner", member == null ? null : member.owner());
        details.put("maidOwner", maid == null ? null : maid.getOwnerUUID());
        details.put("ownerOnline", owner != null);
        details.put("ownerMatches", ownerMatches);
        details.put("distanceSquared", distanceSquared);
        details.put("inRange", inRange);
        details.put("busy", busy);
        details.put("privateCall", privateCall);
        details.put("eligible", fixtureMaid && watch && hasPhone && maidFound && ownerMatches && inRange
                && Boolean.FALSE.equals(busy) && !privateCall);
        return details;
    }

    private static void writeVoiceRosterEvidence(GroupVideoPayloads.Snapshot state) throws IOException {
        write("group-voice-selected-roster.json", Map.of("group", voiceGroup,
                "selected", fixture.first().id(), "excluded", fixture.second().id(),
                "eligibilityBeforeDial", voiceEligibility.isDone() ? voiceEligibility.join() : Map.of(),
                "dialFirstFrameNanos", voiceDialFrame, "outgoing", List.copyOf(VOICE_OUTGOING),
                "snapshots", List.copyOf(VOICE_SNAPSHOTS), "clientState", java.util.Optional.ofNullable(state).stream().toList()));
    }

    private static void requireVoiceSession() {
        var state = GroupVideoClient.state(voiceGroup);
        require(state != null && state.status() == GroupVideoPayloads.Status.JOINED
                        && voiceCall.equals(state.call()) && voiceCall.equals(GroupVideoClient.callId())
                        && voiceRoster.equals(state.members()),
                "Minimize or resume changed the call ID or joined roster");
    }

    private static void requireVoiceClock() throws ReflectiveOperationException {
        require(voiceJoinedAt == field(GroupVideoClient.class, null, "joinedAt", Long.class)
                        && GroupVideoClient.elapsedMillis() >= voiceBeforeMinimize,
                "Group voice clock reset");
        require(VOICE_OUTGOING.size() == voicePacketBaseline,
                "Minimize or resume sent another call setup packet: " + VOICE_OUTGOING);
    }

    private static void observeVoiceEnd() throws IOException, ReflectiveOperationException {
        var evidence = terminalRender.frame(voiceReturnChat);
        if (evidence == null) return;
        write("group-voice-terminal-return.json", evidence);
        terminalRender.requireReturn(evidence);
        restoreTerminalRender();
        markVoicePassed("group-voice-terminal-return");
        advance(Step.OPEN_ATTACHMENTS);
    }

    private static void watchTerminalRender(UUID group, UUID call) throws ReflectiveOperationException {
        terminalRender = new TerminalRender(CallEndSnapshot.Session.group(group, call));
        BiConsumer<CallEndSnapshot, Long> callback = terminalRender::observe;
        terminalRender.observer.set(null, callback);
    }

    private static void restoreTerminalRender() throws IllegalAccessException {
        if (terminalRender == null) return;
        terminalRender.observer.set(null, terminalRender.previousObserver);
        terminalRender = null;
    }

    private static final class TerminalRender {
        private final CallEndSnapshot.Session session;
        private final Field observer;
        private final Object previousObserver;
        private final long configured;
        private CallEndSnapshot selected;
        private long preDecision, returnDecision, firstEndPost, priorPost;
        private boolean sameReturnPost;

        TerminalRender(CallEndSnapshot.Session session) throws ReflectiveOperationException {
            this.session = session;
            observer = PhoneOverlay.class.getDeclaredField("callEndRenderObserver");
            observer.setAccessible(true);
            previousObserver = observer.get(null);
            configured = field(PhoneOverlay.class, null, "CALL_END_NANOS", Long.class);
        }

        void observe(CallEndSnapshot end, long now) {
            if (!session.equals(end.session()) || !session.id().equals(end.callId())) return;
            if (selected == null) selected = end;
            if (!selected.equals(end) || returnDecision != 0) return;
            if (now - end.endedAtNanos() < configured) preDecision = now;
            else returnDecision = now;
        }

        Map<String, Object> frame(GroupChatPage origin) throws ReflectiveOperationException {
            long now = System.nanoTime();
            long previousPost = priorPost;
            priorPost = now;
            if (selected == null || !selected.equals(GroupVideoClient.lastEnd())) return null;
            var visible = field(PhoneOverlay.class, null, "visibleCallEnd", CallEndSnapshot.class);
            if (firstEndPost == 0 && selected.equals(visible) && preDecision > previousPost
                    && preDecision <= now && field(PhoneOverlay.class, null, "callEndDrawn", Boolean.class)) {
                firstEndPost = now;
            }
            if (returnDecision == 0) return null;
            long terminal = selected.endedAtNanos();
            boolean sameOriginalChat = PhoneOverlay.getCurrentPage() == origin;
            boolean noActiveCall = GroupVideoClient.callId() == null;
            sameReturnPost = returnDecision > previousPost && returnDecision <= now
                    && visible == null && sameOriginalChat && noActiveCall;
            var evidence = new LinkedHashMap<String, Object>();
            evidence.put("group", session.group());
            evidence.put("call", session.id());
            evidence.put("terminalNanos", terminal);
            evidence.put("firstEndFrameNanos", firstEndPost);
            evidence.put("returnFrameNanos", now);
            evidence.put("configuredNanos", configured);
            evidence.put("returnElapsedNanos", now - terminal);
            evidence.put("returnFrameIntervalNanos", now - previousPost);
            evidence.put("sameOriginalChat", sameOriginalChat);
            evidence.put("noActiveCall", noActiveCall);
            evidence.put("sameReturnPost", sameReturnPost);
            evidence.put("priorPostNanos", previousPost);
            evidence.put("preCutoffRenderNanos", preDecision);
            evidence.put("returnRenderNanos", returnDecision);
            evidence.put("preCutoffRenderElapsedNanos", preDecision - terminal);
            evidence.put("returnRenderElapsedNanos", returnDecision - terminal);
            evidence.put("renderDecisionIntervalNanos", returnDecision - preDecision);
            return evidence;
        }

        void requireReturn(Map<String, Object> evidence) {
            long terminal = selected.endedAtNanos();
            long edge = returnDecision - preDecision;
            long elapsed = returnDecision - terminal;
            require(sameReturnPost && configured == 500_000_000L
                            && firstEndPost > terminal && firstEndPost < returnDecision
                            && preDecision != 0 && preDecision >= terminal && preDecision - terminal < configured
                            && edge > 0 && elapsed >= configured && elapsed - configured <= edge
                            && priorPost - terminal <= 1_500_000_000L,
                    "Group terminal render or original chat return missed the half-second window: " + evidence);
        }
    }

    private static void markVoicePassed(String check) {
        PASSED.put(check, Map.of("status", "passed", "evidence", List.of(check + ".json")));
    }

    private static void clickVoiceControl(VideoCallPage page, String name) throws ReflectiveOperationException {
        var control = java.util.Arrays.stream(VideoCallPage.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals("controlButton")).findFirst().orElseThrow();
        Class<?> iconType = control.getParameterTypes()[0];
        Object icon = java.util.Arrays.stream(iconType.getEnumConstants())
                .filter(candidate -> ((Enum<?>) candidate).name().equals(name)).findFirst().orElseThrow();
        control.setAccessible(true);
        int height = field(PhoneOverlay.class, null, "phoneTotalHeight", Integer.class);
        Object button = control.invoke(page, icon, width(), height);
        int radius = layout(button, "size") / 2;
        int x = layout(button, "x") + radius;
        int y = layout(button, "y") + radius;
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }

    static void clickContent(PhonePage page, int x, int y) throws ReflectiveOperationException {
        clickContent(page, x, y, true);
    }

    static void clickContent(PhonePage page, int x, int y, boolean expectedHandled)
            throws ReflectiveOperationException {
        require(y >= 0 && y < layout(page, "contentViewHeight"), "Click is outside the content viewport");
        clickLocal(x, PhoneOverlay.getStatusBarHeight() + layout(page, "contentTop") + y, expectedHandled);
    }

    static int width() {
        return PhoneOverlay.getPhoneWidth();
    }

    static void click(int x, int y) {
        clickLocal(x, PhoneOverlay.getStatusBarHeight() + y);
    }

    private static void clickDrawnResume() throws ReflectiveOperationException {
        var bounds = field(VoiceCallHud.class, null, "suspendedBounds", ScreenRectangle.class);
        clickLocal(bounds.left() + bounds.width() / 2, bounds.top() + bounds.height() / 2);
    }

    static void clickLocal(int x, int y) {
        clickLocal(x, y, true);
    }

    private static void clickLocal(int x, int y, boolean expectedHandled) {
        boolean handled = PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        require(handled == expectedHandled, "Unexpected click handling at " + x + ", " + y
                + ". Expected handled: " + expectedHandled);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }

    private static void pressAtContent(PhonePage page, int x, int y) throws ReflectiveOperationException {
        int localY = PhoneOverlay.getStatusBarHeight() + layout(page, "contentTop") + y;
        int totalHeight = field(PhoneOverlay.class, null, "phoneTotalHeight", Integer.class);
        var cursorX = PhoneOverlay.class.getDeclaredField("cursorNX");
        var cursorY = PhoneOverlay.class.getDeclaredField("cursorNY");
        cursorX.setAccessible(true);
        cursorY.setAccessible(true);
        cursorX.setFloat(null, (float) x / width());
        cursorY.setFloat(null, (float) localY / totalHeight);
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
    }

    private static Object holdOwner() throws ReflectiveOperationException {
        return field(PhoneOverlay.class, null, "primaryHoldOwner", Object.class);
    }

    private static boolean holdCancelled() throws ReflectiveOperationException {
        return field(PhoneOverlay.class, null, "primaryHoldCancelled", Boolean.class);
    }

    private static boolean acquireHold(Minecraft mc, GroupChatPage page, String evidence) {
        if (nativeHold == null) {
            nativeHold = new NativeHold(mc, page, evidence);
            if (!nativeHold.focused()) GLFW.glfwFocusWindow(nativeHold.window);
        }
        require(nativeHold.page == page, "Phone page changed during native focus acquisition");
        return nativeHold.acquire(mc);
    }

    private static void pressPreviewHold(GroupChatPage settings, String gesture) throws ReflectiveOperationException {
        nativeHold.press(gesture);
        pressPreview(settings, fixture.first());
        previewTarget = field(settings, "heldMember", Object.class);
        require(holdOwner() == settings && previewTarget != null
                        && group.member(fixture.first()).equals(field(previewTarget, "member", Member.class)),
                "Preview did not hold the expected avatar");
        requirePreviewTarget(settings);
        require(field(settings, "avatarShakeStarted", Long.class) == 0L, "Long-press feedback fired on press");
    }

    private static void requirePreviewTarget(GroupChatPage settings) throws ReflectiveOperationException {
        require(previewTarget.equals(field(settings, "heldMember", Object.class)), "Held avatar changed");
        require(field(settings, "memberMenu", Member.class) == null, "Member menu opened before release");
    }

    private static void dragOffAvatar(Minecraft mc) {
        double scale = Math.max(1.0, mc.getWindow().getGuiScale());
        PhoneOverlay.onMouseDelta(width() * 2.0 * scale / HuhuTalkClientSettings.getPhoneCursorSensitivity(), 0);
    }

    private static void closeHold(Minecraft mc, String status) throws IOException, ReflectiveOperationException {
        NativeHold hold = nativeHold;
        try {
            if (hold.pressed) {
                if (holdOwner() == hold.page) dragOffAvatar(mc);
                if (holdCancelled()) hold.release("cleanup");
            }
        } finally {
            nativeHold = null;
            if (!hold.originalGrab && mc.mouseHandler.isMouseGrabbed()) mc.mouseHandler.releaseMouse();
            if (hold.originalGrab && !mc.mouseHandler.isMouseGrabbed() && mc.isWindowActive() && mc.screen == null) {
                mc.mouseHandler.grabMouse();
            }
            // GLFW doesn't provide focus release for this window.
            hold.facts.put("focusRestore", "window-manager");
            hold.facts.put("terminalWindowActive", mc.isWindowActive());
            hold.facts.put("terminalFocused", hold.focused());
            hold.facts.put("terminalNativeGrab", hold.nativeGrab());
            hold.facts.put("terminalMouseGrabbed", mc.mouseHandler.isMouseGrabbed());
            hold.facts.put("terminalCursorPressing", field(PhoneOverlay.class, null, "cursorPressing", Boolean.class));
            hold.facts.put("status", status);
            write(hold.evidence + "-input.json", hold.facts);
        }
    }

    private static final class NativeHold {
        private final GroupChatPage page;
        private final String evidence;
        private final long window;
        private final boolean originalGrab;
        private final long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        private final Map<String, Object> facts = new LinkedHashMap<>();
        private boolean grabRequested;
        private boolean pressed;

        private NativeHold(Minecraft mc, GroupChatPage page, String evidence) {
            this.page = page;
            this.evidence = evidence;
            window = mc.getWindow().getWindow();
            originalGrab = mc.mouseHandler.isMouseGrabbed();
            facts.put("originalWindowActive", mc.isWindowActive());
            facts.put("originalFocused", focused());
            facts.put("originalNativeGrab", nativeGrab());
            facts.put("originalMouseGrabbed", originalGrab);
            facts.put("focusRequested", !focused());
        }

        private boolean focused() {
            return GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
        }

        private boolean nativeGrab() {
            return GLFW.glfwGetInputMode(window, GLFW.GLFW_CURSOR) == GLFW.GLFW_CURSOR_DISABLED;
        }

        private boolean sampleInput(Minecraft mc) {
            facts.put("windowActive", mc.isWindowActive());
            facts.put("focused", focused());
            facts.put("nativeGrab", nativeGrab());
            facts.put("mouseGrabbed", mc.mouseHandler.isMouseGrabbed());
            facts.put("screen", mc.screen == null ? "none" : mc.screen.getClass().getSimpleName());
            facts.put("clientPaused", mc.isPaused());
            return mc.isWindowActive() && focused() && nativeGrab() && mc.mouseHandler.isMouseGrabbed()
                    && mc.screen == null && !mc.isPaused();
        }

        private boolean acquire(Minecraft mc) {
            if (sampleInput(mc)) return true;
            if (!grabRequested && focused() && mc.isWindowActive() && mc.screen == null) {
                grabRequested = true;
                facts.put("grabRequested", true);
                mc.mouseHandler.grabMouse();
            }
            return false;
        }

        private void observe(Minecraft mc) throws ReflectiveOperationException {
            boolean inputReady = sampleInput(mc);
            if (!pressed) {
                require(System.nanoTime() < deadline, "Native focus or mouse grab unavailable: " + facts);
                return;
            }
            Object owner = holdOwner();
            boolean sameOwner = owner == page;
            boolean samePage = PhoneOverlay.getCurrentPage() == page;
            boolean cancelled = holdCancelled();
            facts.put("sameOwner", sameOwner);
            facts.put("ownerMissing", owner == null);
            facts.put("samePage", samePage);
            facts.put("holdCancelled", cancelled);
            facts.put("cursorPressing", field(PhoneOverlay.class, null, "cursorPressing", Boolean.class));
            facts.put("dragIsScroll", field(PhoneOverlay.class, null, "dragIsScroll", Boolean.class));
            facts.put("activeAnimation", PhoneOverlay.hasActiveAnimation());
            facts.put("operatingPhone", PhoneOverlay.isOperatingPhone());
            require(inputReady && sameOwner && samePage && !cancelled, "Real hold lost before release: " + facts);
        }

        private void press(String gesture) {
            pressed = true;
            facts.put(gesture + "PressNanos", System.nanoTime());
        }

        private void release(String gesture) {
            releasePrimary();
            facts.put(gesture + "ReleaseNanos", System.nanoTime());
            pressed = false;
        }
    }

    private static void pressPreview(GroupChatPage settings, Actor actor) throws ReflectiveOperationException {
        int index = indexOf(field(settings, "group", Group.class).members(), actor);
        require(index >= 0 && index < layout(settings, "previewCount"), "Member is missing from the preview");
        int columns = layout(settings, "gridColumns");
        int cell = layout(settings, "settingsWidth") / columns;
        int height = layout(settings, "gridCellHeight");
        pressAtContent(settings, layout(settings, "settingsInset") + index % columns * cell + cell / 2,
                layout(settings, "memberGridY") - layout(settings, "scrollOffset") + index / columns * height + height / 3);
    }

    private static void releasePrimary() {
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
    }

    private static void requireProfile(SpaceSubject expected) throws ReflectiveOperationException {
        var profile = PhoneOverlay.getCurrentPage();
        require(profile != null && profile.getClass().getSimpleName().equals("ContactInfoPage")
                && expected.equals(field(profile, "contact", SpaceSubject.class)), "Wrong member profile for " + expected);
    }

    static List<Member> members(PhonePage page, String name) throws ReflectiveOperationException {
        var values = List.class.cast(method(page.getClass(), name).invoke(page));
        var members = new ArrayList<Member>();
        for (Object value : values) members.add(Member.class.cast(value));
        return members;
    }

    static int indexOf(List<Member> members, Actor actor) {
        for (int i = 0; i < members.size(); i++) {
            if (members.get(i).actor().equals(actor)) return i;
        }
        return -1;
    }

    private static boolean hasMessage(GroupChatPage page, Message message) throws ReflectiveOperationException {
        return message.equals(field(page, "messages", Map.class).get(message.sequence()));
    }

    // Read the current layout and observed state without adding test seams to the release GUI.
    private static void requireDrawer(PhonePage page, String drawerField, String state) throws ReflectiveOperationException {
        var drawer = field(page, drawerField, Object.class);
        require(field(drawer, state, Boolean.class), "Image drawer did not enter state " + state);
    }

    private static boolean drawerReady(PhonePage page, String drawerField) throws ReflectiveOperationException {
        Object drawer = field(page, drawerField, Object.class);
        return field(drawer, "drawnProgress", Float.class) >= 1f;
    }

    private static void clickDrawerRow(PhonePage page, String rowMethod, int index) throws ReflectiveOperationException {
        int row = layout(page, rowMethod);
        clickContent(page, width() / 2, layout(page, "contentViewHeight") - (3 - index) * row + row / 2);
    }

    private static void clickProfileEntry(PhonePage page, int logicalY, int visibleBottom) throws ReflectiveOperationException {
        int y = logicalY - layout(page, "scrollOffset");
        if (y >= visibleBottom) scroll(page, 0, visibleBottom, -1);
        else if (y < 0) scroll(page, 0, visibleBottom, 1);
        else clickContent(page, width() / 2, y);
    }

    static int layout(Object target, String name) throws ReflectiveOperationException {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                return (int) method(type, name).invoke(target);
            } catch (NoSuchMethodException absent) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchMethodException(name);
    }

    static Method method(Class<?> type, String name, Class<?>... arguments) throws NoSuchMethodException {
        var method = type.getDeclaredMethod(name, arguments);
        method.setAccessible(true);
        return method;
    }

    static <T> T field(Object target, String name, Class<T> valueType) throws ReflectiveOperationException {
        return field(target.getClass(), target, name, valueType);
    }

    static <T> T field(Class<?> owner, Object target, String name, Class<T> valueType) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return valueType.cast(field.get(target));
    }

    private static void advance(Step next) {
        step = next;
        stepSince = System.nanoTime();
        phoneRenderedLastFrame = false;
    }

    static void capture(IPhonePage page, String file, Map<String, ?> details) {
        stableShotFrames = 0;
        shot = new Shot(page, file, details);
    }

    private static void saveShot(Minecraft mc, Shot capture) throws IOException {
        String file = capture.file();
        Path png = output().resolve(file + ".png");
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image != null, "Minecraft did not return a rendered frame");
            image.writeToFile(png);
            require(Files.size(png) > 0, "Screenshot is empty");
            var display = new LinkedHashMap<String, Object>();
            display.put("framebuffer", List.of(image.getWidth(), image.getHeight()));
            display.put("guiSize", List.of(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight()));
            display.put("guiScale", mc.getWindow().getGuiScale());
            display.put("guiScaleOption", mc.options.guiScale().get());
            display.put("fov", mc.options.fov().get());
            display.put("pitch", mc.player.getXRot());
            display.put("phone", List.of(PhoneOverlay.getPhoneX(), PhoneOverlay.getPhoneY(),
                    width(), PhoneOverlay.getPhoneHeight() + PhoneOverlay.getStatusBarHeight()));
            write(file + ".json", Map.of("screenshot", png.getFileName().toString(),
                    "display", display, "details", capture.details()));
        }
        switch (file) {
            case "group-autonomy-restored" -> markPassed("group-autonomy", List.of("group-autonomy-initial",
                    "group-autonomy-saved", "group-autonomy-reopened", file));
            case "group-file-claimed" -> markPassed("group-file-delivery", List.of("group-file-sent", file));
            case "inbox-menu", "create-picker", "group-file-home", "group-voice-connected" -> markPassed(file, List.of(file));
            case "group-chat" -> {
                markPassed(file, List.of(file, "group-mention"));
                markPassed("group-mention-escape", List.of("group-mention-escape", file));
            }
            case "self-profile-cover", "profile-settings-gear" -> markPassed(file, List.of(file));
            case "profile-settings-navigation" -> markPassed(file, List.of("profile-settings-gear", file));
            case "group-sticker-inline" -> markPassed("group-media-inline", List.of("group-media-inline", "group-media-original", file));
            case "director-maid-sticker" -> markPassed(DIRECTOR_VISUAL_CHECK,
                    List.of("director-long-reply-start", "director-long-reply-end", file));
            case "maid-media-inline" -> markPassed("private-media-layout", List.of("player-media-inline", file));
            case "profile-model-auto" -> markPassed("profile-model-drag", List.of("profile-model-drag", file));
            case "profile-album-delete" -> markPassed("profile-album-edit", List.of("profile-album-view", file));
            case "offline-contact-nickname-cleared" -> markPassed("contact-local-nickname", List.of("offline-contact-nickname", file));
            default -> { }
        }
    }

    private static void markPassed(String check, List<String> files) {
        var evidence = new ArrayList<String>();
        for (String file : files) {
            evidence.add(file + ".png");
            evidence.add(file + ".json");
        }
        PASSED.put(check, Map.of("status", "passed", "evidence", evidence));
    }

    private static void finish(Minecraft mc, Throwable failure) {
        if (settingsScenario != null) settingsScenario.restoreChannels();
        if (setup != null) setup.whenComplete((result, problem) -> {
            if (sponsorFixture != null) sponsorFixture.close();
        });
        if (modelSource != null) modelSource.close();
        finished = true;
        if (participationPreparation != null) {
            participationPreparation.thenAccept(GroupPhoneSpaceParticipationFixtureServer::close);
        }
        if (privateForwardScenario != null) privateForwardScenario.closeObserver();
        if (liveAnimation != null) liveAnimation.restore();
        try {
            restoreTerminalRender();
        } catch (IllegalAccessException cleanupFailure) {
            if (failure == null) failure = cleanupFailure;
            else failure.addSuppressed(cleanupFailure);
        }
        if (nativeHold != null) {
            try {
                nativeHold.facts.put("failure", failure == null ? "interrupted" : failure.getMessage());
                closeHold(mc, "failed");
            } catch (IOException | ReflectiveOperationException | RuntimeException cleanupFailure) {
                if (failure == null) failure = cleanupFailure;
                else failure.addSuppressed(cleanupFailure);
            }
        }
        if (panelMotion != null) {
            try {
                panelMotion.report("failed", String.valueOf(failure));
            } catch (IOException evidenceFailure) {
                HuhuTalk.LOGGER.error("Could not write group panel motion evidence", evidenceFailure);
            }
        }
        var transport = new LinkedHashMap<String, Object>();
        transport.put("clientPaused", mc.isPaused());
        transport.put("windowActive", mc.isWindowActive());
        if (invitePreparation != null) {
            transport.put("preparation", !invitePreparation.isDone() ? "pending"
                    : invitePreparation.isCompletedExceptionally() ? "failed" : "started");
            if (invitePreparation.isDone() && !invitePreparation.isCompletedExceptionally()) {
                transport.putAll(invitePreparation.join().transportEvidence());
            }
            invitePreparation.thenAccept(GroupPhoneInviteScenario::close);
        }

        var checks = new LinkedHashMap<String, Object>();
        if (DIRECTOR_VISUAL) checks.put(DIRECTOR_VISUAL_CHECK, PASSED.getOrDefault(
                DIRECTOR_VISUAL_CHECK, Map.of("status", "failed", "evidence", List.of())));
        if (LEGACY_CREATE) checks.put(GroupPhoneLegacyCreationScenario.CHECK, PASSED.getOrDefault(
                GroupPhoneLegacyCreationScenario.CHECK, Map.of("status", "failed", "evidence", List.of())));
        checks.put(GroupPhoneSpaceSmartTimingScenario.CHECK,
                PASSED.getOrDefault(GroupPhoneSpaceSmartTimingScenario.CHECK,
                        Map.of("status", step == Step.SPACE_SMART_TIMING ? "failed" : "not_run")));
        checks.put(GroupPhoneReminderComposerScenario.CHECK,
                PASSED.getOrDefault(GroupPhoneReminderComposerScenario.CHECK,
                        Map.of("status", step == Step.SPACE_REMINDER_COMPOSER ? "failed" : "not_run")));
        checks.put(GroupPhoneSpaceParticipationScenario.Results.CHECK,
                PASSED.getOrDefault(GroupPhoneSpaceParticipationScenario.Results.CHECK,
                        Map.of("status", step == Step.SPACE_PARTICIPATION_RESULTS ? "failed" : "not_run",
                                "evidence", List.of())));
        checks.put(GroupPhoneSpaceModelSourceScenario.CHECK,
                PASSED.getOrDefault(GroupPhoneSpaceModelSourceScenario.CHECK,
                        Map.of("status", step == Step.SPACE_MODEL_SOURCE ? "failed" : "not_run",
                                "evidence", List.of())));
        checks.put(GroupPhoneSpaceRandomLikeScenario.CHECK,
                PASSED.getOrDefault(GroupPhoneSpaceRandomLikeScenario.CHECK,
                        Map.of("status", step == Step.SPACE_RANDOM_LIKE ? "failed" : "not_run",
                                "evidence", List.of())));
        if (GROUP_SETTINGS_ONLY) {
            String check = GroupPhonePerGroupSettingsScenario.CHECK;
            checks.put(check, PASSED.getOrDefault(check, Map.of("status", "failed", "evidence", List.of())));
        }
        for (String check : CHECKS) {
            checks.put(check, PASSED.getOrDefault(check, Map.of("status", "not_run", "evidence", List.of())));
        }
        if (PASSED.containsKey(GroupPhoneSpaceParticipationScenario.CHECK)) {
            checks.put(GroupPhoneSpaceParticipationScenario.CHECK, PASSED.get(GroupPhoneSpaceParticipationScenario.CHECK));
        }
        checks.put(GroupPhoneSpaceTimingScenario.CHECK, PASSED.getOrDefault(GroupPhoneSpaceTimingScenario.CHECK,
                Map.of("status", "not_run", "evidence", List.of())));
        for (String check : List.of("group-ordinary-scope-settings", "group-idle-roster-settings")) {
            checks.put(check, PASSED.getOrDefault(check, Map.of("status", "not_run", "evidence", List.of())));
        }
        if (Boolean.getBoolean("huhutalk.fixture.worldBudgetAdmin")) {
            checks.put(GroupPhoneWorldBudgetScenario.CHECK, PASSED.getOrDefault(GroupPhoneWorldBudgetScenario.CHECK,
                    Map.of("status", step == Step.WORLD_BUDGET ? "failed" : "not_run", "evidence", List.of())));
        }
        var receipt = new LinkedHashMap<String, Object>();
        receipt.put("schema", 1);
        receipt.put("profile", PROFILE);
        receipt.put("completed", true);
        receipt.put("checks", checks);
        receipt.put("step", step.name());
        receipt.put("peerTransport", transport);
        receipt.put("u04PrivateFile", Map.of(
                "stage", privateAttachments == null ? "not_run" : privateAttachments.stage(),
                "evidence", privateAttachments != null && "COMPLETE".equals(privateAttachments.stage())
                        ? List.of("u04-private-file-receipts.json", "u04-private-file-open.png",
                                "u04-private-file-reopened.png") : List.of()));
        receipt.put("d04Stage", forwardScenario == null ? "not_run" : forwardScenario.stage());
        checks.put(GroupPhoneFileUnavailableScenario.CHECK, PASSED.getOrDefault(
                GroupPhoneFileUnavailableScenario.CHECK, Map.of("status", "not_run", "evidence", List.of())));
        checks.put(GroupPhoneSpaceForwardScenario.CHECK, PASSED.getOrDefault(
                GroupPhoneSpaceForwardScenario.CHECK, Map.of("status", "not_run", "evidence", List.of())));
        checks.put(GroupPhonePrivateSpaceForwardScenario.CHECK, PASSED.getOrDefault(
                GroupPhonePrivateSpaceForwardScenario.CHECK, Map.of("status", "not_run", "evidence", List.of())));
        receipt.put("d04PrivateStage", privateForwardScenario == null ? "not_run" : privateForwardScenario.stage());
        if (privateForwardScenario != null) receipt.put("d04PrivateRevocation", privateForwardScenario.revocationEvidence());
        try {
            Files.createDirectories(output());
            if (failure != null) {
                var state = phoneState(mc);
                HuhuTalk.LOGGER.error("Group phone UI failed at {} with {}", step, state, failure);
                receipt.put("failure", failure.toString());
                receipt.put("phoneState", state);
                try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    require(image != null, "Minecraft did not return a failure frame");
                    image.writeToFile(output().resolve("failure.png"));
                    receipt.put("failureScreenshot", "failure.png");
                } catch (IOException | RuntimeException screenshotFailure) {
                    HuhuTalk.LOGGER.error("Could not capture the current group phone UI frame", screenshotFailure);
                    receipt.put("failureScreenshotError", screenshotFailure.toString());
                }
            }
            write("acceptance.json", receipt);
        } catch (IOException evidenceFailure) {
            HuhuTalk.LOGGER.error("Could not write group phone UI evidence", evidenceFailure);
        } finally {
            mc.stop();
        }
    }

    private static Map<String, Object> phoneState(Minecraft mc) {
        var state = new LinkedHashMap<String, Object>();
        var page = PhoneOverlay.getCurrentPage();
        state.put("page", page == null ? "none" : page.getClass().getSimpleName());
        state.put("screen", mc.screen == null ? "none" : mc.screen.getClass().getName());
        state.put("renderMode", PhoneOverlay.getRenderMode().name());
        state.put("visible", PhoneOverlay.isVisible());
        state.put("entered", PhoneOverlay.isPhoneEntered());
        state.put("holdingPhone", PhoneOverlay.isHoldingPhone());
        state.put("fullscreenIncomingCall", PlayerIncomingCallUi.fullscreen() != null);
        state.put("activeAnimation", PhoneOverlay.hasActiveAnimation());
        state.put("phoneLayerRendered", phoneRenderedLastFrame);
        state.put("hideGui", mc.options.hideGui);
        state.put("playerPresent", mc.player != null);
        state.put("pendingScreenshot", shot == null ? "none" : shot.file());
        return state;
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    static void write(String file, Object value) throws IOException {
        Files.writeString(output().resolve(file), JSON.toJson(value));
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
