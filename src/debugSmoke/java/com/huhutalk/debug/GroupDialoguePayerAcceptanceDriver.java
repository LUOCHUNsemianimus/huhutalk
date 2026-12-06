package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.google.gson.JsonObject;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Entry;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.PayerType;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Slot;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Stage;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupVideoPayloads.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.netty.channel.ChannelPipeline;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.network.HandlerNames;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class GroupDialoguePayerAcceptanceDriver {
    private static final String PROFILE = "group-dialogue-payer";
    private static final boolean MEDIA_TEMPO_ONLY = Boolean.getBoolean("huhutalk.acceptanceMediaTempoOnly");
    private static final boolean PICNIC_OUTLET = Boolean.getBoolean("huhutalk.acceptancePicnicOutlet");
    private static final boolean PICNIC_ONLY = Boolean.getBoolean("huhutalk.acceptancePicnicOnly");
    private static final List<String> REQUIRED = List.of("two-player-mentions", "sponsored-segment",
            "video-reply-playback", "payer-ledger", GroupDialogueFiveThreeScenario.CHECK,
            GroupDialogueIdleOpeningScenario.CHECK, GroupDialogueGreetingScenario.CHECK, GroupDialogueHighProfileScenario.CHECK, GroupDialoguePrivateOutletScenario.CHECK, GroupDialogueVideoOutletScenario.CHECK, GroupDialogueIdleTextCycleScenario.CHECK, GroupDialogueHighIdleScenario.CHECK,
            GroupDialogueTextSourceScenario.CHECK, GroupDialogueHistoryRetrievalScenario.CHECK, GroupDialogueWaitQuoteScenario.CHECK, GroupDialogueHighContextScenario.CHECK,
            GroupDialogueSpaceOwnerScenario.CHECK, GroupDialoguePaidSummaryScenario.CHECK);
    private static final List<String> NAMES = List.of("FixtureMaple", "FixtureBell");
    private static final String VIDEO = "Fixture sponsored question?";
    private static final String SPOKEN = "The fixture reply.";
    private static final String PROBE = "huhutalk_group_payer_observer";
    private static final Gson JSON = new Gson().newBuilder().setPrettyPrinting().create();

    private static final boolean CREATE_GREETING_ONLY =
            Boolean.getBoolean("huhutalk.acceptanceCreateGreetingOnly");
    private static final boolean SUMMARY_ONLY = Boolean.getBoolean("huhutalk.acceptanceSummaryOnly");
    private static final boolean IDLE_ROSTER_ONLY = Boolean.getBoolean("huhutalk.acceptanceIdleRosterOnly");
    private static final boolean WAIT_POLICY_ONLY = Boolean.getBoolean("huhutalk.acceptanceWaitPolicyOnly");
    private static final boolean HIGH_CADENCE_OVERLAP_ONLY = Boolean.getBoolean("huhutalk.acceptanceHighCadenceOverlapOnly");
    private static final boolean HIGH_BUDGET_DISPLAY_ONLY = Boolean.getBoolean("huhutalk.acceptanceHighBudgetDisplayOnly");
    private static final GroupDialoguePayerAcceptanceDriver DRIVER = new GroupDialoguePayerAcceptanceDriver();
    private volatile GroupDialogueHighCadenceOverlapScenario highCadenceOverlap;
    private GroupDialogueHighBudgetDisplayScenario highBudgetDisplay;
    private enum Phase { CONNECT, SETUP, HIGH_BUDGET_DISPLAY, CREATE_GREETING, HIGH_CADENCE_OVERLAP, WAIT_POLICY, IDLE_ROSTER, FIVE_THREE, OMIT_NEXT, IDLE_OPENING, IDLE_TEXT, GREETING_SETUP, GREETING, HIGH_SETUP, HIGH_PROFILE, PRIVATE_SETUP, PRIVATE_OUTLET, OWNER_VIDEO_SETUP, OWNER_VIDEO, CALL, READY, VIDEO, END_CALL, MENTIONS, TEXT_SOURCE, RETRIEVAL, WAIT_QUOTE_SETUP, WAIT_QUOTE, HIGH_CONTEXT_SETUP, HIGH_CONTEXT, SPACE_SETUP, SPACE, HIGH_IDLE, ORDINARY_SCOPE, PAID_SUMMARY, MEDIA_TEMPO, MEDIA_TEMPO_REOPEN, MEDIA_TEMPO_ATTACH, PICNIC, DONE }
    private record Scene(UUID host, UUID peer, Actor first, Actor second, GroupDialogueFiveThreeScenario publicMentions) {}
    record Receipt(String stage, String account, String marker, String character, int status) {}

    private NightGroupVideoMediaProbe hostMedia = new NightGroupVideoMediaProbe();
    private final GroupDialogueMediaTempoScenario tempo = new GroupDialogueMediaTempoScenario();
    private Path tempoPaymentStorage;
    private boolean tempoOpenRequested;
    private boolean tempoOpenFailed;
    private CompletableFuture<Void> tempoReopened;
    private NightGroupVideoMediaProbe peerMedia = new NightGroupVideoMediaProbe();
    private final List<Receipt> receipts = new CopyOnWriteArrayList<>();
    private final Map<String, Object> checks = new LinkedHashMap<>();
    private final byte[] audio = NightGroupVideoTone.mp3();
    private final List<Receipt> textSourceReceipts = new CopyOnWriteArrayList<>();
    private final java.util.concurrent.atomic.AtomicInteger httpRequests = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.regex.Pattern TEXT_SOURCE_READY =
            java.util.regex.Pattern.compile(GroupDialogueTextSourceScenario.READY_MARKER + "[0-9a-f-]{36}");
    private GroupDialogueTextSourceScenario textSource;
    private final GroupDialogueHistoryRetrievalScenario historyRetrieval = new GroupDialogueHistoryRetrievalScenario();
    private CompletableFuture<GroupDialogueHistoryRetrievalScenario.Seed> retrievalSetup;
    private final List<GroupDialogueWaitPolicyScenario> waitPolicies = new CopyOnWriteArrayList<>();
    private GroupDialogueWaitPolicyScenario waitPolicy;
    private CompletableFuture<Void> waitPolicySetup;
    private long firstWaitCreateAfter;
    private int setupCompletedTick;
    private volatile GroupDialogueWaitQuoteScenario waitQuote;
    private CompletableFuture<Void> waitQuoteSetup;
    private Phase phase = Phase.CONNECT;
    private long entered = System.nanoTime();
    private ChannelPipeline pipeline;
    private DiamondCoopLocalPlayer peer;
    private HttpServer http;
    private URI endpoint;
    private GroupPayerSmokePayments paymentFixture;
    private final GroupDialoguePaidSummaryScenario paidSummary = new GroupDialoguePaidSummaryScenario(SUMMARY_ONLY);
    private final GroupDialogueHistoryPhone historyPhone = new GroupDialogueHistoryPhone();
    private CompletableFuture<Void> paidSummaryPreferences;
    private CompletableFuture<Void> paidSummarySetup;
    private CompletableFuture<Void> paidSummaryReopen;
    private CompletableFuture<Void> paidSummaryIdleSetup;
    private CompletableFuture<Void> paidSummaryIdleVerification;
    private boolean paidSummarySent;
    private long paidSummaryReopenedAt;
    private UUID group;
    private GroupVideoReplyAccountingScenario accounting;
    private Scene scene;
    private volatile GroupDialogueFiveThreeScenario publicMentions;
    private volatile GroupDialogueOrdinaryScopeScenario ordinaryScope;
    private volatile GroupDialogueIdleRosterScopeScenario idleRoster;
    private volatile GroupDialogueIdleOpeningScenario idleOpening;
    private CompletableFuture<Void> idleSetup;
    private volatile GroupDialogueIdleTextCycleScenario idleText;
    private CompletableFuture<Void> idleTextSetup;
    private volatile GroupDialogueGreetingScenario greeting;
    private volatile GroupDialogueCreateGreetingScenario createGreeting;
    private volatile MinecraftServer createGreetingServer;
    private CompletableFuture<Void> createGreetingSetup;
    private long createGreetingAfter;
    private int createGreetingSetupTick;
    private CompletableFuture<Void> greetingSetup;
    private volatile MinecraftServer greetingServer;
    private volatile GroupDialoguePrivateOutletScenario privateOutlet;
    private CompletableFuture<Void> privateSetup;
    private volatile GroupDialogueVideoOutletScenario ownerVideo;
    private GroupDialogueVideoOutletScenario acceptedVideo;
    private CompletableFuture<Void> ownerVideoTask;
    private boolean ownerVideoCredentialsInstalled;
    private volatile GroupDialogueHighProfileScenario highProfile;
    private volatile GroupDialogueHighContextScenario highContext;
    private final GroupDialogueSpaceOwnerScenario spaceOwner = new GroupDialogueSpaceOwnerScenario();
    private CompletableFuture<Void> spaceSetup;
    private final GroupDialoguePicnicOutletScenario picnic = new GroupDialoguePicnicOutletScenario();
    private int spaceFixture;
    private CompletableFuture<Void> highContextSetup;
    private CompletableFuture<Void> highSetup;
    private volatile GroupDialogueHighIdleScenario highIdle;
    private CompletableFuture<Void> highIdleSetup;
    private int peerSpeechOffset;
    private long nextQuiet;
    private CompletableFuture<Scene> setup;
    private CompletableFuture<List<Message>> mentionHistory;
    private final Map<String, Object> mentionEvidence = new LinkedHashMap<>();
    private Long peerGateSequence;
    private CompletableFuture<List<Entry>> sample;
    private List<Entry> ledger = List.of();
    private NightGroupVideoMediaProbe.SpeechEvent played;

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (!PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                || System.getProperty("huhutalk.acceptanceOutput", "").isBlank()) return;
        var mc = Minecraft.getInstance();
        try {
            DRIVER.tick(mc);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Group payer fixture stopped in {}", DRIVER.phase, failure);
            DRIVER.finish(mc, failure);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPicnicOwnerPhoneRender(RenderGuiEvent.Post event) {
        if (PICNIC_OUTLET && DRIVER.phase == Phase.PICNIC) DRIVER.picnic.ownerPhone().observeDraw();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onHistoryPhoneRender(RenderGuiEvent.Post event) {
        if (DRIVER.phase == Phase.HIGH_BUDGET_DISPLAY) DRIVER.highBudgetDisplay.observeDraw();
        if (SUMMARY_ONLY && DRIVER.phase == Phase.PAID_SUMMARY) DRIVER.historyPhone.observeDraw();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onServerTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (server == DRIVER.createGreetingServer) {
            DRIVER.createGreeting.captureRestart(server, DRIVER.paymentFixture);
        }
        if (server != DRIVER.greetingServer) return;
        DRIVER.greeting.captureReopen(server, DRIVER.paymentFixture);
    }

    private void tick(Minecraft mc) throws IOException {
        if (phase == Phase.DONE) return;
        require(System.nanoTime() - entered < ((phase == Phase.HIGH_IDLE || phase == Phase.ORDINARY_SCOPE) ? 130_000_000_000L : 100_000_000_000L),
                "Timed out in " + phase);
        var server = mc.getSingleplayerServer();
        if (phase == Phase.CONNECT) {
            if (server == null || mc.player == null || mc.level == null || mc.screen != null) return;
            Path expected = Path.of(System.getProperty("huhutalk.voiceBubbleSmokeWorld")).toAbsolutePath().normalize();
            require(server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(expected)
                    && mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(expected.getParent().getParent()),
                    "Fixture requires its isolated game directory and save");
            if (GroupVideoReplyAccountingScenario.enabled()) {
                accounting = new GroupVideoReplyAccountingScenario(server, expected);
            }
            startHttp();
            pipeline = mc.getConnection().getConnection().channel().pipeline();
            pipeline.addBefore(HandlerNames.PACKET_HANDLER, PROBE, hostMedia);
            pipeline.addBefore(PROBE, PROBE + "-ordinary", new io.netty.channel.ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(io.netty.channel.ChannelHandlerContext context, Object message) {
                    var scenario = ordinaryScope;
                    if (scenario != null && message instanceof net.minecraft.network.protocol.Packet<?> packet) {
                        scenario.receiveHost(packet);
                    }
                    var creation = createGreeting;
                    if (creation != null
                            && message instanceof net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket packet) {
                        creation.receive(packet.payload());
                    }
                    context.fireChannelRead(message);
                }
            });
            if (PICNIC_OUTLET)
                pipeline.addBefore(HandlerNames.PACKET_HANDLER, PROBE + "-picnic", picnic.ownerPhone().observeOwnerResults());
            peer = new DiamondCoopLocalPlayer(server, "FixturePayerPeer", payload -> {
                peerMedia.receive(payload);
                var scenario = ordinaryScope;
                if (scenario != null) scenario.receivePeer(payload);
                if (PICNIC_OUTLET) picnic.ownerPhone().receive(payload);
            });
            enter(Phase.SETUP);
            return;
        }
        if (phase == Phase.MEDIA_TEMPO_REOPEN) {
            reopenTempo(mc);
            return;
        }
        require(server != null && mc.player != null, "Isolated game disconnected");
        peer.requireConnected();
        hostMedia.drain(switch (phase) {
            case HIGH_CADENCE_OVERLAP -> highCadenceOverlap.primary;
            case WAIT_POLICY -> waitPolicy.group;
            case CREATE_GREETING -> createGreeting.group;
            case IDLE_ROSTER -> idleRoster.group();
            case OWNER_VIDEO_SETUP, OWNER_VIDEO -> ownerVideo.group();
            case FIVE_THREE, OMIT_NEXT -> publicMentions.group;
            case HIGH_IDLE -> highIdle.group();
            case GREETING_SETUP, GREETING -> greeting.group;
            case PRIVATE_SETUP, PRIVATE_OUTLET -> privateOutlet.group();
            case TEXT_SOURCE -> textSource.group();
            case WAIT_QUOTE_SETUP, WAIT_QUOTE -> waitQuote.group;
            case HIGH_CONTEXT_SETUP, HIGH_CONTEXT -> highContext.group;
            case SPACE_SETUP, SPACE -> spaceOwner.group();
            case MEDIA_TEMPO, MEDIA_TEMPO_ATTACH -> tempo.group();
            case PICNIC -> picnic.group();
            case ORDINARY_SCOPE -> ordinaryScope.group();
            case PAID_SUMMARY -> paidSummarySetup.isDone() ? paidSummary.group() : null;
            default -> group;
        });
        peerMedia.drain(switch (phase) {
            case HIGH_CADENCE_OVERLAP -> highCadenceOverlap.peerObservedGroup();
            case WAIT_POLICY -> waitPolicy.group;
            case CREATE_GREETING -> createGreeting.group;
            case IDLE_ROSTER -> idleRoster.group();
            case OWNER_VIDEO_SETUP, OWNER_VIDEO -> ownerVideo.group();
            case PRIVATE_SETUP, PRIVATE_OUTLET -> privateOutlet.group();
            case TEXT_SOURCE -> textSource.group();
            case WAIT_QUOTE_SETUP, WAIT_QUOTE -> waitQuote.group;
            case HIGH_CONTEXT_SETUP, HIGH_CONTEXT -> highContext.group;
            case SPACE_SETUP, SPACE -> spaceOwner.group();
            case MEDIA_TEMPO, MEDIA_TEMPO_ATTACH -> tempo.group();
            case PICNIC -> picnic.group();
            case ORDINARY_SCOPE -> ordinaryScope.group();
            case PAID_SUMMARY -> paidSummarySetup.isDone() ? paidSummary.group() : null;
            case RETRIEVAL -> historyRetrieval.group();
            default -> group;
        });
        acknowledgePeer();
        var peerFloor = peerMedia.floorState();
        if (peerFloor != null && System.nanoTime() >= nextQuiet) {
            peer.sendPayload(new FloorInput(peerFloor.call(), peerFloor.join(), peerFloor.generation(), FloorAction.QUIET, 0));
            nextQuiet = System.nanoTime() + 500_000_000L;
        }
        UUID hostId = mc.player.getUUID();
        switch (phase) {
            case SETUP -> {
                if (setup == null) {
                    if (peer.joinedPlayer() == null) return;
                    UUID request = UUID.randomUUID();
                    group = UUID.nameUUIDFromBytes(("huhutalk:group:" + hostId + ":" + request)
                            .getBytes(StandardCharsets.UTF_8));
                    setup = server.submit(() -> {
                        try {
                            return prepare(server.getPlayerList().getPlayer(hostId), request, !SUMMARY_ONLY && !CREATE_GREETING_ONLY && !IDLE_ROSTER_ONLY && !WAIT_POLICY_ONLY && !HIGH_CADENCE_OVERLAP_ONLY && !HIGH_BUDGET_DISPLAY_ONLY);
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                }
                if (!setup.isDone()) return;
                scene = setup.join();
                if (HIGH_BUDGET_DISPLAY_ONLY) {
                    highBudgetDisplay = new GroupDialogueHighBudgetDisplayScenario(server, hostId, group);
                    enter(Phase.HIGH_BUDGET_DISPLAY);
                    return;
                }
                if (MEDIA_TEMPO_ONLY) {
                    VoiceCallSmokeBackend.installFakeCredentials();
                    ownerVideoCredentialsInstalled = true;
                    tempo.initialize(server, server.getPlayerList().getPlayer(hostId), peer.joinedPlayer());
                    enter(Phase.MEDIA_TEMPO);
                    return;
                }
                if (PICNIC_ONLY) {
                    require(PICNIC_OUTLET, "Independent picnic requires the picnic outlet flag");
                    enter(Phase.PICNIC);
                    return;
                }
                if (SUMMARY_ONLY) {
                    startPaidSummary(server, hostId);
                    return;
                }
                if (CREATE_GREETING_ONLY) {
                    if (createGreetingSetup == null) {
                        createGreeting = new GroupDialogueCreateGreetingScenario(scene.host(), scene.peer());
                        createGreetingServer = server;
                        createGreetingAfter = System.nanoTime() + 150_000_000L;
                        createGreetingSetupTick = server.getTickCount();
                        createGreetingSetup = server.submit(() -> createGreeting.prepare(server));
                    }
                    if (!createGreetingSetup.isDone() || System.nanoTime() < createGreetingAfter
                            || server.getTickCount() == createGreetingSetupTick) return;
                    createGreetingSetup.join();
                    createGreeting.start(server);
                    enter(Phase.CREATE_GREETING);
                    return;
                }
                if (WAIT_POLICY_ONLY) {
                    if (firstWaitCreateAfter == 0) {
                        firstWaitCreateAfter = System.nanoTime() + 150_000_000L;
                        setupCompletedTick = server.getTickCount();
                        return;
                    }
                    if (System.nanoTime() < firstWaitCreateAfter || server.getTickCount() == setupCompletedTick) return;
                    peer.getConnection().channel().pipeline().addBefore("diamond_owner_play", PROBE + "-wait-feedback",
                            new io.netty.channel.ChannelInboundHandlerAdapter() {
                                @Override
                                public void channelRead(io.netty.channel.ChannelHandlerContext context, Object message) {
                                    peerMedia.observeHighFeedback(message);
                                    context.fireChannelRead(message);
                                }
                            });
                    startWaitPolicy(server, GroupDialogueWaitPolicyScenario.SAME);
                    enter(Phase.WAIT_POLICY);
                    return;
                }
                if (IDLE_ROSTER_ONLY) {
                    idleRoster = new GroupDialogueIdleRosterScopeScenario(scene.host(), scene.peer());
                    enter(Phase.IDLE_ROSTER);
                    return;
                }
                if (HIGH_CADENCE_OVERLAP_ONLY) {
                    highCadenceOverlap = new GroupDialogueHighCadenceOverlapScenario(scene.host(), scene.peer());
                    enter(Phase.HIGH_CADENCE_OVERLAP);
                    return;
                }
                if (accounting != null) {
                    GroupVideoClient.open(group);
                    enter(Phase.CALL);
                    return;
                }
                publicMentions = scene.publicMentions();
                publicMentions.submit(true);
                enter(Phase.FIVE_THREE);
            }
            case HIGH_BUDGET_DISPLAY -> {
                if (!highBudgetDisplay.tick(mc)) return;
                require(httpRequests.get() == 0, "Budget display unexpectedly called the model fixture");
                checks.put(GroupDialogueHighBudgetDisplayScenario.CHECK, Map.of("status", "passed",
                        "evidence", GroupDialogueHighBudgetDisplayScenario.artifacts()));
                finish(mc, null);
            }
            case CREATE_GREETING -> {
                if (!createGreeting.tick(server, hostMedia, peerMedia, httpRequests.get())) return;
                pass(GroupDialogueCreateGreetingScenario.CHECK);
                finish(mc, null);
            }
            case WAIT_POLICY -> {
                if (waitPolicySetup != null) {
                    if (!waitPolicySetup.isDone()) return;
                    waitPolicySetup.join();
                    waitPolicySetup = null;
                    waitPolicy.open(peer, hostMedia, peerMedia, httpRequests.get());
                    return;
                }
                if (!waitPolicy.tick(server, peer, hostMedia, peerMedia, httpRequests.get())) return;
                if (GroupDialogueWaitPolicyScenario.LATE.equals(waitPolicy.check)) {
                    pass(GroupDialogueWaitPolicyScenario.LATE_WORLD);
                }
                if (GroupDialogueWaitPolicyScenario.WORLD_FAILURE.equals(waitPolicy.check)) {
                    pass(GroupDialogueWaitPolicyScenario.WORLD);
                } else if (!GroupDialogueWaitPolicyScenario.WORLD.equals(waitPolicy.check)) {
                    pass(waitPolicy.check);
                }
                switch (waitPolicy.check) {
                    case GroupDialogueWaitPolicyScenario.SAME -> startWaitPolicy(server, GroupDialogueWaitPolicyScenario.NEXT);
                    case GroupDialogueWaitPolicyScenario.NEXT -> startWaitPolicy(server, GroupDialogueWaitPolicyScenario.LATE);
                    case GroupDialogueWaitPolicyScenario.LATE -> startWaitPolicy(server, GroupDialogueWaitPolicyScenario.FORMAT);
                    case GroupDialogueWaitPolicyScenario.FORMAT -> startWaitPolicy(server, GroupDialogueWaitPolicyScenario.WORLD);
                    case GroupDialogueWaitPolicyScenario.WORLD -> startWaitPolicy(server, GroupDialogueWaitPolicyScenario.WORLD_FAILURE);
                    default -> finish(mc, null);
                }
            }
            case HIGH_CADENCE_OVERLAP -> {
                if (!highCadenceOverlap.tick(server, peer, hostMedia, peerMedia)) return;
                pass(GroupDialogueHighCadenceOverlapScenario.CHECK);
                finish(mc, null);
            }
            case IDLE_ROSTER -> {
                if (!idleRoster.tick(server, hostMedia, peerMedia)) return;
                pass(GroupDialogueIdleRosterScopeScenario.CHECK);
                finish(mc, null);
            }
            case FIVE_THREE -> {
                if (!publicMentions.tick(server, hostMedia)) return;
                publicMentions.submit(false);
                enter(Phase.OMIT_NEXT);
            }
            case OMIT_NEXT -> {
                if (!publicMentions.tick(server, hostMedia)) return;
                checks.put(GroupDialogueFiveThreeScenario.CHECK, Map.of("status", "passed",
                        "evidence", List.of(GroupDialogueFiveThreeScenario.EVIDENCE)));
                idleOpening = new GroupDialogueIdleOpeningScenario(hostId);
                idleSetup = server.submit(() -> idleOpening.start(server));
                enter(Phase.IDLE_OPENING);
            }
            case IDLE_OPENING -> {
                if (!idleSetup.isDone()) return;
                idleSetup.join();
                if (!idleOpening.tick(server)) return;
                pass(GroupDialogueIdleOpeningScenario.CHECK);
                idleText = new GroupDialogueIdleTextCycleScenario(hostId);
                idleTextSetup = server.submit(() -> idleText.start(server));
                enter(Phase.IDLE_TEXT);
            }
            case IDLE_TEXT -> {
                if (!idleTextSetup.isDone()) return;
                idleTextSetup.join();
                if (!idleText.tick(server)) return;
                pass(GroupDialogueIdleTextCycleScenario.CHECK);
                greeting = new GroupDialogueGreetingScenario(hostId, group);
                greetingSetup = server.submit(() -> {
                    greeting.start(server);
                    greetingServer = server;
                });
                enter(Phase.GREETING_SETUP);
            }
            case GREETING_SETUP -> {
                if (!greetingSetup.isDone()) return;
                greetingSetup.join();
                greeting.submit();
                enter(Phase.GREETING);
            }
            case GREETING -> {
                if (!greeting.tick(server, hostMedia)) return;
                pass(GroupDialogueGreetingScenario.CHECK);
                highProfile = new GroupDialogueHighProfileScenario(hostId, scene.peer());
                highSetup = server.submit(() -> highProfile.start(server, peer.joinedPlayer()));
                enter(Phase.HIGH_SETUP);
            }
            case HIGH_SETUP -> {
                if (!highSetup.isDone()) return;
                highSetup.join();
                highProfile.submit();
                enter(Phase.HIGH_PROFILE);
            }
            case HIGH_PROFILE -> {
                if (!highProfile.tick(server)) return;
                pass(GroupDialogueHighProfileScenario.CHECK);
                privateOutlet = new GroupDialoguePrivateOutletScenario(hostId, scene.peer(), peerMedia, hostMedia);
                privateSetup = server.submit(() -> privateOutlet.start(server, peer.joinedPlayer()));
                enter(Phase.PRIVATE_SETUP);
            }
            case PRIVATE_SETUP -> {
                if (!privateSetup.isDone()) return;
                privateSetup.join();
                privateOutlet.submit();
                enter(Phase.PRIVATE_OUTLET);
            }
            case PRIVATE_OUTLET -> {
                if (!privateOutlet.tick(server)) return;
                pass(GroupDialoguePrivateOutletScenario.CHECK);
                GroupVideoClient.open(group);
                enter(Phase.CALL);
            }
            case OWNER_VIDEO_SETUP -> {
                if (!ownerVideoTask.isDone()) return;
                ownerVideoTask.join();
                if (!PhoneOverlay.isPhoneEntered()) PhoneOverlay.toggle();
                if (!PhoneOverlay.isPhoneEntered()) return;
                ownerVideo.submit(peer);
                ownerVideoTask = null;
                enter(Phase.OWNER_VIDEO);
            }
            case OWNER_VIDEO -> {
                if (!ownerVideo.tick(hostMedia, peerMedia)) return;
                if (ownerVideoTask == null) {
                    ownerVideoTask = server.submit(ownerVideo::restore);
                    return;
                }
                if (!ownerVideoTask.isDone()) return;
                ownerVideoTask.join();
                if (acceptedVideo == null) {
                    acceptedVideo = ownerVideo;
                    startOwnerVideo(server, hostId, true);
                    return;
                }
                pass(GroupDialogueVideoOutletScenario.CHECK);
                waitQuote = new GroupDialogueWaitQuoteScenario(hostId, scene.peer());
                waitQuoteSetup = server.submit(() -> {
                    try {
                        waitQuote.start(server, peer.joinedPlayer());
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
                enter(Phase.WAIT_QUOTE_SETUP);
            }
            case WAIT_QUOTE_SETUP -> {
                if (!waitQuoteSetup.isDone()) return;
                waitQuoteSetup.join();
                waitQuote.submit();
                enter(Phase.WAIT_QUOTE);
            }
            case WAIT_QUOTE -> {
                if (!waitQuote.tick(server, peer, hostMedia, peerMedia)) return;
                pass(GroupDialogueWaitQuoteScenario.CHECK);
                highContext = new GroupDialogueHighContextScenario(hostId, scene.peer());
                highContextSetup = server.submit(() -> {
                    highContext.start(server.getPlayerList().getPlayer(hostId), peer.joinedPlayer());
                    return null;
                });
                enter(Phase.HIGH_CONTEXT_SETUP);
            }
            case HIGH_CONTEXT_SETUP -> {
                if (!highContextSetup.isDone()) return;
                highContextSetup.join();
                highContext.submit(peer, false);
                enter(Phase.HIGH_CONTEXT);
            }
            case HIGH_CONTEXT -> {
                if (!highContext.tick(server, peer, hostMedia, peerMedia)) return;
                pass(GroupDialogueHighContextScenario.CHECK);
                startSpace(server);
            }
            case SPACE_SETUP -> {
                if (!spaceSetup.isDone()) return;
                spaceSetup.join();
                spaceOwner.submit(peer);
                enter(Phase.SPACE);
            }
            case SPACE -> {
                if (!spaceOwner.tick(peer, hostMedia, peerMedia, mc.level.dimension().location())) return;
                if (++spaceFixture < 3) {
                    startSpace(server);
                } else {
                    pass(GroupDialogueSpaceOwnerScenario.CHECK);
                    highIdle = new GroupDialogueHighIdleScenario(hostId);
                    highIdleSetup = server.submit(() -> highIdle.start(server));
                    enter(Phase.HIGH_IDLE);
                }
            }
            case HIGH_IDLE -> {
                if (!highIdleSetup.isDone()) return;
                highIdleSetup.join();
                if (!highIdle.tick(server, hostMedia)) return;
                pass(GroupDialogueHighIdleScenario.CHECK);
                ordinaryScope = new GroupDialogueOrdinaryScopeScenario(hostId, scene.peer());
                enter(Phase.ORDINARY_SCOPE);
            }
            case ORDINARY_SCOPE -> {
                if (!ordinaryScope.tick(server, peer, hostMedia, peerMedia)) return;
                pass(GroupDialogueOrdinaryScopeScenario.CHECK);
                startPaidSummary(server, hostId);
            }
            case PAID_SUMMARY -> {
                if (paidSummaryIdleSetup != null) {
                    if (!paidSummaryIdleSetup.isDone()) return;
                    paidSummaryIdleSetup.join();
                    if (!paidSummary.idleDelivered(hostMedia, peerMedia)) return;
                    if (paidSummaryIdleVerification == null) {
                        paidSummaryIdleVerification = server.submit(() -> {
                            try {
                                paidSummary.verifyIdle(server.getPlayerList().getPlayer(hostId));
                                return null;
                            } catch (IOException failure) {
                                throw new UncheckedIOException(failure);
                            }
                        });
                    }
                    if (!paidSummaryIdleVerification.isDone()) return;
                    paidSummaryIdleVerification.join();
                    checks.put(GroupDialoguePaidSummaryScenario.IDLE_CHECK, Map.of("status", "passed",
                            "evidence", List.of(GroupDialoguePaidSummaryScenario.IDLE_CHECK + ".json")));
                    finish(mc, null);
                    return;
                }
                if (!paidSummarySetup.isDone()) return;
                paidSummarySetup.join();
                if (SUMMARY_ONLY) {
                    if (!historyPhone.tick(paidSummary.groupSnapshot())) return;
                    if (paidSummaryPreferences == null) {
                        var accepted = historyPhone.accepted();
                        paidSummaryPreferences = server.submit(() -> {
                            paidSummary.verifyPreferences(server.getPlayerList().getPlayer(hostId), accepted);
                            return null;
                        });
                    }
                    if (!paidSummaryPreferences.isDone()) return;
                    paidSummaryPreferences.join();
                }
                if (!paidSummarySent) {
                    paidSummary.submit(peer);
                    paidSummarySent = true;
                }
                if (!paidSummary.delivered(hostMedia, peerMedia)) return;
                if (paidSummaryReopen == null) {
                    paidSummaryReopen = server.submit(() -> {
                        try {
                            paidSummary.verifyAndReopen(server.getPlayerList().getPlayer(hostId), paymentFixture);
                            return null;
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                }
                if (!paidSummaryReopen.isDone()) return;
                paidSummaryReopen.join();
                if (paidSummaryReopenedAt == 0) paidSummaryReopenedAt = System.nanoTime();
                if (System.nanoTime() - paidSummaryReopenedAt < 5_000_000_000L) return;
                checks.put(GroupDialoguePaidSummaryScenario.CHECK,
                        Map.of("status", "passed", "evidence", List.of("paid-summary.json")));
                if (SUMMARY_ONLY) {
                    checks.put(GroupDialogueHistoryPhone.CHECK,
                            Map.of("status", "passed", "evidence", List.of("paid-summary.json",
                                    GroupDialogueHistoryPhone.DEFAULTS, GroupDialogueHistoryPhone.CONTROLS,
                                    GroupDialogueHistoryPhone.CAPACITY)));
                    paidSummaryIdleSetup = server.submit(() -> {
                        try {
                            paidSummary.startIdle(server.getPlayerList().getPlayer(hostId));
                            return null;
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                } else if (Boolean.getBoolean("huhutalk.acceptancePicnicOutlet")) enter(Phase.PICNIC);
                else finish(mc, null);
            }
            case MEDIA_TEMPO -> {
                int result = tempo.tick(server, server.getPlayerList().getPlayer(hostId), peer, hostMedia, peerMedia);
                if (result == 2) {
                    enter(Phase.MEDIA_TEMPO_REOPEN);
                    peer.close();
                    peer = null;
                    removeProbeHandlers();
                    mc.level.disconnect();
                    mc.disconnect(new net.minecraft.client.gui.screens.GenericMessageScreen(
                            net.minecraft.network.chat.Component.translatable("menu.savingLevel")));
                    mc.setScreen(new net.minecraft.client.gui.screens.TitleScreen());
                } else if (result == 3) {
                    pass(GroupDialogueMediaTempoScenario.CHECK);
                    finish(mc, null);
                }
            }
            case MEDIA_TEMPO_ATTACH -> {
                var player = peer.joinedPlayer();
                if (player == null) return;
                if (tempoReopened == null) {
                    tempoReopened = server.submit(() -> {
                        try {
                            paymentFixture = new GroupPayerSmokePayments(tempoPaymentStorage, player, endpoint);
                            GroupPayerSmokeAccess.install(server, paymentFixture);
                            require(GroupChatScheduler.payments(server).hasPersonalDialoguePath(player, player.getUUID()),
                                    "Original runtime payer was not reopened");
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                    return;
                }
                if (!tempoReopened.isDone()) return;
                tempoReopened.join();
                enter(Phase.MEDIA_TEMPO);
            }
            case PICNIC -> {
                if (!picnic.tick(server.getPlayerList().getPlayer(hostId), peer.joinedPlayer(), peer, hostMedia, peerMedia)) return;
                pass(GroupDialoguePicnicOutletScenario.CHECK);
                if (GroupDialoguePicnicOutletScenario.PAID_RECALL) pass(GroupDialoguePicnicOutletScenario.RECALL_CHECK);
                checks.put(GroupDialoguePicnicOwnerPhone.CHECK, Map.of("status", "passed", "evidence", List.of(
                        "payer-requests.json", "group-picnic-owner-waiting.png", "group-picnic-owner-active.png")));
                finish(mc, null);
            }
            case CALL -> {
                var state = GroupVideoClient.state(group);
                var invitation = peerMedia.snapshot();
                if (state == null || state.status() != Status.JOINED || invitation == null
                        || invitation.status() != Status.INVITED
                        || (accounting != null && !state.call().equals(invitation.call()))) return;
                if (!GroupVideoClient.isMuted()) GroupVideoClient.toggleMute();
                if (GroupVideoClient.isPlaybackMuted()) GroupVideoClient.togglePlaybackMute();
                peer.sendPayload(new Request(Action.JOIN, group, state.call(), 0, null));
                GroupVideoClient.manageMaid(group, scene.first().id(), true);
                peer.sendPayload(new Request(Action.JOIN_MAID, group, state.call(), 0, scene.second().id()));
                enter(Phase.READY);
            }
            case READY -> {
                var state = GroupVideoClient.state(group);
                var floor = peerMedia.floorState();
                if (state == null || state.members().size() != 4 || floor == null
                        || (accounting != null && !state.call().equals(floor.call()))) return;
                if (accounting != null) {
                    var joined = peerMedia.snapshot();
                    if (state.status() != Status.JOINED || joined == null || joined.status() != Status.JOINED
                            || !state.call().equals(joined.call())) return;
                    if (!accounting.arm(state.call(), scene.host(), scene.peer(),
                            scene.first().id(), scene.second().id(), hostMedia, peerMedia)) return;
                }
                peer.sendPayload(new JoinedTranscriptV2(floor.call(), floor.join(), floor.generation(), 1, VIDEO, 0));
                enter(Phase.VIDEO);
            }
            case VIDEO -> {
                if (accounting != null) {
                    if (accounting.tick(group, hostMedia, peerMedia, receipts, NightGroupVideoMediaProbe.hash(audio))) {
                        if (GroupVideoClient.callId() != null) GroupVideoClient.action(group, Action.HANGUP);
                        enter(Phase.END_CALL);
                    }
                    return;
                }
                var speech = hostMedia.speechEvents().stream().filter(item -> item.audioHash() != null).findFirst();
                if (speech.isEmpty()) return;
                var clip = speech.get();
                boolean acknowledged = hostMedia.floorEvents().stream().anyMatch(row ->
                        row.payload() instanceof FloorInput ack && ack.action() == FloorAction.PLAYED
                                && ack.call().equals(clip.call()) && ack.join().equals(clip.join())
                                && ack.generation() == clip.generation() && ack.value() == clip.turn());
                if (!acknowledged || GroupVideoClient.visibleLines(group).stream().noneMatch(line -> SPOKEN.equals(line.text()))) return;
                require(NightGroupVideoMediaProbe.hash(audio).equals(clip.audioHash()), "Client received different audio");
                played = clip;
                pass("video-reply-playback");
                GroupVideoClient.action(group, Action.HANGUP);
                enter(Phase.END_CALL);
            }
            case END_CALL -> {
                if (GroupVideoClient.callId() != null) return;
                if (accounting != null) {
                    if (!accounting.readyToAdvance()) return;
                    if (accounting.advance()) finish(mc, null);
                    else {
                        GroupVideoClient.open(group);
                        enter(Phase.CALL);
                    }
                    return;
                }
                net.neoforged.neoforge.network.PacketDistributor.sendToServer(mention(scene.first(), 0).payload());
                mentionEvidence.put("hostSubmitted", true);
                enter(Phase.MENTIONS);
            }
            case MENTIONS -> {
                if (sample == null && !mentionsDelivered(server)) return;
                if (sample == null) {
                    sample = server.submit(() -> {
                        try {
                            return GroupChatScheduler.payments(server).ledger();
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                }
                if (!sample.isDone()) return;
                ledger = sample.join().stream().filter(entry -> group.equals(entry.group())).toList();
                verifyLedger();
                textSource = new GroupDialogueTextSourceScenario(hostId, peer);
                enter(Phase.TEXT_SOURCE);
            }
            case TEXT_SOURCE -> {
                if (!textSource.tick(server, hostMedia, peerMedia, httpRequests.get(), marker -> textSourceReceipts.contains(
                        new Receipt("reply", "host", marker, GroupDialogueTextSourceScenario.NAME, 200)))) return;
                pass(GroupDialogueTextSourceScenario.CHECK);
                enter(Phase.RETRIEVAL);
            }
            case RETRIEVAL -> {
                if (retrievalSetup == null) {
                    retrievalSetup = server.submit(() -> {
                        try {
                            return GroupDialogueHistoryRetrievalScenario.prepare(
                                    server.getPlayerList().getPlayer(hostId), peer.joinedPlayer(),
                                    historyRetrieval.group() != null);
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                }
                if (!retrievalSetup.isDone()) return;
                historyRetrieval.submit(retrievalSetup.join(), peerMedia);
                if (!historyRetrieval.tick(server, hostMedia, peerMedia)) return;
                if (!retrievalSetup.join().enabled()) {
                    retrievalSetup = null;
                    return;
                }
                pass(GroupDialogueHistoryRetrievalScenario.CHECK);
                verifyVideoSupplierRoute();
                ownerVideoCredentialsInstalled = true;
                VoiceCallSmokeBackend.installFakeCredentials();
                startOwnerVideo(server, hostId, false);
            }
            default -> throw new IllegalStateException("Unexpected fixture phase");
        }
    }

    private void startSpace(MinecraftServer server) {
        spaceSetup = server.submit(() -> spaceOwner.start(server.getPlayerList().getPlayer(scene.host()),
                peer.joinedPlayer(), spaceFixture));
        enter(Phase.SPACE_SETUP);
    }

    private void startOwnerVideo(MinecraftServer server, UUID owner, boolean revoke) {
        ownerVideo = new GroupDialogueVideoOutletScenario(owner, scene.peer(), revoke);
        ownerVideoTask = server.submit(() -> ownerVideo.start(server.getPlayerList().getPlayer(owner)));
        enter(Phase.OWNER_VIDEO_SETUP);
    }

    private static void verifyVideoSupplierRoute() {
        var prompt = new JsonObject();
        prompt.addProperty("character", GroupDialogueVideoOutletScenario.NAME);
        require(!NAMES.contains(GroupDialogueVideoOutletScenario.NAME)
                && !GroupDialogueTextSourceScenario.NAME.equals(GroupDialogueVideoOutletScenario.NAME)
                && !GroupDialogueHistoryRetrievalScenario.handles(prompt)
                && !GroupDialogueGreetingScenario.handles(prompt)
                && !GroupDialoguePrivateOutletScenario.handles(prompt)
                && !GroupDialogueHighProfileScenario.handles(prompt)
                && !GroupDialogueHighIdleScenario.handles(prompt)
                && !GroupDialogueIdleTextCycleScenario.handles(prompt)
                && !GroupDialogueIdleOpeningScenario.handles(prompt)
                && !GroupDialogueFiveThreeScenario.handles(prompt), "Video outlet character overlaps a supplier route");
    }

    private void startWaitPolicy(MinecraftServer server, String check) {
        waitPolicy = new GroupDialogueWaitPolicyScenario(scene.host(), scene.peer(), scene.first(), check);
        waitPolicies.add(waitPolicy);
        waitPolicySetup = waitPolicy.start(server);
    }

    private void startPaidSummary(MinecraftServer server, UUID hostId) {
        paidSummarySetup = server.submit(() -> {
            try {
                paidSummary.start(server.getPlayerList().getPlayer(hostId), peer.joinedPlayer());
                return null;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
        enter(Phase.PAID_SUMMARY);
    }

    private Scene prepare(ServerPlayer owner, UUID request, boolean prepareMentions) throws IOException {
        var server = owner.server;
        var other = peer.joinedPlayer();
        require(other != null && !other.getUUID().equals(owner.getUUID()), "Two distinct players required");
        server.setDifficulty(Difficulty.PEACEFUL, true);
        var pos = owner.blockPosition();
        NightGroupVideoAcceptanceDriver.place(owner, owner, Vec3.atBottomCenterOf(pos));
        NightGroupVideoAcceptanceDriver.place(other, owner, Vec3.atBottomCenterOf(pos.east(2)));
        var first = NightGroupVideoAcceptanceDriver.spawnMaid(owner, pos.north(2), NAMES.getFirst());
        var second = NightGroupVideoAcceptanceDriver.spawnMaid(other, pos.north(2).east(2), NAMES.getLast());
        Actor a = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(first)));
        Actor b = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(second)));
        VoiceSettingsService.setMaidVoice(owner, a.id().toString(), VoiceIds.DEFAULT_VOICE);
        VoiceSettingsService.setMaidVoice(other, b.id().toString(), VoiceIds.DEFAULT_VOICE);
        var storage = server.getWorldPath(LevelResource.ROOT).resolve("payer-fixture-" + request);
        if (MEDIA_TEMPO_ONLY) tempoPaymentStorage = storage;
        paymentFixture = new GroupPayerSmokePayments(storage, other, endpoint);
        GroupPayerSmokeAccess.install(server, paymentFixture);
        if (accounting != null) accounting.install(paymentFixture, owner, other);
        var payments = GroupChatScheduler.payments(server);
        require(GroupChatScheduler.paymentConnection(owner) && !GroupChatScheduler.paymentConnection(other),
                "Unexpected production management transport decision");
        GroupPayerSmokePayments.seed(payments, owner, "host");
        try {
            payments.status(other, Slot.LLM);
            throw new IllegalArgumentException("Simulated connection was allowed to manage credentials");
        } catch (IllegalStateException expected) {
            require("Authentication required".equals(expected.getMessage()), "Unexpected credential rejection");
        }
        if (SUMMARY_ONLY) return new Scene(owner.getUUID(), other.getUUID(), a, b, null);
        GroupChatService.handle(owner, new GroupChatPayloads.Request(request, GroupChatPayloads.Action.CREATE,
                null, 0, "Payer fixture", List.of(Actor.player(other.getUUID()), a)));
        GroupChatService.handle(other, new GroupChatPayloads.Request(UUID.randomUUID(),
                GroupChatPayloads.Action.ADD_MAIDS, group, 0, "", List.of(b)));
        payments.enableSponsor(owner, group, 20);
        return new Scene(owner.getUUID(), other.getUUID(), a, b, prepareMentions && accounting == null
                ? GroupDialogueFiveThreeScenario.prepare(owner, other) : null);
    }

    private GroupChatPayloads.Request mention(Actor maid, int number) {
        String text = "@" + NAMES.get(number) + " Fixture mention " + number + "?";
        return new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.SEND_MENTIONS,
                group, 0, text, List.of(), null, null, List.of(new Mention(maid, 0)));
    }

    private boolean mentionsDelivered(MinecraftServer server) {
        var broadcast = hostMedia.groupMessages().stream()
                .filter(message -> isMentionAnswer(message, scene.first(), 0)
                        || isMentionAnswer(message, scene.second(), 1)).toList();
        mentionEvidence.put("broadcastSequences", broadcast.stream().map(Message::sequence).distinct().toList());
        if (mentionHistory == null) {
            mentionHistory = server.submit(() -> {
                try {
                    var owner = server.getPlayerList().getPlayer(scene.host());
                    return GroupChatService.timeline(owner, group, Direction.LATEST, 0, null).window().rows();
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
        }
        if (!mentionHistory.isDone()) return false;
        var history = mentionHistory.join();
        mentionHistory = null;
        var hostInputs = mentionInputSequences(history, scene.host(), 0);
        var peerInputs = mentionInputSequences(history, scene.peer(), 1);
        var hostAnswers = history.stream().filter(row -> isMentionAnswer(row, scene.first(), 0)).toList();
        var peerAnswers = history.stream().filter(row -> isMentionAnswer(row, scene.second(), 1)).toList();
        mentionEvidence.put("hostInputSequences", hostInputs);
        mentionEvidence.put("peerInputSequences", peerInputs);
        mentionEvidence.put("hostSavedReplySequences", hostAnswers.stream().map(Message::sequence).toList());
        mentionEvidence.put("peerSavedReplySequences", peerAnswers.stream().map(Message::sequence).toList());
        if (peerGateSequence == null) {
            if (hostInputs.isEmpty() || hostAnswers.stream().noneMatch(row -> broadcast.stream()
                    .anyMatch(post -> post.sequence() == row.sequence() && isMentionAnswer(post, scene.first(), 0)))
                    || !receipts.contains(new Receipt("reply", "host", "Fixture mention 0", NAMES.getFirst(), 200))) {
                return false;
            }
            peerGateSequence = history.getLast().sequence();
            mentionEvidence.put("peerGateSequence", peerGateSequence);
            peer.sendPayload(new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.SEND,
                    group, 0, NAMES.get(1) + "，Fixture mention 1?", List.of()).payload());
            mentionEvidence.put("peerSubmitted", true);
            return false;
        }
        return peerInputs.stream().anyMatch(sequence -> sequence > peerGateSequence)
                && peerAnswers.stream().anyMatch(row -> row.sequence() > peerGateSequence
                        && broadcast.stream().anyMatch(post -> post.sequence() == row.sequence()
                                && isMentionAnswer(post, scene.second(), 1)));
    }

    private static List<Long> mentionInputSequences(List<Message> history, UUID player, int number) {
        return history.stream().filter(row -> row.sender().equals(Actor.player(player))
                && row.text().contains("Fixture mention " + number + "?")).map(Message::sequence).toList();
    }

    private static boolean isMentionAnswer(Message message, Actor maid, int number) {
        return message.sender().equals(maid) && message.text().equals("Fixture answer " + number + ".");
    }

    private void acknowledgePeer() {
        var events = peerMedia.speechEvents();
        for (var item : events.subList(peerSpeechOffset, events.size())) {
            if (item.audioHash() != null && item.join() != null) {
                peer.sendPayload(new FloorInput(item.call(), item.join(), item.generation(), FloorAction.FAILED, item.turn()));
            }
        }
        peerSpeechOffset = events.size();
    }

    private void verifyLedger() {
        var sent = ledger.stream().filter(entry -> entry.submittedAt() != null).toList();
        require(sent.size() == 5 && sent.stream().allMatch(entry -> entry.status() == GroupPaymentService.Status.SUCCEEDED),
                "Expected five successful paid submissions");
        verifyPersonal(sent, scene.host(), scene.first(), "host", 0);
        verifyPersonal(sent, scene.peer(), scene.second(), "peer", 1);
        pass("two-player-mentions");
        var sponsored = sent.stream().filter(entry -> entry.payerType() == PayerType.SPONSOR).toList();
        require(sponsored.size() == 3 && sponsored.stream().allMatch(entry -> scene.host().equals(entry.payer())
                        && scene.peer().equals(entry.requester()) && played.call().equals(entry.call())
                        && entry.requestId().equals(sponsored.getFirst().requestId())
                        && (entry.stage() == Stage.JUDGMENT || played.maid().equals(entry.maid())))
                        && sponsored.stream().map(Entry::stage).distinct().count() == 3,
                "Sponsored call did not bind all stages to the host and the actual peer sender");
        String character = played.maid().equals(scene.first().id()) ? NAMES.getFirst() : NAMES.getLast();
        require(receipts.contains(new Receipt("judgment", "host", VIDEO, "", 200))
                        && receipts.contains(new Receipt("reply", "host", VIDEO, character, 200))
                        && receipts.contains(new Receipt("tts", "host", SPOKEN, "", 200))
                        && receipts.contains(new Receipt("audio", "fixture", NightGroupVideoMediaProbe.hash(audio), "", 200)),
                "Sponsored supplier receipts do not match playback");
        require(receipts.size() == 6, "Unexpected supplier request count");
        pass("sponsored-segment");
        pass("payer-ledger");
    }

    private void verifyPersonal(List<Entry> sent, UUID payer, Actor maid, String account, int number) {
        require(sent.stream().filter(entry -> entry.payerType() == PayerType.PERSONAL && payer.equals(entry.payer())
                && payer.equals(entry.requester()) && maid.id().equals(entry.maid()) && entry.call() == null
                && entry.stage() == Stage.REPLY).count() == 1
                && receipts.contains(new Receipt("reply", account, "Fixture mention " + number, NAMES.get(number), 200)),
                "Personal mention payer or maid mismatch for " + account);
    }

    private void startHttp() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = URI.create("http://127.0.0.1:" + http.getAddress().getPort());
        http.createContext("/llm", this::llm);
        http.createContext("/tts", this::tts);
        http.createContext("/audio", exchange -> {
            httpRequests.incrementAndGet();
            respond(exchange, new Receipt("audio", "fixture", NightGroupVideoMediaProbe.hash(audio), "", 200),
                    audio, "audio/mpeg");
        });
        http.start();
    }

    private void llm(HttpExchange exchange) throws IOException {
        httpRequests.incrementAndGet();
        long receivedNanos = System.nanoTime();
        String account = account(exchange, "llm");
        var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        var messages = body.getAsJsonObject().getAsJsonArray("messages");
        var prompt = JsonParser.parseString(messages.get(1).getAsJsonObject().get("content").getAsString()).getAsJsonObject();
        if (CREATE_GREETING_ONLY) {
            var scenario = createGreeting;
            if (scenario == null) {
                writeResponse(exchange, 400, "Unexpected setup request".getBytes(StandardCharsets.UTF_8), "text/plain");
                return;
            }
            var result = scenario.reply(createGreetingServer, account,
                    messages.get(0).getAsJsonObject().get("content").getAsString(),
                    body.getAsJsonObject(), prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (WAIT_POLICY_ONLY) {
            for (var scenario : waitPolicies) {
                if (!scenario.handles(prompt)) continue;
                var result = scenario.reply(account, prompt, receivedNanos);
                scenario.awaitResponseRelease(result);
                writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
                scenario.responseWritten();
                return;
            }
            writeResponse(exchange, 400, "Unexpected WAIT policy request".getBytes(StandardCharsets.UTF_8), "text/plain");
            return;
        }
        if (GroupDialoguePaidSummaryScenario.handles(prompt)) {
            var result = paidSummary.replyForPhase(account, body.getAsJsonObject(), prompt,
                    messages.get(0).getAsJsonObject().get("content").getAsString());
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString(), result.inputTokens()),
                    "application/json");
            return;
        }
        if (MEDIA_TEMPO_ONLY && GroupDialogueMediaTempoScenario.handles(prompt)) {
            var answer = tempo.reply(account, prompt, messages.get(0).getAsJsonObject().get("content").getAsString());
            writeResponse(exchange, 200, modelResponse(answer.toString()), "application/json");
            return;
        }
        if (PICNIC_OUTLET && GroupDialoguePicnicOutletScenario.handles(prompt)) {
            var answer = picnic.reply(account, prompt, messages.get(0).getAsJsonObject().get("content").getAsString());
            writeResponse(exchange, 200, modelResponse(answer.toString()), "application/json");
            return;
        }
        if (GroupDialogueSpaceOwnerScenario.handles(prompt)) {
            var result = spaceOwner.reply(account, prompt, receivedNanos,
                    messages.get(0).getAsJsonObject().get("content").getAsString());
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (highCadenceOverlap != null && GroupDialogueHighCadenceOverlapScenario.handles(prompt)) {
            var result = highCadenceOverlap.reply(account, body.getAsJsonObject(), prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (highContext != null && GroupDialogueHighContextScenario.handles(prompt)) {
            var result = highContext.reply(account, prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (GroupDialogueHistoryRetrievalScenario.handles(prompt)) {
            var result = historyRetrieval.reply(account, body.getAsJsonObject(), prompt,
                    messages.get(0).getAsJsonObject().get("content").getAsString());
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (accounting != null) {
            respond(exchange, accounting.llm(exchange, account, prompt, VIDEO),
                    modelResponse(accounting.answer(prompt, VIDEO, SPOKEN)), "application/json");
            return;
        }
        if (GroupDialogueGreetingScenario.handles(prompt)) {
            var instruction = messages.get(0).getAsJsonObject().get("content").getAsString();
            var result = greeting.reply(greetingServer, account, instruction, prompt);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (GroupDialoguePrivateOutletScenario.handles(prompt)) {
            var result = privateOutlet.reply(account, prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (GroupDialogueWaitQuoteScenario.handles(prompt)) {
            var result = waitQuote.reply(account, prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (GroupDialogueHighProfileScenario.handles(prompt)) {
            var result = highProfile.reply(account, prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (IDLE_ROSTER_ONLY && GroupDialogueIdleRosterScopeScenario.handles(prompt)) {
            var result = idleRoster.reply(account, body.getAsJsonObject(), prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (GroupDialogueHighIdleScenario.handles(prompt)) {
            var result = highIdle.reply(account, body.getAsJsonObject(), prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (GroupDialogueIdleTextCycleScenario.handles(prompt)) {
            var result = idleText.reply(account, body.getAsJsonObject(), prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (GroupDialogueIdleOpeningScenario.handles(prompt)) {
            var result = idleOpening.reply(account, prompt);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (ordinaryScope != null && ordinaryScope.handles(prompt)) {
            var result = ordinaryScope.reply(account, prompt);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        if (GroupDialogueFiveThreeScenario.handles(prompt)) {
            var result = publicMentions.reply(account, prompt);
            var response = new JsonObject();
            response.addProperty("mode", "public");
            response.addProperty("text", result.text());
            if (result.nextActor() != null) response.addProperty("nextActor", result.nextActor().toString());
            writeResponse(exchange, result.status(), modelResponse(response.toString()), "application/json");
            return;
        }
        if (GroupDialogueVideoOutletScenario.handles(prompt)) {
            var result = ownerVideo.reply(account, prompt, receivedNanos);
            writeResponse(exchange, result.status(), modelResponse(result.answer().toString()), "application/json");
            return;
        }
        var markerMatch = TEXT_SOURCE_READY.matcher(prompt.toString());
        if (markerMatch.find() && prompt.has("character")) {
            String character = prompt.get("character").getAsString();
            int status = "host".equals(account) && GroupDialogueTextSourceScenario.NAME.equals(character) ? 200 : 400;
            writeResponse(exchange, status, modelResponse(JSON.toJson(Map.of("mode", "public",
                    "text", GroupDialogueTextSourceScenario.ANSWER))), "application/json");
            textSourceReceipts.add(new Receipt("reply", account, markerMatch.group(), character, status));
            return;
        }
        String answer;
        Receipt receipt;
        if (prompt.has("characters")) {
            var line = prompt.getAsJsonObject("lines").entrySet().stream()
                    .filter(row -> VIDEO.equals(row.getValue().getAsString())).findFirst();
            if (line.isEmpty() || !account.equals("host")) {
                respond(exchange, new Receipt("judgment", account, "", "", 400), new byte[0], "application/json");
                return;
            }
            answer = JSON.toJson(Map.of("kind", "followup", "candidate", 0, "quote", Long.parseLong(line.get().getKey())));
            receipt = new Receipt("judgment", account, VIDEO, "", 200);
        } else {
            String character = prompt.get("character").getAsString();
            if (prompt.has("request") && VIDEO.equals(prompt.get("request").getAsString()) && account.equals("host")) {
                answer = SPOKEN;
                receipt = new Receipt("reply", account, VIDEO, character, 200);
            } else {
                int number = NAMES.indexOf(character);
                String marker = "Fixture mention " + number;
                if (number < 0 || !account.equals(number == 0 ? "host" : "peer") || !prompt.toString().contains(marker)) {
                    respond(exchange, new Receipt("reply", account, "", "", 400), new byte[0], "application/json");
                    return;
                }
                answer = JSON.toJson(Map.of("mode", "public", "text", "Fixture answer " + number + "."));
                receipt = new Receipt("reply", account, marker, character, 200);
            }
        }
        respond(exchange, receipt, modelResponse(answer), "application/json");
    }

    private static byte[] modelResponse(String answer) {
        return modelResponse(answer, 3);
    }

    private static byte[] modelResponse(String answer, int inputTokens) {
        return JSON.toJson(Map.of("choices", List.of(Map.of("message", Map.of("content", answer))),
                "usage", Map.of("prompt_tokens", inputTokens, "completion_tokens", 2, "total_tokens", inputTokens + 2)))
                .getBytes(StandardCharsets.UTF_8);
    }

    private void tts(HttpExchange exchange) throws IOException {
        httpRequests.incrementAndGet();
        String account = account(exchange, "tts");
        var input = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("input");
        if (!SPOKEN.equals(input.get("text").getAsString()) || !account.equals("host")
                || !VoiceIds.DEFAULT_VOICE.equals(input.get("voice").getAsString())) {
            respond(exchange, new Receipt("tts", account, "", "", 400), new byte[0], "application/json");
            return;
        }
        json(exchange, new Receipt("tts", account, SPOKEN, "", 200),
                Map.of("output", Map.of("audio", Map.of("url", endpoint.resolve("/audio").toString()))));
    }

    private static String account(HttpExchange exchange, String service) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        for (String label : List.of("host", "peer")) {
            if (("Bearer " + GroupPayerSmokePayments.key(label, service)).equals(header)) return label;
        }
        return "rejected";
    }

    private void json(HttpExchange exchange, Receipt receipt, Object value) throws IOException {
        respond(exchange, receipt, JSON.toJson(value).getBytes(StandardCharsets.UTF_8), "application/json");
    }

    private void respond(HttpExchange exchange, Receipt receipt, byte[] content, String type) throws IOException {
        writeResponse(exchange, receipt.status(), content, type);
        receipts.add(receipt);
    }

    private static void writeResponse(HttpExchange exchange, int status, byte[] content, String type) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(status, content.length);
            exchange.getResponseBody().write(content);
        }
    }

    private void pass(String check) {
        checks.put(check, Map.of("status", "passed", "evidence", List.of("payer-requests.json")));
    }

    private void enter(Phase next) {
        phase = next;
        entered = System.nanoTime();
    }

    private void reopenTempo(Minecraft mc) throws IOException {
        require(!tempoOpenFailed, "The actual isolated world did not reopen");
        var root = tempo.root();
        var name = root.getFileName().toString();
        if (!tempoOpenRequested) {
            if (tempo.original().isRunning() || mc.level != null || mc.getConnection() != null) return;
            require(mc.getLevelSource().getLevelPath(name).toRealPath().equals(root), "Tempo reopen path mismatch");
            tempoOpenRequested = true;
            mc.createWorldOpenFlows().openWorld(name, () -> tempoOpenFailed = true);
            return;
        }
        var opened = mc.getSingleplayerServer();
        if (opened == null || mc.level == null || mc.player == null || mc.screen != null) return;
        require(opened != tempo.original() && !tempo.original().isRunning()
                && opened.getWorldPath(LevelResource.ROOT).toRealPath().equals(root), "Tempo did not cold reopen the same isolated world");
        hostMedia = new NightGroupVideoMediaProbe();
        peerMedia = new NightGroupVideoMediaProbe();
        pipeline = mc.getConnection().getConnection().channel().pipeline();
        pipeline.addBefore(HandlerNames.PACKET_HANDLER, PROBE, hostMedia);
        peer = new DiamondCoopLocalPlayer(opened, "FixturePayerPeer", peerMedia::receive);
        enter(Phase.MEDIA_TEMPO_ATTACH);
    }

    private void removeProbeHandlers() {
        var active = pipeline;
        pipeline = null;
        if (active == null) return;
        // Netty may concurrently dispose a closing pipeline. Check and remove under its monitor.
        synchronized (active) {
            for (String name : List.of(PROBE + "-ordinary", PROBE + "-picnic", PROBE)) {
                if (active.context(name) != null) active.remove(name);
            }
        }
    }

    private void finish(Minecraft mc, Throwable failure) {
        Phase stopped = phase;
        enter(Phase.DONE);
        if (ownerVideoCredentialsInstalled) {
            VoiceCallSmokeBackend.restoreFakeCredentials();
            ownerVideoCredentialsInstalled = false;
        }
        removeProbeHandlers();
        if (failure != null && ownerVideo != null && mc.getSingleplayerServer() != null) {
            mc.getSingleplayerServer().execute(ownerVideo::restore);
        }
        if (failure != null && highBudgetDisplay != null) {
            try {
                highBudgetDisplay.restore().join();
            } catch (RuntimeException restoreFailure) {
                failure.addSuppressed(restoreFailure);
            }
        }
        if (GroupVideoReplyAccountingScenario.enabled() && accounting == null) {
            HuhuTalk.LOGGER.error("Video accounting fixture could not validate its isolated paths", failure);
            mc.stop();
            return;
        }
        if (accounting != null) {
            try {
                accounting.cleanup();
            } catch (RuntimeException cleanupFailure) {
                if (failure == null) failure = cleanupFailure;
                else failure.addSuppressed(cleanupFailure);
            }
        }
        if (peer != null) peer.close();
        if (http != null) http.stop(0);
        try {
            var output = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
            Files.createDirectories(output);
            if (accounting != null) {
                accounting.write(output, failure);
                mc.stop();
                return;
            }
            var details = new LinkedHashMap<String, Object>();
            details.put("topology", "Integrated server, one real client, one simulated memory player");
            details.put("credentials", "Host via trusted management, peer preseeded; peer management denied");
            if (scene != null) details.put("scene", Map.of("host", scene.host(), "peer", scene.peer(),
                    "first", scene.first(), "second", scene.second()));
            if (HIGH_BUDGET_DISPLAY_ONLY) {
                String check = GroupDialogueHighBudgetDisplayScenario.CHECK;
                if (highBudgetDisplay != null) details.put(check, highBudgetDisplay.evidence());
                checks.putIfAbsent(check, Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
                writePayerReceipt(output, details, stopped, failure);
                mc.stop();
                return;
            }
            if (CREATE_GREETING_ONLY) {
                String check = GroupDialogueCreateGreetingScenario.CHECK;
                if (createGreeting != null) details.put(check, createGreeting.evidence());
                details.put("httpRequestCount", httpRequests.get());
                checks.putIfAbsent(check, Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
                writePayerReceipt(output, details, stopped, failure);
                mc.stop();
                return;
            }
            if (WAIT_POLICY_ONLY) {
                for (var scenario : waitPolicies) {
                    details.put(scenario.check, scenario.evidence());
                    if (GroupDialogueWaitPolicyScenario.LATE.equals(scenario.check)) {
                        details.put(GroupDialogueWaitPolicyScenario.LATE_WORLD, scenario.evidence());
                    }
                }
                for (String check : List.of(GroupDialogueWaitPolicyScenario.SAME, GroupDialogueWaitPolicyScenario.NEXT,
                        GroupDialogueWaitPolicyScenario.LATE, GroupDialogueWaitPolicyScenario.FORMAT,
                        GroupDialogueWaitPolicyScenario.WORLD, GroupDialogueWaitPolicyScenario.LATE_WORLD)) {
                    checks.putIfAbsent(check, Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
                }
                writePayerReceipt(output, details, stopped, failure);
                mc.stop();
                return;
            }
            if (HIGH_CADENCE_OVERLAP_ONLY) {
                String check = GroupDialogueHighCadenceOverlapScenario.CHECK;
                if (highCadenceOverlap != null) details.put(check, highCadenceOverlap.evidence());
                checks.putIfAbsent(check, Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
                Files.writeString(output.resolve("payer-requests.json"), JSON.toJson(details));
                Files.writeString(output.resolve("acceptance.json"), JSON.toJson(Map.of("schema", 1, "profile", PROFILE,
                        "model", System.getProperty("huhutalk.acceptanceModel", "qwen-plus"), "completed", failure == null,
                        "phase", stopped.name(), "checks", checks, "failure", failure == null ? "" : failure.toString())));
                mc.stop();
                return;
            }
            if (IDLE_ROSTER_ONLY) {
                if (idleRoster != null) details.put(GroupDialogueIdleRosterScopeScenario.CHECK, idleRoster.evidence());
                checks.putIfAbsent(GroupDialogueIdleRosterScopeScenario.CHECK,
                        Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
            }
            details.put("http", receipts);
            details.put("mentions", mentionEvidence);
            if (textSource != null) {
                details.put(GroupDialogueTextSourceScenario.CHECK, textSource.evidence());
                details.put("textSourceSupplier", textSourceReceipts);
            }
            details.put(GroupDialogueHistoryRetrievalScenario.CHECK, historyRetrieval.evidence());
            var summaryEvidence = paidSummary.evidence();
            if (SUMMARY_ONLY) {
                summaryEvidence.add("actualHistoryPhone", JSON.toJsonTree(historyPhone.evidence()));
                String idleEvidence = GroupDialoguePaidSummaryScenario.IDLE_CHECK + ".json";
                checks.putIfAbsent(GroupDialoguePaidSummaryScenario.IDLE_CHECK,
                        Map.of("status", "failed", "evidence", List.of(idleEvidence)));
                Files.writeString(output.resolve(idleEvidence), JSON.toJson(paidSummary.idleEvidence()));
                checks.putIfAbsent(GroupDialogueHistoryPhone.CHECK,
                        Map.of("status", "failed", "evidence", List.of("paid-summary.json")));
                checks.putIfAbsent(GroupDialoguePaidSummaryScenario.CHECK,
                        Map.of("status", "failed", "evidence", List.of("paid-summary.json")));
            }
            Files.writeString(output.resolve("paid-summary.json"), JSON.toJson(summaryEvidence));
            details.put("ledger", ledger);
            details.put("speech", played);
            details.put("floor", hostMedia.floorEvents());
            if (idleText != null) details.put(GroupDialogueIdleTextCycleScenario.CHECK, idleText.evidence());
            if (idleOpening != null) details.put(GroupDialogueIdleOpeningScenario.CHECK, idleOpening.evidence());
            if (greeting != null) details.put(GroupDialogueGreetingScenario.CHECK, greeting.evidence());
            if (ownerVideo != null) {
                details.put(GroupDialogueVideoOutletScenario.CHECK, acceptedVideo == null
                        ? List.of(ownerVideo.evidence()) : List.of(acceptedVideo.evidence(), ownerVideo.evidence()));
            }
            if (privateOutlet != null) details.put(GroupDialoguePrivateOutletScenario.CHECK, privateOutlet.evidence());
            if (waitQuote != null) details.put(GroupDialogueWaitQuoteScenario.CHECK, waitQuote.evidence());
            if (highIdle != null) details.put(GroupDialogueHighIdleScenario.CHECK, highIdle.evidence());
            if (highProfile != null) details.put(GroupDialogueHighProfileScenario.CHECK, highProfile.evidence());
            if (highContext != null) details.put(GroupDialogueHighContextScenario.CHECK, highContext.evidence());
            details.put(GroupDialogueSpaceOwnerScenario.CHECK, spaceOwner.evidence());
            if (Boolean.getBoolean("huhutalk.acceptancePicnicOutlet")) {
                details.put(GroupDialoguePicnicOutletScenario.CHECK, picnic.evidence());
                if (GroupDialoguePicnicOutletScenario.PAID_RECALL) checks.putIfAbsent(GroupDialoguePicnicOutletScenario.RECALL_CHECK,
                        Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
                checks.putIfAbsent(GroupDialoguePicnicOwnerPhone.CHECK,
                        Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
                checks.putIfAbsent(GroupDialoguePicnicOutletScenario.CHECK,
                        Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
            }
            if (ordinaryScope != null) details.put(GroupDialogueOrdinaryScopeScenario.CHECK, ordinaryScope.evidence());
            if (!IDLE_ROSTER_ONLY) checks.putIfAbsent(GroupDialogueOrdinaryScopeScenario.CHECK,
                    Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
            if (MEDIA_TEMPO_ONLY) {
                details.put(GroupDialogueMediaTempoScenario.CHECK, tempo.evidence());
                checks.putIfAbsent(GroupDialogueMediaTempoScenario.CHECK,
                        Map.of("status", "failed", "evidence", List.of("payer-requests.json")));
            }
            Files.writeString(output.resolve("payer-requests.json"), JSON.toJson(details));
            Files.writeString(output.resolve(GroupDialogueFiveThreeScenario.EVIDENCE),
                    JSON.toJson(publicMentions == null ? Map.of("phase", stopped.name()) : publicMentions.evidence()));
            for (String check : IDLE_ROSTER_ONLY ? List.<String>of() : REQUIRED) checks.putIfAbsent(check,
                    Map.of("status", "failed", "evidence", List.of(check.equals(GroupDialogueFiveThreeScenario.CHECK)
                            ? GroupDialogueFiveThreeScenario.EVIDENCE : "payer-requests.json")));
            Files.writeString(output.resolve("acceptance.json"), JSON.toJson(Map.of("schema", 1, "profile", PROFILE,
                    "model", System.getProperty("huhutalk.acceptanceModel", "qwen-plus"), "completed", failure == null,
                    "phase", stopped.name(), "checks", checks, "failure", failure == null ? "" : failure.toString())));
        } catch (IOException error) {
            HuhuTalk.LOGGER.error("Could not write group payer evidence", error);
        }
        mc.stop();
    }

    private void writePayerReceipt(Path output, Map<String, Object> details, Phase stopped, Throwable failure)
            throws IOException {
        details.put("httpRequests", httpRequests.get());
        Files.writeString(output.resolve("payer-requests.json"), JSON.toJson(details));
        Files.writeString(output.resolve("acceptance.json"), JSON.toJson(Map.of("schema", 1, "profile", PROFILE,
                "model", System.getProperty("huhutalk.acceptanceModel", "qwen-plus"), "completed", failure == null,
                "phase", stopped.name(), "checks", checks, "failure", failure == null ? "" : failure.toString())));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
