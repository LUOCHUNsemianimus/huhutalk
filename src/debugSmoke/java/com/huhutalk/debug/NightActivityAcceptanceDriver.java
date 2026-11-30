package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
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
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.space.SpaceModels.MaidVisibility;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.social.GroupActivity.Consent;
import com.huhutalk.core.social.GroupActivity.End;
import com.huhutalk.core.social.GroupActivity.Participation;
import com.huhutalk.core.social.GroupActivity.Phase;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.space.SpaceStore;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.items.IItemHandler;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightActivityAcceptanceDriver {
    private static final String PROFILE = "night-activity";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String PREFIX = "gui.huhutalk.group_chat.picnic.";
    private static final String PERMISSION = "activity-permission";
    private static final String DEPARTURE = "departure";
    private static final String SHARE = "share-return";
    private static final String RECOVERY = "cancel-recover";
    private static final List<String> CHECKS = List.of(PERMISSION, DEPARTURE, SHARE, RECOVERY);
    private static final int INVENTORY_STABLE_TICKS = 10;
    private static final int CONTROL_BASE_HALF_WIDTH = 5;
    private static final int CONTROL_BASE_HALF_DEPTH = 4;
    private static final Scheduling CLOSED = new Scheduling(false, 0, 1);
    private static final Scheduling OPENING = new Scheduling(true, 0, 1);
    private static final Gson JSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
    private static volatile Run run;
    private static volatile boolean done;

    private NightActivityAcceptanceDriver() {}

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
        if (server.isDedicatedServer() || !world(server).equals(expectedWorld())) return;
        var current = run;
        if (current == null || !current.entityIds.contains(maid.getUUID())) {
            event.setCanceled(true);
        } else if (current.step == Step.REOPEN && server != current.activeServer) {
            current.loaded.put(maid.getUUID(), observe(maid));
        }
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
            HuhuTalk.LOGGER.error("Night activity server fixture failed", failure);
            finish(failure.toString());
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
        var current = run;
        if (current == null || (current.step != Step.REOPEN && current.step != Step.FIXTURE_REOPEN)) return;
        try {
            current.reopen(mc);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Night activity world reopen failed", failure);
            finish(failure.toString());
        }
    }

    private enum Step { WARMUP, MODEL, FIXTURE_REOPEN, FIXTURE_MODEL, MODEL_DEPARTURE, MODEL_ARRIVAL, MODEL_RETURN,
        MODEL_SETTLEMENT, DENIED, NORMAL_PLAN, NORMAL_DEPARTURE, NORMAL_ARRIVAL, NORMAL_RETURN, NORMAL_SETTLEMENT,
        RECALL_DEPARTURE, RECALL_RETURN, RESTART_DEPARTURE, REOPEN }

    private record ModelReply(UUID request, String raw, boolean picnicOffered, String choice, String parsedMessage) {}

    private record EntityState(GroupActivity.Original state, UUID activity, String navigationTarget) {}

    private record ControlSample(GroupActivity.Original expected, EntityState actual, boolean brainMoving,
                                 boolean randomWalkEnabled, GroupActivity.Place walkTarget, String walkTargetType, UUID planId,
                                 GroupActivity.Place destination, Double distanceToPlanSquared,
                                 GroupActivity.Member membership) {}

    private static final class PicnicModelFixture implements AutoCloseable {
        private static final String SITE = "night-activity-loopback";
        private static final String REPLY = """
                {"choice":"propose_picnic","message":"我们要不要一起去野餐？有谁想参加？"}
                """.strip();
        private final AtomicInteger requests = new AtomicInteger();
        private final HttpServer http;
        private final LLMOpenAISite site;

        PicnicModelFixture() throws IOException {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            site = new LLMOpenAISite(SITE, ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                    "http://127.0.0.1:" + http.getAddress().getPort() + "/chat/completions", true, "synthetic-fixture",
                    Map.of(), List.of(new LLMOpenAISite.ModelEntry(SITE)));
            try {
                require(AvailableSites.LLM_SITES.putIfAbsent(SITE, site) == null, "fixture_model_already_registered");
                http.createContext("/chat/completions", exchange -> {
                    try (exchange) {
                        byte[] body = exchange.getRequestBody().readNBytes(16_385);
                        if (!"POST".equals(exchange.getRequestMethod()) || body.length > 16_384
                                || requests.incrementAndGet() != 1) {
                            exchange.sendResponseHeaders(400, -1);
                            return;
                        }
                        var response = JSON.toJson(Map.of("id", SITE, "object", "chat.completion", "model", SITE,
                                "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                                        "message", Map.of("role", "assistant", "content", REPLY))),
                                "usage", Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2)));
                        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                });
                http.start();
            } catch (RuntimeException failure) {
                close();
                throw failure;
            }
        }

        @Override
        public void close() {
            http.stop(0);
            AvailableSites.LLM_SITES.remove(SITE, site);
        }
    }

    private static final class Run {
        MinecraftServer activeServer;
        ServerPlayer activePlayer;
        final Path root;
        final UUID ownerId;
        final UUID visitor = UUID.randomUUID();
        final List<UUID> entityIds = new ArrayList<>();
        final Map<UUID, EntityState> loaded = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> evidence = new LinkedHashMap<>();
        final Set<String> passed = new java.util.HashSet<>();
        final Logger replyLog = Logger.getLogger("huhutalk.fixture.groupReply");
        final Handler replyObserver = new Handler() {
            @Override public void publish(LogRecord record) {
                Object[] fields = record.getParameters();
                reply = new ModelReply(UUID.fromString(fields[0].toString()), java.util.Objects.toString(fields[1], null),
                        Boolean.TRUE.equals(fields[2]), java.util.Objects.toString(fields[4], null),
                        java.util.Objects.toString(fields[3], null));
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        final WorldPolicy active = new WorldPolicy(Activity.ACTIVE, 0, true, false, Interaction.OFF)
                .withFreeWorld(true).withActivityPermissions(new ActivityPermissions(true, true));
        volatile Step step;
        volatile long deadline;
        volatile String reopenFailure;
        volatile ModelReply reply;
        UUID realRequest;
        UUID fixtureRequest;
        PicnicModelFixture fixtureModel;
        byte[] policyBeforeLiveSample;
        List<EntityMaid> maids;
        List<String> stableIds;
        Map<String, List<ItemStack>> warmupSlots;
        Map<String, List<ItemStack>> baseline;
        List<GroupActivity.Original> controlsBefore;
        Group sampleGroup;
        Group group;
        GroupActivity current;
        GroupActivity beforeReload;
        GroupActivity normalDone;
        GroupActivity recallDone;
        GroupActivity maidOutingDone;
        Post originalPost;
        Map<String, List<UUID>> originalPostIds;
        Request normalProposal;
        long slotsStableSince;
        long sentAt;
        boolean disconnected;
        boolean openIssued;
        boolean normalReturning;
        boolean maidReturning;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            activeServer = server;
            activePlayer = owner;
            ownerId = owner.getUUID();
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && owner.serverLevel() == server.overworld(),
                    "isolated_world_mismatch");
            for (String check : CHECKS) evidence.put(check, new LinkedHashMap<>());
            move(Step.WARMUP, 30);
        }

        void move(Step next, int seconds) {
            deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
            step = next;
        }

        void tick(MinecraftServer server, ServerPlayer owner) throws IOException {
            require(ownerId.equals(owner.getUUID()), "owner_changed");
            require(System.nanoTime() < deadline, "timeout_" + step);
            if (step == Step.REOPEN) {
                if (server != activeServer) verifyReload(server, owner);
                return;
            }
            if (step == Step.FIXTURE_REOPEN) {
                if (server != activeServer) startFixtureModel(server, owner);
                return;
            }
            require(server == activeServer && owner == activePlayer, "unexpected_server_or_player");
            if (maids == null) {
                setup(server, owner);
                return;
            }
            var policy = SpaceService.socialPolicy(server);
            var tickEvidence = evidence.get(switch (step) {
                case WARMUP, MODEL, FIXTURE_REOPEN, FIXTURE_MODEL, MODEL_DEPARTURE, MODEL_ARRIVAL,
                        MODEL_RETURN, MODEL_SETTLEMENT, DENIED -> PERMISSION;
                case NORMAL_PLAN, NORMAL_DEPARTURE -> DEPARTURE;
                case NORMAL_ARRIVAL, NORMAL_RETURN, NORMAL_SETTLEMENT -> SHARE;
                default -> RECOVERY;
            });
            if (current != null) {
                current = SpaceService.groupActivities(server).find(current.plan().id()).orElseThrow();
                tickEvidence.put("lastActivity", current);
            }
            if (baseline != null) verifyControls(owner, tickEvidence, false);
            switch (step) {
                case WARMUP -> {
                    if (!settleInventory(owner)) return;
                    sample(owner, false);
                }
                case MODEL, FIXTURE_MODEL -> checkModel(server, owner, step == Step.FIXTURE_MODEL);
                case MODEL_DEPARTURE -> {
                    if (!departed(2)) return;
                    capture(PERMISSION, "maidOutingWalking", owner);
                    move(Step.MODEL_ARRIVAL, 45);
                }
                case MODEL_ARRIVAL -> {
                    if (!allArrived() || gathering() == null) return;
                    capture(PERMISSION, "maidOutingArrived", owner);
                    move(Step.MODEL_RETURN, 250);
                }
                case MODEL_RETURN -> {
                    if (current.phase() == Phase.RETURNING && !maidReturning) {
                        maidReturning = true;
                        require(current.end() == End.SCHEDULE_ENDED
                                && server.overworld().getGameTime() >= current.plan().endsAt(), "maid_return_before_schedule_end");
                        capture(PERMISSION, "maidOutingReturning", owner);
                    }
                    if (!current.terminal()) return;
                    require(maidReturning && current.phase() == Phase.FINISHED, "model_picnic_did_not_finish");
                    returned(current, maids, End.SCHEDULE_ENDED);
                    capture(PERMISSION, "maidOutingReturned", owner);
                    move(Step.MODEL_SETTLEMENT, 15);
                }
                case MODEL_SETTLEMENT -> {
                    var gathered = gathering();
                    if (!settled(gathered)) return;
                    require(journalActivities(sampleGroup).equals(List.of(current)), "maid_outing_journal_mismatch");
                    evidence.get(PERMISSION).put("maidOutingSettlement", gathered);
                    evidence.get(PERMISSION).put("maidOutingJournal", current);
                    maidOutingDone = current;
                    setupPermission(owner);
                }
                case DENIED -> {
                    if (!canSend()) return;
                    send(owner, command("/picnic"));
                    var denied = history(server, group);
                    require(denied.size() == 1 && denied.getFirst().sender().equals(Actor.player(ownerId))
                            && journalActivities(group).isEmpty(), "world_permission_did_not_block_picnic");
                    evidence.get(PERMISSION).put("worldDisabledTranscript", denied);
                    evidence.get(PERMISSION).put("worldDisabledPolicy", policy.world());
                    policy.setWorld(active);
                    move(Step.NORMAL_PLAN, 15);
                }
                case NORMAL_PLAN -> {
                    if (!canSend()) return;
                    normalProposal = command("/picnic");
                    propose(owner, normalProposal, DEPARTURE);
                    passed.add(PERMISSION);
                    move(Step.NORMAL_DEPARTURE, 45);
                }
                case NORMAL_DEPARTURE -> {
                    if (normalProposal != null && canSend()) {
                        var transcript = history(server, group);
                        send(owner, normalProposal);
                        require(history(server, group).equals(transcript) && activities(server, group).equals(List.of(current)),
                                "proposal_replay_changed_transcript_or_activity");
                        evidence.get(DEPARTURE).put("replayedRequest", normalProposal);
                        normalProposal = null;
                    }
                    if (normalProposal != null || !canSend() || !departed(2)) return;
                    capture(DEPARTURE, "walking", owner);
                    contact(owner, DEPARTURE, "contact", "walking");
                    passed.add(DEPARTURE);
                    move(Step.NORMAL_ARRIVAL, 45);
                }
                case NORMAL_ARRIVAL -> {
                    if (!allArrived() || !canSend()) return;
                    capture(SHARE, "arrived", owner);
                    contact(owner, SHARE, "status", "arrived");
                    move(Step.NORMAL_RETURN, 250);
                }
                case NORMAL_RETURN -> {
                    if (current.phase() == Phase.RETURNING && !normalReturning) {
                        normalReturning = true;
                        require(current.end() == End.SCHEDULE_ENDED
                                && server.overworld().getGameTime() >= current.plan().endsAt(), "return_before_schedule_end");
                        capture(SHARE, "naturalReturning", owner);
                    }
                    if (!current.terminal()) return;
                    require(normalReturning && current.phase() == Phase.FINISHED, "natural_return_missing");
                    returned(current, maids, End.SCHEDULE_ENDED);
                    capture(SHARE, "naturalRestored", owner);
                    normalDone = current;
                    move(Step.NORMAL_SETTLEMENT, 15);
                }
                case NORMAL_SETTLEMENT -> {
                    if (!canSend()) return;
                    originalPost = checkShare(server, current);
                    if (originalPost == null) return;
                    passed.add(SHARE);
                    propose(owner, command("/picnic"), RECOVERY);
                    move(Step.RECALL_DEPARTURE, 45);
                }
                case RECALL_DEPARTURE -> {
                    if (!canSend() || !departed(9)) return;
                    interrupt(owner, "recall", End.RECALLED);
                    move(Step.RECALL_RETURN, 45);
                }
                case RECALL_RETURN -> {
                    if (!current.terminal() || !canSend()) return;
                    returned(current, maids, End.RECALLED);
                    require(gathering() == null, "recalled_before_arrival_but_shared");
                    capture(RECOVERY, "recallRestored", owner);
                    recallDone = current;
                    propose(owner, command("/picnic"), RECOVERY);
                    move(Step.RESTART_DEPARTURE, 45);
                }
                case RESTART_DEPARTURE -> {
                    if (!canSend() || !departed(16)) return;
                    interrupt(owner, "cancel", End.CANCELLED_BY_OWNER);
                    beforeReload = current;
                    require(server.saveEverything(true, true, false), "world_save_failed");
                    evidence.get(RECOVERY).put("savedReturningJournal", current);
                    write(RECOVERY + ".json", evidence.get(RECOVERY));
                    beginReopen(Step.REOPEN);
                }
                case REOPEN, FIXTURE_REOPEN -> throw new IllegalStateException("Reload must use the reopened server");
            }
        }

        void setup(MinecraftServer server, ServerPlayer owner) throws IOException {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            var level = owner.serverLevel();
            level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
            level.setDayTime(3000);
            var near = owner.blockPosition();
            var origin = near.atY(Math.min(level.getMaxBuildHeight() - 8, Math.max(112, near.getY() + 20)));
            var picnic = origin.offset(12, 0, 0);
            for (var ground : BlockPos.betweenClosed(origin.offset(-16, -1, -8), origin.offset(16, -1, 8))) {
                level.setBlockAndUpdate(ground, Blocks.STONE.defaultBlockState());
                int x = ground.getX() - origin.getX();
                int z = ground.getZ() - origin.getZ();
                // Two work areas west of the arena let TLM navigate without sharing the picnic route.
                boolean edge = x == -16 || x == -6 || x == 16 || Math.abs(z) == 8 || (x < -6 && z == 0);
                for (int dy = 1; dy <= 3; dy++) {
                    level.setBlockAndUpdate(ground.above(dy), (edge && dy <= 2 ? Blocks.STONE : Blocks.AIR).defaultBlockState());
                }
            }
            for (var ground : BlockPos.betweenClosed(picnic.offset(-1, -1, -2), picnic.offset(1, -1, 2))) {
                level.setBlockAndUpdate(ground, Blocks.GRASS_BLOCK.defaultBlockState());
            }
            owner.teleportTo(origin.getX() + 2.5, origin.getY(), origin.getZ() + .5);
            require(owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get()))
                    && owner.getInventory().add(new ItemStack(Items.BREAD, 3)), "owner_fixture_inventory_unavailable");
            var workerBase = origin.offset(-11, 0, CONTROL_BASE_HALF_DEPTH);
            var deniedBase = origin.offset(-11, 0, -CONTROL_BASE_HALF_DEPTH);
            maids = List.of(spawn(level, "酒狐", origin.north(2), true),
                    spawn(level, "禾苗", origin.south(2), true),
                    spawn(level, "Picnic farmer", workerBase, false),
                    spawn(level, "Picnic restricted", deniedBase, false));
            for (var maid : maids.subList(0, 2)) {
                maid.getSchedulePos().setDimension(level.dimension().location());
                maid.getSchedulePos().setIdlePos(picnic);
                var ai = maid.getAiChatManager();
                require(ai.getLLMSite() instanceof LLMOpenAISite site && official(site)
                        && MODEL.equals(ai.getLLMModel()) && MaidSocialModel.directDecision(maid).isPresent(),
                        "official_deepseek_flash_unavailable");
            }
            var farm = TaskManager.findTask(ResourceLocation.parse("touhou_little_maid:farm")).orElseThrow();
            maids.get(1).setTask(farm);
            maids.get(2).setTask(farm);
            configureControlBase(maids.get(2), workerBase);
            configureControlBase(maids.get(3), deniedBase);
            stableIds = maids.stream().map(maid -> actor(maid).id().toString()).toList();
            var policy = SpaceService.socialPolicy(server);
            policy.setWorld(active);
            require(readRequests(root).isEmpty() && !Files.exists(root.resolve("huhutalk_group_scheduling.jsonl")),
                    "isolated_template_has_model_history");
            Files.writeString(root.resolve("huhutalk_group_scheduling.json"), JSON.toJson(Map.of(
                    "autonomousEnabled", false, "playerRounds", 0, "autonomousRounds", 1,
                    "autonomousGroups", Set.of(), "disabledGroups", Set.of(), "disabledMaids", Set.of())));
            for (int i = 0; i < maids.size(); i++) {
                var scope = scope(maids.get(i));
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                        .withActivityPermissions(new ActivityPermissions(i != 3, i == 1)));
            }
            evidence.get(PERMISSION).put("effectivePermissions", maids.stream().map(maid ->
                    Map.of("scope", scope(maid), "permissions", policy.activityPermissions(scope(maid)))).toList());
            evidence.get(PERMISSION).put("provider", Map.of("host", "api.deepseek.com", "model", MODEL));
        }

        boolean settleInventory(ServerPlayer owner) {
            long now = owner.serverLevel().getGameTime();
            var slots = inventory(owner);
            if (warmupSlots == null || !changedSlots(warmupSlots, slots).isEmpty()) {
                warmupSlots = copySlots(slots);
                slotsStableSince = now;
                return false;
            }
            if (now - slotsStableSince < INVENTORY_STABLE_TICKS) return false;
            for (var maid : maids) {
                require(maid.getMaidInv().getStackInSlot(0).is(Items.PAPER)
                        && maid.getMaidInv().getStackInSlot(0).getCount() == 2
                        && maid.getItemBySlot(EquipmentSlot.HEAD).is(Items.LEATHER_HELMET),
                        "maid_fixture_inventory_or_equipment_missing_" + maid.getUUID());
            }
            baseline = warmupSlots;
            warmupSlots = null;
            controlsBefore = maids.subList(2, maids.size()).stream()
                    .map(MaidSpacePublishing::observeGroupActivity).toList();
            evidence.get(PERMISSION).put("nonparticipantBaseline", controlsBefore);
            require(controlsBefore.getFirst().taskId().equals("touhou_little_maid:farm")
                    && controlsBefore.getFirst().priority() == GroupActivity.Priority.WORK
                    && controlsBefore.getLast().taskId().equals(TaskManager.getIdleTask().getUid().toString()),
                    "nonparticipant_baseline_has_wrong_tasks");
            require(controlsBefore.stream().allMatch(state -> state.homeMode() && !state.followingOwner()
                            && state.restriction() != null && state.restriction().equals(state.work()))
                    && maids.subList(2, maids.size()).stream().allMatch(EntityMaid::canBrainMoving),
                    "nonparticipant_baseline_has_wrong_restriction_or_mobility");
            evidence.get(PERMISSION).put("inventoryStableTicks", now - slotsStableSince);
            capture(PERMISSION, "baseline", owner);
            return true;
        }

        void configureControlBase(EntityMaid maid, BlockPos base) {
            maid.setHomeModeEnable(true);
            maid.getSchedulePos().setHomeModeEnable(maid, base);
        }

        EntityMaid spawn(ServerLevel level, String name, BlockPos feet, boolean model) {
            var maid = new EntityMaid(level);
            maid.setTame(true, true);
            maid.setOwnerUUID(ownerId);
            maid.setHomeModeEnable(false);
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal(name));
            maid.setModelId("geckolib:winefox");
            maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            // TLM can move food from the backpack into a hand for its autonomous meals.
            var remainder = maid.getAvailableInv(false).insertItem(0, new ItemStack(Items.PAPER, 2), false);
            require(remainder.isEmpty(), "maid_fixture_inventory_unavailable");
            maid.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
            if (model) {
                var ai = maid.getAiChatManager();
                ai.customSetting = name + "喜欢和朋友一起野餐。周末群里没人说话时，她有兴致就会主动邀请大家"
                        + "一起去野餐，问问谁愿意参加，也尊重各自的工作和选择。";
                ai.llmSite = "deepseek";
                ai.llmModel = MODEL;
                ai.chatLanguage = "zh_cn";
                ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            }
            entityIds.add(maid.getUUID());
            require(level.addFreshEntity(maid), "fixture_maid_not_spawned");
            return maid;
        }

        void sample(ServerPlayer owner, boolean synthetic) throws IOException {
            var server = owner.getServer();
            sampleGroup = create(owner, synthetic ? "周末野餐交流（固定模型）" : "周末野餐交流", maids.subList(0, 2));
            require(history(server, sampleGroup).isEmpty(), "model_group_has_player_input");
            reply = null;
            replyLog.setUseParentHandlers(false);
            replyLog.setLevel(Level.FINEST);
            replyLog.addHandler(replyObserver);
            SpaceService.socialPolicy(server).setWorld(active.withChannels(true, true, Interaction.OFF).withDailyLimit(1));
            if (!synthetic) policyBeforeLiveSample = Files.readAllBytes(policyFile());
            scheduling(owner, sampleGroup, CLOSED, OPENING);
            require(GroupChatScheduler.tryAutonomous(server), "autonomous_sample_not_started");
            move(synthetic ? Step.FIXTURE_MODEL : Step.MODEL, 90);
        }

        Path policyFile() {
            return root.resolve("huhutalk_social/policy.json");
        }

        void startFixtureModel(MinecraftServer server, ServerPlayer owner) throws IOException {
            var reloaded = reloadedMaids(server, owner);
            if (reloaded.isEmpty()) return;
            maids = reloaded;
            activeServer = server;
            activePlayer = owner;
            require(readRequests(root).isEmpty() && journalActivities(sampleGroup).isEmpty(),
                    "synthetic_branch_not_at_presample_policy");
            require(history(server, sampleGroup).equals(evidence.get(PERMISSION).get("liveTranscript")),
                    "live_transcript_changed_when_reopening");
            verifyControls(owner, evidence.get(PERMISSION), false);
            fixtureModel = new PicnicModelFixture();
            for (var maid : maids.subList(0, 2)) {
                var ai = maid.getAiChatManager();
                ai.llmSite = PicnicModelFixture.SITE;
                ai.llmModel = PicnicModelFixture.SITE;
                require(ai.getLLMSite() == fixtureModel.site, "fixture_model_unavailable");
            }
            sample(owner, true);
        }

        void checkModel(MinecraftServer server, ServerPlayer owner, boolean synthetic) throws IOException {
            var trace = modelTrace();
            if (trace.stream().noneMatch(line -> event(line, "stop"))) return;
            var dispatches = trace.stream().filter(line -> event(line, "provider_submitted")).toList();
            var results = trace.stream().filter(line -> event(line, "result")).toList();
            var transcript = history(server, sampleGroup);
            var receipts = readRequests(root);
            var activePlans = activities(server, sampleGroup);
            var data = evidence.get(PERMISSION);
            String source = synthetic ? "syntheticLoopback" : "live";
            data.put(source + "Trace", trace);
            data.put(source + "DispatchCount", dispatches.size());
            data.put(source + "Reply", reply);
            data.put(source + "Transcript", transcript);
            data.put(source + "Receipts", receipts);
            data.put(source + "Activities", activePlans);
            require(dispatches.size() == 1 && results.size() == 1 && receipts.size() == 1 && reply != null
                    && dispatches.getFirst().get("request").getAsString().equals(reply.request().toString())
                    && dispatches.getFirst().get("autonomous").getAsBoolean()
                    && (!dispatches.getFirst().has("triggerSequence")
                            || dispatches.getFirst().get("triggerSequence").isJsonNull())
                    && trace.stream().filter(line -> event(line, "selection"))
                            .allMatch(line -> line.getAsJsonArray("visibleSequences").isEmpty())
                    && receipts.getFirst().id().equals(reply.request()) && receipts.getFirst().stage() == Stage.GROUP_OPENING
                    && receipts.getFirst().status() == SocialPolicyStore.Status.SUCCEEDED
                    && receipts.getFirst().usage() != null && reply.raw() != null && reply.picnicOffered(),
                    source + "_unprompted_model_sample_missing");
            if (synthetic) {
                require(fixtureModel.requests.get() == 1 && PicnicModelFixture.REPLY.equals(reply.raw()),
                        "synthetic_model_reply_mismatch");
                fixtureRequest = reply.request();
            } else realRequest = reply.request();
            String result = results.getFirst().get("reason").getAsString();
            switch (result) {
                case "model_ended" -> require("silent".equals(reply.choice()) && reply.parsedMessage() == null
                        && transcript.isEmpty() && journalActivities(sampleGroup).isEmpty(), "silent_model_reply_created_activity_or_chat");
                case "committed" -> require("chat".equals(reply.choice()) && journalActivities(sampleGroup).isEmpty()
                        && transcript.size() == 1 && transcript.getFirst().sender().kind() == Kind.MAID
                        && transcript.getFirst().text().equals(reply.parsedMessage()), "chat_model_reply_mismatch");
                case "picnic_proposed" -> {
                    require("propose_picnic".equals(reply.choice()) && activePlans.size() == 1 && !transcript.isEmpty(),
                            "structured_model_proposal_not_committed");
                    var invitation = transcript.getFirst();
                    var plan = activePlans.getFirst().plan();
                    UUID linkedActivity = UUID.nameUUIDFromBytes(("huhutalk:picnic/" + sampleGroup.id()
                            + "/proposal/" + invitation.sequence()).getBytes(StandardCharsets.UTF_8));
                    require(invitation.text().equals(reply.parsedMessage()) && plan.groupId().equals(sampleGroup.id())
                            && invitation.sender().equals(Actor.maid(UUID.fromString(plan.organizer().maidId())))
                            && receipts.getFirst().scope().equals(plan.organizer()) && plan.id().equals(linkedActivity),
                            "invitation_not_linked_to_maid_activity");
                    data.put("maidOutingOrigin", source);
                    data.put("maidOutingActivityId", plan.id());
                    data.put("maidOutingInvitation", invitation);
                }
                default -> throw new IllegalStateException("unexpected_model_result_" + result);
            }
            require(transcript.stream().allMatch(message -> !message.sender().equals(Actor.player(ownerId))),
                    "model_group_received_player_input");
            replyLog.removeHandler(replyObserver);
            scheduling(owner, sampleGroup, OPENING, CLOSED);
            SpaceService.socialPolicy(server).setWorld(active);
            if (activePlans.isEmpty()) {
                require(!synthetic, "synthetic_reply_did_not_create_activity");
                data.put("syntheticBranch", "Reopened isolated save with its pre-sample policy snapshot and a fresh group");
                write(PERMISSION + ".json", data);
                beginReopen(Step.FIXTURE_REOPEN);
            } else {
                if (synthetic) closeFixtureModel();
                current = activePlans.getFirst();
                move(Step.MODEL_DEPARTURE, 45);
            }
        }

        void closeFixtureModel() {
            if (fixtureModel == null) return;
            for (var maid : maids.subList(0, 2)) {
                var ai = maid.getAiChatManager();
                ai.llmSite = "deepseek";
                ai.llmModel = MODEL;
            }
            fixtureModel.close();
            fixtureModel = null;
        }

        void setupPermission(ServerPlayer owner) throws IOException {
            current = null;
            group = create(owner, "阶段四野餐路线", maids);
            originalPostIds = new LinkedHashMap<>();
            for (String id : stableIds) {
                originalPostIds.put(id, space().authorSpace(SpaceSubject.player(ownerId), SpaceSubject.maid(id), 0, 20)
                        .entries().stream().map(view -> view.post().id()).toList());
            }
            SpaceService.socialPolicy(owner.getServer()).setWorld(active.withFreeWorld(false));
            move(Step.DENIED, 15);
        }

        void propose(ServerPlayer owner, Request request, String check) throws IOException {
            send(owner, request);
            var candidates = activities(owner.getServer(), group);
            require(candidates.size() == 1, "picnic_command_did_not_create_unique_plan");
            current = candidates.getFirst();
            var transcript = history(owner.getServer(), group);
            evidence.get(check).put("proposal-" + current.plan().id(), Map.of("activity", current, "history", transcript));
            require(current.phase() == Phase.PLANNED && current.plan().source() == GroupActivity.Source.SIMULATED
                    && current.members().size() == maids.size(), "wrong_simulated_picnic_plan");
            for (int i = 0; i < maids.size(); i++) {
                var maid = maids.get(i);
                boolean accepts = i < 2;
                var member = member(current, maid);
                require(member.consent() == (accepts ? Consent.ACCEPTED : Consent.DECLINED)
                        && member.original() == null && transcript.stream().anyMatch(message ->
                        message.sender().equals(actor(maid)) && message.text().equals(SystemText.of(
                                PREFIX + (accepts ? "accept" : "decline")))), "wrong_consent_" + maid.getName().getString());
            }
        }

        boolean departed(double minimumSquared) {
            if (current.terminal()) throw new IllegalStateException("picnic_ended_before_departure_" + current.end());
            return current.phase() == Phase.ACTIVE && maids.subList(0, 2).stream().allMatch(maid -> {
                var member = member(current, maid);
                return member.participation() == Participation.ACTIVE && maid.getTask() == MaidPicnicMovement.TASK
                        && current.plan().id().equals(MaidPicnicMovement.pendingActivity(maid))
                        && member.original().entity().equals(maid.getUUID()) && maid.getNavigation().getPath() != null
                        && displacement(maid, member.original().position()) >= minimumSquared
                        && !MaidPicnicMovement.arrived(maid, current.plan().destination());
            });
        }

        boolean allArrived() {
            return maids.subList(0, 2).stream().allMatch(maid -> MaidPicnicMovement.arrived(maid, current.plan().destination()));
        }

        void contact(ServerPlayer owner, String check, String action, String status) throws IOException {
            long before = history(owner.getServer(), group).getLast().sequence();
            var positions = maids.subList(0, 2).stream().map(MaidPicnicMovement::position).toList();
            send(owner, command("/picnic " + action + " " + current.plan().id()));
            var messages = history(owner.getServer(), group).stream().filter(message -> message.sequence() > before).toList();
            evidence.get(check).put(action, Map.of("positions", positions, "messages", messages));
            for (int i = 0; i < positions.size(); i++) {
                var position = positions.get(i);
                var block = position.position();
                var sender = actor(maids.get(i));
                var expected = SystemText.of(PREFIX + status, block.x(), block.y(), block.z(), position.dimension());
                require(messages.stream().filter(message -> message.sender().equals(sender)
                        && message.text().equals(expected)).count() == 1, "wrong_live_picnic_" + action);
            }
        }

        Post checkShare(MinecraftServer server, GroupActivity activity) throws IOException {
            var gathered = gathering(activity);
            if (!settled(gathered)) return null;
            var data = evidence.get(SHARE);
            data.put("gathering", gathered);
            var present = gathered.getAsJsonArray("present").asList().stream().map(item -> item.getAsJsonObject()).toList();
            require(present.size() == 2 && present.stream().map(item -> item.get("scope")).distinct().count() == 2
                    && present.stream().map(item -> item.get("at")).distinct().count() == 1
                    && present.stream().allMatch(item -> {
                var scope = JSON.fromJson(item.get("scope"), Scope.class);
                var place = JSON.fromJson(item.get("position"), GroupActivity.Place.class);
                return scope.owner().equals(ownerId) && stableIds.subList(0, 2).contains(scope.maidId())
                        && distanceSquared(place, activity.plan().destination()) <= 2;
            }), "gathering_has_nonpresent_attendee");
            String text = SystemText.of(PREFIX + "gathered", present.size());
            var transcript = history(server, group);
            var recap = transcript.stream().filter(message -> message.text().equals(text)).toList();
            require(recap.size() == 1 && stableIds.subList(0, 2).contains(recap.getFirst().sender().id().toString()),
                    "group_share_missing_or_duplicate");
            var author = SpaceSubject.maid(recap.getFirst().sender().id().toString());
            var viewer = SpaceSubject.player(ownerId);
            var space = space();
            var posts = new ArrayList<Post>();
            for (String id : stableIds) {
                var entries = space.authorSpace(viewer, SpaceSubject.maid(id), 0, 20).entries();
                entries.stream().map(view -> view.post())
                        .filter(post -> text.equals(post.text()) && !originalPostIds.get(id).contains(post.id()))
                        .forEach(posts::add);
            }
            data.put("groupRecap", recap);
            data.put("ownerMatchingPosts", posts);
            require(posts.size() == 1 && posts.getFirst().author().equals(author), "original_space_post_missing_or_duplicate");
            var post = posts.getFirst();
            require(post.images().isEmpty() && post.voice() == null, "picnic_share_invented_media");
            verifyPrivacy(post);
            var archives = new LinkedHashMap<String, Object>();
            for (int i = 0; i < maids.size(); i++) {
                var scope = scope(maids.get(i));
                var page = ArchiveService.query(server, ownerId, scope.maidId(), 0, 20, null, text);
                var records = page.records().stream().filter(record -> record.originGameTime() >= activity.plan().startsAt()
                        && record.text().equals(text)).toList();
                archives.put(scope.maidId(), records);
                require(records.size() == (i < 2 ? 1 : 0), "picnic_archive_wrong_attendees_or_duplicate");
            }
            data.put("archives", archives);
            return post;
        }

        void verifyPrivacy(Post post) throws IOException {
            var space = space();
            var owner = SpaceSubject.player(ownerId);
            var stranger = SpaceSubject.player(visitor);
            var visibility = space.maidVisibility(owner, post.author());
            var detail = space.detail(owner, post.id());
            var visitorDetail = space.detail(stranger, post.id());
            var visitorFeed = space.feed(stranger, 0, 20);
            evidence.get(SHARE).put("privacy", Map.of("owner", owner, "visitor", stranger,
                    "visibility", visibility.orElseThrow(), "ownerOriginal", detail.orElseThrow(),
                    "visitorDetailVisible", visitorDetail.isPresent(), "visitorFeed", visitorFeed));
            require(visibility.orElseThrow() == MaidVisibility.OWNER_ONLY
                    && detail.orElseThrow().post().equals(post) && visitorDetail.isEmpty()
                    && visitorFeed.entries().stream().noneMatch(view -> view.post().id().equals(post.id())),
                    "owner_only_original_visible_to_visitor");
        }

        void interrupt(ServerPlayer owner, String command, End reason) throws IOException {
            capture(RECOVERY, command + "Walking", owner);
            send(owner, command("/picnic " + command + " " + current.plan().id()));
            current = SpaceService.groupActivities(owner.getServer()).find(current.plan().id()).orElseThrow();
            require(current.phase() == Phase.RETURNING && current.end() == reason
                    && maids.subList(0, 2).stream().allMatch(maid ->
                    member(current, maid).participation() == Participation.RETURNING),
                    "outbound_interruption_not_committed_" + command);
            capture(RECOVERY, command + "Returning", owner);
        }

        void reopen(Minecraft mc) throws IOException {
            if (!disconnected) {
                var name = root.getFileName().toString();
                require(mc.getLevelSource().getLevelPath(name).toRealPath().equals(root), "reopen_path_mismatch");
                require(mc.level != null && mc.getSingleplayerServer() == activeServer, "original_world_not_open");
                mc.level.disconnect();
                mc.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                mc.setScreen(new TitleScreen());
                disconnected = true;
            }
            if (!openIssued && mc.getConnection() == null && mc.level == null && !activeServer.isRunning()) {
                if (step == Step.FIXTURE_REOPEN) {
                    // Start the other fixture branch before the real opening's persisted cooldown.
                    // The live receipt and transcript have already been captured as separate evidence.
                    Files.write(policyFile(), policyBeforeLiveSample);
                }
                openIssued = true;
                mc.createWorldOpenFlows().openWorld(root.getFileName().toString(),
                        () -> reopenFailure = "world_open_callback_failed");
            }
            require(reopenFailure == null && System.nanoTime() < deadline, "world_reopen_failed_or_timed_out");
        }

        void beginReopen(Step next) {
            disconnected = false;
            openIssued = false;
            reopenFailure = null;
            move(next, 125);
        }

        List<EntityMaid> reloadedMaids(MinecraftServer server, ServerPlayer owner) throws IOException {
            require(world(server).toRealPath().equals(root) && !activeServer.isRunning()
                    && owner != activePlayer && owner.serverLevel() == server.overworld(), "reopened_world_mismatch");
            var reloaded = new ArrayList<EntityMaid>();
            for (UUID id : entityIds) {
                if (!(owner.serverLevel().getEntity(id) instanceof EntityMaid maid)) return List.of();
                reloaded.add(maid);
            }
            require(reloaded.stream().map(maid -> actor(maid).id().toString()).toList().equals(stableIds),
                    "reloaded_maid_identity_changed");
            return reloaded;
        }

        void verifyReload(MinecraftServer server, ServerPlayer owner) throws IOException {
            var reloaded = reloadedMaids(server, owner);
            if (reloaded.isEmpty()) return;
            maids = reloaded;
            var data = evidence.get(RECOVERY);
            data.put("originalServerStopped", !activeServer.isRunning());
            data.put("newIntegratedServer", server != activeServer);
            data.put("world", root.toString());
            data.put("loadedEntities", loaded);
            var service = SpaceService.groupActivities(server);
            current = service.find(beforeReload.plan().id()).orElseThrow();
            data.put("reopenedJournal", current);
            require(current.plan().equals(beforeReload.plan()) && current.end() == End.CANCELLED_BY_OWNER
                    && normalDone.equals(service.find(normalDone.plan().id()).orElseThrow())
                    && recallDone.equals(service.find(recallDone.plan().id()).orElseThrow())
                    && maidOutingDone.equals(service.find(maidOutingDone.plan().id()).orElseThrow()),
                    "activity_journal_changed_on_reload");
            data.put("reopenedMaidOutingActivityId", maidOutingDone.plan().id());
            for (var maid : maids.subList(0, 2)) {
                var atLoad = loaded.get(maid.getUUID());
                var original = member(beforeReload, maid).original();
                require(atLoad != null && beforeReload.plan().id().equals(atLoad.activity())
                        && atLoad.state().taskId().equals(MaidPicnicMovement.TASK.getUid().toString())
                        && distanceSquared(atLoad.state().position(), original.position()) > 2
                        && member(current, maid).original().equals(original), "interrupted_movement_not_loaded_from_disk");
            }
            verifyControls(owner, data, false);
            if (!current.terminal()) return;
            returned(current, maids, End.CANCELLED_BY_OWNER);
            require(gathering() == null, "cancelled_before_arrival_but_shared");
            require(originalPost.equals(checkShare(server, normalDone)), "picnic_share_changed_on_reload");
            var receipts = readRequests(root);
            data.put("providerReceiptsAfterReopen", receipts);
            require(receipts.size() == 1 && receipts.getFirst().id().equals(fixtureRequest == null ? realRequest : fixtureRequest),
                    "player_picnics_triggered_extra_model_requests");
            capture(RECOVERY, "restoredAfterReopen", owner);
            passed.add(RECOVERY);
            finish(null);
        }

        void returned(GroupActivity activity, List<EntityMaid> live, End end) {
            require(activity.terminal() && activity.end() == end, "wrong_outing_end_" + end);
            for (var maid : live.subList(0, 2)) {
                var member = member(activity, maid);
                var observed = MaidSpacePublishing.observeGroupActivity(maid);
                require(member.participation() == Participation.RESTORED && member.returned() != null
                        && distanceSquared(member.returned().position(), member.original().position()) <= 2
                        && distanceSquared(observed.position(), member.original().position()) <= 2
                        && sameJob(observed, member.original()) && MaidPicnicMovement.pendingActivity(maid) == null,
                        "maid_did_not_restore_original_work_and_position_" + maid.getUUID());
            }
        }

        void capture(String check, String label, ServerPlayer owner) {
            var data = evidence.get(check);
            var sample = new LinkedHashMap<String, Object>();
            sample.put("gameTime", owner.serverLevel().getGameTime());
            sample.put("ownerPosition", MaidPicnicMovement.position(owner));
            sample.put("maids", maids.stream().map(NightActivityAcceptanceDriver::observe).toList());
            sample.put("activity", current);
            data.put(label, sample);
            verifyControls(owner, sample, true);
        }

        void verifyControls(ServerPlayer owner, Map<String, Object> data, boolean record) {
            var slots = inventory(owner);
            var changes = changedSlots(baseline, slots);
            if (record || !changes.isEmpty()) {
                var encoded = new LinkedHashMap<String, Object>();
                slots.forEach((key, stacks) -> encoded.put(key,
                        stacks.stream().map(stack -> stack.saveOptional(owner.registryAccess()).toString()).toList()));
                data.put("inventorySlots", encoded);
                data.put("changedSlots", changes);
            }
            var samples = new ArrayList<ControlSample>();
            var plan = current == null ? null : current.plan();
            var destination = plan == null ? null : plan.destination();
            for (int i = 2; i < maids.size(); i++) {
                var maid = maids.get(i);
                var actual = observe(maid);
                var position = actual.state().position();
                var target = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
                var block = target == null ? null : target.getTarget().currentBlockPosition();
                var walkTarget = block == null ? null : new GroupActivity.Place(position.dimension(),
                        new GroupActivity.Block(block.getX(), block.getY(), block.getZ()));
                var maidId = stableIds.get(i);
                var member = plan == null ? null : current.members().stream()
                        .filter(entry -> entry.scope().maidId().equals(maidId))
                        .findFirst().orElse(null);
                Double distance = destination != null && position.dimension().equals(destination.dimension())
                        ? distanceSquared(position, destination) : null;
                samples.add(new ControlSample(controlsBefore.get(i - 2), actual, maid.canBrainMoving(),
                        maid.getTask().enableLookAndRandomWalk(maid),
                        walkTarget, target == null ? null : target.getTarget().getClass().getSimpleName(),
                        plan == null ? null : plan.id(), destination, distance, member));
            }
            data.put("nonparticipantSampleTick", owner.serverLevel().getGameTime());
            data.put("nonparticipants", samples);
            require(changes.isEmpty(), "picnic_inventory_changed_" + changes);
            for (var sample : samples) {
                var expected = sample.expected();
                var actual = sample.actual();
                var id = expected.entity();
                require(actual.activity() == null && !actual.state().taskId().equals(MaidPicnicMovement.TASK.getUid().toString())
                        && (sample.membership() == null || sample.membership().participation() == Participation.NONE)
                        && (destination == null || !destination.equals(sample.walkTarget())),
                        "nonparticipant_received_picnic_movement_" + id);
                require(sameJob(actual.state(), expected), "nonparticipant_work_state_changed_" + id);
                require(insideControlBase(expected, actual.state().position()), "nonparticipant_left_original_base_" + id);
                if (destination != null) {
                    require(!insideControlBase(expected, destination), "picnic_destination_overlaps_control_base_" + id);
                    require(sample.distanceToPlanSquared() != null && sample.distanceToPlanSquared() > 2,
                            "nonparticipant_at_picnic_destination_" + id);
                }
            }
        }

        boolean insideControlBase(GroupActivity.Original original, GroupActivity.Place place) {
            var base = original.restriction();
            var pos = place.position();
            return original.position().dimension().equals(place.dimension()) && pos.y() == base.y()
                    && Math.abs(pos.x() - base.x()) < CONTROL_BASE_HALF_WIDTH
                    && Math.abs(pos.z() - base.z()) < CONTROL_BASE_HALF_DEPTH;
        }

        Map<String, List<ItemStack>> inventory(ServerPlayer owner) {
            var result = new LinkedHashMap<String, List<ItemStack>>();
            var inv = owner.getInventory();
            var playerSlots = new ArrayList<ItemStack>();
            for (int i = 0; i < inv.getContainerSize(); i++) playerSlots.add(inv.getItem(i));
            result.put("player/" + ownerId, playerSlots);
            result.put("player/" + ownerId + "/cursor", List.of(owner.containerMenu.getCarried()));
            for (var maid : maids) {
                var prefix = "maid/" + maid.getUUID() + "/";
                result.put(prefix + "inventory", slots(maid.getMaidInv()));
                result.put(prefix + "baubles", slots(maid.getMaidBauble()));
                result.put(prefix + "hidden", slots(maid.getHideInv()));
                result.put(prefix + "task", slots(maid.getTaskInv()));
                result.put(prefix + "equipment", Arrays.stream(EquipmentSlot.values()).map(maid::getItemBySlot).toList());
            }
            return result;
        }

        private SpaceStore space() {
            return new SpaceStore(root, id -> maids.stream().filter(maid -> scope(maid).maidId().equals(id))
                    .map(EntityMaid::getOwnerUUID).findFirst().orElse(null));
        }

        Group create(ServerPlayer owner, String name, List<EntityMaid> members) throws IOException {
            GroupChatService.handle(owner, new Request(UUID.randomUUID(), Action.CREATE, null, 0,
                    name, members.stream().map(NightActivityAcceptanceDriver::actor).toList()));
            var created = GroupChatService.maidGroups(owner.getServer(), maids.getFirst(), null).stream()
                    .filter(candidate -> candidate.name().equals(name)).findFirst().orElseThrow();
            require(created.members().size() == members.size() + 1
                    && members.stream().allMatch(maid -> ownerId.equals(created.member(actor(maid)).owner())),
                    "synthetic_group_wrong_roster");
            return created;
        }

        void scheduling(ServerPlayer owner, Group group, Scheduling previous, Scheduling next) {
            GroupChatService.handle(owner, new Request(UUID.randomUUID(), Action.UPDATE_SCHEDULING,
                    group.id(), 0, "", List.of(), previous, next));
        }

        List<Message> history(MinecraftServer server, Group target) throws IOException {
            var history = GroupChatService.maidHistory(server, maids.getFirst(), target.id(), 0);
            require(!history.more(), "fixture_history_requires_pagination");
            return history.messages();
        }

        List<GroupActivity> activities(MinecraftServer server, Group target) throws IOException {
            return SpaceService.groupActivities(server).inProgress().stream()
                    .filter(activity -> activity.plan().groupId().equals(target.id())).toList();
        }

        JsonObject gathering() throws IOException {
            return gathering(current);
        }

        JsonObject gathering(GroupActivity activity) throws IOException {
            return journal().getAsJsonObject("gatherings").getAsJsonObject(activity.plan().id().toString());
        }

        boolean settled(JsonObject gathering) {
            return gathering != null && gathering.getAsJsonArray("shared").size() == 2
                    && gathering.getAsJsonArray("archived").size() == 2;
        }

        List<GroupActivity> journalActivities(Group group) throws IOException {
            if (!Files.exists(root.resolve("huhutalk_social/group_activities.json"))) return List.of();
            return journal().getAsJsonObject("activities").asMap().values().stream()
                    .map(value -> JSON.fromJson(value, GroupActivity.class))
                    .filter(activity -> activity.plan().groupId().equals(group.id())).toList();
        }

        JsonObject journal() throws IOException {
            return JsonParser.parseString(Files.readString(root.resolve("huhutalk_social/group_activities.json")))
                    .getAsJsonObject();
        }

        List<JsonObject> modelTrace() throws IOException {
            var path = root.resolve("huhutalk_group_scheduling.jsonl");
            if (!Files.exists(path)) return List.of();
            try (var lines = Files.lines(path)) {
                return lines.map(line -> JsonParser.parseString(line).getAsJsonObject())
                        .filter(line -> line.get("group").getAsString().equals(sampleGroup.id().toString())).toList();
            }
        }

        boolean canSend() {
            return System.nanoTime() - sentAt >= Duration.ofMillis(150).toNanos();
        }

        Request command(String text) {
            return new Request(UUID.randomUUID(), Action.SEND, group.id(), 0, text, List.of());
        }

        void send(ServerPlayer owner, Request request) {
            require(canSend(), "fixture_send_rate_limit");
            GroupChatService.handle(owner, request);
            sentAt = System.nanoTime();
        }

        Scope scope(EntityMaid maid) {
            return new Scope(ownerId, actor(maid).id().toString());
        }

        GroupActivity.Member member(GroupActivity activity, EntityMaid maid) {
            return activity.members().stream().filter(member -> member.scope().equals(scope(maid))).findFirst().orElseThrow();
        }
    }

    private static EntityState observe(EntityMaid maid) {
        var path = maid.getNavigation().getPath();
        return new EntityState(MaidSpacePublishing.observeGroupActivity(maid), MaidPicnicMovement.pendingActivity(maid),
                path == null ? null : path.getTarget().toShortString());
    }

    private static boolean sameJob(GroupActivity.Original observed, GroupActivity.Original original) {
        return observed.entity().equals(original.entity()) && observed.taskId().equals(original.taskId())
                && observed.homeMode() == original.homeMode() && observed.sitting() == original.sitting()
                && observed.followingOwner() == original.followingOwner()
                && java.util.Objects.equals(observed.scheduleMode(), original.scheduleMode())
                && java.util.Objects.equals(observed.restriction(), original.restriction())
                && observed.restrictionRadius() == original.restrictionRadius()
                && java.util.Objects.equals(observed.work(), original.work())
                && java.util.Objects.equals(observed.idle(), original.idle())
                && java.util.Objects.equals(observed.sleep(), original.sleep());
    }

    private static double displacement(EntityMaid maid, GroupActivity.Place reference) {
        return distanceSquared(MaidPicnicMovement.position(maid), reference);
    }

    private static double distanceSquared(GroupActivity.Place a, GroupActivity.Place b) {
        require(a.dimension().equals(b.dimension()), "activity_position_dimension_changed");
        var first = a.position();
        var second = b.position();
        return new BlockPos(first.x(), first.y(), first.z()).distSqr(new BlockPos(second.x(), second.y(), second.z()));
    }

    private static Map<String, List<ItemStack>> copySlots(Map<String, List<ItemStack>> slots) {
        var copy = new LinkedHashMap<String, List<ItemStack>>();
        slots.forEach((key, stacks) -> copy.put(key, stacks.stream().map(ItemStack::copy).toList()));
        return copy;
    }

    private static List<String> changedSlots(Map<String, List<ItemStack>> expected, Map<String, List<ItemStack>> actual) {
        require(expected.keySet().equals(actual.keySet()), "slot_layout_changed");
        var changes = new ArrayList<String>();
        expected.forEach((key, stacks) -> {
            var live = actual.get(key);
            require(stacks.size() == live.size(), "slot_layout_changed_" + key);
            for (int slot = 0; slot < stacks.size(); slot++) {
                if (!ItemStack.matches(stacks.get(slot), live.get(slot))) changes.add(key + "/" + slot);
            }
        });
        return changes;
    }

    private static List<ItemStack> slots(IItemHandler handler) {
        var slots = new ArrayList<ItemStack>();
        for (int i = 0; i < handler.getSlots(); i++) slots.add(handler.getStackInSlot(i));
        return slots;
    }

    private static Actor actor(EntityMaid maid) {
        return Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
    }

    private static boolean event(JsonObject line, String event) {
        return event.equals(line.get("event").getAsString());
    }

    private static synchronized void finish(String failure) {
        if (done) return;
        var current = run;
        try {
            var checks = new LinkedHashMap<String, Object>();
            for (String id : CHECKS) {
                var details = current == null ? new LinkedHashMap<String, Object>() : current.evidence.get(id);
                details.put("failure", failure);
                if (current != null) details.put("finalStep", current.step);
                String file = id + ".json";
                write(file, details);
                checks.put(id, Map.of("status", current != null && current.passed.contains(id) ? "passed" : "failed",
                        "evidence", List.of(file)));
            }
            var report = new LinkedHashMap<String, Object>();
            report.put("schema", 1);
            report.put("profile", PROFILE);
            report.put("model", MODEL);
            report.put("completed", true);
            report.put("failure", failure);
            report.put("checks", checks);
            write("acceptance.json", report);
        } catch (IOException error) {
            HuhuTalk.LOGGER.error("Could not write night activity fixture evidence", error);
        } finally {
            if (current != null) {
                current.replyLog.removeHandler(current.replyObserver);
                if (current.fixtureModel != null) current.fixtureModel.close();
            }
            done = true;
        }
    }

    private static void write(String name, Object value) throws IOException {
        var output = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
        Files.createDirectories(output);
        var temporary = Files.createTempFile(output, ".activity-evidence-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(value));
            Files.move(temporary, output.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void require(boolean condition, String failure) {
        if (!condition) throw new IllegalStateException(failure);
    }
}
