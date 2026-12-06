package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.api.phone.camera.PhoneCameraPage;
import com.huhutalk.client.CameraAppRegistration;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.core.agent.AgentGoalBeginTool;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.AgentTaskSelfiePayloads;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.C2SVoiceCallPacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.network.S2CVoiceCallPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.GalleryViewerPage;
import com.huhutalk.phone.voice.VoiceInput;
import com.sun.net.httpserver.HttpServer;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/** Runs after the lifecycle scenarios in the same isolated agent-flash client. */
final class AgentVideoProgressAcceptance {
    private static final String EVIDENCE = "agent-video-progress.json";
    private static final String PRIVATE_EVIDENCE = "agent-private-task-reports.json";
    private static final String PHOTO_EVIDENCE = "agent-private-task-selfie.png";
    private static final String WIRE_OBSERVER = "huhutalk_agent_video_progress";
    private static final String SETTING = "你是小枫，喜欢沿路拍照和观察风景，说话简短自然。";
    private static final String SELFIE_MODEL = "geckolib:winefox";
    private static final List<String> PRIVATE_REPORT_KINDS = List.of(
            "TRAVEL", "FIRST_MATERIAL", "HALFWAY", "RETURN", "DELIVERED", "BLOCKED");
    private static final String OWNER_HISTORY = "我喜欢看路上的树木，回来可以聊聊你见到的植物。";
    private static final String QUESTION = "我交给你的采集任务目前还缺几个？请只回答 LEFT=数字。";
    private static final int DEADLINE_TICKS = 1200;
    private static final int QUESTION_WINDOW_TICKS = 160;
    private static final String VOICE_SITE = "aliyun";

    enum PrivateScene { LIVE, SELFIE, UNAVAILABLE }

    private final String site;
    private final String model;
    private final boolean video;
    private final PrivateScene privateScene;
    private final UUID invitation = UUID.randomUUID();
    private final Map<String, Sample> samples = new LinkedHashMap<>();
    private final ConcurrentLinkedQueue<String> invitationEvents = new ConcurrentLinkedQueue<>();
    private final Map<String, List<ArchiveRecord>> reports = new LinkedHashMap<>();
    private final Map<String, Long> clientReportCounts = new ConcurrentHashMap<>();
    private final Map<String, SocialPolicyStore.Request> modelCalls = new LinkedHashMap<>();
    private final ConcurrentLinkedQueue<AgentTaskSelfiePayloads.Request> cameraRequests = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<AgentTaskSelfiePayloads.Receipt> cameraReceipts = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<JsonObject> controlledCalls = new ConcurrentLinkedQueue<>();
    private final CountDownLatch releasePhotoDecision = new CountDownLatch(1);
    private volatile int clientImageCount;
    private volatile boolean chatImageLoaded;
    private volatile Map<String, Object> chatImageProbe = Map.of("state", "awaiting-chat-image");
    private volatile UUID recipient;
    private volatile PhoneCameraPage busyCamera;
    private HttpServer controlledServer;
    private LLMOpenAISite controlledSite;
    private String historyId;
    private long releasedAt;
    private JsonObject savedPhoto;
    private int orderCount;
    private List<BlockPos> harvestTargets;
    private int ownerStockAtStart;
    private int ownerStockGain;
    private boolean harvestedAll;
    private Channel observedChannel;
    private volatile boolean clientReady;
    private volatile boolean offerReceived;
    private volatile int acceptsSent;
    private volatile String displayedRoute;
    private boolean enteredPhone;
    private EntityMaid maid;
    private OrderCallback callback;
    private String goalId;
    private Vec3 originalOwnerPosition;
    private int started;
    private int questionTick;
    private int expectedRemaining;
    private ArchiveRecord questionRecord;
    private ArchiveRecord answerRecord;
    private volatile long questionSentAt;
    private String failure;
    private VoiceCallSmokeBackend.LocalTtsFixture localTts;
    private LLMOpenAISite localVoiceSite;
    private volatile String maidId;
    private volatile String privateGoalId;
    private volatile UUID travelId;
    private volatile String clientPhotoReference;
    private volatile byte[] clientPhoto;
    private volatile boolean galleryPhoto;
    private volatile boolean clientTravelMessage;
    private int deliveryTick;
    private long deliveryGameTime;
    private volatile String questionCallId;
    private volatile boolean endRequested;
    private volatile boolean clientHungUp;
    private volatile boolean done;
    private boolean answeredInvitation;
    private boolean submittedQuestion;

    AgentVideoProgressAcceptance(String site, String model) {
        this(site, model, null);
    }

    AgentVideoProgressAcceptance(String site, String model, PrivateScene privateScene) {
        this.site = site;
        this.model = model;
        this.privateScene = privateScene;
        this.video = privateScene == null;
    }

    boolean done() { return done; }

