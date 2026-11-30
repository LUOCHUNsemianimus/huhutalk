package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.Role;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.agent.AgentGoal;
import com.huhutalk.core.agent.AgentGoalBeginTool;
import com.huhutalk.core.agent.AgentGoalProgress;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.agent.NativePathObservationAccess;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.move.TaskMoveTo;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneInputScreen;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.Ticket;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

/** Exercises the ordinary phone and Agent on an isolated, synthetic walking course. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightMaterialAcceptanceDriver {
    private static final String PROFILE = "night-material";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String MAID_NAME = "取材验收女仆";
    private static final String CRIMSON = "minecraft:crimson_stem";
    private static final String WARPED = "minecraft:warped_stem";
    private static final int DELIVERY_WALL_X = 17;
    private static final int MIN_DELIVERY_DISTANCE = 64;
    private static final int MIN_DELIVERY_CHUNK_BOUNDARIES = 4;
    private static final String DELIVERY_TEXT = "【不限感知】能去收集两块绯红菌柄，回来亲手交给我吗？";
    private static final String SECOND_TEXT = "【不限感知】请再出门收集一块诡异菌柄（minecraft:warped_stem），带回来交给我。";
    private static final String OLD_TEXT = "请去收集一块诡异菌柄带给我，先登记成一个实际的游戏任务。";
    private static final List<String> CHECKS = List.of("old-mode", "world-query", "material-delivery", "cancel-release");
    private static final Set<String> MATERIAL_TICKETS = Set.of("huhutalk_material_walk", "huhutalk_material_query");
    private static final Gson JSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
    private static final String CAPTURE_SITE = "huhutalk_night_material_capture";
    private static volatile Run run;
    private static volatile boolean done;

    private NightMaterialAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (!enabled() || !(event.getLevel() instanceof ServerLevel level)
                || level.getServer().isDedicatedServer() || !world(level.getServer()).equals(expectedWorld())) return;
        Run current = run;
        if (event.getEntity() instanceof EntityMaid maid && (current == null || maid != current.maid)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onServerTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (!enabled() || done || server.isDedicatedServer() || !world(server).equals(expectedWorld())
                || server.getPlayerList().getPlayers().size() != 1) return;
        try {
            var owner = server.getPlayerList().getPlayers().getFirst();
            if (run == null) run = new Run(server, owner);
            run.tick(owner);
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Night material fixture failed", failure);
            finish(failure.toString());
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (done) {
            mc.stop();
            return;
        }
        if (run == null || mc.player == null || mc.screen != null) return;
        try {
            run.sendPhoneInput();
        } catch (ReflectiveOperationException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Night material phone input failed", failure);
            run.clientFailure = failure.toString();
        }
    }

    private enum Phase { SETUP, DELIVERY, DELIVERY_SETTLED, SECOND, CANCEL, CANCEL_SETTLED, OLD }

    private record PhoneTurn(String text, long queuedTick) {}

    private record Position(double x, double y, double z) {
        static Position of(Vec3 point) { return new Position(point.x, point.y, point.z); }
    }

    private record Inventories(Map<String, Integer> owner, Map<String, Integer> maid) {}

    private record Lease(int x, int z, String type, String goal, int level) {}

    private record Navigation(boolean pathPresent, boolean active, String activePathOwner, Position destination,
                              BlockPos pathTarget, BlockPos cachedTarget, BlockPos brainPathTarget,
                              BlockPos walkTarget, String walkOwner, UUID trackedEntity, Long pathWrites) {
        boolean released() { return !active && walkTarget == null && brainPathTarget == null; }
    }

    private record MaterialPath(net.minecraft.world.level.pathfinder.Path path, long writes) {}

    private static final class Run {
        private final MinecraftServer server;
        private final ServerLevel level;
        private final UUID ownerId;
        private final AgentReadback agent = new AgentReadback();
        private final Map<String, Map<String, Object>> evidence = new LinkedHashMap<>();
        private final Map<String, List<String>> passed = new LinkedHashMap<>();
        private final List<Map<String, Object>> deliveryTrace = new ArrayList<>();
        private final List<Map<String, Object>> cancelTrace = new ArrayList<>();
        private final Set<String> pickupIds = new LinkedHashSet<>();
        private final Set<ChunkPos> outboundChunks = new LinkedHashSet<>();
        private final Set<ChunkPos> returnChunks = new LinkedHashSet<>();
        private final Map<String, Object> context = new LinkedHashMap<>();
        private final Map<String, HuhuTalkChatCallback> phoneRequests = new LinkedHashMap<>();

        private volatile PhoneTurn pending;
        private volatile PhoneTurn sent;
        private volatile String clientFailure;
        private ChatPage chat;
        private EntityMaid maid;
        private String stableId;
        private Phase phase;
        private long deadline;
        private long settleUntil;
        private BlockPos base;
        private List<BlockPos> deliveryBlocks;
        private BlockPos cancelBlock;
        private Inventories before;
        private Inventories delivered;
        private AgentGoal firstGoal;
        private AgentGoal secondGoal;
        private MaterialPath latestMaterialPath;
        private JsonObject cancelledTrip;
        private BlockPos moveTarget;
        private Vec3 moveStart;
        private long moveIssuedTick;
        private boolean moveArrived;
        private String cancelText;
        private Vec3 ownerAtOrder;
        private Vec3 priorPosition;
        private double maxStep;
        private double farthest;
        private double farthestAfterPickup;
        private boolean outboundPath;
        private boolean passedDeliveryWall;
        private long oldObserveUntil = -1;
        private String failurePhase;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            this.server = server;
            level = owner.serverLevel();
            ownerId = owner.getUUID();
            require(level == server.overworld() && world(server).toRealPath().equals(expectedWorld().toRealPath()),
                    "isolated_world_mismatch");
            for (String check : CHECKS) evidence.put(check, new LinkedHashMap<>());
            move(Phase.SETUP, 45);
        }

        void move(Phase next, int seconds) {
            deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
            failurePhase = next.name();
            phase = next;
        }

        void tick(ServerPlayer owner) throws IOException, ReflectiveOperationException {
            require(clientFailure == null, "phone_input_failed " + clientFailure);
            require(System.nanoTime() < deadline, "timeout_" + phase);
            require(owner.getUUID().equals(ownerId) && owner.serverLevel() == level && owner.isAlive(),
                    "fixture_owner_changed");
            if (phase == Phase.SETUP) {
                if (maid == null) setup(owner);
                if (maid.onGround() && owner.onGround()) startDelivery(owner);
                return;
            }
            require(maid.isAlive() && !maid.isRemoved() && level.getEntity(maid.getUUID()) == maid,
                    "fixture_maid_unavailable");
            require(owner.position().distanceToSqr(ownerAtOrder) <= .01,
                    "fixture_owner_moved " + owner.position());
            Vec3 position = maid.position();
            maxStep = Math.max(maxStep, position.distanceTo(priorPosition));
            priorPosition = position;
            require(maxStep < 4.0, "fixture_maid_position_discontinuity " + maxStep);

            AgentGoal goal = agent.goal(server, maid.getUUID());
            JsonObject trip = agent.trip(server, maid.getUUID());
            List<Lease> leases = agent.leases(level);
            MaterialPath materialPath = agent.materialPath(server, maid.getUUID());
            Navigation nav = navigation(maid, materialPath);
            context.put("latestServerTick", level.getGameTime());
            context.put("latestGoalStatus", goal == null ? null : goal.status().jsonName());
            context.put("latestTrip", trip);
            context.put("latestNavigation", nav);
            context.put("latestMaterialTickets", leases);
            switch (phase) {
                case DELIVERY -> observeDelivery(owner, goal, trip, leases, nav);
                case DELIVERY_SETTLED -> afterDelivery(owner, goal, trip, leases, nav);
                case SECOND, CANCEL, CANCEL_SETTLED -> observeCancelled(owner, goal, trip, leases, nav, materialPath);
                case OLD -> observeLimited(owner, goal, trip, leases);
                default -> throw new IllegalStateException("unexpected phase " + phase);
            }
        }

        private void setup(ServerPlayer owner) {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
            level.getGameRules().getRule(GameRules.RULE_DOBLOCKDROPS).set(true, server);
            owner.setGameMode(GameType.SURVIVAL);
            ChunkPos chunk = owner.chunkPosition();
            base = new BlockPos(chunk.getMinBlockX(), level.getMaxBuildHeight() - 32, chunk.getMiddleBlockZ());
            // A two-sided bypass around an opaque wall. All work after setup uses normal entity movement.
            for (int x = 0; x <= 113; x++) {
                for (int z = -7; z <= 7; z++) {
                    level.setBlockAndUpdate(base.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                }
            }
            for (int y = 0; y <= 3; y++) {
                for (int z = -2; z <= 2; z++) {
                    level.setBlockAndUpdate(base.offset(DELIVERY_WALL_X, y, z), Blocks.STONE.defaultBlockState());
                }
                for (int z = -4; z <= 4; z++) {
                    level.setBlockAndUpdate(base.offset(104, y, z), Blocks.STONE.defaultBlockState());
                }
            }
            deliveryBlocks = List.of(base.offset(80, 0, 0), base.offset(81, 0, 1));
            for (BlockPos target : deliveryBlocks) level.setBlockAndUpdate(target, Blocks.CRIMSON_STEM.defaultBlockState());
            cancelBlock = base.offset(107, 0, 0);
            level.setBlockAndUpdate(cancelBlock, Blocks.WARPED_STEM.defaultBlockState());
            owner.teleportTo(base.getX() + 2.5, base.getY(), base.getZ() + .5);
            owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            require(owner.getInventory().add(new ItemStack(Items.CRIMSON_STEM)), "owner_fixture_inventory_unavailable");

            maid = new EntityMaid(level);
            maid.setTame(true, true);
            maid.setOwnerUUID(ownerId);
            maid.setHomeModeEnable(false);
            // Keep native follow/warp outside the test course, including after task restoration.
            maid.restrictTo(base, 120);
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal(MAID_NAME));
            maid.setModelId("geckolib:winefox");
            maid.setPos(base.getX() + 12.5, base.getY(), base.getZ() + .5);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            maid.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_AXE));
            require(maid.getAvailableInv(false).insertItem(0, new ItemStack(Items.CRIMSON_STEM), false).isEmpty(),
                    "maid_fixture_inventory_unavailable");
            var ai = maid.getAiChatManager();
            ai.customSetting = "你是会用手机与主人联系的女仆。对于明确的工作和停止请求，先用实际游戏工具办理，再简短回复。";
            ai.llmSite = "deepseek";
            ai.llmModel = MODEL;
            ai.chatLanguage = "zh_cn";
            ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            if (!(ai.getLLMSite() instanceof LLMOpenAISite site) || !official(site) || !MODEL.equals(ai.getLLMModel())) {
                throw new IllegalStateException("official_deepseek_flash_unavailable");
            }
            require(AvailableSites.LLM_SITES.putIfAbsent(CAPTURE_SITE, new MaterialSite(site)) == null,
                    "fixture_capture_site_already_registered");
            ai.llmSite = CAPTURE_SITE;
            require(level.addFreshEntity(maid), "fixture_maid_not_spawned");
            stableId = MaidStableIdHelper.getOrCreateStableId(maid);
            require(stableId != null && !stableId.isBlank(), "fixture_maid_stable_id_missing");
            context.put("terrain", "synthetic isolated overworld walking course");
            context.put("provider", Map.of("site", "deepseek", "endpointHost", "api.deepseek.com", "model", ai.getLLMModel()));
            context.put("owner", ownerId);
            context.put("maid", maid.getUUID());
            context.put("stableId", stableId);
            context.put("nativeFollowRadius", maid.getRestrictRadius());
        }

        private void startDelivery(ServerPlayer owner) throws ReflectiveOperationException {
            var leases = agent.leases(level);
            require(agent.goal(server, maid.getUUID()) == null && agent.trip(server, maid.getUUID()) == null
                    && leases.isEmpty(), "fixture_agent_state_not_empty");
            var startNavigation = navigation(maid, null);
            require(startNavigation.released() && !startNavigation.pathPresent() && startNavigation.cachedTarget() == null,
                    "fixture_navigation_not_empty " + startNavigation);
            before = inventories(owner);
            priorPosition = maid.position();
            ownerAtOrder = owner.position();
            double remoteDistance = priorPosition.distanceTo(ownerAtOrder);
            require(remoteDistance >= 8, "fixture_owner_not_remote " + remoteDistance);
            require(deliveryBlocks.stream().allMatch(pos -> level.getBlockState(pos).is(Blocks.CRIMSON_STEM)),
                    "fixture_delivery_blocks_missing");
            var query = evidence.get("world-query");
            query.put("startTick", level.getGameTime());
            query.put("startNavigation", startNavigation);
            query.put("startMaterialTickets", leases);
            query.put("maidAtPhoneOrder", Position.of(priorPosition));
            query.put("startTargets", deliveryBlocks.stream().map(target -> {
                int boundaries = chunkDistance(maid.blockPosition(), target);
                require(maid.position().distanceTo(target.getCenter()) >= MIN_DELIVERY_DISTANCE
                                && boundaries >= MIN_DELIVERY_CHUNK_BOUNDARIES,
                        "fixture_delivery_target_too_near " + target);
                var sample = new LinkedHashMap<>(hiddenTarget(target));
                sample.put("chunkBoundariesFromStart", boundaries);
                return sample;
            }).toList());
            query.put("ownerDistanceAtPhoneOrder", remoteDistance);
            query.put("ownerAtPhoneOrder", Position.of(ownerAtOrder));
            evidence.get("material-delivery").put("inventoriesBefore", before);
            queue(DELIVERY_TEXT);
            move(Phase.DELIVERY, 210);
        }

        private Map<String, Object> hiddenTarget(BlockPos target) {
            var eye = maid.getEyePosition();
            var hit = level.clip(new ClipContext(eye, target.getCenter(), ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE, maid));
            boolean occluded = hit.getType() == HitResult.Type.BLOCK && !hit.getBlockPos().equals(target);
            double distance = maid.position().distanceTo(target.getCenter());
            require(distance > 8 && occluded && level.getBlockState(hit.getBlockPos()).is(Blocks.STONE),
                    "fixture_target_not_remote_and_occluded " + target);
            return Map.of("target", Position.of(target.getCenter()), "block", blockId(target), "clearLine", false,
                    "distanceFromFeet", distance, "maidEye", Position.of(eye),
                    "occluder", Position.of(hit.getBlockPos().getCenter()));
        }

        private static int chunkDistance(BlockPos from, BlockPos to) {
            var start = new ChunkPos(from);
            var end = new ChunkPos(to);
            return Math.max(Math.abs(start.x - end.x), Math.abs(start.z - end.z));
        }

        private void observeDelivery(ServerPlayer owner, AgentGoal goal, JsonObject trip, List<Lease> leases,
                                     Navigation nav) throws IOException {
            if (goal == null || trip == null) return;
            requireOrder(goal, trip, DELIVERY_TEXT, CRIMSON, 2);
            firstGoal = goal;
            int picked = trip.get("picked").getAsInt();
            Inventories current = inventories(owner);
            double ownerDistance = maid.position().distanceTo(owner.position());
            farthest = Math.max(farthest, ownerDistance);
            String stage = trip.get("phase").getAsString();
            if ("material".equals(nav.activePathOwner()) && picked < 2 && stage.equals("approach")) {
                outboundChunks.add(maid.chunkPosition());
                if (!outboundPath) {
                    sample(deliveryTrace, trip, leases, nav, current);
                    evidence.get("material-delivery").put("firstOutboundPath", deliveryTrace.getLast());
                    outboundPath = true;
                }
                if (!passedDeliveryWall && maid.getX() >= base.getX() + DELIVERY_WALL_X + 1) {
                    sample(deliveryTrace, trip, leases, nav, current);
                    evidence.get("material-delivery").put("outboundPastWall", deliveryTrace.getLast());
                    passedDeliveryWall = true;
                }
            }
            if ("material".equals(nav.activePathOwner()) && picked == 2 && stage.equals("return")) {
                if (returnChunks.isEmpty()) {
                    sample(deliveryTrace, trip, leases, nav, current);
                    evidence.get("material-delivery").put("firstReturnPath", deliveryTrace.getLast());
                }
                returnChunks.add(maid.chunkPosition());
            }
            if (picked == 2) farthestAfterPickup = Math.max(farthestAfterPickup, ownerDistance);
            if (trip.has("first_query") && !passed.containsKey("world-query")) {
                var found = trip.getAsJsonObject("first_query");
                var target = blockPos(found.getAsJsonObject("target"));
                int boundaries = chunkDistance(blockPos(found.getAsJsonObject("maid_feet")), target);
                require(goal.id().equals(trip.get("goal_id").getAsString())
                        && pending.equals(sent) && found.get("game_time").getAsLong() >= pending.queuedTick()
                        && deliveryBlocks.contains(target) && !found.get("limited_visible").getAsBoolean()
                        && !found.get("clear_line").getAsBoolean()
                        && found.get("distance").getAsDouble() >= MIN_DELIVERY_DISTANCE
                        && boundaries >= MIN_DELIVERY_CHUNK_BOUNDARIES,
                        "world_query_did_not_find_hidden_fixture_target " + found);
                var reply = replyFor(DELIVERY_TEXT);
                if (!reply.isEmpty()) {
                    evidence.get("world-query").put("productionQuery", found);
                    evidence.get("world-query").put("productionQueryChunkBoundaries", boundaries);
                    evidence.get("world-query").put("phoneArchive", reply);
                    evidence.get("world-query").put("parsedMaterial", goal.contract().requirements());
                    evidence.get("world-query").put("phoneToolBinding", verifyBegin(DELIVERY_TEXT, goal, CRIMSON, 2));
                    pass("world-query");
                }
            }
            if (trip.has("last_harvest")) {
                var harvest = trip.getAsJsonObject("last_harvest");
                for (var entry : harvest.getAsJsonObject("pickup").getAsJsonArray("entities")) {
                    var pickup = entry.getAsJsonObject();
                    if (!pickupIds.add(pickup.get("uuid").getAsString())) continue;
                    require(deliveryBlocks.contains(blockPos(harvest.getAsJsonObject("target")))
                            && harvest.get("broken").getAsBoolean() && harvest.get("block_before").getAsString().equals(CRIMSON)
                            && harvest.get("block_after").getAsString().equals("minecraft:air")
                            && pickup.get("item").getAsString().equals(CRIMSON) && pickup.get("initial").getAsInt() == 1
                            && pickup.get("remaining").getAsInt() == 0 && pickup.get("inventory_gain").getAsInt() == 1
                            && pickup.get("proven").getAsInt() == 1 && pickup.get("pickup_call").getAsBoolean(),
                            "fixture_pickup_unverified " + harvest);
                    sample(deliveryTrace, trip, leases, nav, current);
                }
            }
            if (level.getGameTime() % 10 == 0 || goal.status().terminal()) sample(deliveryTrace, trip, leases, nav, current);
            if (!goal.status().terminal()) {
                require(count(current.owner(), CRIMSON) == count(before.owner(), CRIMSON)
                        && count(current.maid(), CRIMSON) == count(before.maid(), CRIMSON) + picked,
                        "inventory_changed_without_proven_pickup_or_handoff");
                return;
            }
            require(goal.status() == AgentGoal.Status.COMPLETED && passed.containsKey("world-query"),
                    "material_goal_did_not_complete " + goal.statusReason());
            require(outboundPath && passedDeliveryWall && outboundChunks.size() > MIN_DELIVERY_CHUNK_BOUNDARIES
                    && returnChunks.size() > MIN_DELIVERY_CHUNK_BOUNDARIES
                    && farthestAfterPickup >= MIN_DELIVERY_DISTANCE && farthest >= farthestAfterPickup
                    && ownerDistance <= 3 && trip.get("walked").getAsDouble() >= 2 * MIN_DELIVERY_DISTANCE,
                    "outbound_and_return_not_observed");
            require(pickupIds.size() == 2 && picked == 2 && trip.get("delivered").getAsInt() == 2
                    && deliveryBlocks.stream().allMatch(pos -> level.getBlockState(pos).isAir())
                    && before.maid().equals(current.maid()) && gained(before.owner(), current.owner(), CRIMSON, 2),
                    "delivered_inventory_not_conserved");
            require(goal.deliveries().stream().allMatch(item -> item.goalId().equals(goal.id())
                            && ownerId.equals(item.ownerUuid()) && maid.getUUID().equals(item.maidUuid())
                            && CRIMSON.equals(item.itemId()) && item.removedFromInventory())
                    && goal.deliveries().stream().map(AgentGoalProgress.Delivery::evidenceId).distinct().count() == goal.deliveries().size()
                    && goal.deliveries().stream().mapToInt(AgentGoalProgress.Delivery::count).sum() == 2,
                    "delivery_receipts_missing_or_duplicate");
            delivered = current;
            var data = evidence.get("material-delivery");
            data.put("terminalTrip", trip);
            data.put("inventoriesAfter", delivered);
            data.put("maximumObservedStep", maxStep);
            data.put("farthestAfterPickup", farthestAfterPickup);
            data.put("outboundChunks", outboundChunks);
            data.put("returnChunks", returnChunks);
            data.put("pickupEntityIds", pickupIds);
            data.put("deliveryReceipts", goal.deliveries());
            data.put("trace", deliveryTrace);
            saveGoal("delivered-goal.dat", goal);
            // Probe the existing manual handoff entry after the automatic transfer has already completed.
            var repeat = AgentGoalService.claimGoalItems(owner, goal.id());
            require(!repeat.ok() && repeat.totalCount() == 0 && delivered.equals(inventories(owner)), "repeat_claim_changed_inventory");
            data.put("repeatClaim", repeat);
            settleUntil = level.getGameTime() + 40;
            move(Phase.DELIVERY_SETTLED, 20);
        }

        private void afterDelivery(ServerPlayer owner, AgentGoal goal, JsonObject trip, List<Lease> leases,
                                   Navigation nav) throws IOException {
            require(delivered.equals(inventories(owner)) && firstGoal.equals(goal), "delivery_changed_during_settle");
            if (level.getGameTime() < settleUntil) return;
            require(trip.get("own_tickets").getAsInt() == 0 && leases.isEmpty(), "delivery_left_tickets");
            evidence.get("material-delivery").put("inventoryAfter40Ticks", inventories(owner));
            pass("material-delivery", "delivered-goal.dat");
            var data = evidence.get("cancel-release");
            data.put("startTarget", hiddenTarget(cancelBlock));
            data.put("inventoriesBeforeSecondTask", delivered);
            data.put("trace", cancelTrace);
            queue(SECOND_TEXT);
            move(Phase.SECOND, 240);
        }

        private void observeCancelled(ServerPlayer owner, AgentGoal goal, JsonObject trip, List<Lease> leases,
                                      Navigation nav, MaterialPath materialPath) throws IOException, ReflectiveOperationException {
            Inventories current = inventories(owner);
            require(delivered.equals(current) && level.getBlockState(cancelBlock).is(Blocks.WARPED_STEM),
                    "second_task_altered_inventory_or_target");
            if (phase == Phase.CANCEL_SETTLED) {
                require(goal != null && trip != null && secondGoal.id().equals(goal.id()), "cancelled_goal_disappeared");
            }
            if (goal == null || goal.id().equals(firstGoal.id()) || trip == null) return;
            requireOrder(goal, trip, SECOND_TEXT, WARPED, 1);
            require(secondGoal == null || secondGoal.id().equals(goal.id()), "second_goal_id_changed");
            secondGoal = goal;
            require(trip.get("picked").getAsInt() == 0 && trip.get("delivered").getAsInt() == 0
                    && goal.deliveries().isEmpty(), "second_goal_produced_material");
            var data = evidence.get("cancel-release");
            if (materialPath != null) latestMaterialPath = materialPath;
            if (level.getGameTime() % 10 == 0) sample(cancelTrace, trip, leases, nav, current);
            if (phase == Phase.SECOND) {
                require(goal.status() == AgentGoal.Status.ACTIVE, "second_goal_ended_before_cancel " + goal.statusReason());
                if (!"material".equals(nav.activePathOwner()) || !"approach".equals(trip.get("phase").getAsString())
                        || leases.stream().noneMatch(lease -> lease.goal().equals(goal.id())
                                && "huhutalk_material_walk".equals(lease.type()))) return;
                var found = trip.getAsJsonObject("first_query");
                require(found != null && cancelBlock.equals(blockPos(found.getAsJsonObject("target"))), "second_goal_wrong_target");
                var reply = replyFor(SECOND_TEXT);
                if (reply.isEmpty() || trip.get("walked").getAsDouble() < 1.0D) return;
                data.put("secondPhoneArchive", reply);
                data.put("parsedMaterial", goal.contract().requirements());
                data.put("phoneToolBinding", verifyBegin(SECOND_TEXT, goal, WARPED, 1));
                require(!phoneRequests.get(DELIVERY_TEXT).getArchiveTurn().playerMessageId()
                                .equals(reply.getFirst().messageId()), "second_order_reused_first_request_id");
                sample(cancelTrace, trip, leases, nav, current);
                data.put("beforeCancel", cancelTrace.getLast());
                cancelText = "请现在取消取材任务 " + goal.id() + "，停下来，不要再采集或交付。";
                queue(cancelText);
                data.put("cancelQueuedTick", pending.queuedTick());
                move(Phase.CANCEL, 150);
                return;
            }
            if (phase == Phase.CANCEL && !goal.status().terminal()) {
                sample(cancelTrace, trip, leases, nav, current);
                data.put("lastTickBeforeTerminal", cancelTrace.getLast());
                return;
            }
            require(goal.status() == AgentGoal.Status.CANCELLED && "goal_cancelled".equals(goal.statusReason()),
                    "second_goal_not_cancelled_by_owner " + goal.statusReason());
            require(materialPath == null && agent.liveTrip(server, maid.getUUID()) == null && trip.get("own_tickets").getAsInt() == 0
                    && leases.isEmpty(), "cancel_left_material_work_or_tickets " + leases);
            long sinceCancel = level.getGameTime() - goal.endedGameTime();
            var postCancel = new LinkedHashMap<String, Object>();
            postCancel.put("tick", level.getGameTime());
            postCancel.put("ticksSinceCancel", sinceCancel);
            postCancel.put("navigation", nav);
            postCancel.put("maidFeet", Position.of(maid.position()));
            postCancel.put("inventories", current);
            cancelTrace.add(postCancel);
            if (phase == Phase.CANCEL) {
                cancelledTrip = trip.deepCopy();
                data.put("cancelledAtTick", goal.endedGameTime());
                data.put("cancelledTrip", cancelledTrip);
                data.put("immediatelyAfterCancel", postCancel);
                move(Phase.CANCEL_SETTLED, 90);
            }
            var oldPath = latestMaterialPath.path();
            require(maid.getNavigation().getPath() != oldPath
                            && maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null) != oldPath,
                    "cancel_left_issued_material_path " + nav);
            require(!nav.active() || "brain".equals(nav.activePathOwner()) || !oldPath.getTarget().equals(nav.pathTarget()),
                    "cancel_reactivated_material_destination " + nav);
            require(cancelledTrip.equals(trip), "cancelled_material_receipt_changed");
            if ("owner".equals(nav.walkOwner())) data.putIfAbsent("firstNativeOwnerWalkAfterCancel", postCancel);
            if (sinceCancel >= 60) data.putIfAbsent("after60Ticks", postCancel);
            var reply = replyFor(cancelText);
            if (moveTarget == null) {
                if (!reply.isEmpty() && !HuhuTalkChatCallback.isPhoneChatActive(maid)) {
                    issuePostCancelMove(owner, oldPath.getTarget(), data);
                }
                return;
            }
            observePostCancelMove(nav, postCancel, data);
            if (!moveArrived || level.getGameTime() - moveIssuedTick < 60) return;
            var lateClaim = AgentGoalService.claimGoalItems(owner, goal.id());
            require(!lateClaim.ok() && lateClaim.totalCount() == 0 && delivered.equals(inventories(owner)),
                    "late_cancelled_claim_changed_inventory");
            data.put("lateClaim", lateClaim);
            data.put("cancelPhoneArchive", reply);
            saveGoal("cancelled-goal.dat", goal);
            pass("cancel-release", "cancelled-goal.dat");
            evidence.get("old-mode").put("startTarget", hiddenTarget(cancelBlock));
            queue(OLD_TEXT);
            move(Phase.OLD, 150);
        }

        private void issuePostCancelMove(ServerPlayer owner, BlockPos oldTarget, Map<String, Object> data) {
            moveStart = maid.position();
            moveTarget = selectPostCancelStand(moveStart, oldTarget);
            double distance = moveStart.distanceTo(Vec3.atBottomCenterOf(moveTarget));
            require(!moveTarget.equals(oldTarget) && distance >= 6 && distance <= 24 && !MaidMoveData.hasTarget(maid),
                    "fixture_move_target_not_distinct_and_near " + moveTarget + " distance=" + distance);
            // The movement task runs in the work schedule. Only advance the isolated world's clock here.
            level.setDayTime(6_000L);
            String command = "/huhutalk stay %s %d %d %d".formatted(maid.getUUID(),
                    moveTarget.getX(), moveTarget.getY(), moveTarget.getZ());
            moveIssuedTick = level.getGameTime();
            data.put("moveCommand", Map.of("command", command, "owner", owner.getUUID(), "tick", moveIssuedTick,
                    "start", Position.of(moveStart), "target", moveTarget, "oldTarget", oldTarget,
                    "startDistance", distance));
            // Match a cheats-enabled singleplayer world for the registered player command.
            var players = server.getPlayerList();
            boolean allowedCommands = players.isAllowCommandsForAllPlayers();
            players.setAllowCommandsForAllPlayers(true);
            try {
                server.getCommands().performPrefixedCommand(owner.createCommandSourceStack(), command);
            } finally {
                players.setAllowCommandsForAllPlayers(allowedCommands);
            }
            require(moveTarget.equals(MaidMoveData.resolveTarget(maid)) && maid.getTask() == TaskMoveTo.INSTANCE
                    && moveStart.equals(maid.position()), "fixture_move_command_did_not_install_walk");
        }

        private BlockPos selectPostCancelStand(Vec3 start, BlockPos oldTarget) {
            int startX = BlockPos.containing(start).getX();
            // The two z = +/-5 lanes bypass both walls with floor to either side.
            int nearLane = start.z >= base.getZ() + .5 ? 5 : -5;
            for (int lane : new int[]{nearLane, -nearLane}) {
                for (int offset : new int[]{10, -10}) {
                    int courseX = startX + offset - base.getX();
                    if (courseX < 1 || courseX > 112) continue;
                    BlockPos stand = base.offset(courseX, 0, lane);
                    double distance = start.distanceTo(Vec3.atBottomCenterOf(stand));
                    if (stand.equals(oldTarget) || distance < 6 || distance > 24 || !level.hasChunkAt(stand)) continue;
                    BlockPos head = stand.above();
                    if (level.getBlockState(stand.below()).is(Blocks.STONE)
                            && level.getBlockState(stand).getCollisionShape(level, stand).isEmpty()
                            && level.getBlockState(head).getCollisionShape(level, head).isEmpty()
                            && level.getFluidState(stand).isEmpty() && level.getFluidState(head).isEmpty()) {
                        return stand;
                    }
                }
            }
            throw new IllegalStateException("fixture_no_safe_post_cancel_stand start=" + start + " oldTarget=" + oldTarget);
        }

        private void observePostCancelMove(Navigation nav, Map<String, Object> sample, Map<String, Object> data) {
            if (moveArrived) return;
            if (MaidMoveData.hasTarget(maid)) {
                require(moveTarget.equals(MaidMoveData.resolveTarget(maid)) && maid.getTask() == TaskMoveTo.INSTANCE,
                        "cancelled_goal_displaced_new_move_command");
                if (nav.active() && "brain".equals(nav.activePathOwner()) && moveTarget.equals(nav.pathTarget())
                        && moveTarget.equals(nav.walkTarget())) {
                    data.putIfAbsent("firstCommandPath", sample);
                }
                return;
            }
            double travelled = moveStart.distanceTo(maid.position());
            double remaining = maid.position().distanceTo(Vec3.atBottomCenterOf(moveTarget));
            require(data.containsKey("firstCommandPath") && travelled >= 2 && remaining <= 4.75,
                    "new_move_command_ended_without_walking_to_target " + travelled + " remaining=" + remaining);
            moveArrived = true;
            data.put("moveArrival", sample);
            data.put("moveDistance", travelled);
        }

        private void observeLimited(ServerPlayer owner, AgentGoal goal, JsonObject trip, List<Lease> leases) throws IOException {
            require(leases.isEmpty() && agentHasNoNewTrip(trip), "limited_mode_used_material_query");
            if (goal == null || goal.id().equals(secondGoal.id())) return;
            require(goal.perceptionMode() == AgentGoal.PerceptionMode.LIMITED && OLD_TEXT.equals(goal.requestText())
                    && trip == null && delivered.equals(inventories(owner)) && level.getBlockState(cancelBlock).is(Blocks.WARPED_STEM),
                    "original_mode_changed_or_gained_world_query");
            var reply = replyFor(OLD_TEXT);
            if (reply.isEmpty() || HuhuTalkChatCallback.isPhoneChatActive(maid)) return;
            if (oldObserveUntil < 0) oldObserveUntil = level.getGameTime() + 60;
            if (level.getGameTime() < oldObserveUntil) return;
            var data = evidence.get("old-mode");
            data.put("phoneArchive", reply);
            data.put("phoneToolBinding", verifyBegin(OLD_TEXT, goal, null, 0));
            data.put("mode", goal.perceptionMode().id());
            data.put("goalId", goal.id());
            data.put("observationTicksAfterPhoneReply", 60);
            data.put("materialTrip", trip);
            data.put("materialTickets", leases);
            data.put("inventories", inventories(owner));
            pass("old-mode");
            finish(null);
        }

        private boolean agentHasNoNewTrip(JsonObject trip) {
            return trip == null || secondGoal.id().equals(trip.get("goal_id").getAsString());
        }

        private void requireOrder(AgentGoal goal, JsonObject trip, String phoneText, String item, int count) {
            require(ownerId.equals(goal.ownerUuid()), "material_order_owner_mismatch " + goal.ownerUuid());
            require(maid.getUUID().equals(goal.maidUuid()) && stableId.equals(goal.stableId()),
                    "material_order_maid_mismatch " + goal.maidUuid() + " " + goal.stableId());
            require(goal.perceptionMode() == AgentGoal.PerceptionMode.UNLIMITED,
                    "material_order_mode_mismatch " + goal.perceptionMode());
            require(phoneText.substring("【不限感知】".length()).equals(goal.requestText()),
                    "material_order_phone_text_mismatch " + goal.requestText());
            require(goal.id().equals(trip.get("goal_id").getAsString()), "material_order_trip_goal_mismatch " + trip);
            var requirements = goal.contract().requirements();
            require(requirements.size() == 1, "material_order_requirement_size_mismatch " + requirements);
            require(item.equals(requirements.getFirst().itemId()) && item.equals(trip.get("item").getAsString()),
                    "material_order_item_mismatch " + requirements + " trip=" + trip.get("item"));
            require(count == requirements.getFirst().count() && count == trip.get("requested").getAsInt(),
                    "material_order_count_mismatch " + requirements + " trip=" + trip.get("requested"));
        }

        private Map<String, Object> verifyBegin(String request, AgentGoal goal, String item, int count) {
            var phone = phoneRequests.get(request);
            var turn = phone.getArchiveTurn();
            var messages = phone.getMessages();
            var currentUser = messages.reversed().stream().filter(message -> message.role() == Role.USER)
                    .findFirst().orElseThrow();
            require(request.equals(currentUser.message()) && request.equals(phone.getAgentGoalRequestText()),
                    "phone_model_current_request_mismatch " + turn.playerMessageId());
            require(goal.createdGameTime() >= currentUser.gameTime(), "phone_goal_predates_current_request " + goal.id());
            var calls = messages.stream().map(LLMMessage::toolCalls).filter(java.util.Objects::nonNull)
                    .flatMap(List::stream).filter(call -> AgentGoalBeginTool.TOOL_ID.equals(call.getFunction().getName()))
                    .toList();
            require(calls.size() == 1, "phone_begin_tool_call_count " + calls.size());
            var call = calls.getFirst();
            var arguments = JsonParser.parseString(call.getFunction().getArguments()).getAsJsonObject();
            if (item != null) {
                require(arguments.has("item") && item.equals(arguments.get("item").getAsString()),
                        "phone_begin_tool_item_mismatch " + arguments);
                require(arguments.has("count") && count == arguments.get("count").getAsInt(),
                        "phone_begin_tool_count_mismatch " + arguments);
            }
            var receipts = messages.stream().filter(message -> message.role() == Role.TOOL
                    && call.getId().equals(message.toolCallId())).toList();
            require(receipts.size() == 1, "phone_begin_tool_receipt_count " + receipts.size());
            var receipt = JsonParser.parseString(receipts.getFirst().message()).getAsJsonObject();
            require(receipt.get("ok").getAsBoolean() && goal.id().equals(receipt.get("goal_id").getAsString()),
                    "phone_begin_tool_goal_id_mismatch " + receipt);
            return Map.of("source", "live_model", "requestId", turn.playerMessageId(), "turnId", turn.turnId(),
                    "currentModelUserMessage", currentUser.message(), "arguments", arguments,
                    "toolCallId", call.getId(), "toolReceipt", receipt);
        }

        private final class MaterialSite extends LLMOpenAISite {
            private final LLMOpenAISite provider;

            MaterialSite(LLMOpenAISite provider) {
                super(CAPTURE_SITE, provider.icon(), provider.url(), true, "", provider.hasThinkingField(),
                        Map.of(), provider.modelEntries());
                this.provider = provider;
            }

            @Override
            public LLMClient client() {
                return callback -> {
                    if (callback instanceof HuhuTalkChatCallback phone && phone.getArchiveTurn() != null
                            && phone.getMaid() == maid && phone.isAgentGoalEnabled()) {
                        var turn = phone.getArchiveTurn();
                        String text = phone.getAgentGoalRequestText();
                        require(phone.isOnServerThread() && ownerId.equals(turn.ownerUuid())
                                        && stableId.equals(turn.maidStableId()) && turn.source() == ArchiveSource.ONLINE_PHONE_TEXT
                                        && pending.text().equals(text), "fixture_phone_callback_binding_mismatch " + turn);
                        require(phoneRequests.putIfAbsent(text, phone) == null, "fixture_phone_request_replayed " + turn);
                        if (text.equals(cancelText)) {
                            cancelWithFixtureParameters(phone);
                            return;
                        }
                    }
                    provider.client().chat(callback);
                };
            }
        }

        private void cancelWithFixtureParameters(HuhuTalkChatCallback phone) {
            require(phase == Phase.CANCEL && secondGoal != null && secondGoal.status() == AgentGoal.Status.ACTIVE,
                    "fixture_cancel_has_no_active_second_order");
            var replay = JsonParser.parseString(AgentGoalService.cancel(phoneRequests.get(SECOND_TEXT), secondGoal.id()))
                    .getAsJsonObject();
            require(!replay.get("ok").getAsBoolean() && "phone_text_capability_required".equals(replay.get("reason").getAsString()),
                    "fixture_cancel_accepted_previous_phone_request " + replay);
            var staleId = JsonParser.parseString(AgentGoalService.cancel(phone, firstGoal.id())).getAsJsonObject();
            require(!staleId.get("ok").getAsBoolean() && "goal_id_mismatch".equals(staleId.get("reason").getAsString()),
                    "fixture_cancel_accepted_first_goal_id " + staleId);
            var cancelled = JsonParser.parseString(AgentGoalService.cancel(phone, secondGoal.id())).getAsJsonObject();
            require(cancelled.get("ok").getAsBoolean() && secondGoal.id().equals(cancelled.get("goal_id").getAsString()),
                    "fixture_cancel_failed " + cancelled);
            evidence.get("cancel-release").put("deterministicCancel", Map.of("source", "phone_callback_parsed_parameters",
                    "requestId", phone.getArchiveTurn().playerMessageId(), "staleRequestReceipt", replay,
                    "staleGoalReceipt", staleId, "cancelReceipt", cancelled));
            phone.onSuccess(new ResponseChat("收到，已经取消。", "收到，已经取消。"));
        }

        private List<ArchiveRecord> replyFor(String request) {
            var phone = phoneRequests.get(request);
            if (phone == null) return List.of();
            var turn = phone.getArchiveTurn();
            var records = ArchiveService.query(server, ownerId, stableId, 0, 40, null, null).records();
            var text = records.stream().filter(record -> record.role() == ArchiveRole.PLAYER
                    && turn.playerMessageId().equals(record.messageId())).toList();
            require(text.size() == 1, "phone_order_message_id_not_unique " + turn.playerMessageId());
            var original = text.getFirst();
            require(turn.turnId().equals(original.turnId()) && original.source() == ArchiveSource.ONLINE_PHONE_TEXT
                    && request.equals(original.text()), "phone_order_archive_mismatch " + turn);
            return records.stream().filter(record -> record.role() == ArchiveRole.MAID
                            && record.source() == ArchiveSource.ONLINE_PHONE_TEXT && original.turnId().equals(record.turnId())
                            && original.messageId().equals(record.relatedMessageId()) && !record.text().isBlank())
                    .findFirst().map(reply -> List.of(original, reply)).orElseGet(List::of);
        }

        private void sample(List<Map<String, Object>> trace, JsonObject trip, List<Lease> leases, Navigation nav,
                            Inventories inventory) {
            trace.add(Map.of("tick", level.getGameTime(), "maidFeet", Position.of(maid.position()), "trip", trip,
                    "navigation", nav, "materialTickets", leases, "inventories", inventory));
        }

        private void saveGoal(String name, AgentGoal goal) throws IOException {
            require(server.saveEverything(true, true, false), "fixture_save_failed");
            Path file = world(server).resolve("data/huhutalk_agent_goals.dat");
            var saved = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getCompound("data");
            var goals = saved.getList("goals", Tag.TAG_COMPOUND);
            var match = goals.stream().map(CompoundTag.class::cast)
                    .filter(tag -> goal.id().equals(tag.getString("id"))).toList();
            require(match.size() == 1, "saved_goal_not_unique " + goal.id());
            var disk = match.getFirst();
            require(goal.status().jsonName().equals(disk.getString("status")) && "unlimited".equals(disk.getString("perception_mode"))
                    && ownerId.toString().equals(disk.getString("owner")) && maid.getUUID().toString().equals(disk.getString("maid"))
                    && stableId.equals(disk.getString("stable_id")) && goal.requestText().equals(disk.getString("request")),
                    "saved_goal_binding_or_status_mismatch");
            var requirements = disk.getCompound("contract").getList("requirements", Tag.TAG_COMPOUND);
            require(requirements.size() == goal.contract().requirements().size(), "saved_goal_requirements_size_mismatch");
            for (int i = 0; i < requirements.size(); i++) {
                var requirement = goal.contract().requirements().get(i);
                var savedRequirement = requirements.getCompound(i);
                require(requirement.itemId().equals(savedRequirement.getString("item"))
                                && requirement.count() == savedRequirement.getInt("count"),
                        "saved_goal_requirements_mismatch");
            }
            var receipts = disk.getList("deliveries", Tag.TAG_COMPOUND);
            require(receipts.size() == goal.deliveries().size(), "saved_delivery_count_mismatch");
            for (int i = 0; i < receipts.size(); i++) {
                var diskReceipt = receipts.getCompound(i);
                var receipt = goal.deliveries().get(i);
                require(receipt.evidenceId().equals(diskReceipt.getString("evidence")) && goal.id().equals(diskReceipt.getString("goal"))
                        && ownerId.toString().equals(diskReceipt.getString("owner")) && maid.getUUID().toString().equals(diskReceipt.getString("maid"))
                        && receipt.itemId().equals(diskReceipt.getString("item")) && receipt.count() == diskReceipt.getInt("count")
                        && diskReceipt.getBoolean("removed"), "saved_delivery_receipt_mismatch");
            }
            Files.createDirectories(output());
            Files.copy(file, output().resolve(name));
        }

        private Inventories inventories(ServerPlayer owner) {
            var ownerCounts = new LinkedHashMap<String, Integer>();
            for (int i = 0; i < owner.getInventory().getContainerSize(); i++) add(ownerCounts, owner.getInventory().getItem(i));
            var maidCounts = new LinkedHashMap<String, Integer>();
            var inv = maid.getAvailableInv(false);
            for (int i = 0; i < inv.getSlots(); i++) add(maidCounts, inv.getStackInSlot(i));
            return new Inventories(ownerCounts, maidCounts);
        }

        private String blockId(BlockPos pos) {
            return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
        }

        private void queue(String text) {
            require(pending == null || pending.equals(sent), "previous_phone_input_not_sent");
            pending = new PhoneTurn(text, level.getGameTime());
        }

        private void sendPhoneInput() throws ReflectiveOperationException {
            PhoneTurn input = pending;
            if (input == null || input.equals(sent) || !PhoneOverlay.isHoldingPhone()) return;
            if (!PhoneOverlay.isVisible()) {
                PhoneOverlay.toggle();
                return;
            }
            if (chat == null) {
                chat = new ChatPage(stableId, MAID_NAME);
                PhoneOverlay.pushPage(chat);
                return;
            }
            if (PhoneOverlay.getCurrentPage() != chat || PhoneOverlay.getPhoneWidth() <= 0 || !phoneSettled()) return;
            int x = inputPosition("inputLeft") + 2;
            int y = inputPosition("inputTop") + PhoneOverlay.getStatusBarHeight() + 2;
            PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
            PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
            var mc = Minecraft.getInstance();
            require(mc.screen instanceof PhoneInputScreen && chat.getCurrentInputText().isEmpty(), "phone_text_input_not_focused");
            for (char character : input.text().toCharArray()) {
                require(mc.screen.charTyped(character, 0), "phone_rejected_input_character");
            }
            require(input.text().equals(chat.getCurrentInputText()), "phone_draft_differs_from_order");
            require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null
                    && chat.getCurrentInputText().isEmpty(), "phone_did_not_submit_order");
            sent = input;
        }

        private int inputPosition(String name) throws ReflectiveOperationException {
            Method method = ChatPage.class.getDeclaredMethod(name, int.class);
            method.setAccessible(true);
            return Integer.class.cast(method.invoke(chat, 0));
        }

        private boolean phoneSettled() throws IllegalAccessException {
            return "IDLE".equals(field(PhoneOverlay.class, "containerAnim").get(null).toString())
                    && field(PhoneOverlay.class, "transTween").get(null) == null
                    && !field(PhoneOverlay.class, "launchActive").getBoolean(null);
        }

        private void pass(String check, String... extra) throws IOException {
            String filename = check + ".json";
            var data = evidence.get(check);
            data.put("fixture", context);
            write(filename, data);
            var files = new ArrayList<String>();
            files.add(filename);
            files.addAll(List.of(extra));
            passed.put(check, List.copyOf(files));
        }
    }

    /** Read-only access to package-private production state and the server's actual ticket table. */
    private static final class AgentReadback {
        private final Field servers = field(AgentGoalService.class, "SERVERS");
        private final Field distanceManager = field(ServerChunkCache.class, "distanceManager");
        private final Field tickets = field(DistanceManager.class, "tickets");
        private final Field key = field(Ticket.class, "key");

        private Object entry(MinecraftServer server, UUID maid, String name) throws ReflectiveOperationException {
            var registry = Map.class.cast(servers.get(null));
            Object state;
            synchronized (registry) {
                state = registry.get(server);
            }
            if (state == null) return null;
            synchronized (state) {
                return Map.class.cast(field(state.getClass(), name).get(state)).get(maid);
            }
        }

        AgentGoal goal(MinecraftServer server, UUID maid) throws ReflectiveOperationException {
            return AgentGoal.class.cast(entry(server, maid, "goals"));
        }

        Object liveTrip(MinecraftServer server, UUID maid) throws ReflectiveOperationException {
            return entry(server, maid, "materialRuns");
        }

        MaterialPath materialPath(MinecraftServer server, UUID maid) throws ReflectiveOperationException {
            var trip = liveTrip(server, maid);
            if (trip == null) return null;
            var route = field(trip.getClass(), "route").get(trip);
            if (route == null) return null;
            return new MaterialPath(net.minecraft.world.level.pathfinder.Path.class.cast(field(route.getClass(), "path").get(route)),
                    field(route.getClass(), "writes").getLong(route));
        }

        JsonObject trip(MinecraftServer server, UUID maid) throws ReflectiveOperationException {
            var active = liveTrip(server, maid);
            if (active == null) return JsonObject.class.cast(entry(server, maid, "materialReceipts"));
            Method receipt = active.getClass().getDeclaredMethod("receipt");
            receipt.setAccessible(true);
            return JsonObject.class.cast(receipt.invoke(active));
        }

        List<Lease> leases(ServerLevel level) throws IllegalAccessException {
            var table = Map.class.cast(tickets.get(distanceManager.get(level.getChunkSource())));
            var result = new ArrayList<Lease>();
            for (var raw : table.entrySet()) {
                var entry = Map.Entry.class.cast(raw);
                var chunk = new ChunkPos(Long.class.cast(entry.getKey()));
                for (var value : Iterable.class.cast(entry.getValue())) {
                    if (value instanceof Ticket<?> ticket && MATERIAL_TICKETS.contains(ticket.getType().toString())) {
                        result.add(new Lease(chunk.x, chunk.z, ticket.getType().toString(),
                                String.class.cast(key.get(ticket)), ticket.getTicketLevel()));
                    }
                }
            }
            return result;
        }
    }

    private static Field field(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException failure) {
            throw new IllegalStateException("Missing fixture readback field " + type.getSimpleName() + "." + name, failure);
        }
    }

    private static Navigation navigation(EntityMaid maid, MaterialPath materialPath) {
        var navigation = maid.getNavigation();
        var path = navigation.getPath();
        var end = path == null ? null : path.getEndNode();
        var brainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
        var walk = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        var tracked = walk != null && walk.getTarget() instanceof EntityTracker tracker ? tracker.getEntity() : null;
        String walkOwner = walk == null ? "none" : tracked != null && tracked == maid.getOwner() ? "owner" : "other";
        Long writes = navigation instanceof NativePathObservationAccess access ? access.huhutalk$pathWriteCount() : null;
        boolean active = path != null && !navigation.isDone();
        String pathOwner = "none";
        if (active) {
            if (materialPath != null && path == materialPath.path() && writes != null && writes == materialPath.writes()) {
                pathOwner = "material";
            } else {
                pathOwner = path == brainPath ? "brain" : "other";
            }
        }
        return new Navigation(path != null, active, pathOwner,
                end == null ? null : Position.of(Vec3.atBottomCenterOf(end.asBlockPos())),
                path == null ? null : path.getTarget(), navigation.getTargetPos(), brainPath == null ? null : brainPath.getTarget(),
                walk == null ? null : walk.getTarget().currentBlockPosition(), walkOwner,
                tracked == null ? null : tracked.getUUID(), writes);
    }

    private static void add(Map<String, Integer> inventory, ItemStack stack) {
        if (!stack.isEmpty()) inventory.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
    }

    private static int count(Map<String, Integer> inventory, String item) {
        return inventory.getOrDefault(item, 0);
    }

    private static boolean gained(Map<String, Integer> before, Map<String, Integer> after, String item, int amount) {
        var expected = new LinkedHashMap<>(before);
        expected.merge(item, amount, Integer::sum);
        return expected.equals(after);
    }

    private static BlockPos blockPos(JsonObject coordinates) {
        return new BlockPos(coordinates.get("x").getAsInt(), coordinates.get("y").getAsInt(), coordinates.get("z").getAsInt());
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    private static void write(String name, Object value) throws IOException {
        Files.createDirectories(output());
        Files.writeString(output().resolve(name), JSON.toJson(value));
    }

    private static void finish(String failure) {
        if (done) return;
        try {
            var summary = new LinkedHashMap<String, Object>();
            var checks = new LinkedHashMap<String, Object>();
            if (failure != null) {
                summary.put("phase", run == null ? "initializing" : run.failurePhase);
                summary.put("error", failure);
                if (run != null) {
                    summary.put("sentPhoneInput", run.sent);
                    summary.put("fixture", run.context);
                    summary.put("checks", run.evidence);
                    summary.put("deliveryTrace", run.deliveryTrace);
                    summary.put("cancelTrace", run.cancelTrace);
                }
                write("failure.json", summary);
            }
            for (String check : CHECKS) {
                List<String> files = run == null ? null : run.passed.get(check);
                checks.put(check, files == null ? Map.of("status", "failed", "evidence", List.of("failure.json"))
                        : Map.of("status", "passed", "evidence", files));
            }
            write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "model", MODEL,
                    "completed", failure == null && run != null && run.passed.size() == CHECKS.size(), "checks", checks));
        } catch (IOException error) {
            HuhuTalk.LOGGER.error("Could not write night material fixture evidence", error);
        } finally {
            done = true;
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
