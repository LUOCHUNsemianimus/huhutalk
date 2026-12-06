package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.Message;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.load.WifiBlockRegistry;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.items.IItemHandler;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Agent Flash 隔离验收驱动（仅 -PvoiceBubbleSmoke 固定入口的 agent-flash profile）。
 *
 * <p>initial 阶段仍只向真实 TLM DeepSeek Flash 站点发出一次短文本探测；随后在同一个
 * 隔离集成服务器上创建一个持久化测试女仆（真实玩家所有者、稳定 ID、手机饰品），
 * 通过真实 {@link HuhuTalkChatCallback} 和 {@link AgentGoalService#begin} /
 * {@link AgentGoalService#observe} 采样目标 ID、UUID、冻结契约与观察快照。测试女仆
 * 不配置任何可调用模型站点，回调保持未完成状态直到停服，因此受控生命周期不新增模型
 * 请求，也不使用模拟模型。</p>
 *
 * <p>maid-unload 用真实强迫加载区块把同一女仆移到远处，再释放区块票据，等待实体从
 * 已加载实体表离开、目标仍留在服务端内存；重新加载同一区块后按同一 UUID 建新回调观察
 * 同一目标未换代、未终态。为区分“夹具/环境仍缓存区块”和“目标女仆或其票据留住区块”，
 * 同一阶段在目的区块附近选择一个无 WiFi 覆盖的空对照区块，执行完全相同的
 * setChunkForced(true) + getChunk + setChunkForced(false) 步骤，并在 300/600 tick
 * 边界只读记录两个区块的强载清单、缓存、女仆实际位置和玩家区块。只有确实观察到
 * 女仆实体与目的区块离开加载、且空对照也已离开缓存才记 passed，否则保留 blocked。
 * initial 在目标持久化后写 {@code restart-ready.json}；宿主用同一隔离存档启动新 JVM，
 * restart 阶段按存活实体 UUID 新建回调，通过 observe 触发既有 SavedData 恢复，只读取
 * 而不重新 begin，并把同一目标与契约对照写入 {@code restart-result.json}。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class AgentFlashAcceptanceDriver {
    private static final String PROP_PROFILE = "huhutalk.acceptanceProfile";
    private static final String PROP_OUTPUT = "huhutalk.acceptanceOutput";
    private static final String PROP_PHASE = "huhutalk.acceptancePhase";
    private static final String PROFILE = "agent-flash";
    private static final String PHASE_INITIAL = "initial";
    private static final String PHASE_RESTART = "restart";
    private static final boolean RESTART = PHASE_RESTART.equals(
            System.getProperty(PROP_PHASE, PHASE_INITIAL));
    private static final String SITE_ID = "deepseek";
    private static final String MODEL = "deepseek-v4-flash";
    private static final AgentVideoProgressAcceptance VIDEO_PROGRESS = new AgentVideoProgressAcceptance(SITE_ID, MODEL);
    private static final AgentVideoProgressAcceptance PRIVATE_REPORTS = new AgentVideoProgressAcceptance(
            SITE_ID, MODEL, AgentVideoProgressAcceptance.PrivateScene.LIVE);
    private static final AgentVideoProgressAcceptance PRIVATE_SELFIE = new AgentVideoProgressAcceptance(
            SITE_ID, MODEL, AgentVideoProgressAcceptance.PrivateScene.SELFIE);
    private static final AgentVideoProgressAcceptance PRIVATE_SELFIE_TIMEOUT = new AgentVideoProgressAcceptance(
            SITE_ID, MODEL, AgentVideoProgressAcceptance.PrivateScene.UNAVAILABLE);
    private static volatile boolean privateRestartChecked;
    private static final String REQUEST_TEXT = "Reply with OK.";
    /** 可被冻结为 verified 契约的受控原话；不包含任何模型指令。 */
    private static final String GOAL_REQUEST = "帮我收集1个铁矿石";
    /** 库存净增场景的独立目标：起始库存不计，净增两个才完成。 */
    private static final String INVENTORY_GOAL_REQUEST = "帮我收集2个铁矿石";
    private static final String MAID_NAME = "验收目标女仆";
    private static final String INVENTORY_MAID_NAME = "验收库存女仆";
    private static final String INVENTORY_ITEM_ID = "minecraft:iron_ore";
    /** 显式关闭测试女仆的站点解析，避免受控生命周期派生后台模型请求。 */
    private static final String DISABLED_SITE = "huhutalk-acceptance-disabled";
    private static final String PROVIDER_CHECK = "provider-model";
    private static final String MAID_UNLOAD_CHECK = "maid-unload";
    private static final String GOAL_RELOAD_CHECK = "goal-reload";
    private static final String INVENTORY_CHECK = "inventory-net-gain";
    private static final String DELIVERY_CHECK = "verified-delivery";
    private static final List<String> BLOCKED_CHECKS = List.of();
    /** 目标女仆领取距离口径，与 AgentGoalService 使用的 8 格一致。 */
    private static final double CLAIM_DISTANCE_SQ = 8.0D * 8.0D;
    /** 固定服务器命令入口；只通过已注册的 Brigadier 树执行，不直接写收据。 */
    private static final String CLAIM_COMMAND = "huhutalk claim_goal_items ";
    /** 预期：起始 1 保留，净增 2 被领取；重复命令不再改变。 */
    private static final int DELIVERY_EXPECTED_TOTAL = 2;
    private static final long TIMEOUT_NANOS = 240_000_000_000L;
    /** 与 TicketManager 的 WiFi 覆盖半径一致：青春版仅在 3×3 区块覆盖内才持有票据。 */
    private static final int WIFI_COVER_RADIUS = 1;
    /** 目的区块释放后先观察到既有 300 tick 边界，仍滞留则延长到 600 tick。 */
    private static final int UNLOAD_WAIT_TICKS = 600;
    private static final int UNLOAD_FIRST_BOUNDARY_TICKS = 300;
    /** 真实卸载后只为原目的区块保留一次有界重载票。 */
    private static final int RELOAD_WAIT_TICKS = 240;
    /** 移位回原位后等待实体重新加载并确认实际位置的有界窗口。 */
    private static final int RESTORE_WAIT_TICKS = 60;
    private static final double RESTORE_NEAR_PLAYER_SQ = 16.0D * 16.0D;
    /** 对照区块与目的区块保持同一玩家距离带；候选按区块坐标偏移。 */
    private static final int[][] CONTROL_CHUNK_OFFSETS = {
            {4, 0}, {-4, 0}, {0, 4}, {0, -4}, {8, 0}, {-8, 0}
    };
    private static final String PROVIDER_EVIDENCE = "provider-model.json";
    private static final String BLOCKED_EVIDENCE = "blocked-checks.json";
    private static final String INVENTORY_EVIDENCE = "inventory-net-gain.json";
    private static final String DELIVERY_EVIDENCE = "verified-delivery.json";
    private static final String DELIVERY_RESTART_EVIDENCE = "verified-delivery-restart.json";
    /** 每个库存阶段留出若干正常 tick，让服务端自己的核验队列读到当前真实库存。 */
    private static final int INVENTORY_STAGE_WAIT_TICKS = 40;
    private static final int INVENTORY_VERIFY_TIMEOUT_TICKS = 200;
    private static final String RUN_EVIDENCE = "agent-flash-run.json";
    private static final String RESTART_RUN_EVIDENCE = "agent-flash-restart-run.json";
    private static final String INITIAL_GOAL_EVIDENCE = "initial-goal.json";
    private static final String INITIAL_OBSERVE_EVIDENCE = "initial-observe.json";
    private static final String UNLOAD_EVIDENCE = "maid-unload.json";
    private static final String RESTART_READY = "restart-ready.json";
    private static final String RESTART_OBSERVE = "restart-observe.json";
    private static final String RESTART_RESULT = "restart-result.json";
    private static final String INITIAL_RESULT = "initial-result.json";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final AtomicBoolean SERVER_SUBMITTED = new AtomicBoolean(false);
    private static final AtomicInteger REQUEST_COUNT = new AtomicInteger(0);
    private static final AtomicReference<Map<String, Object>> RESULT = new AtomicReference<>();
    private static final AtomicReference<Map<String, Object>> LIFECYCLE = new AtomicReference<>();

    private static volatile long startedNanos = -1L;
    private static volatile boolean finished;
    private static volatile boolean lifecycleDone;
    private static boolean serverStarted;
    private static int stageTicks;

    // 受控生命周期只在服务端主线程读写。
    private static EntityMaid testMaid;
    private static ServerLevel testLevel;
    private static HuhuTalkChatCallback testCallback;
    private static UUID maidUuid;
    private static String stableId = "";
    private static String ownerUuid = "";
    private static String goalId = "";
    private static JsonObject goalContract;
    private static JsonObject initialObserve;
    private static JsonObject observeWhileUnloaded;
    private static JsonObject goalAfterRestore;
    private static BlockPos originalPos;
    private static String dimension = "";
    private static int destinationX;
    private static int destinationZ;
    private static int destinationChunkX;
    private static int destinationChunkZ;
    private static String phoneTier = "";
    private static boolean destinationWifiCovered;
    private static boolean forcedChunk;
    private static boolean destinationForcedReleased;
    private static boolean destinationForcedAfterRelease;
    /** 仅在真实卸载被观察后添加；失败与正常路径都只释放这一张票。 */
    private static boolean reloadTicketAddedAfterUnload;
    private static boolean reloadTicketAddResult;
    private static boolean reloadTicketHeld;
    private static boolean reloadTicketReleaseResult;
    private static boolean reloadTicketForcedAfterRelease;
    private static int reloadTicketAddedAtTick = -1;
    private static int reloadTicketReleasedAtTick = -1;
    private static double reloadTicketRestoreDistanceSq = -1.0D;
    private static List<Map<String, Object>> reloadTicketForcedChunksAtAdd = new ArrayList<>();
    private static List<Map<String, Object>> reloadTicketForcedChunksAtRelease = new ArrayList<>();
    private static boolean controlSelected;
    private static int controlChunkX;
    private static int controlChunkZ;
    private static boolean controlForced;
    private static boolean controlForcedReleased;
    private static boolean controlForcedAfterRelease;
    private static boolean controlChunkEmpty;
    private static int controlEntityCount = -1;
    private static boolean controlChunkUnloadedObserved;
    private static int playerChunkX;
    private static int playerChunkZ;
    private static int serverViewDistance = -1;
    private static int serverSimulationDistance = -1;
    private static final List<Map<String, Object>> CONTROL_CANDIDATES = new ArrayList<>();
    private static final List<Map<String, Object>> UNLOAD_SAMPLES = new ArrayList<>();
    private static boolean unloadObserved;
    private static boolean chunkUnloadedObserved;
    private static boolean entityPresentBefore;
    /** 卸载夹具在移动前临时停 AI/坐姿，重载或失败清理时按原值恢复。 */
    private static boolean maidFollowStateCaptured;
    private static boolean maidFollowSuppressed;
    private static boolean maidFollowRestored;
    private static boolean maidInitialNoAi;
    private static boolean maidInitialSittingPose;
    private static int entityIdBefore = -1;
    private static int entityIdAfter = -1;
    private static int unloadWaitTicks;
    private static String unloadStatus = "blocked";
    private static String unloadReason = "";
    private static String initialFailure = "";
    private static String restartFailure = "";
    private static UUID restartMaidUuid;
    private static String restartStableId = "";
    private static String restartOwnerUuid = "";
    private static String restartGoalId = "";
    private static JsonObject restartContract;
    private static BlockPos restartPos;
    private static ServerLevel restartLevel;

    // 库存净增场景：独立女仆与真实背包处理器，只在服务端主线程读写。
    private static EntityMaid inventoryMaid;
    private static HuhuTalkChatCallback inventoryCallback;
    private static UUID inventoryMaidUuid;
    private static String inventoryStableId = "";
    private static String inventoryGoalId = "";
    private static String inventoryStatus = "blocked";
    private static String inventoryReason = "not_run";
    private static int inventoryOriginalCount = -1;
    private static ItemStack inventoryRemovedStack = ItemStack.EMPTY;
    private static int inventoryVerifyTicks;
    private static final Map<String, Object> INVENTORY_STAGES = new LinkedHashMap<>();

    // 真实命令领取场景：只经由已注册的 Brigadier 树与真实背包/收据观察。
    private static String deliveryStatus = "blocked";
    private static String deliveryReason = "not_run";
    private static int deliveryPlayerStartCount = -1;
    private static int deliveryMaidBeforeClaim = -1;
    private static int deliveryMaidAfterClaim = -1;
    private static int deliveryPlayerAfterClaim = -1;
    private static int deliveryReceiptTotal = -1;
    private static int deliveryReceiptEntries = -1;
    private static int deliveryCommandResult = -1;
    private static int deliveryOldGoalResult = -1;
    private static int deliveryFullResult = -1;
    private static int deliveryRepeatResult = -1;
    private static int deliveryRepeatMaidCount = -1;
    private static int deliveryRepeatPlayerCount = -1;
    private static int deliveryRepeatReceiptTotal = -1;
    private static boolean deliveryProximityRepositioned;
    private static String deliveryOtherPlayerStatus = "blocked";
    private static final Map<String, Object> DELIVERY_STAGES = new LinkedHashMap<>();

    // restart 阶段按同一存档中的目标、所有者、女仆 ID 回读持久收据与终态。
    private static UUID restartInventoryMaidUuid;
    private static String restartInventoryStableId = "";
    private static String restartInventoryGoalId = "";
    private static BlockPos restartInventoryPos;
    private static int restartInventoryStartingCount = -1;
    private static int restartInventoryExpectedDelivery = -1;
    private static int restartInventoryPlayerStartCount = -1;
    private static String restartInitialDeliveryStatus = "";
    private static String restartDeliveryStatus = "blocked";
    private static String restartDeliveryReason = "not_run";
    private static JsonObject restartDeliverySnapshot;
    private static int restartDeliveryReceiptTotal = -1;
    private static int restartDeliveryReceiptEntries = -1;
    private static int restartMaidCount = -1;
    private static int restartPlayerCount = -1;

    // 阶段编号：initial 与 restart 各自独立。
    private static final int INIT_SETUP = 1;
    private static final int INIT_INVENTORY_SETUP = 2;
    private static final int INIT_INVENTORY_REMOVE = 3;
    private static final int INIT_INVENTORY_RESTORE = 4;
    private static final int INIT_INVENTORY_GAIN = 5;
    private static final int INIT_INVENTORY_VERIFY = 6;
    private static final int INIT_PREPARE_UNLOAD = 7;
    private static final int INIT_MOVE = 8;
    private static final int INIT_UNLOAD = 9;
    private static final int INIT_RELOAD = 10;
    private static final int INIT_RESTORE = 11;
    private static final int INIT_FINALIZE = 12;
    private static final int INIT_DELIVERY_OLD_GOAL = 13;
    private static final int INIT_DELIVERY_FULL_INVENTORY = 14;
    private static final int INIT_DELIVERY_CLAIM = 15;
    private static final int INIT_DELIVERY_REPEAT = 16;
    private static final int RESTART_LOAD = 20;
    private static final int RESTART_AWAIT_ENTITY = 21;

    private static int stage = RESTART ? RESTART_LOAD : INIT_SETUP;

    private AgentFlashAcceptanceDriver() {
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!enabled()) {
            return;
        }
        MinecraftServer server = event.getServer();
        if (server == null) {
            return;
        }
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) {
            return;
        }
        ServerPlayer owner = players.get(0);
        if (RESTART) {
            if (!serverStarted) {
                serverStarted = true;
            }
            restartTick(server, owner);
            if (lifecycleDone && !privateRestartChecked) {
                try {
                    AgentVideoProgressAcceptance.verifyRestart(server, owner, outputDirectory());
                } catch (java.io.IOException | RuntimeException failure) {
                    safeWriteJson(outputDirectory().resolve("agent-private-task-restart.json"),
                            Map.of("same", false, "failure", failure.toString()));
                } finally {
                    privateRestartChecked = true;
                }
            }
            return;
        }
        if (!serverStarted) {
            serverStarted = true;
            try {
                submitOnce(owner);
            } catch (Throwable throwable) {
                publish(failure("dispatch_exception", -1));
            }
        }
        initialTick(server, owner);
        if (lifecycleDone) {
            if (!VIDEO_PROGRESS.done()) VIDEO_PROGRESS.tickServer(server, owner);
            else if (!PRIVATE_REPORTS.done()) PRIVATE_REPORTS.tickServer(server, owner);
            else if (!PRIVATE_SELFIE.done()) PRIVATE_SELFIE.tickServer(server, owner);
            else PRIVATE_SELFIE_TIMEOUT.tickServer(server, owner);
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled() || finished) {
            return;
        }
        if (startedNanos < 0L) {
            startedNanos = System.nanoTime();
        }
        boolean timedOut = System.nanoTime() - startedNanos >= TIMEOUT_NANOS;
        if (RESTART) {
            if ((!lifecycleDone || !privateRestartChecked) && !timedOut) {
                return;
            }
            finished = true;
            Minecraft mc = Minecraft.getInstance();
            try {
                writeRestartReceipt(lifecycleDone ? LIFECYCLE.get() : null);
            } catch (Throwable throwable) {
                writeFailureReceipt(throwable);
            } finally {
                mc.stop();
            }
            return;
        }

        VIDEO_PROGRESS.tickClient();
        if (VIDEO_PROGRESS.done()) PRIVATE_REPORTS.tickClient();
        if (PRIVATE_REPORTS.done()) PRIVATE_SELFIE.tickClient();
        if (PRIVATE_SELFIE.done()) PRIVATE_SELFIE_TIMEOUT.tickClient();
        Map<String, Object> result = RESULT.get();
        if (result == null) {
            if (!timedOut) {
                return;
            }
            result = failure("timeout", -1);
            if (!RESULT.compareAndSet(null, result)) {
                result = RESULT.get();
            }
        }
        Map<String, Object> lifecycle = LIFECYCLE.get();
        if ((!lifecycleDone || !PRIVATE_SELFIE_TIMEOUT.done()) && !timedOut) {
            return;
        }
        finished = true;
        Minecraft mc = Minecraft.getInstance();
        try {
            writeInitialReceipt(result, lifecycle);
        } catch (Throwable throwable) {
            writeFailureReceipt(throwable);
        } finally {
            mc.stop();
        }
    }

    private static void initialTick(MinecraftServer server, ServerPlayer owner) {
        if (lifecycleDone) {
            return;
        }
        stageTicks++;
        try {
            switch (stage) {
                case INIT_SETUP -> {
                    if (beginInitial(owner)) {
                        stage = INIT_INVENTORY_SETUP;
                    } else {
                        unloadStatus = "blocked";
                        unloadReason = initialFailure.isBlank() ? "goal_begin_failed" : initialFailure;
                        stage = INIT_FINALIZE;
                    }
                    stageTicks = 0;
                }
                case INIT_INVENTORY_SETUP -> tickInventorySetup(owner);
                case INIT_INVENTORY_REMOVE -> tickInventoryRemove();
                case INIT_INVENTORY_RESTORE -> tickInventoryRestore();
                case INIT_INVENTORY_GAIN -> tickInventoryGain();
                case INIT_INVENTORY_VERIFY -> tickInventoryVerify();
                case INIT_DELIVERY_OLD_GOAL -> tickDeliveryOldGoal(owner);
                case INIT_DELIVERY_FULL_INVENTORY -> tickDeliveryFullInventory(owner);
                case INIT_DELIVERY_CLAIM -> tickDeliveryClaim(owner);
                case INIT_DELIVERY_REPEAT -> tickDeliveryRepeat(owner);
                case INIT_PREPARE_UNLOAD -> {
                    prepareUnload(owner);
                    stage = INIT_MOVE;
                    stageTicks = 0;
                }
                case INIT_MOVE -> {
                    if (testMaid == null) {
                        initialFailure = "maid_missing_before_unload";
                        stage = INIT_FINALIZE;
                        break;
                    }
                    boolean atDestination = (testMaid.blockPosition().getX() >> 4) == destinationChunkX
                            && (testMaid.blockPosition().getZ() >> 4) == destinationChunkZ;
                    if (atDestination || stageTicks >= 30) {
                        ServerLevel level = (ServerLevel) testMaid.level();
                        if (forcedChunk) {
                            destinationForcedReleased = level.setChunkForced(
                                    destinationChunkX, destinationChunkZ, false);
                            destinationForcedAfterRelease = isForced(level,
                                    destinationChunkX, destinationChunkZ);
                            forcedChunk = false;
                        }
                        // 对照区块使用与目的区块完全相同的强制加载/释放入口和时机。
                        if (controlForced) {
                            controlForcedReleased = level.setChunkForced(
                                    controlChunkX, controlChunkZ, false);
                            controlForcedAfterRelease = isForced(level,
                                    controlChunkX, controlChunkZ);
                            controlForced = false;
                        }
                        if (!atDestination) {
                            unloadReason = "entity_did_not_reach_unloaded_chunk";
                        }
                        stage = INIT_UNLOAD;
                        stageTicks = 0;
                    }
                }
                case INIT_UNLOAD -> tickUnloadWait();
                case INIT_RELOAD -> tickReloadWait(owner);
                case INIT_RESTORE -> tickRestore(owner);
                case INIT_FINALIZE -> finishInitial();
                default -> finishInitial();
            }
        } catch (Throwable throwable) {
            initialFailure = throwable.getClass().getSimpleName();
            unloadStatus = "blocked";
            if (unloadReason.isBlank()) {
                unloadReason = "driver_exception";
            }
            stage = INIT_FINALIZE;
            try {
                finishInitial();
            } catch (Throwable ignored) {
                publishLifecycle(failureLifecycle("driver_exception"));
            }
        }
    }

    private static void restartTick(MinecraftServer server, ServerPlayer owner) {
        if (lifecycleDone) {
            return;
        }
        stageTicks++;
        try {
            switch (stage) {
                case RESTART_LOAD -> {
                    loadRestartHandoff(server, owner);
                    stage = RESTART_AWAIT_ENTITY;
                    stageTicks = 0;
                }
                case RESTART_AWAIT_ENTITY -> tickRestartEntity(owner);
                default -> finishRestartFailure("unexpected_restart_stage");
            }
        } catch (Throwable throwable) {
            finishRestartFailure(throwable.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------
    // 单次真实 provider 探测（沿用已实测路径）
    // ------------------------------------------------------------------

    private static void submitOnce(ServerPlayer owner) {
        EntityMaid maid = new EntityMaid(owner.serverLevel());
        MaidAIChatManager manager = maid.getAiChatManager();
        manager.llmSite = SITE_ID;
        manager.llmModel = MODEL;
        LLMSite site = manager.getLLMSite();
        if (site == null || !site.enabled()) {
            publish(failure("site_unavailable", -1));
            return;
        }

        List<LLMMessage> messages = List.of(LLMMessage.userChat(maid, REQUEST_TEXT));
        ProbeCallback callback = new ProbeCallback(manager, messages);
        REQUEST_COUNT.incrementAndGet();
        try {
            site.client().chat(callback);
        } catch (RuntimeException exception) {
            callback.publishFailure("dispatch_failed", -1);
        }
    }

    private static void publish(Map<String, Object> result) {
        RESULT.compareAndSet(null, result);
    }

    private static Map<String, Object> failure(String status, int errorCode) {
        Map<String, Object> result = baseResult(status, false);
        result.put("errorCode", errorCode);
        return result;
    }

    private static Map<String, Object> baseResult(String status, boolean success) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("profile", PROFILE);
        result.put("success", success);
        result.put("status", status);
        result.put("site", SITE_ID);
        result.put("model", MODEL);
        result.put("toolsEnabled", false);
        result.put("requestCount", REQUEST_COUNT.get());
        return result;
    }

    /** 只记录返回状态/类别和状态码；不落地回复文本、请求内容或凭据。 */
    private static final class ProbeCallback extends LLMCallback {
        private final AtomicBoolean done = new AtomicBoolean(false);

        private ProbeCallback(MaidAIChatManager manager, List<LLMMessage> messages) {
            super(manager, messages, true);
            // 与 AgentBackgroundPlanner.PlanCallback 相同：不注入任何工具。
            this.needAddTools = false;
        }

        @Override
        public boolean shouldCacheTokenUsage() {
            return false;
        }

        @Override
        public void onSuccess(ResponseChat responseChat) {
            if (!done.compareAndSet(false, true)) {
                return;
            }
            String text = responseChat == null ? null : responseChat.getChatText();
            if (text == null || text.isBlank()) {
                publish(failure("empty_response", -1));
                return;
            }
            Map<String, Object> result = baseResult("success", true);
            result.put("errorCode", 0);
            publish(result);
        }

        @Override
        public void onFailure(HttpRequest request, Throwable throwable, int errorCode) {
            publishFailure("model_failure", errorCode);
        }

        @Override
        public void onFunctionCall(Message choice, LLMClient client) {
            publishFailure("unexpected_function_call", -1);
        }

        private void publishFailure(String status, int errorCode) {
            if (!done.compareAndSet(false, true)) {
                return;
            }
            publish(failure(status, errorCode));
        }
    }

    // ------------------------------------------------------------------
    // initial：真实女仆、begin/observe、真实实体卸载与恢复
    // ------------------------------------------------------------------

    private static boolean beginInitial(ServerPlayer owner) {
        try {
            ServerLevel level = owner.serverLevel();
            EntityMaid maid = new EntityMaid(level);
            maid.setPos(owner.getX() + 2.0D, owner.getY(), owner.getZ() + 1.0D);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal(MAID_NAME));
            maid.setCustomNameVisible(false);
            if (!level.addFreshEntity(maid)) {
                initialFailure = "maid_spawn_rejected";
                return false;
            }
            // 隔离生命周期女仆使用青春版（WATCH）：TicketManager 仅在 WiFi 覆盖内加票，
            // 因此释放测试用强载票后可以观察真实实体卸载；真实 Flash 单探测路径不变。
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            phoneTier = String.valueOf(PhoneHelper.getPhoneTier(maid));
            // 不配置真实模型站点：后台续跑即使被调度也只能得到 ai_unavailable，不会发请求。
            MaidAIChatManager manager = maid.getAiChatManager();
            manager.llmSite = DISABLED_SITE;
            manager.llmModel = "";
            stableId = MaidStableIdHelper.getOrCreateStableId(maid);
            if (stableId == null || stableId.isBlank()) {
                initialFailure = "stable_id_missing";
                return false;
            }
            testMaid = maid;
            testLevel = level;
            maidUuid = maid.getUUID();
            ownerUuid = owner.getUUID().toString();
            originalPos = maid.blockPosition().immutable();
            dimension = level.dimension().location().toString();
            testCallback = newCallback(maid, owner);

            String begin = AgentGoalService.begin(testCallback);
            JsonObject beginJson = parseObject(begin);
            Map<String, Object> goalEvidence = new LinkedHashMap<>();
            goalEvidence.put("profile", PROFILE);
            goalEvidence.put("phase", PHASE_INITIAL);
            goalEvidence.put("maid", maidIdentity(maid, owner));
            goalEvidence.put("begin", beginJson);
            if (beginJson == null || !bool(beginJson, "ok")) {
                initialFailure = beginJson == null
                        ? "begin_response_unparseable" : string(beginJson, "reason", "begin_failed");
                goalEvidence.put("status", "failed");
                goalEvidence.put("reason", initialFailure);
                safeWriteJson(outputDirectory().resolve(INITIAL_GOAL_EVIDENCE), goalEvidence);
                return false;
            }

            String observe = AgentGoalService.observe(testCallback);
            JsonObject observeJson = parseObject(observe);
            initialObserve = observeJson;
            if (observeJson == null || !bool(observeJson, "ok")) {
                initialFailure = "initial_observe_failed";
                goalEvidence.put("status", "failed");
                goalEvidence.put("reason", initialFailure);
                goalEvidence.put("observe", observeJson);
                safeWriteJson(outputDirectory().resolve(INITIAL_GOAL_EVIDENCE), goalEvidence);
                return false;
            }
            JsonObject goal = object(observeJson, "goal");
            if (goal == null) {
                initialFailure = "initial_goal_missing";
                return false;
            }
            goalId = string(goal, "id", "");
            JsonObject contract = object(goal, "contract");
            goalContract = contract == null ? null : contract.deepCopy();
            if (goalId.isBlank() || goalContract == null) {
                initialFailure = "initial_goal_contract_missing";
                return false;
            }
            goalEvidence.put("status", "observed");
            goalEvidence.put("goalId", goalId);
            goalEvidence.put("contract", goalContract);
            goalEvidence.put("observe", observeJson);
            safeWriteJson(outputDirectory().resolve(INITIAL_GOAL_EVIDENCE), goalEvidence);

            Map<String, Object> observeEvidence = new LinkedHashMap<>();
            observeEvidence.put("profile", PROFILE);
            observeEvidence.put("phase", PHASE_INITIAL);
            observeEvidence.put("maidUuid", maidUuid.toString());
            observeEvidence.put("stableId", stableId);
            observeEvidence.put("goalId", goalId);
            observeEvidence.put("contract", goalContract);
            observeEvidence.put("snapshot", observeJson);
            safeWriteJson(outputDirectory().resolve(INITIAL_OBSERVE_EVIDENCE), observeEvidence);
            return true;
        } catch (Throwable throwable) {
            initialFailure = throwable.getClass().getSimpleName();
            return false;
        }
    }

    private static HuhuTalkChatCallback newCallback(EntityMaid maid, ServerPlayer owner) {
        return newCallback(maid, owner, stableId, GOAL_REQUEST);
    }

    private static HuhuTalkChatCallback newCallback(EntityMaid maid, ServerPlayer owner,
                                                    String maidStableId, String request) {
        HuhuTalkChatCallback callback = new HuhuTalkChatCallback(maid.getAiChatManager(),
                List.of(LLMMessage.userChat(maid, request)), owner, maidStableId);
        callback.enableAgentGoal(request);
        return callback;
    }

    // ------------------------------------------------------------------
    // 库存净增：独立女仆、真实背包处理器与正常服务端 tick 核验
    // ------------------------------------------------------------------

    /**
     * 在同一个隔离服务端再建一个独立女仆：先用真实背包处理器放入起始物品，再由
     * {@link AgentGoalService#begin} 冻结目标与起始库存。此后只通过该处理器取出/放回
     * 真实物品栈，让服务端自己的生命周期 tick 判断净增和终态；不写服务内部表、
     * 不直接改读数，也不注入任何交付记录。
     */
    private static void tickInventorySetup(ServerPlayer owner) {
        try {
            ServerLevel level = owner.serverLevel();
            EntityMaid maid = new EntityMaid(level);
            maid.setPos(owner.getX() - 2.0D, owner.getY(), owner.getZ() + 1.0D);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setInvulnerable(true);
            maid.setCustomName(Component.literal(INVENTORY_MAID_NAME));
            maid.setCustomNameVisible(false);
            if (!level.addFreshEntity(maid)) {
                abortInventory("inventory_maid_spawn_rejected", "blocked");
                return;
            }
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            // 与主目标女仆相同：关闭站点解析，受控生命周期不会发出额外模型请求。
            MaidAIChatManager manager = maid.getAiChatManager();
            manager.llmSite = DISABLED_SITE;
            manager.llmModel = "";
            String stable = MaidStableIdHelper.getOrCreateStableId(maid);
            if (stable == null || stable.isBlank()) {
                abortInventory("inventory_stable_id_missing", "blocked");
                return;
            }
            IItemHandler handler = maidInventory(maid);
            if (handler == null) {
                abortInventory("inventory_backpack_unavailable", "blocked");
                return;
            }
            // 冻结前已持有目标物品；它只作为 baseline，不计入后续净增。
            ItemStack remainder = insertItem(handler, new ItemStack(Items.IRON_ORE, 1));
            if (!remainder.isEmpty()) {
                abortInventory("starting_item_insert_rejected", "failed");
                return;
            }
            inventoryMaid = maid;
            inventoryMaidUuid = maid.getUUID();
            inventoryStableId = stable;
            inventoryCallback = newCallback(maid, owner, stable, INVENTORY_GOAL_REQUEST);
            String begin = AgentGoalService.begin(inventoryCallback);
            JsonObject beginJson = parseObject(begin);
            if (beginJson == null || !bool(beginJson, "ok")) {
                abortInventory(beginJson == null ? "inventory_begin_unparseable"
                        : string(beginJson, "reason", "inventory_begin_failed"), "blocked");
                return;
            }
            inventoryGoalId = string(beginJson, "goal_id", "");
            inventoryOriginalCount = inventoryStock(maid, Items.IRON_ORE);
            if (inventoryGoalId.isBlank() || inventoryOriginalCount <= 0) {
                abortInventory("inventory_baseline_missing", "blocked");
                return;
            }
            JsonObject start = recordInventoryStage("start", maid);
            if (!inventoryContractVerified(start)) {
                abortInventory("inventory_contract_unverified", "blocked");
                return;
            }
            inventoryStatus = "running";
            inventoryReason = "";
            writeInventoryEvidence();
            stage = INIT_INVENTORY_REMOVE;
            stageTicks = 0;
        } catch (Throwable throwable) {
            abortInventory("driver_exception", "blocked");
        }
    }

    private static void tickInventoryRemove() {
        if (stageTicks == 1) {
            try {
                IItemHandler handler = maidInventory(inventoryMaid);
                if (handler == null) {
                    abortInventory("inventory_backpack_unavailable", "blocked");
                    return;
                }
                ItemStack removed = extractItem(handler, Items.IRON_ORE, 1);
                if (removed.isEmpty()) {
                    abortInventory("inventory_remove_failed", "failed");
                    return;
                }
                inventoryRemovedStack = removed.copy();
                int stock = inventoryStock(inventoryMaid, Items.IRON_ORE);
                if (stock != inventoryOriginalCount - 1) {
                    abortInventory("count_after_remove_mismatch", "failed");
                    return;
                }
                // 留出正常 tick，让核验队列真实读到“移除后”的库存仍为净零。
                recordInventoryStage("removed", inventoryMaid);
            } catch (Throwable throwable) {
                abortInventory("driver_exception", "blocked");
                return;
            }
        }
        if (stageTicks >= INVENTORY_STAGE_WAIT_TICKS) {
            stage = INIT_INVENTORY_RESTORE;
            stageTicks = 0;
        }
    }

    private static void tickInventoryRestore() {
        if (stageTicks == 1) {
            try {
                if (inventoryRemovedStack.isEmpty()) {
                    abortInventory("removed_stack_missing", "failed");
                    return;
                }
                IItemHandler handler = maidInventory(inventoryMaid);
                if (handler == null) {
                    abortInventory("inventory_backpack_unavailable", "blocked");
                    return;
                }
                // 放回原物品栈，恢复到冻结前数量；净增仍应为零。
                ItemStack remainder = insertItem(handler, inventoryRemovedStack.copy());
                if (!remainder.isEmpty()) {
                    abortInventory("inventory_restore_rejected", "failed");
                    return;
                }
                int stock = inventoryStock(inventoryMaid, Items.IRON_ORE);
                if (stock != inventoryOriginalCount) {
                    abortInventory("count_after_restore_mismatch", "failed");
                    return;
                }
                recordInventoryStage("restored", inventoryMaid);
            } catch (Throwable throwable) {
                abortInventory("driver_exception", "blocked");
                return;
            }
        }
        if (stageTicks >= INVENTORY_STAGE_WAIT_TICKS) {
            stage = INIT_INVENTORY_GAIN;
            stageTicks = 0;
        }
    }

    private static void tickInventoryGain() {
        if (stageTicks != 1) {
            return;
        }
        try {
            IItemHandler handler = maidInventory(inventoryMaid);
            if (handler == null) {
                abortInventory("inventory_backpack_unavailable", "blocked");
                return;
            }
            // 真实物品栈流转：净增两个新物品，而不是改对账读数。
            ItemStack remainder = insertItem(handler, new ItemStack(Items.IRON_ORE, 2));
            if (!remainder.isEmpty()) {
                abortInventory("inventory_net_gain_insert_rejected", "failed");
                return;
            }
            int stock = inventoryStock(inventoryMaid, Items.IRON_ORE);
            if (stock != inventoryOriginalCount + 2) {
                abortInventory("count_after_net_gain_mismatch", "failed");
                return;
            }
            recordInventoryStage("net-gain", inventoryMaid);
            stage = INIT_INVENTORY_VERIFY;
            stageTicks = 0;
        } catch (Throwable throwable) {
            abortInventory("driver_exception", "blocked");
        }
    }

    private static void tickInventoryVerify() {
        try {
            // 服务端核验队列每 10 tick 最多看一个目标；这里同样按间隔只读观察。
            if (stageTicks % 5 == 0) {
                JsonObject observe = parseObject(AgentGoalService.observe(inventoryCallback));
                JsonObject goal = object(observe, "goal");
                if ("completed".equals(string(goal, "status", ""))) {
                    JsonObject progress = object(goal, "progress");
                    JsonObject item = firstProgressItem(progress);
                    int start = integer(item, "start_count", -1);
                    int current = integer(item, "current_count", -1);
                    int required = integer(item, "required", -1);
                    int confirmed = integer(item, "confirmed", -1);
                    boolean complete = bool(progress, "complete");
                    inventoryVerifyTicks = stageTicks;
                    recordInventoryStage("terminal", inventoryMaid);
                    if (complete && start == inventoryOriginalCount
                            && current >= inventoryOriginalCount + 2
                            && required == 2 && confirmed >= required) {
                        inventoryStatus = "passed";
                        inventoryReason = "";
                    } else {
                        inventoryStatus = "failed";
                        inventoryReason = "terminal_evidence_mismatch";
                    }
                    writeInventoryEvidence();
                    proceedAfterInventoryVerification();
                    return;
                }
            }
            if (stageTicks >= INVENTORY_VERIFY_TIMEOUT_TICKS) {
                inventoryVerifyTicks = stageTicks;
                recordInventoryStage("verify-timeout", inventoryMaid);
                inventoryStatus = "failed";
                inventoryReason = "tick_verification_timeout";
                writeInventoryEvidence();
                proceedAfterInventoryVerification();
            }
        } catch (Throwable throwable) {
            abortInventory("driver_exception", "blocked");
        }
    }

    /** 只有库存净增终态已核验通过才进入真实命令领取；否则明确记录未运行原因。 */
    private static void proceedAfterInventoryVerification() {
        if ("passed".equals(inventoryStatus)) {
            stage = INIT_DELIVERY_OLD_GOAL;
        } else {
            deliveryStatus = "blocked";
            deliveryReason = "inventory_not_verified:" + inventoryReason;
            writeDeliveryEvidence();
            stage = INIT_PREPARE_UNLOAD;
        }
        stageTicks = 0;
    }

    private static boolean inventoryContractVerified(JsonObject observe) {
        JsonObject goal = object(observe, "goal");
        JsonObject contract = object(goal, "contract");
        JsonObject progress = object(goal, "progress");
        return contract != null && "verified".equals(string(contract, "status", ""))
                && progress != null && bool(progress, "verified");
    }

    private static JsonObject recordInventoryStage(String stageName, EntityMaid maid) {
        JsonObject observe = parseObject(AgentGoalService.observe(inventoryCallback));
        JsonObject goal = object(observe, "goal");
        JsonObject progress = object(goal, "progress");
        JsonObject item = firstProgressItem(progress);
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("stage", stageName);
        record.put("gameTime", maid.level().getServer() == null ? -1L
                : maid.level().getServer().overworld().getGameTime());
        record.put("goalId", string(goal, "id", ""));
        record.put("goalStatus", string(goal, "status", ""));
        record.put("goalStage", string(goal, "stage", ""));
        record.put("itemId", string(item, "item", INVENTORY_ITEM_ID));
        record.put("actualStockInHandler", inventoryStock(maid, Items.IRON_ORE));
        record.put("serviceStartCount", integer(item, "start_count", -1));
        record.put("serviceCurrentCount", integer(item, "current_count", -1));
        record.put("required", integer(item, "required", -1));
        record.put("confirmed", integer(item, "confirmed", -1));
        record.put("remaining", integer(item, "remaining", -1));
        record.put("serviceComplete", bool(progress, "complete"));
        record.put("observation", observe);
        INVENTORY_STAGES.put(stageName, record);
        writeInventoryEvidence();
        return observe;
    }

    private static void abortInventory(String reason, String status) {
        inventoryStatus = status;
        inventoryReason = reason;
        writeInventoryEvidence();
        stage = INIT_PREPARE_UNLOAD;
        stageTicks = 0;
    }

    private static void writeInventoryEvidence() {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("profile", PROFILE);
        evidence.put("phase", PHASE_INITIAL);
        evidence.put("check", INVENTORY_CHECK);
        evidence.put("status", inventoryStatus);
        evidence.put("reason", inventoryReason);
        evidence.put("goalId", inventoryGoalId);
        evidence.put("maidUuid", inventoryMaidUuid == null ? "" : inventoryMaidUuid.toString());
        evidence.put("stableId", inventoryStableId);
        evidence.put("itemId", INVENTORY_ITEM_ID);
        evidence.put("goalRequest", INVENTORY_GOAL_REQUEST);
        evidence.put("startingCount", inventoryOriginalCount);
        evidence.put("removedStack", inventoryRemovedStack.isEmpty()
                ? null : itemStack(inventoryRemovedStack));
        evidence.put("controlledSource",
                "real maid backpack IItemHandler insert/extract on the server thread");
        evidence.put("modelRequests", 0);
        evidence.put("autonomousCollectionClaimed", false);
        evidence.put("deliveryEvidence", DELIVERY_EVIDENCE);
        evidence.put("verifyTicks", inventoryVerifyTicks);
        evidence.put("stages", INVENTORY_STAGES);
        safeWriteJson(outputDirectory().resolve(INVENTORY_EVIDENCE), evidence);
    }

    // ------------------------------------------------------------------
    // 真实命令领取：旧目标 ID / 满包 / 真实领取 / 重复命令，全部读真实库存
    // ------------------------------------------------------------------

    /**
     * 先用一个不属于活动表的目标 ID 走同一条已注册命令树。预期命令返回 0，且双方
     * 真实库存与目标持久收据都不变；以此说明旧 ID 不会命中或转移物品。
     */
    private static void tickDeliveryOldGoal(ServerPlayer owner) {
        if (stageTicks == 1) {
            try {
                ensureClaimProximity(owner);
                int maidBefore = inventoryStock(inventoryMaid, Items.IRON_ORE);
                int playerBefore = playerStock(owner, Items.IRON_ORE);
                JsonObject beforeGoal = observeInventoryGoal();
                int receiptsBefore = deliveryReceiptTotal(beforeGoal);
                int result = runClaimCommand(owner, inventoryGoalId + "-stale");
                deliveryOldGoalResult = result;
                int maidAfter = inventoryStock(inventoryMaid, Items.IRON_ORE);
                int playerAfter = playerStock(owner, Items.IRON_ORE);
                JsonObject afterGoal = observeInventoryGoal();
                int receiptsAfter = deliveryReceiptTotal(afterGoal);
                boolean unchanged = result == 0
                        && maidBefore == inventoryOriginalCount + 2
                        && maidAfter == maidBefore
                        && playerAfter == playerBefore
                        && receiptsAfter == receiptsBefore;
                recordDeliveryStage("old-goal-id", owner, maidBefore, maidAfter,
                        playerBefore, playerAfter, receiptsBefore, receiptsAfter,
                        result, beforeGoal, afterGoal);
                if (!unchanged) {
                    failDelivery("old_goal_id_changed_inventory", "failed");
                    return;
                }
            } catch (Throwable throwable) {
                failDelivery("driver_exception", "blocked");
                return;
            }
        }
        if (stageTicks >= INVENTORY_STAGE_WAIT_TICKS) {
            stage = INIT_DELIVERY_FULL_INVENTORY;
            stageTicks = 0;
        }
    }

    /**
     * 用真实 ItemStack 填满玩家主背包后执行同一领取命令。预期因没有空间而返回 0，
     * 女仆库存与持久收据保持不变；随后按快照恢复玩家背包，再核对玩家侧没有任何变化。
     */
    private static void tickDeliveryFullInventory(ServerPlayer owner) {
        if (stageTicks == 1) {
            int maidBefore = -1;
            int playerBefore = -1;
            int receiptsBefore = -1;
            List<ItemStack> snapshot = snapshotPlayerMain(owner);
            try {
                maidBefore = inventoryStock(inventoryMaid, Items.IRON_ORE);
                playerBefore = playerStock(owner, Items.IRON_ORE);
                JsonObject beforeGoal = observeInventoryGoal();
                receiptsBefore = deliveryReceiptTotal(beforeGoal);
                fillPlayerMain(owner, Items.STONE, 64);
                int result = runClaimCommand(owner, inventoryGoalId);
                deliveryFullResult = result;
                int maidAfter = inventoryStock(inventoryMaid, Items.IRON_ORE);
                JsonObject afterGoal = observeInventoryGoal();
                int receiptsAfter = deliveryReceiptTotal(afterGoal);
                restorePlayerMain(owner, snapshot);
                snapshot = null;
                int playerAfterRestore = playerStock(owner, Items.IRON_ORE);
                boolean unchanged = result == 0
                        && maidAfter == maidBefore
                        && receiptsAfter == receiptsBefore
                        && playerAfterRestore == playerBefore;
                recordDeliveryStage("full-inventory", owner, maidBefore, maidAfter,
                        playerBefore, playerAfterRestore, receiptsBefore, receiptsAfter,
                        result, beforeGoal, afterGoal);
                if (!unchanged) {
                    failDelivery("full_inventory_changed_inventory", "failed");
                    return;
                }
            } catch (Throwable throwable) {
                failDelivery("driver_exception", "blocked");
                return;
            } finally {
                if (snapshot != null) {
                    restorePlayerMain(owner, snapshot);
                }
            }
        }
        if (stageTicks >= INVENTORY_STAGE_WAIT_TICKS) {
            stage = INIT_DELIVERY_CLAIM;
            stageTicks = 0;
        }
    }

    /**
     * 用真实所有者玩家的固定服务器命令入口领取已完成目标的净增物资。只读取命令返回、
     * 双方真实库存和 observe 暴露的持久收据，不调用任何包内收据写方法。
     */
    private static void tickDeliveryClaim(ServerPlayer owner) {
        if (stageTicks == 1) {
            try {
                ensureClaimProximity(owner);
                deliveryPlayerStartCount = playerStock(owner, Items.IRON_ORE);
                int maidBefore = inventoryStock(inventoryMaid, Items.IRON_ORE);
                JsonObject beforeGoal = observeInventoryGoal();
                int receiptsBefore = deliveryReceiptTotal(beforeGoal);
                int result = runClaimCommand(owner, inventoryGoalId);
                deliveryCommandResult = result;
                int maidAfter = inventoryStock(inventoryMaid, Items.IRON_ORE);
                int playerAfter = playerStock(owner, Items.IRON_ORE);
                JsonObject afterGoal = observeInventoryGoal();
                int receiptsAfter = deliveryReceiptTotal(afterGoal);
                int entriesAfter = deliveryReceiptEntries(afterGoal);
                deliveryMaidBeforeClaim = maidBefore;
                deliveryMaidAfterClaim = maidAfter;
                deliveryPlayerAfterClaim = playerAfter;
                deliveryReceiptTotal = receiptsAfter;
                deliveryReceiptEntries = entriesAfter;
                boolean complete = "completed".equals(string(afterGoal, "status", ""));
                boolean ok = result == DELIVERY_EXPECTED_TOTAL
                        && maidBefore == inventoryOriginalCount + 2
                        && maidAfter == inventoryOriginalCount
                        && playerAfter - deliveryPlayerStartCount == DELIVERY_EXPECTED_TOTAL
                        && receiptsBefore == 0
                        && receiptsAfter == DELIVERY_EXPECTED_TOTAL
                        && entriesAfter >= 1
                        && complete;
                recordDeliveryStage("claim", owner, maidBefore, maidAfter,
                        deliveryPlayerStartCount, playerAfter, receiptsBefore, receiptsAfter,
                        result, beforeGoal, afterGoal);
                if (!ok) {
                    failDelivery("claim_evidence_mismatch", "failed");
                    return;
                }
                deliveryStatus = "running";
                deliveryReason = "";
                writeDeliveryEvidence();
                stage = INIT_DELIVERY_REPEAT;
                stageTicks = 0;
                return;
            } catch (Throwable throwable) {
                failDelivery("driver_exception", "blocked");
                return;
            }
        }
    }

    /** 同一已完成目标再执行一次领取命令：预期 0，双方库存与收据都不再改变。 */
    private static void tickDeliveryRepeat(ServerPlayer owner) {
        if (stageTicks != 1) {
            return;
        }
        try {
            int maidBefore = inventoryStock(inventoryMaid, Items.IRON_ORE);
            int playerBefore = playerStock(owner, Items.IRON_ORE);
            JsonObject beforeGoal = observeInventoryGoal();
            int receiptsBefore = deliveryReceiptTotal(beforeGoal);
            int result = runClaimCommand(owner, inventoryGoalId);
            deliveryRepeatResult = result;
            int maidAfter = inventoryStock(inventoryMaid, Items.IRON_ORE);
            int playerAfter = playerStock(owner, Items.IRON_ORE);
            JsonObject afterGoal = observeInventoryGoal();
            int receiptsAfter = deliveryReceiptTotal(afterGoal);
            deliveryRepeatMaidCount = maidAfter;
            deliveryRepeatPlayerCount = playerAfter;
            deliveryRepeatReceiptTotal = receiptsAfter;
            boolean unchanged = result == 0
                    && maidAfter == maidBefore
                    && maidAfter == inventoryOriginalCount
                    && playerAfter == playerBefore
                    && receiptsAfter == receiptsBefore
                    && receiptsAfter == DELIVERY_EXPECTED_TOTAL;
            recordDeliveryStage("repeat", owner, maidBefore, maidAfter,
                    playerBefore, playerAfter, receiptsBefore, receiptsAfter,
                    result, beforeGoal, afterGoal);
            if (!unchanged) {
                failDelivery("repeat_command_changed_state", "failed");
                return;
            }
            deliveryStatus = "passed";
            deliveryReason = "";
            writeDeliveryEvidence();
            stage = INIT_PREPARE_UNLOAD;
            stageTicks = 0;
        } catch (Throwable throwable) {
            failDelivery("driver_exception", "blocked");
        }
    }

    private static int runClaimCommand(ServerPlayer owner, String goalId) {
        MinecraftServer server = owner.getServer();
        if (server == null) {
            return -1;
        }
        // 固定服务器命令入口：直接解析并执行已注册的 Brigadier 树，返回命令结果。
        try {
            return server.getCommands().getDispatcher().execute(
                    CLAIM_COMMAND + goalId, owner.createCommandSourceStack());
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException exception) {
            return -1;
        }
    }

    /** 领取要求玩家实际靠近女仆；若夹具女仆已走远，只做真实实体传送到玩家身边。 */
    private static void ensureClaimProximity(ServerPlayer owner) {
        if (inventoryMaid == null) {
            return;
        }
        if (owner.distanceToSqr(inventoryMaid.getX(), inventoryMaid.getY(),
                inventoryMaid.getZ()) <= CLAIM_DISTANCE_SQ) {
            return;
        }
        inventoryMaid.teleportTo(owner.getX() - 2.0D, owner.getY(), owner.getZ() + 1.0D);
        inventoryMaid.setDeltaMovement(0.0D, 0.0D, 0.0D);
        deliveryProximityRepositioned = true;
    }

    private static JsonObject observeInventoryGoal() {
        if (inventoryCallback == null) {
            return null;
        }
        return object(parseObject(AgentGoalService.observe(inventoryCallback)), "goal");
    }

    private static int deliveryReceiptTotal(JsonObject goal) {
        JsonObject progress = object(goal, "progress");
        if (progress == null) {
            return -1;
        }
        JsonElement receipts = progress.get("delivery_receipts");
        if (receipts == null || !receipts.isJsonArray()) {
            return 0;
        }
        int total = 0;
        for (JsonElement element : receipts.getAsJsonArray()) {
            if (element != null && element.isJsonObject()) {
                int count = integer(element.getAsJsonObject(), "count", 0);
                total = addCapped(total, count);
            }
        }
        return total;
    }

    private static int deliveryReceiptEntries(JsonObject goal) {
        JsonObject progress = object(goal, "progress");
        return integer(progress, "delivery_receipt_count", -1);
    }

    private static int playerStock(ServerPlayer player, Item item) {
        int total = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(item)) {
                total = addCapped(total, stack.getCount());
            }
        }
        return total;
    }

    private static List<ItemStack> snapshotPlayerMain(ServerPlayer player) {
        List<ItemStack> snapshot = new ArrayList<>();
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            snapshot.add(player.getInventory().getItem(slot).copy());
        }
        return snapshot;
    }

    private static void restorePlayerMain(ServerPlayer player, List<ItemStack> snapshot) {
        for (int slot = 0; slot < snapshot.size(); slot++) {
            player.getInventory().setItem(slot, snapshot.get(slot).copy());
        }
    }

    private static void fillPlayerMain(ServerPlayer player, Item item, int count) {
        ItemStack filler = new ItemStack(item, count);
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            player.getInventory().setItem(slot, filler.copy());
        }
    }

    private static void recordDeliveryStage(String stageName, ServerPlayer owner,
                                            int maidBefore, int maidAfter,
                                            int playerBefore, int playerAfter,
                                            int receiptsBefore, int receiptsAfter,
                                            int commandResult, JsonObject beforeGoal,
                                            JsonObject afterGoal) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("stage", stageName);
        record.put("playerUuid", owner == null ? "" : owner.getUUID().toString());
        record.put("commandPath", CLAIM_COMMAND + "<goal_id>");
        record.put("commandResult", commandResult);
        record.put("maidStockBefore", maidBefore);
        record.put("maidStockAfter", maidAfter);
        record.put("playerStockBefore", playerBefore);
        record.put("playerStockAfter", playerAfter);
        record.put("playerNetChange", playerAfter - playerBefore);
        record.put("receiptTotalBefore", receiptsBefore);
        record.put("receiptTotalAfter", receiptsAfter);
        record.put("proximityRepositioned", deliveryProximityRepositioned);
        record.put("observationBefore", beforeGoal);
        record.put("observationAfter", afterGoal);
        DELIVERY_STAGES.put(stageName, record);
        writeDeliveryEvidence();
    }

    private static void failDelivery(String reason, String status) {
        deliveryStatus = status;
        deliveryReason = reason;
        writeDeliveryEvidence();
        stage = INIT_PREPARE_UNLOAD;
        stageTicks = 0;
    }

    private static void writeDeliveryEvidence() {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("profile", PROFILE);
        evidence.put("phase", PHASE_INITIAL);
        evidence.put("check", DELIVERY_CHECK);
        evidence.put("status", deliveryStatus);
        evidence.put("reason", deliveryReason);
        evidence.put("goalId", inventoryGoalId);
        evidence.put("ownerUuid", ownerUuid);
        evidence.put("maidUuid", inventoryMaidUuid == null ? "" : inventoryMaidUuid.toString());
        evidence.put("stableId", inventoryStableId);
        evidence.put("itemId", INVENTORY_ITEM_ID);
        evidence.put("startingCount", inventoryOriginalCount);
        evidence.put("expectedClaimedCount", DELIVERY_EXPECTED_TOTAL);
        evidence.put("commandPath", "registered Brigadier: " + CLAIM_COMMAND + "<goal_id>");
        evidence.put("packageReceiptWriteCalled", false);
        evidence.put("playerStartCount", deliveryPlayerStartCount);
        evidence.put("maidBeforeClaim", deliveryMaidBeforeClaim);
        evidence.put("maidAfterClaim", deliveryMaidAfterClaim);
        evidence.put("playerAfterClaim", deliveryPlayerAfterClaim);
        evidence.put("claimCommandResult", deliveryCommandResult);
        evidence.put("oldGoalIdCommandResult", deliveryOldGoalResult);
        evidence.put("fullInventoryCommandResult", deliveryFullResult);
        evidence.put("repeatCommandResult", deliveryRepeatResult);
        evidence.put("repeatMaidCount", deliveryRepeatMaidCount);
        evidence.put("repeatPlayerCount", deliveryRepeatPlayerCount);
        evidence.put("repeatReceiptTotal", deliveryRepeatReceiptTotal);
        evidence.put("receiptTotalAfterClaim", deliveryReceiptTotal);
        evidence.put("receiptEntryCountAfterClaim", deliveryReceiptEntries);
        evidence.put("proximityRepositioned", deliveryProximityRepositioned);
        evidence.put("stages", DELIVERY_STAGES);
        Map<String, Object> otherPlayer = new LinkedHashMap<>();
        otherPlayer.put("status", deliveryOtherPlayerStatus);
        otherPlayer.put("reason", "no_normal_isolated_path_to_second_owner_player");
        otherPlayer.put("note", "未构造第二个真实玩家；不以模拟调用值替代实际库存");
        evidence.put("otherOwnerBranch", otherPlayer);
        evidence.put("modelRequests", 0);
        safeWriteJson(outputDirectory().resolve(DELIVERY_EVIDENCE), evidence);
    }

    private static int addCapped(int left, int right) {
        long sum = (long) left + (long) right;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    private static IItemHandler maidInventory(EntityMaid maid) {
        if (maid == null) {
            return null;
        }
        Object handler = maid.getAvailableBackpackInv();
        return handler instanceof IItemHandler itemHandler ? itemHandler : null;
    }

    private static int inventoryStock(EntityMaid maid, Item item) {
        IItemHandler handler = maidInventory(maid);
        if (handler == null) {
            return -1;
        }
        int total = 0;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static ItemStack insertItem(IItemHandler handler, ItemStack stack) {
        ItemStack remaining = stack;
        for (int slot = 0; slot < handler.getSlots() && !remaining.isEmpty(); slot++) {
            remaining = handler.insertItem(slot, remaining, false);
        }
        return remaining;
    }

    private static ItemStack extractItem(IItemHandler handler, Item item, int count) {
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && stack.is(item)) {
                return handler.extractItem(slot, count, false);
            }
        }
        return ItemStack.EMPTY;
    }

    private static Map<String, Object> itemStack(ItemStack stack) {
        Map<String, Object> value = new LinkedHashMap<>();
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        value.put("id", id == null ? "" : id.toString());
        value.put("count", stack.getCount());
        return value;
    }

    private static JsonObject firstProgressItem(JsonObject progress) {
        if (progress == null) {
            return null;
        }
        JsonElement items = progress.get("items");
        if (items == null || !items.isJsonArray()) {
            return null;
        }
        JsonArray array = items.getAsJsonArray();
        if (array.isEmpty()) {
            return null;
        }
        JsonElement first = array.get(0);
        return first != null && first.isJsonObject() ? first.getAsJsonObject() : null;
    }

    private static void prepareUnload(ServerPlayer owner) {
        ServerLevel level = testLevel;
        originalPos = testMaid.blockPosition().immutable();
        dimension = level.dimension().location().toString();
        entityPresentBefore = level.getEntity(maidUuid) == testMaid;
        entityIdBefore = testMaid.getId();
        destinationX = originalPos.getX() + 512;
        destinationZ = originalPos.getZ();
        destinationChunkX = destinationX >> 4;
        destinationChunkZ = destinationZ >> 4;
        destinationWifiCovered = WifiBlockRegistry.get(level.getServer()).isCovered(
                level.dimension(),
                new ChunkPos(destinationChunkX, destinationChunkZ),
                WIFI_COVER_RADIUS);
        playerChunkX = owner.chunkPosition().x;
        playerChunkZ = owner.chunkPosition().z;
        if (level.getServer() != null) {
            serverViewDistance = level.getServer().getPlayerList().getViewDistance();
            serverSimulationDistance = level.getServer().getPlayerList().getSimulationDistance();
        }
        CONTROL_CANDIDATES.clear();
        UNLOAD_SAMPLES.clear();
        level.setChunkForced(destinationChunkX, destinationChunkZ, true);
        forcedChunk = true;
        level.getChunk(destinationChunkX, destinationChunkZ);
        selectEmptyControlChunk(level);
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                destinationX, destinationZ);
        y = Math.max(level.getMinBuildHeight() + 2,
                Math.min(y, level.getMaxBuildHeight() - 2));
        testMaid.setInvulnerable(true);
        suppressMaidFollowForUnload();
        testMaid.setDeltaMovement(0.0D, 0.0D, 0.0D);
        testMaid.teleportTo(destinationX + 0.5D, y, destinationZ + 0.5D);
    }

    /**
     * 只在卸载夹具移动前临时停 AI 并坐下，避免女仆自己的跟随/漫步目标把她带离目的区块；
     * 原值先记录，重载成功或失败收尾时由 {@link #restoreMaidFollowState()} 恢复。
     * 产品跟随逻辑、加载表和实体 UUID 都不改。
     */
    private static void suppressMaidFollowForUnload() {
        if (testMaid == null) {
            return;
        }
        if (!maidFollowStateCaptured) {
            maidInitialNoAi = testMaid.isNoAi();
            maidInitialSittingPose = testMaid.isInSittingPose();
            maidFollowStateCaptured = true;
        }
        testMaid.setNoAi(true);
        testMaid.setInSittingPose(true);
        maidFollowSuppressed = true;
        maidFollowRestored = false;
    }

    private static void restoreMaidFollowState() {
        if (!maidFollowSuppressed || testMaid == null || testMaid.isRemoved()) {
            return;
        }
        testMaid.setNoAi(maidInitialNoAi);
        testMaid.setInSittingPose(maidInitialSittingPose);
        maidFollowSuppressed = false;
        maidFollowRestored = true;
    }

    /**
     * 在目的区块附近、同一玩家距离带选择一个无 WiFi 覆盖且没有实体的对照区块。
     * 候选与目的区块走相同的 setChunkForced(true) + getChunk 步骤；非空候选立即按同样
     * 入口释放，只有选中的候选保持强制加载直到 INIT_MOVE 的统一释放点。
     */
    private static void selectEmptyControlChunk(ServerLevel level) {
        controlSelected = false;
        controlChunkEmpty = false;
        controlEntityCount = -1;
        for (int[] offset : CONTROL_CHUNK_OFFSETS) {
            int chunkX = destinationChunkX + offset[0];
            int chunkZ = destinationChunkZ + offset[1];
            Map<String, Object> attempt = new LinkedHashMap<>();
            attempt.put("chunkX", chunkX);
            attempt.put("chunkZ", chunkZ);
            boolean covered = WifiBlockRegistry.get(level.getServer()).isCovered(
                    level.dimension(), new ChunkPos(chunkX, chunkZ), WIFI_COVER_RADIUS);
            attempt.put("wifiCovered", covered);
            if (covered) {
                attempt.put("selected", false);
                attempt.put("reason", "wifi_covered");
                CONTROL_CANDIDATES.add(attempt);
                continue;
            }
            level.setChunkForced(chunkX, chunkZ, true);
            level.getChunk(chunkX, chunkZ);
            int entityCount = entitiesInChunk(level, chunkX, chunkZ);
            attempt.put("entityCount", entityCount);
            attempt.put("cachedAfterLoad",
                    level.getChunkSource().hasChunk(chunkX, chunkZ));
            if (entityCount == 0) {
                attempt.put("selected", true);
                CONTROL_CANDIDATES.add(attempt);
                selectControlChunk(chunkX, chunkZ, entityCount);
                return;
            }
            level.setChunkForced(chunkX, chunkZ, false);
            attempt.put("selected", false);
            attempt.put("reason", "not_empty");
            CONTROL_CANDIDATES.add(attempt);
        }
        // 没有空候选时保留首个非 WiFi 候选作为对照，并明确记录它不是空区块。
        int chunkX = destinationChunkX + CONTROL_CHUNK_OFFSETS[0][0];
        int chunkZ = destinationChunkZ + CONTROL_CHUNK_OFFSETS[0][1];
        level.setChunkForced(chunkX, chunkZ, true);
        level.getChunk(chunkX, chunkZ);
        int entityCount = entitiesInChunk(level, chunkX, chunkZ);
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("chunkX", chunkX);
        fallback.put("chunkZ", chunkZ);
        fallback.put("entityCount", entityCount);
        fallback.put("selected", true);
        fallback.put("reason", "fallback_no_empty_wifi_free_candidate");
        CONTROL_CANDIDATES.add(fallback);
        selectControlChunk(chunkX, chunkZ, entityCount);
    }

    private static void selectControlChunk(int chunkX, int chunkZ, int entityCount) {
        controlSelected = true;
        controlChunkX = chunkX;
        controlChunkZ = chunkZ;
        controlForced = true;
        controlChunkEmpty = entityCount == 0;
        controlEntityCount = entityCount;
    }

    private static int entitiesInChunk(ServerLevel level, int chunkX, int chunkZ) {
        int count = 0;
        for (Entity entity : level.getAllEntities()) {
            BlockPos pos = entity.blockPosition();
            if ((pos.getX() >> 4) == chunkX && (pos.getZ() >> 4) == chunkZ) {
                count++;
            }
        }
        return count;
    }

    private static boolean isForced(ServerLevel level, int chunkX, int chunkZ) {
        return level.getForcedChunks().contains(new ChunkPos(chunkX, chunkZ).toLong());
    }

    /**
     * 在真实卸载被观察后为原目的区块添加唯一一张重载票。重复调用不会重复加票，
     * 也不会影响此前已经完成的释放/对照区块断言。
     */
    private static void addReloadTicketAfterUnload(ServerLevel level) {
        if (level == null || reloadTicketHeld) {
            return;
        }
        reloadTicketAddedAfterUnload = true;
        reloadTicketAddResult = level.setChunkForced(destinationChunkX, destinationChunkZ, true);
        reloadTicketHeld = reloadTicketAddResult;
        reloadTicketAddedAtTick = stageTicks;
        level.getChunk(destinationChunkX, destinationChunkZ);
        reloadTicketForcedChunksAtAdd = forcedChunks(level);
    }

    /** 只释放本次明确添加的票；未添加或已释放时保持无操作。 */
    private static void releaseReloadTicket() {
        if (!reloadTicketHeld || testLevel == null) {
            return;
        }
        reloadTicketReleaseResult = testLevel.setChunkForced(
                destinationChunkX, destinationChunkZ, false);
        reloadTicketForcedAfterRelease = isForced(
                testLevel, destinationChunkX, destinationChunkZ);
        reloadTicketForcedChunksAtRelease = forcedChunks(testLevel);
        reloadTicketReleasedAtTick = stageTicks;
        reloadTicketHeld = false;
    }

    private static List<Map<String, Object>> forcedChunks(ServerLevel level) {
        List<Map<String, Object>> chunks = new ArrayList<>();
        if (level == null) {
            return chunks;
        }
        for (long packed : level.getForcedChunks()) {
            ChunkPos pos = new ChunkPos(packed);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("chunkX", pos.x);
            entry.put("chunkZ", pos.z);
            chunks.add(entry);
        }
        return chunks;
    }

    private static void tickUnloadWait() {
        ServerLevel level = testLevel;
        sampleUnloadState(level);
        boolean entityAbsent = level.getEntity(maidUuid) == null;
        boolean chunkAbsent = !level.getChunkSource().hasChunk(destinationChunkX, destinationChunkZ);
        if (entityAbsent && chunkAbsent) {
            unloadObserved = true;
            chunkUnloadedObserved = true;
            controlChunkUnloadedObserved = !controlSelected
                    || !level.getChunkSource().hasChunk(controlChunkX, controlChunkZ);
            unloadWaitTicks = stageTicks;
            String whileUnloaded = AgentGoalService.observe(testCallback);
            observeWhileUnloaded = parseObject(whileUnloaded);
            if (!controlChunkUnloadedObserved && unloadReason.isBlank()) {
                unloadReason = "empty_control_chunk_still_cached_after_destination_unload";
            }
            // 只有真实看到实体与目的区块都离开后才加一次有界重载票；它不参与卸载过程，
            // 保持到同一 UUID 实体恢复并回到玩家附近，失败路径同样由 finishInitial 释放。
            addReloadTicketAfterUnload(level);
            stage = INIT_RELOAD;
            stageTicks = 0;
            return;
        }
        if (stageTicks >= UNLOAD_WAIT_TICKS) {
            unloadWaitTicks = stageTicks;
            unloadReason = unloadTimeoutReason(level, entityAbsent, chunkAbsent);
            // 未同时观察到实体和区块离开时，不再读取卸载目标状态，也不重载同 ID。
            stage = INIT_FINALIZE;
            stageTicks = 0;
        }
    }

    private static void sampleUnloadState(ServerLevel level) {
        if (stageTicks != 1 && stageTicks % 20 != 0
                && stageTicks != UNLOAD_FIRST_BOUNDARY_TICKS
                && stageTicks != UNLOAD_WAIT_TICKS) {
            return;
        }
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("tick", stageTicks);
        if (stageTicks == UNLOAD_FIRST_BOUNDARY_TICKS
                || stageTicks == UNLOAD_WAIT_TICKS) {
            sample.put("boundary", stageTicks);
        }
        Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("chunkX", destinationChunkX);
        destination.put("chunkZ", destinationChunkZ);
        destination.put("forced", isForced(level, destinationChunkX, destinationChunkZ));
        destination.put("cached",
                level.getChunkSource().hasChunk(destinationChunkX, destinationChunkZ));
        destination.put("distanceToPlayerChunks",
                chunkDistance(destinationChunkX, destinationChunkZ));
        sample.put("destination", destination);

        Map<String, Object> control = new LinkedHashMap<>();
        control.put("selected", controlSelected);
        control.put("emptyAtSelection", controlChunkEmpty);
        control.put("entityCountAtSelection", controlEntityCount);
        if (controlSelected) {
            control.put("chunkX", controlChunkX);
            control.put("chunkZ", controlChunkZ);
            control.put("forced", isForced(level, controlChunkX, controlChunkZ));
            control.put("cached",
                    level.getChunkSource().hasChunk(controlChunkX, controlChunkZ));
            control.put("distanceToPlayerChunks",
                    chunkDistance(controlChunkX, controlChunkZ));
            control.put("entityCount",
                    entitiesInChunk(level, controlChunkX, controlChunkZ));
        }
        sample.put("control", control);

        Map<String, Object> maid = new LinkedHashMap<>();
        Entity current = level.getEntity(maidUuid);
        maid.put("loaded", current != null);
        if (current != null) {
            maid.put("entityId", current.getId());
            maid.put("position", position(current.blockPosition()));
            maid.put("chunkX", current.blockPosition().getX() >> 4);
            maid.put("chunkZ", current.blockPosition().getZ() >> 4);
            maid.put("inDestinationChunk", (current.blockPosition().getX() >> 4) == destinationChunkX
                    && (current.blockPosition().getZ() >> 4) == destinationChunkZ);
            maid.put("inPlayerChunk", (current.blockPosition().getX() >> 4) == playerChunkX
                    && (current.blockPosition().getZ() >> 4) == playerChunkZ);
        }
        sample.put("maid", maid);

        Map<String, Object> player = new LinkedHashMap<>();
        player.put("chunkX", playerChunkX);
        player.put("chunkZ", playerChunkZ);
        player.put("viewDistance", serverViewDistance);
        player.put("simulationDistance", serverSimulationDistance);
        sample.put("player", player);
        UNLOAD_SAMPLES.add(sample);
    }

    private static int chunkDistance(int chunkX, int chunkZ) {
        return Math.max(Math.abs(chunkX - playerChunkX), Math.abs(chunkZ - playerChunkZ));
    }

    private static String unloadTimeoutReason(ServerLevel level, boolean entityAbsent,
                                              boolean chunkAbsent) {
        List<String> reasons = new ArrayList<>();
        if (!entityAbsent) {
            Entity current = level.getEntity(maidUuid);
            int chunkX = current == null ? destinationChunkX : current.blockPosition().getX() >> 4;
            int chunkZ = current == null ? destinationChunkZ : current.blockPosition().getZ() >> 4;
            if (chunkX != destinationChunkX || chunkZ != destinationChunkZ) {
                reasons.add("maid_not_in_destination_chunk_at_600");
                if (chunkX == playerChunkX && chunkZ == playerChunkZ) {
                    reasons.add("maid_at_player_chunk_at_600");
                }
            } else {
                reasons.add("maid_still_loaded_at_600");
            }
        }
        if (!chunkAbsent) {
            reasons.add("destination_chunk_cached_at_600");
        }
        if (isForced(level, destinationChunkX, destinationChunkZ)) {
            reasons.add("destination_forced_ticket_not_released");
        }
        if (controlSelected) {
            boolean controlCached = level.getChunkSource().hasChunk(controlChunkX, controlChunkZ);
            if (controlCached) {
                reasons.add("empty_control_chunk_also_cached_at_600");
            }
            if (isForced(level, controlChunkX, controlChunkZ)) {
                reasons.add("control_forced_ticket_not_released");
            }
            if (!controlChunkEmpty) {
                reasons.add("control_chunk_not_empty");
            }
        }
        if (reasons.isEmpty()) {
            reasons.add("real_entity_unload_not_proven");
        }
        return String.join("+", reasons);
    }

    private static void tickReloadWait(ServerPlayer owner) {
        ServerLevel level = testLevel;
        if (stageTicks == 1 || stageTicks % 40 == 0) {
            level.getChunk(destinationChunkX, destinationChunkZ);
        }
        var entity = level.getEntity(maidUuid);
        if (entity instanceof EntityMaid maid && !maid.isRemoved() && maid.isAlive()) {
            int chunkX = maid.blockPosition().getX() >> 4;
            int chunkZ = maid.blockPosition().getZ() >> 4;
            if (chunkX != destinationChunkX || chunkZ != destinationChunkZ) {
                // 区块重载后同 UUID 出现在别处，说明实体被自动传送或已不属于目的区块；
                // 不得把它当作“从目的区块恢复”，也不再读取目标状态。
                if (unloadReason.isBlank()) {
                    unloadReason = "maid_found_outside_destination_chunk_after_reload";
                }
                unloadStatus = "blocked";
                stage = INIT_FINALIZE;
                stageTicks = 0;
                return;
            }
            testMaid = maid;
            entityIdAfter = maid.getId();
            stage = INIT_RESTORE;
            stageTicks = 0;
            return;
        }
        if (stageTicks >= RELOAD_WAIT_TICKS) {
            unloadReason = "entity_not_restored_after_chunk_reload";
            stage = INIT_FINALIZE;
            stageTicks = 0;
        }
    }

    private static void tickRestore(ServerPlayer owner) {
        if (testMaid == null || testMaid.isRemoved()) {
            unloadReason = "entity_missing_during_restore";
            stage = INIT_FINALIZE;
            return;
        }
        // 只在首次 tick 移位到原位置；随后确认实体实际加载且贴近玩家，再释放重载票并观察。
        if (stageTicks == 1) {
            restoreMaidFollowState();
            testMaid.setInvulnerable(false);
            testMaid.setDeltaMovement(0.0D, 0.0D, 0.0D);
            testMaid.teleportTo(originalPos.getX() + 0.5D, originalPos.getY(),
                    originalPos.getZ() + 0.5D);
        }
        Entity restored = testLevel == null ? null : testLevel.getEntity(maidUuid);
        boolean entityLoaded = restored != null && restored == testMaid && !restored.isRemoved();
        double distanceSq = entityLoaded ? restored.distanceToSqr(owner) : -1.0D;
        boolean nearPlayer = entityLoaded && distanceSq <= RESTORE_NEAR_PLAYER_SQ;
        if (!entityLoaded || !nearPlayer) {
            if (stageTicks >= RESTORE_WAIT_TICKS) {
                unloadReason = entityLoaded
                        ? "maid_not_near_player_after_restore"
                        : "entity_missing_during_restore";
                unloadStatus = "blocked";
                stage = INIT_FINALIZE;
                stageTicks = 0;
            }
            return;
        }
        reloadTicketRestoreDistanceSq = distanceSq;
        releaseReloadTicket();
        testCallback = newCallback(testMaid, owner);
        String observe = AgentGoalService.observe(testCallback);
        goalAfterRestore = parseObject(observe);
        JsonObject restoredGoal = object(goalAfterRestore, "goal");
        boolean sameGoal = goalAfterRestore != null
                && bool(goalAfterRestore, "ok")
                && restoredGoal != null
                && goalId.equals(string(restoredGoal, "id", ""))
                && "active".equals(string(restoredGoal, "status", ""))
                && sameContract(object(restoredGoal, "contract"));
        if (!sameGoal) {
            if (unloadReason.isBlank()) {
                unloadReason = "goal_changed_after_entity_restore";
            }
            unloadStatus = "failed";
        } else if (unloadObserved && chunkUnloadedObserved && controlChunkUnloadedObserved) {
            unloadStatus = "passed";
        } else {
            unloadStatus = "blocked";
            if (unloadReason.isBlank()) {
                if (!unloadObserved) {
                    unloadReason = "real_entity_unload_not_proven";
                } else if (!chunkUnloadedObserved) {
                    unloadReason = "real_chunk_unload_not_proven";
                } else {
                    unloadReason = "empty_control_chunk_still_cached";
                }
            }
        }
        stage = INIT_FINALIZE;
        stageTicks = 0;
    }

    private static void finishInitial() {
        if (lifecycleDone) {
            return;
        }
        // 卸载阶段提前结束时也把临时停用的 AI/坐姿恢复为验收前原值。
        restoreMaidFollowState();
        // 正常路径已在 tickRestore 释放；重载失败或超时由这里兜底释放本次唯一票。
        releaseReloadTicket();
        if ("not_run".equals(inventoryReason) && !initialFailure.isBlank()) {
            inventoryReason = "not_run:" + initialFailure;
        }
        writeInventoryEvidence();
        writeDeliveryEvidence();
        writeUnloadEvidence();
        if (goalId != null && !goalId.isBlank() && goalContract != null) {
            writeRestartReady();
        }
        Map<String, Object> lifecycle = new LinkedHashMap<>();
        lifecycle.put("profile", PROFILE);
        lifecycle.put("phase", PHASE_INITIAL);
        lifecycle.put("status", "completed");
        lifecycle.put("reason", initialFailure);
        lifecycle.put("goalId", goalId);
        lifecycle.put("maidUuid", maidUuid == null ? "" : maidUuid.toString());
        lifecycle.put("stableId", stableId);
        lifecycle.put("ownerUuid", ownerUuid);
        lifecycle.put("contract", goalContract);
        lifecycle.put("maidUnloadStatus", unloadStatus);
        lifecycle.put("maidUnloadReason", unloadReason);
        lifecycle.put("maidUnloadReloadTicketAdded", reloadTicketAddedAfterUnload);
        lifecycle.put("maidUnloadReloadTicketReleased", !reloadTicketHeld
                && reloadTicketReleasedAtTick >= 0);
        lifecycle.put("maidUnloadReloadTicketForcedNow", testLevel != null
                && isForced(testLevel, destinationChunkX, destinationChunkZ));
        lifecycle.put("maidFollowSuppressed", maidFollowStateCaptured
                && (maidFollowSuppressed || maidFollowRestored));
        lifecycle.put("maidFollowRestored", maidFollowRestored);
        lifecycle.put("inventoryNetGainStatus", inventoryStatus);
        lifecycle.put("inventoryNetGainReason", inventoryReason);
        lifecycle.put("verifiedDeliveryStatus", deliveryStatus);
        lifecycle.put("verifiedDeliveryReason", deliveryReason);
        lifecycle.put("inventoryGoalId", inventoryGoalId);
        lifecycle.put("inventoryMaidUuid", inventoryMaidUuid == null ? "" : inventoryMaidUuid.toString());
        lifecycle.put("goalReloadStatus", "pending");
        lifecycle.put("lifecycleModelRequests", 0);
        lifecycle.put("callbackRebuiltAfterRestore", true);
        publishLifecycle(lifecycle);
    }

    private static void writeUnloadEvidence() {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("profile", PROFILE);
        evidence.put("phase", PHASE_INITIAL);
        evidence.put("check", MAID_UNLOAD_CHECK);
        evidence.put("status", unloadStatus);
        evidence.put("reason", unloadReason);
        evidence.put("goalId", goalId);
        evidence.put("maidUuid", maidUuid == null ? "" : maidUuid.toString());
        evidence.put("stableId", stableId);
        evidence.put("entityIdBefore", entityIdBefore);
        evidence.put("entityIdAfter", entityIdAfter);
        evidence.put("entityPresentBeforeUnload", entityPresentBefore);
        evidence.put("originalPosition", position(originalPos));
        Map<String, Object> unloaded = new LinkedHashMap<>();
        unloaded.put("loadedEntityAbsent", unloadObserved);
        unloaded.put("chunkUnloaded", chunkUnloadedObserved);
        unloaded.put("waitedTicks", unloadWaitTicks);
        unloaded.put("destination", position(new BlockPos(destinationX, 0, destinationZ)));
        unloaded.put("destinationChunkX", destinationChunkX);
        unloaded.put("destinationChunkZ", destinationChunkZ);
        unloaded.put("phoneTier", phoneTier);
        // 目的区块不在任何 WiFi 方块 3×3 覆盖内：TicketManager 不会给青春版重新加票。
        unloaded.put("wifiCoverRadius", WIFI_COVER_RADIUS);
        unloaded.put("destinationWifiCovered", destinationWifiCovered);
        unloaded.put("destinationWifiTicketFree", !destinationWifiCovered);
        unloaded.put("forcedAfterLoadObserved", true);
        unloaded.put("forcedReleased", destinationForcedReleased);
        unloaded.put("forcedAfterRelease", destinationForcedAfterRelease);
        unloaded.put("waitLimitTicks", UNLOAD_WAIT_TICKS);
        unloaded.put("firstBoundaryTicks", UNLOAD_FIRST_BOUNDARY_TICKS);
        evidence.put("unloaded", unloaded);

        Map<String, Object> reloadTicket = new LinkedHashMap<>();
        reloadTicket.put("addedAfterUnloadObserved", reloadTicketAddedAfterUnload);
        reloadTicket.put("addResult", reloadTicketAddResult);
        reloadTicket.put("held", reloadTicketHeld);
        reloadTicket.put("releaseResult", reloadTicketReleaseResult);
        reloadTicket.put("forcedAfterRelease", reloadTicketForcedAfterRelease);
        reloadTicket.put("addedAtUnloadTick", reloadTicketAddedAtTick);
        reloadTicket.put("releasedAtTick", reloadTicketReleasedAtTick);
        reloadTicket.put("restoreDistanceSqToPlayer", reloadTicketRestoreDistanceSq);
        reloadTicket.put("chunkX", destinationChunkX);
        reloadTicket.put("chunkZ", destinationChunkZ);
        reloadTicket.put("forcedChunksAtAdd", reloadTicketForcedChunksAtAdd);
        reloadTicket.put("forcedChunksAtRelease", reloadTicketForcedChunksAtRelease);
        reloadTicket.put("forcedChunksNow", forcedChunks(testLevel));
        reloadTicket.put("waitLimitTicks", RELOAD_WAIT_TICKS);
        reloadTicket.put("restoreWaitLimitTicks", RESTORE_WAIT_TICKS);
        evidence.put("reloadTicket", reloadTicket);

        Map<String, Object> control = new LinkedHashMap<>();
        control.put("selected", controlSelected);
        control.put("emptyAtSelection", controlChunkEmpty);
        control.put("entityCountAtSelection", controlEntityCount);
        control.put("wifiCoverRadius", WIFI_COVER_RADIUS);
        control.put("forcedReleased", controlForcedReleased);
        control.put("forcedAfterRelease", controlForcedAfterRelease);
        control.put("unloadedObserved", controlChunkUnloadedObserved);
        if (controlSelected) {
            control.put("chunkX", controlChunkX);
            control.put("chunkZ", controlChunkZ);
            control.put("position", position(new BlockPos(
                    (controlChunkX << 4) + 8, 0, (controlChunkZ << 4) + 8)));
            control.put("distanceToPlayerChunks", chunkDistance(controlChunkX, controlChunkZ));
            control.put("wifiCovered", testLevel != null
                    && WifiBlockRegistry.get(testLevel.getServer()).isCovered(
                    testLevel.dimension(), new ChunkPos(controlChunkX, controlChunkZ),
                    WIFI_COVER_RADIUS));
            control.put("forcedNow", testLevel != null
                    && isForced(testLevel, controlChunkX, controlChunkZ));
            control.put("cachedNow", testLevel != null
                    && testLevel.getChunkSource().hasChunk(controlChunkX, controlChunkZ));
            control.put("entityCountNow", testLevel == null ? -1
                    : entitiesInChunk(testLevel, controlChunkX, controlChunkZ));
        }
        control.put("candidates", CONTROL_CANDIDATES);
        evidence.put("control", control);
        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put("playerChunkX", playerChunkX);
        environment.put("playerChunkZ", playerChunkZ);
        environment.put("viewDistance", serverViewDistance);
        environment.put("simulationDistance", serverSimulationDistance);
        evidence.put("environment", environment);
        Map<String, Object> followControl = new LinkedHashMap<>();
        followControl.put("method", "EntityMaid.setNoAi(true)+setInSittingPose(true) before the "
                + "unload move; original values restored after reload or failure cleanup");
        followControl.put("captured", maidFollowStateCaptured);
        followControl.put("initialNoAi", maidInitialNoAi);
        followControl.put("initialSittingPose", maidInitialSittingPose);
        boolean applied = maidFollowStateCaptured && (maidFollowSuppressed || maidFollowRestored);
        followControl.put("appliedNoAi", applied);
        followControl.put("appliedSittingPose", applied);
        followControl.put("suppressedNow", maidFollowSuppressed);
        followControl.put("restored", maidFollowRestored);
        Boolean currentNoAi = testMaid == null || testMaid.isRemoved()
                ? null : testMaid.isNoAi();
        Boolean currentSittingPose = testMaid == null || testMaid.isRemoved()
                ? null : testMaid.isInSittingPose();
        followControl.put("currentNoAi", currentNoAi);
        followControl.put("currentSittingPose", currentSittingPose);
        followControl.put("restoredToInitial", maidFollowRestored
                && currentNoAi != null && currentNoAi == maidInitialNoAi
                && currentSittingPose != null && currentSittingPose == maidInitialSittingPose);
        followControl.put("originalUuidUnchanged", maidUuid != null && testMaid != null
                && maidUuid.equals(testMaid.getUUID()));
        evidence.put("maidFollowControl", followControl);
        evidence.put("samples", UNLOAD_SAMPLES);
        evidence.put("ticketSourceDistinguished",
                unloadObserved && chunkUnloadedObserved);
        evidence.put("ticketSourceNote",
                "FORCED ticket membership is read directly; non-forced retention can only be "
                        + "reported as cache/maid retention without a ticket-source API");
        evidence.put("observeWhileUnloaded", observeWhileUnloaded);
        Map<String, Object> restored = new LinkedHashMap<>();
        restored.put("entityPresent", testMaid != null && !testMaid.isRemoved());
        restored.put("sameUuid", maidUuid != null && testMaid != null
                && maidUuid.equals(testMaid.getUUID()));
        restored.put("stableIdUnchanged", testMaid instanceof StableIdProvider provider
                && stableId.equals(provider.getStableId()));
        restored.put("position", testMaid == null ? null : position(testMaid.blockPosition()));
        restored.put("loadedInLevel", testLevel != null && testMaid != null
                && testLevel.getEntity(maidUuid) == testMaid);
        restored.put("distanceSqToPlayer", reloadTicketRestoreDistanceSq);
        evidence.put("restored", restored);
        evidence.put("goalAfterRestore", goalAfterRestore);
        safeWriteJson(outputDirectory().resolve(UNLOAD_EVIDENCE), evidence);
    }

    private static void writeRestartReady() {
        Map<String, Object> handoff = new LinkedHashMap<>();
        handoff.put("schema", 1);
        handoff.put("profile", PROFILE);
        handoff.put("phase", PHASE_INITIAL);
        handoff.put("goalId", goalId);
        handoff.put("contract", goalContract);
        handoff.put("ownerUuid", ownerUuid);
        handoff.put("maidUuid", maidUuid.toString());
        handoff.put("stableId", stableId);
        handoff.put("dimension", dimension);
        handoff.put("maidPosition", position(testMaid == null ? originalPos : testMaid.blockPosition()));
        handoff.put("maidUnloadStatus", unloadStatus);
        if (inventoryGoalId != null && !inventoryGoalId.isBlank()
                && inventoryMaidUuid != null && !inventoryStableId.isBlank()) {
            handoff.put("inventoryGoalId", inventoryGoalId);
            handoff.put("inventoryMaidUuid", inventoryMaidUuid.toString());
            handoff.put("inventoryStableId", inventoryStableId);
            handoff.put("inventoryMaidPosition", inventoryMaid == null
                    ? null : position(inventoryMaid.blockPosition()));
            handoff.put("inventoryStartingCount", inventoryOriginalCount);
            handoff.put("inventoryExpectedDelivery", DELIVERY_EXPECTED_TOTAL);
            handoff.put("inventoryPlayerStartCount", deliveryPlayerStartCount);
            handoff.put("inventoryDeliveryStatus", deliveryStatus);
        }
        handoff.put("note", "goal persisted in the isolated save; restart must observe, not begin");
        safeWriteJson(outputDirectory().resolve(RESTART_READY), handoff);
    }

    // ------------------------------------------------------------------
    // restart：按存活实体 UUID 新建回调并读取既有恢复
    // ------------------------------------------------------------------

    private static void loadRestartHandoff(MinecraftServer server, ServerPlayer owner) {
        Path handoffPath = outputDirectory().resolve(RESTART_READY);
        if (!Files.isRegularFile(handoffPath)) {
            restartFailure = "restart_handoff_missing";
            return;
        }
        JsonObject handoff;
        try {
            handoff = parseObject(Files.readString(handoffPath, StandardCharsets.UTF_8));
        } catch (Throwable throwable) {
            restartFailure = "restart_handoff_unreadable";
            return;
        }
        if (handoff == null) {
            restartFailure = "restart_handoff_unreadable";
            return;
        }
        try {
            restartMaidUuid = UUID.fromString(string(handoff, "maidUuid", ""));
            restartStableId = string(handoff, "stableId", "");
            restartOwnerUuid = string(handoff, "ownerUuid", "");
            restartGoalId = string(handoff, "goalId", "");
            restartContract = object(handoff, "contract");
        } catch (Throwable throwable) {
            restartFailure = "restart_handoff_invalid";
            return;
        }
        if (restartContract == null || restartGoalId.isBlank() || restartStableId.isBlank()) {
            restartFailure = "restart_handoff_incomplete";
            return;
        }
        if (!owner.getUUID().toString().equals(restartOwnerUuid)) {
            restartFailure = "restart_owner_mismatch";
            return;
        }
        ResourceLocation location = ResourceLocation.tryParse(string(handoff, "dimension", ""));
        restartLevel = location == null ? null
                : server.getLevel(ResourceKey.create(Registries.DIMENSION, location));
        if (restartLevel == null) {
            restartFailure = "restart_dimension_missing";
            return;
        }
        JsonObject maidPosition = object(handoff, "maidPosition");
        if (maidPosition == null) {
            restartFailure = "restart_position_missing";
            return;
        }
        try {
            restartPos = new BlockPos(integer(maidPosition, "x", 0),
                    integer(maidPosition, "y", 0), integer(maidPosition, "z", 0));
        } catch (Throwable throwable) {
            restartFailure = "restart_position_invalid";
            return;
        }
        restartLevel.getChunk(restartPos.getX() >> 4, restartPos.getZ() >> 4);
        // 可选：同一存档中的真实领取目标回读上下文；缺失只让 verified-delivery 待验。
        String inventoryId = string(handoff, "inventoryGoalId", "");
        if (!inventoryId.isBlank()) {
            try {
                restartInventoryGoalId = inventoryId;
                restartInventoryStableId = string(handoff, "inventoryStableId", "");
                restartInventoryMaidUuid = UUID.fromString(
                        string(handoff, "inventoryMaidUuid", ""));
                restartInventoryStartingCount = integer(handoff, "inventoryStartingCount", -1);
                restartInventoryExpectedDelivery = integer(handoff, "inventoryExpectedDelivery", -1);
                restartInventoryPlayerStartCount = integer(handoff, "inventoryPlayerStartCount", -1);
                restartInitialDeliveryStatus = string(handoff, "inventoryDeliveryStatus", "");
                JsonObject inventoryPosition = object(handoff, "inventoryMaidPosition");
                if (inventoryPosition != null) {
                    restartInventoryPos = new BlockPos(integer(inventoryPosition, "x", 0),
                            integer(inventoryPosition, "y", 0),
                            integer(inventoryPosition, "z", 0));
                    restartLevel.getChunk(restartInventoryPos.getX() >> 4,
                            restartInventoryPos.getZ() >> 4);
                }
            } catch (Throwable throwable) {
                restartDeliveryStatus = "blocked";
                restartDeliveryReason = "delivery_handoff_invalid";
            }
        } else {
            restartDeliveryStatus = "blocked";
            restartDeliveryReason = "delivery_handoff_missing";
        }
        ownerUuid = restartOwnerUuid;
        stableId = restartStableId;
        goalId = restartGoalId;
        goalContract = restartContract;
        maidUuid = restartMaidUuid;
    }

    private static void tickRestartEntity(ServerPlayer owner) {
        if (!restartFailure.isBlank()) {
            finishRestartFailure(restartFailure);
            return;
        }
        if (restartLevel == null || restartMaidUuid == null) {
            finishRestartFailure("restart_context_missing");
            return;
        }
        var entity = restartLevel.getEntity(restartMaidUuid);
        if (!(entity instanceof EntityMaid maid) || maid.isRemoved() || !maid.isAlive()) {
            if (stageTicks % 40 == 0) {
                restartLevel.getChunk(restartPos.getX() >> 4, restartPos.getZ() >> 4);
            }
            if (stageTicks >= 240) {
                finishRestartFailure("maid_not_alive_after_restart");
            }
            return;
        }
        testMaid = maid;
        boolean stableIdMatches = maid instanceof StableIdProvider provider
                && restartStableId.equals(provider.getStableId());
        boolean phonePresent = PhoneHelper.hasPhone(maid);
        testCallback = newCallback(maid, owner);
        String observe = AgentGoalService.observe(testCallback);
        JsonObject observeJson = parseObject(observe);
        goalAfterRestore = observeJson;
        JsonObject observedGoal = observeJson != null && bool(observeJson, "ok")
                ? object(observeJson, "goal") : null;
        String observedGoalId = string(observedGoal, "id", "");
        JsonObject observedContract = object(observedGoal, "contract");
        String observedStatus = string(observedGoal, "status", "");
        boolean sameGoal = restartGoalId.equals(observedGoalId);
        boolean sameContract = restartContract.equals(observedContract);
        boolean active = "active".equals(observedStatus);
        boolean passed = sameGoal && sameContract && active && stableIdMatches && phonePresent;
        verifyRestartDelivery(owner);

        Map<String, Object> observeEvidence = new LinkedHashMap<>();
        observeEvidence.put("profile", PROFILE);
        observeEvidence.put("phase", PHASE_RESTART);
        observeEvidence.put("check", GOAL_RELOAD_CHECK);
        observeEvidence.put("newJvm", true);
        observeEvidence.put("beginCalled", false);
        observeEvidence.put("modelRequests", 0);
        observeEvidence.put("maidUuid", restartMaidUuid.toString());
        observeEvidence.put("stableId", restartStableId);
        observeEvidence.put("stableIdMatches", stableIdMatches);
        observeEvidence.put("phonePresent", phonePresent);
        observeEvidence.put("expectedGoalId", restartGoalId);
        observeEvidence.put("restartGoalId", observedGoalId);
        observeEvidence.put("sameGoal", sameGoal);
        observeEvidence.put("sameContract", sameContract);
        observeEvidence.put("restartGoalStatus", observedStatus);
        observeEvidence.put("contract", observedContract);
        observeEvidence.put("snapshot", observeJson);
        safeWriteJson(outputDirectory().resolve(RESTART_OBSERVE), observeEvidence);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("profile", PROFILE);
        result.put("phase", PHASE_RESTART);
        result.put("check", GOAL_RELOAD_CHECK);
        result.put("status", passed ? "passed" : "failed");
        result.put("reason", passed ? "" : "goal_not_reloaded_as_same_active_contract");
        result.put("initialGoalId", restartGoalId);
        result.put("restartGoalId", observedGoalId);
        result.put("sameGoal", sameGoal);
        result.put("initialContract", restartContract);
        result.put("restartContract", observedContract);
        result.put("sameContract", sameContract);
        result.put("restartGoalStatus", observedStatus);
        result.put("terminalGoal", !active);
        result.put("maidUuid", restartMaidUuid.toString());
        result.put("stableId", restartStableId);
        result.put("stableIdMatches", stableIdMatches);
        result.put("phonePresent", phonePresent);
        result.put("newJvm", true);
        result.put("beginCalled", false);
        result.put("modelRequests", 0);
        result.put("handoff", RESTART_READY);
        result.put("observe", RESTART_OBSERVE);
        result.put("verifiedDeliveryStatus", restartDeliveryStatus);
        result.put("verifiedDeliveryReason", restartDeliveryReason);
        safeWriteJson(outputDirectory().resolve(RESTART_RESULT), result);

        Map<String, Object> lifecycle = new LinkedHashMap<>();
        lifecycle.put("profile", PROFILE);
        lifecycle.put("phase", PHASE_RESTART);
        lifecycle.put("status", passed ? "passed" : "failed");
        lifecycle.put("reason", passed ? "" : "goal_reload_failed");
        lifecycle.put("goalReloadStatus", passed ? "passed" : "failed");
        lifecycle.put("goalId", observedGoalId);
        lifecycle.put("maidUuid", restartMaidUuid.toString());
        lifecycle.put("stableId", restartStableId);
        lifecycle.put("contract", observedContract);
        lifecycle.put("lifecycleModelRequests", 0);
        lifecycle.put("verifiedDeliveryStatus", restartDeliveryStatus);
        lifecycle.put("verifiedDeliveryReason", restartDeliveryReason);
        lifecycle.put("verifiedDeliveryReceiptTotal", restartDeliveryReceiptTotal);
        lifecycle.put("verifiedDeliveryReceiptEntries", restartDeliveryReceiptEntries);
        publishLifecycle(lifecycle);
    }

    /**
     * 新 JVM 用同一存档中的目标、所有者、女仆 UUID/stableId 回读持久收据与终态；
     * 只 observe，不 begin，也不重新领取。任一项核心证据缺失即保持待验。
     */
    private static void verifyRestartDelivery(ServerPlayer owner) {
        try {
            if ("blocked".equals(restartDeliveryStatus)
                    && !"not_run".equals(restartDeliveryReason)) {
                writeRestartDeliveryEvidence(null, null);
                return;
            }
            if (restartInventoryGoalId.isBlank() || restartInventoryMaidUuid == null
                    || restartInventoryStableId.isBlank() || restartInventoryPos == null) {
                restartDeliveryStatus = "blocked";
                restartDeliveryReason = "delivery_handoff_incomplete";
                writeRestartDeliveryEvidence(null, null);
                return;
            }
            restartLevel.getChunk(restartInventoryPos.getX() >> 4,
                    restartInventoryPos.getZ() >> 4);
            Entity entity = restartLevel.getEntity(restartInventoryMaidUuid);
            if (!(entity instanceof EntityMaid maid) || maid.isRemoved() || !maid.isAlive()) {
                restartDeliveryStatus = "blocked";
                restartDeliveryReason = "delivery_maid_not_alive_after_restart";
                writeRestartDeliveryEvidence(null, null);
                return;
            }
            boolean stableIdMatches = maid instanceof StableIdProvider provider
                    && restartInventoryStableId.equals(provider.getStableId());
            boolean phonePresent = PhoneHelper.hasPhone(maid);
            HuhuTalkChatCallback callback = newCallback(maid, owner,
                    restartInventoryStableId, INVENTORY_GOAL_REQUEST);
            JsonObject observeJson = parseObject(AgentGoalService.observe(callback));
            JsonObject goal = object(observeJson, "goal");
            restartDeliverySnapshot = observeJson;
            String observedGoalId = string(goal, "id", "");
            String observedStatus = string(goal, "status", "");
            restartDeliveryReceiptTotal = deliveryReceiptTotal(goal);
            restartDeliveryReceiptEntries = deliveryReceiptEntries(goal);
            restartMaidCount = inventoryStock(maid, Items.IRON_ORE);
            restartPlayerCount = playerStock(owner, Items.IRON_ORE);
            boolean sameGoal = restartInventoryGoalId.equals(observedGoalId);
            boolean completed = "completed".equals(observedStatus);
            boolean receiptsPersisted = restartDeliveryReceiptTotal
                    == restartInventoryExpectedDelivery && restartDeliveryReceiptEntries >= 1;
            boolean startingStockKept = restartMaidCount == restartInventoryStartingCount;
            boolean initialPassed = "passed".equals(restartInitialDeliveryStatus);
            boolean passed = initialPassed && stableIdMatches && phonePresent && sameGoal
                    && completed && receiptsPersisted && startingStockKept;
            restartDeliveryStatus = passed ? "passed" : "failed";
            if (!passed) {
                restartDeliveryReason = !initialPassed ? "initial_delivery_not_passed"
                        : !sameGoal ? "delivery_goal_id_changed"
                        : !completed ? "delivery_goal_not_completed"
                        : !receiptsPersisted ? "delivery_receipts_not_persisted"
                        : !startingStockKept ? "delivery_starting_stock_not_kept"
                        : "delivery_identity_mismatch";
            } else {
                restartDeliveryReason = "";
            }
            writeRestartDeliveryEvidence(observeJson, maid);
        } catch (Throwable throwable) {
            restartDeliveryStatus = "blocked";
            restartDeliveryReason = "driver_exception";
            writeRestartDeliveryEvidence(null, null);
        }
    }

    private static void writeRestartDeliveryEvidence(JsonObject observeJson, EntityMaid maid) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("profile", PROFILE);
        evidence.put("phase", PHASE_RESTART);
        evidence.put("check", DELIVERY_CHECK);
        evidence.put("status", restartDeliveryStatus);
        evidence.put("reason", restartDeliveryReason);
        evidence.put("newJvm", true);
        evidence.put("beginCalled", false);
        evidence.put("reclaimCalled", false);
        evidence.put("modelRequests", 0);
        evidence.put("goalId", restartInventoryGoalId);
        evidence.put("maidUuid", restartInventoryMaidUuid == null
                ? "" : restartInventoryMaidUuid.toString());
        evidence.put("stableId", restartInventoryStableId);
        evidence.put("initialDeliveryStatus", restartInitialDeliveryStatus);
        evidence.put("expectedReceiptTotal", restartInventoryExpectedDelivery);
        evidence.put("receiptTotal", restartDeliveryReceiptTotal);
        evidence.put("receiptEntryCount", restartDeliveryReceiptEntries);
        evidence.put("expectedStartingCount", restartInventoryStartingCount);
        evidence.put("actualMaidStock", restartMaidCount);
        evidence.put("actualPlayerStock", restartPlayerCount);
        evidence.put("playerStartingCount", restartInventoryPlayerStartCount);
        evidence.put("maidPresent", maid != null && !maid.isRemoved());
        evidence.put("maidPosition", maid == null ? null : position(maid.blockPosition()));
        evidence.put("observation", observeJson);
        safeWriteJson(outputDirectory().resolve(DELIVERY_RESTART_EVIDENCE), evidence);
    }

    private static void finishRestartFailure(String reason) {
        if (lifecycleDone) {
            return;
        }
        restartFailure = reason;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("profile", PROFILE);
        result.put("phase", PHASE_RESTART);
        result.put("check", GOAL_RELOAD_CHECK);
        result.put("status", "failed");
        result.put("reason", reason);
        result.put("initialGoalId", restartGoalId);
        result.put("restartGoalId", "");
        result.put("sameGoal", false);
        result.put("sameContract", false);
        result.put("newJvm", true);
        result.put("beginCalled", false);
        result.put("modelRequests", 0);
        result.put("maidUuid", restartMaidUuid == null ? "" : restartMaidUuid.toString());
        result.put("stableId", restartStableId);
        safeWriteJson(outputDirectory().resolve(RESTART_RESULT), result);
        Map<String, Object> lifecycle = new LinkedHashMap<>();
        lifecycle.put("profile", PROFILE);
        lifecycle.put("phase", PHASE_RESTART);
        lifecycle.put("status", "failed");
        lifecycle.put("reason", reason);
        lifecycle.put("goalReloadStatus", "failed");
        lifecycle.put("maidUuid", restartMaidUuid == null ? "" : restartMaidUuid.toString());
        lifecycle.put("stableId", restartStableId);
        lifecycle.put("lifecycleModelRequests", 0);
        lifecycle.put("verifiedDeliveryStatus", restartDeliveryStatus);
        lifecycle.put("verifiedDeliveryReason", restartDeliveryReason);
        publishLifecycle(lifecycle);
    }

    private static void publishLifecycle(Map<String, Object> lifecycle) {
        LIFECYCLE.set(lifecycle);
        lifecycleDone = true;
    }

    private static Map<String, Object> failureLifecycle(String reason) {
        Map<String, Object> lifecycle = new LinkedHashMap<>();
        lifecycle.put("profile", PROFILE);
        lifecycle.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        lifecycle.put("status", "failed");
        lifecycle.put("reason", reason);
        lifecycle.put("maidUnloadStatus", "blocked");
        lifecycle.put("goalReloadStatus", "failed");
        return lifecycle;
    }

    // ------------------------------------------------------------------
    // 回执与证据
    // ------------------------------------------------------------------

    private static void writeInitialReceipt(Map<String, Object> result,
                                            Map<String, Object> lifecycle) throws Exception {
        Path output = outputDirectory();
        Files.createDirectories(output);

        Map<String, Object> provider = new LinkedHashMap<>();
        provider.put("check", PROVIDER_CHECK);
        provider.put("requestCount", result.get("requestCount"));
        provider.put("status", result.get("status"));
        provider.put("success", result.get("success"));
        provider.put("site", SITE_ID);
        provider.put("model", MODEL);
        provider.put("toolsEnabled", false);
        provider.put("errorCode", result.getOrDefault("errorCode", -1));
        writeJson(output.resolve(PROVIDER_EVIDENCE), provider);
        writeBlockedEvidence(output);

        Map<String, Object> initialResult = new LinkedHashMap<>();
        initialResult.put("profile", PROFILE);
        initialResult.put("phase", PHASE_INITIAL);
        initialResult.put("provider", result);
        initialResult.put("lifecycle", lifecycle);
        writeJson(output.resolve(INITIAL_RESULT), initialResult);

        Map<String, Object> run = new LinkedHashMap<>(result);
        run.put("elapsedMs", startedNanos < 0L ? 0L
                : (System.nanoTime() - startedNanos) / 1_000_000L);
        writeJson(output.resolve(RUN_EVIDENCE), run);

        String unloadStatus = lifecycle == null ? "blocked"
                : String.valueOf(lifecycle.getOrDefault("maidUnloadStatus", "blocked"));
        boolean providerPassed = Boolean.TRUE.equals(result.get("success"));
        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put(PROVIDER_CHECK, check(providerPassed ? "passed" : "failed",
                PROVIDER_EVIDENCE));
        checks.put(MAID_UNLOAD_CHECK, check(unloadStatus,
                List.of(UNLOAD_EVIDENCE, INITIAL_GOAL_EVIDENCE)));
        checks.put(GOAL_RELOAD_CHECK, check("blocked", BLOCKED_EVIDENCE));
        checks.put(INVENTORY_CHECK, check(inventoryStatus, INVENTORY_EVIDENCE));
        // 真实领取在 initial 仅完成前半程；持久收据回读需要同存档新 JVM。
        String initialDeliveryCheck = "passed".equals(deliveryStatus) ? "blocked" : deliveryStatus;
        checks.put(DELIVERY_CHECK, check(initialDeliveryCheck,
                List.of(DELIVERY_EVIDENCE, INVENTORY_EVIDENCE)));
        VIDEO_PROGRESS.writeEvidence(output, checks);
        PRIVATE_REPORTS.writeEvidence(output, checks);
        PRIVATE_SELFIE.writeEvidence(output, checks);
        PRIVATE_SELFIE_TIMEOUT.writeEvidence(output, checks);
        for (String name : BLOCKED_CHECKS) {
            checks.put(name, check("blocked", BLOCKED_EVIDENCE));
        }

        Map<String, Object> acceptance = new LinkedHashMap<>();
        acceptance.put("schema", 1);
        acceptance.put("profile", PROFILE);
        // 驱动本身已走到收尾；各 check 的通过/阻塞/失败状态单独表达。
        acceptance.put("completed", true);
        acceptance.put("model", MODEL);
        acceptance.put("checks", checks);
        writeJson(output.resolve("acceptance.json"), acceptance);
    }

    private static void writeRestartReceipt(Map<String, Object> lifecycle) throws Exception {
        Path output = outputDirectory();
        Files.createDirectories(output);

        JsonObject initial = readObject(output.resolve(INITIAL_RESULT));
        JsonObject provider = object(initial, "provider");
        JsonObject initialLifecycle = object(initial, "lifecycle");
        boolean providerPassed = bool(provider, "success");
        String unloadStatus = string(initialLifecycle, "maidUnloadStatus", "blocked");
        JsonObject restart = readObject(output.resolve(RESTART_RESULT));
        String reloadStatus = string(restart, "status", "failed");
        JsonObject inventory = readObject(output.resolve(INVENTORY_EVIDENCE));
        String inventoryCheckStatus = string(inventory, "status", "blocked");
        JsonObject deliveryRestart = readObject(output.resolve(DELIVERY_RESTART_EVIDENCE));
        String deliveryCheckStatus = string(deliveryRestart, "status", "blocked");

        if (restart == null) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("profile", PROFILE);
            fallback.put("phase", PHASE_RESTART);
            fallback.put("check", GOAL_RELOAD_CHECK);
            fallback.put("status", "failed");
            fallback.put("reason", lifecycle == null ? "restart_timeout" : lifecycle.get("reason"));
            fallback.put("beginCalled", false);
            fallback.put("modelRequests", 0);
            writeJson(output.resolve(RESTART_RESULT), fallback);
        }
        writeBlockedEvidence(output);

        Map<String, Object> run = new LinkedHashMap<>();
        run.put("profile", PROFILE);
        run.put("phase", PHASE_RESTART);
        run.put("status", lifecycle == null ? "timeout" : lifecycle.get("status"));
        run.put("modelRequests", 0);
        run.put("elapsedMs", startedNanos < 0L ? 0L
                : (System.nanoTime() - startedNanos) / 1_000_000L);
        writeJson(output.resolve(RESTART_RUN_EVIDENCE), run);

        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put(PROVIDER_CHECK, check(providerPassed ? "passed" : "failed",
                PROVIDER_EVIDENCE));
        checks.put(MAID_UNLOAD_CHECK, check(unloadStatus,
                List.of(UNLOAD_EVIDENCE, INITIAL_GOAL_EVIDENCE)));
        checks.put(GOAL_RELOAD_CHECK, check(reloadStatus,
                List.of(RESTART_RESULT, RESTART_READY, RESTART_OBSERVE)));
        checks.put(INVENTORY_CHECK, check(inventoryCheckStatus, INVENTORY_EVIDENCE));
        checks.put(DELIVERY_CHECK, check(deliveryCheckStatus,
                List.of(DELIVERY_RESTART_EVIDENCE, DELIVERY_EVIDENCE, INVENTORY_EVIDENCE)));
        AgentVideoProgressAcceptance.readChecks(output, checks);
        AgentVideoProgressAcceptance.readRestartCheck(output, checks);
        for (String name : BLOCKED_CHECKS) {
            checks.put(name, check("blocked", BLOCKED_EVIDENCE));
        }

        Map<String, Object> acceptance = new LinkedHashMap<>();
        acceptance.put("schema", 1);
        acceptance.put("profile", PROFILE);
        acceptance.put("completed", true);
        acceptance.put("model", MODEL);
        acceptance.put("checks", checks);
        writeJson(output.resolve("acceptance.json"), acceptance);
    }

    private static void writeBlockedEvidence(Path output) throws Exception {
        Map<String, Object> blocked = new LinkedHashMap<>();
        blocked.put("profile", PROFILE);
        Map<String, Object> checks = new LinkedHashMap<>();
        for (String name : BLOCKED_CHECKS) {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("status", "blocked");
            check.put("reason", "not implemented in the controlled goal lifecycle step");
            checks.put(name, check);
        }
        blocked.put("checks", checks);
        blocked.put("evidence", List.of(PROVIDER_EVIDENCE, INITIAL_RESULT, UNLOAD_EVIDENCE));
        writeJson(output.resolve(BLOCKED_EVIDENCE), blocked);
    }

    private static void writeFailureReceipt(Throwable throwable) {
        try {
            Path output = outputDirectory();
            Files.createDirectories(output);
            if (RESTART) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("profile", PROFILE);
                result.put("phase", PHASE_RESTART);
                result.put("check", GOAL_RELOAD_CHECK);
                result.put("status", "failed");
                result.put("reason", "driver_exception");
                result.put("exceptionType", throwable.getClass().getName());
                result.put("modelRequests", 0);
                writeJson(output.resolve(RESTART_RESULT), result);
                writeRestartReceipt(null);
                return;
            }
            Map<String, Object> run = new LinkedHashMap<>();
            run.put("profile", PROFILE);
            run.put("phase", PHASE_INITIAL);
            run.put("status", "driver_exception");
            run.put("success", false);
            run.put("site", SITE_ID);
            run.put("model", MODEL);
            run.put("toolsEnabled", false);
            run.put("requestCount", REQUEST_COUNT.get());
            run.put("exceptionType", throwable.getClass().getName());
            writeJson(output.resolve(RUN_EVIDENCE), run);

            Map<String, Object> checks = new LinkedHashMap<>();
            checks.put(PROVIDER_CHECK, check("failed", RUN_EVIDENCE));
            checks.put(MAID_UNLOAD_CHECK, check("blocked", BLOCKED_EVIDENCE));
            checks.put(GOAL_RELOAD_CHECK, check("blocked", BLOCKED_EVIDENCE));
            checks.put(INVENTORY_CHECK, check("blocked", INVENTORY_EVIDENCE));
            checks.put(DELIVERY_CHECK, check("blocked", DELIVERY_EVIDENCE));
            for (String name : BLOCKED_CHECKS) {
                checks.put(name, check("blocked", BLOCKED_EVIDENCE));
            }
            Map<String, Object> acceptance = new LinkedHashMap<>();
            acceptance.put("schema", 1);
            acceptance.put("profile", PROFILE);
            acceptance.put("completed", true);
            acceptance.put("model", MODEL);
            acceptance.put("checks", checks);
            writeJson(output.resolve("acceptance.json"), acceptance);
        } catch (Throwable ignored) {
            // 输出目录不可写时已无落盘位置，客户端仍会在 finally 中退出。
        }
    }

    private static Map<String, Object> check(String status, String evidence) {
        return check(status, List.of(evidence));
    }

    private static Map<String, Object> check(String status, List<String> evidence) {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("status", status);
        check.put("evidence", evidence);
        return check;
    }

    private static Map<String, Object> maidIdentity(EntityMaid maid, ServerPlayer owner) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("uuid", maid.getUUID().toString());
        identity.put("stableId", stableId);
        identity.put("ownerUuid", owner.getUUID().toString());
        identity.put("persistent", maid.isPersistenceRequired());
        identity.put("phone", PhoneHelper.hasPhone(maid));
        identity.put("phoneTier", phoneTier);
        identity.put("llmSite", maid.getAiChatManager().llmSite);
        identity.put("llmSiteUsable", false);
        identity.put("dimension", maid.level().dimension().location().toString());
        identity.put("position", position(maid.blockPosition()));
        return identity;
    }

    private static Map<String, Object> position(BlockPos pos) {
        Map<String, Object> value = new LinkedHashMap<>();
        if (pos == null) {
            return value;
        }
        value.put("x", pos.getX());
        value.put("y", pos.getY());
        value.put("z", pos.getZ());
        return value;
    }

    private static boolean sameContract(JsonObject observed) {
        return goalContract != null && goalContract.equals(observed);
    }

    private static JsonObject object(JsonObject source, String name) {
        if (source == null) {
            return null;
        }
        JsonElement value = source.get(name);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static String string(JsonObject source, String name, String fallback) {
        if (source == null) {
            return fallback;
        }
        JsonElement value = source.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }

    private static boolean bool(JsonObject source, String name) {
        if (source == null) {
            return false;
        }
        JsonElement value = source.get(name);
        return value != null && value.isJsonPrimitive()
                && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    private static int integer(JsonObject source, String name, int fallback) {
        if (source == null) {
            return fallback;
        }
        JsonElement value = source.get(name);
        return value != null && value.isJsonPrimitive()
                && value.getAsJsonPrimitive().isNumber() ? value.getAsInt() : fallback;
    }

    private static JsonObject parseObject(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(value);
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static JsonObject readObject(Path path) {
        try {
            if (!Files.isRegularFile(path)) {
                return null;
            }
            return parseObject(Files.readString(path, StandardCharsets.UTF_8));
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static void safeWriteJson(Path path, Map<String, Object> value) {
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            writeJson(path, value);
        } catch (Throwable ignored) {
            // 证据写入失败由最终回执的缺失体现；不引入替代结果。
        }
    }

    private static void writeJson(Path path, Map<String, Object> value) throws Exception {
        Files.writeString(path, GSON.toJson(value), StandardCharsets.UTF_8);
    }

    private static boolean enabled() {
        String profile = System.getProperty(PROP_PROFILE, "");
        String output = System.getProperty(PROP_OUTPUT, "");
        return PROFILE.equals(profile) && output != null && !output.isBlank();
    }

    private static Path outputDirectory() {
        return Path.of(System.getProperty(PROP_OUTPUT));
    }
}