    void tickClient() {
        if (done) {
            if (observedChannel != null) {
                observedChannel.pipeline().remove(WIRE_OBSERVER);
                observedChannel = null;
            }
            if (busyCamera != null && PhoneOverlay.getCurrentPage() == busyCamera) PhoneOverlay.popPage();
            return;
        }
        var client = Minecraft.getInstance();
        var connection = client.getConnection();
        if (client.player == null || connection == null) return;
        if (!video) {
            if (observedChannel == null) {
                observedChannel = connection.getConnection().channel();
                observedChannel.pipeline().addBefore(HandlerNames.PACKET_HANDLER, WIRE_OBSERVER, new InvitationObserver());
                recipient = client.player.getUUID();
            }
            if (privateScene == PrivateScene.UNAVAILABLE) {
                if (busyCamera == null) {
                    if (!PhoneOverlay.isVisible()) {
                        if (!PhoneOverlay.isOperatingPhone()) PhoneOverlay.toggle();
                        return;
                    }
                    busyCamera = new PhoneCameraPage();
                    PhoneOverlay.launchDesktopApp(busyCamera, CameraAppRegistration.CAMERA_SLOT);
                }
                if (!PhoneOverlay.isCameraMode()) return;
            }
            clientReady = true;
            if (travelId != null && maidId != null) {
                var messages = ChatHistoryStorage.getMessages(maidId);
                String order = privateGoalId;
                if (order != null) for (String kind : PRIVATE_REPORT_KINDS) {
                    UUID id = reportId(order, kind);
                    clientReportCounts.put(kind, messages.stream().filter(message -> id.equals(message.outingId())).count());
                }
                clientTravelMessage = clientReportCounts.getOrDefault("TRAVEL", 0L) == 1;
                clientImageCount = (int) messages.stream()
                        .filter(message -> travelId.equals(message.requestId()) && message.image() != null).count();
                String reference = ChatHistoryStorage.taskSelfieImage(maidId, travelId);
                if (reference != null && clientPhoto == null) {
                    clientPhotoReference = reference;
                    clientPhoto = PhotoLibrary.readBytes(reference);
                    galleryPhoto = PhotoLibrary.listGallery().contains(reference);
                }
                if (reference != null && privateScene == PrivateScene.SELFIE && !chatImageLoaded) {
                    inspectTaskSelfie(client, reference);
                }
            }
            return;
        }
        if (!clientReady) {
            observedChannel = connection.getConnection().channel();
            observedChannel.pipeline().addBefore(HandlerNames.PACKET_HANDLER, WIRE_OBSERVER, new InvitationObserver());
            invitationEvents.add("player:" + client.player.getUUID());
            invitationEvents.add("invitation-channel:" + NetworkRegistry.hasChannel(connection,
                    S2CMaidCallInvitationPacket.TYPE.id()));
            invitationEvents.add("answer-channel:" + NetworkRegistry.hasChannel(connection,
                    C2SMaidCallAnswerPacket.TYPE.id()));
            invitationEvents.add("original-audio-supported:" + VoiceInput.supportsOriginalAudio());
            clientReady = true;
        }
        if (offerReceived && !answeredInvitation && client.screen == null) {
            var fullscreen = PlayerIncomingCallUi.fullscreen();
            var bubble = PlayerIncomingCallUi.bubble();
            if (matches(fullscreen) || matches(bubble)) {
                if (displayedRoute == null) {
                    displayedRoute = matches(fullscreen) ? "fullscreen" : "bubble";
                    invitationEvents.add("display:" + displayedRoute);
                    return;
                }
                answeredInvitation = ChatCallUiAcceptanceDriver.acceptVideoInvitation(invitation, maidId);
                if (answeredInvitation) {
                    invitationEvents.add("ui-accept");
                    String error = VoiceCallClient.errorKey();
                    if (error != null) invitationEvents.add("client-error:" + error);
                }
            } else if (!enteredPhone && !PhoneOverlay.isOperatingPhone()) {
                PhoneOverlay.toggle();
                enteredPhone = true;
                invitationEvents.add("phone-toggle");
            }
        }
        if (!submittedQuestion && questionCallId != null && questionCallId.equals(VoiceCallClient.connectedCallId())
                && maidId.equals(VoiceCallClient.maidId())) {
            var request = VoiceCallProtocol.Request.transcript(invitation.toString(), questionCallId, maidId, 0, QUESTION);
            questionSentAt = System.currentTimeMillis();
            invitationEvents.add("outbound-transcript:" + request.dialNonce() + "/" + request.callId()
                    + "/" + request.turn() + "/" + questionSentAt);
            PacketDistributor.sendToServer(new C2SVoiceCallPacket(request.toJson()));
            submittedQuestion = true;
        }
        if (endRequested && !clientHungUp && questionCallId != null
                && questionCallId.equals(VoiceCallClient.connectedCallId())) {
            VoiceCallClient.hangup();
            invitationEvents.add("ui-hangup:" + questionCallId);
            clientHungUp = true;
        }
    }

    private void inspectTaskSelfie(Minecraft client, String reference) {
        var page = PhoneOverlay.getCurrentPage();
        var probe = new LinkedHashMap<String, Object>();
        probe.put("chatReference", reference);
        probe.put("page", page == null ? "none" : page.getClass().getSimpleName());
        probe.put("previousState", chatImageProbe.get("state"));
        try {
            if (page instanceof GalleryViewerPage viewer) {
                String opened = (String) readField(viewer, "fileName");
                int[] rendered = (int[]) readField(viewer, "renderedImageSize");
                probe.put("viewerReference", opened);
                if (!reference.equals(opened)) {
                    probe.put("state", "wrong-viewer-reference");
                } else if (rendered == null || clientPhoto == null) {
                    probe.put("state", "waiting-for-viewer-render");
                } else {
                    var original = ImageIO.read(new ByteArrayInputStream(clientPhoto));
                    probe.put("renderedDimensions", List.of(rendered[0], rendered[1]));
                    chatImageLoaded = original != null && original.getWidth() == rendered[0]
                            && original.getHeight() == rendered[1];
                    probe.put("state", chatImageLoaded ? "rendered" : "viewer-size-mismatch");
                }
            } else if (!PhoneOverlay.isVisible()) {
                probe.put("state", "waiting-for-phone");
                if (!PhoneOverlay.isOperatingPhone()) PhoneOverlay.toggle();
            } else if (PhoneOverlay.hasActiveAnimation()) {
                probe.put("state", "waiting-for-phone-animation");
            } else if (page instanceof ChatPage chat && chat.matchesMaid(maidId)) {
                clickTaskSelfie(client.font, chat, reference, probe);
            } else {
                probe.put("state", "opening-private-chat");
                PhoneOverlay.openChatApp();
                PhoneOverlay.pushPage(new ChatPage(maidId, "小枫"));
            }
        } catch (ReflectiveOperationException | IOException error) {
            probe.put("state", "probe-error");
            probe.put("error", error.toString());
        } finally {
            chatImageProbe = probe;
        }
    }

