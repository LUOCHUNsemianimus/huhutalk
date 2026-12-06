package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.SystemText;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.social.GroupActivity.DiamondStage;
import com.huhutalk.core.social.GroupActivity.Original;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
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
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

/** Replays the recorded natural camp and submits one real group request. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class DiamondCoopAcceptanceDriver {
    private static final String PROFILE = "diamond-coop";
    private static final long SEED = 8846323340753582300L;
    private static final String REFERENCE_RUN = "93fa5c87ed3647ec8b2b6d9a1dd451a9";
    private static final Base RECORDED_CAMP = new Base(new BlockPos(18, 72, 20), new BlockPos(18, 73, 18),
            new BlockPos(20, 72, 20), new Vec3(18.5, 74.0, 23.5));
    private static final UUID PREVIOUS_OWNER = UUID.fromString("bd2d7394-04b8-30d2-9081-17cfc146b367");
    private static final Map<UUID, String> PREVIOUS_TEAM = Map.of(
            UUID.fromString("59a7884d-afb6-4117-8bf9-4074e54e42ed"), "领队·酒狐",
            UUID.fromString("cd8b8aa1-bb9d-4be2-8313-18e31d633143"), "队员·禾苗");
    private static final UUID FIELD_OWNER = UUID.fromString("0040a02c-969c-36cf-a76a-6f1cd8cb06bb");
    private static final Map<UUID, String> FIELD_TEAM = Map.of(
            UUID.fromString("d48d2158-af1e-47f4-960c-3e8d33721daa"), "领队·酒狐",
            UUID.fromString("e0d003d1-5f09-44cb-aa23-94e6fd5cdbbf"), "队员·禾苗");
    private static final String MODEL = NightIronAcceptanceDriver.MODEL;
    private static final String GROUP = "首钻协作小队";
    private static final String ORDER = "一起去找一颗钻石，找到后带回来";
    private static final String PREFIX = "gui.huhutalk.group.mining.";
    private static final String READY = "observer-ready.json";
    private static final String OWNER_NETWORK = "owner-network.json";
    private static final String TRACE = "diamond-timeline.jsonl";
    private static final String PROGRESS = "progress.json";
    private static final String RECEIPT = "inventory-receipt.json";
    private static final String TRANSCRIPT = "group-transcript.json";
    private static final String FAILURE = "failure.json";
    private static final String CLOSURE = "expedition-closure.json";
    private static final Duration NOTICE = Duration.ofSeconds(75);
    private static final String SECONDS_ENV = "HUHUTALK_DIAMOND_COOP_SECONDS";
    private static final Duration RUN_BUDGET = Duration.ofSeconds(configuredLimit(SECONDS_ENV, 1, 45 * 60));
    private static final int CALL_BUDGET = configuredLimit("HUHUTALK_DIAMOND_COOP_CALLS", 0, 12);
    private static final List<String> CHECKS = List.of("natural-world", "spectator", "owner-network", "group-assignment",
            "worker-three-ingots", "handoff-used", "diamond-mined", "team-restored", "inventory-receipt");
    private static final List<Item> TOOLS = List.of(Items.WOODEN_PICKAXE, Items.WOODEN_AXE, Items.WOODEN_SHOVEL,
            Items.WOODEN_HOE, Items.WOODEN_SWORD);
    private static final Set<String> FIRST_LOGIN_KIT = Set.of("touhou_little_maid:smart_slab_init",
            "huhutalk:phone_smart", "huhutalk:phone_watch", "huhutalk:wifi_block");
    private static final int CANOPY_DEPTH = 16;
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();

    private static int configuredLimit(String name, int minimum, int normal) {
        if (!PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))) return normal;
        int value = Integer.parseInt(System.getenv().getOrDefault(name, Integer.toString(normal)));
        if (value < minimum || value > normal) {
            throw new IllegalArgumentException(name + " must be " + minimum + ".." + normal);
        }
        return value;
    }

    private static MinecraftServer template;
    private static long startupAt;
    private static boolean creating;
    private static Path replaySource;
    private static volatile boolean worldRequested;
    private static volatile Run run;
    private static volatile ClientView view;
    private static volatile boolean done;

    private DiamondCoopAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    private static Path naturalWorld() {
        return expectedWorld().resolveSibling(PROFILE);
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
        if (enabled() && event.isPaused() && worldRequested && !done) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onClient(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var client = Minecraft.getInstance();
        if (done) {
            client.stop();
            return;
        }
        var current = run;
        if (current != null) {
            view = clientView(client, current);
            return;
        }
        try {
            if (startupAt == 0) startupAt = System.nanoTime();
            require(System.nanoTime() - startupAt < Duration.ofMinutes(5).toNanos(),
                    worldRequested ? "natural_world_join_timeout" : "template_or_creation_timeout");
            var server = client.getSingleplayerServer();
            if (template == null && !creating && server != null && client.player != null && client.level != null
                    && world(server).equals(expectedWorld())) {
                requireNewWorldPath(client);
                template = server;
                client.level.disconnect();
                client.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                client.setScreen(new TitleScreen());
            } else if (template != null && !creating && template.isShutdown() && server == null
                    && client.getConnection() == null && client.level == null) {
                requireNewWorldPath(client);
                creating = true;
                replaySource = copyReplayWorld();
                var start = new LinkedHashMap<String, Object>();
                start.put("seed", Long.toString(SEED));
                start.put("save", naturalWorld().toString());
                start.put("preset", "minecraft:normal");
                start.put("directoryWasAbsent", true);
                start.put("referenceRun", REFERENCE_RUN);
                start.put("mode", replaySource == null ? "same_seed_recorded_camp" : "copied_save_new_commission");
                start.put("sourceSave", replaySource == null ? null : replaySource.toString());
                write("world-start.json", start);
                client.options.setCameraType(CameraType.FIRST_PERSON);
                worldRequested = true;
                if (replaySource == null) {
                    client.createWorldOpenFlows().createFreshLevel(PROFILE,
                            new LevelSettings(PROFILE, GameType.SURVIVAL, false, Difficulty.NORMAL, false,
                                    new GameRules(), WorldDataConfiguration.DEFAULT),
                            new WorldOptions(SEED, true, false), WorldPresets::createNormalWorldDimensions, new TitleScreen());
                } else {
                    client.createWorldOpenFlows().openWorld(PROFILE,
                            () -> startupFailure(new IllegalStateException("copied_world_open_failed")));
                }
            }
        } catch (IOException | RuntimeException failure) {
            startupFailure(failure);
        }
    }

    private static void requireNewWorldPath(Minecraft client) {
        require(client.getLevelSource().getLevelPath(PROFILE).toAbsolutePath().normalize().equals(naturalWorld())
                && !Files.exists(naturalWorld()), "natural_world_path_exists_or_is_not_isolated");
    }

    private static Path copyReplayWorld() throws IOException {
        String configured = System.getenv("HUHUTALK_DIAMOND_COOP_REPLAY_WORLD");
        if (configured == null || configured.isBlank()) return null;
        var source = Path.of(configured).toRealPath();
        var save = naturalWorld();
        require(!source.startsWith(save) && !save.startsWith(source) && Files.isRegularFile(source.resolve("level.dat")),
                "replay_source_overlaps_destination_or_has_no_level_data");
        try (var entries = Files.walk(source)) {
            for (var entry : entries.toList()) {
                if (entry.equals(source.resolve("session.lock"))) continue;
                require(!Files.isSymbolicLink(entry), "replay_save_contains_symbolic_link");
                var target = save.resolve(source.relativize(entry));
                if (Files.isDirectory(entry)) Files.createDirectories(target);
                else Files.copy(entry, target);
            }
        }
        return source;
    }

    @SubscribeEvent
    public static void onServer(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (!enabled() || !worldRequested || done || !world(server).equals(naturalWorld())) return;
        try {
            if (run == null) {
                var players = server.getPlayerList().getPlayers();
                if (players.isEmpty()) return;
                require(players.size() == 1 && server.isSingleplayerOwner(players.getFirst().getGameProfile()),
                        "expected_one_integrated_observer_at_start");
                run = new Run(server, players.getFirst());
                run.start();
            }
            run.tick();
        } catch (IOException | RuntimeException failure) {
            if (run == null) startupFailure(failure);
            else run.finish(failure);
        }
    }

    private static ClientView clientView(Minecraft client, Run current) {
        var player = client.player;
        var window = client.getWindow();
        if (player == null || client.level == null || client.getSingleplayerServer() != current.server) return null;
        var eye = client.gameRenderer.getMainCamera().getPosition();
        var direction = player.getLookAngle();
        var target = client.level.getEntity(current.leaderEntity);
        boolean visible = GLFW.glfwGetWindowAttrib(window.getWindow(), GLFW.GLFW_VISIBLE) == GLFW.GLFW_TRUE
                && GLFW.glfwGetWindowAttrib(window.getWindow(), GLFW.GLFW_ICONIFIED) == GLFW.GLFW_FALSE
                && client.screen == null && window.getWidth() > 0 && window.getHeight() > 0;
        boolean firstPerson = client.getCameraEntity() == player && client.options.getCameraType() == CameraType.FIRST_PERSON;
        var focus = target == null ? null : target.getBoundingBox().getCenter();
        boolean aimed = focus != null && direction.dot(focus.subtract(eye).normalize()) >= .96
                && client.level.clip(new ClipContext(eye, focus, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player))
                .getType() == HitResult.Type.MISS;
        return new ClientView(player.getUUID(), player.isSpectator(), visible, firstPerson, aimed, eye,
                direction, focus, window.getWidth(), window.getHeight());
    }

    private record ClientView(UUID player, boolean spectator, boolean visible, boolean firstPerson, boolean leaderInView,
                              Vec3 eye, Vec3 direction, Vec3 leaderFocus, int width, int height) {}

    private record Base(BlockPos owner, BlockPos leader, BlockPos worker, Vec3 camera) {}

    private record Slot(int slot, String item, int count, int damage) {}

    private record MaidSample(String id, UUID entity, String name, String role, Original job, UUID movementActivity,
                              boolean loaded, boolean alive, boolean onGround, Vec3 position, Slot hand, List<Slot> backpack) {}

    private record Audit(String event, long tick, UUID entity, JsonObject receipt) {}

    private record ModelCall(String maid, int milestone, String provider, String model, String event,
                             SocialModel.Reply reply, String failure) {}

    /** TLM resolves blank or unknown site names to DeepSeek. Give the worker an explicit empty model selection. */
    private static final class NoWorkerModel extends LLMOpenAISite {
        private static final String ID = "huhutalk_diamond_worker_no_model";

        NoWorkerModel() {
            super(ID, ResourceLocation.fromNamespaceAndPath(HuhuTalk.MOD_ID, "no_model"), "", true, "", false,
                    Map.of(), List.of());
        }

        @Override public String getDefaultModel() { return ""; }

        @Override public LLMClient client() {
            throw new IllegalStateException("worker_has_no_model_transport");
        }
    }

    private static final class Miner {
        final EntityMaid entity;
        final Actor actor;
        final SocialPolicyStore.Scope scope;
        final String role;
        MaidSample before;
        Vec3 previous;
        double distanceFromHome;
        boolean discontinuity;
        boolean observedAwayAfterDiamond;

        Miner(EntityMaid entity, String role) {
            this.entity = entity;
            this.role = role;
            actor = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(entity)));
            scope = new SocialPolicyStore.Scope(entity.getOwnerUUID(), actor.id().toString());
        }

        MaidSample sample() {
            var inventory = entity.getAvailableBackpackInv();
            var slots = new ArrayList<Slot>();
            for (int i = 0; i < inventory.getSlots(); i++) {
                var stack = inventory.getStackInSlot(i);
                if (!stack.isEmpty()) slots.add(slot(i, stack));
            }
            return new MaidSample(scope.maidId(), entity.getUUID(), entity.getName().getString(), role,
                    MaidSpacePublishing.observeGroupActivity(entity), MaidPicnicMovement.pendingActivity(entity),
                    entity.level() instanceof ServerLevel level && level.getEntity(entity.getUUID()) == entity,
                    entity.isAlive(), entity.onGround(), entity.position(), slot(-1, entity.getMainHandItem()), slots);
        }

        void track(GroupActivity.Member member, boolean returning) {
            var position = entity.position();
            if (previous != null && previous.distanceToSqr(position) > 16) discontinuity = true;
            previous = position;
            if (member.original() == null) return;
            var home = member.original().position().position();
            var distance = position.distanceTo(Vec3.atBottomCenterOf(new BlockPos(home.x(), home.y(), home.z())));
            distanceFromHome = Math.max(distanceFromHome, distance);
            if (returning && distance > 2) observedAwayAfterDiamond = true;
        }
    }

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer observer;
        final ServerLevel level;
        final Map<String, List<String>> passed = new LinkedHashMap<>();
        final List<Miner> team = new ArrayList<>();
        final List<Audit> audits = new ArrayList<>();
        final List<ModelCall> calls = new ArrayList<>();
        final List<String> workEvents = new ArrayList<>();
        final NoWorkerModel workerModel = new NoWorkerModel();
        final Logger logger = Logger.getLogger("huhutalk.fixture.miningModel");
        final Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { acceptAudit(record.getParameters()); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        String stage = "startup";
        long deadline;
        long readyAt;
        long earliestOrderMillis;
        long sentAt;
        long sentMillis;
        long lastSample = -20;
        int handoffCount;
        int writtenAudits;
        int writtenCalls;
        int writtenWork;
        volatile int leaderEntity = -1;
        Base base;
        DiamondCoopLocalPlayer peer;
        ServerPlayer owner;
        List<Slot> ownerBefore = List.of();
        Group group;
        GroupActivity activity;
        UUID request;
        Message order;
        UUID commissionId;
        String commissionRejection;
        boolean rendezvousArrived;
        boolean replayingField;

        Run(MinecraftServer server, ServerPlayer observer) {
            this.server = server;
            this.observer = observer;
            level = server.overworld();
        }

        void start() throws IOException {
            var data = server.getWorldData();
            var options = data.worldGenOptions();
            require(level == observer.serverLevel() && level.getSeed() == SEED
                    && level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator
                    && options.generateStructures() && !options.generateBonusChest()
                    && data.getGameType() == GameType.SURVIVAL && data.getDifficulty() == Difficulty.NORMAL
                    && !data.isHardcore() && !data.isAllowCommands()
                    && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                    && level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS), "natural_world_settings_mismatch");
            var landing = observer.blockPosition();
            base = RECORDED_CAMP;
            requireRecordedCamp(level, observer);
            if (replaySource != null) removePreviousTeam();
            write("natural-world.json", Map.ofEntries(Map.entry("seed", Long.toString(level.getSeed())),
                    Map.entry("save", world(server).toString()), Map.entry("spawn", level.getSharedSpawnPos().toShortString()),
                    Map.entry("landing", landing.toShortString()), Map.entry("base", base), Map.entry("preset", "minecraft:normal"),
                    Map.entry("referenceRun", REFERENCE_RUN),
                    Map.entry("biome", level.getBiome(base.owner()).unwrapKey().orElseThrow().location().toString()),
                    Map.entry("generator", level.getChunkSource().getGenerator().getClass().getName()),
                    Map.entry("difficulty", "normal"), Map.entry("defaultGameMode", data.getGameType().getName()),
                    Map.entry("bonusChest", false), Map.entry("allowCommands", false)));
            pass("natural-world", "world-start.json", "natural-world.json");
            logger.setLevel(Level.FINEST);
            logger.addHandler(handler);
            peer = new DiamondCoopLocalPlayer(server, replaySource == null ? "DiamondOwner"
                    : replayingField ? "DiamondRetest" : "DiamondReplay");
            enter("joining_survival_owner", 30);
            snapshot();
        }

        private void removePreviousTeam() throws IOException {
            replayingField = FIELD_TEAM.keySet().stream().anyMatch(id -> level.getEntity(id) != null);
            var oldTeam = replayingField ? FIELD_TEAM : PREVIOUS_TEAM;
            var oldOwner = replayingField ? FIELD_OWNER : PREVIOUS_OWNER;
            var previous = new ArrayList<EntityMaid>();
            for (var entry : oldTeam.entrySet()) {
                var entity = level.getEntity(entry.getKey());
                if (!(entity instanceof EntityMaid maid) || !entry.getValue().equals(maid.getName().getString())) {
                    throw new IllegalStateException("copied_save_previous_participant_missing_" + entry.getKey());
                }
                require(oldOwner.equals(maid.getOwnerUUID()) && MaidPicnicMovement.pendingActivity(maid) == null,
                        "copied_save_previous_commission_not_released_" + entry.getKey());
                previous.add(maid);
            }
            for (var maid : previous) maid.discard();
            write("copied-participants.json", Map.of("oldOwner", oldOwner, "removedMaids", oldTeam,
                    "sourceSave", replaySource.toString()));
        }

        void tick() throws IOException {
            if (!observer.isSpectator() || !observer.isAlive() || !observer.connection.getConnection().isConnected()
                    || server.getPlayerList().getPlayer(observer.getUUID()) != observer
                    || observer.getInventory().countItem(Items.DIAMOND) != 0) {
                passed.remove("spectator");
                throw new IllegalStateException("observer_left_spectator_disconnected_or_received_diamond");
            }
            peer.requireConnected();
            if (owner != null) verifyOwner();
            if (sentAt == 0) {
                for (var miner : team) {
                    var maid = miner.entity;
                    require(maid.isAlive() && level.getEntity(maid.getUUID()) == maid && maid.isWithinRestriction(),
                            "maid_lost_before_commission_" + miner.role);
                }
            }
            switch (stage) {
                case "joining_survival_owner" -> {
                    owner = peer.joinedPlayer();
                    if (owner != null) setupTeam();
                }
                case "creating_group" -> {
                    var response = peer.take(request);
                    if (response != null) {
                        require(response.status() == GroupChatPayloads.Status.OK && response.groups().size() == 1,
                                "group_create_failed_" + response.status());
                        group = response.groups().getFirst();
                        require(group.name().equals(GROUP) && group.members().size() == 3
                                && group.member(Actor.player(owner.getUUID())) != null
                                && group.member(Actor.player(observer.getUUID())) == null && team.stream().allMatch(
                                maid -> group.member(maid.actor) != null && owner.getUUID().equals(group.member(maid.actor).owner())),
                                "group_membership_mismatch");
                        trace("owner_group_created", Map.of("owner", playerState(owner), "request", request, "group", group.id()));
                        enter("waiting_for_visible_observer", 45);
                    }
                }
                case "waiting_for_visible_observer" -> ready();
                case "observer_notice" -> {
                    if (System.nanoTime() - readyAt >= NOTICE.toNanos()) submit();
                }
                case "waiting_for_assignment" -> bind();
                case "observing_activity" -> observe();
                default -> throw new IllegalStateException("unexpected_stage_" + stage);
            }
            if (done) return;
            if (level.getGameTime() - lastSample >= 20) snapshot();
            require(System.nanoTime() < deadline, "timeout_" + stage);
        }

        private void verifyOwner() {
            var players = server.getPlayerList();
            var connection = owner.connection.getConnection();
            require(owner != observer && owner.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                    && owner.mayBuild() && !owner.hasPermissions(2) && owner.isAlive() && owner.serverLevel() == level
                    && connection.isConnected() && connection.isMemoryConnection()
                    && players.getPlayer(owner.getUUID()) == owner && players.getPlayers().contains(owner)
                    && level.getEntity(owner.getUUID()) == owner, "commissioner_not_online_in_survival");
            require(owner.position().distanceToSqr(Vec3.atBottomCenterOf(base.owner())) <= 4, "commissioner_left_base");
        }

        private void setupTeam() throws IOException {
            var ownerKit = firstLoginKit(owner);
            var observerKit = replaySource == null ? firstLoginKit(observer) : List.<Slot>of();
            for (var slot : ownerKit) owner.getInventory().setItem(slot.slot(), ItemStack.EMPTY);
            for (var slot : observerKit) observer.getInventory().setItem(slot.slot(), ItemStack.EMPTY);
            require(playerInventory(owner).isEmpty() && playerInventory(observer).isEmpty(), "initial_player_inventory_not_empty");
            trace("first_login_kits_removed", Map.of("commissioner", ownerKit, "observer", observerKit));
            var stand = Vec3.atBottomCenterOf(base.owner());
            owner.teleportTo(stand.x, stand.y, stand.z);
            verifyOwner();
            require(owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone_did_not_fit");
            ownerBefore = playerInventory(owner);
            require(AvailableSites.LLM_SITES.putIfAbsent(workerModel.id(), workerModel) == null, "worker_no_model_site_already_registered");
            team.add(spawn(base.leader(), "领队·酒狐", "leader"));
            team.add(spawn(base.worker(), "队员·禾苗", "worker"));
            var leader = team.getFirst().entity;
            var ai = leader.getAiChatManager();
            require(ai.getLLMSite() instanceof LLMOpenAISite site && official(site) && MODEL.equals(ai.getLLMModel())
                    && MaidSocialModel.directDecision(leader).isPresent()
                    && MaidSocialModel.directDecision(team.getLast().entity).isEmpty(), "unexpected_mining_model_configuration");
            var permission = new SocialPolicyStore.ActivityPermissions(true, true);
            var policy = SpaceService.socialPolicy(server);
            policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.ACTIVE, 0, true, true,
                    SocialPolicyStore.Interaction.OFF).withFreeWorld(true).withActivityPermissions(permission));
            for (var miner : team) {
                policy.setMaidRestrictions(miner.scope, policy.maidRestrictions(miner.scope).withActivityPermissions(permission));
            }
            leaderEntity = leader.getId();
            var camera = base.camera();
            observer.teleportTo(camera.x, camera.y, camera.z);
            observer.lookAt(EntityAnchorArgument.Anchor.EYES, leader.getBoundingBox().getCenter());
            request = UUID.randomUUID();
            peer.send(new Request(request, Action.CREATE, null, 0, GROUP, team.stream().map(miner -> miner.actor).toList()));
            enter("creating_group", 20);
            snapshot();
        }

        private Miner spawn(BlockPos feet, String name, String role) {
            var maid = new EntityMaid(level);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal(name));
            maid.setCustomNameVisible(true);
            maid.setModelId("geckolib:winefox");
            var stand = Vec3.atBottomCenterOf(feet);
            maid.setPos(stand.x, stand.y, stand.z);
            maid.setTask(TaskManager.findTask(ResourceLocation.parse("touhou_little_maid:farm")).orElseThrow());
            maid.setHomeModeEnable(true);
            maid.getSchedulePos().setHomeModeEnable(maid, feet);
            maid.getSchedulePos().setWorkPos(feet);
            maid.setOrderedToSit(true);
            maid.setInSittingPose(true);
            maid.setMaidBackpackType(new BigBackpack());
            var backpack = maid.getAvailableBackpackInv();
            require(backpack.getSlots() == 36, "large_backpack_unavailable");
            for (int i = 0; i < TOOLS.size(); i++) {
                require(backpack.insertItem(i, new ItemStack(TOOLS.get(i)), false).isEmpty(), "wooden_tool_did_not_fit");
            }
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            var ai = maid.getAiChatManager();
            ai.llmSite = role.equals("leader") ? "deepseek" : workerModel.id();
            ai.llmModel = role.equals("leader") ? MODEL : "";
            ai.chatLanguage = "zh_cn";
            ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            require(level.addFreshEntity(maid), "maid_spawn_failed_" + role);
            return new Miner(maid, role);
        }

        private void ready() throws IOException {
            var seen = view;
            if (seen == null || !seen.player().equals(observer.getUUID()) || !seen.spectator() || !seen.visible()
                    || !seen.firstPerson()) return;
            if (!seen.leaderInView()) {
                if (level.getGameTime() % 10 == 0) {
                    observer.lookAt(EntityAnchorArgument.Anchor.EYES, team.getFirst().entity.getBoundingBox().getCenter());
                }
                return;
            }
            var now = Instant.now();
            earliestOrderMillis = now.plus(NOTICE).toEpochMilli();
            write(READY, Map.of("schema", 1, "profile", PROFILE, "readyAt", now.toString(),
                    "earliestOrderEpochMillis", earliestOrderMillis, "minimumWaitSeconds", NOTICE.toSeconds(),
                    "observer", seen, "commissioner", owner.getUUID(), "leaderEntity", team.getFirst().entity.getUUID()));
            readyAt = System.nanoTime();
            pass("spectator", READY, TRACE);
            enter("observer_notice", 95);
        }

        private void submit() throws IOException {
            require(peer.keepAliveReplies() > 0, "commissioner_did_not_answer_keepalive");
            for (var miner : team) {
                var maid = miner.entity;
                var camp = miner == team.getFirst() ? base.leader() : base.worker();
                require(maid.isOrderedToSit() && maid.isAlive() && maid.onGround()
                                && maid.position().distanceToSqr(Vec3.atBottomCenterOf(camp)) <= 9,
                        "maid_did_not_wait_at_camp_" + miner.role);
                maid.setOrderedToSit(false);
                maid.setInSittingPose(false);
                miner.before = miner.sample();
                require(miner.before.alive() && miner.before.loaded() && miner.before.job().homeMode()
                        && miner.before.job().priority() == GroupActivity.Priority.WORK && miner.before.movementActivity() == null
                        && miner.before.hand().count() == 0 && miner.before.backpack().size() == TOOLS.size()
                        && TOOLS.stream().allMatch(tool -> count(miner.before.backpack(), tool) == 1),
                        "initial_maid_inventory_or_work_invalid_" + miner.role);
            }
            require(playerInventory(owner).equals(ownerBefore), "commissioner_inventory_changed_before_commission");
            sentAt = System.nanoTime();
            sentMillis = System.currentTimeMillis();
            trace("order_sent", Map.of("owner", owner.getUUID(), "group", group.id(), "body", ORDER,
                    "earliestOrderEpochMillis", earliestOrderMillis, "sentEpochMillis", sentMillis,
                    "waitedMilliseconds", (sentAt - readyAt) / 1_000_000, "members", team.stream().map(m -> m.before).toList()));
            request = UUID.randomUUID();
            peer.send(new Request(request, Action.SEND, group.id(), 0, ORDER, List.of()));
            enter("waiting_for_assignment", 30);
        }

        private void bind() throws IOException {
            if (order == null) {
                var response = peer.take(request);
                if (response == null) return;
                require(response.status() == GroupChatPayloads.Status.OK && response.messages().size() == 1,
                        "group_order_not_delivered_" + response.status());
                order = response.messages().getFirst();
                require(order.sender().equals(Actor.player(owner.getUUID())) && order.text().equals(ORDER),
                        "group_order_reply_sender_or_body_mismatch");
                write(OWNER_NETWORK, Map.of("owner", playerState(owner), "keepAliveReplies", peer.keepAliveReplies(),
                        "localConnection", owner.connection.getConnection().isMemoryConnection(),
                        "listenerProtocol", owner.connection.protocol().id(), "group", group.id(),
                        "sendRequest", request, "order", order));
                pass("owner-network", OWNER_NETWORK, TRACE);
            }
            require(commissionRejection == null, "commission_rejected/" + commissionRejection);
            if (commissionId == null) return;
            activity = SpaceService.groupActivities(server).find(commissionId).orElse(null);
            if (activity == null) return;
            require(activity.plan().source() == GroupActivity.Source.REAL_AGENT && activity.mining() != null
                    && group.id().equals(activity.plan().groupId())
                    && activity.mining().diamond() != null && activity.mining().reserved() == CALL_BUDGET
                    && activity.plan().endsAt() - activity.plan().startsAt() == RUN_BUDGET.toSeconds() * 20
                    && activity.plan().organizer().equals(team.getFirst().scope)
                    && activity.plan().invitees().equals(team.stream().map(m -> m.scope).toList()), "wrong_expedition_plan");
            trace("commission_bound", Map.of("order", order, "plan", activity.plan(), "modelCallBudget", CALL_BUDGET));
            stage = "observing_activity";
            deadline = sentAt + (System.getenv(SECONDS_ENV) == null ? RUN_BUDGET.plusMinutes(2) : RUN_BUDGET).toNanos();
            snapshot();
        }

        private void observe() throws IOException {
            var prior = activity;
            activity = SpaceService.groupActivities(server).find(prior.plan().id()).orElseThrow();
            var diamond = activity.mining().diamond();
            boolean returning = diamond.stage().ordinal() >= DiamondStage.BRING_BACK.ordinal();
            for (var miner : team) miner.track(member(miner), returning);
            require(activity.mining().used() <= CALL_BUDGET, "diamond_model_budget_exceeded");
            boolean terminal = activity.phase() == GroupActivity.Phase.FINISHED || activity.phase() == GroupActivity.Phase.CANCELLED;
            if (terminal || prior.phase() != activity.phase() || !prior.mining().diamond().equals(diamond)
                    || prior.mining().used() != activity.mining().used()) {
                snapshot();
                verifyWork();
            }
            if (terminal) {
                require(activity.phase() == GroupActivity.Phase.FINISHED && activity.end() == GroupActivity.End.MINING_COMPLETE,
                        "production_ended_" + activity.end() + "/" + diamond.failure());
                verifyRestoration();
                verifyReceipt();
                require(passed.keySet().containsAll(CHECKS), "missing_checks_" + CHECKS.stream().filter(c -> !passed.containsKey(c)).toList());
                finish(null);
                return;
            }
        }

        private void verifyWork() throws IOException {
            var history = GroupChatService.maidHistory(server, team.getFirst().entity, group.id(), 0);
            require(!history.more() && history.messages().contains(order), "commission_missing_from_persistent_history");
            var messages = history.messages();
            write(TRANSCRIPT, messages.stream().map(message -> Map.of("message", message, "display",
                    SystemText.render(message.text(), (key, args) -> Component.translatable(key, args).getString()))).toList());
            var leader = team.getFirst();
            var worker = team.getLast();
            var diamond = activity.mining().diamond();
            if (!passed.containsKey("group-assignment") && diamond.stage() == DiamondStage.ASSIGNED
                    && activity.phase() == GroupActivity.Phase.ACTIVE
                    && team.stream().allMatch(miner -> member(miner).participation() == GroupActivity.Participation.ACTIVE)
                    && notice(messages, leader.actor, "diamond_assigned", worker.entity.getName().getString())) {
                require(rendezvousArrived, "work_started_without_physical_rendezvous");
                write("group-assignment.json", Map.of("activity", activity.plan().id(), "stage", diamond.stage(),
                        "tick", level.getGameTime(), "leader", leader.actor, "worker", worker.actor,
                        "ingotsAtObservation", diamond.produced()));
                pass("group-assignment", "group-assignment.json", TRANSCRIPT, TRACE);
            }
            var wood = audits.stream().filter(audit -> audit.event().equals("wood_harvest")
                    && audit.receipt().get("broken").getAsBoolean()
                    && audit.receipt().getAsJsonObject("pickup").get("proven_items").getAsInt() > 0).toList();
            if (!passed.containsKey("opening-wood") && !wood.isEmpty()) {
                write("opening-wood.json", wood);
                pass("opening-wood", "opening-wood.json", TRACE);
            }
            var firstIngot = audit("iron_collected");
            if (!passed.containsKey("worker-first-ingot") && firstIngot != null && diamond.produced() >= 1
                    && firstIngot.entity().equals(worker.entity.getUUID())
                    && firstIngot.receipt().getAsJsonObject("pickup").get("proven_items").getAsInt() == 1
                    && notice(messages, worker.actor, "diamond_iron_report", 1)) {
                write("worker-first-ingot.json", firstIngot);
                pass("worker-first-ingot", "worker-first-ingot.json", TRANSCRIPT, TRACE);
            }
            if (!passed.containsKey("worker-three-ingots") && diamond.produced() == 3) {
                verifyIronBatch(worker, messages);
            }
            var craft = audit("iron_pick_craft");
            if (craft != null && craft.entity().equals(leader.entity.getUUID()) && handoffCount == 3
                    && diamond.handedOver() == 3 && notice(messages, worker.actor, "diamond_handoff", 3)
                    && notice(messages, leader.actor, "diamond_pick_ready")
                    && craft.receipt().get("recipe").getAsString().equals("minecraft:iron_pickaxe")
                    && craft.receipt().get("crafting_table_used").getAsBoolean()
                    && craft.receipt().get("net_gain").getAsInt() == 1
                    && consumed(craft, "minecraft:iron_ingot") == 3
                    && consumed(craft, "minecraft:stick") == 2
                    && audits.stream().noneMatch(audit -> audit.entity().equals(leader.entity.getUUID())
                    && audit.tick() < craft.tick() && audit.event().equals("production")
                    && audit.receipt().get("phase").getAsString().equals("gathering_stone"))) {
                write("handoff-used.json", craft);
                pass("handoff-used", "handoff-used.json", TRANSCRIPT, TRACE);
            }
            var mined = audit("diamond_break");
            if (mined != null && diamond.ore() != null && mined.entity().equals(leader.entity.getUUID())) {
                var receipt = mined.receipt();
                var ore = diamond.ore();
                var block = receipt.get("block_before").getAsString();
                var pos = receipt.getAsJsonObject("target");
                if ((block.equals("minecraft:diamond_ore") || block.equals("minecraft:deepslate_diamond_ore"))
                        && pos.get("x").getAsInt() == ore.x() && pos.get("y").getAsInt() == ore.y() && pos.get("z").getAsInt() == ore.z()
                        && receipt.get("broken").getAsBoolean() && !block.equals(receipt.get("block_after").getAsString())
                        && receipt.getAsJsonObject("tool").get("item").getAsString().equals("minecraft:iron_pickaxe")
                        && receipt.getAsJsonObject("pickup").get("proven_items").getAsInt() == 1) {
                    write("first-diamond-break.json", mined);
                    pass("diamond-mined", "first-diamond-break.json", TRACE);
                }
            }
        }

        private void verifyIronBatch(Miner worker, List<Message> messages) throws IOException {
            var starts = audits.stream().filter(audit -> audit.event().equals("iron_batch_started")).toList();
            var pickups = audits.stream().filter(audit -> audit.event().equals("iron_collected")).toList();
            if (starts.size() != 1 || pickups.size() != 3) return;
            var start = starts.getFirst();
            var furnace = start.receipt().getAsJsonObject("furnace");
            var action = start.receipt().get("action_id");
            if (!start.entity().equals(worker.entity.getUUID()) || start.receipt().get("input_count").getAsInt() != 3
                    || pickups.stream().anyMatch(pickup -> !pickup.entity().equals(start.entity())
                    || !pickup.receipt().get("action_id").equals(action)
                    || !pickup.receipt().getAsJsonObject("furnace").equals(furnace)
                    || pickup.receipt().getAsJsonObject("pickup").get("proven_items").getAsInt() != 1)) return;
            for (int ingot = 1; ingot <= 3; ingot++) {
                if (!notice(messages, worker.actor, "diamond_iron_report", ingot)) return;
            }
            write("worker-three-ingots.json", Map.of("start", start, "pickups", pickups));
            pass("worker-three-ingots", "worker-three-ingots.json", TRANSCRIPT, TRACE);
        }

        private void verifyRestoration() throws IOException {
            for (var miner : team) {
                require(restoredAtCamp(miner)
                        && miner.observedAwayAfterDiamond && !miner.discontinuity, "maid_return_or_job_unproven_" + miner.role);
            }
            write("team-restored.json", Map.of("activity", activity, "members", team.stream().map(miner -> Map.of(
                    "before", miner.before, "after", miner.sample(), "maxDistanceFromHome", miner.distanceFromHome,
                    "observedAwayAfterDiamond", miner.observedAwayAfterDiamond, "movementDiscontinuity", miner.discontinuity)).toList()));
            pass("team-restored", "team-restored.json", TRACE);
        }

        private boolean restoredAtCamp(Miner miner) {
            var member = member(miner);
            var after = miner.sample();
            return member.participation() == GroupActivity.Participation.RESTORED && member.returned() != null
                    && member.original() != null && miner.before != null && sameJob(miner.before.job(), member.original())
                    && sameJob(member.original(), after.job()) && after.movementActivity() == null
                    && after.loaded() && after.alive() && MaidPicnicMovement.arrived(miner.entity, member.original().position());
        }

        private void recordClosure() throws IOException {
            if (activity == null) return;
            var diamond = activity.mining().diamond();
            boolean autonomous = diamond.failure().equals("leader_requested_return")
                    || diamond.failure().equals("leader_requested_help");
            boolean restored = team.size() == 2 && team.stream().allMatch(miner -> restoredAtCamp(miner) && !miner.discontinuity);
            var closure = state();
            closure.put("leaderCallLimit", CALL_BUDGET);
            closure.put("workTimeLimitSeconds", RUN_BUDGET.toSeconds());
            closure.put("dispatches", calls.stream().filter(call -> call.event().equals("dispatch")).toList());
            closure.put("autonomousReturnRequested", autonomous);
            closure.put("bothRestoredAtCamp", restored);
            closure.put("diamondMined", passed.containsKey("diamond-mined"));
            closure.put("diamondDelivered", passed.containsKey("inventory-receipt"));
            write(CLOSURE, closure);
            if (autonomous && restored && activity.phase() == GroupActivity.Phase.CANCELLED) {
                pass("autonomous-safe-return", CLOSURE, TRACE);
            }
        }

        private void verifyReceipt() throws IOException {
            var after = playerInventory(owner);
            var leader = team.getFirst();
            var mined = audit("diamond_break");
            var craft = audit("iron_pick_craft");
            long dispatches = calls.stream().filter(call -> call.event().equals("dispatch")).count();
            boolean validCalls = CALL_BUDGET == 0 ? calls.isEmpty()
                    : dispatches > 0 && dispatches <= CALL_BUDGET
                    && calls.stream().allMatch(call -> call.maid().equals(leader.scope.maidId())
                    && call.provider().equals("deepseek") && call.model().equals(MODEL))
                    && calls.stream().anyMatch(call -> call.reply() != null && call.reply().status() == SocialPolicyStore.Status.SUCCEEDED);
            require(validCalls && dispatches == activity.mining().used(), "real_leader_model_calls_unproven");
            require(activity.mining().diamond().stage() == DiamondStage.DELIVERED && craft != null && mined != null
                    && count(ownerBefore, Items.DIAMOND) == 0 && count(after, Items.DIAMOND) == 1
                    && team.stream().map(Miner::sample).allMatch(maid -> count(maid.backpack(), Items.DIAMOND) == 0
                    && !maid.hand().item().equals(itemId(Items.DIAMOND))) && observer.getInventory().countItem(Items.DIAMOND) == 0,
                    "diamond_inventory_transfer_unproven");
            server.saveEverything(true, true, true);
            var savedPlayer = world(server).resolve("playerdata").resolve(owner.getUUID() + ".dat");
            var savedInventory = NbtIo.readCompressed(savedPlayer, NbtAccounter.unlimitedHeap()).getList("Inventory", Tag.TAG_COMPOUND);
            int savedCount = 0;
            for (int i = 0; i < savedInventory.size(); i++) {
                var stack = savedInventory.getCompound(i);
                if (stack.getString("id").equals(itemId(Items.DIAMOND))) savedCount += stack.getInt("count");
            }
            require(savedCount == 1, "diamond_missing_from_saved_commissioner_inventory");
            write(RECEIPT, Map.of("activityId", activity.plan().id(), "owner", owner.getUUID(), "observer", observer.getUUID(),
                    "ownerBefore", ownerBefore, "ownerAfter", after, "observerAfter", playerInventory(observer),
                    "savedPlayer", savedPlayer.toString(), "savedDiamondCount", savedCount,
                    "firstBreak", mined, "pickCraft", craft));
            pass("inventory-receipt", RECEIPT, TRACE);
        }

        private GroupActivity.Member member(Miner miner) {
            return activity.members().stream().filter(member -> member.scope().equals(miner.scope)).findFirst().orElseThrow();
        }

        private void acceptAudit(Object[] fields) {
            if (fields == null || !server.isSameThread()) return;
            if (sentAt != 0 && fields.length == 3 && fields[0] instanceof UUID id && fields[1] instanceof String event
                    && event.startsWith("diamond_admission_") && fields[2] instanceof String detail
                    && (commissionId == null || commissionId.equals(id))) {
                commissionId = id;
                workEvents.add(event + "/" + detail);
                if (event.equals("diamond_admission_rejected")) commissionRejection = detail;
                if (event.equals("diamond_admission_rendezvous_arrived")) rendezvousArrived = true;
                return;
            }
            if (activity == null) return;
            var id = activity.plan().id();
            if (fields.length == 4 && id.toString().equals(fields[0]) && fields[1] instanceof UUID entity
                    && fields[2] instanceof String event && fields[3] instanceof String receipt) {
                audits.add(new Audit(event, level.getGameTime(), entity, JsonParser.parseString(receipt).getAsJsonObject()));
            } else if (fields.length == 3 && id.equals(fields[0]) && fields[1] instanceof String event
                    && fields[2] instanceof String detail) {
                workEvents.add(event + "/" + detail);
                if (event.equals("diamond_iron_moved")) {
                    var transfer = team.getLast().scope.maidId() + "/" + team.getFirst().scope.maidId() + "/";
                    if (detail.startsWith(transfer)) handoffCount += Integer.parseInt(detail.substring(transfer.length()));
                }
            } else if (fields.length == 8 && id.equals(fields[0]) && fields[1] instanceof String maid
                    && fields[2] instanceof Integer milestone && fields[3] instanceof String provider
                    && fields[4] instanceof String model && fields[5] instanceof String event) {
                calls.add(new ModelCall(maid, milestone, provider, model, event,
                        fields[6] instanceof SocialModel.Reply reply ? reply : null,
                        fields[7] instanceof String failure ? failure : null));
            }
        }

        private Audit audit(String event) {
            return audits.stream().filter(audit -> audit.event().equals(event)).findFirst().orElse(null);
        }

        private int consumed(Audit craft, String item) {
            return craft.receipt().getAsJsonArray("consumed").asList().stream().map(element -> element.getAsJsonObject())
                    .filter(stack -> stack.get("item").getAsString().equals(item))
                    .mapToInt(stack -> stack.get("count").getAsInt()).sum();
        }

        private void snapshot() throws IOException {
            while (writtenAudits < audits.size()) trace("production_audit", audits.get(writtenAudits++));
            while (writtenCalls < calls.size()) trace("model_call", calls.get(writtenCalls++));
            while (writtenWork < workEvents.size()) trace("group_work", workEvents.get(writtenWork++));
            lastSample = level.getGameTime();
            var state = state();
            write(PROGRESS, state);
            trace("progress", state);
        }

        private Map<String, Object> state() {
            var state = new LinkedHashMap<String, Object>();
            state.put("stage", stage);
            state.put("updatedAt", Instant.now().toString());
            state.put("uptimeSinceOrderSeconds", sentAt == 0 ? 0 : (System.nanoTime() - sentAt) / 1_000_000_000);
            state.put("groupId", group == null ? null : group.id());
            state.put("activity", activity);
            state.put("owner", owner == null ? null : playerState(owner));
            state.put("observer", playerState(observer));
            state.put("observerView", view);
            state.put("team", team.stream().map(Miner::sample).toList());
            state.put("lastAudit", audits.isEmpty() ? null : audits.getLast());
            state.put("lastWorkEvent", workEvents.isEmpty() ? null : workEvents.getLast());
            state.put("lastModelCall", calls.isEmpty() ? null : calls.getLast());
            return state;
        }

        void finish(Throwable failure) {
            if (failure != null) HuhuTalk.LOGGER.error("Diamond expedition ended at {}", stage, failure);
            try {
                recordClosure();
                if (failure != null) {
                    server.saveEverything(true, true, true);
                    snapshot();
                    var diagnostic = state();
                    diagnostic.put("reason", failure.toString());
                    diagnostic.put("seed", Long.toString(SEED));
                    diagnostic.put("save", world(server).toString());
                    diagnostic.put("trace", TRACE);
                    write(FAILURE, diagnostic);
                }
                report(passed, stage, activity == null ? null : activity.plan().id(), failure);
            } catch (IOException | RuntimeException error) {
                HuhuTalk.LOGGER.error("Could not write diamond expedition evidence", error);
            } finally {
                logger.removeHandler(handler);
                AvailableSites.LLM_SITES.remove(workerModel.id(), workerModel);
                if (peer != null) peer.close();
                done = true;
            }
        }

        private void pass(String id, String... evidence) {
            passed.put(id, List.of(evidence));
        }

        private void enter(String next, int seconds) {
            stage = next;
            deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        }

        private void trace(String event, Object data) throws IOException {
            var line = new LinkedHashMap<String, Object>();
            line.put("event", event);
            line.put("tick", level.getGameTime());
            line.put("at", Instant.now().toString());
            line.put("activityId", activity == null ? null : activity.plan().id());
            line.put("data", data);
            Files.writeString(output().resolve(TRACE), JSON.toJson(line) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }

    private static void requireRecordedCamp(ServerLevel level, ServerPlayer observer) {
        var camp = RECORDED_CAMP;
        require(camp.owner().equals(surfaceStand(level, camp.owner()))
                && camp.leader().equals(campArm(level, camp.owner(), Direction.NORTH))
                && camp.worker().equals(campArm(level, camp.owner(), Direction.EAST)),
                "recorded_natural_camp_stands_changed");
        var eye = camp.camera().add(0, observer.getEyeHeight(), 0);
        var focus = Vec3.atBottomCenterOf(camp.leader()).add(0, .8, 0);
        require(clearCampCell(level, BlockPos.containing(camp.camera())) && clearCampCell(level, BlockPos.containing(eye))
                && level.clip(new ClipContext(eye, focus, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, observer))
                    .getType() == HitResult.Type.MISS, "recorded_camp_camera_blocked");
    }

    private static BlockPos campArm(ServerLevel level, BlockPos owner, Direction direction) {
        var middle = surfaceStand(level, owner.relative(direction));
        var end = surfaceStand(level, owner.relative(direction, 2));
        return campStep(level, owner, middle) && campStep(level, middle, end) ? end : null;
    }

    private static boolean campStep(ServerLevel level, BlockPos from, BlockPos to) {
        if (to == null) return false;
        int rise = to.getY() - from.getY();
        if (rise == 0) return true;
        if (Math.abs(rise) > 1) return false;
        var lower = rise > 0 ? from : to;
        return clearCampCell(level, lower.above(2));
    }

    private static BlockPos surfaceStand(ServerLevel level, BlockPos column) {
        if (!level.hasChunkAt(column) || !level.getWorldBorder().isWithinBounds(column)) return null;
        var feet = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);
        for (int depth = 0; depth <= CANOPY_DEPTH; depth++, feet = feet.below()) {
            var ground = feet.below();
            if (!level.isInWorldBounds(ground)) return null;
            var floor = level.getBlockState(ground);
            if (floor.is(BlockTags.LOGS) || floor.is(BlockTags.LEAVES)) continue;
            if (!safeCampBlock(floor)) return null;
            if (floor.isFaceSturdy(level, ground, Direction.UP)) {
                return clearCampCell(level, feet) && clearCampCell(level, feet.above()) ? feet : null;
            }
            // Reach the ground below an overhang through air or passable plants only.
            if (!floor.getCollisionShape(level, ground).isEmpty()) return null;
        }
        return null;
    }

    private static boolean clearCampCell(ServerLevel level, BlockPos pos) {
        if (!level.isInWorldBounds(pos)) return false;
        var state = level.getBlockState(pos);
        return safeCampBlock(state) && state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean safeCampBlock(BlockState state) {
        return state.getFluidState().isEmpty() && !state.is(Blocks.MAGMA_BLOCK) && !state.is(Blocks.POWDER_SNOW)
                && !state.is(Blocks.FIRE) && !state.is(Blocks.SOUL_FIRE) && !state.is(Blocks.CACTUS)
                && !state.is(Blocks.SWEET_BERRY_BUSH) && !state.is(Blocks.WITHER_ROSE)
                && !state.is(Blocks.CAMPFIRE) && !state.is(Blocks.SOUL_CAMPFIRE);
    }

    private static List<Slot> firstLoginKit(ServerPlayer player) {
        var items = playerInventory(player);
        require(items.size() == FIRST_LOGIN_KIT.size()
                && items.stream().allMatch(slot -> slot.count() == 1 && slot.damage() == 0)
                && items.stream().map(Slot::item).collect(Collectors.toSet()).equals(FIRST_LOGIN_KIT),
                "unexpected_first_login_inventory_" + player.getGameProfile().getName());
        return items;
    }

    private static List<Slot> playerInventory(ServerPlayer player) {
        var inventory = player.getInventory();
        var slots = new ArrayList<Slot>();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (!stack.isEmpty()) slots.add(slot(i, stack));
        }
        return slots;
    }

    private static Map<String, ?> playerState(ServerPlayer player) {
        return Map.of("id", player.getUUID(), "position", player.position(), "alive", player.isAlive(),
                "health", player.getHealth(), "inventory", playerInventory(player),
                "mode", player.gameMode.getGameModeForPlayer().getName(), "mayBuild", player.mayBuild(),
                "connected", player.connection.getConnection().isConnected());
    }

    private static Slot slot(int index, ItemStack stack) {
        return new Slot(index, itemId(stack.getItem()), stack.getCount(), stack.getDamageValue());
    }

    private static int count(List<Slot> slots, Item item) {
        var id = itemId(item);
        return slots.stream().filter(slot -> slot.item().equals(id)).mapToInt(Slot::count).sum();
    }

    private static String itemId(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    static boolean sameJob(Original a, Original b) {
        return a.entity().equals(b.entity()) && a.taskId().equals(b.taskId()) && a.homeMode() == b.homeMode()
                && a.sitting() == b.sitting() && a.followingOwner() == b.followingOwner() && a.schedule().equals(b.schedule())
                && Objects.equals(a.scheduleMode(), b.scheduleMode()) && Objects.equals(a.work(), b.work())
                && Objects.equals(a.idle(), b.idle()) && Objects.equals(a.sleep(), b.sleep())
                && Objects.equals(a.restriction(), b.restriction()) && a.restrictionRadius() == b.restrictionRadius();
    }

    private static boolean notice(List<Message> messages, Actor actor, String key, Object... args) {
        var text = SystemText.of(PREFIX + key, args);
        return messages.stream().anyMatch(message -> message.sender().equals(actor) && message.text().equals(text));
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    private static void write(String file, Object data) throws IOException {
        Files.createDirectories(output());
        var temporary = Files.createTempFile(output(), ".diamond-evidence-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(data));
            Files.move(temporary, output().resolve(file), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void report(Map<String, List<String>> passed, String stage, UUID activityId, Throwable failure) throws IOException {
        var checks = new LinkedHashMap<String, Object>();
        for (var check : CHECKS) {
            var files = passed.get(check);
            checks.put(check, Map.of("status", files == null ? "failed" : "passed", "evidence", files == null ? List.of(FAILURE) : files));
        }
        passed.forEach((check, files) -> checks.putIfAbsent(check, Map.of("status", "passed", "evidence", files)));
        var result = new LinkedHashMap<String, Object>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("completed", true);
        result.put("model", MODEL);
        result.put("stage", stage);
        result.put("activityId", activityId);
        result.put("failure", failure == null ? null : failure.toString());
        result.put("checks", checks);
        write("acceptance.json", result);
    }

    private static void startupFailure(Throwable failure) {
        HuhuTalk.LOGGER.error("Diamond expedition could not start", failure);
        try {
            write(FAILURE, Map.of("stage", "startup", "reason", failure.toString(), "seed", Long.toString(SEED),
                    "save", naturalWorld().toString(), "worldRequested", worldRequested));
            report(Map.of(), "startup", null, failure);
        } catch (IOException error) {
            HuhuTalk.LOGGER.error("Could not write diamond startup evidence", error);
        } finally {
            done = true;
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
