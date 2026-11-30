package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.init.InitDataAttachment;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.core.agent.AgentGoal;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.init.MaidPhoneTier;
import com.huhutalk.network.C2SMaidChatPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

/** Measures one authenticated phone order in a newly generated survival world. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightIronAcceptanceDriver {
    private static final String PROFILE = "night-iron";
    static final String MODEL = "deepseek-v4-flash";
    private static final long SEED = 20261119L;
    private static final Difficulty DIFFICULTY = Difficulty.NORMAL;
    private static final BlockPos START = new BlockPos(10, 70, 40);
    private static final BlockPos OWNER_START = START.east(2);
    private static final int WATCH_SLOT = 0;
    private static final int WOOL_SLOT = 35;
    private static final List<String> STARTER_GIFTS = List.of("touhou_little_maid:smart_slab_init",
            "huhutalk:phone_smart", "huhutalk:phone_watch", "huhutalk:wifi_block");
    private static final String IRON = "minecraft:iron_ingot";
    private static final String MARKER = "【不限感知】";
    private static final String REQUEST = "请从这个世界采集和冶炼你的第一块铁锭（minecraft:iron_ingot，1个），留在你自己的背包里。";
    private static final List<String> CHECKS = List.of("start-inventory", "agent-actions", "first-iron");
    private static final List<Item> TOOLS = List.of(
            Items.WOODEN_PICKAXE, Items.WOODEN_SHOVEL, Items.WOODEN_HOE, Items.WOODEN_SWORD, Items.WOODEN_AXE);
    private static final Gson JSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
    private static final Gson JSON_LINE = new Gson();
    private static final String TRACE = "agent-timeline.jsonl";
    private static final String STARTUP_TRACE = "startup-timeline.jsonl";
    private static final String START_CONFIG = "start-config.json";
    private static final String JOIN_INVENTORY = "join-inventory";
    private static final ScheduledExecutorService STARTUP_WATCHDOG = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("night-iron-startup-watchdog").factory());

    private static volatile Run run;
    private static volatile boolean done;
    private static volatile StartupPhase startup;
    private static ScheduledFuture<?> startupTimeout;
    private static long startupStartedAt;
    private static MinecraftServer templateServer;
    private static final IronReturnAcceptanceDriver ironReturn = new IronReturnAcceptanceDriver();

    private enum StartupPhase {
        WAIT_TEMPLATE(180),
        DISCONNECT_TEMPLATE(45),
        WAIT_TEMPLATE_STOP(45),
        CREATE_NATURAL_WORLD(180),
        WAIT_NATURAL_JOIN(45),
        CHANGE_RETURN_WORLD(45),
        WAIT_RETURN_WORLD_STOP(45),
        SETUP_START_INVENTORY(60),
        READY(0);

        private final int timeoutSeconds;

        StartupPhase(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }
    }

    private NightIronAcceptanceDriver() {}

    private static boolean enabled() {
        return (PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile")) || ironReturn.enabled())
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    private static Path naturalWorld() {
        return expectedWorld().resolveSibling(worldName());
    }

    private static String worldName() {
        return ironReturn.enabled() ? ironReturn.worldName() : PROFILE;
    }

    @SubscribeEvent
    public static void onFirstFrame(RenderFrameEvent.Pre event) {
        if (!enabled() || startup != null || done) return;
        try {
            startupStartedAt = System.nanoTime();
            moveStartup(StartupPhase.WAIT_TEMPLATE);
            write(START_CONFIG, Map.of(
                    "templateWorld", expectedWorld().toString(), "naturalWorld", naturalWorld().toString(),
                    "seed", SEED, "difficulty", DIFFICULTY.getKey(), "gameMode", GameType.SURVIVAL.getName(),
                    "allowCommands", false, "worldPreset", "minecraft:normal", "maidStart", START.toShortString(),
                    "playerStart", OWNER_START.toShortString(),
                    "woodenTools", TOOLS.stream().map(NightIronAcceptanceDriver::itemId).toList()));
        } catch (IOException | RuntimeException failure) {
            finish(failure);
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var client = Minecraft.getInstance();
        if (done) {
            client.stop();
            return;
        }
        var phase = startup;
        if (phase == null) return;
        try {
            var server = client.getSingleplayerServer();
            switch (phase) {
                case WAIT_TEMPLATE -> {
                    if (client.player == null || client.level == null || client.getConnection() == null
                            || server == null || !world(server).equals(expectedWorld())) return;
                    requireNewWorldPath(client);
                    templateServer = server;
                    if (!moveStartup(StartupPhase.DISCONNECT_TEMPLATE)) return;
                    client.level.disconnect();
                    client.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                    client.setScreen(new TitleScreen());
                    moveStartup(StartupPhase.WAIT_TEMPLATE_STOP);
                }
                case WAIT_TEMPLATE_STOP -> {
                    if (!templateServer.isShutdown() || server != null || client.getConnection() != null
                            || client.level != null || client.player != null) return;
                    requireNewWorldPath(client);
                    if (!moveStartup(StartupPhase.CREATE_NATURAL_WORLD)) return;
                    createNaturalWorld(client);
                    if (done) return;
                    var naturalServer = client.getSingleplayerServer();
                    require(naturalServer != null && naturalServer != templateServer
                            && world(naturalServer).equals(naturalWorld()), "natural_world_launch_failed");
                    templateServer = null;
                    moveStartup(StartupPhase.WAIT_NATURAL_JOIN);
                }
                case WAIT_NATURAL_JOIN -> {
                    if (client.player == null || client.level == null || client.getConnection() == null
                            || server == null || !world(server).equals(naturalWorld())) return;
                    moveStartup(StartupPhase.SETUP_START_INVENTORY);
                }
                case READY -> {
                    Run current = run;
                    if (current != null && current.ready && !current.sent && client.player != null
                            && server == current.server && client.screen == null) {
                        PacketDistributor.sendToServer(new C2SMaidChatPacket(current.stableId, MARKER + REQUEST, false, false));
                        current.sent = true;
                    }
                    if (ironReturn.enabled() && current != null && server == current.server) ironReturn.clientTick(client, current);
                }
                case CHANGE_RETURN_WORLD -> {
                    templateServer = server;
                    client.level.disconnect();
                    client.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                    client.setScreen(new TitleScreen());
                    moveStartup(StartupPhase.WAIT_RETURN_WORLD_STOP);
                }
                case WAIT_RETURN_WORLD_STOP -> {
                    if (!templateServer.isShutdown() || server != null || client.getConnection() != null
                            || client.level != null || client.player != null) return;
                    templateServer = null;
                    moveStartup(StartupPhase.CREATE_NATURAL_WORLD);
                    if (ironReturn.reopening()) {
                        require(Files.isRegularFile(naturalWorld().resolve("level.dat")), "return_world_save_missing");
                        var title = new TitleScreen();
                        client.createWorldOpenFlows().openWorld(worldName(), () -> client.setScreen(title));
                    } else {
                        createNaturalWorld(client);
                    }
                    moveStartup(StartupPhase.WAIT_NATURAL_JOIN);
                }
                case DISCONNECT_TEMPLATE, CREATE_NATURAL_WORLD, SETUP_START_INVENTORY -> {
                    // These phases are owned by the in-progress client call or the server tick.
                }
            }
        } catch (IOException | RuntimeException failure) {
            finish(failure);
        }
    }

    private static void requireNewWorldPath(Minecraft client) {
        require(client.getLevelSource().getLevelPath(worldName()).toAbsolutePath().normalize().equals(naturalWorld())
                && !Files.exists(naturalWorld()), "natural_world_path_not_new_or_isolated");
    }

    private static void createNaturalWorld(Minecraft client) {
        requireNewWorldPath(client);
        var settings = new LevelSettings(worldName(), GameType.SURVIVAL, false, DIFFICULTY,
                false, new GameRules(), WorldDataConfiguration.DEFAULT);
        client.createWorldOpenFlows().createFreshLevel(worldName(), settings, new WorldOptions(SEED, true, false),
                WorldPresets::createNormalWorldDimensions, new TitleScreen());
    }

    static void advanceReturnWorld(boolean reopen) throws IOException {
        ironReturn.advanceWorld(reopen);
        if (!reopen) run = null;
        moveStartup(StartupPhase.CHANGE_RETURN_WORLD);
    }

    private static synchronized boolean moveStartup(StartupPhase next) throws IOException {
        if (done) return false;
        Files.createDirectories(output());
        Files.writeString(output().resolve(STARTUP_TRACE), JSON_LINE.toJson(Map.of(
                        "phase", next.name(), "timeoutSeconds", next.timeoutSeconds,
                        "elapsedMillis", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startupStartedAt)))
                        + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        startup = next;
        if (startupTimeout != null) startupTimeout.cancel(false);
        if (next != StartupPhase.READY) {
            startupTimeout = STARTUP_WATCHDOG.schedule(() -> startupTimedOut(next), next.timeoutSeconds, TimeUnit.SECONDS);
        }
        return true;
    }

    private static synchronized void startupTimedOut(StartupPhase expected) {
        if (done || startup != expected) return;
        // The render or server thread can still be inside a blocking Minecraft call.
        finish(new IllegalStateException("startup_timeout_" + expected.name()
                + " after " + expected.timeoutSeconds + " seconds"), null);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onServerTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        var phase = startup;
        if (!enabled() || done || (phase != StartupPhase.SETUP_START_INVENTORY && phase != StartupPhase.READY)
                || server.isDedicatedServer() || !world(server).equals(naturalWorld())
                || server.getPlayerList().getPlayers().size() != 1) return;
        var owner = server.getPlayerList().getPlayers().getFirst();
        try {
            if (run == null) run = new Run(server, owner);
            if (run.server != server) {
                if (!ironReturn.reopening() || !run.reconnect(server, owner)) return;
                moveStartup(StartupPhase.READY);
            }
            run.tick();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            if (done) return;
            if (run != null) {
                try {
                    run.saveInventories("end");
                } catch (IOException | RuntimeException persistenceFailure) {
                    failure.addSuppressed(persistenceFailure);
                }
            }
            finish(failure);
        }
    }

    static final class Run {
        MinecraftServer server;
        ServerLevel level;
        ServerPlayer owner;
        EntityMaid maid;
        final String stableId;
        private final int startTokens;
        private final Map<String, List<String>> passed = new LinkedHashMap<>();
        private final long setupDeadline = deadline(30);
        private long registrationDeadline;
        private long workDeadline;
        private long lastSample;
        private volatile boolean ready;
        private volatile boolean sent;
        AgentGoal goal;
        JsonObject trip;
        private JsonObject firstRejection;
        private Map<String, Object> previousSample;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            this.server = server;
            this.owner = owner;
            level = owner.serverLevel();
            verifyWorld();
            level.getChunkAt(START);
            requireDryStand(START);
            requireDryStand(OWNER_START);
            prepareOwnerInventory();
            owner.teleportTo(OWNER_START.getX() + .5, OWNER_START.getY(), OWNER_START.getZ() + .5);

            maid = new EntityMaid(level);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setPos(START.getX() + .5, START.getY(), START.getZ() + .5);
            maid.setCustomName(Component.literal("首铁验收女仆"));
            maid.setMaidBackpackType(new BigBackpack());
            var backpack = maid.getAvailableBackpackInv();
            require(maid.getMaidBackpackType() instanceof BigBackpack && backpack.getSlots() == 36,
                    "large_backpack_not_equipped");
            for (int slot = 0; slot < TOOLS.size(); slot++) {
                put(backpack, slot, new ItemStack(TOOLS.get(slot)));
            }
            put(backpack, WOOL_SLOT, new ItemStack(Items.WHITE_WOOL, 64));
            maid.getMaidBauble().setStackInSlot(WATCH_SLOT, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));

            var ai = maid.getAiChatManager();
            ai.llmSite = "deepseek";
            ai.llmModel = MODEL;
            ai.chatLanguage = "zh_cn";
            ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            require(ai.getLLMSite() instanceof LLMOpenAISite site && official(site) && MODEL.equals(ai.getLLMModel()),
                    "official_deepseek_flash_unavailable");
            require(level.addFreshEntity(maid), "maid_spawn_failed");
            stableId = MaidStableIdHelper.getOrCreateStableId(maid);
            require(stableId != null && !stableId.isBlank(), "maid_stable_id_missing");
            startTokens = tokens();
        }

        private boolean reconnect(MinecraftServer newServer, ServerPlayer newOwner) {
            require(owner.getUUID().equals(newOwner.getUUID()), "reloaded_player_identity_changed");
            ServerLevel newLevel = newOwner.serverLevel();
            if (!(newLevel.getEntity(maid.getUUID()) instanceof EntityMaid reloaded)) return false;
            require(reloaded != maid && stableId.equals(MaidStableIdHelper.getOrCreateStableId(reloaded)), "reloaded_maid_identity_changed");
            server = newServer;
            owner = newOwner;
            level = newLevel;
            maid = reloaded;
            return true;
        }

        private void prepareOwnerInventory() throws IOException {
            var inventory = owner.getInventory();
            var original = ownerSlots();
            var evidence = new CompoundTag();
            evidence.put("Inventory", inventory.save(new ListTag()));
            evidence.putUUID("Player", owner.getUUID());
            NbtIo.writeCompressed(evidence, output().resolve(JOIN_INVENTORY + ".nbt"));
            write(JOIN_INVENTORY + ".json", Map.of("player", owner.getUUID(), "tick", level.getGameTime(),
                    "worldSpawn", level.getSharedSpawnPos().toShortString(), "joinFeet", owner.blockPosition().toShortString(),
                    "items", original));
            for (var slot : original) {
                require(STARTER_GIFTS.contains(slot.stack().id()), "unexpected_join_item_" + slot.stack().id());
            }
            inventory.clearContent();
            require(inventory.isEmpty(), "starter_gift_cleanup_failed");
            owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        }

        boolean isDryStand(BlockPos feet) {
            var support = feet.below();
            var head = feet.above();
            return level.getBlockState(support).isFaceSturdy(level, support, Direction.UP)
                            && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                            && level.getBlockState(head).getCollisionShape(level, head).isEmpty()
                            && level.getFluidState(feet).isEmpty() && level.getFluidState(head).isEmpty();
        }

        private void requireDryStand(BlockPos feet) {
            require(isDryStand(feet), "unsuitable_natural_start_" + feet.toShortString());
        }

        void tick() throws IOException, ReflectiveOperationException {
            verifyWorld();
            require(owner.isAlive() && maid.isAlive() && !maid.isNoAi() && level.getEntity(maid.getUUID()) == maid,
                    "survival_actor_unavailable");
            if (!ready) {
                require(System.nanoTime() < setupDeadline, "start_not_grounded: maid=" + maid.blockPosition()
                        + " grounded=" + maid.onGround() + ", player=" + owner.blockPosition() + " grounded=" + owner.onGround());
                if (maid.onGround() && maid.blockPosition().equals(START)
                        && owner.onGround() && owner.blockPosition().equals(OWNER_START)) start();
                return;
            }

            var current = AgentGoal.class.cast(agentEntry(server, maid, "goals"));
            if (current != null && !ironReturn.reopening()) {
                require(goal == null || goal.id().equals(current.id()), "delegation_goal_replaced");
                goal = current;
                require(validOrder(), "wrong_delegation");
                Object live = agentEntry(server, maid, "materialRuns");
                if (live == null) {
                    trip = JsonObject.class.cast(agentEntry(server, maid, "materialReceipts"));
                } else {
                    var receipt = live.getClass().getDeclaredMethod("receipt");
                    receipt.setAccessible(true);
                    trip = JsonObject.class.cast(receipt.invoke(live));
                }
            }
            if (ironReturn.enabled() && ironReturn.reopening()) {
                ironReturn.serverTick(this);
                return;
            }
            sample();
            if (goal == null) {
                require(System.nanoTime() < registrationDeadline, "phone_delegation_not_registered");
                return;
            }
            require(System.nanoTime() < workDeadline, "first_iron_timeout");
            if (ironReturn.enabled()) {
                ironReturn.serverTick(this);
                return;
            }
            if (!goal.status().terminal()) return;
            require(goal.status() == AgentGoal.Status.COMPLETED, "goal_" + goal.status().jsonName() + ": " + goal.statusReason());
            if (!HuhuTalkChatCallback.isPhoneChatActive(maid)) complete();
        }

        private void verifyWorld() {
            require(owner.serverLevel() == level && level == server.overworld()
                            && world(server).equals(naturalWorld()) && level.getSeed() == SEED
                            && level.getDifficulty() == DIFFICULTY && owner.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                            && !server.getWorldData().isAllowCommands()
                            && level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator
                            && level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS),
                    "natural_survival_world_mismatch");
        }

        private void start() throws IOException {
            var backpack = maid.getAvailableBackpackInv();
            var occupied = slots(backpack);
            var ownerHand = owner.getMainHandItem();
            require(ownerSlots().size() == 1 && ownerHand.is(HuhuTalkItems.PHONE_SMART.get()) && ownerHand.getCount() == 1
                            && owner.getEnderChestInventory().isEmpty() && ownerIngots() == 0, "start_player_inventory_mismatch");
            var baubles = maid.getMaidBauble();
            var watch = baubles.getStackInSlot(WATCH_SLOT);
            require(slots(baubles).size() == 1 && watch.is(HuhuTalkItems.PHONE_WATCH.get()) && watch.getCount() == 1
                            && PhoneHelper.getPhoneTier(maid) == MaidPhoneTier.WATCH,
                    "start_maid_phone_watch_mismatch");
            require(maid.getMaidBackpackType() instanceof BigBackpack && backpack.getSlots() == 36
                            && occupied.size() == 6 && occupied.equals(slots(maid.getMaidInv())) && ingots() == 0,
                    "start_backpack_mismatch");
            for (var slot : EquipmentSlot.values()) {
                require(maid.getItemBySlot(slot).isEmpty(), "unexpected_start_maid_equipment_" + slot.getName());
            }
            for (int slot = 0; slot < TOOLS.size(); slot++) {
                var actual = backpack.getStackInSlot(slot);
                require(actual.is(TOOLS.get(slot)) && actual.getCount() == 1 && actual.getDamageValue() == 0,
                        "start_tool_mismatch_" + slot);
            }
            require(backpack.getStackInSlot(WOOL_SLOT).is(Items.WHITE_WOOL) && backpack.getStackInSlot(WOOL_SLOT).getCount() == 64,
                    "last_backpack_slot_unusable");
            saveInventories("start");
            Files.writeString(output().resolve(TRACE), "");
            synchronized (NightIronAcceptanceDriver.class) {
                if (!moveStartup(StartupPhase.READY)) return;
                passed.put("start-inventory", List.of("start-inventory.json", "start-inventory.nbt", START_CONFIG,
                        STARTUP_TRACE, JOIN_INVENTORY + ".json", JOIN_INVENTORY + ".nbt"));
                registrationDeadline = deadline(90);
                workDeadline = deadline(600);
                ready = true;
            }
        }

        private boolean validOrder() {
            var requirements = goal.contract().requirements();
            return goal.perceptionMode() == AgentGoal.PerceptionMode.UNLIMITED && REQUEST.equals(goal.requestText())
                    && owner.getUUID().equals(goal.ownerUuid()) && maid.getUUID().equals(goal.maidUuid())
                    && stableId.equals(goal.stableId()) && requirements.size() == 1
                    && IRON.equals(requirements.getFirst().itemId()) && requirements.getFirst().count() == 1
                    && goal.deliveries().isEmpty();
        }

        private void sample() throws IOException {
            long now = level.getGameTime();
            var state = new LinkedHashMap<String, Object>();
            state.put("sent", sent);
            state.put("goal", goal == null ? null : goal.id());
            state.put("status", goal == null ? null : goal.status().jsonName());
            state.put("reason", goal == null ? null : goal.statusReason());
            state.put("position", maid.blockPosition().toShortString());
            state.put("grounded", maid.onGround());
            state.put("navigationDone", maid.getNavigation().isDone());
            var target = maid.getNavigation().getTargetPos();
            state.put("navigationTarget", target == null ? null : target.toShortString());
            state.put("mainHand", stack(maid.getMainHandItem()));
            state.put("backpack", slots(maid.getAvailableBackpackInv()));
            state.put("supplierTokens", tokens() - startTokens);
            state.put("trip", trip);
            if (!state.equals(previousSample) || now - lastSample >= 100) {
                previousSample = new LinkedHashMap<>(state);
                lastSample = now;
                state.put("tick", now);
                Files.writeString(output().resolve(TRACE), JSON_LINE.toJson(state) + "\n", StandardOpenOption.APPEND);
                if (firstRejection == null && trip != null && trip.has("production")) {
                    var production = trip.getAsJsonObject("production");
                    if (!production.get("last_rejection").getAsString().isBlank()) {
                        firstRejection = JSON_LINE.toJsonTree(state).getAsJsonObject();
                        write("first-production-rejection.json", firstRejection);
                    }
                }
            }
        }

        void verifyProduction() throws IOException {
            require(trip != null && goal.id().equals(trip.get("goal_id").getAsString()) && trip.has("production"),
                    "production_receipt_missing");
            var production = trip.getAsJsonObject("production");
            var harvests = production.getAsJsonObject("last_harvests");
            require(provenPickup(harvests, "log") > 0 && provenPickup(harvests, "stone") > 0
                            && provenPickup(harvests, "ore") > 0 && production.get("crafts").getAsInt() >= 4,
                    "harvest_or_crafting_evidence_missing");
            var evidence = goal.completionEvidence();
            require(evidence.size() == 1 && IRON.equals(evidence.getFirst().itemId())
                            && evidence.getFirst().startCount() == 0 && evidence.getFirst().currentCount() == 1
                            && evidence.getFirst().confirmed() == 1 && evidence.getFirst().delivered() == 0,
                    "goal_completion_inventory_mismatch");
            require(production.has("furnace"), "furnace_receipt_missing");
            var furnace = production.getAsJsonObject("furnace");
            require("smelted".equals(furnace.get("status").getAsString()) && goal.id().equals(furnace.get("goal_id").getAsString())
                            && IRON.equals(furnace.get("item").getAsString())
                            && provenPickup(production, "furnace") == 1 && tokens() > startTokens,
                    "vanilla_furnace_or_live_provider_evidence_missing");
            write("agent-actions.json", Map.of("request", MARKER + REQUEST, "trip", trip, "provider", usage()));
        }

        private void complete() throws IOException {
            saveInventories("end");
            verifyProduction();
            passed.put("agent-actions", List.of("agent-actions.json", TRACE));
            require(ingots() == 1 && ownerIngots() == 0, "first_ingot_not_retained_in_maid_backpack");
            var data = readNbt(naturalWorld().resolve("data/huhutalk_agent_goals.dat")).getCompound("data");
            var diskGoal = data.getList("goals", Tag.TAG_COMPOUND).stream().map(CompoundTag.class::cast)
                    .filter(tag -> goal.id().equals(tag.getString("id"))).findFirst().orElseThrow();
            require("completed".equals(diskGoal.getString("status")) && "unlimited".equals(diskGoal.getString("perception_mode")),
                    "persisted_goal_mismatch");
            NbtIo.writeCompressed(diskGoal, output().resolve("first-iron-goal.nbt"));
            passed.put("first-iron", List.of("end-inventory.json", "end-inventory.nbt", "first-iron-goal.nbt"));
            finish(null);
        }

        void saveInventories(String phase) throws IOException {
            require(server.saveEverything(true, true, false), "world_save_failed");
            var diskWorld = readNbt(naturalWorld().resolve("level.dat")).getCompound("Data");
            var generation = diskWorld.getCompound("WorldGenSettings");
            require(generation.getLong("seed") == SEED && generation.getBoolean("generate_features")
                            && !generation.getBoolean("bonus_chest") && !diskWorld.getBoolean("allowCommands")
                            && diskWorld.getInt("GameType") == GameType.SURVIVAL.getId()
                            && diskWorld.getByte("Difficulty") == DIFFICULTY.getId(), "persisted_world_settings_mismatch");
            var diskOwner = readNbt(server.getWorldPath(LevelResource.PLAYER_DATA_DIR)
                    .resolve(owner.getUUID() + ".dat"));
            var ownerInventory = owner.getInventory().save(new ListTag());
            var host = diskWorld.getCompound("Player");
            require(ownerInventory.equals(diskOwner.getList("Inventory", Tag.TAG_COMPOUND)), "persisted_player_inventory_mismatch");
            require(host.hasUUID("UUID") && owner.getUUID().equals(host.getUUID("UUID"))
                            && ownerInventory.equals(host.getList("Inventory", Tag.TAG_COMPOUND))
                            && host.getInt("SelectedItemSlot") == owner.getInventory().selected,
                    "persisted_integrated_host_inventory_mismatch");
            var diskMaid = readMaid();
            var liveMaid = maid.saveWithoutId(new CompoundTag());
            var selected = new CompoundTag();
            for (String key : List.of("UUID", EntityMaid.MAID_BACKPACK_TYPE, EntityMaid.MAID_INVENTORY_TAG,
                    EntityMaid.MAID_BAUBLE_INVENTORY_TAG, EntityMaid.MAID_HIDE_INVENTORY_TAG,
                    EntityMaid.MAID_TASK_INVENTORY_TAG, "HandItems", "ArmorItems")) {
                require(diskMaid.contains(key) && diskMaid.get(key).equals(liveMaid.get(key)),
                        "persisted_maid_inventory_mismatch_" + key);
                selected.put(key, diskMaid.get(key).copy());
            }
            require(BigBackpack.ID.toString().equals(selected.getString(EntityMaid.MAID_BACKPACK_TYPE)),
                    "persisted_large_backpack_missing");
            if (phase.equals("start")) {
                require(selected.getCompound(EntityMaid.MAID_HIDE_INVENTORY_TAG).getList("Items", Tag.TAG_COMPOUND).isEmpty()
                                && selected.getCompound(EntityMaid.MAID_TASK_INVENTORY_TAG).getList("Items", Tag.TAG_COMPOUND).isEmpty(),
                        "unexpected_start_auxiliary_maid_inventory");
            }
            var evidence = new CompoundTag();
            evidence.put("Maid", selected);
            evidence.put("PlayerInventory", diskOwner.getList("Inventory", Tag.TAG_COMPOUND));
            evidence.put("IntegratedHostInventory", host.getList("Inventory", Tag.TAG_COMPOUND));
            evidence.putInt("SelectedItemSlot", host.getInt("SelectedItemSlot"));
            evidence.putLong("Seed", generation.getLong("seed"));
            evidence.putByte("Difficulty", diskWorld.getByte("Difficulty"));
            String name = phase + "-inventory";
            Files.createDirectories(output());
            NbtIo.writeCompressed(evidence, output().resolve(name + ".nbt"));

            var backpack = maid.getAvailableBackpackInv();
            var equipment = new LinkedHashMap<String, Stack>();
            for (var slot : EquipmentSlot.values()) equipment.put(slot.getName(), stack(maid.getItemBySlot(slot)));
            var facts = new LinkedHashMap<String, Object>();
            facts.put("seed", SEED);
            facts.put("difficulty", level.getDifficulty().getKey());
            facts.put("gameMode", owner.gameMode.getGameModeForPlayer().getName());
            facts.put("world", world(server).toString());
            facts.put("generator", level.getChunkSource().getGenerator().getClass().getName());
            facts.put("allowCommands", server.getWorldData().isAllowCommands());
            facts.put("tick", level.getGameTime());
            facts.put("maid", maid.getUUID());
            facts.put("maidFeet", maid.blockPosition().toShortString());
            facts.put("maidGrounded", maid.onGround());
            facts.put("owner", owner.getUUID());
            facts.put("ownerFeet", owner.blockPosition().toShortString());
            facts.put("ownerGrounded", owner.onGround());
            facts.put("worldSpawn", level.getSharedSpawnPos().toShortString());
            facts.put("backpackType", maid.getMaidBackpackType().getId().toString());
            facts.put("backpackItem", itemId(maid.getMaidBackpackType().getItem()));
            facts.put("backpackSlots", backpack.getSlots());
            facts.put("slotLimits", java.util.stream.IntStream.range(0, backpack.getSlots()).map(backpack::getSlotLimit).toArray());
            facts.put("backpackContents", slots(backpack));
            facts.put("equipment", equipment);
            facts.put("baubles", slots(maid.getMaidBauble()));
            facts.put("playerInventory", ownerSlots());
            facts.put("maidBackpackIngots", ingots());
            facts.put("playerIngots", ownerIngots());
            if (phase.equals("start")) {
                var tools = new ArrayList<Slot>();
                for (int slot = 0; slot < TOOLS.size(); slot++) {
                    tools.add(new Slot(slot, stack(backpack.getStackInSlot(slot))));
                }
                facts.put("startingEquipment", Map.of(
                        "maidCommunicationAccessory", Map.of("location", "maid.baubles", "slot",
                                new Slot(WATCH_SLOT, stack(maid.getMaidBauble().getStackInSlot(WATCH_SLOT)))),
                        "playerCommunicationPhone", Map.of("location", "player.mainHand", "slot",
                                new Slot(owner.getInventory().selected, stack(owner.getMainHandItem()))),
                        "maidProductionBackpack", Map.of("location", "maid.backpack", "id",
                                itemId(maid.getMaidBackpackType().getItem())),
                        "maidProductionTools", Map.of("location", "maid.backpack", "slots", tools),
                        "maidProductionSupply", Map.of("location", "maid.backpack", "slot",
                                new Slot(WOOL_SLOT, stack(backpack.getStackInSlot(WOOL_SLOT))))));
            }
            facts.put("provider", usage());
            write(name + ".json", facts);
        }

        private List<Slot> ownerSlots() {
            var inventory = owner.getInventory();
            var occupied = new ArrayList<Slot>();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                var item = inventory.getItem(i);
                if (!item.isEmpty()) occupied.add(new Slot(i, stack(item)));
            }
            return occupied;
        }

        private CompoundTag readMaid() throws IOException {
            var chunk = maid.chunkPosition();
            var directory = naturalWorld().resolve("entities");
            var regionPath = directory.resolve("r." + chunk.getRegionX() + "." + chunk.getRegionZ() + ".mca");
            require(Files.isRegularFile(regionPath), "saved_maid_region_missing");
            var storage = new RegionStorageInfo(worldName(), level.dimension(), "entities");
            try (var region = new RegionFile(storage, regionPath, directory, false);
                 var input = region.getChunkDataInputStream(chunk)) {
                require(input != null, "saved_maid_chunk_missing");
                return NbtIo.read(input, NbtAccounter.unlimitedHeap()).getList("Entities", Tag.TAG_COMPOUND).stream()
                        .map(CompoundTag.class::cast).filter(tag -> tag.hasUUID("UUID") && maid.getUUID().equals(tag.getUUID("UUID")))
                        .findFirst().orElseThrow(() -> new IllegalStateException("saved_maid_uuid_missing"));
            }
        }

        int tokens() {
            return owner.getData(InitDataAttachment.CHAT_TOKENS).get();
        }

        Map<String, Object> usage() {
            int end = tokens();
            return Map.of("site", "deepseek", "host", "api.deepseek.com", "model", MODEL,
                    "source", "TLM player attachment sums provider usage.total_tokens",
                    "start", startTokens, "end", end, "reportedTotalTokens", end - startTokens);
        }

        int ownerIngots() {
            return owner.getInventory().countItem(Items.IRON_INGOT);
        }

        int ingots() {
            var backpack = maid.getAvailableBackpackInv();
            int total = 0;
            for (int slot = 0; slot < backpack.getSlots(); slot++) {
                var item = backpack.getStackInSlot(slot);
                if (item.is(Items.IRON_INGOT)) total += item.getCount();
            }
            return total;
        }
    }

    private static Object agentEntry(MinecraftServer server, EntityMaid maid, String name) throws ReflectiveOperationException {
        var servers = Map.class.cast(field(AgentGoalService.class, "SERVERS").get(null));
        Object state;
        synchronized (servers) {
            state = servers.get(server);
        }
        if (state == null) return null;
        synchronized (state) {
            return Map.class.cast(field(state.getClass(), name).get(state)).get(maid.getUUID());
        }
    }

    static Field field(Class<?> type, String name) throws NoSuchFieldException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static int provenPickup(JsonObject receipt, String action) {
        if (!receipt.has(action)) return 0;
        return receipt.getAsJsonObject(action).getAsJsonObject("pickup").get("proven_items").getAsInt();
    }

    private record Stack(String id, int count, int damage, int maxDamage) {}
    private record Slot(int index, Stack stack) {}

    private static String itemId(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static Stack stack(ItemStack item) {
        return new Stack(itemId(item.getItem()), item.getCount(), item.getDamageValue(), item.getMaxDamage());
    }

    private static List<Slot> slots(IItemHandler handler) {
        var slots = new ArrayList<Slot>();
        for (int index = 0; index < handler.getSlots(); index++) {
            var stack = handler.getStackInSlot(index);
            if (!stack.isEmpty()) slots.add(new Slot(index, stack(stack)));
        }
        return slots;
    }

    private static void put(IItemHandler handler, int index, ItemStack item) {
        require(handler.insertItem(index, item, false).isEmpty(), "start_slot_rejected_" + index);
    }

    private static CompoundTag readNbt(Path path) throws IOException {
        return NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
    }

    static Path output() {
        return ironReturn.enabled() ? ironReturn.output() : Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    static void write(String file, Object value) throws IOException {
        Files.createDirectories(output());
        Files.writeString(output().resolve(file), JSON.toJson(value));
    }

    private static long deadline(int seconds) {
        return System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
    }

    static synchronized void finish(Throwable failure) {
        finish(failure, run);
    }

    private static synchronized void finish(Throwable failure, Run current) {
        if (done) return;
        try {
            var checks = new LinkedHashMap<String, Object>();
            if (failure != null) {
                HuhuTalk.LOGGER.error("Night iron fixture failed", failure);
                var data = new LinkedHashMap<String, Object>();
                data.put("reason", failure.toString());
                data.put("startupPhase", startup == null ? null : startup.name());
                data.put("setupComplete", current != null && current.ready);
                data.put("sent", current != null && current.sent);
                if (current != null) {
                    data.put("goalStatus", current.goal == null ? null : current.goal.status().jsonName());
                    data.put("goalReason", current.goal == null ? null : current.goal.statusReason());
                    data.put("firstProductionRejection", current.firstRejection);
                    data.put("productionReceipt", current.trip);
                    data.put("maidFeet", current.maid.blockPosition().toShortString());
                    data.put("maidBackpackIngots", current.ingots());
                    data.put("supplierUsage", current.usage());
                }
                var errors = new ArrayList<String>();
                for (var suppressed : failure.getSuppressed()) errors.add(suppressed.toString());
                data.put("persistenceErrors", errors);
                write("failure.json", data);
            }
            if (ironReturn.enabled()) {
                ironReturn.finish(failure);
                return;
            }
            for (String check : CHECKS) {
                var files = current == null ? null : current.passed.get(check);
                checks.put(check, files == null ? Map.of("status", "failed", "evidence", List.of("failure.json"))
                        : Map.of("status", "passed", "evidence", files));
            }
            write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "model", MODEL, "checks", checks,
                    "completed", failure == null && current != null && current.passed.size() == CHECKS.size()));
        } catch (IOException error) {
            HuhuTalk.LOGGER.error("Could not write night iron evidence", error);
        } finally {
            done = true;
            if (startupTimeout != null) startupTimeout.cancel(false);
            STARTUP_WATCHDOG.shutdown();
        }
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