    private static void clickTaskSelfie(Font font, ChatPage chat, String reference, Map<String, Object> probe)
            throws ReflectiveOperationException {
        int top = (int) inspectMethod(ChatPage.class, "navH").invoke(chat);
        int bottom = (int) inspectMethod(ChatPage.class, "historyBottom", int.class).invoke(chat, 0);
        int width = PhoneOverlay.getPhoneWidth();
        int offset = (int) readField(chat, "scrollOffset");
        var messages = (List<?>) readField(chat, "messages");
        int[] groups = (int[]) inspectMethod(ChatPage.class, "computeGroupStart").invoke(chat);
        probe.put("viewport", List.of(top, bottom));
        probe.put("scrollOffset", offset);
        probe.put("messageCount", messages.size());
        int rowBottom = bottom - 4 + offset;
        for (int i = messages.size() - 1; i >= 0; i--) {
            Object message = messages.get(i);
            var messageType = message.getClass();
            if (reference.equals(inspectMethod(messageType, "image").invoke(message))) {
                Object bounds = inspectMethod(ChatPage.class, "bubbleBounds", Font.class, int.class,
                        int.class, int.class, messageType).invoke(chat, font, 0, width, rowBottom, message);
                int left = (int) readField(bounds, "left");
                int y = (int) readField(bounds, "top");
                int imageWidth = (int) readField(bounds, "width");
                int height = (int) readField(bounds, "height");
                int visibleTop = Math.max(top, y);
                int visibleBottom = Math.min(bottom, y + height);
                probe.put("imageBounds", List.of(left, y, imageWidth, height));
                if (visibleTop >= visibleBottom) {
                    probe.put("state", "scrolling-to-image");
                    PhoneOverlay.handleMouseScroll(PhoneOverlay.getPhoneX() + width / 2.0,
                            PhoneOverlay.getPhoneY() + PhoneOverlay.getStatusBarHeight() + (top + bottom) / 2.0,
                            y < top ? 4 : -4);
                    return;
                }
                double x = left + imageWidth / 2.0;
                double localY = (visibleTop + visibleBottom) / 2.0 + PhoneOverlay.getStatusBarHeight();
                boolean consumed = PhoneOverlay.handlePhoneLocalMouse(x, localY,
                        GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
                PhoneOverlay.handlePhoneLocalMouse(x, localY, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
                probe.put("click", List.of(x, localY));
                probe.put("clickConsumed", consumed);
                probe.put("state", PhoneOverlay.getCurrentPage() instanceof GalleryViewerPage ? "opened-viewer" : "click-missed");
                return;
            }
            rowBottom -= (int) inspectMethod(ChatPage.class, "bubbleHeight", Font.class, messageType,
                    int.class, boolean.class).invoke(chat, font, message, width, groups[i] == i) + 4;
        }
        probe.put("state", "reference-missing-from-chat-page");
    }

    private static java.lang.reflect.Method inspectMethod(Class<?> type, String name, Class<?>... params)
            throws NoSuchMethodException {
        var method = type.getDeclaredMethod(name, params);
        method.setAccessible(true);
        return method;
    }

    private static Object readField(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private boolean matches(PlayerIncomingCallUi.IncomingCall call) {
        return call != null && call.video() && call.maid() != null
                && invitation.equals(call.id()) && call.maid().maidId().equals(maidId);
    }

    private final class InvitationObserver extends ChannelDuplexHandler {
        @Override
        public void channelRead(ChannelHandlerContext context, Object message) {
            if (message instanceof ClientboundCustomPayloadPacket packet
                    && packet.payload() instanceof AgentTaskSelfiePayloads.Request payload
                    && payload.event().equals(travelId)) cameraRequests.add(payload);
            if (message instanceof ClientboundCustomPayloadPacket packet
                    && packet.payload() instanceof S2CMaidCallInvitationPacket payload
                    && invitation.equals(payload.id())) {
                var offer = payload.invitation();
                if (offer == null) {
                    invitationEvents.add("inbound-close");
                } else {
                    invitationEvents.add("inbound-offer:" + offer.mode() + "/" + offer.maidId());
                    offerReceived = offer.mode() == MaidCallInvitation.Mode.VIDEO && offer.maidId().equals(maidId);
                }
            }
            if (message instanceof ClientboundCustomPayloadPacket packet
                    && packet.payload() instanceof S2CVoiceCallPacket payload) {
                var metadata = JsonParser.parseString(payload.metadataJson()).getAsJsonObject();
                if (metadata.has("dialNonce") && invitation.toString().equals(metadata.get("dialNonce").getAsString())
                        && !"AUDIO_CHUNK".equalsIgnoreCase(metadata.get("type").getAsString())) {
                    invitationEvents.add("inbound-voice:" + metadata);
                }
            }
            context.fireChannelRead(message);
        }

        @Override
        public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
            if (message instanceof ServerboundCustomPayloadPacket packet
                    && packet.payload() instanceof AgentTaskSelfiePayloads.Receipt payload
                    && cameraRequests.stream().anyMatch(request -> request.request().equals(payload.request()))) {
                cameraReceipts.add(payload);
            }
            if (message instanceof ServerboundCustomPayloadPacket packet
                    && packet.payload() instanceof C2SMaidCallAnswerPacket payload
                    && invitation.equals(payload.answer().invitationId())) {
                invitationEvents.add("outbound-answer:" + payload.answer().decision());
                if (payload.answer().decision() == MaidCallInvitation.Decision.ACCEPT) acceptsSent++;
            }
            context.write(message, promise);
        }
    }

    synchronized void tickServer(MinecraftServer server, ServerPlayer owner) {
        if (done || !clientReady) return;
        try {
            if (maid == null) setup(server, owner);
            if (goalId == null) {
                if (server.getTickCount() - started >= 420) startOrder(owner);
                return;
            }
            var call = VoiceCallSmokeBackend.callInfo(server, owner.getUUID());
            var sample = sample(server, owner, call);
            if (!goalId.equals(sample.goalId())) throw new IllegalStateException("Goal changed during the scenario");
            if (!video) {
                observePrivateReports(server, owner, sample);
                boolean waitForTimeout = privateScene == PrivateScene.UNAVAILABLE
                        || (privateScene == PrivateScene.SELFIE || requestedPhoto())
                        && cameraReceipts.stream().noneMatch(AgentTaskSelfiePayloads.Receipt::stored);
                if (deliveryTick != 0 && sample.tick() - deliveryTick >= 100
                        && (!waitForTimeout || releasedAt > 0 && server.overworld().getGameTime() >= releasedAt + 660)
                        && (privateScene != PrivateScene.SELFIE || chatImageLoaded || waitForTimeout)) {
                    savedPhoto = savedEntry(server);
                    finish(server, owner);
                }
                if (!done && sample.tick() - started >= 2 * DEADLINE_TICKS) {
                    samples.put("timeout", sample);
                    failure = deliveryTick == 0 ? "Timed out waiting for the private task to deliver"
                            : "Timed out waiting for the private task camera or chat viewer: " + chatImageProbe;
                    savedPhoto = savedEntry(server);
                    finish(server, owner);
                }
                return;
            }
            if (!samples.containsKey("before") && "approach".equals(sample.action())) {
                samples.put("before", sample);
                invitationEvents.add("server-owner:" + owner.getUUID() + "/owned:" + maid.isOwnedBy(owner)
                        + "/maid-phone:" + PhoneHelper.getPhoneTier(maid)
                        + "/eligible:" + VoiceCallService.canInvite(owner, maidId));
                if (!VoiceCallService.invite(owner, maidId, invitation)) throw new IllegalStateException("Video invitation refused");
            }
            if (call != null && maidId.equals(call.maidStableId())) {
                observeCall(server, sample, call);
            }
            observeArchivedTurn(server, owner, sample);
            if (samples.containsKey("return-movement") && sample.delivered() == 2) {
                samples.putIfAbsent("after", sample);
            }
            if (call == null && clientHungUp) {
                samples.putIfAbsent("hangup", sample);
                if (sample.tick() > samples.get("hangup").tick() && samples.containsKey("after")) {
                    finish(server, owner);
                }
            }
            if (!done && server.getTickCount() - started >= DEADLINE_TICKS) {
                failure = "Timed out waiting for live call, work or verified delivery";
                samples.put("timeout", sample);
                finish(server, owner);
            }
        } catch (java.io.IOException | RuntimeException exception) {
            failure = exception.getClass().getSimpleName() + ": " + exception.getMessage();
            finish(server, owner);
        }
    }

    private void setup(MinecraftServer server, ServerPlayer owner) throws java.io.IOException {
        started = server.getTickCount();
        orderCount = privateScene == PrivateScene.LIVE ? 4 : 2;
        ownerStockAtStart = owner.getInventory().countItem(Items.WARPED_STEM);
        var level = owner.serverLevel();
        originalOwnerPosition = owner.position();
        BlockPos origin = owner.blockPosition().atY(Math.min(level.getMaxBuildHeight() - 5,
                Math.max(180, owner.getBlockY() + 25)));
        for (int x = -4; x <= (orderCount == 4 ? 67 : 43); x++) {
            for (int z = -4; z <= 4; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            }
        }
        harvestTargets = (orderCount == 4 ? List.of(35, 41, 55, 65) : List.of(35, 41)).stream()
                .map(origin::east).toList();
        harvestTargets.forEach(pos -> level.setBlockAndUpdate(pos, Blocks.WARPED_STEM.defaultBlockState()));
        owner.teleportTo(origin.getX() + .5, origin.getY(), origin.getZ() + .5);

        maid = new EntityMaid(level);
        maid.setPos(origin.getX() + 2.5, origin.getY(), origin.getZ() + .5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        if (!video) maid.setModelId(SELFIE_MODEL);
        maid.setHomeModeEnable(false);
        maid.setMaidBackpackType(new BigBackpack());
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.IRON_AXE), false);
        maid.getAiChatManager().llmSite = site;
        maid.getAiChatManager().llmModel = model;
        if (!level.addFreshEntity(maid)) throw new IllegalStateException("Could not spawn the working maid");

        // The live provider answers the question. Synthesis traffic remains on loopback.
        if (video && !AvailableSites.LLM_SITES.containsKey(VOICE_SITE)) {
            localVoiceSite = new LLMOpenAISite(VOICE_SITE,
                    ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                    "http://127.0.0.1:1/v1", false, VoiceCallSmokeBackend.FAKE_KEY,
                    Map.of(), List.of(new LLMOpenAISite.ModelEntry(VOICE_SITE)));
            AvailableSites.LLM_SITES.put(VOICE_SITE, localVoiceSite);
        }
        if (video) {
            VoiceCallSmokeBackend.installFakeCredentials();
            localTts = VoiceCallSmokeBackend.startLocalTtsFixture(VoiceConversationSmokeBackend.toneWav());
            VoiceCallSmokeBackend.installLocalTts(server, VoiceCallSmokeBackend.newLoopbackTtsClient(localTts));
            if (!VoiceCallSmokeBackend.fakeCredentialInjected() || !VoiceCallSmokeBackend.localTtsInjected()) {
                throw new IllegalStateException("Could not isolate call synthesis");
            }
        }
        maidId = MaidStableIdHelper.getOrCreateStableId(maid);
        if (!video) {
            var manager = maid.getAiChatManager();
            manager.chatLanguage = "zh_cn";
            manager.customSetting = SETTING;
            historyId = ArchiveService.recordPlayerText(server, owner, maid, maidId, OWNER_HISTORY).playerMessageId();
            if (privateScene != PrivateScene.LIVE) startControlledModel();
        }
        if (privateScene != PrivateScene.LIVE) startOrder(owner);
    }

    private void startOrder(ServerPlayer owner) {
        String order = "【不限感知】收集" + orderCount + "个 minecraft:warped_stem 并带回来";
        callback = new OrderCallback(maid, owner, maidId);
        callback.enableAgentGoal(order);
        new AgentGoalBeginTool().onCall("material-order",
                new AgentGoalBeginTool.Result("minecraft:warped_stem", orderCount), callback);
        if (!callback.result.get("ok").getAsBoolean()) throw new IllegalStateException(callback.result.toString());
        goalId = callback.result.get("goal_id").getAsString();
        if (!video) privateGoalId = goalId;
        travelId = reportId("TRAVEL");
    }

    private UUID reportId(String kind) {
        return reportId(goalId, kind);
    }

    private static UUID reportId(String order, String kind) {
        return UUID.nameUUIDFromBytes((order + "/private-task/" + kind).getBytes(StandardCharsets.UTF_8));
    }

    private void observePrivateReports(MinecraftServer server, ServerPlayer owner, Sample sample) throws java.io.IOException {
        if ("approach".equals(sample.action())) samples.putIfAbsent("approach", sample);
        if (sample.stock() > 0) samples.putIfAbsent("collect", sample);
        if ("return".equals(sample.action())) samples.putIfAbsent("return", sample);
        if (sample.delivered() == orderCount && deliveryTick == 0) {
            deliveryTick = sample.tick();
            deliveryGameTime = server.overworld().getGameTime();
            ownerStockGain = owner.getInventory().countItem(Items.WARPED_STEM) - ownerStockAtStart;
            harvestedAll = harvestTargets.stream().allMatch(pos -> owner.serverLevel().getBlockState(pos).isAir());
            samples.put("delivery", sample);
        }
        if (sample.delivered() == 0 && !"return".equals(sample.action()) && !"handoff".equals(sample.action())) {
            for (String kind : List.of("FIRST_MATERIAL", "HALFWAY")) {
                if (clientReportCounts.getOrDefault(kind, 0L) == 1) samples.putIfAbsent(kind + "-owner-before-return", sample);
            }
        }
        if (privateScene != PrivateScene.LIVE && !controlledCalls.isEmpty() && releasedAt == 0) {
            var startedModel = samples.computeIfAbsent("model-request", ignored -> sample);
            if (sample.position().distanceTo(startedModel.position()) > 14 || sample.tick() - startedModel.tick() >= 300) {
                samples.put("model-release", sample);
                releasedAt = server.overworld().getGameTime();
                releasePhotoDecision.countDown();
            }
        }
        if (sample.tick() % 20 != 0) return;
        var archive = ArchiveService.snapshot(server, owner.getUUID(), maidId);
        var policy = SpaceService.socialPolicy(server);
        var scope = new SocialPolicyStore.Scope(owner.getUUID(), maidId);
        for (String kind : PRIVATE_REPORT_KINDS) {
            UUID id = reportId(kind);
            archive.ifPresent(value -> {
                var records = value.records().stream().filter(record -> id.toString().equals(record.messageId())).toList();
                reports.put(kind, records);
                if (!records.isEmpty() && sample.delivered() == 0 && !"return".equals(sample.action())
                        && !"handoff".equals(sample.action())) samples.putIfAbsent(kind + "-before-return", sample);
            });
            policy.taskReportReceipt(scope, id).ifPresent(receipt -> modelCalls.put(kind, receipt));
        }
        if (privateScene == PrivateScene.LIVE && requestedPhoto() && releasedAt == 0) {
            releasedAt = server.overworld().getGameTime();
        }
    }

    private boolean requestedPhoto() {
        var request = modelCalls.get("TRAVEL");
        return request != null && request.lifeResult() != null && "requested".equals(request.lifeResult().photo());
    }

    private JsonObject savedEntry(MinecraftServer server) throws IOException {
        server.saveEverything(true, true, false);
        return readTravelEntry(server, travelId);
    }

    private static JsonObject readTravelEntry(MinecraftServer server, UUID travel) throws IOException {
        var file = server.getWorldPath(LevelResource.ROOT).resolve("data/huhutalk_agent_task_reports.dat");
        if (!Files.isRegularFile(file)) return null;
        var data = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getCompound("data");
        for (Tag event : data.getList("events", Tag.TAG_STRING)) {
            var entry = JsonParser.parseString(event.getAsString()).getAsJsonObject();
            if (travel.toString().equals(entry.getAsJsonObject("event").get("id").getAsString())) return entry;
        }
        return null;
    }

    private void startControlledModel() throws IOException {
        controlledServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String name = "agent-task-selfie-fixture";
        controlledSite = new LLMOpenAISite(name,
                ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                "http://127.0.0.1:" + controlledServer.getAddress().getPort() + "/chat/completions",
                true, "fixture", Map.of(), List.of(new LLMOpenAISite.ModelEntry(name)));
        AvailableSites.LLM_SITES.put(name, controlledSite);
        maid.getAiChatManager().llmSite = name;
        maid.getAiChatManager().llmModel = name;
        var gson = new GsonBuilder().create();
        controlledServer.createContext("/chat/completions", exchange -> {
            try (exchange) {
                var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8)).getAsJsonObject();
                var input = JsonParser.parseString(body.getAsJsonArray("messages").get(1).getAsJsonObject()
                        .get("content").getAsString()).getAsJsonObject();
                controlledCalls.add(input);
                boolean travel = "TRAVEL".equals(input.get("event").getAsString());
                if (travel && !releasePhotoDecision.await(25, TimeUnit.SECONDS)) {
                    exchange.sendResponseHeaders(504, -1);
                    return;
                }
                String decision = gson.toJson(Map.of("body", travel ? "路上我想试着拍一张。" : "", "photo", travel));
                byte[] response = gson.toJson(Map.of("choices", List.of(Map.of("message",
                        Map.of("role", "assistant", "content", decision))))).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
        });
        controlledServer.start();
    }

