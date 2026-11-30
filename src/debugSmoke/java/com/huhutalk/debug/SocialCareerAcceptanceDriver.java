package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.api.event.MaidWirelessIOEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.MaidSchedule;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskNormalFarm;
import com.github.tartaricacid.touhoulittlemaid.init.InitItems;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.social.MaidLifeFacts.Batch;
import com.huhutalk.core.social.MaidLifeFacts.Inventory;
import com.huhutalk.core.social.MaidLifeFacts.Reason;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidStorageTasks.Todo;
import com.huhutalk.core.social.SocialPersona;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Request;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.space.SpaceStore;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.items.ItemStackHandler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.epochDay;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialCareerAcceptanceDriver {
    private static final String PROFILE = "social-career";
    static final String MODEL = "deepseek-v4-flash";
    static final String NAME = "酒狐";
    static final String SETTING = "酒狐嘴硬，念旧，不爱直说。";
    static final String LANGUAGE = "zh_cn";
    private static final String WORK = "work-transition";
    private static final String FARM = "farm-yield";
    private static final String BLOCKED = "blocked-storage";
    private static final String ISOLATION = "pending-isolation";
    static final String WHEAT = "minecraft:wheat";
    private static final String SETTINGS_IMAGE = "social-preferences.png";
    private static final List<String> CHECKS = List.of(WORK, FARM, BLOCKED, ISOLATION);
    private static final int POLL = 200;
    private static final int MAX_REQUESTS = 5;
    private static final long COOLDOWN = Duration.ofHours(6).toMillis();
    private static final long TIMEOUT = Duration.ofSeconds(85).toNanos();
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();

    private enum Step { PASTURE, FIELD, PERSONA, TRANSITION, PREFERENCES, YIELD, BLOCK_PRIVATE,
        REJECTED, MIXED, RESTORE_PRIVATE, NOTICE, RESAMPLE, UNBLOCK }
    private record ModelInput(long clock, String instruction, String userInput) {}
    private record ClientAction(String maidId, List<Setting> settings, boolean screenshot,
                                CompletableFuture<List<Receipt>> result) {}
    private record Setting(Field field, int value) {}
    private record ClientHistory(UUID owner, Map<UUID, List<String>> messages) {}
    private record Counts(int requests, long posts, long archive, long client) {}

    private static Run run;
    private static volatile boolean stop;
    private static volatile boolean languageReady;
    private static volatile Throwable clientFailure;
    private static boolean languageStarted;
    private static volatile Scope clientScope;
    private static volatile ClientHistory clientHistory;
    private static volatile ClientAction clientAction;
    private static ClientAction handledAction;
    private static CompletableFuture<List<Receipt>> screenshotReceipts;
    private static IPhonePage settingsPage;
    private static volatile Map<String, Object> screenshotMetadata;

    private SocialCareerAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (enabled() && event.getLevel() instanceof ServerLevel level && event.getEntity() instanceof EntityMaid maid
                && !level.getServer().isDedicatedServer() && world(level.getServer()).equals(expectedWorld())
                && (run == null || run.maid != maid)) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onExport(MaidWirelessIOEvent.MaidToChest event) {
        if (run != null && event.getMaid() == run.maid && !event.isCanceled()) run.exportAttempts++;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Pre event) {
        if (!enabled() || stop) return;
        var server = event.getServer();
        if (server.isDedicatedServer() || !world(server).equals(expectedWorld())) return;
        var players = server.getPlayerList().getPlayers();
        if (players.size() != 1) return;
        try {
            var failure = clientFailure;
            if (failure != null) throw new FixtureFailure("client_error_" + failure.getClass().getSimpleName());
            if (!languageReady) return;
            if (run == null) run = new Run(server, players.getFirst());
            run.tick();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            // Provider or file exceptions may contain host inputs. Only persist fixture codes and exception types.
            String code = failure instanceof FixtureFailure ? failure.getMessage() : failure.getClass().getSimpleName();
            try {
                if (run == null) fatal(code);
                else run.abort(code);
            } catch (IOException | RuntimeException writeFailure) {
                HuhuTalk.LOGGER.error("Social career fixture evidence write failed ({})", writeFailure.getClass().getSimpleName());
            } finally {
                stop = true;
            }
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (stop) {
            mc.stop();
            return;
        }
        if (!languageStarted) {
            languageStarted = true;
            var languages = mc.getLanguageManager();
            if (LANGUAGE.equals(languages.getSelected())) languageReady = true;
            else {
                languages.setSelected(LANGUAGE);
                mc.reloadResourcePacks().whenComplete((unused, failure) -> {
                    clientFailure = failure;
                    languageReady = failure == null;
                });
            }
        }
        var scope = clientScope;
        if (scope == null || mc.player == null || !scope.owner().equals(mc.player.getUUID())) return;
        var messages = new LinkedHashMap<UUID, List<String>>();
        for (var entry : ChatHistoryStorage.getMessages(scope.maidId())) {
            if (entry.outingId() != null) messages.computeIfAbsent(entry.outingId(), ignored -> new ArrayList<>())
                    .add(entry.text());
        }
        clientHistory = new ClientHistory(mc.player.getUUID(), messages);

        var action = clientAction;
        if (action != null && action != handledAction) {
            handledAction = action;
            var session = SocialSettingsClient.Session.current();
            var responses = new ArrayList<Receipt>();
            CompletableFuture<List<Receipt>> chain = CompletableFuture.completedFuture(responses);
            for (var setting : action.settings()) {
                chain = chain.thenCompose(previous -> SocialSettingsClient.request(session, action.maidId(),
                        setting.field(), setting.value()).thenApply(reply -> {
                            require(reply.status() == com.huhutalk.network.SocialSettingsPayloads.Status.OK,
                                    "settings_reply_" + reply.status());
                            previous.add(reply);
                            return previous;
                        }));
            }
            if (action.screenshot()) screenshotReceipts = chain;
            else chain.whenComplete((replies, error) -> {
                if (error == null) action.result().complete(replies);
                else action.result().completeExceptionally(error);
            });
        }
        if (screenshotReceipts != null && screenshotReceipts.isDone() && settingsPage == null) {
            try {
                screenshotReceipts.join();
                var type = Class.forName("com.huhutalk.phone.pages.SocialSettingsPage").asSubclass(IPhonePage.class);
                var constructor = type.getDeclaredConstructor(String.class, String.class);
                constructor.setAccessible(true);
                settingsPage = constructor.newInstance(scope.maidId(), NAME);
                if (!PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
                PhoneOverlay.pushPage(settingsPage);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                handledAction.result().completeExceptionally(failure);
                screenshotReceipts = null;
            }
        }
    }

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Post event) {
        if (!enabled() || settingsPage == null || screenshotReceipts == null) return;
        try {
            if (PhoneOverlay.getCurrentPage() != settingsPage || !MaidSpacePrivacyAcceptanceDriver.settled()) return;
            var field = settingsPage.getClass().getDeclaredField("snapshot");
            field.setAccessible(true);
            var value = field.get(settingsPage);
            if (!(value instanceof com.huhutalk.network.SocialSettingsPayloads.Snapshot snapshot)) return;
            require(snapshot.preferences().sharing() == 1 && snapshot.preferences().outlet() == 1,
                    "settings_page_readback_mismatch");
            var mc = Minecraft.getInstance();
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                require(image != null, "settings_screenshot_unavailable");
                image.writeToFile(output(SETTINGS_IMAGE));
                screenshotMetadata = Map.of("width", image.getWidth(), "height", image.getHeight(),
                        "guiScale", mc.getWindow().getGuiScale(), "pageReadback", snapshot);
            }
            handledAction.result().complete(screenshotReceipts.join());
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            handledAction.result().completeExceptionally(failure);
        }
        screenshotReceipts = null;
    }

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer owner;
        final ServerLevel level;
        final Path root;
        final EntityMaid maid;
        final Scope scope;
        final SocialPolicyStore policy;
        final SpaceStore space;
        final SpaceSubject viewer;
        final SpaceSubject subject;
        final BlockPos crop;
        final BlockPos chestPos;
        final Map<String, Object> checks = new LinkedHashMap<>();
        final Map<String, Object> evidence = new LinkedHashMap<>();
        final List<ModelInput> inputs = new ArrayList<>();
        final long clockBase = Math.multiplyExact(epochDay(), Duration.ofDays(1).toMillis()) + Duration.ofHours(1).toMillis();
        long clock = clockBase;
        Step step = Step.PASTURE;
        String check = WORK;
        long started = System.nanoTime();
        int samples;
        int exportAttempts;
        int blockedAttempts;
        int dispatchCount;
        Batch workBatch;
        Batch harvestBatch;
        Batch mixedBatch;
        Todo todo;
        ChestBlockEntity chest;
        Counts baseline;
        long stockBeforeExport;
        long stockAtUnblock;
        long newWheat;
        CompletableFuture<List<Receipt>> settings;
        Map<String, Object> blockedEvidence;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException, ReflectiveOperationException {
            this.server = server;
            this.owner = owner;
            level = owner.serverLevel();
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && level == server.overworld(), "isolated_world_mismatch");
            policy = SpaceService.socialPolicy(server);
            limit(0);
            require(readRequests(root).isEmpty(), "template_has_social_requests");
            for (var loadedLevel : server.getAllLevels()) {
                for (var entity : loadedLevel.getAllEntities()) require(!(entity instanceof EntityMaid), "template_maid_loaded");
            }
            installProbes();
            server.setDifficulty(Difficulty.PEACEFUL, true);
            level.setDayTime(6_000);
            require(owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                    || owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone_unavailable");

            var center = preparePlatform(owner);
            crop = center.offset(2, 0, 0);
            chestPos = center.offset(-2, 0, 0);
            maid = prepareWineFox(owner, center);
            setTask("milk");
            // The join listener only admits the fixture entity. Spawn after construction has published this Run.
            String id = MaidStableIdHelper.getOrCreateStableId(maid);
            scope = new Scope(owner.getUUID(), id);
            viewer = SpaceSubject.player(owner.getUUID());
            subject = SpaceSubject.maid(id);
            space = new SpaceStore(root, candidate -> candidate.equals(id) ? owner.getUUID() : null);
            var cow = EntityType.COW.create(level);
            require(cow != null, "cow_creation_failed");
            cow.setPos(center.getX() + 3.5, center.getY(), center.getZ() + 1.5);
            cow.setNoAi(true);
            require(level.addFreshEntity(cow), "cow_spawn_failed");
            var remainder = maid.getAvailableInv(false).insertItem(0, new ItemStack(Items.WHEAT, 2), false);
            require(remainder.isEmpty(), "stock_setup_failed");
            begin(WORK);
            evidence.put("cow", cow.getUUID());
            evidence.put("syntheticOpeningWheatStock", wheat());
            require(wheat() == 2, "incorrect_opening_stock");
        }

        private void installProbes() throws ReflectiveOperationException {
            BiConsumer<String, String> trace = (instruction, input) -> {
                require(inputs.size() < MAX_REQUESTS, "model_dispatch_budget_exceeded");
                inputs.add(new ModelInput(clock, instruction, input));
            };
            installLifeProbes(server, () -> clock, trace);
        }

        void tick() throws IOException {
            require(System.nanoTime() - started < TIMEOUT, "timeout_" + step);
            if (level.getEntity(maid.getUUID()) == null && step == Step.PASTURE && samples == 0) {
                require(level.addFreshEntity(maid), "maid_spawn_failed");
                SpaceService.setMaidVisibility(server, maid, MaidVisibilityChange.OWNER_ONLY);
                clientScope = scope;
            }
            require(level.getEntity(maid.getUUID()) == maid && maid.isOwnedBy(owner)
                    && owner.getUUID().equals(scope.owner()) && MaidStableIdHelper.getOrCreateStableId(maid).equals(scope.maidId()),
                    "career_identity_changed");
            var manager = maid.getAiChatManager();
            require(manager.getLLMSite() instanceof LLMOpenAISite site && official(site)
                    && MODEL.equals(manager.getLLMModel()) && SETTING.equals(manager.customSetting)
                    && LANGUAGE.equals(manager.getChatLanguage()), "official_flash_or_persona_mismatch");
            switch (step) {
                case PASTURE -> pasture();
                case FIELD -> field();
                case PERSONA -> persona();
                case TRANSITION -> transitionDecision();
                case PREFERENCES -> preferences();
                case YIELD -> yieldDecision();
                case BLOCK_PRIVATE -> blockPrivate();
                case REJECTED -> rejected();
                case MIXED -> mixed();
                case RESTORE_PRIVATE -> restorePrivate();
                case NOTICE -> notice();
                case RESAMPLE -> resample();
                case UNBLOCK -> unblock();
            }
        }

        private void pasture() throws IOException {
            sample();
            var career = profile().career();
            require(pending() == null, "pasture_opened_unplanned_batch");
            if (career.current() == null || career.current().observedTicks() < 800) return;
            evidence.put("pasture", career.current());
            evidence.put("pastureObservation", profile().current());
            level.setDayTime(30_000);
            setTask("farm");
            advance(Step.FIELD);
        }

        private void field() throws IOException {
            sample();
            workBatch = pending();
            if (workBatch == null) return;
            var career = profile().career();
            require(workBatch.reasons().contains(Reason.SUSTAINED_WORK) && workBatch.outputs().isEmpty()
                    && workBatch.work().taskId().endsWith(":farm") && career.previous().size() == 1
                    && career.previous().getFirst().taskId().endsWith(":milk")
                    && career.current().firstDay() > career.previous().getFirst().lastDay(), "missing_career_transition");
            evidence.put("batch", workBatch);
            evidence.put("careerAtTrigger", career);
            evidence.put("permissions", permissions());
            baseline = counts();
            save();
            admit(Stage.PERSONA);
            advance(Step.PERSONA);
        }

        private void persona() throws IOException {
            Request receipt = request(Stage.PERSONA, SocialPersona.fingerprint(SETTING));
            if (!settled(receipt)) return;
            evidence.put("personaRequest", record(receipt));
            require(receipt.status() == Status.SUCCEEDED, "persona_failed");
            evidence.put("persona", policy.persona(scope, SocialPersona.fingerprint(SETTING)).orElseThrow());
            admit(Stage.LIFE_FACTS);
            advance(Step.TRANSITION);
        }

        private void transitionDecision() throws IOException {
            var receipt = decision(workBatch);
            if (!readDelivery(receipt, workBatch.id())) return;
            var prompt = lastInput();
            var career = prompt.getAsJsonObject("observations").getAsJsonObject("own_observed_career");
            var previous = career.getAsJsonArray("previous").get(0).getAsJsonObject();
            var current = career.getAsJsonObject("current");
            require(previous.get("task").getAsString().endsWith(":milk") && previous.has("first_observed_day")
                    && previous.has("last_observed_day") && previous.get("sampled_work_ticks").getAsLong() >= 800
                    && current.get("task").getAsString().endsWith(":farm") && current.has("last_observed_day")
                    && current.get("sampled_work_ticks").getAsLong() >= 1_200, "career_not_in_model_input");
            evidence.put("delta", delta(baseline, counts()));
            complete(true, List.of());
            begin(FARM);
            settings = settings(true, new Setting(Field.SHARING, 1), new Setting(Field.OUTLET, 1), new Setting(Field.READ, 0));
            advance(Step.PREFERENCES);
        }

        private void preferences() throws IOException {
            if (!settings.isDone()) return;
            var replies = settings.join();
            var readback = replies.getLast().snapshot();
            require(readback.preferences().sharing() == 1 && readback.preferences().outlet() == 1
                    && readback.effective().privateChat() && readback.effective().social(), "preference_readback_failed");
            evidence.put("settingsPackets", replies);
            evidence.put("settingsScreenshot", screenshotMetadata);
            baseline = counts();
            // Observe a real output while the first cooldown is still active.
            harvest();
            sample();
            harvestBatch = pending();
            requireHarvest(harvestBatch, workBatch);
            evidence.put("batch", harvestBatch);
            evidence.put("permissions", permissions());
            save();
            admit(Stage.LIFE_FACTS);
            sample();
            require(decision(harvestBatch) == null && baseline.requests() == counts().requests(),
                    "life_cooldown_did_not_hold");
            evidence.put("beforeCooldownElapsed", counts());
            advanceCooldown();
            advance(Step.YIELD);
        }

        private void yieldDecision() throws IOException {
            if (!readDelivery(decision(harvestBatch), harvestBatch.id())) return;
            var prompt = lastInput();
            require(prompt.get("sharing_preference").getAsString().equals("more")
                    && prompt.get("outlet_preference").getAsString().equals("space")
                    && prompt.getAsJsonArray("available_outlets").size() == 3, "soft_preferences_or_outlets_missing");
            require(prompt.getAsJsonObject("observations").has("verified_own_outputs"), "harvest_missing_from_model_input");
            evidence.put("delta", delta(baseline, counts()));
            complete(true, List.of(SETTINGS_IMAGE));
            begin(BLOCKED);
            settings = settings(false, new Setting(Field.PRIVATE_CHAT, 0), new Setting(Field.READ, 0));
            advance(Step.BLOCK_PRIVATE);
        }

        private void blockPrivate() throws IOException {
            if (!settings.isDone()) return;
            var replies = settings.join();
            require(!replies.getLast().snapshot().effective().privateChat()
                    && replies.getLast().snapshot().effective().social(), "private_gate_not_blocked");
            evidence.put("disablePrivatePackets", replies);
            require(level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState())
                    && level.getBlockEntity(chestPos) instanceof ChestBlockEntity, "chest_setup_failed");
            if (!(level.getBlockEntity(chestPos) instanceof ChestBlockEntity container)) throw new FixtureFailure("chest_missing");
            chest = container;
            for (int slot = 0; slot < chest.getContainerSize(); slot++) chest.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            var wireless = wheatExporter(level, chestPos);
            stockBeforeExport = wheat();
            baseline = counts();
            maid.getMaidBauble().setStackInSlot(1, wireless);
            evidence.put("transferPath", "equipped Wireless IO bauble, native 100-entity-tick export, wheat whitelist");
            evidence.put("fullSlots", chest.getContainerSize());
            evidence.put("target", chestPos.toShortString());
            evidence.put("maidWheatBeforeAttempts", stockBeforeExport);
            save();
            advance(Step.REJECTED);
        }

        private void rejected() throws IOException {
            if (exportAttempts == 0) return;
            Todo observed = activeTodo();
            require(observed != null && !observed.notified() && wheat() == stockBeforeExport && chestWheat() == 0
                    && chestFull() && observed.target().x() == chestPos.getX()
                    && observed.target().y() == chestPos.getY() && observed.target().z() == chestPos.getZ()
                    && observed.target().dimension().equals(level.dimension().location().toString()), "missing_verified_rejection");
            if (todo == null) {
                todo = observed;
                evidence.put("initialTodo", todo);
                save();
            }
            require(todo.equals(observed), "duplicate_or_changed_todo_after_reject");
            if (exportAttempts < 3) return;
            sample();
            require(baseline.equals(counts()) && !policy.effective(scope).privateChat(), "blocked_attempt_leaked_activity");
            blockedAttempts = exportAttempts;
            evidence.put("repeatedNativeAttempts", blockedAttempts);
            evidence.put("delta", delta(baseline, counts()));
            evidence.put("permissions", permissions());
            blockedEvidence = new LinkedHashMap<>(evidence);
            complete(true, List.of());

            begin(ISOLATION);
            evidence.put("beforeDailyDecision", todo);
            baseline = counts();
            harvest();
            sample();
            mixedBatch = pending();
            requireHarvest(mixedBatch, harvestBatch);
            require(!mixedBatch.id().equals(todo.id()), "todo_and_batch_ids_collide");
            evidence.put("dailyBatch", mixedBatch);
            evidence.put("blockedPermissions", permissions());
            advanceCooldown();
            admit(Stage.LIFE_FACTS);
            save();
            advance(Step.MIXED);
        }

        private void mixed() throws IOException {
            var receipt = decision(mixedBatch);
            if (!readDelivery(receipt, mixedBatch.id())) return;
            boolean posted = "SPACE".equals(receipt.lifeResult().outlet());
            require(!lastInput().getAsJsonArray("available_outlets").contains(JSON.toJsonTree("private"))
                    && todo.equals(activeTodo()) && baseline.archive() == counts().archive()
                    && baseline.client() == counts().client(), "ordinary_batch_changed_pending_todo_or_messaged");
            evidence.put("dailySpacePostObserved", posted);
            evidence.put("dailyDecisionDelta", delta(baseline, counts()));
            evidence.put("afterDailyDecision", activeTodo());
            settings = settings(false, new Setting(Field.PRIVATE_CHAT, 1), new Setting(Field.READ, 0));
            save();
            advance(Step.RESTORE_PRIVATE);
        }

        private void restorePrivate() throws IOException {
            if (!settings.isDone()) return;
            var replies = settings.join();
            require(replies.getLast().snapshot().effective().privateChat() && todo.equals(activeTodo()),
                    "private_gate_not_restored_or_todo_changed");
            evidence.put("restorePrivatePackets", replies);
            evidence.put("restoredPermissions", permissions());
            baseline = counts();
            blockedAttempts = exportAttempts;
            admit(Stage.STORAGE_NOTICE);
            advance(Step.NOTICE);
        }

        private void notice() throws IOException {
            // Rejections remain fresh through real Wireless IO ticks while the provider answers.
            var receipt = request(Stage.STORAGE_NOTICE, todo.id().toString());
            if (!readDelivery(receipt, todo.id(), "notice")) return;
            Todo updated = activeTodo();
            require("PRIVATE".equals(receipt.lifeResult().outlet()) && "owner_storage_notice".equals(receipt.result())
                    && updated != null && updated.id().equals(todo.id()) && updated.notified(), "todo_private_notice_missing");
            var visible = lastInput().getAsJsonObject("blocked_storage");
            require(WHEAT.equals(visible.get("item").getAsString()), "blocked_item_missing_from_model_input");
            evidence.put("afterPrivateNotice", updated);
            evidence.put("noticeDelta", delta(baseline, counts()));
            blockedEvidence.put("privateNotice", evidence.get("notice"));
            blockedEvidence.put("afterPrivateNotice", updated);
            write(BLOCKED + ".json", blockedEvidence);
            baseline = counts();
            blockedAttempts = exportAttempts;
            save();
            advance(Step.RESAMPLE);
        }

        private void resample() throws IOException {
            if (samples >= 6 && exportAttempts >= blockedAttempts + 2) {
                var updated = activeTodo();
                require(updated != null && updated.id().equals(todo.id()) && updated.notified()
                        && chestFull() && chestWheat() == 0 && baseline.equals(counts()), "repeat_sampling_spammed_or_cleared_todo");
                evidence.put("repeatSamples", samples);
                evidence.put("repeatedNativeAttemptsAfterNotice", exportAttempts - blockedAttempts);
                evidence.put("repeatDelta", delta(baseline, counts()));
                stockAtUnblock = wheat();
                require(stockAtUnblock > 0 && stockAtUnblock <= 64, "unexpected_wheat_count_before_unblock");
                // Controlled owner action on the real container. The next native transfer must resolve the todo.
                var removed = chest.removeItem(0, 64);
                require(removed.is(Items.COBBLESTONE) && removed.getCount() == 64 && updated.equals(activeTodo()),
                        "removing_chest_stack_changed_todo");
                evidence.put("afterFreeingSlotBeforeTransfer", updated);
                evidence.put("ownerAction", "fixture removes 64 cobblestone from slot 0 of the configured chest");
                blockedAttempts = exportAttempts;
                save();
                advance(Step.UNBLOCK);
                return;
            }
            if (server.getTickCount() % 25 == 0) sample();
        }

        private void unblock() throws IOException {
            if (exportAttempts <= blockedAttempts || activeTodo() != null) return;
            require(chestWheat() == stockAtUnblock && wheat() == 0 && baseline.equals(counts()),
                    "todo_disappeared_without_matching_insert");
            var resolution = Map.of("todoId", todo.id(), "active", false, "insertedWheat", chestWheat(),
                    "maidWheatRemaining", wheat(), "additionalExports", exportAttempts - blockedAttempts,
                    "delta", delta(baseline, counts()));
            evidence.put("resolution", resolution);
            blockedEvidence.put("resolution", resolution);
            write(BLOCKED + ".json", blockedEvidence);
            boolean posted = Boolean.TRUE.equals(evidence.get("dailySpacePostObserved"));
            if (!posted) evidence.put("failure", "model_chose_silence_no_ordinary_space_post_to_compare");
            complete(posted, List.of());
            finish();
        }

        private void harvest() {
            var harvest = harvestWheat(maid, level, crop);
            var before = harvest.inventoryBefore();
            var ripe = harvest.ripe();
            long after = wheat();
            long oldCount = before.items().stream().filter(item -> WHEAT.equals(item.itemId())).mapToLong(i -> i.count()).sum();
            require(!ripe.equals(level.getBlockState(crop)) && after > oldCount, "real_harvest_had_no_wheat_delta");
            newWheat = after - oldCount;
            evidence.put("controlledHarvest", Map.of("entry", "TaskNormalFarm.harvest (direct, standard world and inventory effects)",
                    "crop", crop.toShortString(), "beforeAge", 7, "afterBlock", level.getBlockState(crop).toString(),
                    "stockWheatBefore", oldCount, "stockWheatAfter", after, "netNewWheat", after - oldCount,
                    "inventoryBefore", before, "inventoryAfter", MaidSpacePublishing.observeInventory(maid, level.getGameTime())));
        }

        private void requireHarvest(Batch candidate, Batch previous) throws IOException {
            require(candidate != null && !candidate.id().equals(previous.id()) && candidate.sequence() > previous.sequence()
                    && candidate.reasons().contains(Reason.VERIFIED_OUTPUT)
                    && candidate.outputs().stream().anyMatch(output -> output.kind() == Kind.HARVEST_OUTPUT
                    && WHEAT.equals(output.item().itemId()) && output.item().count() == newWheat)
                    && profile().recentWorkOutputs().stream().anyMatch(event -> event.kind() == Kind.HARVEST_OUTPUT),
                    "no_new_verified_harvest_batch");
        }

        private void sample() {
            long now = level.getGameTime();
            server.getWorldData().overworldData().setGameTime(now - now % POLL + POLL);
            SpaceService.tickMaidLife(server);
            samples++;
        }

        private void advanceCooldown() {
            clock += COOLDOWN + 1;
            evidence.put("controlledClock", Map.of("before", clock - COOLDOWN - 1, "after", clock,
                    "elapsedMillis", COOLDOWN + 1, "sameBudgetDay", true));
        }

        private void setTask(String task) {
            maid.setTask(TaskManager.findTask(ResourceLocation.fromNamespaceAndPath("touhou_little_maid", task))
                    .orElseThrow(() -> new FixtureFailure("task_unavailable_" + task)));
        }

        private com.huhutalk.core.social.MaidLifeProfile profile() throws IOException {
            return SpaceService.maidLifeProfile(owner, maid, scope.maidId()).orElseThrow();
        }

        private Batch pending() throws IOException {
            return SpaceService.pendingLifeFacts(owner, maid, scope.maidId()).orElse(null);
        }

        private long wheat() {
            return MaidSpacePublishing.observeInventory(maid, level.getGameTime()).items().stream()
                    .filter(item -> WHEAT.equals(item.itemId())).mapToLong(item -> item.count()).sum();
        }

        private int chestWheat() {
            int total = 0;
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                var stack = chest.getItem(slot);
                if (stack.is(Items.WHEAT)) total += stack.getCount();
            }
            return total;
        }

        private boolean chestFull() {
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                var stack = chest.getItem(slot);
                if (!stack.is(Items.COBBLESTONE) || stack.getCount() != 64) return false;
            }
            return true;
        }

        private Todo activeTodo() throws IOException {
            var file = root.resolve("huhutalk_social/maid-life.json");
            if (!Files.isRegularFile(file)) return null;
            var current = JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("profiles")
                    .getAsJsonObject(scope.owner() + "/" + scope.maidId());
            if (current == null) return null;
            var active = current.getAsJsonObject("storage").getAsJsonObject("active");
            require(active.size() <= 1, "unexpected_storage_todos");
            return active.isEmpty() ? null : JSON.fromJson(active.asMap().values().iterator().next(), Todo.class);
        }

        private Request request(Stage stage, String reference) throws IOException {
            var matches = readRequests(root).stream().filter(request -> request.stage() == stage
                    && request.reference().equals(reference)).toList();
            require(matches.size() <= 1 && matches.stream().allMatch(request -> request.scope().equals(scope)),
                    "duplicate_or_foreign_request");
            return matches.isEmpty() ? null : matches.getFirst();
        }

        private Request decision(Batch batch) throws IOException {
            return request(Stage.LIFE_FACTS, batch.id().toString());
        }

        private boolean readDelivery(Request receipt, UUID id) throws IOException {
            return readDelivery(receipt, id, "decision");
        }

        private boolean readDelivery(Request receipt, UUID id, String label) throws IOException {
            if (!settled(receipt)) return false;
            var details = record(receipt);
            evidence.put(label, details);
            require(receipt.status() == Status.SUCCEEDED && receipt.lifeResult() != null, "model_decision_failed_" + receipt.result());
            var result = receipt.lifeResult();
            var messages = clientHistory;
            if (messages == null || !messages.owner().equals(owner.getUUID())) return false;
            var archive = ArchiveService.findByMessageId(server, owner.getUUID(), scope.maidId(), id.toString());
            var posts = space.authorSpace(viewer, subject, 0, 20).entries();
            var now = counts();
            switch (result.outlet()) {
                case "PRIVATE" -> {
                    require(id.equals(result.deliveredId()) && archive.isPresent() && archive.get().text().equals(result.body())
                            && archive.get().source() == ArchiveSource.MAID_INITIATED_LIFE
                            && now.archive() == baseline.archive() + 1 && now.posts() == baseline.posts()
                            && ArchiveService.findByMessageId(server, new UUID(0, 1), scope.maidId(), id.toString()).isEmpty(),
                            "private_archive_mismatch");
                    var bodies = messages.messages().get(id);
                    if (bodies == null) return false;
                    require(bodies.equals(List.of(result.body())) && now.client() == baseline.client() + 1,
                            "client_private_delivery_mismatch");
                    details.put("ownerArchive", archive.get());
                    details.put("clientReadback", messages);
                }
                case "SPACE" -> {
                    var post = space.detail(viewer, result.deliveredId()).orElseThrow().post();
                    require(post.author().equals(subject) && post.text().equals(result.body()) && posts.size() == baseline.posts() + 1
                            && now.archive() == baseline.archive() && now.client() == baseline.client() && archive.isEmpty()
                            && space.detail(SpaceSubject.player(new UUID(0, 1)), post.id()).isEmpty(), "space_delivery_mismatch");
                    details.put("ownerSpacePost", post);
                }
                case "SILENT" -> {
                    require(result.deliveredId() == null && archive.isEmpty() && !messages.messages().containsKey(id)
                            && now.posts() == baseline.posts() && now.archive() == baseline.archive()
                            && now.client() == baseline.client(), "silence_delivered_content");
                    details.put("silenceReason", Objects.requireNonNullElse(result.reason(), "model_omitted_optional_reason"));
                }
                default -> throw new FixtureFailure("unexpected_outlet");
            }
            save();
            return true;
        }

        private Map<String, Object> record(Request receipt) {
            var result = new LinkedHashMap<String, Object>();
            result.put("receipt", receipt);
            result.put("dispatch", inputs.getLast());
            result.put("cost", Map.of("chargedRequestSlots", 1, "cacheStatus", "not_exposed_by_transport",
                    "monetaryCost", "unavailable_without_provider_billing_breakdown",
                    "totalTokens", receipt.usage() == null ? "unreported" : receipt.usage().totalTokens()));
            return result;
        }

        private com.google.gson.JsonObject lastInput() {
            return JsonParser.parseString(inputs.getLast().userInput()).getAsJsonObject();
        }

        private Counts counts() throws IOException {
            long posts = space.authorSpace(viewer, subject, 0, 20).entries().size();
            long archive = ArchiveService.query(server, owner.getUUID(), scope.maidId(), 0, 20, null, null).records()
                    .stream().filter(message -> message.source() == ArchiveSource.MAID_INITIATED_LIFE).count();
            var client = clientHistory;
            long messages = client == null ? 0 : client.messages().values().stream().mapToLong(List::size).sum();
            return new Counts(readRequests(root).size(), posts, archive, messages);
        }

        private Map<String, Object> permissions() {
            return Map.of("owner", policy.ownerRestrictions(owner.getUUID()), "maid", policy.maidRestrictions(scope),
                    "effective", policy.effective(scope), "phoneGate", MaidSocialModel.phoneGate(owner, maid, scope.maidId()),
                    "spaceVisibility", MaidVisibilityChange.OWNER_ONLY);
        }

        private void admit(Stage stage) throws IOException {
            var requests = readRequests(root);
            require(requests.size() == dispatchCount && dispatchCount < MAX_REQUESTS && inputs.size() == dispatchCount
                    && requests.stream().noneMatch(request -> request.status() == Status.RESERVED)
                    && requests.stream().filter(request -> request.stage() == stage).count() <
                    (stage == Stage.LIFE_FACTS ? 3 : 1), "fixture_request_budget_exhausted");
            limit(++dispatchCount);
        }

        private void limit(int count) throws IOException {
            policy.setWorld(new WorldPolicy(Activity.ACTIVE, count));
        }

        private CompletableFuture<List<Receipt>> settings(boolean screenshot, Setting... values) {
            var result = new CompletableFuture<List<Receipt>>();
            clientAction = new ClientAction(scope.maidId(), List.of(values), screenshot, result);
            return result;
        }

        private void advance(Step next) {
            step = next;
            samples = 0;
            started = System.nanoTime();
        }

        private void begin(String id) {
            check = id;
            evidence.clear();
            evidence.put("scope", scope);
            evidence.put("entityUuid", maid.getUUID());
            evidence.put("character", NAME);
            evidence.put("model", MODEL);
            evidence.put("modelId", maid.getModelId());
            evidence.put("personalityFingerprint", SocialPersona.fingerprint(SETTING));
        }

        private void save() throws IOException {
            write(check + ".json", evidence);
        }

        private void complete(boolean passed, List<String> extras) throws IOException {
            save();
            var files = new ArrayList<>(extras);
            files.add(check + ".json");
            checks.put(check, Map.of("status", passed ? "passed" : "failed", "evidence", files));
            header(false);
        }

        private void finish() throws IOException {
            limit(0);
            header(true);
            stop = true;
        }

        private void header(boolean completed) throws IOException {
            var report = new LinkedHashMap<String, Object>();
            report.put("schema", 1);
            report.put("profile", PROFILE);
            report.put("model", MODEL);
            report.put("completed", completed);
            report.put("checks", checks);
            report.put("scope", scope);
            report.put("requestBudget", MAX_REQUESTS);
            report.put("requests", readRequests(root));
            report.put("modelDispatches", inputs.size());
            report.put("gameClock", "200 game ticks per explicit production sample; native ticks continue; day advanced at job switch");
            report.put("policyClock", "controlled UTC day; six-hour advances run through production cooldown evaluation");
            write("acceptance.json", report);
        }

        private void abort(String code) throws IOException {
            limit(0);
            evidence.put("failure", code);
            evidence.put("step", step);
            evidence.put("exportAttempts", exportAttempts);
            evidence.put("modelDispatches", inputs);
            complete(false, List.of());
            for (String id : CHECKS) {
                if (checks.containsKey(id)) continue;
                write(id + ".json", Map.of("status", "not_run", "precedingFailure", code));
                checks.put(id, failureCheck(id));
            }
            finish();
        }
    }

    static BlockPos preparePlatform(ServerPlayer owner) {
        var level = owner.serverLevel();
        var start = owner.blockPosition();
        var center = new BlockPos(start.getX(), Math.min(level.getMaxBuildHeight() - 12,
                Math.max(95, start.getY() + 16)), start.getZ());
        for (var pos : BlockPos.betweenClosed(center.offset(-5, -1, -5), center.offset(5, -1, 5))) {
            level.setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
        }
        return center;
    }

    static EntityMaid prepareWineFox(ServerPlayer owner, BlockPos center) {
        owner.teleportTo(center.getX() + 0.5, center.getY(), center.getZ() - 3.5);
        owner.connection.teleport(owner.getX(), owner.getY(), owner.getZ(), 0, 15);

        var maid = new EntityMaid(owner.serverLevel());
        maid.setPos(center.getX() + 0.5, center.getY(), center.getZ() + 0.5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.setCustomName(Component.literal(NAME));
        maid.setModelId("geckolib:winefox");
        maid.setHomeModeEnable(false);
        maid.restrictTo(center, 12);
        maid.setSchedule(MaidSchedule.ALL);
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        var manager = maid.getAiChatManager();
        manager.customSetting = SETTING;
        manager.llmSite = "deepseek";
        manager.llmModel = MODEL;
        manager.chatLanguage = LANGUAGE;
        manager.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
        return maid;
    }

    static void installLifeProbes(MinecraftServer server, LongSupplier clock, BiConsumer<String, String> trace)
            throws ReflectiveOperationException {
        var field = SpaceService.class.getDeclaredField("STATES");
        field.setAccessible(true);
        if (!(field.get(null) instanceof Map<?, ?> states) || !states.containsKey(server)) {
            throw new FixtureFailure("space_state_unavailable");
        }
        Object state = states.get(server);
        var clockField = state.getClass().getDeclaredField("lifeClock");
        clockField.setAccessible(true);
        clockField.set(state, clock);
        var traceField = state.getClass().getDeclaredField("lifeModelTrace");
        traceField.setAccessible(true);
        traceField.set(state, trace);
    }

    static ItemStack wheatExporter(ServerLevel level, BlockPos chestPos) {
        var wireless = new ItemStack(InitItems.WIRELESS_IO.get());
        ItemWirelessIO.setBindingPos(wireless, chestPos);
        ItemWirelessIO.setMode(wireless, true);
        ItemWirelessIO.setFilterMode(wireless, false);
        var filter = new ItemStackHandler(9);
        filter.setStackInSlot(0, new ItemStack(Items.WHEAT));
        ItemWirelessIO.setFilterList(level.registryAccess(), wireless, filter);
        return wireless;
    }

    record Harvest(Inventory inventoryBefore, BlockState ripe) {}

    static Harvest harvestWheat(EntityMaid maid, ServerLevel level, BlockPos crop) {
        if (!(maid.getTask() instanceof TaskNormalFarm farm)) throw new FixtureFailure("not_normal_farm");
        var before = MaidSpacePublishing.observeInventory(maid, level.getGameTime());
        level.setBlockAndUpdate(crop.below(), Blocks.FARMLAND.defaultBlockState());
        var ripe = Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7);
        level.setBlockAndUpdate(crop, ripe);
        require(farm.canHarvest(maid, crop, level.getBlockState(crop)), "fixture_crop_not_ripe");
        farm.harvest(maid, crop, level.getBlockState(crop));
        return new Harvest(before, ripe);
    }

    private static Counts delta(Counts before, Counts after) {
        return new Counts(after.requests() - before.requests(), after.posts() - before.posts(),
                after.archive() - before.archive(), after.client() - before.client());
    }

    private static boolean settled(Request receipt) {
        return receipt != null && receipt.status() != Status.RESERVED;
    }

    private static void fatal(String code) throws IOException {
        var checks = new LinkedHashMap<String, Object>();
        for (String id : CHECKS) {
            write(id + ".json", Map.of("status", "not_run", "fixtureSetupFailure", code));
            checks.put(id, failureCheck(id));
        }
        write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "model", MODEL, "completed", true, "checks", checks));
    }

    private static Map<String, Object> failureCheck(String id) {
        return Map.of("status", "failed", "evidence", List.of(id + ".json"));
    }

    private static Path output(String name) {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput")).resolve(name);
    }

    private static void write(String name, Object value) throws IOException {
        var file = output(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, JSON.toJson(value));
    }

    private static void require(boolean condition, String code) {
        if (!condition) throw new FixtureFailure(code);
    }

    private static final class FixtureFailure extends IllegalStateException {
        FixtureFailure(String code) {
            super(code);
        }
    }
}
