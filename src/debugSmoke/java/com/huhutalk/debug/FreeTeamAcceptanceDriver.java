package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.SystemText;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.social.GroupActivity.Original;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.init.MaidPhoneTier;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.C2SClaimTransferPacket;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.S2CMaidItemClaimResultPacket;
import com.huhutalk.network.S2CMaidItemTransferPacket;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.commands.arguments.EntityAnchorArgument.Anchor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPauseChangeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

/** A group commission over the actual network, observed in a fresh natural world. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class FreeTeamAcceptanceDriver {
    private static final String PROFILE = "free-night-team";
    private static final long DEFAULT_SEED = 8846323340753582300L;
    private static final int DEFAULT_WORK_SECONDS = 4800;
    private static final int MAX_WORK_SECONDS = 4800;
    private static final String MODEL = NightIronAcceptanceDriver.MODEL;
    private static final String LEATHER = "minecraft:leather";
    private static final String BONE = "minecraft:bone";
    private static final String BONE_MEAL = "minecraft:bone_meal";
    private static final String NATURAL_HUNT = "natural-hunt-fertilizer";
    private static final String EARLY_CARGO_CHECK = "early-cargo-return";
    private static final List<String> CHECKS = List.of("natural-world", "spectator", "three-maids",
            "collaboration", "delivery", "restored");
    private static final Map<String, Integer> WANTED = Map.of("minecraft:wheat", 10, "minecraft:milk_bucket", 1,
            "minecraft:diamond", 1, "minecraft:leather", 3);
    private static final Set<String> LOGIN_KIT = Set.of("touhou_little_maid:smart_slab_init",
            "huhutalk:phone_smart", "huhutalk:phone_watch", "huhutalk:wifi_block");
    private static final Gson JSON = new Gson();
    private static final int ENTITY_TICKET_DISTANCE = 2;
    private static final int START_TICKET_TICKS = 1200;
    private static final TicketType<UUID> START_CAMP =
            TicketType.create("huhutalk_free_team_camp", UUID::compareTo, START_TICKET_TICKS);
    private static final TicketType<UUID> RESUME_WORKER =
            TicketType.create("huhutalk_free_team_resume", UUID::compareTo, START_TICKET_TICKS);

    private static MinecraftServer template;
    private static long startup;
    private static volatile boolean creating;
    private static volatile Run run;
    private static volatile Photo photo;
    private static volatile String photographed;
    private static volatile String photoError;
    private static volatile boolean done;

    private static long seed() {
        String configured = System.getProperty("huhutalk.freeTeamSeed", System.getenv("HUHUTALK_FREE_TEAM_SEED"));
        return configured == null ? DEFAULT_SEED : Long.parseLong(configured);
    }

    private static String campEnvironment() {
        String configured = System.getProperty("huhutalk.freeTeamCamp", System.getenv("HUHUTALK_FREE_TEAM_CAMP"));
        return configured == null || configured.isBlank() ? "spawn" : configured;
    }

    private static int workSeconds() {
        String configured = System.getProperty("huhutalk.freeTeamSeconds", System.getenv("HUHUTALK_FREE_TEAM_SECONDS"));
        return configured == null || configured.isBlank() ? DEFAULT_WORK_SECONDS
                : Math.clamp(Integer.parseInt(configured), 30, MAX_WORK_SECONDS);
    }

    private static boolean modelChoosesTeam() {
        return !TeamPlannerAccountingLocalScenario.enabled() && "1".equals(System.getenv("HUHUTALK_FREE_TEAM_MODEL_PLAN"));
    }

    private static boolean earlyCargo() {
        return "1".equals(System.getenv("HUHUTALK_FREE_TEAM_EARLY_CARGO"));
    }

    private static boolean wheatTrial() {
        return "1".equals(System.getenv("HUHUTALK_FREE_TEAM_WHEAT_ONLY"));
    }

    private static boolean naturalHunt() {
        return "1".equals(System.getenv("HUHUTALK_FREE_TEAM_NATURAL_HUNT"));
    }

    private FreeTeamAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    private static Path naturalWorld() { return expectedWorld().resolveSibling(PROFILE); }
    private static Path output() { return Path.of(System.getProperty("huhutalk.acceptanceOutput")); }
    private static Path resumeInput() { return output().resolve("resume-input"); }

    private static com.google.gson.JsonObject input(String file) throws IOException {
        return JsonParser.parseString(Files.readString(resumeInput().resolve(file))).getAsJsonObject();
    }

    private static void verifyResumeLevel() throws IOException {
        var origin = input("origin.json");
        var level = naturalWorld().resolve("level.dat");
        require(Files.isRegularFile(level) && !Files.isSymbolicLink(naturalWorld())
                && !Files.isSymbolicLink(level) && naturalWorld().toRealPath().equals(naturalWorld()), "invalid_resume_save");
        try (var stream = Files.newInputStream(level)) {
            var hash = com.google.common.hash.Hashing.sha256().newHasher();
            byte[] bytes = new byte[8192];
            for (int length; (length = stream.read(bytes)) != -1;) hash.putBytes(bytes, 0, length);
            require(hash.hash().toString().equals(origin.get("level_sha256").getAsString()), "resume_level_fingerprint_mismatch");
        }
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!enabled() || !(event.getEntity() instanceof ServerPlayer player)) return;
        var server = player.serverLevel().getServer();
        if (server.isSingleplayerOwner(player.getGameProfile())
                && (world(server).equals(expectedWorld()) || world(server).equals(naturalWorld()))) {
            player.setGameMode(GameType.SPECTATOR);
        }
    }

    @SubscribeEvent
    public static void onPause(ClientPauseChangeEvent.Pre event) {
        if (enabled() && creating && !done && event.isPaused()) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onClient(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var client = Minecraft.getInstance();
        if (done) {
            client.stop();
            return;
        }
        try {
            if (run != null) return;
            if (startup == 0) {
                if (TeamPlannerAccountingLocalScenario.enabled()) TeamPlannerAccountingLocalScenario.verifyStartup();
                startup = System.nanoTime();
            }
            require(System.nanoTime() - startup < Duration.ofMinutes(5).toNanos(), "natural_world_start_timeout");
            var server = client.getSingleplayerServer();
            if (template == null && server != null && client.player != null && client.level != null
                    && world(server).equals(expectedWorld())) {
                template = server;
                client.level.disconnect();
                client.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                client.setScreen(new TitleScreen());
            } else if (!creating && template != null && template.isShutdown() && server == null
                    && client.getConnection() == null && client.level == null) {
                require(client.getLevelSource().getLevelPath(PROFILE)
                        .toAbsolutePath().normalize().equals(naturalWorld()), "unexpected_isolated_save_path");
                creating = true;
                client.options.setCameraType(CameraType.FIRST_PERSON);
                if (Files.exists(resumeInput())) {
                    require(!naturalHunt(), "natural_hunt_requires_fresh_world");
                    verifyResumeLevel();
                    client.createWorldOpenFlows().openWorld(PROFILE,
                            () -> startupFailure(new IllegalStateException("resume_world_open_failed")));
                } else {
                    require(!Files.exists(naturalWorld()), "expected_new_isolated_save");
                    client.createWorldOpenFlows().createFreshLevel(PROFILE,
                            new LevelSettings(PROFILE, GameType.SURVIVAL, false,
                                    naturalHunt() || wheatTrial() ? Difficulty.NORMAL : Difficulty.PEACEFUL, false,
                                    new GameRules(), WorldDataConfiguration.DEFAULT),
                            new WorldOptions(seed(), true, false), WorldPresets::createNormalWorldDimensions, new TitleScreen());
                }
            }
        } catch (RuntimeException | IOException failure) {
            startupFailure(failure);
        }
    }

    private record Photo(String file, Vec3 position, Vec3 focus, int entity) {}

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Post event) {
        if (enabled() && run != null && !done) takePhoto(Minecraft.getInstance());
    }

    private static void takePhoto(Minecraft client) {
        var next = photo;
        var player = client.player;
        if (next == null || next.file().equals(photographed) || player == null || client.level == null
                || !player.isSpectator() || client.screen != null || client.getCameraEntity() != player
                || client.getWindow().getWidth() <= 0 || client.getWindow().getHeight() <= 0) return;
        if (player.position().distanceToSqr(next.position()) > 1
                || player.getLookAngle().dot(next.focus().subtract(player.getEyePosition()).normalize()) < .94) return;
        if (next.entity() >= 0) {
            var subject = client.level.getEntity(next.entity());
            if (subject == null || player.getLookAngle().dot(subject.getBoundingBox().getCenter()
                    .subtract(player.getEyePosition()).normalize()) < .90) return;
        }
        if (client.level.clip(new ClipContext(player.getEyePosition(), next.focus(), ClipContext.Block.VISUAL,
                ClipContext.Fluid.NONE, player)).getType() != HitResult.Type.MISS) return;
        try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
            Files.createDirectories(output());
            var temporary = Files.createTempFile(output(), ".free-team-frame-", ".png");
            try {
                image.writeToFile(temporary);
                Files.move(temporary, output().resolve(next.file()),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            photographed = next.file();
        } catch (IOException | RuntimeException failure) {
            photoError = failure.toString();
        }
    }

    @SubscribeEvent
    public static void onServer(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (!enabled() || !creating || done || !world(server).equals(naturalWorld())) return;
        try {
            if (run == null) {
                var players = server.getPlayerList().getPlayers();
                if (players.isEmpty()) return;
                require(players.size() == 1 && server.isSingleplayerOwner(players.getFirst().getGameProfile()),
                        "expected_integrated_spectator");
                run = new Run(server, players.getFirst());
                run.start();
            }
            run.tick();
        } catch (IOException | RuntimeException failure) {
            if (run == null) startupFailure(failure);
            else run.fail(failure);
        }
    }

    private record Slot(String item, int count, int damage) {}
    private record Worker(EntityMaid maid, Actor actor, Original original) {}
    private record SavedWorker(Actor actor, Original before, Original now, List<Slot> backpack,
                               Slot mainHand, boolean watchEquipped) {}
    private record ResumeState(UUID owner, UUID observer, UUID group, Message order, List<Slot> ownerInventory,
                               List<SavedWorker> workers, GroupTeamDelegation.TeamStatus teamStatus,
                               GroupTeamDelegation.TeamStatus priorTeamStatus, List<Slot> originalOwnerInventory,
                               List<Slot> orderBaseline, List<GroupTeamDelegation.Audit> verifiedLegacyReceipts,
                               int persistedOrderBytes,
                               boolean threeConcurrentAssignments, long tick) {}

    private static final class Run {
        final MinecraftServer server;
        final ServerLevel level;
        final ServerPlayer observer;
        final List<Worker> team = new ArrayList<>();
        final Map<String, List<String>> passed = new LinkedHashMap<>();
        DiamondCoopLocalPlayer peer;
        ServerPlayer owner;
        BlockPos camp;
        BlockPos village;
        Group group;
        UUID request;
        Message order;
        DiamondCoopLocalPlayer.TeamNotice orderNotice;
        Scheduling scheduling;
        GroupTeamDelegation.TeamStatus status;
        List<Slot> ownerBefore;
        final boolean wheatOnly = !TeamPlannerAccountingLocalScenario.enabled() && wheatTrial();
        TeamPlannerAccountingLocalScenario accounting;
        Map<String, Integer> wanted = wheatOnly ? Map.of("minecraft:wheat", 10) : WANTED;
        String orderText;
        ResumeState prior;
        ResumeState original;
        GroupTeamDelegation.TeamStatus carried;
        List<Slot> originalOwnerInventory;
        final List<GroupTeamDelegation.Audit> verifiedLegacyReceipts = new ArrayList<>();
        final Map<UUID, ChunkPos> resumeChunks = new LinkedHashMap<>();
        final Set<ChunkPos> campChunks = new LinkedHashSet<>();
        final Map<UUID, Integer> initialWorkerTicks = new LinkedHashMap<>();
        List<BlockPos> campStands = List.of();
        boolean observerAtCamp;
        int persistedOrderBytes;
        final Set<GroupTeamDelegation.Audit> cultivation = new LinkedHashSet<>();
        final Set<GroupTeamDelegation.Audit> huntReceipts = new LinkedHashSet<>();
        final Map<String, GroupTeamDelegation.Audit> miningMilestones = new LinkedHashMap<>();
        final Map<String, UUID> cargoPhotos = new LinkedHashMap<>();
        String stage = "starting";
        long deadline;
        long nextSample;
        long nextActivationSample;
        long workStartedNanos;
        long workStartedTick;
        int workBudgetSeconds;
        boolean threeAtOnce;
        boolean historyWritten;
        Throwable failure;
        final ConcurrentLinkedQueue<S2CMaidItemTransferPacket> cargoBubbles = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<S2CMaidItemClaimResultPacket> cargoClaims = new ConcurrentLinkedQueue<>();
        Worker cargoWorker;
        GroupTeamDelegation.AssignmentStatus cargoAssignment;
        String cargoTransfer;
        List<Slot> cargoOwnerBefore;
        List<Slot> cargoMaidBefore;
        BlockPos cargoSentFrom;
        BlockPos cargoQueuedAt;
        int cargoDue;
        int cargoSent;
        int cargoDeliveredBefore;
        int cargoClaimAcks;

        Run(MinecraftServer server, ServerPlayer observer) {
            this.server = server;
            this.observer = observer;
            level = server.overworld();
        }

        void start() throws IOException {
            var data = server.getWorldData();
            long expectedSeed = seed();
            if (TeamPlannerAccountingLocalScenario.enabled()) {
                require(!Files.exists(resumeInput()) && !naturalHunt() && !earlyCargo(), "expected_fresh_team_accounting");
            }
            if (Files.exists(resumeInput())) {
                expectedSeed = input("natural-world.json").get("seed").getAsLong();
                original = JSON.fromJson(input("before.json"), ResumeState.class);
                String checkpoint = Files.isRegularFile(resumeInput().resolve("restored.json")) ? "restored.json"
                        : Files.isRegularFile(resumeInput().resolve("failure.json")) ? "failure.json" : "progress.json";
                prior = JSON.fromJson(input(checkpoint), ResumeState.class);
                if (prior.teamStatus() == null) prior = JSON.fromJson(input("order-accepted.json"), ResumeState.class);
                require(prior.teamStatus() != null && prior.order() != null && prior.workers().size() == 3
                        && original.owner().equals(prior.owner()) && original.observer().equals(observer.getUUID())
                        && prior.observer().equals(observer.getUUID()) && level.getGameTime() >= prior.tick(),
                        "resume_checkpoint_identity_mismatch");
                originalOwnerInventory = prior.originalOwnerInventory() == null
                        ? original.ownerInventory() : prior.originalOwnerInventory();
                carried = prior.priorTeamStatus();
                if (prior.verifiedLegacyReceipts() != null) verifiedLegacyReceipts.addAll(prior.verifiedLegacyReceipts());
            }
            require(level == observer.serverLevel() && level.getSeed() == expectedSeed
                    && level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator
                    && data.worldGenOptions().generateStructures() && !data.worldGenOptions().generateBonusChest()
                    && data.getGameType() == GameType.SURVIVAL && !data.isAllowCommands()
                    && level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) == 3
                    && level.getGameRules().getBoolean(GameRules.RULE_DOMOBLOOT)
                    && level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS), "natural_world_settings");
            if (naturalHunt()) {
                require(data.getDifficulty() == Difficulty.NORMAL
                        && level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING), "natural_hostile_spawns_disabled");
            }
            require(!earlyCargo() || prior != null, "early_cargo_requires_existing_save");
            peer = new DiamondCoopLocalPlayer(server, "FreeTeamOwner", payload -> {
                if (!earlyCargo()) return;
                if (payload instanceof S2CMaidItemTransferPacket bubble) cargoBubbles.add(bubble);
                if (payload instanceof S2CMaidItemClaimResultPacket claim) cargoClaims.add(claim);
            });
            enter("joining", 45);
        }

        void tick() throws IOException {
            if (failure != null) {
                if (hasPhoto("failure.png") || System.nanoTime() >= deadline) finish();
                return;
            }
            require(photoError == null, "framebuffer_capture_failed:" + photoError);
            require(observer.isSpectator() && observer.isAlive() && observer.connection.getConnection().isConnected(),
                    "observer_must_stay_connected_in_spectator");
            peer.requireConnected();
            if (owner != null) require(owner.isAlive() && owner.serverLevel() == level && owner.mayBuild()
                    && !owner.hasPermissions(2) && owner.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                    && owner.connection.getConnection().isMemoryConnection(), "commissioner_must_stay_in_survival");
            switch (stage) {
                case "joining" -> {
                    owner = peer.joinedPlayer();
                    if (owner != null && (naturalHunt() || wheatOnly)) owner.setInvulnerable(true);
                    if (owner != null && prior == null) setup();
                    else if (owner != null) prepareResume();
                }
                case "loading_workers" -> {
                    activateObserver();
                    resumeSetup();
                }
                case "loading_camp" -> {
                    activateObserver();
                    if (campReady() && campStands.stream().allMatch(pos -> safeStand(pos) && readyAt(pos))) {
                        spawnTeam(campStands);
                    }
                }
                case "starting_workers" -> {
                    if (team.stream().allMatch(worker -> worker.maid().tickCount >= (modelChoosesTeam() ? 200 : 2)
                            && readyAt(worker.maid().blockPosition()))) createGroup();
                }
                case "resume_group" -> {
                    var reply = peer.take(request);
                    if (reply == null) break;
                    require(reply.status() == Status.OK, "resume_group_list_failed");
                    var matches = reply.groups().stream().filter(candidate ->
                            (prior.group() == null || prior.group().equals(candidate.id()))
                            && candidate.members().size() == team.size() + 1
                            && candidate.members().getFirst().actor().equals(Actor.player(owner.getUUID()))
                            && team.stream().allMatch(worker -> candidate.member(worker.actor()) != null
                                && owner.getUUID().equals(candidate.member(worker.actor()).owner()))).toList();
                    require(matches.size() == 1 && !reply.more(), "resume_group_membership_missing_or_ambiguous");
                    group = matches.getFirst();
                    request = UUID.randomUUID();
                    peer.send(new Request(request, Action.HISTORY, group.id(), prior.order().sequence() + 1, "", List.of()));
                    enter("resume_history", 30);
                }
                case "resume_history" -> {
                    var reply = peer.take(request);
                    if (reply == null) break;
                    require(reply.status() == Status.OK && reply.messages().contains(prior.order())
                            && prior.order().sender().equals(Actor.player(owner.getUUID())), "resume_original_message_missing");
                    resumeOrder();
                }
                case "creating_group" -> {
                    var reply = peer.take(request);
                    if (reply == null) break;
                    require(reply.status() == Status.OK && reply.groups().size() == 1, "group_create_failed");
                    group = reply.groups().getFirst();
                    require(group.members().size() == 4 && group.member(Actor.player(owner.getUUID())) != null
                            && group.member(Actor.player(observer.getUUID())) == null
                            && team.stream().allMatch(worker -> group.member(worker.actor()) != null
                                && owner.getUUID().equals(group.member(worker.actor()).owner())), "wrong_group_members");
                    send(Action.SCHEDULING, "");
                    enter("reading_scheduling", 15);
                }
                case "reading_scheduling" -> {
                    var reply = peer.take(request);
                    if (reply == null) break;
                    require(reply.status() == Status.OK && reply.scheduling() != null, "group_scheduling_unavailable");
                    var previous = reply.scheduling();
                    scheduling = new Scheduling(previous.opening(), Math.max(1, previous.playerRounds()),
                            previous.autonomousRounds());
                    request = UUID.randomUUID();
                    peer.send(new Request(request, Action.UPDATE_SCHEDULING, group.id(), 0, "", List.of(),
                            previous, scheduling));
                    enter("setting_scheduling", 15);
                }
                case "setting_scheduling" -> {
                    var reply = peer.take(request);
                    if (reply == null) break;
                    require(reply.status() == Status.OK && scheduling.equals(reply.scheduling()),
                            "group_player_scheduling_not_enabled");
                    seedIsolatedSponsor();
                    submitOrder();
                }
                case "submitting" -> {
                    if (orderNotice == null) orderNotice = peer.takeTeamNotice();
                    var reply = peer.take(request);
                    if (reply != null) {
                        require(reply.status() == Status.OK && reply.messages().size() == 1, "normal_group_send_failed");
                        order = reply.messages().getFirst();
                        require(order.sender().equals(Actor.player(owner.getUUID())) && order.text().equals(orderText),
                                "order_transcript_mismatch");
                    }
                    if (order == null || orderNotice == null) break;
                    require("message.huhutalk.team.accepted".equals(orderNotice.key()), "formal_order_notice_" + orderNotice.key());
                    status = GroupTeamDelegation.teamStatus(owner, group.id());
                    require(status != null && wanted.equals(status.requested()), "formal_order_not_bound");
                    require(orderNotice.arguments().equals(List.of(status.order().toString())), "commission_receipt_order_mismatch");
                    boolean soloPlan = status.audit().stream().anyMatch(row -> "solo_accepted".equals(row.phase()));
                    require(status.audit().stream().filter(row -> "admission".equals(row.phase())
                                    && row.maid() != null && ("ready".equals(row.detail()) || row.detail().startsWith("queued:")))
                            .map(GroupTeamDelegation.Audit::maid).distinct().count() == (soloPlan ? 1 : team.size()),
                            "three_commission_admissions_unproven");
                    if (modelChoosesTeam()) {
                        require(status.audit().stream().anyMatch(row -> ("collaboration_suggested".equals(row.phase()) || "solo_accepted".equals(row.phase()))
                                && Long.toString(order.sequence()).equals(row.request()) && !row.detail().isBlank()),
                                "group_model_plan_missing");
                    } else require(status.audit().stream().anyMatch(row -> "deadline".equals(row.phase())
                            && Long.parseLong(row.detail()) - row.tick() == ((workSeconds() + 59L) / 60) * 1200),
                            "commission_deadline_not_persisted");
                    if (accounting == null) beginObservation();
                    else enter("planner_accounting", 180);
                    snapshot("order-accepted.json");
                    passed.put("formal-order", List.of("order-accepted.json"));
                }
                case "planner_accounting" -> {
                    status = GroupTeamDelegation.teamStatus(owner, group.id());
                    if (accounting.tick(group.id(), order.sequence(), status)) {
                        accounting.close();
                        report(passed, stage, null);
                        done = true;
                        return;
                    }
                    require(System.nanoTime() < deadline, "timeout_planner_accounting");
                    return;
                }
                case "working" -> observe();
                case "history" -> verifyHistory();
                default -> throw new IllegalStateException("unexpected_fixture_stage:" + stage);
            }
            if (done) return;
            if (camp != null && (stage.equals("loading_camp") || stage.equals("loading_workers")
                    || stage.equals("starting_workers")) && level.getGameTime() >= nextActivationSample) {
                nextActivationSample = level.getGameTime() + 20;
                recordActivation();
            }
            if (level.getGameTime() >= nextSample) {
                nextSample = level.getGameTime() + 100;
                recordCultivation();
                snapshot("progress.json");
            }
            require(System.nanoTime() < deadline, "timeout_" + stage);
        }

        private void beginObservation() {
            if (wheatOnly && "1".equals(System.getenv("HUHUTALK_FREE_TEAM_FAST_CROPS"))) {
                level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(300, server);
            }
            workBudgetSeconds = workSeconds();
            workStartedTick = level.getGameTime();
            workStartedNanos = System.nanoTime();
            enter("working", workBudgetSeconds);
        }


        private void seedIsolatedSponsor() throws IOException {
            String config = System.getenv("HUHUTALK_TEAM_SPONSOR_CONFIG");
            if (!modelChoosesTeam() || config == null) return;
            var key = com.google.gson.JsonParser.parseString(Files.readString(java.nio.file.Path.of(config)))
                    .getAsJsonObject().getAsJsonObject("aliyun").get("secret_key").getAsString();
            var location = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("huhutalk-group-payments");
            com.huhutalk.core.social.GroupChatScheduler.stop(server);
            var auth = new GroupPaymentService.Authority() {
                public java.util.Optional<UUID> credentialOwner(Object peer) { return peer == owner ? java.util.Optional.of(owner.getUUID()) : java.util.Optional.empty(); }
                public boolean maySponsor(UUID room, UUID payer) { return group.id().equals(room) && owner.getUUID().equals(payer); }
                public boolean maySend(com.huhutalk.core.social.GroupDialogueScheduler.Request request, GroupPaymentService.Stage stage, UUID maid) { return false; }
            };
            try (var service = GroupPaymentService.open(location, auth, java.time.Clock.systemUTC())) {
                service.set(owner, GroupPaymentService.Slot.LLM, "dashscope-llm", key);
                service.enableSponsor(owner, group.id(), 2);
            }
        }

        private void submitOrder() {
            if (TeamPlannerAccountingLocalScenario.enabled()) {
                wanted = Map.of("minecraft:echo_shard", 1);
            } else if (modelChoosesTeam() && "small".equals(System.getenv("HUHUTALK_FREE_TEAM_ORDER_CASE"))) {
                wanted = Map.of("minecraft:milk_bucket", 1);
            }
            orderText = (modelChoosesTeam() ? "请帮我收集" : "【不限感知】" + (workSeconds() + 59) / 60 + "分钟：")
                    + wanted.entrySet().stream().sorted(Map.Entry.comparingByKey())
                            .map(row -> row.getKey() + " x" + row.getValue())
                            .collect(java.util.stream.Collectors.joining("、"));
            if (modelChoosesTeam()) {
                orderText = wanted.size() == 1 ? "请帮我收集1桶牛奶" : "请帮我收集10个小麦、1桶牛奶、1颗钻石和3个皮革";
            }
            if (naturalHunt()) orderText += "；过程：请自行制作武器，猎取骷髅的骨头做骨粉给小麦施肥";
            send(Action.SEND, orderText);
            enter("submitting", modelChoosesTeam() ? 120 : 30);
        }

        private void prepareResume() throws IOException {
            require(owner.getUUID().equals(prior.owner()), "resume_owner_uuid_mismatch");
            var coordinates = input("natural-world.json").get("camp").getAsString().split(",\\s*");
            camp = new BlockPos(Integer.parseInt(coordinates[0]), Integer.parseInt(coordinates[1]),
                    Integer.parseInt(coordinates[2]));
            activateCamp();
            enter("loading_workers", 45);
        }

        private void resumeSetup() throws IOException {
            var restored = new ArrayList<Worker>();
            for (var saved : prior.workers()) {
                var initial = original.workers().stream().filter(worker -> worker.actor().equals(saved.actor())).findFirst();
                require(initial.isPresent() && initial.get().before().equals(saved.before())
                        && saved.before().entity().equals(saved.now().entity())
                        && level.dimension().location().toString().equals(saved.now().position().dimension()),
                        "resume_worker_checkpoint_mismatch/" + saved.actor().id());
                var entity = level.getEntity(saved.before().entity());
                if (entity == null || !level.isPositionEntityTicking(entity.blockPosition()) || entity.tickCount < 2) {
                    resumeChunks.computeIfAbsent(saved.before().entity(), id -> {
                        var position = saved.now().position().position();
                        var chunk = entity == null ? new ChunkPos(new BlockPos(position.x(), position.y(), position.z()))
                                : entity.chunkPosition();
                        level.getChunkSource().addRegionTicket(RESUME_WORKER, chunk, ENTITY_TICKET_DISTANCE, id);
                        return chunk;
                    });
                    continue;
                }
                require(entity instanceof EntityMaid, "resume_worker_type_mismatch");
                if (entity instanceof EntityMaid maid) {
                    require(maid.isAlive() && maid.isOwnedBy(owner) && saved.watchEquipped()
                            && PhoneHelper.getPhoneTier(maid) == MaidPhoneTier.WATCH
                            && maid instanceof com.huhutalk.common.StableIdProvider identity
                            && saved.actor().id().toString().equals(identity.getStableId())
                            && MaidStableIdHelper.findMaid(server, identity.getStableId()) == maid,
                            "resume_worker_identity_mismatch/" + saved.before().entity());
                    restored.add(new Worker(maid, saved.actor(), saved.before()));
                }
            }
            if (restored.size() != prior.workers().size() || !campReady()) return;
            team.addAll(restored);
            var worldFacts = input("natural-world.json");
            worldFacts.add("resume", input("origin.json"));
            worldFacts.addProperty("save", world(server).toString());
            write("natural-world.json", worldFacts);
            recordActivation();
            snapshot("before.json");
            passed.put("natural-world", List.of("natural-world.json"));
            passed.put("three-maids", List.of("before.json", "resume-input/before.json"));
            passed.put("spectator", List.of("camp-activation.json", "before.json"));
            rememberWorkerTicks();
            request = UUID.randomUUID();
            peer.send(new Request(request, Action.LIST, null, 0, "", List.of()));
            enter("resume_group", 30);
        }

        private net.minecraft.nbt.CompoundTag diskLedger() throws IOException {
            return NbtIo.readCompressed(world(server).resolve("data/huhutalk_team_delegations.dat"),
                    NbtAccounter.create(64L * 1024 * 1024)).getCompound("data");
        }

        private int diskOrderBytes() throws IOException {
            var ledger = diskLedger();
            require(ledger.getInt("order_format") == 1, "resume_order_format_not_versioned");
            var rows = ledger.getList("orders", Tag.TAG_COMPOUND);
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.getCompound(i);
                if (!row.hasUUID("group") || !row.getUUID("group").equals(group.id())) continue;
                int bytes = row.getByteArray("utf8").length;
                require(bytes > 0 && bytes == row.getInt("length"), "resume_order_length_invalid");
                return bytes;
            }
            throw new IllegalStateException("resume_order_disk_row_missing");
        }

        private void resumeOrder() throws IOException {
            status = GroupTeamDelegation.teamStatus(owner, group.id());
            var checkpoint = prior.teamStatus();
            threeAtOnce = prior.threeConcurrentAssignments();
            ownerBefore = prior.orderBaseline() == null ? originalOwnerInventory : prior.orderBaseline();
            var currentInventory = inventory(owner);
            require(currentInventory.equals(prior.ownerInventory()), "resume_owner_inventory_checkpoint_mismatch");
            if (status == null) {
                require(!earlyCargo(), "early_cargo_requires_original_order");
                var tag = diskLedger();
                var rows = tag.getList("orders", Tag.TAG_STRING);
                require(carried == null && !tag.contains("order_format") && rows.size() == 1
                        && rows.getString(0).isEmpty(), "resume_missing_order_without_legacy_empty_row");
                for (var saved : prior.workers()) {
                    var maid = worker(saved.before().entity());
                    require(backpack(maid).equals(saved.backpack()) && slot(maid.getMainHandItem()).equals(saved.mainHand()),
                            "resume_worker_inventory_checkpoint_mismatch/" + saved.before().entity());
                }
                verifyLegacyDeliveries(checkpoint);
                write("legacy-order-empty.json", Map.of("group", group.id(), "priorOrder", checkpoint.order(),
                        "legacyRows", rows.size(), "originalOwnerInventory", originalOwnerInventory,
                        "ownerInventory", currentInventory, "verifiedDeliveries", checkpoint.delivered()));
                carried = checkpoint;
            } else {
                require(status.order().equals(checkpoint.order()) && status.requested().equals(checkpoint.requested())
                        && status.delivered().equals(checkpoint.delivered())
                        && status.audit().containsAll(checkpoint.audit()), "resume_ledger_checkpoint_mismatch");
                if (prior.persistedOrderBytes() > 200_000) {
                    persistedOrderBytes = diskOrderBytes();
                    require(persistedOrderBytes >= prior.persistedOrderBytes(), "resume_long_order_disk_size_changed");
                    snapshot("long-order-reloaded.json");
                    passed.put("long-order-reloaded", List.of("long-order-reloaded.json", "resume-input/origin.json"));
                }
                snapshot("resume-loaded.json");
                passed.put("resume-loaded", List.of("resume-loaded.json", "resume-input/origin.json"));
                if (!"expired".equals(status.terminal())) {
                    wanted = status.requested();
                    order = prior.order();
                    beginObservation();
                    return;
                }
                require(!earlyCargo(), "early_cargo_requires_unexpired_order");
                require(carried == null, "resumed_replacement_order_expired");
                carried = status;
            }
            var remaining = new LinkedHashMap<String, Integer>();
            carried.requested().forEach((item, amount) -> {
                int delivered = carried.delivered().getOrDefault(item, 0);
                require(delivered >= 0 && delivered <= amount
                        && count(currentInventory, item) - count(originalOwnerInventory, item) == delivered,
                        "resume_prior_delivery_inventory_mismatch/" + item);
                if (amount > delivered) remaining.put(item, amount - delivered);
            });
            require(!remaining.isEmpty(), "resume_without_remainder");
            ownerBefore = currentInventory;
            wanted = Map.copyOf(remaining);
            status = null;
            submitOrder();
        }

        private void verifyLegacyDeliveries(GroupTeamDelegation.TeamStatus checkpoint) throws IOException {
            var evidenceIds = new LinkedHashSet<String>();
            for (var entry : checkpoint.delivered().entrySet()) {
                String item = entry.getKey();
                var deliveries = new LinkedHashSet<>(checkpoint.audit().stream()
                        .filter(row -> "native_receipt".equals(row.phase()) && "delivery".equals(row.request()))
                        .filter(row -> item.equals(JsonParser.parseString(row.detail()).getAsJsonObject()
                                .get("item").getAsString())).toList());
                String name = item.substring(item.indexOf(':') + 1);
                var first = input(name + "-first-delivered.json");
                var firstReceipt = JSON.fromJson(first.get("receipt"), GroupTeamDelegation.Audit.class);
                require(count(List.of(JSON.fromJson(first.get("ownerBefore"), Slot[].class)), item)
                            == count(originalOwnerInventory, item)
                        && count(List.of(JSON.fromJson(first.get("ownerNow"), Slot[].class)), item)
                            - count(originalOwnerInventory, item) >= JsonParser.parseString(firstReceipt.detail())
                                .getAsJsonObject().get("transferred").getAsInt(), "resume_first_delivery_mismatch/" + item);
                deliveries.add(firstReceipt);
                if (entry.getValue().equals(checkpoint.requested().get(item))) {
                    var last = input(name + "-final-net-gain.json");
                    require(count(List.of(JSON.fromJson(last.get("ownerNow"), Slot[].class)), item)
                                - count(originalOwnerInventory, item) == entry.getValue(), "resume_final_delivery_mismatch/" + item);
                    deliveries.add(JSON.fromJson(last.get("receipt"), GroupTeamDelegation.Audit.class));
                }
                int transferred = 0;
                for (var row : deliveries) {
                    var detail = JsonParser.parseString(row.detail()).getAsJsonObject();
                    int moved = detail.get("transferred").getAsInt();
                    var ids = detail.getAsJsonArray("evidence_ids");
                    require("native_receipt".equals(row.phase()) && "delivery".equals(row.request())
                            && item.equals(detail.get("item").getAsString())
                            && team.stream().anyMatch(member -> member.maid().getUUID().equals(row.maid()))
                            && row.tick() <= prior.tick() && moved > 0 && !ids.isEmpty()
                            && detail.get("goal_id").getAsString().startsWith("team/" + checkpoint.order() + "/")
                            && detail.get("distance_squared").getAsDouble() <= 9,
                            "resume_invalid_delivery_receipt/" + item);
                    for (var id : ids) require(evidenceIds.add(id.getAsString()), "resume_duplicate_delivery_evidence");
                    transferred += moved;
                }
                require(transferred == entry.getValue(), "resume_native_delivery_count_mismatch/" + item);
                verifiedLegacyReceipts.addAll(deliveries);
            }
        }

        private void setup() throws IOException {
            clearLoginKit(owner);
            clearLoginKit(observer);
            camp = findCamp();
            require(camp != null, "no_natural_camp_with_three_walkable_stands");
            campStands = spawnStands(camp);
            require(campStands.size() == 3, "no_three_walkable_camp_stands");
            var worldFacts = new LinkedHashMap<String, Object>(Map.of("seed", Long.toString(level.getSeed()), "save", world(server).toString(),
                    "generator", level.getChunkSource().getGenerator().getClass().getName(), "camp", camp.toShortString(),
                    "campSelection", campEnvironment(), "naturalSpawn", level.getSharedSpawnPos().toShortString(),
                    "campBiome", level.getBiome(camp).unwrapKey().orElseThrow().location().toString()));
            if ("plains".equals(campEnvironment())) {
                worldFacts.put("surfaceBiome", level.getBiome(camp.below()).unwrapKey().orElseThrow().location().toString());
            }
            if (wheatOnly) level.setDayTime(14000);
            worldFacts.put("dayTime", level.getDayTime());
            worldFacts.put("difficulty", level.getDifficulty().getKey());
            worldFacts.put("mobSpawning", level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING));
            if (village != null) worldFacts.put("villageStructure", village.toShortString());
            write("natural-world.json", worldFacts);
            passed.put("natural-world", "plains".equals(campEnvironment())
                    ? List.of("natural-world.json", "camp-search.json") : List.of("natural-world.json"));
            if (TeamPlannerAccountingLocalScenario.enabled()) preparePlannerFooting();
            activateCamp();
            require(owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone_insert_failed");
            ownerBefore = inventory(owner);
            enter("loading_camp", 30);
        }

        private void preparePlannerFooting() throws IOException {
            require(world(server).equals(naturalWorld()) && owner.serverLevel() == level
                    && observer.serverLevel() == level, "planner_footing_requires_isolated_world");
            String campBiome = level.getBiome(camp).unwrapKey().orElseThrow().location().toString();
            int radius = 19;
            BlockPos min = camp.offset(-radius, -1, -radius);
            BlockPos max = camp.offset(radius, 4, radius);
            require(!level.isOutsideBuildHeight(min) && !level.isOutsideBuildHeight(max)
                    && level.getWorldBorder().isWithinBounds(min) && level.getWorldBorder().isWithinBounds(max),
                    "planner_footing_out_of_bounds");
            for (int chunkX = min.getX() >> 4; chunkX <= max.getX() >> 4; chunkX++) {
                for (int chunkZ = min.getZ() >> 4; chunkZ <= max.getZ() >> 4; chunkZ++) {
                    level.getChunk(chunkX, chunkZ);
                }
            }
            var stone = Blocks.STONE.defaultBlockState();
            var air = Blocks.AIR.defaultBlockState();
            var lamp = Blocks.SEA_LANTERN.defaultBlockState();
            for (int x = -radius; x <= radius; x++) {
                for (int z = -radius; z <= radius; z++) {
                    BlockPos feet = camp.offset(x, 0, z);
                    boolean edge = Math.abs(x) == radius || Math.abs(z) == radius;
                    level.setBlock(feet.below(), stone, Block.UPDATE_CLIENTS);
                    // The roof keeps snow off the floor. Embedded lights keep the interior lit.
                    level.setBlock(feet.above(4), x % 6 == 0 && z % 6 == 0 ? lamp : stone, Block.UPDATE_CLIENTS);
                    for (int y = 0; y < 4; y++) {
                        level.setBlock(feet.above(y), edge ? stone : air, Block.UPDATE_CLIENTS);
                    }
                }
            }
            int verifiedColumns = 0;
            for (BlockPos feet : BlockPos.betweenClosed(camp.offset(1 - radius, 0, 1 - radius),
                    camp.offset(radius - 1, 0, radius - 1))) {
                require(level.getBlockState(feet.below()).is(Blocks.STONE) && safeStand(feet),
                        "planner_footing_unsafe_column/" + feet.toShortString());
                for (int y = 0; y < 4; y++) {
                    require(level.isEmptyBlock(feet.above(y)) && level.getFluidState(feet.above(y)).isEmpty(),
                            "planner_footing_blocked_headroom/" + feet.above(y).toShortString());
                }
                verifiedColumns++;
            }
            campStands = List.of(camp.east(2), camp.west(2), camp.south(2));
            write("planner-footing-fixture.json", Map.of("min", min.toShortString(), "max", max.toShortString(),
                    "naturalCampBiome", campBiome, "floorBlock", "minecraft:stone",
                    "clearAirBlocksHigh", 4, "verifiedDrySafeColumns", verifiedColumns,
                    "workerStands", campStands.stream().map(BlockPos::toShortString).toList()));
        }

        private void spawnTeam(List<BlockPos> positions) throws IOException {
            var policy = SpaceService.socialPolicy(server);
            var permission = new SocialPolicyStore.ActivityPermissions(true, true);
            policy.setWorld(policy.world().withActivity(SocialPolicyStore.Activity.ACTIVE)
                    .withFreeWorld(true).withActivityPermissions(permission));
            if (TeamPlannerAccountingLocalScenario.enabled()) {
                accounting = new TeamPlannerAccountingLocalScenario(owner, policy, output());
            }
            for (int i = 0; i < positions.size(); i++) team.add(spawn(positions.get(i), i + 1, policy, permission));
            if (accounting != null) accounting.enable(team.stream().map(Worker::maid).toList());
            if (wheatOnly) {
                var bag = team.getFirst().maid().getAvailableBackpackInv();
                require(bag.insertItem(5, new ItemStack(Items.WHEAT_SEEDS, 10), false).isEmpty()
                        && bag.insertItem(6, new ItemStack(Items.BUCKET), false).isEmpty(), "farm_supplies_did_not_fit");
            }
            enter("starting_workers", 30);
        }

        private void createGroup() throws IOException {
            recordActivation();
            rememberWorkerTicks();
            if (naturalHunt()) {
                require(team.stream().allMatch(worker -> cleanHuntStart(worker.maid())), "starting_weapon_or_fertilizer");
                require(inventory(owner).stream().noneMatch(row -> BONE.equals(row.item()) || BONE_MEAL.equals(row.item())),
                        "starting_player_fertilizer");
            }
            snapshot("before.json");
            passed.put("three-maids", List.of("camp-activation.json", "before.json"));
            passed.put("spectator", List.of("camp-activation.json", "before.json"));
            request = UUID.randomUUID();
            peer.send(new Request(request, Action.CREATE, null, 0, "Free Night Team",
                    team.stream().map(Worker::actor).toList()));
            enter("creating_group", 30);
        }

        private Worker spawn(BlockPos feet, int number, SocialPolicyStore policy,
                             SocialPolicyStore.ActivityPermissions permission) throws IOException {
            var maid = new EntityMaid(level);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal("Team maid " + number));
            maid.setCustomNameVisible(true);
            maid.setModelId("geckolib:winefox");
            var stand = Vec3.atBottomCenterOf(feet);
            maid.setPos(stand.x, stand.y, stand.z);
            maid.setTask(TaskManager.getIdleTask());
            maid.setHomeModeEnable(false);
            maid.setMaidBackpackType(new BigBackpack());
            var bag = maid.getAvailableBackpackInv();
            require(bag.getSlots() == 36 && backpack(maid).isEmpty(), "unexpected_starting_backpack");
            if (naturalHunt()) {
                require(cleanHuntStart(maid), "unexpected_initial_maid_equipment");
            } else {
                var tools = List.of(Items.WOODEN_PICKAXE, Items.WOODEN_AXE, Items.WOODEN_SHOVEL,
                        Items.WOODEN_HOE, Items.WOODEN_SWORD);
                for (int i = 0; i < tools.size(); i++) require(bag.insertItem(i, new ItemStack(tools.get(i)), false).isEmpty(),
                        "tool_did_not_fit");
            }
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            var ai = maid.getAiChatManager();
            ai.llmSite = accounting == null ? "deepseek" : TeamPlannerAccountingLocalScenario.SITE;
            ai.llmModel = accounting == null ? MODEL : TeamPlannerAccountingLocalScenario.MODEL;
            ai.chatLanguage = "zh_cn";
            ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            require(level.addFreshEntity(maid), "maid_spawn_failed");
            if (accounting == null) require(ai.getLLMSite() instanceof LLMOpenAISite site && official(site)
                    && MaidSocialModel.directDecision(maid).isPresent(), "official_model_unavailable");
            var id = UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid));
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), id.toString());
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(permission));
            require(PhoneHelper.getPhoneTier(maid) == MaidPhoneTier.WATCH, "maid_watch_not_equipped");
            require(permission.equals(policy.activityPermissions(scope)), "maid_group_activity_permission_not_enabled");
            return new Worker(maid, Actor.maid(id), MaidSpacePublishing.observeGroupActivity(maid));
        }

        private void observe() throws IOException {
            status = GroupTeamDelegation.teamStatus(owner, group.id());
            require(status != null && wanted.equals(status.requested()), "formal_order_not_bound");
            require(status.modelCalls() <= status.modelLimit(), "formal_team_budget_exceeded");
            if (modelChoosesTeam()) {
                long workers = status.audit().stream().filter(row -> "native_receipt".equals(row.phase())
                        && row.maid() != null).map(GroupTeamDelegation.Audit::maid).distinct().count();
                if (workers > 0 || !status.assignments().isEmpty()) write("plan-start.json", status);
                if (workers >= (wanted.size() == 1 ? 1 : 2)) {
                    finish();
                    return;
                }
            }
            if (earlyCargo()) {
                observeEarlyCargo();
                return;
            }
            if (carried != null && persistedOrderBytes == 0
                    && JSON.toJson(status).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 200_000) {
                server.saveEverything(true, true, true);
                persistedOrderBytes = diskOrderBytes();
                require(persistedOrderBytes > 200_000, "long_order_checkpoint_too_short");
                snapshot("long-order-saved.json");
                passed.put("long-order-saved", List.of("long-order-saved.json"));
            }
            if (naturalHunt()) collectHuntReceipts();
            recordCargoMilestones();
            recordMiningMilestones();
            var active = status.assignments();
            threeAtOnce |= active.size() == 3;
            if (!passed.containsKey("team-started") && (wheatOnly ? !active.isEmpty() : active.size() == team.size())
                    && team.stream().allMatch(worker -> {
                        var maid = worker.maid();
                        return maid.isAlive() && level.isPositionEntityTicking(maid.blockPosition())
                                && maid.tickCount > initialWorkerTicks.get(maid.getUUID())
                                && (wheatOnly || active.stream().anyMatch(assignment -> assignment.maid().equals(maid.getUUID())));
                    })) {
                snapshot("team-started.json");
                passed.put("team-started", List.of("team-started.json", "camp-activation.json"));
                releaseStartupTickets();
            }
            var pendingCargoPhoto = cargoPhotos.entrySet().stream().filter(entry -> !hasPhoto(entry.getKey()))
                    .findFirst().orElse(null);
            var pendingMiningPhoto = miningMilestones.entrySet().stream().filter(entry -> !hasPhoto(entry.getKey() + ".png"))
                    .findFirst().orElse(null);
            if (pendingCargoPhoto != null) {
                pose(pendingCargoPhoto.getKey(), worker(pendingCargoPhoto.getValue()));
            } else if (pendingMiningPhoto != null) {
                pose(pendingMiningPhoto.getKey() + ".png", worker(pendingMiningPhoto.getValue().maid()));
            } else if (!hasPhoto("assignment.png") && (wheatOnly ? !active.isEmpty() : active.size() == 3)) {
                pose("assignment.png", worker(active.getFirst().maid()));
            } else if (hasPhoto("assignment.png") && !hasPhoto("work.png") && !active.isEmpty()) {
                var latest = status.audit().stream().filter(row -> "native_receipt".equals(row.phase())
                        && !row.request().startsWith("intent/")
                        && active.stream().anyMatch(a -> a.maid().equals(row.maid()))).reduce((a, b) -> b).orElse(null);
                if (latest != null) pose("work.png", worker(latest.maid()));
            }
            if (status.terminal().isEmpty() || !status.announced()) return;
            require("completed".equals(status.terminal()), "team_ended_" + status.terminal());
            if (!wheatOnly) require(threeAtOnce && observedAudit().stream().filter(row -> "delivered".equals(row.phase())
                            || verifiedLegacyReceipts.contains(row))
                    .map(GroupTeamDelegation.Audit::maid).distinct().count() == 3, "three_worker_deliveries_unproven");
            var sent = status.audit().stream().filter(row -> "plan_sent".equals(row.phase())
                    || "choice_sent".equals(row.phase())).toList();
            require(sent.size() == status.modelCalls() && sent.stream().allMatch(row -> MODEL.equals(row.model())
                    && "deepseek".equals(row.provider())), "model_dispatch_evidence_mismatch");
            require(wanted.equals(status.delivered()), "ledger_delivery_mismatch");
            recordCultivation();
            if (wheatOnly) require(passed.containsKey("cultivation"), "native_wheat_harvest_or_delivery_unproven");
            else recordAnimalEvidence();
            var after = inventory(owner);
            require(wanted.entrySet().stream().allMatch(row -> count(after, row.getKey()) - count(ownerBefore, row.getKey())
                    == row.getValue()), "native_delivery_inventory_mismatch");
            if (carried != null) {
                var initial = originalOwnerInventory;
                require(carried.requested().entrySet().stream().allMatch(row ->
                        count(after, row.getKey()) - count(initial, row.getKey()) == row.getValue()),
                        "resume_combined_delivery_inventory_mismatch");
            }
            if (cargoPhotos.keySet().stream().anyMatch(name -> !hasPhoto(name))
                    || miningMilestones.keySet().stream().anyMatch(name -> !hasPhoto(name + ".png"))) return;
            if (wanted.containsKey("minecraft:diamond")) verifyDiamondDelivery();
            require(cargoPhotos.size() == wanted.size() * 3, "cargo_milestone_missing");
            require(team.stream().allMatch(worker -> worker.maid().distanceToSqr(owner) <= 16
                    && DiamondCoopAcceptanceDriver.sameJob(worker.original(),
                        MaidSpacePublishing.observeGroupActivity(worker.maid()))), "maids_not_restored_at_camp");
            if (prior == null) require(hasPhoto("assignment.png") && hasPhoto("work.png"), "assignment_or_work_photo_missing");
            var inventoryReceipt = new LinkedHashMap<String, Object>();
            inventoryReceipt.put("before", ownerBefore);
            inventoryReceipt.put("after", after);
            inventoryReceipt.put("delivered", status.delivered());
            if (carried != null) {
                inventoryReceipt.put("originalBefore", originalOwnerInventory);
                inventoryReceipt.put("priorVerifiedDeliveries", carried.delivered());
                inventoryReceipt.put("combinedNetGain", carried.requested());
            }
            write("inventory-receipt.json", inventoryReceipt);
            snapshot("restored.json");
            write("team-audit.json", status);
            if (naturalHunt()) {
                require(count(after, BONE) == count(ownerBefore, BONE)
                        && count(after, BONE_MEAL) == count(ownerBefore, BONE_MEAL), "unexpected_fertilizer_delivery");
                require(recordNaturalHunt(), "natural_hunt_fertilizer_chain_unproven");
                passed.put(NATURAL_HUNT, List.of("before.json", "natural-world.json", "natural-hunt.json",
                        "inventory-receipt.json", "team-audit.json"));
            }
            if (prior == null) passed.put("collaboration", List.of("team-audit.json", "assignment.png", "work.png"));
            else passed.put("collaboration", List.of(passed.containsKey("resume-loaded") ? "resume-loaded.json"
                    : "legacy-order-empty.json", "team-audit.json", "before.json"));
            var deliveryEvidence = new ArrayList<>(List.of("inventory-receipt.json", "team-audit.json"));
            deliveryEvidence.addAll(wheatOnly ? List.of("cultivation.json") : List.of("animals.json", "mining.json"));
            for (String photoName : cargoPhotos.keySet()) {
                deliveryEvidence.add(photoName);
                deliveryEvidence.add(photoName.replace(".png", ".json"));
            }
            for (String milestone : miningMilestones.keySet()) {
                deliveryEvidence.add(milestone + ".png");
                deliveryEvidence.add(milestone + ".json");
            }
            passed.put("delivery", deliveryEvidence);
            pose("return.png", team.getFirst().maid());
            send(Action.HISTORY, "");
            enter("history", 15);
        }

        private void observeEarlyCargo() throws IOException {
            require(status.order().equals(prior.teamStatus().order()), "early_cargo_order_changed");
            if (cargoWorker == null) {
                require(status.terminal().isEmpty(), "early_cargo_order_closed_before_send");
                for (var assignment : status.assignments()) {
                    if (!LEATHER.equals(assignment.item())) continue;
                    var maid = worker(assignment.maid());
                    if (owner.distanceToSqr(maid) <= 9 || !level.isPositionEntityTicking(maid.blockPosition())) continue;
                    int due = GroupTeamDelegation.earlyCargoLimit(owner, maid, status.order(), assignment.goal(), LEATHER);
                    if (due <= 0) continue;
                    var pickups = status.audit().stream().filter(row -> maid.getUUID().equals(row.maid())
                            && "native_receipt".equals(row.phase()) && "hunt_pickup".equals(row.request()))
                            .filter(row -> {
                                var detail = JsonParser.parseString(row.detail()).getAsJsonObject();
                                return LEATHER.equals(detail.get("item").getAsString())
                                        && detail.get("inventory_gain").getAsInt() > 0
                                        && detail.get("inventory_gain").getAsInt()
                                            == detail.get("initial").getAsInt() - detail.get("remaining").getAsInt();
                            }).toList();
                    if (pickups.isEmpty()) continue;
                    cargoWorker = team.stream().filter(candidate -> candidate.maid() == maid).findFirst().orElseThrow();
                    cargoAssignment = assignment;
                    cargoDue = due;
                    cargoMaidBefore = backpack(maid);
                    cargoOwnerBefore = inventory(owner);
                    cargoSentFrom = maid.blockPosition();
                    cargoDeliveredBefore = status.delivered().getOrDefault(LEATHER, 0);
                    String text = "先把皮革发给我";
                    peer.sendPayload(new C2SMaidChatPacket(cargoWorker.actor().id().toString(), text,
                            false, false, null, UUID.randomUUID()));
                    write("early-cargo-request.json", Map.of("order", status.order(), "assignment", assignment,
                            "playerBefore", cargoOwnerBefore, "maidBefore", cargoMaidBefore, "maidFeet", cargoSentFrom,
                            "camp", camp, "netCargoDue", due, "pickups", pickups,
                            "entrance", "C2SMaidChatPacket", "text", text));
                    break;
                }
                return;
            }
            var maid = cargoWorker.maid();
            String stableId = cargoWorker.actor().id().toString();
            for (var bubble = cargoBubbles.poll(); bubble != null; bubble = cargoBubbles.poll()) {
                if (!stableId.equals(bubble.stableId()) || !com.huhutalk.phone.ItemTransfer.isIronReturn(bubble.transferId())) continue;
                if (cargoTransfer != null) {
                    require(cargoTransfer.equals(bubble.transferId()), "early_cargo_duplicate_document");
                    continue;
                }
                require(bubble.pending() > 0 && bubble.previews().stream().allMatch(preview -> LEATHER.equals(preview.itemId)),
                        "early_cargo_wrong_attachment");
                cargoSent = bubble.previews().stream().mapToInt(preview -> preview.count).sum();
                cargoQueuedAt = maid.blockPosition();
                var maidAfter = backpack(maid);
                require(cargoSent > 0 && cargoSent <= cargoDue
                        && count(cargoMaidBefore, LEATHER) - count(maidAfter, LEATHER) == cargoSent
                        && count(inventory(owner), LEATHER) == count(cargoOwnerBefore, LEATHER)
                        && status.delivered().getOrDefault(LEATHER, 0) == cargoDeliveredBefore
                        && owner.distanceToSqr(maid) > 9, "early_cargo_queue_delta_mismatch");
                cargoTransfer = bubble.transferId();
                write("early-cargo-queued.json", Map.of("order", status.order(), "transfer", cargoTransfer,
                        "maidAfter", maidAfter, "playerBeforeClaim", inventory(owner), "maidFeet", cargoQueuedAt,
                        "deliveredBeforeClaim", status.delivered(), "quantity", cargoSent));
                peer.sendPayload(new C2SClaimTransferPacket(stableId, cargoTransfer));
            }
            for (var ack = cargoClaims.poll(); ack != null; ack = cargoClaims.poll()) {
                if (!stableId.equals(ack.stableId()) || !ack.transferId().equals(cargoTransfer)) continue;
                require(ack.pending() == 0, "early_cargo_claim_incomplete");
                cargoClaimAcks++;
                if (cargoClaimAcks == 1) peer.sendPayload(new C2SClaimTransferPacket(stableId, cargoTransfer));
            }
            if (cargoClaimAcks < 2) return;
            var accounts = status.audit().stream().filter(row -> "cargo_claim".equals(row.request())
                    && row.detail().contains(cargoTransfer)).toList();
            if (accounts.isEmpty()) return;
            require(accounts.size() == 1 && maid.getUUID().equals(accounts.getFirst().maid()),
                    "early_cargo_duplicate_credit");
            if (!passed.containsKey("early-cargo-claimed")) {
                require(count(inventory(owner), LEATHER) - count(cargoOwnerBefore, LEATHER) == cargoSent
                        && status.delivered().getOrDefault(LEATHER, 0) == cargoDeliveredBefore + cargoSent,
                        "early_cargo_claim_delta_mismatch");
                write("early-cargo-claimed.json", Map.of("order", status.order(), "transfer", cargoTransfer,
                        "playerBefore", cargoOwnerBefore, "playerAfter", inventory(owner), "audit", accounts.getFirst(),
                        "delivered", status.delivered(), "claimAcknowledgements", cargoClaimAcks));
                passed.put("early-cargo-claimed", List.of("early-cargo-claimed.json"));
            }
            var arrival = status.audit().stream().filter(row -> "cargo_returned".equals(row.phase())
                    && cargoTransfer.equals(row.detail()) && cargoAssignment.goal().equals(row.request())).findFirst();
            if (arrival.isEmpty()) {
                require(status.terminal().isEmpty(), "early_cargo_order_closed_before_return");
                return;
            }
            require(owner.distanceToSqr(maid) <= 9 && !cargoQueuedAt.equals(maid.blockPosition()),
                    "early_cargo_physical_return_unproven");
            write("early-cargo-return.json", Map.of("order", status.order(), "transfer", cargoTransfer,
                    "queuedAt", cargoQueuedAt, "arrival", arrival.get(), "arrivalFeet", maid.blockPosition(),
                    "ownerFeet", owner.blockPosition(), "checkpointOrder", prior.teamStatus().order()));
            passed.put(EARLY_CARGO_CHECK, List.of("resume-loaded.json", "early-cargo-request.json",
                    "early-cargo-queued.json", "early-cargo-claimed.json", "early-cargo-return.json"));
            server.saveEverything(true, true, true);
            snapshot("early-cargo-checkpoint.json");
            finish();
        }

        private List<GroupTeamDelegation.Audit> observedAudit() {
            if (carried == null) return status.audit();
            var combined = new LinkedHashSet<>(carried.audit());
            combined.addAll(verifiedLegacyReceipts);
            combined.addAll(status.audit());
            return combined.stream().sorted(Comparator.comparingLong(GroupTeamDelegation.Audit::tick)).toList();
        }

        private void recordAnimalEvidence() throws IOException {
            var audit = observedAudit();
            var candidates = audit.stream().filter(row -> "intent/animal_candidate".equals(row.request())).toList();
            var interactions = audit.stream().filter(row -> "native_receipt".equals(row.phase())
                    && !row.request().startsWith("intent/")
                    && (row.detail().contains("\"interaction\":\"milk\"")
                    || row.detail().contains("\"interaction\":\"hunt\""))).toList();
            var deliveries = audit.stream().filter(row -> "native_receipt".equals(row.phase())
                    && "delivery".equals(row.request()) && (row.detail().contains("\"item\":\"minecraft:milk_bucket\"")
                    || row.detail().contains("\"item\":\"minecraft:leather\""))).toList();
            require(candidates.stream().anyMatch(row -> row.detail().contains("decision=candidate")), "live_animal_candidate_missing");
            String milkCow = "";
            var kills = new LinkedHashMap<String, String>();
            for (var receipt : interactions) {
                var result = JsonParser.parseString(receipt.detail()).getAsJsonObject().get("result");
                if (result == null || !result.isJsonObject()) continue;
                var action = result.getAsJsonObject();
                if (!action.has("entity_uuid") || !action.has("distance")) continue;
                String id = action.get("entity_uuid").getAsString();
                require(action.get("distance").getAsDouble() <= 2.0
                        && action.has("worker_uuid"), "animal_interaction_reach_missing");
                if (action.has("milk_buckets_added")) {
                    require(action.get("milk_buckets_added").getAsInt() == 1
                            && action.get("empty_buckets_used").getAsInt() == 1
                            && action.get("milk_buckets_after").getAsInt() - action.get("milk_buckets_before").getAsInt() == 1
                            && action.get("empty_buckets_before").getAsInt() - action.get("empty_buckets_after").getAsInt() == 1
                            && action.get("animal_alive").getAsBoolean(), "native_milk_inventory_delta_missing");
                    milkCow = id;
                } else if (action.has("pickup") && action.get("killed").getAsBoolean()) {
                    kills.put(id, action.get("worker_uuid").getAsString());
                }
            }
            var sources = audit.stream().filter(row -> "native_receipt".equals(row.phase())
                    && (Set.of("hunt_pickup", "team_handoff", "craft", "delivery").contains(row.request())
                    || row.detail().contains("\"interaction\":\"craft\""))).toList();
            int leatherDelivered = traceLeather(sources, kills);
            var routes = audit.stream().filter(row -> row.request().startsWith("intent/journey_")
                    || row.request().equals("intent/route_rejected") || row.request().equals("intent/shore_result")
                    || row.request().equals("intent/passage_support") || row.request().equals("intent/handoff_result")).toList();
            write("animals.json", Map.of("candidates", candidates, "interactions", interactions, "deliveries", deliveries,
                    "sources", sources, "routes", routes, "provenLeatherDelivered", leatherDelivered));
            if (wanted.containsKey("minecraft:milk_bucket")) {
                require(!milkCow.isEmpty(), "native_milk_inventory_delta_missing");
                require(!kills.containsKey(milkCow), "milk_animal_harmed");
            }
            require(leatherDelivered == WANTED.get("minecraft:leather"), "native_leather_source_unproven");
            for (String item : List.of("minecraft:milk_bucket", "minecraft:leather")) {
                int transferred = deliveries.stream().map(row -> JsonParser.parseString(row.detail()).getAsJsonObject())
                        .filter(row -> item.equals(row.get("item").getAsString())
                                && !row.getAsJsonArray("evidence_ids").isEmpty())
                        .filter(row -> verifiedLegacyReceipts.stream().anyMatch(receipt ->
                                    row.equals(JsonParser.parseString(receipt.detail())))
                                || row.get("owner_after").getAsInt() - row.get("owner_before").getAsInt()
                                    == row.get("transferred").getAsInt())
                        .mapToInt(row -> row.get("transferred").getAsInt()).sum();
                require(transferred == WANTED.get(item), "animal_cargo_handoff_unproven");
            }
        }

        private int traceLeather(List<GroupTeamDelegation.Audit> sources, Map<String, String> kills) {
            var stock = new LinkedHashMap<UUID, Map<String, Integer>>();
            var dropBalances = new LinkedHashMap<String, Integer>();
            int delivered = 0;
            for (var receipt : sources) {
                var detail = JsonParser.parseString(receipt.detail()).getAsJsonObject();
                var worker = stock.computeIfAbsent(receipt.maid(), ignored -> new LinkedHashMap<>());
                if ("hunt_pickup".equals(receipt.request())) {
                    String hunter = kills.get(detail.get("animal_uuid").getAsString());
                    String drop = detail.get("drop_uuid").getAsString();
                    int initial = detail.get("initial").getAsInt();
                    int left = detail.get("remaining").getAsInt();
                    int gain = detail.get("inventory_gain").getAsInt();
                    require(hunter != null && hunter.equals(detail.get("hunter_uuid").getAsString())
                            && gain > 0 && left >= 0 && gain == initial - left
                            && initial == dropBalances.getOrDefault(drop, initial), "animal_drop_pickup_unproven");
                    dropBalances.put(drop, left);
                    worker.merge(detail.get("item").getAsString(), gain, Integer::sum);
                } else if ("team_handoff".equals(receipt.request())) {
                    var donor = stock.computeIfAbsent(UUID.fromString(detail.get("from").getAsString()),
                            ignored -> new LinkedHashMap<>());
                    String item = detail.get("item").getAsString();
                    int gained = consumeProven(donor, item, detail.get("count").getAsInt(),
                            detail.get("stock_before").getAsInt());
                    worker.merge(item, gained, Integer::sum);
                } else if ("delivery".equals(receipt.request())) {
                    String item = detail.get("item").getAsString();
                    if ("minecraft:leather".equals(item) && !detail.getAsJsonArray("evidence_ids").isEmpty()) {
                        delivered += consumeProven(worker, item, detail.get("transferred").getAsInt(),
                                detail.get("stock_before").getAsInt());
                    }
                } else {
                    var result = detail.has("interaction") ? detail.get("result") : detail;
                    if (result == null || !result.isJsonObject()) continue;
                    var craft = result.getAsJsonObject();
                    if (!craft.has("consumed")) continue;
                    var inputs = new LinkedHashMap<String, Integer>();
                    for (var entry : craft.getAsJsonArray("consumed")) {
                        var input = entry.getAsJsonObject();
                        inputs.merge(input.get("item").getAsString(), input.get("count").getAsInt(), Integer::sum);
                    }
                    boolean proven = !inputs.isEmpty() && craft.get("recipe").getAsString().startsWith("minecraft:");
                    for (var input : inputs.entrySet()) {
                        int before = craft.getAsJsonObject("input_stock_before").get(input.getKey()).getAsInt();
                        proven &= consumeProven(worker, input.getKey(), input.getValue(), before) == input.getValue();
                    }
                    var output = craft.getAsJsonObject("result");
                    int gain = craft.get("net_gain").getAsInt();
                    if (proven && gain == output.get("count").getAsInt()) {
                        worker.merge(output.get("id").getAsString(), gain, Integer::sum);
                    }
                }
            }
            return delivered;
        }

        private int consumeProven(Map<String, Integer> stock, String item, int used, int before) {
            int known = Math.min(before, stock.getOrDefault(item, 0));
            stock.put(item, Math.max(0, known - used));
            return Math.max(0, used - (before - known));
        }

        private void recordMiningMilestones() throws IOException {
            if (!wanted.containsKey("minecraft:diamond")) return;
            for (var row : observedAudit()) {
                if (!"native_receipt".equals(row.phase())) continue;
                String milestone;
                if (row.request().contains("/production_diamond_reached/")) {
                    milestone = "diamond-reached";
                } else if (row.request().contains("/production_craft/")
                        && row.detail().contains("\"recipe\":\"minecraft:iron_pickaxe\"")) {
                    milestone = "iron-pick-crafted";
                } else if (row.request().contains("/production_break/")) {
                    var receipt = JsonParser.parseString(row.detail()).getAsJsonObject();
                    String block = receipt.get("block_before").getAsString();
                    boolean iron = Set.of("minecraft:iron_ore", "minecraft:deepslate_iron_ore").contains(block);
                    boolean diamond = Set.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore").contains(block);
                    if (!iron && !diamond || !provesOreDrop(receipt, iron ? "minecraft:raw_iron" : "minecraft:diamond")) continue;
                    milestone = iron ? "iron-ore-mined" : "diamond-mined";
                } else {
                    continue;
                }
                if (miningMilestones.putIfAbsent(milestone, row) != null) continue;
                var maid = worker(row.maid());
                write(milestone + ".json", Map.of("receipt", row, "observedTick", level.getGameTime(),
                        "maidNow", backpack(maid), "maidPosition", maid.blockPosition().toShortString(),
                        "held", slot(maid.getMainHandItem())));
            }
        }

        private boolean provesOreDrop(com.google.gson.JsonObject receipt, String item) {
            if (!receipt.get("broken").getAsBoolean()
                    || receipt.get("block_before").equals(receipt.get("block_after"))) return false;
            for (var entry : receipt.getAsJsonObject("pickup").getAsJsonArray("entities")) {
                var drop = entry.getAsJsonObject();
                int gain = drop.get("inventory_gain").getAsInt();
                if (item.equals(drop.get("item").getAsString()) && gain > 0
                        && gain == drop.get("proven").getAsInt()
                        && gain == drop.get("initial").getAsInt() - drop.get("remaining").getAsInt()) return true;
            }
            return false;
        }

        private void verifyDiamondDelivery() {
            require(miningMilestones.containsKey("diamond-mined"), "natural_diamond_drop_unproven");
            var mined = miningMilestones.get("diamond-mined");
            require(observedAudit().stream().anyMatch(row -> {
                if (!"delivery".equals(row.request()) || row.tick() < mined.tick() || !mined.maid().equals(row.maid())) return false;
                var receipt = JsonParser.parseString(row.detail()).getAsJsonObject();
                return "minecraft:diamond".equals(receipt.get("item").getAsString())
                        && receipt.get("transferred").getAsInt() == 1
                        && receipt.get("owner_after").getAsInt() - receipt.get("owner_before").getAsInt() == 1
                        && !receipt.getAsJsonArray("evidence_ids").isEmpty();
            }), "native_diamond_delivery_unproven");
        }

        private void recordCargoMilestones() throws IOException {
            for (var row : status.audit()) {
                if ("cargo_acquired".equals(row.phase()) && wanted.containsKey(row.request())) {
                    saveCargoMilestone(row.request(), "first-acquired", row);
                } else if ("native_receipt".equals(row.phase()) && "delivery".equals(row.request())) {
                    var detail = JsonParser.parseString(row.detail()).getAsJsonObject();
                    String item = detail.get("item").getAsString();
                    if (!wanted.containsKey(item)) continue;
                    saveCargoMilestone(item, "first-delivered", row);
                    if (count(inventory(owner), item) - count(ownerBefore, item) == wanted.get(item)) {
                        var lastDelivery = status.audit().reversed().stream()
                                .filter(audit -> "native_receipt".equals(audit.phase()) && "delivery".equals(audit.request()))
                                .filter(audit -> item.equals(JsonParser.parseString(audit.detail()).getAsJsonObject()
                                        .get("item").getAsString())).findFirst().orElseThrow();
                        saveCargoMilestone(item, "final-net-gain", lastDelivery);
                    }
                }
            }
        }

        private void saveCargoMilestone(String item, String phase, GroupTeamDelegation.Audit receipt) throws IOException {
            String name = item.substring(item.indexOf(':') + 1) + "-" + phase;
            if (cargoPhotos.containsKey(name + ".png")) return;
            var maid = worker(receipt.maid());
            write(name + ".json", Map.of("receipt", receipt, "observedTick", level.getGameTime(),
                    "ownerBefore", ownerBefore, "ownerNow", inventory(owner), "maidNow", backpack(maid)));
            cargoPhotos.put(name + ".png", maid.getUUID());
        }

        private void collectHuntReceipts() {
            status.audit().stream().filter(row -> "native_receipt".equals(row.phase())
                    && row.maid() != null && !row.request().startsWith("intent/")
                    && (Set.of("craft", "equip", "hunt_pickup", "team_handoff").contains(row.request())
                        || row.detail().contains("\"interaction\":\"craft\"")
                        || row.detail().contains("\"interaction\":\"hunt\"")
                        || row.detail().contains("\"item\":\"minecraft:wheat_seeds\"")
                        || row.detail().contains("\"product\":\"minecraft:wheat\"")
                        || row.detail().contains("\"bone_meal_used\""))).forEach(huntReceipts::add);
        }

        private record HuntReceipt(GroupTeamDelegation.Audit audit, JsonObject effect) {
            UUID worker() { return audit.maid(); }
            long tick() { return audit.tick(); }
        }

        private boolean recordNaturalHunt() throws IOException {
            var nativeResults = huntReceipts.stream().filter(row -> row.detail().startsWith("{")).map(row -> {
                var detail = JsonParser.parseString(row.detail()).getAsJsonObject();
                var result = detail.has("interaction") ? detail.get("result") : detail;
                return result != null && result.isJsonObject() ? new HuntReceipt(row, result.getAsJsonObject()) : null;
            }).filter(java.util.Objects::nonNull).toList();
            var crafts = nativeResults.stream().filter(row -> row.effect().has("consumed")
                    && row.effect().get("ok").getAsBoolean() && row.effect().get("net_gain").getAsInt() > 0).toList();
            var kills = nativeResults.stream().filter(row -> row.effect().has("killed")
                    && row.effect().get("killed").getAsBoolean()
                    && "minecraft:skeleton".equals(row.effect().get("entity_type").getAsString())
                    && row.effect().get("health_before").getAsDouble() > 0
                    && row.effect().get("health_after").getAsDouble() == 0
                    && row.effect().get("distance").getAsDouble() <= 2
                    && (row.effect().get("broke").getAsBoolean()
                        || row.effect().get("damage_after").getAsInt() > row.effect().get("damage_before").getAsInt()))
                    .toList();
            for (var kill : kills) {
                String weapon = kill.effect().get("item").getAsString();
                var item = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(weapon));
                if (!item.getDefaultInstance().is(ItemTags.AXES)) continue;
                var weaponCraft = crafts.stream().filter(row -> row.worker().equals(kill.worker())
                        && row.tick() <= kill.tick() && weapon.equals(craftedItem(row))).findFirst().orElse(null);
                if (weaponCraft == null) continue;
                var equip = nativeResults.stream().filter(row -> row.worker().equals(kill.worker())
                        && row.tick() >= weaponCraft.tick() && row.tick() <= kill.tick()
                        && "equip".equals(row.audit().request()) && row.effect().get("ok").getAsBoolean()
                        && weapon.equals(row.effect().get("item").getAsString())).findFirst().orElse(null);
                if (equip == null) continue;
                var killedEntity = kill.effect().get("entity_uuid").getAsString();
                var drops = kill.effect().getAsJsonObject("pickup").getAsJsonArray("entities");
                for (var drop : drops) {
                    var lot = drop.getAsJsonObject();
                    int gained = lot.get("proven").getAsInt();
                    if (!BONE.equals(lot.get("item").getAsString()) || gained <= 0) continue;
                    var pickup = nativeResults.stream().filter(row -> row.worker().equals(kill.worker())
                            && "hunt_pickup".equals(row.audit().request()) && row.tick() == kill.tick()
                            && killedEntity.equals(row.effect().get("animal_uuid").getAsString())
                            && kill.worker().toString().equals(row.effect().get("hunter_uuid").getAsString())
                            && lot.get("uuid").equals(row.effect().get("drop_uuid"))
                            && BONE.equals(row.effect().get("item").getAsString())
                            && row.effect().get("inventory_gain").getAsInt() == gained
                            && row.effect().get("initial").getAsInt() - row.effect().get("remaining").getAsInt() == gained)
                            .findFirst().orElse(null);
                    if (pickup == null) continue;
                    for (var meal : crafts) {
                        if (meal.tick() < pickup.tick() || !BONE_MEAL.equals(craftedItem(meal))) continue;
                        var handoff = nativeResults.stream().filter(row -> "team_handoff".equals(row.audit().request())
                                && row.worker().equals(meal.worker())
                                && row.tick() >= pickup.tick() && row.tick() <= meal.tick()
                                && kill.worker().toString().equals(row.effect().get("from").getAsString())
                                && BONE.equals(row.effect().get("item").getAsString())).findFirst().orElse(null);
                        boolean shared = !meal.worker().equals(kill.worker());
                        if (shared && handoff == null || wheatOnly && !shared) continue;
                        int available = shared ? handoff.effect().get("count").getAsInt() : gained;
                        if (available > gained) continue;
                        int bonesUsed = consumed(meal.effect(), BONE);
                        int bonesBefore = meal.effect().getAsJsonObject("input_stock_before").has(BONE)
                                ? meal.effect().getAsJsonObject("input_stock_before").get(BONE).getAsInt() : 0;
                        if (bonesUsed <= 0 || bonesUsed > available || bonesUsed > bonesBefore || bonesBefore > available) continue;
                        int mealGain = meal.effect().get("net_gain").getAsInt();
                        var use = nativeResults.stream().filter(row -> row.worker().equals(meal.worker())
                                && row.tick() > meal.tick() && verifiedFertilizing(row.effect(), mealGain)).findFirst().orElse(null);
                        if (use == null) continue;
                        var planting = nativeResults.stream().filter(row -> row.worker().equals(use.worker())
                                && row.tick() < use.tick() && verifiedPlanting(row.effect(), use.effect()))
                                .max(java.util.Comparator.comparingLong(HuntReceipt::tick)).orElse(null);
                        var harvest = nativeResults.stream().filter(row -> row.worker().equals(use.worker())
                                && row.tick() > use.tick() && row.effect().has("backpack_gain")
                                && row.effect().get("backpack_gain").getAsInt() > 0
                                && use.effect().get("target").equals(row.effect().get("target"))).findFirst().orElse(null);
                        if (wheatOnly && (planting == null || harvest == null)) continue;
                        var chain = new LinkedHashMap<String, Object>(Map.of("hunter", kill.worker(),
                                "farmer", use.worker(), "weaponCraft", weaponCraft.audit(),
                                "equip", equip.audit(), "kill", kill.audit(), "pickup", pickup.audit(),
                                "mealCraft", meal.audit(), "fertilizing", use.audit(), "bonesUsed", bonesUsed,
                                "boneMealUsed", use.effect().get("bone_meal_used").getAsInt()));
                        if (handoff != null) chain.put("handoff", handoff.audit());
                        if (planting != null) chain.put("planting", planting.audit());
                        if (harvest != null) chain.put("harvest", harvest.audit());
                        write("natural-hunt.json", chain);
                        return true;
                    }
                }
            }
            write("natural-hunt.json", Map.of("receipts", huntReceipts, "chainProven", false));
            return false;
        }

        private static boolean verifiedPlanting(JsonObject planting, JsonObject fertilizing) {
            if (!planting.has("item") || !"minecraft:wheat_seeds".equals(planting.get("item").getAsString())
                    || !planting.has("block_after") || !planting.get("ok").getAsBoolean()
                    || !planting.get("block_after").getAsString().startsWith("Block{minecraft:wheat}")) return false;
            var soil = planting.getAsJsonObject("target");
            var crop = fertilizing.getAsJsonObject("target");
            return soil.get("x").equals(crop.get("x")) && soil.get("z").equals(crop.get("z"))
                    && soil.get("y").getAsInt() + 1 == crop.get("y").getAsInt();
        }

        private static String craftedItem(HuntReceipt craft) {
            return craft.effect().getAsJsonObject("result").get("id").getAsString();
        }

        private static int consumed(JsonObject craft, String item) {
            int count = 0;
            for (var element : craft.getAsJsonArray("consumed")) {
                var stack = element.getAsJsonObject();
                if (item.equals(stack.get("item").getAsString())) count += stack.get("count").getAsInt();
            }
            return count;
        }

        private static boolean verifiedFertilizing(JsonObject effect, int mealGain) {
            if (!effect.has("bone_meal_used") || !effect.get("ok").getAsBoolean()
                    || !BONE_MEAL.equals(effect.get("item").getAsString())) return false;
            int before = effect.get("count_before").getAsInt();
            return effect.get("bone_meal_used").getAsInt() == 1 && before <= mealGain
                    && before - effect.get("count_after").getAsInt() == 1
                    && effect.get("age_after").getAsInt() > effect.get("age_before").getAsInt()
                    && effect.get("block_after").getAsString().startsWith("Block{minecraft:wheat}");
        }

        private void recordCultivation() throws IOException {
            if (status == null || passed.containsKey("cultivation")) return;
            for (var row : observedAudit()) {
                if ("intent/farm_progress".equals(row.request())
                        || "delivery".equals(row.request()) && row.detail().contains("\"item\":\"minecraft:wheat\"")
                        || "native_receipt".equals(row.phase()) && !row.request().startsWith("intent/")
                            && (row.detail().contains("\"product\":\"minecraft:wheat\"")
                                || row.detail().contains("\"interaction\":\"use_item_on_block\"")
                                    && row.detail().contains("minecraft:wheat_seeds"))) {
                    cultivation.add(row);
                }
            }
            if (cultivation.isEmpty()) return;
            String product = "minecraft:wheat";
            var ages = new LinkedHashMap<Long, Integer>();
            long field = 0;
            boolean haveField = false;
            boolean fieldHarvest = false;
            int transferred = 0;
            for (var row : cultivation) {
                var detail = JsonParser.parseString(row.detail()).getAsJsonObject();
                if ("intent/farm_progress".equals(row.request())) {
                    if (!product.equals(detail.get("product").getAsString()) || !detail.get("at_field").getAsBoolean()) continue;
                    if (!haveField) {
                        haveField = true;
                        field = detail.get("field").getAsLong();
                    }
                    if (field != detail.get("field").getAsLong()) continue;
                    for (var element : detail.getAsJsonArray("cells")) {
                        var cell = element.getAsJsonObject();
                        int age = cell.get("age").getAsInt();
                        if (age >= 0) ages.putIfAbsent(cell.get("soil").getAsLong(), age);
                    }
                } else if ("delivery".equals(row.request())) {
                    transferred += detail.get("transferred").getAsInt();
                } else if (detail.has("result") && detail.get("result").isJsonObject()) {
                    var result = detail.getAsJsonObject("result");
                    if (!result.has("backpack_gain") || result.get("backpack_gain").getAsInt() <= 0) continue;
                    var target = result.getAsJsonObject("target");
                    var soil = new BlockPos(target.get("x").getAsInt(), target.get("y").getAsInt() - 1,
                            target.get("z").getAsInt());
                    Integer initialAge = ages.get(soil.asLong());
                    fieldHarvest |= initialAge != null && initialAge >= 0
                            && result.get("crop_age").getAsInt() > initialAge
                            && result.getAsJsonObject("pickup").get("proven_items").getAsInt() > 0;
                }
            }
            int ownerGain = count(inventory(owner), product)
                    - count(carried == null ? ownerBefore : originalOwnerInventory, product);
            write("cultivation.json", Map.of("events", cultivation, "fieldHarvest", fieldHarvest,
                    "ownerGain", ownerGain, "transferred", transferred));
            if (fieldHarvest && transferred == WANTED.get(product) && ownerGain == transferred
                    && status.delivered().getOrDefault(product, 0)
                        + (carried == null ? 0 : carried.delivered().getOrDefault(product, 0)) == transferred) {
                passed.put("cultivation", List.of("cultivation.json"));
            }
        }

        private void verifyHistory() throws IOException {
            if (!historyWritten) {
                var reply = peer.take(request);
                if (reply == null) return;
                require(reply.status() == Status.OK && reply.messages().contains(order), "commission_missing_from_group_history");
                require(reply.messages().stream().anyMatch(message -> message.sender().kind() == Kind.MAID
                        && "message.huhutalk.team.completed".equals(SystemText.render(message.text(), (key, args) -> key))),
                        "maid_settlement_missing_from_group_history");
                write("group-transcript.json", reply.messages());
                passed.get("delivery").add("group-transcript.json");
                historyWritten = true;
            }
            if (!hasPhoto("return.png")) return;
            passed.put("restored", List.of("restored.json", "return.png"));
            finish();
        }

        private void send(Action action, String text) {
            request = UUID.randomUUID();
            peer.send(new Request(request, action, group.id(), 0, text, List.of()));
        }

        private EntityMaid worker(UUID id) {
            return team.stream().map(Worker::maid).filter(maid -> id.equals(maid.getUUID())).findFirst().orElseThrow();
        }

        private boolean hasPhoto(String name) { return Files.isRegularFile(output().resolve(name)); }

        private void activateCamp() {
            holdCampChunk(camp);
            campStands.forEach(this::holdCampChunk);
            var origin = Vec3.atBottomCenterOf(camp);
            owner.teleportTo(level, origin.x, origin.y, origin.z, Set.of(), owner.getYRot(), owner.getXRot());
            activateObserver();
        }

        private void holdCampChunk(BlockPos pos) {
            var chunk = new ChunkPos(pos);
            if (campChunks.add(chunk)) {
                level.getChunkSource().addRegionTicket(START_CAMP, chunk, ENTITY_TICKET_DISTANCE, owner.getUUID());
            }
        }

        private void activateObserver() {
            if (observerAtCamp) return;
            var focus = Vec3.atBottomCenterOf(camp).add(0, 0.9, 0);
            var camera = visibleCamera(focus);
            if (camera == null) return;
            var stand = camera.subtract(0, observer.getEyeHeight(), 0);
            observer.teleportTo(level, stand.x, stand.y, stand.z, Set.of(), observer.getYRot(), observer.getXRot());
            observer.lookAt(Anchor.EYES, focus);
            observerAtCamp = true;
        }

        private boolean campReady() {
            return observerAtCamp && camp.equals(owner.blockPosition())
                    && owner.getLastSectionPos().equals(SectionPos.of(owner))
                    && observer.getLastSectionPos().equals(SectionPos.of(observer)) && readyAt(camp)
                    && level.getChunkSource().chunkMap.getPlayers(new ChunkPos(camp), false).contains(observer);
        }

        private boolean readyAt(BlockPos pos) {
            return level.isPositionEntityTicking(pos)
                    && level.getChunkSource().chunkMap.getPlayers(new ChunkPos(pos), false).contains(owner);
        }

        private void rememberWorkerTicks() {
            for (var worker : team) initialWorkerTicks.put(worker.maid().getUUID(), worker.maid().tickCount);
        }

        private Map<String, Object> activation(BlockPos pos) {
            var chunk = new ChunkPos(pos);
            var tracking = level.getChunkSource().chunkMap.getPlayers(chunk, false);
            return Map.of("feet", pos.toShortString(), "chunk", chunk.toString(),
                    "loaded", level.hasChunkAt(pos), "entityTicking", level.isPositionEntityTicking(pos),
                    "blockTicking", level.getChunkSource().isPositionTicking(chunk.toLong()),
                    "trackedByOwner", tracking.contains(owner), "trackedByObserver", tracking.contains(observer));
        }

        private void recordActivation() throws IOException {
            var state = new LinkedHashMap<String, Object>();
            state.put("stage", stage);
            state.put("gameTick", level.getGameTime());
            state.put("camp", activation(camp));
            state.put("owner", Map.of("position", owner.position().toString(),
                    "lastSection", owner.getLastSectionPos().toString(), "tickCount", owner.tickCount));
            state.put("observer", Map.of("position", observer.position().toString(), "spectator", observer.isSpectator(),
                    "lastSection", observer.getLastSectionPos().toString(), "tickCount", observer.tickCount,
                    "positioned", observerAtCamp));
            var stands = prior == null ? spawnStands(camp) : List.<BlockPos>of();
            state.put("spawnStandsEmpty", stands.isEmpty());
            state.put("spawnStands", stands.stream().map(this::activation).toList());
            state.put("selectedStands", campStands.stream().map(this::activation).toList());
            state.put("workers", team.stream().map(worker -> Map.of("uuid", worker.maid().getUUID(),
                    "location", activation(worker.maid().blockPosition()), "tickCount", worker.maid().tickCount)).toList());
            if (prior != null) {
                state.put("checkpointWorkers", prior.workers().stream().map(saved -> {
                    var pos = saved.now().position().position();
                    var entity = level.getEntity(saved.before().entity());
                    return Map.of("uuid", saved.before().entity(), "present", entity != null,
                            "checkpointLocation", activation(new BlockPos(pos.x(), pos.y(), pos.z())),
                            "liveLocation", entity == null ? Map.of() : activation(entity.blockPosition()),
                            "tickCount", entity == null ? 0 : entity.tickCount);
                }).toList());
            }
            write("camp-activation.json", state);
        }

        private void pose(String name, EntityMaid subject) {
            if (photo != null && name.equals(photo.file()) && level.getGameTime() % 10 != 0) return;
            Vec3 focus = subject == null ? Vec3.atCenterOf(camp == null ? level.getSharedSpawnPos() : camp) : subject.getBoundingBox().getCenter();
            var camera = visibleCamera(focus);
            if (camera == null) return;
            var stand = camera.subtract(0, observer.getEyeHeight(), 0);
            observer.teleportTo(stand.x, stand.y, stand.z);
            observer.lookAt(Anchor.EYES, focus);
            photo = new Photo(name, stand, focus, subject == null ? -1 : subject.getId());
        }

        private Vec3 visibleCamera(Vec3 focus) {
            for (Direction side : Direction.Plane.HORIZONTAL) {
                var camera = focus.add(side.getStepX() * 3, .4, side.getStepZ() * 3);
                if (!level.hasChunkAt(BlockPos.containing(camera)) || level.clip(new ClipContext(camera, focus,
                        ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, observer)).getType() != HitResult.Type.MISS) continue;
                return camera;
            }
            return null;
        }

        private BlockPos findCamp() throws IOException {
            var spawn = level.getSharedSpawnPos();
            String environment = campEnvironment();
            require(environment.equals("spawn") || environment.equals("plains") || environment.equals("village"),
                    "unknown_natural_camp_environment");
            if ("plains".equals(environment)) return findPlainsCamp(spawn);
            BlockPos center = spawn;
            if ("village".equals(environment)) {
                village = level.findNearestMapStructure(StructureTags.VILLAGE, spawn, 100, false);
                if (village == null) return null;
                center = village;
            }
            if (!"spawn".equals(environment)) {
                for (int x = (center.getX() - 19) >> 4; x <= (center.getX() + 19) >> 4; x++) {
                    for (int z = (center.getZ() - 19) >> 4; z <= (center.getZ() + 19) >> 4; z++) level.getChunk(x, z);
                }
            }
            return BlockPos.betweenClosedStream(center.offset(-16, 0, -16), center.offset(16, 0, 16))
                    .filter(level::hasChunkAt)
                    .map(column -> level.getHeightmapPos(
                            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column))
                    .filter(this::safeStand)
                    .filter(pos -> village == null || villageGround(pos))
                    .sorted(Comparator.comparingDouble(center.atY(spawn.getY())::distSqr))
                    .filter(pos -> spawnStands(pos).size() == 3).findFirst().orElse(null);
        }

        private BlockPos findPlainsCamp(BlockPos spawn) throws IOException {
            var chunks = level.getChunkSource();
            var generator = chunks.getGenerator();
            var randomState = chunks.randomState();
            var spawnChunk = new ChunkPos(spawn);
            var inspected = new HashSet<ChunkPos>();
            var sampled = new HashSet<ChunkPos>();
            var stages = new ArrayList<Map<String, Object>>();
            var candidates = new ArrayList<Map<String, Object>>();
            var viable = new ArrayList<BlockPos>();
            int[] radii = {32, 96, 192, 384, 768, 1536};
            int generatedPerRadius = 4;
            for (int radius : radii) {
                int range = radius / 16;
                var nearby = new ArrayList<ChunkPos>();
                for (int x = -range; x <= range; x++) {
                    for (int z = -range; z <= range; z++) nearby.add(new ChunkPos(spawnChunk.x + x, spawnChunk.z + z));
                }
                nearby.sort(Comparator.comparingDouble(chunk -> chunk.getMiddleBlockPosition(spawn.getY()).distSqr(spawn)));
                int loaded = 0;
                int biomeSamples = 0;
                int predictedPlains = 0;
                int generated = 0;
                for (var chunk : nearby) {
                    if (chunks.getChunkNow(chunk.x, chunk.z) == null || !inspected.add(chunk)) continue;
                    loaded++;
                    inspectPlainsChunk(chunk, radius, "loaded", candidates, viable);
                    if (viable.size() >= 3) break;
                }
                if (viable.isEmpty()) {
                    for (var chunk : nearby) {
                        if (inspected.contains(chunk) || ((chunk.x - spawnChunk.x) & 1) != 0
                                || ((chunk.z - spawnChunk.z) & 1) != 0 || !sampled.add(chunk)) continue;
                        var column = chunk.getMiddleBlockPosition(spawn.getY());
                        int surface = generator.getBaseHeight(column.getX(), column.getZ(),
                                Heightmap.Types.WORLD_SURFACE_WG, level, randomState) - 1;
                        biomeSamples++;
                        if (!generator.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(column.getX()),
                                QuartPos.fromBlock(surface), QuartPos.fromBlock(column.getZ()), randomState.sampler())
                                .is(Biomes.PLAINS)) continue;
                        predictedPlains++;
                        level.getChunk(chunk.x, chunk.z);
                        inspected.add(chunk);
                        generated++;
                        inspectPlainsChunk(chunk, radius, "generated", candidates, viable);
                        if (viable.size() >= 3 || generated >= generatedPerRadius) break;
                    }
                }
                stages.add(Map.of("chunkRadius", range, "nominalBlockRadius", radius, "loadedChunksInspected", loaded,
                        "generatorBiomeSamples", biomeSamples, "predictedPlains", predictedPlains,
                        "generatedChunks", generated, "safeCampPoints", viable.size()));
                if (!viable.isEmpty()) break;
            }
            var selected = viable.stream().min(Comparator.comparingDouble(spawn::distSqr));
            String outcome = selected.isPresent() ? "selected"
                    : "sampled surface columns did not provide a plains grass stand with three connected stands";
            write("camp-search.json", Map.of("dimension", level.dimension().location().toString(),
                    "spawn", spawn.toShortString(), "seed", level.getSeed(), "stages", stages,
                    "generatedChunkLimitPerStage", generatedPerRadius, "candidates", candidates, "outcome", outcome,
                    "selected", selected.map(BlockPos::toShortString).orElse("")));
            require(selected.isPresent(), "no_natural_camp_with_three_walkable_stands within 96 chunks of spawn: "
                    + outcome + "; see camp-search.json");
            return selected.orElseThrow();
        }

        private void inspectPlainsChunk(ChunkPos chunk, int radius, String source,
                                        List<Map<String, Object>> candidates, List<BlockPos> viable) {
            int[] offsets = {8, 4, 12};
            for (int x : offsets) {
                for (int z : offsets) {
                    var surface = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                            new BlockPos(chunk.getMinBlockX() + x, 0, chunk.getMinBlockZ() + z));
                    var biome = level.getBiome(surface.below());
                    boolean plains = biome.is(Biomes.PLAINS);
                    var stands = plains && plainsStand(surface) ? spawnStands(surface) : List.<BlockPos>of();
                    if (stands.size() == 3) viable.add(surface);
                    if (stands.size() == 3 || candidates.size() < 64 && (plains || "generated".equals(source))) {
                        candidates.add(Map.of("position", surface.toShortString(), "radius", radius, "source", source,
                                "surfaceBiome", biome.unwrapKey().orElseThrow().location().toString(),
                                "floor", level.getBlockState(surface.below()).toString(),
                                "safeStands", stands.stream().map(BlockPos::toShortString).toList()));
                    }
                }
            }
        }

        private boolean plainsStand(BlockPos pos) {
            return safeStand(pos) && level.canSeeSky(pos) && level.getFluidState(pos.above()).isEmpty()
                    && level.getBlockState(pos.below()).is(Blocks.GRASS_BLOCK)
                    && level.getBiome(pos.below()).is(Biomes.PLAINS);
        }

        private List<BlockPos> spawnStands(BlockPos center) {
            if ("plains".equals(campEnvironment())) {
                var stands = new ArrayList<BlockPos>();
                var pending = new ArrayDeque<BlockPos>();
                var seen = new HashSet<BlockPos>();
                pending.add(center);
                seen.add(center);
                while (!pending.isEmpty()) {
                    var from = pending.removeFirst();
                    for (var direction : Direction.Plane.HORIZONTAL) {
                        var column = from.relative(direction);
                        for (int dy : new int[]{0, 1, -1}) {
                            var next = column.above(dy);
                            if (Math.abs(next.getX() - center.getX()) > 3 || Math.abs(next.getZ() - center.getZ()) > 3
                                    || Math.abs(next.getY() - center.getY()) > 1 || seen.contains(next) || !plainsStand(next)
                                    || dy > 0 && !level.isEmptyBlock(from.above(2))
                                    || dy < 0 && !level.isEmptyBlock(next.above(2))) continue;
                            seen.add(next);
                            stands.add(next);
                            if (stands.size() == 3) return List.copyOf(stands);
                            pending.add(next);
                        }
                    }
                }
                return List.copyOf(stands);
            }
            return BlockPos.betweenClosedStream(center.offset(-3, -1, -3), center.offset(3, 1, 3))
                    .filter(pos -> !pos.equals(center) && safeStand(pos) && (village == null || villageGround(pos)))
                    .map(BlockPos::immutable)
                    .sorted(Comparator.comparingDouble(center::distSqr)).limit(3).toList();
        }

        private boolean villageGround(BlockPos pos) {
            if (!level.canSeeSky(pos)) return false;
            var floor = level.getBlockState(pos.below());
            if (!(floor.is(Blocks.DIRT_PATH) || floor.is(Blocks.GRASS_BLOCK) || floor.is(Blocks.DIRT))) return false;
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                for (int dy = -1; dy <= 1; dy++) {
                    var adjacent = pos.relative(direction).above(dy);
                    if (safeStand(adjacent) && level.canSeeSky(adjacent)
                            && (dy <= 0 || level.isEmptyBlock(pos.above(2)))
                            && (dy >= 0 || level.isEmptyBlock(adjacent.above(2)))) return true;
                }
            }
            return false;
        }

        private boolean safeStand(BlockPos pos) {
            return level.hasChunkAt(pos) && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                    && level.getFluidState(pos).isEmpty()
                    && level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()
                    && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP);
        }

        private void snapshot(String file) throws IOException {
            var sample = new LinkedHashMap<String, Object>();
            sample.put("stage", stage);
            sample.put("tick", level.getGameTime());
            if (workStartedNanos != 0) {
                sample.put("workStartedTick", workStartedTick);
                sample.put("workElapsedMillis", Duration.ofNanos(System.nanoTime() - workStartedNanos).toMillis());
                sample.put("workBudgetSeconds", workBudgetSeconds);
            }
            sample.put("order", order);
            sample.put("group", group == null ? null : group.id());
            if (carried != null) sample.put("priorTeamStatus", carried);
            sample.put("originalOwnerInventory", originalOwnerInventory);
            sample.put("orderBaseline", ownerBefore);
            sample.put("persistedOrderBytes", persistedOrderBytes);
            if (!verifiedLegacyReceipts.isEmpty()) sample.put("verifiedLegacyReceipts", verifiedLegacyReceipts);
            sample.put("orderNotice", orderNotice);
            sample.put("scheduling", scheduling);
            sample.put("teamStatus", status);
            sample.put("ownerInventory", owner == null ? List.of() : inventory(owner));
            sample.put("owner", owner == null ? null : owner.getUUID());
            sample.put("ownerPosition", owner == null ? null : owner.position().toString());
            sample.put("observer", observer.getUUID());
            sample.put("observerPosition", observer.position().toString());
            sample.put("spectator", observer.isSpectator());
            sample.put("threeConcurrentAssignments", threeAtOnce);
            sample.put("workers", team.stream().map(this::workerProgress).toList());
            sample.put("photoError", photoError);
            sample.put("failure", failure == null ? null : failure.toString());
            if (failure != null && file.equals("failure.json")) {
                sample.put("loadedDiamondTerrain", team.stream().map(this::diamondTerrain).toList());
            }
            sample.put("save", world(server).toString());
            write(file, sample);
        }

        private Map<String, Object> workerProgress(Worker worker) {
            var maid = worker.maid();
            var progress = new LinkedHashMap<String, Object>();
            progress.put("actor", worker.actor());
            progress.put("before", worker.original());
            progress.put("now", MaidSpacePublishing.observeGroupActivity(maid));
            progress.put("mainHand", slot(maid.getMainHandItem()));
            progress.put("backpack", backpack(maid));
            if (naturalHunt()) {
                var equipment = new LinkedHashMap<String, Slot>();
                for (var equipmentSlot : EquipmentSlot.values()) {
                    equipment.put(equipmentSlot.getName(), slot(maid.getItemBySlot(equipmentSlot)));
                }
                progress.put("equipment", equipment);
            }
            progress.put("health", maid.getHealth());
            progress.put("watchEquipped", PhoneHelper.getPhoneTier(maid) == MaidPhoneTier.WATCH);
            progress.put("onGround", maid.onGround());
            progress.put("position", maid.position().toString());
            progress.put("motion", maid.getDeltaMovement().toString());
            progress.put("fallDistance", maid.fallDistance);
            progress.put("entityTicking", level.isPositionEntityTicking(maid.blockPosition()));
            progress.put("entityTicks", maid.tickCount);
            progress.put("inWater", maid.isInWater());
            progress.put("air", maid.getAirSupply());
            if (owner != null) progress.put("ownerDistance", maid.distanceTo(owner));
            return progress;
        }

        private Map<String, Object> diamondTerrain(Worker worker) {
            BlockPos feet = worker.maid().blockPosition();
            BlockPos nearest = null;
            double distance = Double.POSITIVE_INFINITY;
            var center = new ChunkPos(feet);
            for (int x = center.x - 3; x <= center.x + 3; x++) {
                for (int z = center.z - 3; z <= center.z + 3; z++) {
                    var chunk = level.getChunkSource().getChunkNow(x, z);
                    if (chunk == null) continue;
                    var sections = chunk.getSections();
                    for (int i = 0; i < sections.length; i++) {
                        var section = sections[i];
                        if (!section.maybeHas(state -> state.is(net.minecraft.tags.BlockTags.DIAMOND_ORES))) continue;
                        int baseY = chunk.getSectionYFromSectionIndex(i) << 4;
                        for (int dx = 0; dx < 16; dx++) for (int dy = 0; dy < 16; dy++) for (int dz = 0; dz < 16; dz++) {
                            if (!section.getBlockState(dx, dy, dz).is(net.minecraft.tags.BlockTags.DIAMOND_ORES)) continue;
                            var ore = new BlockPos((x << 4) + dx, baseY + dy, (z << 4) + dz);
                            double candidate = feet.distSqr(ore);
                            if (candidate < distance) {
                                nearest = ore;
                                distance = candidate;
                            }
                        }
                    }
                }
            }
            var sample = new LinkedHashMap<String, Object>();
            sample.put("maid", worker.maid().getUUID());
            sample.put("feet", feet.toShortString());
            sample.put("chunkRadius", 3);
            if (nearest != null) {
                sample.put("nearest", nearest.toShortString());
                sample.put("material", loadedMaterial(nearest));
                var layers = new ArrayList<Map<String, String>>();
                int samples = Math.max(1, Math.max(Math.abs(feet.getX() - nearest.getX()),
                        Math.max(Math.abs(feet.getY() - nearest.getY()), Math.abs(feet.getZ() - nearest.getZ()))));
                for (int i = 0; i <= samples; i++) {
                    var pos = BlockPos.containing(Vec3.atCenterOf(feet).lerp(Vec3.atCenterOf(nearest), (double) i / samples));
                    layers.add(Map.of("feet", pos.toShortString(), "floor", loadedMaterial(pos.below()),
                            "block", loadedMaterial(pos), "head", loadedMaterial(pos.above()),
                            "ceiling", loadedMaterial(pos.above(2))));
                }
                sample.put("layersAlongTarget", layers);
            }
            return sample;
        }

        private String loadedMaterial(BlockPos pos) {
            var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            return chunk == null || !level.isInWorldBounds(pos) ? "unavailable"
                    : BuiltInRegistries.BLOCK.getKey(chunk.getBlockState(pos).getBlock()).toString();
        }

        private void enter(String step, int seconds) {
            stage = step;
            deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        }

        void fail(Throwable error) {
            if (failure != null) {
                HuhuTalk.LOGGER.error("Free team fixture could not write the final receipt", error);
                done = true;
                return;
            }
            failure = error;
            HuhuTalk.LOGGER.error("Free team fixture ended at {}", stage, failure);
            if (TeamPlannerAccountingLocalScenario.enabled()) {
                if (accounting != null) accounting.close();
                startupFailure(error);
                return;
            }
            server.saveEverything(true, true, true);
            deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
            pose("failure.png", team.isEmpty() ? null : team.getFirst().maid());
        }

        private void finish() throws IOException {
            if (wheatOnly && "1".equals(System.getenv("HUHUTALK_FREE_TEAM_FAST_CROPS"))) {
                level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(3, server);
            }
            if (failure != null) {
                snapshot("failure.json");
                if (naturalHunt() && status != null && !Files.isRegularFile(output().resolve("natural-hunt.json"))) {
                    collectHuntReceipts();
                    recordNaturalHunt();
                }
            }
            if (status != null) {
                var mining = status.audit().stream().filter(row -> "native_receipt".equals(row.phase())
                        && (row.request().contains("/production_") || row.request().equals("intent/production")))
                        .toList();
                write("mining.json", Map.of("receipts", mining));
            }
            report(passed, stage, failure);
            releaseStartupTickets();
            if (peer != null) peer.close();
            done = true;
        }

        private void releaseStartupTickets() {
            campChunks.forEach(chunk -> level.getChunkSource().removeRegionTicket(START_CAMP, chunk,
                    ENTITY_TICKET_DISTANCE, owner.getUUID()));
            campChunks.clear();
            resumeChunks.forEach((id, chunk) -> level.getChunkSource().removeRegionTicket(RESUME_WORKER, chunk,
                    ENTITY_TICKET_DISTANCE, id));
            resumeChunks.clear();
        }
    }

    private static boolean cleanHuntStart(EntityMaid maid) {
        var bag = maid.getAvailableBackpackInv();
        for (int i = 0; i < bag.getSlots(); i++) {
            if (isWeaponOrFertilizer(bag.getStackInSlot(i))) return false;
        }
        for (var equipmentSlot : EquipmentSlot.values()) {
            if (isWeaponOrFertilizer(maid.getItemBySlot(equipmentSlot))) return false;
        }
        return true;
    }

    private static boolean isWeaponOrFertilizer(ItemStack stack) {
        return stack.is(ItemTags.AXES) || stack.getItem() instanceof SwordItem
                || stack.is(Items.BOW) || stack.is(Items.CROSSBOW) || stack.is(Items.TRIDENT)
                || stack.is(Items.MACE) || stack.is(Items.BONE) || stack.is(Items.BONE_MEAL);
    }

    private static void clearLoginKit(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (stack.isEmpty()) continue;
            require(stack.getCount() == 1 && LOGIN_KIT.contains(slot(stack).item()), "unexpected_player_starting_item");
            inventory.setItem(i, ItemStack.EMPTY);
        }
    }

    private static List<Slot> backpack(EntityMaid maid) {
        var bag = maid.getAvailableBackpackInv();
        var items = new ArrayList<Slot>();
        for (int i = 0; i < bag.getSlots(); i++) {
            var stack = bag.getStackInSlot(i);
            if (!stack.isEmpty()) items.add(slot(stack));
        }
        return items;
    }

    private static List<Slot> inventory(ServerPlayer player) {
        var items = new ArrayList<Slot>();
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            var stack = player.getInventory().getItem(i);
            if (!stack.isEmpty()) items.add(slot(stack));
        }
        return items;
    }

    private static Slot slot(ItemStack stack) {
        return new Slot(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), stack.getDamageValue());
    }

    private static int count(List<Slot> slots, String item) {
        return slots.stream().filter(slot -> item.equals(slot.item())).mapToInt(Slot::count).sum();
    }

    private static void write(String name, Object data) throws IOException {
        var output = output();
        Files.createDirectories(output);
        var temporary = Files.createTempFile(output, ".free-team-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(data));
            Files.move(temporary, output.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void report(Map<String, List<String>> passed, String stage, Throwable failure) throws IOException {
        if (TeamPlannerAccountingLocalScenario.enabled()) {
            TeamPlannerAccountingLocalScenario.report(output(), PROFILE, stage, failure);
            return;
        }
        var checks = new LinkedHashMap<String, Object>();
        var required = earlyCargo() ? List.of("natural-world", "spectator", "three-maids", "resume-loaded", EARLY_CARGO_CHECK)
                : new ArrayList<>(CHECKS);
        if (naturalHunt() && !earlyCargo()) required.add(NATURAL_HUNT);
        for (String check : required) {
            var evidence = passed.get(check);
            checks.put(check, Map.of("status", evidence == null ? "failed" : "passed",
                    "evidence", evidence != null ? evidence
                            : Files.isRegularFile(output().resolve("failure.png"))
                                ? List.of("failure.json", "failure.png") : List.of("failure.json")));
        }
        for (String check : List.of("team-started", "cultivation", "resume-loaded", "long-order-saved", "long-order-reloaded")) {
            if (passed.containsKey(check)) checks.put(check, Map.of("status", "passed", "evidence", passed.get(check)));
        }
        write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "model", MODEL, "completed", true,
                "stage", stage, "checks", checks, "campSelection", campEnvironment(),
                "failure", failure == null ? "" : failure.toString()));
    }

    private static void startupFailure(Throwable failure) {
        HuhuTalk.LOGGER.error("Free team fixture startup failed", failure);
        try {
            write("failure.json", Map.of("reason", failure.toString(), "save", naturalWorld().toString()));
            report(Map.of(), "startup", failure);
        } catch (IOException writeFailure) {
            HuhuTalk.LOGGER.error("Free team fixture could not write startup evidence", writeFailure);
        }
        done = true;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