    private Sample sample(MinecraftServer server, ServerPlayer owner, VoiceCallSmokeBackend.CallInfo call) {
        var facts = JsonParser.parseString(AgentGoalService.ownerTaskFacts(owner, maid, maidId).orElseThrow())
                .getAsJsonObject();
        var observe = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject();
        if (!observe.get("ok").getAsBoolean()
                || !facts.get("goal_id").equals(observe.getAsJsonObject("goal").get("id"))) {
            throw new IllegalStateException("Task observation changed identity " + observe);
        }
        var item = facts.getAsJsonArray("requirements").get(0).getAsJsonObject();
        String action = facts.has("action") ? facts.get("action").getAsString() : "";
        int stock = 0;
        var bag = maid.getAvailableBackpackInv();
        for (int slot = 0; slot < bag.getSlots(); slot++) {
            var stack = bag.getStackInSlot(slot);
            if (stack.is(Items.WARPED_STEM)) stock += stack.getCount();
        }
        return new Sample(server.getTickCount(), facts.get("goal_id").getAsString(), maid.position(),
                maid.distanceTo(owner), action, stock, item.get("remaining").getAsInt(), item.get("verified_delivery").getAsInt(),
                call == null ? "" : call.callId(), observe);
    }

    private void observeCall(MinecraftServer server, Sample sample, VoiceCallSmokeBackend.CallInfo call) {
        if (VoiceCallService.blocksAgentWork(server, maidId)) throw new IllegalStateException("Video call gates Agent work");
        samples.putIfAbsent("accepted", sample);
        if (!samples.containsKey("moving") && "approach".equals(sample.action())
                && sample.position().distanceTo(samples.get("accepted").position()) >= 2) samples.put("moving", sample);
        if (sample.stock() > 0) samples.putIfAbsent("collected", sample);
        if ("return".equals(sample.action())) samples.putIfAbsent("returning", sample);
        var returning = samples.get("returning");
        if (returning != null && returning.ownerDistance() - sample.ownerDistance() >= 2) {
            samples.putIfAbsent("return-movement", sample);
        }
        if (questionCallId == null && sample.remaining() > 0) {
            expectedRemaining = sample.remaining();
            questionCallId = call.callId();
        }
        if (call.callId().equals(questionCallId) && call.turn() == 1 && questionTick == 0) {
            questionTick = sample.tick();
            samples.put("question", sample);
        }
        int windowStart = questionTick == 0 ? samples.get("accepted").tick() : questionTick;
        if (sample.tick() - windowStart >= QUESTION_WINDOW_TICKS
                && samples.containsKey("return-movement") && !endRequested) {
            samples.put("before-hangup", sample);
            endRequested = true;
        }
    }

