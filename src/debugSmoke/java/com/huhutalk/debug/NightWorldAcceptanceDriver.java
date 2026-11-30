package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.voice.MaidCallInvitation.Mode;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.WorldContact;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.social.WorldFactData;
import com.huhutalk.core.social.WorldFactData.KnownFact;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.network.S2CMaidOutingPacket;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimTween;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightWorldAcceptanceDriver {
    private static final String PROFILE = "night-world";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String OBSERVER = "huhutalk_night_world_acceptance";
    private static final String BODY = "Night-world fixture: the check-in reached your phone.";
    // ServerPlayer starts with 60 ticks of login immunity, decremented by ServerPlayer.tick().
    private static final int LOGIN_PROTECTION_TICKS = 60;
    private static final List<String> CHECKS = List.of("world-knowledge", "event-channel", "incoming-call");
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final ConcurrentLinkedQueue<Request> SETTINGS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<Receipt> RECEIPTS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<S2CMaidCallInvitationPacket> OFFERS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<C2SMaidCallAnswerPacket> ANSWERS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<S2CMaidOutingPacket> MESSAGES = new ConcurrentLinkedQueue<>();
    private static volatile Run run;
    private static volatile boolean done;
    private static boolean phoneLayerRendered;

    private NightWorldAcceptanceDriver() {}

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
        if (!server.isDedicatedServer() && world(server).equals(expectedWorld())
                && (run == null || !run.maidIds.contains(maid.getUUID()))) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onServer(ServerTickEvent.Pre event) {
        var server = event.getServer();
        if (!enabled() || done || server.isDedicatedServer() || !world(server).equals(expectedWorld())
                || server.getPlayerList().getPlayers().size() != 1) return;
        try {
            var owner = server.getPlayerList().getPlayers().getFirst();
            if (run == null) run = new Run(server, owner);
            run.tick(server, owner);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Night-world fixture failed", failure);
            finish(failure.toString());
        }
    }

    @SubscribeEvent
    public static void onEntityTick(EntityTickEvent.Post event) {
        var current = run;
        if (current != null && current.phase == Phase.SETUP && event.getEntity() == current.firstPlayer) {
            current.loginTicks++;
        }
    }

    @SubscribeEvent
    public static void onClient(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (done) {
            mc.stop();
            return;
        }
        if (run == null || run.clientFailure != null) return;
        try {
            run.clientTick(mc);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Night-world client fixture failed", failure);
            run.clientFailure = failure.toString();
            if (run.phase == Phase.REOPEN) finish(run.clientFailure);
        }
    }

    @SubscribeEvent
    public static void onHudRender(RenderGuiEvent.Post event) {
        if (run != null && run.phase == Phase.CALLS && PhoneOverlay.isFloatingScreen()) phoneLayerRendered = true;
    }

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Post event) {
        boolean rendered = phoneLayerRendered;
        phoneLayerRendered = false;
        var current = run;
        if (!rendered || done || current == null || current.clientFailure != null || current.phase != Phase.CALLS) return;
        var call = current.call;
        var mc = Minecraft.getInstance();
        if (call == null || mc.player == null || !PhoneOverlay.isOperatingPhone() || mc.options.hideGui) return;
        try {
            current.renderedCall(mc, call);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Night-world rendered call capture failed", failure);
            current.clientFailure = failure.toString();
        }
    }

    private static void observe(Minecraft mc) {
        var current = run;
        var pipeline = mc.getConnection().getConnection().channel().pipeline();
        if (pipeline.get(OBSERVER) != null) return;
        pipeline.addBefore("packet_handler", OBSERVER, new ChannelDuplexHandler() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object data) throws Exception {
                if (data instanceof ClientboundCustomPayloadPacket packet) {
                    switch (packet.payload()) {
                        case Receipt receipt -> RECEIPTS.add(receipt);
                        case S2CMaidCallInvitationPacket invite -> OFFERS.add(invite);
                        case S2CMaidOutingPacket message -> MESSAGES.add(message);
                        default -> { }
                    }
                }
                super.channelRead(ctx, data);
                if (data instanceof ClientboundCustomPayloadPacket packet
                        && packet.payload() instanceof S2CMaidCallInvitationPacket offer && offer.invitation() != null) {
                    // The real packet handler queues its client work before this marker.
                    mc.execute(() -> current.handledOffers.put(offer.id(), offer.invitation().mode()));
                }
            }

            @Override
            public void write(ChannelHandlerContext ctx, Object data, ChannelPromise promise) throws Exception {
                if (data instanceof ServerboundCustomPayloadPacket packet
                        && packet.payload() instanceof C2SMaidCallAnswerPacket answer) ANSWERS.add(answer);
                super.write(ctx, data, promise);
            }
        });
    }

    private enum Phase { SETUP, SETTINGS, MODEL, MODEL_DELIVERY, PRIVATE_READY, PRIVATE, CALLS, REOPEN }
    private enum Scenario {
        VOICE_ACCEPT(Mode.VOICE, true, false),
        VIDEO_ACCEPT(Mode.VIDEO, true, true),
        VIDEO_BUBBLE_REJECT(Mode.VIDEO, false, false),
        VIDEO_TIMEOUT(Mode.VIDEO, false, true);

        final Mode mode;
        final boolean accept;
        final boolean lockScreen;

        Scenario(Mode mode, boolean accept, boolean lockScreen) {
            this.mode = mode;
            this.accept = accept;
            this.lockScreen = lockScreen;
        }

        boolean phoneOpenBeforeOffer() {
            return !lockScreen;
        }
    }

    private static final class Call {
        final Scenario scenario;
        final UUID id = UUID.randomUUID();
        final Map<String, Object> server = new LinkedHashMap<>();
        final Map<String, Object> client = new LinkedHashMap<>();
        final List<String> screenshots = new ArrayList<>();
        volatile int offeredAt = -1;
        volatile boolean ready;
        volatile boolean serverConnected;
        volatile boolean presented;
        volatile boolean clientConnected;
        volatile boolean closed;
        int releaseTick = -1;
        AnimTween rendering;

        Call(Scenario scenario) {
            this.scenario = scenario;
        }

        void capture(Minecraft mc, String scene) throws IOException {
            String name = scenario.name().toLowerCase(Locale.ROOT) + "-" + scene + ".png";
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                image.writeToFile(output().resolve(name));
            }
            screenshots.add(name);
        }

        boolean settledFrame() {
            if (rendering == null) rendering = new AnimTween();
            return rendering.finished();
        }
    }


    private static final class Run {
        final MinecraftServer firstServer;
        final ServerPlayer firstPlayer;
        final UUID ownerId;
        final Path root;
        final List<UUID> maidIds = new ArrayList<>();
        final Map<String, Object> knowledge = new LinkedHashMap<>();
        final Map<String, Object> channels = new LinkedHashMap<>();
        final Map<String, Object> calls = new LinkedHashMap<>();
        final Map<String, Boolean> checks = new LinkedHashMap<>();
        final Map<UUID, Field> settingIds = new LinkedHashMap<>();
        final List<Receipt> settingReceipts = new ArrayList<>();
        final List<Call> scenarios = new ArrayList<>();
        final UUID privateId = UUID.randomUUID();
        final Map<UUID, Mode> handledOffers = new LinkedHashMap<>();
        Map<UUID, List<KnownFact>> before;
        SocialPolicyStore policy;
        String maidId;
        KnownFact event;
        int loginTicks;
        int modelStartTick;
        boolean modelPassed;
        volatile SocialPolicyStore.Request modelReceipt;
        volatile int unreadBefore = -1;
        volatile boolean privateRead;
        volatile int unread;
        volatile boolean observerReady;
        volatile boolean newClient;
        volatile String clientFailure;
        volatile Call call;
        volatile Phase phase = Phase.SETUP;
        long deadline;
        boolean disconnected;
        boolean openIssued;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            firstServer = server;
            firstPlayer = owner;
            ownerId = owner.getUUID();
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && owner.serverLevel() == server.overworld(),
                    "isolated_world_mismatch");
            Files.createDirectories(output());
            move(Phase.SETUP, 20);
        }

        void move(Phase next, int seconds) {
            deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
            phase = next;
        }

        void tick(MinecraftServer server, ServerPlayer owner) throws IOException {
            require(clientFailure == null, "client_" + clientFailure);
            if (phase == Phase.SETUP && System.nanoTime() >= deadline) recordLoginState(owner);
            require(System.nanoTime() < deadline, "timeout_" + phase);
            require(ownerId.equals(owner.getUUID()), "unexpected_player");
            if (phase != Phase.REOPEN) require(server == firstServer, "unexpected_server");
            switch (phase) {
                case SETUP -> {
                    require(owner == firstPlayer && owner.serverLevel() == server.overworld(), "setup_player_or_level_changed");
                    if (observerReady && loginTicks >= LOGIN_PROTECTION_TICKS && owner.isAlive()
                            && !owner.isChangingDimension()) {
                        recordLoginState(owner);
                        setup(server, owner);
                    }
                }
                case SETTINGS -> settings(server, owner);
                case MODEL -> model(server);
                case MODEL_DELIVERY -> modelDelivery(server, owner);
                case PRIVATE_READY -> {
                    if (unreadBefore >= 0) sendPrivate(owner);
                }
                case PRIVATE -> checkPrivate(owner);
                case CALLS -> callTick(server, owner);
                case REOPEN -> {
                    if (server != firstServer && newClient) verifyReload(server, owner);
                }
            }
        }

        void recordLoginState(ServerPlayer owner) {
            knowledge.put("damageReadiness", Map.of("playerTicks", loginTicks, "clientReady", observerReady,
                    "alive", owner.isAlive(), "changingDimension", owner.isChangingDimension()));
        }

        void damage(ServerPlayer owner, DamageSource source, String failure) {
            owner.invulnerableTime = 0;
            float healthBefore = owner.getHealth();
            boolean applied = owner.hurt(source, 1);
            knowledge.put(failure.replace("_not_applied", ""), Map.of("applied", applied,
                    "healthBefore", healthBefore, "healthAfter", owner.getHealth(),
                    "gameMode", owner.gameMode.getGameModeForPlayer().getName(),
                    "position", owner.blockPosition().toShortString()));
            require(applied, failure);
        }

        void setup(MinecraftServer server, ServerPlayer owner) throws IOException {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            owner.setGameMode(GameType.SURVIVAL);
            require(owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                    || owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone_unavailable");
            policy = SpaceService.socialPolicy(server);
            policy.setWorld(new WorldPolicy(Activity.ACTIVE, 1, false, true, Interaction.OFF));
            require(readRequests(root).isEmpty(), "template_has_social_requests");
            var defaults = policy.ownerRestrictions(ownerId);
            require(!defaults.worldGreeting() && !defaults.worldVoice() && !defaults.worldVideo(), "world_contact_defaults");
            channels.put("defaultRestrictions", defaults);
            var level = owner.serverLevel();
            var origin = owner.blockPosition();
            var center = origin.atY(Math.min(level.getMaxBuildHeight() - 8, Math.max(95, origin.getY() + 10)));
            for (var pos : BlockPos.betweenClosed(center.offset(-4, -1, -4), center.offset(4, -1, 4))) {
                level.setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
            }
            owner.teleportTo(center.getX() + 0.5, center.getY(), center.getZ() + 0.5);
            var primary = spawn(level, owner, "Night witness A", center.offset(-2, 0, 1));
            var alternate = spawn(level, owner, "Night witness B", center.offset(0, 0, 2));
            var home = spawn(level, owner, "Night witness C", center.offset(2, 0, 1));
            var maids = List.of(primary, alternate, home);
            maidId = MaidStableIdHelper.getOrCreateStableId(primary);
            primary.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            var ai = primary.getAiChatManager();
            ai.llmSite = "deepseek";
            ai.llmModel = MODEL;
            ai.chatLanguage = "zh_cn";
            ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;

            follow(primary, owner, true);
            follow(alternate, owner, true);
            follow(home, owner, false);
            damage(owner, level.damageSources().generic(), "first_damage_not_applied");
            var first = snapshot(owner, maids);
            knowledge.put("afterFirst", first);
            var firstFacts = first.get(primary.getUUID());
            require(firstFacts.size() == 1 && first.get(alternate.getUUID()).equals(firstFacts)
                    && first.get(home.getUUID()).isEmpty(), "initial_audience");
            var firstFact = firstFacts.getFirst();
            require(firstFact.kind() == WorldFactData.Kind.DANGER
                    && firstFact.knowledge() == WorldFactData.Knowledge.WITNESSED
                    && firstFact.evidence().position().equals(owner.blockPosition()), "first_projection");

            follow(alternate, owner, false);
            follow(home, owner, true);
            damage(owner, level.damageSources().generic(), "duplicate_damage_not_applied");
            var duplicate = snapshot(owner, maids);
            knowledge.put("afterDuplicateWithChangedFollowers", duplicate);
            require(duplicate.equals(first), "duplicate_changed_audience");

            damage(owner, level.damageSources().fall(), "second_damage_not_applied");
            before = snapshot(owner, maids);
            knowledge.put("beforeSave", before);
            var both = before.get(primary.getUUID());
            require(both.size() == 2 && both.getFirst().equals(firstFact), "second_incident_missing");
            event = both.getLast();
            require(event.kind() == WorldFactData.Kind.DANGER && event.evidence() != null
                    && !firstFact.evidence().subject().equals(event.evidence().subject())
                    && before.get(alternate.getUUID()).equals(firstFacts)
                    && before.get(home.getUUID()).equals(List.of(event)), "second_incident_audience");

            knowledge.put("method", "Damage events, normal save, gzip NBT read, disconnect/openWorld, new integrated server readback");
            require(server.saveEverything(true, true, false), "world_save_failed");
            Path gzip = root.resolve("data/huhutalk_world_facts.dat");
            Files.copy(gzip, output().resolve(gzip.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            var saved = NbtIo.readCompressed(gzip, NbtAccounter.unlimitedHeap()).getCompound("data");
            var tags = saved.getList("facts", Tag.TAG_COMPOUND);
            var disk = new LinkedHashMap<UUID, Set<UUID>>();
            for (int i = 0; i < tags.size(); i++) {
                var tag = tags.getCompound(i);
                if (!tag.getUUID("owner").equals(ownerId)) continue;
                var audience = tag.getList("audience", Tag.TAG_INT_ARRAY);
                require(disk.put(tag.getUUID("id"), Set.copyOf(audience.stream().map(NbtUtils::loadUUID).toList())) == null,
                        "gzip_duplicate_fact_id");
            }
            knowledge.put("gzipAudiences", disk);
            require(disk.equals(Map.of(firstFact.id(), Set.of(primary.getUUID(), alternate.getUUID()),
                    event.id(), Set.of(primary.getUUID(), home.getUUID()))), "gzip_audience_mismatch");
            write("world-knowledge.json", knowledge);

            boolean verified = ai.getLLMSite() instanceof LLMOpenAISite site && official(site)
                    && MODEL.equals(ai.getLLMModel()) && MaidSocialModel.directDecision(primary).isPresent();
            channels.put("provider", Map.of("id", "deepseek", "model", MODEL, "officialEndpointVerified", verified));
            if (!verified) {
                channels.put("zeroCallReason", "official_deepseek_flash_unavailable");
                move(Phase.REOPEN, 100);
                return;
            }
            VoiceCallSmokeBackend.installFakeCredentials();
            require(VoiceCallSmokeBackend.trueCheck("fakeCredentialInjected"), "fixture_voice_credentials_unavailable");
            channels.put("voiceCredentials", "existing fixture's in-memory Aliyun test key; no speech submitted");
            for (Field field : List.of(Field.WORLD_VOICE, Field.WORLD_VIDEO, Field.WORLD_GREETING)) {
                UUID id = UUID.randomUUID();
                settingIds.put(id, field);
                SETTINGS.add(new Request(id, level.dimension().location(), "", field, 1));
            }
            modelStartTick = server.getTickCount();
            move(Phase.SETTINGS, 15);
        }

        void settings(MinecraftServer server, ServerPlayer owner) throws IOException {
            for (Receipt receipt; (receipt = RECEIPTS.poll()) != null;) {
                if (settingIds.containsKey(receipt.exchange())) settingReceipts.add(receipt);
            }
            if (settingReceipts.size() < settingIds.size()) return;
            channels.put("settingsReceipts", settingReceipts);
            require(settingReceipts.stream().allMatch(receipt -> receipt.status() == Status.OK)
                    && settingReceipts.stream().map(Receipt::exchange).distinct().count() == settingIds.size(),
                    "world_contact_settings_receipts");
            var rules = policy.ownerRestrictions(ownerId);
            require(rules.worldGreeting() && rules.worldVoice() && rules.worldVideo(), "world_contact_settings_not_enabled");
            move(Phase.MODEL, 90);
        }

        void model(MinecraftServer server) {
            var receipt = policy.worldEventReceipt(ownerId, event.id()).orElse(null);
            if (receipt == null) {
                if (server.getTickCount() - modelStartTick < 430) return;
                channels.put("zeroCallReason", "normal_world_event_tick_did_not_reserve_fixture_event");
                move(Phase.PRIVATE_READY, 20);
                return;
            }
            if (receipt.status() == SocialPolicyStore.Status.RESERVED) return;
            modelReceipt = receipt;
            channels.put("freeDecision", receipt);
            if (receipt.status() != SocialPolicyStore.Status.SUCCEEDED || receipt.usage() == null) {
                channels.put("modelFailure", "decision_failed_or_provider_usage_missing");
            }
            move(Phase.MODEL_DELIVERY, 40);
        }

        void modelDelivery(MinecraftServer server, ServerPlayer owner) throws IOException {
            var receipt = modelReceipt;
            long offers = offerCount(receipt.id(), false);
            long closes = offerCount(receipt.id(), true);
            if (VoiceCallService.hasReservedCall(server, ownerId, maidId) || offers > 0 && closes == 0) return;
            if (receipt.status() != SocialPolicyStore.Status.SUCCEEDED || receipt.usage() == null) {
                channels.put("failedDecisionOfferLifecycle", Map.of("offers", offers, "closes", closes));
                move(Phase.PRIVATE_READY, 20);
                return;
            }
            var result = receipt.lifeResult();
            var input = JsonParser.parseString(result.modelInput()).getAsJsonObject();
            var outlets = input.getAsJsonArray("outlets").asList().stream().map(value -> value.getAsString()).toList();
            boolean correctInput = Set.copyOf(outlets).equals(Set.of("SILENT", "PRIVATE", "VOICE", "VIDEO"))
                    && outlets.size() == 4 && !input.has("position") && !input.has("audience")
                    && event.evidence().subject().toString().equals(input.get("subject").getAsString())
                    && receipt.scope().maidId().equals(maidId) && ("deepseek/" + MODEL).equals(result.reason());
            long messages = messageCount(receipt.id());
            boolean delivered = "delivered".equals(receipt.result()) && receipt.id().equals(result.deliveredId());
            boolean archived = MaidSocialModel.hasArchivedLifeMessage(owner, primary(owner), maidId, receipt.id());
            boolean matched = false;
            if (result.outlet() != null) switch (result.outlet()) {
                case "SILENT" -> matched = "silent".equals(receipt.result()) && result.deliveredId() == null
                        && messages == 0 && offers == 0 && closes == 0 && !archived;
                case "PRIVATE" -> {
                    if (delivered && messages == 0) return;
                    matched = delivered && messages == 1 && offers == 0 && closes == 0 && archived;
                }
                case "VOICE", "VIDEO" -> {
                    if (delivered && offers == 0) return;
                    Mode mode = Mode.valueOf(result.outlet());
                    matched = delivered && offers == 1 && closes == 1 && messages == 0 && !archived
                            && OFFERS.stream().anyMatch(packet -> packet.id().equals(receipt.id())
                            && packet.invitation() != null && packet.invitation().mode() == mode);
                }
                default -> throw new IllegalStateException("invalid_settled_outlet");
            }
            modelPassed = correctInput && matched;
            channels.put("freeDecisionDelivery", Map.of("messages", messages, "offers", offers, "closes", closes,
                    "serverArchive", archived, "matched", matched, "inputVerified", correctInput));
            move(Phase.PRIVATE_READY, 20);
        }


        void sendPrivate(ServerPlayer owner) throws IOException {
            var scope = new SocialPolicyStore.Scope(ownerId, maidId);
            require(policy.allowsWorldContact(scope, WorldContact.GREETING)
                    && MaidSocialModel.archiveLifeMessage(owner, primary(owner), maidId, privateId, BODY),
                    "deterministic_private_archive");
            channels.put("deterministicPrivate", Map.of("messageId", privateId,
                    "producer", "archiveLifeMessage and S2CMaidOutingPacket", "clientUnreadBefore", unreadBefore));
            move(Phase.PRIVATE, 20);
            PacketDistributor.sendToPlayer(owner, new S2CMaidOutingPacket(maidId, privateId, BODY));
        }

        void checkPrivate(ServerPlayer owner) throws IOException {
            if (!privateRead) return;
            boolean archived = MaidSocialModel.hasArchivedLifeMessage(owner, primary(owner), maidId, privateId);
            long packets = messageCount(privateId);
            channels.put("deterministicPrivateReadback", Map.of("serverArchive", archived, "clientHistory", privateRead,
                    "clientUnreadBefore", unreadBefore, "clientUnread", unread, "clientPackets", packets));
            require(archived && packets == 1 && unread == unreadBefore + 1, "deterministic_private_delivery");
            write("event-channel.json", channels);
            checks.put("event-channel", modelPassed);
            nextCall();
        }

        void nextCall() {
            var next = new Call(Scenario.values()[scenarios.size()]);
            scenarios.add(next);
            call = next;
            move(Phase.CALLS, 80);
        }

        void callTick(MinecraftServer server, ServerPlayer owner) throws IOException {
            var current = call;
            if (!current.ready) return;
            var scenario = current.scenario;
            if (current.offeredAt < 0) {
                var contact = scenario.mode == Mode.VOICE ? WorldContact.VOICE : WorldContact.VIDEO;
                var scope = new SocialPolicyStore.Scope(ownerId, maidId);
                require(policy.allowsWorldContact(scope, contact)
                        && VoiceCallService.invite(owner, maidId, current.id, scenario.mode,
                        () -> policy.allowsWorldContact(scope, contact)), "deterministic_invite_" + scenario);
                current.server.put("offerTick", server.getTickCount());
                require(VoiceCallService.hasReservedCall(server, ownerId, maidId), "invite_did_not_reserve_call");
                current.offeredAt = server.getTickCount();
            }
            boolean active = VoiceCallService.hasActiveCallForPlayer(server, ownerId);
            if (active && !current.serverConnected) {
                current.server.put("activeTick", server.getTickCount());
                current.serverConnected = true;
            }
            if (current.releaseTick < 0 && !VoiceCallService.hasReservedCall(server, ownerId, maidId)) {
                current.releaseTick = server.getTickCount();
                current.server.put("releaseTick", current.releaseTick);
            }
            if (!current.closed || current.releaseTick < 0) return;
            var answers = ANSWERS.stream().map(C2SMaidCallAnswerPacket::answer)
                    .filter(answer -> answer.invitationId().equals(current.id)).toList();
            long offers = offerCount(current.id, false);
            long closes = offerCount(current.id, true);
            current.server.put("answersObservedOnConnection", answers);
            current.server.put("offerPacketsObservedOnConnection", offers);
            current.server.put("closePacketsObservedOnConnection", closes);
            calls.put(scenario.name(), describe(current));
            write("incoming-call.json", calls);
            require(current.presented && offers == 1 && closes == 1 && current.serverConnected == scenario.accept
                    && current.clientConnected == scenario.accept, "call_lifecycle_" + scenario);
            if (scenario == Scenario.VIDEO_TIMEOUT) {
                require(answers.isEmpty() && current.releaseTick - current.offeredAt >= 600, "timeout_answered_or_early");
            } else {
                require(answers.size() == 1 && answers.getFirst().decision().name().equals(scenario.accept ? "ACCEPT" : "REJECT"),
                        "wrong_client_answer_" + scenario);
            }
            if (scenarios.size() < Scenario.values().length) {
                nextCall();
                return;
            }
            checks.put("incoming-call", true);
            require(server.saveEverything(true, true, false), "post_call_world_save_failed");
            move(Phase.REOPEN, 100);
        }

        void clientTick(Minecraft mc) throws IOException {
            if (phase == Phase.REOPEN) {
                if (!disconnected) {
                    String name = root.getFileName().toString();
                    require(mc.getLevelSource().getLevelPath(name).toRealPath().equals(root), "reopen_path_mismatch");
                    require(mc.level != null && mc.getSingleplayerServer() == firstServer, "original_world_not_open");
                    mc.level.disconnect();
                    mc.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                    mc.setScreen(new TitleScreen());
                    disconnected = true;
                }
                if (!openIssued && mc.getConnection() == null && mc.level == null && !firstServer.isRunning()) {
                    openIssued = true;
                    mc.createWorldOpenFlows().openWorld(root.getFileName().toString(),
                            () -> clientFailure = "reopen_callback_failed");
                }
                newClient = mc.getConnection() != null && mc.player != null && mc.level != null
                        && mc.getSingleplayerServer() != null && mc.getSingleplayerServer() != firstServer;
                if (clientFailure != null || System.nanoTime() >= deadline) {
                    finish(clientFailure == null ? "timeout_reopening_world" : clientFailure);
                }
                return;
            }
            if (mc.getConnection() == null || mc.player == null) return;
            observe(mc);
            if (mc.getSingleplayerServer() == firstServer && mc.level != null && mc.screen == null) observerReady = true;
            for (Request request; (request = SETTINGS.poll()) != null;) PacketDistributor.sendToServer(request);
            if (phase == Phase.MODEL_DELIVERY && modelReceipt != null) {
                UUID id = modelReceipt.id();
                Mode mode = handledOffers.get(id);
                if (mode != null && offerCount(id, true) == 0) {
                    if (onPhone(id)) PlayerIncomingCallUi.reject();
                    else if (mode == Mode.VIDEO && !PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                }
            }
            if (phase == Phase.PRIVATE_READY && unreadBefore < 0) {
                if (PhoneOverlay.isPhoneEntered()) PhoneOverlay.toggle();
                if (!PhoneOverlay.isVisible()) unreadBefore = NotificationManager.getUnread(maidId);
            }
            if (phase == Phase.PRIVATE && !privateRead && ChatHistoryStorage.getMessages(maidId).stream()
                    .anyMatch(entry -> privateId.equals(entry.outingId()) && !entry.isPlayer() && BODY.equals(entry.text()))) {
                unread = NotificationManager.getUnread(maidId);
                privateRead = true;
            }
            if (phase == Phase.CALLS && call != null) showCall(mc, call);
        }

        void showCall(Minecraft mc, Call current) {
            var scenario = current.scenario;
            if (!current.ready) {
                if (scenario.phoneOpenBeforeOffer()) {
                    if (!PhoneOverlay.isVisible() || PhoneOverlay.isPhoneEntered() && !PhoneOverlay.isFloatingScreen()) {
                        PhoneOverlay.toggle();
                    }
                } else {
                    if (PhoneOverlay.isPhoneEntered()) PhoneOverlay.toggle();
                    if (!PhoneOverlay.isVisible()) readyForOffer(mc, current, false);
                }
                return;
            }
            if (current.offeredAt < 0 || current.closed || !handledOffers.containsKey(current.id)) return;
            if (!current.presented) {
                require(offerCount(current.id, true) == 0, "offer_closed_before_presentation_" + scenario);
                if (scenario.lockScreen && !PhoneOverlay.isVisible()) {
                    require(PlayerIncomingCallUi.bubble() == null, "video_bubble_while_phone_closed");
                    PhoneOverlay.toggle();
                }
                return;
            }
            if (scenario.accept && !current.clientConnected) {
                if (VoiceCallClient.phase() != null && !VoiceCallClient.muted()) VoiceCallClient.mute(true);
                return;
            }
            if (offerCount(current.id, true) == 1 && !onPhone(current.id) && !VoiceCallClient.isActive()) {
                current.client.put("invitationCleared", true);
                current.client.put("activeAfterClose", false);
                current.closed = true;
            }
        }

        void readyForOffer(Minecraft mc, Call current, boolean phoneRendered) {
            current.client.put("phoneEnteredBeforeOffer", PhoneOverlay.isPhoneEntered());
            current.client.put("operatingPhoneBeforeOffer", PhoneOverlay.isOperatingPhone());
            current.client.put("phoneLayerRenderedBeforeOffer", phoneRendered);
            current.client.put("resolution", List.of(mc.getWindow().getWidth(), mc.getWindow().getHeight()));
            current.client.put("guiScale", mc.getWindow().getGuiScale());
            current.client.put("fov", mc.options.fov().get());
            current.client.put("pitch", mc.player.getXRot());
            current.rendering = null;
            current.ready = true;
        }

        void renderedCall(Minecraft mc, Call current) throws IOException {
            var scenario = current.scenario;
            if (!current.ready) {
                if (scenario.phoneOpenBeforeOffer() && current.settledFrame()) readyForOffer(mc, current, true);
                return;
            }
            if (current.offeredAt < 0 || current.closed || !handledOffers.containsKey(current.id)) return;
            if (!current.presented) {
                var bubble = PlayerIncomingCallUi.bubble();
                var fullscreen = PlayerIncomingCallUi.fullscreen();
                var incoming = scenario.lockScreen ? fullscreen : bubble;
                require((scenario.lockScreen ? bubble : fullscreen) == null, "wrong_incoming_route_" + scenario);
                if (incoming == null) return;
                require(current.id.equals(incoming.id()) && incoming.maid() != null
                        && maidId.equals(incoming.maid().maidId()) && incoming.maid().mode() == scenario.mode,
                        "wrong_incoming_invitation_" + scenario);
                if (!current.settledFrame()) return;
                current.capture(mc, scenario.lockScreen ? "lock-screen" : "bubble");
                current.client.put("presentation", scenario.lockScreen ? "lock-screen" : "bubble");
                current.client.put("screenshotSource", "RenderGuiEvent.Post, captured in RenderFrameEvent.Post");
                current.presented = true;
                current.rendering = null;
                if (scenario.accept) PlayerIncomingCallUi.accept();
                else if (scenario != Scenario.VIDEO_TIMEOUT) PlayerIncomingCallUi.reject();
                return;
            }
            if (scenario.accept && !current.clientConnected) {
                var page = PhoneOverlay.getCurrentPage();
                boolean matchingPage = scenario.mode == Mode.VOICE
                        ? page instanceof ChatPage chat && chat.matchesMaid(maidId)
                        : page instanceof VideoCallPage video && maidId.equals(video.callMaidId()) && video.hasActiveVideo();
                if (!current.serverConnected || !VoiceCallClient.isActive() || !matchingPage || !current.settledFrame()) return;
                current.client.put("connected", VoiceCallClient.snapshot());
                current.client.put("connectedPage", page.getClass().getSimpleName());
                current.capture(mc, "connected");
                current.clientConnected = true;
                VoiceCallClient.hangup();
            }
        }

        EntityMaid primary(ServerPlayer owner) {
            if (owner.serverLevel().getEntity(maidIds.getFirst()) instanceof EntityMaid maid) return maid;
            throw new IllegalStateException("primary_maid_not_loaded");
        }

        boolean auditUsage() throws IOException {
            var requests = readRequests(root);
            var eventRequests = requests.stream().filter(request -> request.stage() == SocialPolicyStore.Stage.WORLD_EVENT).toList();
            channels.put("modelReceipts", requests);
            channels.put("worldEventReservations", eventRequests.size());
            channels.put("providerReceiptsWithUsage", requests.stream().filter(request -> request.usage() != null).count());
            channels.put("reportedTokens", requests.stream().filter(request -> request.usage() != null)
                    .mapToLong(request -> request.usage().totalTokens()).sum());
            if (eventRequests.isEmpty()) channels.putIfAbsent("zeroCallReason", "model_stage_not_reached_or_no_reservation");
            return modelPassed && requests.size() == 1 && eventRequests.size() == 1
                    && eventRequests.getFirst().id().equals(modelReceipt.id())
                    && eventRequests.getFirst().status() == SocialPolicyStore.Status.SUCCEEDED
                    && eventRequests.getFirst().usage() != null;
        }

        void verifyReload(MinecraftServer server, ServerPlayer owner) throws IOException {
            require(world(server).toRealPath().equals(root) && !firstServer.isRunning(), "reloaded_world_mismatch");
            var maids = new ArrayList<EntityMaid>();
            for (UUID id : maidIds) {
                if (!(owner.serverLevel().getEntity(id) instanceof EntityMaid maid)) return;
                maids.add(maid);
            }
            var after = snapshot(owner, maids);
            knowledge.put("afterReopen", after);
            knowledge.put("newIntegratedServer", true);
            knowledge.put("originalServerStopped", !firstServer.isRunning());
            require(after.equals(before), "reloaded_knowledge_changed");
            checks.put("world-knowledge", true);
            finish(null);
        }
    }


    private static Map<String, Object> describe(Call call) {
        return Map.of("id", call.id, "server", call.server, "client", call.client, "screenshots", call.screenshots);
    }

    private static boolean onPhone(UUID id) {
        var bubble = PlayerIncomingCallUi.bubble();
        var fullscreen = PlayerIncomingCallUi.fullscreen();
        return (bubble != null && id.equals(bubble.id())) || (fullscreen != null && id.equals(fullscreen.id()));
    }

    private static long offerCount(UUID id, boolean close) {
        return OFFERS.stream().filter(packet -> packet.id().equals(id) && (packet.invitation() == null) == close).count();
    }

    private static long messageCount(UUID id) {
        return MESSAGES.stream().filter(packet -> packet.messageId().equals(id)).count();
    }

    private static EntityMaid spawn(ServerLevel level, ServerPlayer owner, String name, BlockPos pos) {
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.setNoAi(true);
        maid.setCustomName(Component.literal(name));
        maid.setModelId("geckolib:winefox");
        maid.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        run.maidIds.add(maid.getUUID());
        require(level.addFreshEntity(maid), "fixture_maid_not_spawned");
        return maid;
    }

    private static void follow(EntityMaid maid, ServerPlayer owner, boolean following) {
        maid.setOrderedToSit(!following);
        maid.setHomeModeEnable(!following);
        if (following) maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET,
                new WalkTarget(new EntityTracker(owner, false), 1.0f, 2));
        else maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        require(AgentGoalService.isFollowingOwner(maid) == following
                && maid.isHomeModeEnable() != following, "fixture_follow_or_stay_state");
    }

    private static Map<UUID, List<KnownFact>> snapshot(ServerPlayer owner, List<EntityMaid> maids) {
        var facts = new LinkedHashMap<UUID, List<KnownFact>>();
        for (var maid : maids) facts.put(maid.getUUID(), WorldFactData.knownFacts(owner, maid));
        return facts;
    }

    private static synchronized void finish(String failure) {
        if (done) return;
        var current = run;
        try {
            if (current != null) {
                if (current.call != null) current.calls.putIfAbsent(current.call.scenario.name(), describe(current.call));
                boolean validModelReceipt = false;
                if (current.policy != null) {
                    try {
                        validModelReceipt = current.auditUsage();
                    } catch (IOException | RuntimeException usageError) {
                        HuhuTalk.LOGGER.error("Could not read night-world provider receipts", usageError);
                        current.channels.put("usageReadError", usageError.toString());
                        if (failure == null) failure = "usage_read_error";
                    }
                } else {
                    current.channels.put("worldEventReservations", 0);
                    current.channels.put("zeroCallReason", "fixture_setup_failed_before_model_stage");
                }
                if (!validModelReceipt) current.checks.remove("event-channel");
                if (failure == null && !Boolean.TRUE.equals(current.checks.get("event-channel"))) {
                    failure = "event_channel_incomplete";
                }
                current.knowledge.put("failure", failure);
                current.channels.put("failure", failure);
                current.calls.put("failure", failure);
                write("world-knowledge.json", current.knowledge);
                write("event-channel.json", current.channels);
                write("incoming-call.json", current.calls);
            }
            var checks = new LinkedHashMap<String, Object>();
            for (String id : CHECKS) {
                String evidence = id + ".json";
                if (!Files.isRegularFile(output().resolve(evidence))) write(evidence,
                        Map.of("status", "not_run", "reason", failure == null ? "missing_evidence" : failure));
                var files = new ArrayList<>(List.of(evidence));
                if (id.equals("world-knowledge") && Files.isRegularFile(output().resolve("huhutalk_world_facts.dat"))) {
                    files.add("huhutalk_world_facts.dat");
                }
                if (id.equals("incoming-call") && current != null) {
                    for (var call : current.scenarios) files.addAll(call.screenshots);
                }
                boolean passed = current != null && Boolean.TRUE.equals(current.checks.get(id));
                checks.put(id, Map.of("status", passed ? "passed" : "failed", "evidence", files));
            }
            var report = new LinkedHashMap<String, Object>();
            report.put("schema", 1);
            report.put("profile", PROFILE);
            report.put("model", MODEL);
            report.put("completed", true);
            report.put("checks", checks);
            report.put("failure", failure);
            write("acceptance.json", report);
        } catch (IOException | RuntimeException error) {
            HuhuTalk.LOGGER.error("Could not write night-world evidence", error);
        } finally {
            VoiceCallSmokeBackend.restoreFakeCredentials();
            done = true;
        }
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    private static void write(String name, Object value) throws IOException {
        var output = output();
        Files.createDirectories(output);
        Path temp = Files.createTempFile(output, ".night-world-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(value));
            Files.move(temp, output.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void require(boolean condition, String code) {
        if (!condition) throw new IllegalStateException(code);
    }
}

