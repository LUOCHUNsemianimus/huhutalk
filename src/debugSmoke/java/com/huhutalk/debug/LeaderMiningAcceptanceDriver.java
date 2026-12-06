package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.SystemText;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.agent.AgentGroupMining;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.social.GroupActivity.Original;
import com.huhutalk.core.social.GroupActivity.Participation;
import com.huhutalk.core.social.GroupActivity.Phase;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import net.minecraft.ChatFormatting;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class LeaderMiningAcceptanceDriver {
    private static final String PROFILE = "leader-mining";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String GROUP_NAME = "铁矿工地小队";
    private static final String TRACE = "mining.jsonl";
    private static final String READY = "observer-ready.json";
    private static final String RECEIPT = "inventory-receipt.json";
    private static final String PREFIX = "gui.huhutalk.group.mining.";
    private static final Duration NOTICE = Duration.ofSeconds(75);
    private static final List<String> CHECKS = List.of("spectator", "group-invitation", "team-departure",
            "leader-mines", "team-restored", "inventory-receipt");
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static volatile Run run;
    private static volatile ClientSnapshot snapshot;
    private static volatile boolean done;

    private LeaderMiningAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!enabled() || !(event.getEntity() instanceof ServerPlayer player)) return;
        var server = player.serverLevel().getServer();
        if (!server.isDedicatedServer() && world(server).equals(expectedWorld())) {
            player.setGameMode(GameType.SPECTATOR);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onJoin(EntityJoinLevelEvent event) {
        if (!enabled() || !(event.getLevel() instanceof ServerLevel level)) return;
        var server = level.getServer();
        if (server.isDedicatedServer() || !world(server).equals(expectedWorld())) return;
        if (event.getEntity() instanceof EntityMaid maid && (run == null || !run.admitting.contains(maid.getUUID()))) {
            event.setCanceled(true);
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
        if (mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) return;
        if (run == null) mc.options.setCameraType(CameraType.FIRST_PERSON);
        var window = mc.getWindow();
        boolean visible = GLFW.glfwGetWindowAttrib(window.getWindow(), GLFW.GLFW_VISIBLE) == GLFW.GLFW_TRUE
                && GLFW.glfwGetWindowAttrib(window.getWindow(), GLFW.GLFW_ICONIFIED) == GLFW.GLFW_FALSE;
        var view = new ClientView(mc.player.getUUID(), mc.player.isSpectator(), visible && mc.screen == null,
                mc.getCameraEntity() == mc.player && mc.options.getCameraType() == CameraType.FIRST_PERSON,
                mc.player.position(), mc.player.getLookAngle(), window.getWidth(), window.getHeight());
        snapshot = new ClientSnapshot(view, mc.player.isCreative(), mc.player.getAbilities().flying);
    }

    @SubscribeEvent
    public static void onServer(ServerTickEvent.Pre event) {
        var server = event.getServer();
        if (!enabled() || done || server.isDedicatedServer() || !world(server).equals(expectedWorld())) return;
        try {
            var players = server.getPlayerList().getPlayers();
            if (run == null && players.isEmpty()) return;
            require(players.size() == 1, "expected_one_local_observer");
            var owner = players.getFirst();
            if (run == null) {
                run = new Run(owner);
                run.setup();
            }
            run.tick(owner);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Leader mining fixture failed", failure);
            finish(failure.toString());
        }
    }

    @SubscribeEvent
    public static void onServerStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        if (!done && run != null && run.accounting != null && run.level.getServer() == event.getServer()) {
            finish("server_stopped_before_accounting_completed");
        }
    }

    private record ClientView(UUID player, boolean spectator, boolean visible, boolean firstPerson, Vec3 position,
                              Vec3 direction, int width, int height) {}

    private record ClientSnapshot(ClientView view, boolean creative, boolean flying) {}

    private record Slot(int slot, String item, int count, int damage) {}

    private record Sample(String maidId, UUID entity, UUID owner, String name, String role, Original state,
                          UUID movementActivity, Vec3 position, int rawIron, int acquired, int ledgerRawIron,
                          Slot mainHand, List<Slot> backpack, GroupActivity.Member membership) {}

    private record ModelCall(UUID activityId, String maidId, int milestone, String provider, String model, String event,
                             SocialModel.Reply reply, String failure) {}

    private record WorkEvent(String event, String detail) {}

    private static final class Miner {
        final EntityMaid maid;
        final Actor actor;
        final Scope scope;
        Sample before;
        Sample departure;
        Sample arrival;
        Sample returning;
        Sample restored;
        int lastRawIron;

        Miner(EntityMaid maid) {
            this.maid = maid;
            actor = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
            scope = new Scope(maid.getOwnerUUID(), actor.id().toString());
        }
    }

    private static final class Run {
        final ServerPlayer owner;
        final ServerLevel level;
        final BlockPos origin;
        final Vec3 focus;
        final Vec3 camera;
        final Set<UUID> admitting = new LinkedHashSet<>();
        final List<Miner> team = new ArrayList<>();
        final Set<BlockPos> remaining = new LinkedHashSet<>();
        final List<BlockPos> broken = new ArrayList<>();
        final List<BlockPos> briefingWalls = new ArrayList<>();
        final List<ModelCall> modelCalls = new ArrayList<>();
        final List<WorkEvent> workEvents = new ArrayList<>();
        final Map<String, List<String>> passed = new LinkedHashMap<>();
        final Logger logger = Logger.getLogger("huhutalk.fixture.miningModel");
        final Handler handler = new Handler() {
            @Override public void publish(LogRecord record) {
                var fields = record.getParameters();
                if (fields != null && fields.length == 3 && activity != null && activity.plan().id().equals(fields[0])
                        && fields[1] instanceof String event && fields[2] instanceof String detail) {
                    workEvents.add(new WorkEvent(event, detail));
                    return;
                }
                if (fields != null && fields.length == 8 && fields[0] instanceof UUID id
                        && fields[1] instanceof String maidId && fields[2] instanceof Integer milestone
                        && fields[3] instanceof String provider && fields[4] instanceof String model
                        && fields[5] instanceof String event && activity != null && id.equals(activity.plan().id())) {
                    modelCalls.add(new ModelCall(id, maidId, milestone, provider, model, event,
                            fields[6] instanceof SocialModel.Reply reply ? reply : null,
                            fields[7] instanceof String error ? error : null));
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        LeaderMiningAccountingScenario accounting;
        boolean ownerFlightStarted;
        String stage = "setup";
        long deadline;
        long readyAt;
        long earliestInvite;
        long terminalAt;
        long lastSampleTick = Long.MIN_VALUE;
        int tracedCalls;
        int tracedWork;
        int observerBefore;
        int oreBefore;
        Group group;
        GroupActivity activity;
        List<Message> transcript = List.of();

        Run(ServerPlayer owner) {
            this.owner = owner;
            level = owner.serverLevel();
            var near = owner.blockPosition();
            origin = near.atY(Math.min(level.getMaxBuildHeight() - 40, Math.max(160, near.getY() + 20)));
            focus = Vec3.atBottomCenterOf(origin.east(7));
            camera = focus.add(0, 24, -12);
        }

        void setup() throws IOException {
            var server = level.getServer();
            require(level == server.overworld() && world(server).toRealPath().equals(expectedWorld().toRealPath()),
                    "isolated_world_mismatch");
            if (LeaderMiningAccountingScenario.enabled()) {
                accounting = new LeaderMiningAccountingScenario(server, output());
                accounting.start();
            }
            owner.teleportTo(camera.x, camera.y, camera.z);
            owner.lookAt(EntityAnchorArgument.Anchor.EYES, focus);
            server.setDifficulty(Difficulty.PEACEFUL, true);
            level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
            level.getGameRules().getRule(GameRules.RULE_DOBLOCKDROPS).set(true, server);
            level.setDayTime(3000);
            prepareSite();
            team.add(spawn("领队·酒狐", origin, true));
            team.add(spawn("队员·禾苗", origin.south(2), false));
            team.add(spawn("队员·石榴", origin.north(2), false));
            var leader = team.getFirst().maid;
            var ai = leader.getAiChatManager();
            if (accounting != null) accounting.verifyLeader(leader);
            else require(ai.getLLMSite() instanceof LLMOpenAISite site && official(site)
                    && MODEL.equals(ai.getLLMModel()) && MaidSocialModel.directDecision(leader).isPresent(),
                    "official_deepseek_flash_unavailable");
            var permission = new ActivityPermissions(true, true);
            var policy = SpaceService.socialPolicy(server);
            policy.setWorld(new WorldPolicy(Activity.ACTIVE, accounting == null ? 2 : 1, true, true, Interaction.OFF)
                    .withFreeWorld(true).withActivityPermissions(permission));
            for (var miner : team) {
                policy.setMaidRestrictions(miner.scope, policy.maidRestrictions(miner.scope)
                        .withActivityPermissions(permission));
            }
            Files.writeString(world(server).resolve("huhutalk_group_scheduling.json"), JSON.toJson(Map.of(
                    "autonomousEnabled", false, "playerRounds", 0, "autonomousRounds", 0,
                    "autonomousGroups", Set.of(), "disabledGroups", Set.of(), "disabledMaids", Set.of())));
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.FINEST);
            logger.addHandler(handler);
            enter("waiting_for_visible_spectator", 30);
        }

        private void prepareSite() {
            for (var ground : BlockPos.betweenClosed(origin.offset(-7, -1, -8), origin.offset(23, -1, 8))) {
                level.setBlockAndUpdate(ground, Blocks.STONE.defaultBlockState());
                for (int y = 1; y <= 4; y++) level.setBlockAndUpdate(ground.above(y), Blocks.AIR.defaultBlockState());
            }
            // Keep ordinary farm-task wandering at the briefing area throughout the observer notice and consent.
            for (var block : BlockPos.betweenClosed(origin.offset(-2, 0, -4), origin.offset(2, 1, 4))) {
                if (Math.abs(block.getX() - origin.getX()) == 2 || Math.abs(block.getZ() - origin.getZ()) == 4) {
                    level.setBlockAndUpdate(block, Blocks.GLASS.defaultBlockState());
                    briefingWalls.add(block.immutable());
                }
            }
            for (int x : new int[]{11, 13, 15}) {
                for (int z : new int[]{-4, -2, 2, 4}) {
                    var ore = origin.offset(x, 0, z);
                    level.setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
                    remaining.add(ore);
                }
            }
            oreBefore = remaining.size();
        }

        private Miner spawn(String name, BlockPos feet, boolean leader) {
            var maid = new EntityMaid(level);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            var color = leader ? ChatFormatting.GOLD : team.size() == 1 ? ChatFormatting.AQUA : ChatFormatting.LIGHT_PURPLE;
            maid.setCustomName(Component.literal(name).withStyle(color));
            maid.setCustomNameVisible(true);
            maid.setModelId("geckolib:winefox");
            maid.setPersistenceRequired();
            maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
            maid.setTask(TaskManager.findTask(ResourceLocation.parse("touhou_little_maid:farm")).orElseThrow());
            maid.setHomeModeEnable(true);
            maid.getSchedulePos().setHomeModeEnable(maid, feet);
            maid.getSchedulePos().setWorkPos(feet.east(7));
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            require(maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.IRON_PICKAXE), false).isEmpty(),
                    "pickaxe_did_not_fit_" + name);
            var ai = maid.getAiChatManager();
            if (leader) {
                ai.llmSite = accounting == null ? "deepseek" : LeaderMiningAccountingScenario.SITE;
                ai.llmModel = accounting == null ? MODEL : LeaderMiningAccountingScenario.MODEL;
            }
            ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            var miner = new Miner(maid);
            admitting.add(maid.getUUID());
            require(level.addFreshEntity(maid), "maid_did_not_spawn_" + name);
            return miner;
        }

        void tick(ServerPlayer player) throws IOException {
            require(player == owner && player.serverLevel() == level && (ownerFlightStarted || player.isSpectator()),
                    "observer_left_spectator");
            if (ownerFlightStarted) {
                require(owner.mayBuild() && owner.isCreative() && owner.getAbilities().flying
                        && owner.position().distanceToSqr(camera) <= .25, "accounting_observer_left_creative_flight");
            }
            require(System.nanoTime() < deadline, "timeout_" + stage);
            if (readyAt == 0) {
                ready();
            } else if (activity == null) {
                if (System.nanoTime() - readyAt < NOTICE.toNanos()) return;
                if (accounting == null) {
                    invite();
                } else if (!ownerFlightStarted) {
                    startOwnerFlight();
                } else {
                    awaitOwnerFlight();
                }
            } else {
                observeActivity();
            }
        }

        private void ready() throws IOException {
            var client = snapshot;
            if (client == null) return;
            var seen = client.view();
            if (!seen.player().equals(owner.getUUID()) || !seen.spectator() || !seen.visible()
                    || !seen.firstPerson() || seen.position().distanceToSqr(camera) > 4
                    || seen.direction().dot(focus.subtract(seen.position()).normalize()) < .96) return;
            var now = Instant.now();
            earliestInvite = now.plus(NOTICE).toEpochMilli();
            write(READY, Map.of("schema", 1, "profile", PROFILE, "readyAt", now.toString(),
                    "earliestInviteEpochMillis", earliestInvite, "minimumWaitSeconds", NOTICE.toSeconds(),
                    "observer", seen, "focus", focus, "observerMode", "spectator",
                    "members", team.stream().map(miner -> sample(miner, null)).toList()));
            readyAt = System.nanoTime();
            enter("observer_notice", 120);
        }

        private void startOwnerFlight() {
            require(owner.setGameMode(GameType.CREATIVE), "accounting_owner_mode_change_failed");
            owner.getAbilities().flying = true;
            owner.onUpdateAbilities();
            owner.setDeltaMovement(Vec3.ZERO);
            owner.teleportTo(level, camera.x, camera.y, camera.z, owner.getYRot(), owner.getXRot());
            owner.lookAt(EntityAnchorArgument.Anchor.EYES, focus);
            ownerFlightStarted = true;
            enter("waiting_for_accounting_owner_flight", 30);
        }

        private void awaitOwnerFlight() throws IOException {
            var client = snapshot;
            if (client == null || !client.creative() || !client.flying()) return;
            var seen = client.view();
            if (!seen.player().equals(owner.getUUID()) || seen.spectator() || !seen.visible() || !seen.firstPerson()
                    || seen.position().distanceToSqr(camera) > .25
                    || seen.direction().dot(focus.subtract(seen.position()).normalize()) < .96) return;
            write("accounting-owner-flight.json", Map.of("owner", owner.getUUID(), "mayBuild", owner.mayBuild(),
                    "creative", owner.isCreative(), "flying", owner.getAbilities().flying,
                    "position", owner.position(), "client", client));
            invite();
        }

        private void invite() throws IOException {
            enter("group_invitation", 60);
            var server = level.getServer();
            GroupChatService.handle(owner, new Request(UUID.randomUUID(), Action.CREATE, null, 0, GROUP_NAME,
                    team.stream().map(miner -> miner.actor).toList()));
            group = GroupChatService.maidGroups(server, team.getFirst().maid, null).stream()
                    .filter(candidate -> candidate.name().equals(GROUP_NAME)).findFirst().orElseThrow(
                            () -> new IllegalStateException("production_group_creation_failed"));
            require(group.members().size() == team.size() + 1 && team.stream().allMatch(miner ->
                    group.member(miner.actor) != null && owner.getUUID().equals(group.member(miner.actor).owner())),
                    "created_group_has_wrong_members");
            for (var miner : team) {
                miner.before = sample(miner, null);
                var before = miner.before;
                require(before.rawIron() == 0 && before.state().homeMode() && before.state().work() != null
                        && before.state().priority() == GroupActivity.Priority.WORK && before.movementActivity() == null
                        && remaining.stream().allMatch(miner.maid::isWithinRestriction),
                        "unexpected_work_or_inventory_baseline_" + miner.scope.maidId());
            }
            require(remaining.stream().allMatch(p -> level.getBlockState(p).is(Blocks.IRON_ORE)), "site_changed_before_invite");
            observerBefore = observerIron();
            var command = "/mining invite " + team.getFirst().actor.id();
            long sentAt = System.currentTimeMillis();
            GroupChatService.handle(owner, new Request(UUID.randomUUID(), Action.SEND, group.id(), 0, command, List.of()));
            activity = SpaceService.groupActivities(server).inProgress().stream()
                    .filter(entry -> entry.mining() != null && entry.plan().groupId().equals(group.id()))
                    .findFirst().orElseThrow(() -> new IllegalStateException("group_invitation_created_no_mining_activity"));
            trace("baseline", Map.of("observerRawIron", observerBefore, "ore", remaining,
                    "members", team.stream().map(miner -> miner.before).toList()));
            trace("group_invite", Map.of("body", command, "sentAtEpochMillis", sentAt, "earliestInviteEpochMillis",
                    earliestInvite, "waitNanos", System.nanoTime() - readyAt, "entrance", "GroupChatService.handle/SEND",
                    "plan", activity.plan()));
            require(activity.plan().source() == GroupActivity.Source.REAL_AGENT
                    && activity.plan().organizer().equals(team.getFirst().scope)
                    && activity.plan().invitees().size() == team.size()
                    && team.stream().allMatch(miner -> activity.plan().invitees().contains(miner.scope)),
                    "mining_plan_wrong_source_or_team");
            transcript = history();
            require(transcript.stream().anyMatch(message -> message.sender().equals(Actor.player(owner.getUUID()))
                            && command.equals(message.text()))
                    && transcript.stream().anyMatch(message -> message.sender().equals(team.getFirst().actor)
                            && SystemText.of(PREFIX + "invited").equals(message.text())), "missing_group_invite_transcript");
            trace("invitation_pending", Map.of("members", activity.members(), "transcript", transcript));
        }

        private void observeActivity() throws IOException {
            var journal = SpaceService.groupActivities(level.getServer());
            var before = activity;
            activity = journal.find(before.plan().id()).orElseThrow();
            while (tracedCalls < modelCalls.size()) trace("model", Map.of("call", modelCalls.get(tracedCalls++),
                    "reserved", activity.mining().reserved(), "used", activity.mining().used()));
            while (tracedWork < workEvents.size()) {
                var event = workEvents.get(tracedWork++);
                trace(event.event(), Map.of("detail", event.detail()));
            }
            if (before.phase() != activity.phase()) phaseChanged();
            if (activity.phase() == Phase.PLANNED) return;

            var changed = remaining.stream().filter(p -> !level.getBlockState(p).is(Blocks.IRON_ORE)).toList();
            remaining.removeAll(changed);
            broken.addAll(changed);
            if (!changed.isEmpty()) trace("ore_removed", Map.of("blocks", changed, "members", snapshot()));
            for (var miner : team) observeMiner(miner);
            if (lastSampleTick == Long.MIN_VALUE || level.getGameTime() - lastSampleTick >= 20) {
                trace("sample", Map.of("members", snapshot(), "remainingOre", remaining.size(),
                        "observer", MaidPicnicMovement.position(owner), "budget", activity.mining().used()));
                lastSampleTick = level.getGameTime();
            }
            if (team.stream().allMatch(miner -> miner.departure != null && miner.arrival != null)) {
                passed.putIfAbsent("team-departure", List.of(TRACE));
            }
            if (accounting != null) {
                var leader = team.getFirst();
                accounting.tick(activity, leader.scope, leader.maid,
                        AgentGroupMining.rawIron(leader.maid) - leader.before.rawIron(),
                        modelCalls.stream().anyMatch(call -> call.milestone() == 1
                                && call.maidId().equals(leader.scope.maidId())
                                && call.event().equals("response")
                                && IllegalArgumentException.class.getName().equals(call.failure())), passed);
            }
            if (activity.terminal()) settle();
        }

        private void phaseChanged() throws IOException {
            trace("phase", Map.of("activity", activity, "members", snapshot()));
            if (activity.phase() == Phase.ACTIVE) {
                for (var wall : briefingWalls) level.setBlockAndUpdate(wall, Blocks.AIR.defaultBlockState());
                trace("briefing_area_opened", Map.of("blocks", briefingWalls.size()));
                transcript = history();
                for (var miner : team) {
                    require(member(miner).consent() == GroupActivity.Consent.ACCEPTED
                            && transcript.stream().anyMatch(message -> message.sender().equals(miner.actor)
                                    && SystemText.of(PREFIX + "accepted").equals(message.text())),
                            "missing_production_consent_" + miner.scope.maidId());
                }
                trace("invitation_answered", Map.of("members", activity.members(), "transcript", transcript,
                        "productionAgent", "AgentGroupMining (organizer first, one miner per batch)"));
                passed.put("group-invitation", List.of(TRACE));
                enter("team_mining", 800);
            } else if (activity.phase() == Phase.RETURNING) {
                enter("team_return", 180);
            }
        }

        private void observeMiner(Miner miner) throws IOException {
            var member = member(miner);
            var maid = miner.maid;
            int current = AgentGroupMining.rawIron(maid);
            if (current != miner.lastRawIron) {
                trace("backpack_raw_iron_changed", Map.of("member", sample(miner, member),
                        "previous", miner.lastRawIron, "nearbyOreRemovedThisRun", broken.stream()
                                .filter(pos -> maid.blockPosition().distSqr(pos) <= 36).toList()));
                miner.lastRawIron = current;
            }
            if (member.original() == null) return;
            if (activity.plan().id().equals(MaidPicnicMovement.pendingActivity(maid))) {
                require(maid.isWithinRestriction(), "miner_left_home_restriction_" + miner.scope.maidId());
            }
            if (member.participation() == Participation.ACTIVE && activity.plan().id().equals(MaidPicnicMovement.pendingActivity(maid))) {
                if (miner.departure == null && distance(member.original().position(),
                        MaidPicnicMovement.position(maid)) >= 9) {
                    miner.departure = sample(miner, member);
                    trace("member_departed", Map.of("member", miner.departure));
                }
                if (miner.arrival == null && miner.departure != null && maid.getBlockX() >= origin.getX() + 4
                        && (remaining.stream().anyMatch(pos -> maid.blockPosition().distSqr(pos) <= 25)
                            || broken.stream().anyMatch(pos -> maid.blockPosition().distSqr(pos) <= 25))) {
                    miner.arrival = sample(miner, member);
                    trace("member_at_mine", Map.of("member", miner.arrival));
                }
            }
            if (member.participation() == Participation.RETURNING && miner.returning == null) {
                miner.returning = sample(miner, member);
                trace("member_returning", Map.of("member", miner.returning));
            }
            if (member.participation() == Participation.RESTORED && miner.restored == null) {
                miner.restored = sample(miner, member);
                trace("member_restored", Map.of("member", miner.restored));
            }
        }

        private void settle() throws IOException {
            if (terminalAt == 0) {
                terminalAt = System.nanoTime();
                enter("settlement_inventory_and_model", 75);
                writeReceipt(List.of());
            }
            if (System.nanoTime() - terminalAt < Duration.ofSeconds(2).toNanos()) return;
            var answered = modelCalls.stream().filter(call -> call.event().equals("response")).toList();
            if (answered.size() < activity.mining().used()) return;

            var sent = accounting == null ? sentReceipts() : List.<SocialPolicyStore.Request>of();
            writeReceipt(sent);
            boolean restored = team.stream().allMatch(this::restored);
            if (restored) passed.put("team-restored", List.of(TRACE, RECEIPT));
            var count = activity.mining();
            int acquired = team.stream().mapToInt(miner -> AgentGroupMining.rawIron(miner.maid) - miner.before.rawIron()).sum();
            boolean complete = activity.phase() == Phase.FINISHED && activity.end() == GroupActivity.End.MINING_COMPLETE
                    && team.stream().allMatch(miner -> count.rawIron().getOrDefault(miner.scope.maidId(), 0) == count.cap());
            var batches = workEvents.stream().filter(event -> event.event().equals("mining_batch_started"))
                    .map(WorkEvent::detail).toList();
            boolean batched = batches.size() == team.size() && batches.getFirst().equals(team.getFirst().scope.maidId())
                    && team.stream().allMatch(miner -> batches.contains(miner.scope.maidId()));
            boolean conserved = acquired == broken.size() && remaining.size() + acquired == oreBefore
                    && observerIron() == observerBefore && team.stream().allMatch(miner ->
                            AgentGroupMining.rawIron(miner.maid) - miner.before.rawIron()
                                    == count.rawIron().getOrDefault(miner.scope.maidId(), 0));
            if (complete && batched && conserved && acquired > 0) {
                passed.put("inventory-receipt", List.of(TRACE, RECEIPT));
            }
            boolean liveModel = !sent.isEmpty() && sent.size() == count.used() && answered.size() == sent.size()
                    && sent.stream().map(SocialPolicyStore.Request::reference).distinct().count() == sent.size()
                    && answered.stream().map(ModelCall::milestone).distinct().count() == sent.size()
                    && answered.stream().allMatch(call -> sent.stream().anyMatch(row ->
                            row.reference().equals(call.activityId() + "/iron/" + call.milestone())
                                    && "deepseek".equals(row.dispatch().provider())
                                    && MODEL.equals(row.dispatch().model())))
                    && modelCalls.stream().allMatch(call -> call.maidId().equals(team.getFirst().scope.maidId())
                            && call.model().equals(MODEL) && call.provider().equals("deepseek"))
                    && answered.stream().anyMatch(call -> call.reply() != null && call.reply().status() == Status.SUCCEEDED);
            if ((accounting == null ? liveModel : accounting.complete()) && !broken.isEmpty() && team.getFirst().arrival != null
                    && count.rawIron().getOrDefault(team.getFirst().scope.maidId(), 0) > 0) {
                passed.put("leader-mines", List.of(TRACE, RECEIPT));
            }
            passed.put("spectator", List.of(READY, TRACE));
            require(activity.phase() == Phase.FINISHED && activity.end() == GroupActivity.End.MINING_COMPLETE,
                    "production_round_ended_" + activity.end());
            require(team.stream().allMatch(miner -> count.rawIron().getOrDefault(miner.scope.maidId(), 0) == count.cap()),
                    "member_did_not_reach_mining_cap");
            require(passed.keySet().containsAll(CHECKS), "missing_checks_" + CHECKS.stream()
                    .filter(check -> !passed.containsKey(check)).toList());
            require(accounting == null || accounting.complete(), "mining_accounting_incomplete");
            finish(null);
        }

        private boolean restored(Miner miner) {
            var member = member(miner);
            if (miner.departure == null || miner.arrival == null || miner.returning == null || miner.restored == null
                    || member.returned() == null || member.original() == null) return false;
            var actual = miner.restored.state();
            var original = member.original();
            var baseline = miner.before.state();
            return miner.restored.movementActivity() == null && sameJob(baseline, original) && sameJob(original, actual)
                    && distance(original.position(), member.returned().position()) <= 2
                    && distance(original.position(), actual.position()) <= 2
                    && !MaidPicnicMovement.isMining(miner.maid);
        }

        private List<SocialPolicyStore.Request> sentReceipts() throws IOException {
            var server = level.getServer();
            var policy = SpaceService.socialPolicy(server);
            var leader = team.getFirst().scope;
            String prefix = activity.plan().id() + "/iron/";
            return SocialLifeFactsAcceptanceDriver.readRequests(world(server)).stream()
                    .filter(row -> row.stage() == Stage.GROUP_MINING && leader.equals(row.scope())
                            && row.reference().startsWith(prefix) && row.dispatch() != null
                            && row.dispatch().state() == DispatchState.RESPONDED
                            && row.dispatch().httpStatus() != null
                            && policy.receipt(row.id()).filter(row::equals).isPresent())
                    .toList();
        }

        private void writeReceipt(List<SocialPolicyStore.Request> sent) throws IOException {
            write(RECEIPT, Map.of("activityId", activity.plan().id(), "phase", activity.phase(), "end", activity.end(),
                    "ore", Map.of("before", oreBefore, "remaining", remaining, "removed", broken),
                    "observerRawIron", Map.of("before", observerBefore, "after", observerIron()),
                    "ledger", activity.mining(), "members", team.stream().map(miner -> Map.of(
                            "before", miner.before, "after", sample(miner, member(miner)))).toList(),
                    "provider", Map.of("host", "api.deepseek.com", "model", MODEL,
                            "reservedCalls", activity.mining().reserved(), "debitedCalls", activity.mining().used(),
                            "remainingCalls", activity.mining().reserved() - activity.mining().used(),
                            "source", "MaidSocialModel.directDecision response usage.total_tokens when provided",
                            "calls", modelCalls, "sentReceipts", sent)));
        }

        private int observerIron() {
            return owner.getInventory().countItem(Items.RAW_IRON);
        }

        private GroupActivity.Member member(Miner miner) {
            return activity.members().stream().filter(member -> member.scope().equals(miner.scope)).findFirst().orElseThrow();
        }

        private List<Sample> snapshot() {
            return team.stream().map(miner -> sample(miner, activity == null ? null : member(miner))).toList();
        }

        private Sample sample(Miner miner, GroupActivity.Member member) {
            var maid = miner.maid;
            var backpack = maid.getAvailableBackpackInv();
            var slots = new ArrayList<Slot>();
            for (int i = 0; i < backpack.getSlots(); i++) slots.add(slot(i, backpack.getStackInSlot(i)));
            int current = AgentGroupMining.rawIron(maid);
            return new Sample(miner.scope.maidId(), maid.getUUID(), maid.getOwnerUUID(), maid.getName().getString(),
                    miner == team.getFirst() ? "leader" : "follower", MaidSpacePublishing.observeGroupActivity(maid),
                    MaidPicnicMovement.pendingActivity(maid), maid.position(), current,
                    miner.before == null ? 0 : current - miner.before.rawIron(),
                    activity == null ? 0 : activity.mining().rawIron().getOrDefault(miner.scope.maidId(), 0),
                    slot(-1, maid.getMainHandItem()), slots, member);
        }

        private List<Message> history() throws IOException {
            var history = GroupChatService.maidHistory(level.getServer(), team.getFirst().maid, group.id(), 0);
            require(!history.more(), "group_history_truncated");
            return history.messages();
        }

        private void trace(String event, Map<String, ?> details) throws IOException {
            var line = new LinkedHashMap<String, Object>();
            line.put("event", event);
            line.put("activityId", activity.plan().id());
            line.put("tick", level.getGameTime());
            line.put("at", Instant.now().toString());
            line.putAll(details);
            Files.writeString(output().resolve(TRACE), JSON.toJson(line) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }

        private void enter(String next, int seconds) {
            stage = next;
            deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        }
    }

    private static Slot slot(int index, ItemStack stack) {
        return new Slot(index, BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), stack.getDamageValue());
    }

    private static boolean sameJob(Original a, Original b) {
        return a.entity().equals(b.entity()) && a.taskId().equals(b.taskId()) && a.homeMode() == b.homeMode()
                && a.sitting() == b.sitting() && a.followingOwner() == b.followingOwner() && a.schedule().equals(b.schedule())
                && Objects.equals(a.scheduleMode(), b.scheduleMode()) && Objects.equals(a.work(), b.work())
                && Objects.equals(a.idle(), b.idle()) && Objects.equals(a.sleep(), b.sleep())
                && Objects.equals(a.restriction(), b.restriction()) && a.restrictionRadius() == b.restrictionRadius();
    }

    private static double distance(GroupActivity.Place a, GroupActivity.Place b) {
        if (!a.dimension().equals(b.dimension())) return Double.POSITIVE_INFINITY;
        var first = a.position();
        var second = b.position();
        return new BlockPos(first.x(), first.y(), first.z()).distSqr(new BlockPos(second.x(), second.y(), second.z()));
    }

    private static void finish(String failure) {
        var current = run;
        try {
            var report = new LinkedHashMap<String, Object>();
            report.put("schema", 1);
            report.put("profile", PROFILE);
            report.put("model", LeaderMiningAccountingScenario.enabled() ? LeaderMiningAccountingScenario.MODEL : MODEL);
            report.put("completed", !LeaderMiningAccountingScenario.enabled() || failure == null);
            report.put("failure", failure);
            var checks = new LinkedHashMap<String, Object>();
            if (current != null) {
                report.put("stage", current.stage);
                report.put("activityId", current.activity == null ? null : current.activity.plan().id());
                report.put("groupId", current.group == null ? null : current.group.id());
                if (failure != null) {
                    var diagnostic = new LinkedHashMap<String, Object>();
                    diagnostic.put("stage", current.stage);
                    diagnostic.put("failure", failure);
                    diagnostic.put("activity", current.activity);
                    diagnostic.put("observer", Map.of("spectator", current.owner.isSpectator(),
                            "position", current.owner.position()));
                    diagnostic.put("members", current.team.stream().map(miner -> current.sample(miner,
                            current.activity == null ? null : current.activity.members().stream()
                                    .filter(member -> member.scope().equals(miner.scope)).findFirst().orElse(null))).toList());
                    if (current.accounting != null) diagnostic.put("accounting", current.accounting.diagnostic());
                    diagnostic.put("modelCalls", current.modelCalls);
                    diagnostic.put("workEvents", current.workEvents);
                    diagnostic.put("removedOre", current.broken);
                    diagnostic.put("remainingOre", current.remaining);
                    write("failure.json", diagnostic);
                }
            } else {
                write("failure.json", Map.of("stage", "waiting_for_player", "failure", failure));
            }
            for (String check : LeaderMiningAccountingScenario.enabled()
                    ? java.util.stream.Stream.concat(CHECKS.stream(), LeaderMiningAccountingScenario.CHECKS.stream()).toList()
                    : CHECKS) {
                var evidence = current == null ? null : current.passed.get(check);
                checks.put(check, Map.of("status", evidence == null ? "failed" : "passed",
                        "evidence", evidence == null ? List.of("failure.json") : evidence));
            }
            report.put("checks", checks);
            write("acceptance.json", report);
        } catch (IOException | RuntimeException error) {
            HuhuTalk.LOGGER.error("Could not write leader mining fixture evidence", error);
        } finally {
            if (current != null) current.logger.removeHandler(current.handler);
            if (current != null && current.accounting != null) current.accounting.close();
            done = true;
        }
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    private static void write(String name, Object value) throws IOException {
        Files.createDirectories(output());
        var temporary = Files.createTempFile(output(), ".mining-evidence-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(value));
            Files.move(temporary, output().resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