    private void observeArchivedTurn(MinecraftServer server, ServerPlayer owner, Sample sample) {
        if (questionTick == 0 || questionSentAt == 0 || answerRecord != null) return;
        var archive = ArchiveService.snapshot(server, owner.getUUID(), maidId).orElse(null);
        if (archive == null) return;
        for (var record : archive.records()) {
            if (record.source() != ArchiveSource.ONLINE_PHONE_TEXT
                    || record.recordedAtEpochMillis() < questionSentAt) continue;
            if (questionRecord == null && record.role() == ArchiveRole.PLAYER && QUESTION.equals(record.text())) {
                questionRecord = record;
            }
            if (questionRecord != null && record.role() == ArchiveRole.MAID
                    && questionRecord.turnId().equals(record.turnId())
                    && questionRecord.messageId().equals(record.relatedMessageId())) {
                answerRecord = record;
                samples.put("answer", sample);
                return;
            }
        }
    }

    private void finish(MinecraftServer server, ServerPlayer owner) {
        if (failure != null && VoiceCallService.hasActiveCallForPlayer(server, owner.getUUID())) {
            VoiceCallService.onLogout(owner.getUUID());
        }
        if (goalId != null) AgentGoalService.cancel(callback, goalId);
        if (maid != null) maid.discard();
        if (originalOwnerPosition != null) owner.teleportTo(originalOwnerPosition.x, originalOwnerPosition.y, originalOwnerPosition.z);
        if (localTts != null) {
            VoiceCallSmokeBackend.restoreLocalTts(server);
            localTts.close();
        }
        if (video) VoiceCallSmokeBackend.restoreFakeCredentials();
        if (localVoiceSite != null) AvailableSites.LLM_SITES.remove(VOICE_SITE, localVoiceSite);
        releasePhotoDecision.countDown();
        if (controlledServer != null) controlledServer.stop(0);
        if (controlledSite != null) AvailableSites.LLM_SITES.remove(controlledSite.id(), controlledSite);
        done = true;
    }

