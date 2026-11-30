package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.social.WorldFactData;
import com.huhutalk.core.social.WorldFactData.Kind;
import com.huhutalk.core.social.WorldFactData.Knowledge;
import com.huhutalk.core.social.WorldFactData.KnownFact;
import com.huhutalk.core.social.WorldFactData.WitnessEvidence;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightEventSourcesAcceptanceDriver {
    private static final String PROFILE = "night-event-sources";
    private static final List<String> CHECKS = List.of("advancement-source", "death-source", "away-return");
    private static final ResourceLocation ADVANCEMENT = ResourceLocation.withDefaultNamespace("adventure/sleep_in_bed");
    private static final String CRITERION = "slept_in_bed";
    private static final ResourceLocation REMOTE_ADVANCEMENT = ResourceLocation.withDefaultNamespace("story/mine_stone");
    private static final String REMOTE_CRITERION = "get_stone";
    private static final int SAMPLE_TICKS = 200;
    private static final int DAY_TICKS = 24_000;
    private static final int SPRINT_TICKS = DAY_TICKS + 3 * SAMPLE_TICKS;
    private static final String SAVE_FILE = "huhutalk_world_facts.dat";
    private static final WorldPolicy OFF = new WorldPolicy(Activity.OFF, 0, true, true, Interaction.OFF);
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static UUID witnessId;
    private static UUID homeMaidId;
    private static volatile Run run;
    private static volatile boolean done;

    private NightEventSourcesAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onJoin(EntityJoinLevelEvent event) {
        if (enabled() && event.getLevel() instanceof ServerLevel level
                && !level.getServer().isDedicatedServer() && world(level.getServer()).equals(expectedWorld())
                && event.getEntity() instanceof EntityMaid maid && !maid.getUUID().equals(witnessId)
                && !maid.getUUID().equals(homeMaidId)) {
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
            if (run == null && owner.isAlive() && !owner.isChangingDimension()) run = new Run(server, owner);
            if (run != null) run.tick(server, owner);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Night event sources fixture failed", failure);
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
        var current = run;
        if (current == null) return;
        try {
            current.clientTick(mc);
        } catch (IOException | RuntimeException failure) {
            current.clientFailure = failure.toString();
            HuhuTalk.LOGGER.error("Night event sources client fixture failed", failure);
        }
    }

    private enum Phase { INCIDENTS, RESPAWN, HOME, DEPART, AWAY, RETURN, REOPEN }

    private static final class Run {
        final Path root;
        final MinecraftServer original;
        final ServerPlayer originalPlayer;
        final UUID ownerId;
        final BlockPos home;
        final BlockPos away;
        final EntityMaid witness;
        final EntityMaid homeMaid;
        final String homeStableId;
        final String homeAnchor;
        final Map<String, Object> advancement = new LinkedHashMap<>();
        final Map<String, Object> death = new LinkedHashMap<>();
        final Map<String, Object> travel = new LinkedHashMap<>();
        volatile Phase phase;
        volatile long deadline;
        volatile boolean respawnSent;
        volatile boolean reopenedClient;
        volatile String clientFailure;
        boolean disconnected;
        boolean openIssued;
        boolean advancementConfirmed;
        boolean deathConfirmed;
        boolean travelConfirmed;
        UUID episode;
        long firstAway;
        KnownFact longAbsence;
        Map<String, List<KnownFact>> beforeReopen;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            original = server;
            originalPlayer = owner;
            ownerId = owner.getUUID();
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && owner.serverLevel() == server.overworld(),
                    "isolated_world_mismatch");
            AIConfig.LLM_ENABLED.set(false);
            SpaceService.socialPolicy(server).setWorld(OFF);
            require(readRequests(root).isEmpty(), "unexpected_initial_model_reservations");
            server.setDifficulty(Difficulty.PEACEFUL, true);
            server.getGameRules().getRule(GameRules.RULE_KEEPINVENTORY).set(true, server);
            server.getGameRules().getRule(GameRules.RULE_DO_IMMEDIATE_RESPAWN).set(false, server);
            owner.setGameMode(GameType.SURVIVAL);
            var level = owner.serverLevel();
            var origin = owner.blockPosition();
            home = origin.atY(Math.min(level.getMaxBuildHeight() - 8, Math.max(95, origin.getY() + 10)));
            away = home.east(48);
            platform(level, home, 4);
            platform(level, away, 1);
            teleport(owner, home);
            owner.setRespawnPosition(level.dimension(), home, owner.getYRot(), true, false);
            witness = spawn(level, owner, "Event witness", home.west(2), true);
            homeMaid = spawn(level, owner, "Home observer", home.east(2), false);
            stay(homeMaid, home);
            if (!(homeMaid instanceof StableIdProvider identity) || identity.getStableId() == null) {
                throw new IllegalStateException("home_observer_missing_stable_id");
            }
            homeStableId = identity.getStableId();
            homeAnchor = Objects.requireNonNull(MaidSpacePublishing.observedHome(homeMaid));
            travel.put("initialInputs", observationInputs(server, owner));
            require(snapshot(owner, witness, homeMaid).values().stream().allMatch(List::isEmpty), "initial_facts");
            move(Phase.INCIDENTS, 20);
        }

        void move(Phase next, int seconds) {
            deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
            phase = next;
        }

        void tick(MinecraftServer server, ServerPlayer owner) throws IOException {
            require(clientFailure == null, "client_" + clientFailure);
            require(System.nanoTime() < deadline, phase == Phase.HOME ? "timeout_home_sample" : "timeout_" + phase);
            require(owner.getUUID().equals(ownerId) && (phase == Phase.REOPEN || server == original), "fixture_owner");
            switch (phase) {
                case INCIDENTS -> incidents(server, owner);
                case RESPAWN -> {
                    if (owner == originalPlayer || !owner.isAlive() || owner.isChangingDimension()) return;
                    require(respawnSent && owner.connection == originalPlayer.connection, "respawn_connection");
                    require(owner.serverLevel() == server.overworld() && owner.blockPosition().distSqr(home) <= 4,
                            "respawn_location");
                    death.put("afterRespawn", snapshot(owner, witness, homeMaid));
                    require(death.get("afterRespawn").equals(death.get("afterDeath")), "respawn_changed_knowledge");
                    death.put("sameConnectionAfterRespawn", true);
                    deathConfirmed = true;
                    travel.put("respawnInputs", observationInputs(server, owner));
                    move(Phase.HOME, 25);
                }
                case HOME -> {
                    long now = server.overworld().getGameTime();
                    if (now % SAMPLE_TICKS != 0) return;
                    travel.put("jointHomePollInputs", observationInputs(server, owner));
                    var watch = findHomeWatch(server);
                    if (watch == null || watch.getLong("at") != now) return;
                    require(!watch.hasUUID("episode") && owner.isAlive()
                            && !MaidSpacePublishing.isOutsideObservedHome(owner, homeAnchor), "invalid_joint_home_sample");
                    travel.put("jointHomeSampleTick", now);
                    teleport(owner, away);
                    move(Phase.DEPART, 25);
                }
                case DEPART -> {
                    long now = server.overworld().getGameTime();
                    if (now % SAMPLE_TICKS != 0) return;
                    var watch = homeWatch(server);
                    require(watch.hasUUID("episode") && watch.getLong("duration") == 0 && watch.getLong("at") == now,
                            "missing_first_away_sample");
                    episode = watch.getUUID("episode");
                    firstAway = now;
                    travel.put("firstAwaySampleTick", now);
                    travel.put("episode", episode);
                    remoteAdvancement(server, owner);
                    travel.put("acceleration", Map.of("method", "vanilla server tick sprint",
                            "requestedTicks", SPRINT_TICKS, "sampleInterval", SAMPLE_TICKS, "threshold", DAY_TICKS));
                    require(!server.tickRateManager().isSprinting(), "unexpected_existing_sprint");
                    server.tickRateManager().requestGameToSprint(SPRINT_TICKS);
                    move(Phase.AWAY, 250);
                }
                case AWAY -> awayTick(server, owner);
                case RETURN -> returnTick(server, owner);
                case REOPEN -> {
                    if (reopenedClient && server != original) verifyReopen(server, owner);
                }
            }
        }

        void incidents(MinecraftServer server, ServerPlayer owner) {
            var holder = Objects.requireNonNull(server.getAdvancements().get(ADVANCEMENT));
            require(holder.value().display().orElseThrow().shouldShowToast(), "advancement_has_no_toast");
            owner.getAdvancements().revoke(holder, CRITERION);
            require(!owner.getAdvancements().getOrStartProgress(holder).isDone(), "advancement_still_complete");
            follow(witness, owner);
            var expected = incidentSource(owner, ADVANCEMENT);
            require(owner.getAdvancements().award(holder, CRITERION)
                    && owner.getAdvancements().getOrStartProgress(holder).isDone(), "advancement_not_awarded");
            verifyWitness(WorldFactData.knownFacts(owner, witness), Kind.ADVANCEMENT, expected);
            var first = snapshot(owner, witness, homeMaid);
            require(first.get("homeObserver").isEmpty(), "advancement_leaked");
            advancement.put("expectedSource", expected);
            advancement.put("displayed", true);
            advancement.put("firstAward", first);

            // Switch who is accompanying, then grant the same advancement again.
            stay(witness, home);
            follow(homeMaid, owner);
            require(owner.getAdvancements().revoke(holder, CRITERION)
                    && owner.getAdvancements().award(holder, CRITERION), "duplicate_advancement_not_awarded");
            var duplicate = snapshot(owner, witness, homeMaid);
            advancement.put("reawardWithSwitchedWitness", duplicate);
            require(first.equals(duplicate), "advancement_duplicate_changed_audience_or_id");
            advancementConfirmed = true;

            follow(witness, owner);
            stay(homeMaid, home);
            require(owner.isAlive() && owner.serverLevel() == server.overworld(), "death_fixture_player_not_alive");
            var deathSource = incidentSource(owner, DamageTypes.GENERIC_KILL.location());
            owner.kill();
            require(owner.isDeadOrDying() && owner.getHealth() == 0
                    && server.getPlayerList().getPlayer(ownerId) == owner, "player_not_killed_in_place");
            var afterDeath = snapshot(owner, witness, homeMaid);
            verifyWitness(afterDeath.get("witness"), Kind.DEATH, deathSource);
            require(afterDeath.get("homeObserver").isEmpty(), "death_details_leaked");
            death.put("expectedSource", deathSource);
            death.put("afterDeath", afterDeath);
            death.put("healthAtDeath", owner.getHealth());
            move(Phase.RESPAWN, 25);
        }

        Map<String, Object> observationInputs(MinecraftServer server, ServerPlayer owner) throws IOException {
            var inputs = new LinkedHashMap<String, Object>();
            inputs.put("tick", server.overworld().getGameTime());
            inputs.put("ownerId", ownerId);
            inputs.put("ownerMatchesMaid", ownerId.equals(homeMaid.getOwnerUUID()));
            inputs.put("ownerIsCurrentPlayer", server.getPlayerList().getPlayer(ownerId) == owner);
            inputs.put("ownerAlive", owner.isAlive());
            inputs.put("ownerSpectator", owner.isSpectator());
            inputs.put("ownerReplacedAfterDeath", owner != originalPlayer);
            inputs.put("maidEligible", MaidSpacePublishing.isEligible(homeMaid));
            inputs.put("maidStableId", homeStableId);
            inputs.put("maidHomeMode", homeMaid.isHomeModeEnable());
            inputs.put("maidNoAi", homeMaid.isNoAi());
            inputs.put("maidHasPhone", MaidSpacePublishing.hasPhone(homeMaid));
            inputs.put("expectedHome", homeAnchor);
            inputs.put("observedHome", MaidSpacePublishing.observedHome(homeMaid));
            inputs.put("tlmLlmEnabled", AIConfig.LLM_ENABLED.get());
            inputs.put("worldPolicy", SpaceService.socialPolicy(server).world());
            return inputs;
        }

        void remoteAdvancement(MinecraftServer server, ServerPlayer owner) {
            require(MaidSpacePublishing.isOutsideObservedHome(owner, homeAnchor), "remote_event_not_away");
            var before = snapshot(owner, witness, homeMaid);
            var holder = Objects.requireNonNull(server.getAdvancements().get(REMOTE_ADVANCEMENT));
            owner.getAdvancements().revoke(holder, REMOTE_CRITERION);
            var source = incidentSource(owner, REMOTE_ADVANCEMENT);
            require(owner.getAdvancements().award(holder, REMOTE_CRITERION)
                    && owner.getAdvancements().getOrStartProgress(holder).isDone(), "remote_advancement_not_awarded");
            var facts = WorldFactData.get(server).save(new CompoundTag(), server.registryAccess())
                    .getList("facts", Tag.TAG_COMPOUND);
            boolean recorded = false;
            for (var element : facts) {
                if (element instanceof CompoundTag entry && entry.getString("subject").equals(REMOTE_ADVANCEMENT.toString())
                        && entry.getUUID("owner").equals(ownerId) && entry.getLong("at") == firstAway) {
                    require(entry.getList("audience", Tag.TAG_INT_ARRAY).isEmpty(), "remote_advancement_has_audience");
                    recorded = true;
                }
            }
            require(recorded, "remote_advancement_not_recorded");
            var after = snapshot(owner, witness, homeMaid);
            require(before.equals(after), "remote_advancement_leaked");
            travel.put("remoteAdvancement", Map.of("source", source, "knowledgeAfter", after));
        }

        void awayTick(MinecraftServer server, ServerPlayer owner) {
            long now = server.overworld().getGameTime();
            long elapsed = now - firstAway;
            if (elapsed != DAY_TICKS - SAMPLE_TICKS && elapsed != DAY_TICKS
                    && elapsed != DAY_TICKS + 2L * SAMPLE_TICKS) return;
            require(owner.isAlive() && owner.blockPosition().distSqr(away) <= 4
                    && MaidSpacePublishing.isOutsideObservedHome(owner, homeAnchor), "owner_moved_during_away_sprint");
            var watch = homeWatch(server);
            require(watch.getUUID("episode").equals(episode) && watch.getLong("duration") == elapsed
                    && watch.getLong("at") == now, "away_samples_discontinuous");
            var facts = snapshot(owner, witness, homeMaid);
            var homeFacts = facts.get("homeObserver");
            if (elapsed < DAY_TICKS) {
                require(homeFacts.isEmpty(), "absence_reported_before_threshold");
                travel.put("beforeThresholdTick", now);
                travel.put("beforeThreshold", facts);
            } else if (elapsed == DAY_TICKS) {
                require(homeFacts.size() == 1, "missing_or_duplicate_long_absence");
                longAbsence = verifyDuration(homeFacts, Kind.LONG_ABSENCE, DAY_TICKS);
                travel.put("thresholdTick", now);
                travel.put("atThreshold", facts);
            } else {
                require(homeFacts.equals(List.of(longAbsence)), "absence_duplicated_before_return");
                travel.put("beforeReturn", facts);
                teleport(owner, home);
                move(Phase.RETURN, 25);
            }
        }

        void returnTick(MinecraftServer server, ServerPlayer owner) throws IOException {
            long now = server.overworld().getGameTime();
            if (now % SAMPLE_TICKS != 0) return;
            var facts = snapshot(owner, witness, homeMaid);
            var homeFacts = facts.get("homeObserver");
            var returned = verifyDuration(homeFacts, Kind.RETURN_HOME, DAY_TICKS + 2L * SAMPLE_TICKS);
            require(homeFacts.equals(List.of(longAbsence, returned)) && !returned.id().equals(longAbsence.id())
                    && facts.get("witness").stream().noneMatch(fact ->
                    fact.kind() == Kind.LONG_ABSENCE || fact.kind() == Kind.RETURN_HOME), "wrong_travel_audience");
            var watch = homeWatch(server);
            require(!watch.hasUUID("episode") && watch.getLong("at") == now, "return_did_not_reset_observation");
            require(owner.blockPosition().distSqr(home) <= 4
                    && !MaidSpacePublishing.isOutsideObservedHome(owner, homeAnchor), "owner_not_back_home");
            travel.put("returnSampleTick", now);
            travel.put("lastAwaySampleTick", firstAway + returned.observedAwayTicks());
            travel.put("afterReturn", facts);
            beforeReopen = facts;
            require(server.saveEverything(true, true, false), "world_save_failed");
            Files.createDirectories(output());
            var saved = output().resolve(SAVE_FILE);
            Files.copy(root.resolve("data").resolve(SAVE_FILE), saved, StandardCopyOption.REPLACE_EXISTING);
            var ledger = NbtIo.readCompressed(saved, NbtAccounter.unlimitedHeap()).getCompound("data");
            verifySavedTravelFact(ledger, longAbsence, firstAway + DAY_TICKS);
            verifySavedTravelFact(ledger, returned, now);
            travel.put("savedEpisode", episode);
            move(Phase.REOPEN, 100);
        }

        void verifySavedTravelFact(CompoundTag ledger, KnownFact fact, long tick) {
            var entries = ledger.getList("facts", Tag.TAG_COMPOUND);
            for (int i = 0; i < entries.size(); i++) {
                var entry = entries.getCompound(i);
                if (!fact.id().equals(entry.getUUID("id"))) continue;
                var audience = entry.getList("audience", Tag.TAG_INT_ARRAY);
                require(entry.getUUID("episode").equals(episode) && entry.getUUID("owner").equals(ownerId)
                        && entry.getString("kind").equals(fact.kind().name()) && entry.getLong("at") == tick
                        && entry.getLong("duration") == fact.observedAwayTicks()
                        && audience.size() == 1 && homeMaidId.equals(NbtUtils.loadUUID(audience.getFirst()))
                        && !entry.contains("subject") && !entry.contains("position"), "saved_travel_fact_mismatch");
                return;
            }
            throw new IllegalStateException("saved_travel_fact_missing_" + fact.kind());
        }

        CompoundTag homeWatch(MinecraftServer server) {
            return Objects.requireNonNull(findHomeWatch(server), "home_sample_missing");
        }

        CompoundTag findHomeWatch(MinecraftServer server) {
            var ledger = WorldFactData.get(server).save(new CompoundTag(), server.registryAccess());
            var homes = ledger.getList("homes", Tag.TAG_COMPOUND);
            for (int i = 0; i < homes.size(); i++) {
                var watch = homes.getCompound(i);
                if (homeMaidId.equals(watch.getUUID("maid")) && ownerId.equals(watch.getUUID("owner"))) {
                    require(homeAnchor.equals(watch.getString("anchor")), "home_anchor_changed");
                    return watch;
                }
            }
            return null;
        }

        void clientTick(Minecraft mc) throws IOException {
            if (phase == Phase.RESPAWN && !respawnSent && mc.player != null && mc.screen instanceof DeathScreen) {
                respawnSent = true;
                mc.player.respawn();
                mc.setScreen(null);
            }
            if (phase != Phase.REOPEN || clientFailure != null) return;
            if (!disconnected) {
                require(mc.getSingleplayerServer() == original && mc.level != null
                        && mc.getLevelSource().getLevelPath(root.getFileName().toString()).toRealPath().equals(root),
                        "reopen_path_mismatch");
                mc.level.disconnect();
                mc.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                mc.setScreen(new TitleScreen());
                disconnected = true;
            }
            if (!openIssued && mc.getConnection() == null && mc.level == null && !original.isRunning()) {
                openIssued = true;
                mc.createWorldOpenFlows().openWorld(root.getFileName().toString(),
                        () -> clientFailure = "reopen_callback_failed");
            }
            reopenedClient = mc.player != null && mc.level != null && mc.getConnection() != null
                    && mc.getSingleplayerServer() != null && mc.getSingleplayerServer() != original;
            if (clientFailure != null || System.nanoTime() >= deadline) {
                finish(clientFailure == null ? "timeout_reopening_world" : clientFailure);
            }
        }

        void verifyReopen(MinecraftServer server, ServerPlayer owner) throws IOException {
            require(world(server).toRealPath().equals(root) && !original.isRunning(), "reopened_world_mismatch");
            var level = owner.serverLevel();
            if (!(level.getEntity(witnessId) instanceof EntityMaid loadedWitness)
                    || !(level.getEntity(homeMaidId) instanceof EntityMaid loadedHome)) return;
            require(loadedHome != homeMaid && loadedHome instanceof StableIdProvider identity
                    && homeStableId.equals(identity.getStableId()), "home_observer_identity_changed_after_reopen");
            var after = snapshot(owner, loadedWitness, loadedHome);
            travel.put("afterReopen", after);
            travel.put("newIntegratedServer", true);
            require(after.equals(beforeReopen), "saved_knowledge_changed");
            require(!AIConfig.LLM_ENABLED.get() && SpaceService.socialPolicy(server).world().equals(OFF)
                    && readRequests(root).isEmpty(), "model_gate_or_reservation");
            travel.put("modelAudit", Map.of("tlmLlmEnabled", false, "socialActivity", Activity.OFF, "reservations", 0));
            travelConfirmed = true;
            finish(null);
        }
    }

    private static EntityMaid spawn(ServerLevel level, ServerPlayer owner, String name, BlockPos pos, boolean witness) {
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.setNoAi(true);
        maid.setCustomName(Component.literal(name));
        maid.setModelId("geckolib:winefox");
        maid.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        MaidStableIdHelper.getOrCreateStableId(maid);
        if (witness) witnessId = maid.getUUID();
        else homeMaidId = maid.getUUID();
        require(level.addFreshEntity(maid), "fixture_maid_not_spawned");
        return maid;
    }

    private static void stay(EntityMaid maid, BlockPos home) {
        maid.setOrderedToSit(true);
        maid.setHomeModeEnable(true);
        maid.getSchedulePos().setHomeModeEnable(maid, home);
        maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
    }

    private static void follow(EntityMaid maid, ServerPlayer owner) {
        maid.setOrderedToSit(false);
        maid.setHomeModeEnable(false);
        maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(new EntityTracker(owner, false), 1, 2));
        require(AgentGoalService.isFollowingOwner(maid) && maid.hasLineOfSight(owner), "witness_not_accompanying");
    }

    private static void platform(ServerLevel level, BlockPos pos, int radius) {
        for (var floor : BlockPos.betweenClosed(pos.offset(-radius, -1, -radius), pos.offset(radius, -1, radius))) {
            level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(floor.above(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(floor.above(2), Blocks.AIR.defaultBlockState());
        }
    }

    private static void teleport(ServerPlayer owner, BlockPos target) {
        owner.teleportTo(target.getX() + 0.5, target.getY(), target.getZ() + 0.5);
        owner.setDeltaMovement(0, 0, 0);
        owner.fallDistance = 0;
    }

    private static WitnessEvidence incidentSource(ServerPlayer owner, ResourceLocation subject) {
        return new WitnessEvidence(owner.serverLevel().getServer().overworld().getGameTime(),
                owner.serverLevel().dimension().location(), owner.blockPosition(), subject);
    }

    private static void verifyWitness(List<KnownFact> facts, Kind kind, WitnessEvidence source) {
        var fact = only(facts, kind);
        require(fact.knowledge() == Knowledge.WITNESSED && fact.observedAwayTicks() == 0
                && source.equals(fact.evidence()), "incorrect_witness_source_" + kind);
    }

    private static KnownFact verifyDuration(List<KnownFact> facts, Kind kind, long duration) {
        var fact = only(facts, kind);
        require(fact.knowledge() == Knowledge.DURATION_ONLY && fact.evidence() == null
                && fact.observedAwayTicks() == duration, "incorrect_duration_projection_" + kind);
        return fact;
    }

    private static KnownFact only(List<KnownFact> facts, Kind kind) {
        var matches = facts.stream().filter(fact -> fact.kind() == kind).toList();
        require(matches.size() == 1, "expected_single_fact_" + kind);
        return matches.getFirst();
    }

    private static Map<String, List<KnownFact>> snapshot(ServerPlayer owner, EntityMaid witness, EntityMaid homeMaid) {
        return Map.of("witness", WorldFactData.knownFacts(owner, witness),
                "homeObserver", WorldFactData.knownFacts(owner, homeMaid));
    }

    private static synchronized void finish(String failure) {
        if (done) return;
        try {
            var current = run;
            List<Map<String, Object>> details = current == null ? List.of(Map.of(), Map.of(), Map.of())
                    : List.of(current.advancement, current.death, current.travel);
            boolean[] passed = current == null ? new boolean[3]
                    : new boolean[]{current.advancementConfirmed, current.deathConfirmed, current.travelConfirmed};
            var checks = new LinkedHashMap<String, Object>();
            for (int i = 0; i < CHECKS.size(); i++) {
                var id = CHECKS.get(i);
                var file = id + ".json";
                var evidence = new LinkedHashMap<String, Object>(details.get(i));
                evidence.put("status", passed[i] ? "passed" : "failed");
                if (!passed[i]) evidence.put("failure", failure);
                evidence.put("witnessId", witnessId);
                evidence.put("homeObserverId", homeMaidId);
                write(file, evidence);
                checks.put(id, Map.of("status", passed[i] ? "passed" : "failed",
                        "evidence", i == 2 && Files.isRegularFile(output().resolve(SAVE_FILE))
                                ? List.of(file, SAVE_FILE) : List.of(file)));
            }
            var report = new LinkedHashMap<String, Object>();
            report.put("schema", 1);
            report.put("profile", PROFILE);
            report.put("completed", true);
            report.put("checks", checks);
            report.put("failure", failure);
            write("acceptance.json", report);
        } catch (IOException | RuntimeException error) {
            HuhuTalk.LOGGER.error("Could not write night event sources evidence", error);
        } finally {
            done = true;
        }
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    private static void write(String name, Object value) throws IOException {
        Files.createDirectories(output());
        Path temp = Files.createTempFile(output(), ".night-event-sources-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(value));
            Files.move(temp, output().resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void require(boolean condition, String code) {
        if (!condition) throw new IllegalStateException(code);
    }
}