    synchronized void writeEvidence(Path output, Map<String, Object> checks) throws java.io.IOException {
        if (!video) {
            writePrivateEvidence(output, checks);
            return;
        }
        var outcomes = new LinkedHashMap<String, Boolean>();
        boolean connected = offerReceived && displayedRoute != null && acceptsSent == 1 && samples.containsKey("accepted");
        outcomes.put("agent-video-moving", connected && ordered("before", "accepted", "moving"));
        outcomes.put("agent-video-collecting", connected && ordered("moving", "collected", "returning"));
        outcomes.put("agent-video-returning", connected && ordered("returning", "return-movement", "after"));
        outcomes.put("agent-video-hangup", connected && ordered("before-hangup", "hangup"));
        var question = samples.get("question");
        String answer = answerRecord == null ? null : answerRecord.text();
        outcomes.put("agent-video-live-answer", connected && question != null && question.remaining() == expectedRemaining
                && answer != null && Pattern.compile("(?i)LEFT\\s*=\\s*" + expectedRemaining + "(?!\\d)")
                .matcher(answer).find());
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("goalId", goalId);
        evidence.put("invitationId", invitation);
        evidence.put("invitationEvents", List.copyOf(invitationEvents));
        evidence.put("samples", samples);
        evidence.put("question", QUESTION);
        evidence.put("expectedRemaining", expectedRemaining);
        evidence.put("answer", answer);
        evidence.put("questionCallId", questionCallId);
        evidence.put("questionTurn", questionTick == 0 ? null : 1);
        evidence.put("questionSentAt", questionSentAt);
        evidence.put("questionRecord", questionRecord);
        evidence.put("answerRecord", answerRecord);
        evidence.put("checks", outcomes);
        evidence.put("failure", failure);
        evidence.put("audio", "Loopback only. This fixture checks the live model's textual answer.");
        Files.writeString(output.resolve(EVIDENCE), new GsonBuilder().setPrettyPrinting().create().toJson(evidence));
        readChecks(output, checks);
    }

    private void writePrivateEvidence(Path output, Map<String, Object> checks) throws java.io.IOException {
        var outcomes = new LinkedHashMap<String, Boolean>();
        boolean delivered = ordered("approach", "collect", "return", "delivery")
                && harvestedAll && ownerStockGain == orderCount
                && count("RETURN") == 1 && count("DELIVERED") == 1
                && clientReportCounts.getOrDefault("RETURN", 0L) == 1
                && clientReportCounts.getOrDefault("DELIVERED", 0L) == 1;
        boolean doneEntry = savedPhoto != null && "DONE".equals(savedPhoto.get("phase").getAsString());
        long acceptedReceipts = cameraReceipts.stream().filter(AgentTaskSelfiePayloads.Receipt::stored).count();
        var image = clientPhoto == null ? null : ImageIO.read(new ByteArrayInputStream(clientPhoto));
        boolean photo = image != null && image.getWidth() > 0 && image.getHeight() > 0 && clientImageCount == 1 && galleryPhoto;
        if (privateScene == PrivateScene.LIVE) {
            outcomes.put("agent-private-task-milestones", delivered && count("FIRST_MATERIAL") == 1
                    && count("HALFWAY") == 1 && clientReportCounts.getOrDefault("FIRST_MATERIAL", 0L) == 1
                    && clientReportCounts.getOrDefault("HALFWAY", 0L) == 1
                    && samples.containsKey("FIRST_MATERIAL-owner-before-return")
                    && samples.containsKey("HALFWAY-owner-before-return"));
            var travel = modelCalls.get("TRAVEL");
            var life = travel == null ? null : travel.lifeResult();
            var input = life == null || life.modelInput() == null ? new JsonObject()
                    : JsonParser.parseString(life.modelInput()).getAsJsonObject();
            var history = input.getAsJsonObject("recent_owner_message");
            var transport = input.getAsJsonObject("observed_transport");
            outcomes.put("agent-private-task-travel", life != null
                    && travel.status() == SocialPolicyStore.Status.SUCCEEDED
                    && doneEntry && count("TRAVEL") <= 1
                    && ((life.body() == null || life.body().isBlank()) || clientTravelMessage && count("TRAVEL") == 1));
            outcomes.put("agent-private-task-life-context", history != null
                    && historyId.equals(history.get("message_id").getAsString())
                    && OWNER_HISTORY.equals(history.get("text").getAsString())
                    && input.has("observed_situation") && input.has("recent_work_mode")
                    && transport != null && "none".equals(transport.get("vehicle").getAsString())
                    && !transport.get("in_water").getAsBoolean()
                    && transport.has("water_within_3_horizontal_blocks_and_y_minus_2_to_plus_1")
                    && !transport.get("water_within_3_horizontal_blocks_and_y_minus_2_to_plus_1").getAsBoolean()
                    && SETTING.equals(input.get("character_setting").getAsString())
                    && "zh_cn".equals(input.get("language").getAsString()));
        } else if (privateScene == PrivateScene.SELFIE) {
            var release = samples.get("model-release");
            var event = savedPhoto == null ? null : savedPhoto.getAsJsonObject("event");
            boolean moved = release != null && event != null && release.position().distanceTo(new Vec3(
                    event.get("x").getAsDouble(), event.get("y").getAsDouble(), event.get("z").getAsDouble())) > 12;
            outcomes.put("agent-private-task-selfie", delivered && requestedPhoto() && moved && doneEntry && photo
                    && chatImageLoaded && cameraRequests.size() == 1 && acceptedReceipts == 1
                    && count("TRAVEL") == 1 && ownerMatchesSavedEvent(event));
            if (photo) Files.write(output.resolve(PHOTO_EVIDENCE), clientPhoto);
        } else {
            long stoppedAt = doneEntry ? savedPhoto.get("nextTry").getAsLong() : 0;
            boolean timedOut = stoppedAt - releasedAt >= 600 && stoppedAt - releasedAt < 660;
            outcomes.put("agent-private-task-selfie-timeout", delivered && requestedPhoto() && timedOut
                    && deliveryGameTime < stoppedAt
                    && !cameraRequests.isEmpty() && cameraReceipts.size() == cameraRequests.size()
                    && acceptedReceipts == 0 && clientImageCount == 0 && count("TRAVEL") == 1
                    && ownerMatchesSavedEvent(savedPhoto.getAsJsonObject("event")));
        }
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("scene", privateScene);
        evidence.put("goalId", goalId);
        evidence.put("maidId", maidId);
        evidence.put("recipient", recipient);
        evidence.put("historyMessageId", historyId);
        evidence.put("samples", samples);
        evidence.put("reports", reports);
        evidence.put("clientReportCounts", clientReportCounts);
        evidence.put("ownerStockGain", ownerStockGain);
        evidence.put("deliveryGameTime", deliveryGameTime);
        evidence.put("harvestedAllTargets", harvestedAll);
        evidence.put("modelCalls", modelCalls);
        evidence.put("modelCallCount", modelCalls.size());
        evidence.put("model", privateScene == PrivateScene.LIVE ? site + "/" + model : "controlled loopback");
        evidence.put("controlledCalls", List.copyOf(controlledCalls));
        evidence.put("controlledCallCount", controlledCalls.size());
        evidence.put("photoDecisionReleasedAt", releasedAt);
        evidence.put("savedTravelEntry", savedPhoto);
        evidence.put("cameraRequests", List.copyOf(cameraRequests));
        evidence.put("cameraReceipts", List.copyOf(cameraReceipts));
        evidence.put("travelEvent", travelId);
        evidence.put("privateChatImageCount", clientImageCount);
        evidence.put("privateChatImageReference", clientPhotoReference);
        evidence.put("galleryUsesChatReference", galleryPhoto);
        evidence.put("openedFromPrivateChat", chatImageLoaded);
        evidence.put("chatImageProbe", chatImageProbe);
        evidence.put("avatarModel", maid == null ? null : maid.getModelId());
        evidence.put("imageDimensions", photo ? List.of(image.getWidth(), image.getHeight()) : null);
        evidence.put("imageArtifact", photo && privateScene == PrivateScene.SELFIE ? PHOTO_EVIDENCE : null);
        evidence.put("checks", outcomes);
        evidence.put("failure", failure);
        String name = privateEvidence(privateScene);
        Files.writeString(output.resolve(name), new GsonBuilder().setPrettyPrinting().create().toJson(evidence));
        readChecks(output, checks, name);
    }

    private boolean ownerMatchesSavedEvent(JsonObject event) {
        return recipient != null && event != null && recipient.toString().equals(event.get("owner").getAsString())
                && maidId.equals(event.get("maid").getAsString());
    }

    private int count(String kind) {
        return reports.getOrDefault(kind, List.of()).size();
    }

    private static String privateEvidence(PrivateScene scene) {
        return switch (scene) {
            case LIVE -> PRIVATE_EVIDENCE;
            case SELFIE -> "agent-private-task-selfie.json";
            case UNAVAILABLE -> "agent-private-task-selfie-timeout.json";
        };
    }

    static void readChecks(Path output, Map<String, Object> checks) throws java.io.IOException {
        readChecks(output, checks, EVIDENCE);
        for (var scene : PrivateScene.values()) readChecks(output, checks, privateEvidence(scene));
    }

    static void verifyRestart(MinecraftServer server, ServerPlayer owner, Path output) throws IOException {
        var evidence = new LinkedHashMap<String, Object>();
        boolean same = true;
        for (var scene : PrivateScene.values()) {
            var file = output.resolve(privateEvidence(scene));
            if (!Files.isRegularFile(file)) {
                same = false;
                continue;
            }
            var initial = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            if (!initial.has("savedTravelEntry") || !initial.has("travelEvent")) {
                same = false;
                continue;
            }
            var travel = UUID.fromString(initial.get("travelEvent").getAsString());
            String stableId = initial.get("maidId").getAsString();
            var persisted = readTravelEntry(server, travel);
            var archive = ArchiveService.snapshot(server, owner.getUUID(), stableId).orElseThrow();
            var policy = SpaceService.socialPolicy(server);
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), stableId);
            var actualCounts = new LinkedHashMap<String, Long>();
            var modelRequestIds = new LinkedHashMap<String, UUID>();
            for (var expected : initial.getAsJsonObject("reports").entrySet()) {
                String key = expected.getKey();
                var id = UUID.nameUUIDFromBytes((initial.get("goalId").getAsString() + "/private-task/" + key)
                        .getBytes(StandardCharsets.UTF_8));
                long count = archive.records().stream().filter(record -> id.toString().equals(record.messageId())).count();
                actualCounts.put(key, count);
                same &= count == expected.getValue().getAsJsonArray().size();
                var request = policy.taskReportReceipt(scope, id).orElse(null);
                var prior = initial.getAsJsonObject("modelCalls").getAsJsonObject(key);
                same &= prior == null ? request == null
                        : request != null && prior.get("id").getAsString().equals(request.id().toString());
                if (request != null) modelRequestIds.put(key, request.id());
            }
            boolean sameEntry = initial.get("savedTravelEntry").equals(persisted);
            same &= sameEntry;
            evidence.put(scene.name(), Map.of("sameTravelEntry", sameEntry, "archiveCounts", actualCounts,
                    "modelRequestIds", modelRequestIds));
        }
        evidence.put("same", same);
        Files.writeString(output.resolve("agent-private-task-restart.json"), new GsonBuilder().create().toJson(evidence));
    }

    static void readRestartCheck(Path output, Map<String, Object> checks) throws IOException {
        Path serverEvidence = output.resolve("agent-private-task-restart.json");
        Path initialPhoto = output.resolve(privateEvidence(PrivateScene.SELFIE));
        if (!Files.isRegularFile(serverEvidence) || !Files.isRegularFile(initialPhoto)) return;
        var restart = JsonParser.parseString(Files.readString(serverEvidence)).getAsJsonObject();
        var initial = JsonParser.parseString(Files.readString(initialPhoto)).getAsJsonObject();
        var travel = UUID.fromString(initial.get("travelEvent").getAsString());
        var stableId = initial.get("maidId").getAsString();
        var reference = ChatHistoryStorage.taskSelfieImage(stableId, travel);
        long count = ChatHistoryStorage.getMessages(stableId).stream()
                .filter(message -> travel.equals(message.requestId()) && message.image() != null).count();
        var bytes = reference == null ? null : PhotoLibrary.readBytes(reference);
        var imageFile = output.resolve(PHOTO_EVIDENCE);
        boolean sameImage = bytes != null && Files.isRegularFile(imageFile)
                && reference.equals(initial.get("privateChatImageReference").getAsString())
                && PhotoLibrary.listGallery().contains(reference)
                && java.util.Arrays.equals(bytes, Files.readAllBytes(imageFile));
        var clientCounts = new LinkedHashMap<String, Map<String, Long>>();
        boolean sameClientReports = true;
        for (var scene : PrivateScene.values()) {
            Path sceneFile = output.resolve(privateEvidence(scene));
            if (!Files.isRegularFile(sceneFile)) {
                sameClientReports = false;
                continue;
            }
            var previous = JsonParser.parseString(Files.readString(sceneFile)).getAsJsonObject();
            var expected = previous.getAsJsonObject("clientReportCounts");
            if (expected == null) {
                sameClientReports = false;
                continue;
            }
            var messages = ChatHistoryStorage.getMessages(previous.get("maidId").getAsString());
            var counts = new LinkedHashMap<String, Long>();
            for (var entry : expected.entrySet()) {
                UUID id = reportId(previous.get("goalId").getAsString(), entry.getKey());
                long actual = messages.stream().filter(message -> id.equals(message.outingId())).count();
                counts.put(entry.getKey(), actual);
                sameClientReports &= actual == entry.getValue().getAsLong();
            }
            clientCounts.put(scene.name(), counts);
        }
        restart.addProperty("clientImageCount", count);
        restart.addProperty("imageBytesMatch", sameImage);
        restart.add("clientReportCounts", new GsonBuilder().create().toJsonTree(clientCounts));
        boolean passed = restart.get("same").getAsBoolean() && count == 1 && sameImage && sameClientReports;
        Files.writeString(serverEvidence, new GsonBuilder().create().toJson(restart));
        checks.put("agent-private-task-restart", Map.of("status", passed ? "passed" : "failed",
                "evidence", List.of(serverEvidence.getFileName().toString())));
    }

    private static void readChecks(Path output, Map<String, Object> checks, String evidenceName) throws java.io.IOException {
        Path file = output.resolve(evidenceName);
        if (!Files.isRegularFile(file)) return;
        var evidence = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        evidence.getAsJsonObject("checks").entrySet().forEach(entry -> checks.put(entry.getKey(),
                Map.of("status", entry.getValue().getAsBoolean() ? "passed" : "failed",
                        "evidence", evidence.has("imageArtifact")
                                ? List.of(evidenceName, evidence.get("imageArtifact").getAsString()) : List.of(evidenceName))));
    }

    private boolean ordered(String... names) {
        int previous = -1;
        for (String name : names) {
            var sample = samples.get(name);
            if (sample == null || sample.tick() < previous) return false;
            previous = sample.tick();
        }
        return true;
    }

    private record Sample(int tick, String goalId, Vec3 position, double ownerDistance, String action, int stock, int remaining,
                          int delivered, String callId, JsonObject observation) {}

    private static final class OrderCallback extends HuhuTalkChatCallback {
        private JsonObject result;

        OrderCallback(EntityMaid maid, ServerPlayer owner, String stableId) {
            super(maid.getAiChatManager(), new ArrayList<>(), owner, stableId, true, null, true);
        }

        @Override
        public LLMCallback addToolResult(String result, String callId) {
            this.result = JsonParser.parseString(result).getAsJsonObject();
            return this;
        }
    }
}
