package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.MaidSchedule;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.social.MaidLifeDecision;
import com.huhutalk.core.social.MaidLifeFacts.Batch;
import com.huhutalk.core.social.MaidLifeFacts.Reason;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Terrain;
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
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialLifeFactsAcceptanceDriver {
    private static final String PROFILE = "social-life-facts";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String SITE = "deepseek";
    private static final String LANGUAGE = "zh_cn";
    private static final String FARM_PHOTO = "farm-life-world.png";
    private static final int POLL = 200;
    private static final int MAX_REQUESTS = 6;
    private static final long STAGE_TIMEOUT = Duration.ofSeconds(80).toNanos();
    private static final long CLIENT_TIMEOUT = Duration.ofSeconds(7).toNanos();
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final List<Scene> SCENES = List.of(
            new Scene("farm-life", "酒狐", "farm",
                    "酒狐说话有些傲娇，偶尔会在自己的空间含蓄地分享田间生活，平时不爱直白地炫耀。"),
            new Scene("livestock-life", "青禾", "milk",
                    "青禾性格温和，对主人亲切，谈起日常更喜欢在两人私聊里慢慢说。"),
            new Scene("quiet-life", "迟岚", "farm",
                    "迟岚寡言，喜欢独处。平常的杂务对她往往没什么特别意义。"));
    private static final List<String> CHECKS = List.of("farm-life", "livestock-life", "quiet-life", "unchanged-batch");

    private enum Step { SETUP, OBSERVE, PERSONA, DECISION, CLIENT }
    private record Scene(String id, String name, String task, String setting) {}
    private record ClientProbe(String scene, String maidId, UUID message, boolean captureRequested, long deadline) {}
    private record ClientReceipt(ClientProbe probe, List<UUID> messageIds, String body, String imageKey, String imageFile) {}
    private record FarmFrame(int maidId, BlockPos farmland, BlockPos wheat) {}

    private static Run run;
    private static volatile boolean finished;
    private static volatile boolean stopRequested;
    private static volatile boolean languageReady;
    private static volatile boolean languageFailed;
    private static boolean languageStarted;
    private static volatile FarmFrame farmFrame;
    private static volatile boolean farmPhotoReady;
    private static volatile boolean farmPhotoFailed;
    private static volatile ClientProbe clientProbe;
    private static volatile ClientReceipt clientReceipt;

    private SocialLifeFactsAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    static Path world(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
    }

    static Path expectedWorld() {
        return Path.of(System.getProperty("huhutalk.voiceBubbleSmokeWorld")).toAbsolutePath().normalize();
    }

    // TLM falls back to its default site for unknown site IDs. Exclude template maids before
    // they can join this isolated world, including those in chunks loaded later.
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (!enabled() || !(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof EntityMaid maid)) return;
        var server = level.getServer();
        if (!server.isDedicatedServer() && world(server).equals(expectedWorld())
                && (run == null || run.maid != maid)) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Pre event) {
        if (!enabled() || finished || event.getServer().isDedicatedServer()) return;
        var server = event.getServer();
        if (!world(server).equals(expectedWorld())) return;
        var players = server.getPlayerList().getPlayers();
        if (players.size() != 1) return;
        try {
            require(!languageFailed, "client_chinese_resources_failed");
            if (!languageReady) return;
            if (run == null) {
                run = new Run(server, players.getFirst());
                return;
            }
            run.tick();
        } catch (IOException | RuntimeException failure) {
            // Record types and our own error codes only. Upstream site exceptions may contain request details.
            var code = failure instanceof FixtureFailure ? failure.getMessage() : failure.getClass().getSimpleName();
            try {
                if (run == null) writeFatal(code);
                else run.abort(code);
            } catch (IOException | RuntimeException writeFailure) {
                HuhuTalk.LOGGER.error("Social life fixture could not write its failure evidence ({})",
                        writeFailure.getClass().getSimpleName());
            } finally {
                finished = true;
                stopRequested = true;
            }
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (stopRequested) {
            stopRequested = false;
            mc.stop();
            return;
        }
        if (!languageStarted) {
            languageStarted = true;
            var languages = mc.getLanguageManager();
            if (LANGUAGE.equals(languages.getSelected())) {
                languageReady = true;
            } else {
                languages.setSelected(LANGUAGE);
                mc.reloadResourcePacks().whenComplete((unused, failure) -> {
                    languageReady = failure == null;
                    languageFailed = failure != null;
                });
            }
        }
        var probe = clientProbe;
        if (probe == null || (clientReceipt != null && clientReceipt.probe() == probe)) return;

        var entries = ChatHistoryStorage.getMessages(probe.maidId());
        var ids = entries.stream().map(ChatHistoryStorage.ChatMessageEntry::outingId).filter(Objects::nonNull).toList();
        var body = entries.stream().filter(entry -> entry.outingId() != null && entry.outingId().equals(probe.message()))
                .findFirst().map(ChatHistoryStorage.ChatMessageEntry::text).orElse(null);
        String imageKey = entries.stream().map(ChatHistoryStorage.ChatMessageEntry::image)
                .filter(Objects::nonNull).findFirst().orElse(null);
        String imageFile = null;
        if (probe.captureRequested() && imageKey != null) {
            byte[] bytes = PhotoLibrary.readBytes(imageKey);
            if (bytes != null && bytes.length > 0) {
                try {
                    imageFile = probe.scene() + "-private-photo.png";
                    Files.write(output().resolve(imageFile), bytes);
                } catch (IOException failure) {
                    HuhuTalk.LOGGER.warn("Social life fixture could not export private photo", failure);
                    imageFile = null;
                }
            }
        }
        if ((probe.message() == null || body != null) && (!probe.captureRequested() || imageFile != null)
                || System.nanoTime() >= probe.deadline()) {
            clientReceipt = new ClientReceipt(probe, ids, body, imageKey, imageFile);
        }
    }

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Post event) {
        if (!enabled() || farmPhotoReady || farmPhotoFailed) return;
        var frame = farmFrame;
        if (frame == null) return;
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.screen != null
                || !(mc.level.getEntity(frame.maidId()) instanceof EntityMaid maid)
                || mc.player.distanceToSqr(maid) > 64
                || !mc.level.getBlockState(frame.farmland()).is(Blocks.FARMLAND)
                || !mc.level.getBlockState(frame.wheat()).is(Blocks.WHEAT)) return;
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image != null, "farm_screenshot_unavailable");
            image.writeToFile(output().resolve(FARM_PHOTO));
            farmPhotoReady = true;
        } catch (IOException | RuntimeException failure) {
            farmPhotoFailed = true;
        }
    }

    private static final class Run {
        private final MinecraftServer server;
        private final ServerPlayer owner;
        private final ServerLevel level;
        private final Path root;
        private final SocialPolicyStore policy;
        private final UUID friend = UUID.randomUUID();
        private final UUID visitor = UUID.randomUUID();
        private final SpaceSubject ownerSubject;
        private final SpaceSubject friendSubject = SpaceSubject.player(friend);
        private final SpaceSubject visitorSubject = SpaceSubject.player(visitor);
        private final BlockPos origin;
        private final long day = epochDay();
        private final Map<String, Object> checks = new LinkedHashMap<>();
        private final Map<String, Object> unchanged = new LinkedHashMap<>();
        private final Map<String, Object> evidence = new LinkedHashMap<>();
        private int index;
        private int samples;
        private long started = System.nanoTime();
        private Step step = Step.SETUP;
        private EntityMaid maid;
        private Scope scope;
        private SpaceSubject subject;
        private SpaceStore space;
        private Batch batch;
        private BlockPos center;
        private long farmViewTick;
        private Request decision;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            this.server = server;
            this.owner = owner;
            level = owner.serverLevel();
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()), "isolated_world_mismatch");
            require(level == server.overworld(), "isolated_owner_not_in_overworld");
            policy = SpaceService.socialPolicy(server);
            limit(0);
            require(requests().isEmpty(), "template_has_social_requests");
            for (var loadedLevel : server.getAllLevels()) {
                for (var entity : loadedLevel.getAllEntities()) {
                    require(!(entity instanceof EntityMaid), "template_maid_already_loaded");
                }
            }
            Files.createDirectories(output());
            ownerSubject = SpaceSubject.player(owner.getUUID());
            new PlayerTextMessageStore(root).send(owner.getUUID(), friend, UUID.randomUUID(), "受控场景的好友可见性对照。");
            server.setDifficulty(Difficulty.PEACEFUL, true);
            level.setDayTime(6_000L);
            require(owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                    || owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone_unavailable");
            var start = owner.blockPosition();
            origin = new BlockPos(start.getX(), Math.min(level.getMaxBuildHeight() - 12,
                    Math.max(95, start.getY() + 16)), start.getZ());
        }

        private Scene scene() {
            return SCENES.get(index);
        }

        void tick() throws IOException {
            require(epochDay() == day, "budget_day_changed");
            require(System.nanoTime() - started < STAGE_TIMEOUT, "stage_timeout_" + step.name().toLowerCase());
            switch (step) {
                case SETUP -> setup();
                case OBSERVE -> observe();
                case PERSONA -> checkPersona();
                case DECISION -> checkDecision();
                case CLIENT -> checkClient();
            }
        }

        private void setup() throws IOException {
            Scene scene = scene();
            evidence.clear();
            batch = null;
            decision = null;
            samples = 0;
            center = origin.offset(index == 1 ? 44 : 0, 0, index == 2 ? 17 : 0);
            for (var pos : BlockPos.betweenClosed(center.offset(-4, -1, -4), center.offset(4, -1, 6))) {
                level.setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
            }
            if (index == 0) {
                for (var pos : BlockPos.betweenClosed(center.offset(1, -1, -2), center.offset(3, -1, 2))) {
                    level.setBlockAndUpdate(pos, Blocks.FARMLAND.defaultBlockState());
                    level.setBlockAndUpdate(pos.above(), Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
                }
                level.setBlockAndUpdate(center.offset(4, -1, 0), Blocks.WATER.defaultBlockState());
            }
            owner.teleportTo(center.getX() + 0.5, center.getY(), center.getZ() - 3.5);
            owner.connection.teleport(owner.getX(), owner.getY(), owner.getZ(), -11, 15);

            maid = new EntityMaid(level);
            maid.setPos(center.getX() + 0.5, center.getY(), center.getZ() + 0.5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal(scene.name()));
            if (index == 0) maid.setModelId("geckolib:winefox");
            maid.setHomeModeEnable(false);
            var manager = maid.getAiChatManager();
            manager.customSetting = scene.setting();
            manager.llmSite = SITE;
            manager.llmModel = MODEL;
            manager.chatLanguage = LANGUAGE;
            manager.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            require(level.addFreshEntity(maid), "could_not_spawn_fixture_maid");
            String id = MaidStableIdHelper.getOrCreateStableId(maid);
            scope = new Scope(owner.getUUID(), id);
            subject = SpaceSubject.maid(id);
            space = new SpaceStore(root, candidate -> candidate.equals(id) ? owner.getUUID() : null);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            maid.setSchedule(MaidSchedule.ALL);
            maid.setTask(TaskManager.findTask(ResourceLocation.fromNamespaceAndPath("touhou_little_maid", scene.task()))
                    .orElseThrow(() -> new FixtureFailure("fixture_task_unavailable")));
            require(manager.getLLMSite() instanceof LLMOpenAISite site && official(site)
                            && MODEL.equals(manager.getLLMModel()) && MaidSocialModel.available(maid).isPresent()
                            && MaidSocialModel.lifeDecision(maid).isPresent(), "official_flash_unavailable");
            if (index == 0) {
                SpaceService.setMaidVisibility(server, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS);
                maid.setOrderedToSit(true);
                farmViewTick = server.getTickCount() + 25L;
            } else if (index == 1) {
                var cow = EntityType.COW.create(level);
                require(cow != null, "cow_creation_failed");
                cow.setPos(center.getX() + 2.5, center.getY(), center.getZ() + 0.5);
                cow.setNoAi(true);
                require(level.addFreshEntity(cow), "cow_spawn_failed");
                evidence.put("cowEntity", cow.getUUID());
            } else {
                unchanged.put("lowThresholdBudget", policy.world().dailyLimit());
                unchanged.put("lowThresholdRequestsBefore", counts());
            }
            if (index != 0) SpaceService.setMaidVisibility(server, maid, MaidVisibilityChange.OWNER_ONLY);
            evidence.put("execution", "integrated_game_real_provider");
            evidence.put("scene", scene);
            evidence.put("model", manager.getLLMModel());
            evidence.put("language", manager.getChatLanguage());
            evidence.put("clientLanguage", LANGUAGE);
            evidence.put("modelId", maid.getModelId());
            evidence.put("maidsAllowedToUseModel", "only the three newly created fixture maids, one active at a time");
            evidence.put("inputProvenance", "isolated synthetic character and controlled in-world setup; production observations");
            evidence.put("acceleratedSampleIntervalTicks", POLL);
            evidence.put("maid", maid.getUUID());
            evidence.put("scope", scope);
            writeScene();
            transition(Step.OBSERVE);
        }

        private void observe() throws IOException {
            if (index == 0 && !farmPhotoReady && !farmPhotoFailed) {
                if (server.getTickCount() >= farmViewTick) {
                    farmFrame = new FarmFrame(maid.getId(), center.offset(1, -1, 0), center.offset(1, 0, 0));
                }
                require(server.getTickCount() < farmViewTick + 160, "farm_screenshot_wait_expired");
                return;
            }
            if (index == 0 && samples == 0) {
                require(farmPhotoReady, "farm_screenshot_failed");
                evidence.put("scenePhoto", FARM_PHOTO);
                evidence.put("scenePhotoUse", "real world frame for scene evidence; no existing eligible space photo was seeded");
                evidence.put("observedFarmland", level.getBlockState(center.offset(1, -1, 0)).is(Blocks.FARMLAND));
                evidence.put("observedWheat", level.getBlockState(center.offset(1, 0, 0)).is(Blocks.WHEAT));
                maid.setOrderedToSit(false);
            }
            samples++;
            if (index == 2 && samples == 3) {
                level.setBlockAndUpdate(maid.blockPosition().below(), Blocks.FARMLAND.defaultBlockState());
            }
            if (index == 2 && samples == 5) {
                level.setBlockAndUpdate(maid.blockPosition().below(), Blocks.GRASS_BLOCK.defaultBlockState());
                maid.setHomeModeEnable(true);
            }
            if (index == 1 && samples == 2) {
                require(SpaceService.maidLifeProfile(owner, maid, scope.maidId()).orElseThrow().lastMeeting() != null,
                        "missing_observed_meeting");
                var inventory = maid.getAvailableInv(false);
                var stored = new ItemStack(Items.LEATHER, 8);
                for (int slot = 0; slot < inventory.getSlots() && !stored.isEmpty(); slot++) {
                    stored = inventory.insertItem(slot, stored, false);
                }
                require(stored.isEmpty(), "could_not_prepare_livestock_storage");
                owner.teleportTo(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
                evidence.put("controlledInputs", Map.of("inventoryItem", "minecraft:leather", "count", 8,
                        "relationshipAgeAdvanceGameTicks", 6_000, "claimedWorkOutput", false));
            }
            sample(index == 1 && samples == 2 ? 6_000 : POLL);
            batch = pending();
            if (index == 2) {
                require(batch == null, "configured_work_created_batch");
                var profile = SpaceService.maidLifeProfile(owner, maid, scope.maidId()).orElseThrow();
                if (samples == 1) {
                    require(profile.current().sample().followingOwner(), "nearby_follow_intent_missing");
                    evidence.put("followingFarmMode", profile.current());
                }
                if (samples == 3) {
                    require(profile.current().sample().situation().terrain() == Terrain.FARMLAND_NEARBY,
                            "nearby_farmland_not_observed");
                    evidence.put("farmlandWithoutWork", profile.current());
                }
                if (samples < 9) return;
                require(profile.current().sample().homeMode() && profile.recentWorkOutputs().isEmpty(),
                        "quiet_home_observation_missing");
                evidence.put("quietHomeFarmMode", profile.current());
                unchanged.put("lowThresholdSamples", samples);
                unchanged.put("lowThresholdRequestsAfter", counts());
                unchanged.put("lowThresholdRequestDelta", delta("lowThresholdRequestsBefore"));
                require(counts().equals(unchanged.get("lowThresholdRequestsBefore")), "configured_work_sent_request");
                completeScene("passed", "configured_work_without_activity");
                return;
            }
            if (batch == null) return;
            if (index == 1) {
                require(batch.reasons().containsAll(Set.of(Reason.RELATIONSHIP, Reason.STORAGE))
                        && !MaidLifeDecision.shareable(batch, false), "livestock_facts_not_private_only");
            } else {
                require(batch.reasons().contains(Reason.VERIFIED_OUTPUT)
                        && batch.outputs().stream().anyMatch(output -> output.kind() == Kind.HARVEST_OUTPUT),
                        "missing_verified_harvest");
            }
            evidence.put("facts", batch);
            evidence.put("productionObservation", SpaceService.maidLifeProfile(owner, maid, scope.maidId()).orElseThrow());
            evidence.put("spaceEligible", MaidLifeDecision.shareable(batch, false));
            evidence.put("spacePhotoEligible", false);
            evidence.put("privateGate", MaidSocialModel.phoneGate(owner, maid, scope.maidId()));
            evidence.put("spaceVisibilityPolicy", space.maidVisibility(ownerSubject, subject).orElseThrow());
            writeScene();
            admitOne();
            transition(Step.PERSONA);
        }

        private void checkPersona() throws IOException {
            sample(POLL);
            Request receipt = receipt(Stage.PERSONA);
            if (receipt == null || receipt.status() == Status.RESERVED) return;
            evidence.put("personaRequest", receipt);
            evidence.put("personaUsage", usage(receipt));
            if (receipt.status() != Status.SUCCEEDED) {
                completeScene("failed", "persona_" + receipt.result());
                return;
            }
            evidence.put("appliedPersona", policy.persona(scope, SocialPersona.fingerprint(scene().setting())).orElseThrow());
            writeScene();
            admitOne();
            transition(Step.DECISION);
        }

        private void checkDecision() throws IOException {
            // Keep the observed world beside the maid while the provider answers. The batch is already locked.
            if (receipt(Stage.LIFE_FACTS) == null) sample(POLL);
            decision = receipt(Stage.LIFE_FACTS);
            if (decision == null || decision.status() == Status.RESERVED) return;
            evidence.put("decisionRequest", decision);
            evidence.put("decisionUsage", usage(decision));
            writeScene();
            if (decision.status() != Status.SUCCEEDED) {
                completeScene("failed", "decision_" + decision.result());
                return;
            }
            var result = Objects.requireNonNull(decision.lifeResult());
            UUID privateMessage = null;
            boolean captureRequested = false;
            var authored = space.authorSpace(ownerSubject, subject, 0, 10).entries();
            var archive = ArchiveService.query(server, owner.getUUID(), scope.maidId(), 0, 20, null, null);
            var lifeMessages = archive.records().stream().filter(record -> record.source() == ArchiveSource.MAID_INITIATED_LIFE)
                    .toList();
            switch (result.outlet()) {
                case "SPACE" -> {
                    Post post = space.detail(ownerSubject, result.deliveredId()).orElseThrow().post();
                    require(post.author().equals(subject) && post.text().equals(result.body())
                            && authored.size() == 1 && lifeMessages.isEmpty(), "space_delivery_mismatch");
                    boolean visibleToFriend = space.detail(friendSubject, post.id()).isPresent();
                    boolean visibleToVisitor = space.detail(visitorSubject, post.id()).isPresent();
                    require(!visibleToVisitor && visibleToFriend == (index == 0), "space_visibility_mismatch");
                    evidence.put("actualSpacePost", post);
                    evidence.put("spaceReadback", Map.of("owner", true, "friend", visibleToFriend, "stranger", visibleToVisitor));
                    require(post.images().isEmpty() == (result.photo() == null), "space_photo_mismatch");
                    if (post.image() != null) {
                        String file = scene().id() + "-space-photo.png";
                        Files.write(output().resolve(file), space.readImage(ownerSubject, post.id(), post.image().sha256())
                                .orElseThrow());
                        evidence.put("deliveredPhotoFile", file);
                    }
                }
                case "PRIVATE" -> {
                    privateMessage = result.deliveredId();
                    require(batch.id().equals(privateMessage) && lifeMessages.size() == 1 && authored.isEmpty(),
                            "private_delivery_count_mismatch");
                    var record = ArchiveService.findByMessageId(server, owner.getUUID(), scope.maidId(),
                            privateMessage.toString()).orElseThrow();
                    require(record.text().equals(result.body()) && record.source() == ArchiveSource.MAID_INITIATED_LIFE
                                    && ArchiveService.findByMessageId(server, visitor, scope.maidId(), privateMessage.toString()).isEmpty(),
                            "private_archive_mismatch");
                    evidence.put("actualPrivateArchive", record);
                    captureRequested = "private_message_capture_requested".equals(decision.result());
                    if (result.photo() != null) evidence.put("photoDeliveryReceipt", decision.result());
                }
                case "SILENT" -> {
                    require(result.deliveredId() == null && authored.isEmpty() && lifeMessages.isEmpty(), "silence_leaked_delivery");
                    evidence.put("silenceReason", result.reason() == null || result.reason().isBlank()
                            ? "model_did_not_supply_reason" : result.reason());
                    evidence.put("silenceReadback", Map.of("spacePosts", authored.size(), "privateArchiveMessages", lifeMessages.size()));
                }
                default -> throw new FixtureFailure("unexpected_life_outlet");
            }
            clientProbe = new ClientProbe(scene().id(), scope.maidId(), privateMessage, captureRequested,
                    System.nanoTime() + CLIENT_TIMEOUT);
            transition(Step.CLIENT);
        }

        private void checkClient() throws IOException {
            var receipt = clientReceipt;
            if (receipt == null || receipt.probe() != clientProbe) return;
            evidence.put("actualClientHistory", receipt);
            var message = receipt.probe().message();
            require(message == null ? receipt.messageIds().isEmpty()
                    : receipt.messageIds().equals(List.of(message)) && decision.lifeResult().body().equals(receipt.body()),
                    "client_history_mismatch");
            if (receipt.probe().captureRequested() && receipt.imageFile() == null) {
                completeScene("failed", "requested_group_capture_not_delivered");
                return;
            }
            completeScene("passed", decision.result());
        }

        private void completeScene(String status, String result) throws IOException {
            var persona = receipt(Stage.PERSONA);
            evidence.put("requestCounts", Map.of("PERSONA", persona == null ? 0 : 1, "LIFE_FACTS", decision == null ? 0 : 1));
            evidence.put("requestCountSource", "persisted stage admissions; completion and usage are reported separately");
            evidence.put("finalResult", result);
            writeScene();
            var files = new java.util.ArrayList<>(List.of(scene().id() + ".json"));
            if (index == 0 && farmPhotoReady) files.add(FARM_PHOTO);
            if (evidence.get("deliveredPhotoFile") instanceof String photo) files.add(photo);
            if (evidence.get("actualClientHistory") instanceof ClientReceipt receipt && receipt.imageFile() != null) {
                files.add(receipt.imageFile());
            }
            checks.put(scene().id(), Map.of("status", status, "evidence", files));
            if (index == 2) {
                repeatUnchanged();
                finish();
            } else {
                maid.discard();
                index++;
                transition(Step.SETUP);
            }
        }

        private void repeatUnchanged() throws IOException {
            var before = counts();
            unchanged.put("execution", "integrated_game_production_sampling");
            unchanged.put("repeatRequestsBefore", before);
            unchanged.put("afterModelSilence", decision != null && "silent".equals(decision.result()));
            unchanged.put("priorDecision", decision == null ? "no_decision" : decision.result());
            var pendingIds = new java.util.ArrayList<UUID>();
            for (int i = 0; i < 8; i++) {
                sample(POLL);
                Batch observed = pending();
                if (observed != null) pendingIds.add(observed.id());
            }
            unchanged.put("repeatedSamples", 8);
            unchanged.put("pendingBatchIds", pendingIds);
            unchanged.put("repeatRequestsAfter", counts());
            unchanged.put("repeatRequestDelta", delta("repeatRequestsBefore"));
            unchanged.put("deterministicCoverage", List.of(
                    "MaidLifeDecisionTest.oneCallProducesEachOutletAndPersistsItsReceipt",
                    "MaidLifeFactsTest.configuredFarmModeDoesNotTriggerAndRealHarvestSurvivesRegionChange",
                    "SpaceStoreTest reusable life photo visibility and publication",
                    "SocialHomeOutingFixture loopback space and private archive/client protocol"));
            write("unchanged-batch.json", unchanged);
            boolean passed = pendingIds.isEmpty() && before.equals(counts())
                    && counts().get(Stage.OUTING.name()) == 0;
            checks.put("unchanged-batch", Map.of("status", passed ? "passed" : "failed",
                    "evidence", List.of("unchanged-batch.json")));
        }

        private void sample(long gameTicks) {
            long now = level.getGameTime();
            server.getWorldData().overworldData().setGameTime(now - now % POLL + gameTicks);
            SpaceService.tickMaidLife(server);
        }

        private Batch pending() throws IOException {
            return SpaceService.pendingLifeFacts(owner, maid, scope.maidId()).orElse(null);
        }

        private void admitOne() throws IOException {
            var count = requests().size();
            require(count < MAX_REQUESTS, "fixture_budget_exhausted");
            limit(count + 1);
        }

        private void limit(int count) throws IOException {
            policy.setWorld(new WorldPolicy(Activity.ACTIVE, count));
        }

        private Request receipt(Stage stage) throws IOException {
            var matches = requests().stream().filter(request -> scope.equals(request.scope()) && stage == request.stage()).toList();
            require(matches.size() <= 1, "duplicate_stage_request");
            return matches.isEmpty() ? null : matches.getFirst();
        }

        private List<Request> requests() throws IOException {
            return readRequests(root);
        }

        private Map<String, Long> counts() {
            var counts = new LinkedHashMap<String, Long>();
            long now = System.currentTimeMillis();
            for (Stage stage : Stage.values()) counts.put(stage.name(), policy.usedToday(stage, now));
            return counts;
        }

        private Map<String, Long> delta(String baselineKey) {
            var after = counts();
            if (!(unchanged.get(baselineKey) instanceof Map<?, ?> before)) throw new FixtureFailure("missing_baseline");
            var differences = new LinkedHashMap<String, Long>();
            after.forEach((stage, count) -> {
                if (before.get(stage) instanceof Long baseline) differences.put(stage, count - baseline);
            });
            return differences;
        }

        private void transition(Step next) {
            step = next;
            started = System.nanoTime();
        }

        private void writeScene() throws IOException {
            write(scene().id() + ".json", evidence);
        }

        private void finish() throws IOException {
            limit(0);
            write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "model", MODEL,
                    "completed", true, "checks", checks, "requestsByStage", counts(), "requestBudget", MAX_REQUESTS));
            finished = true;
            stopRequested = true;
        }

        private void abort(String code) throws IOException {
            limit(0);
            evidence.put("failure", code);
            evidence.put("step", step);
            evidence.put("requestsByStage", counts());
            evidence.put("currentSceneReceipts", scope == null ? List.of()
                    : requests().stream().filter(request -> scope.equals(request.scope())).toList());
            writeScene();
            checks.putIfAbsent(scene().id(), Map.of("status", "failed", "evidence", List.of(scene().id() + ".json")));
            for (String id : CHECKS) {
                if (checks.containsKey(id)) continue;
                write(id + ".json", Map.of("status", "not_run", "precedingFailure", code));
                checks.put(id, Map.of("status", "failed", "evidence", List.of(id + ".json")));
            }
            finish();
        }
    }

    private static Object usage(Request request) {
        return request.usage() == null ? "unavailable" : request.usage();
    }

    static boolean official(LLMOpenAISite site) {
        var uri = URI.create(site.url());
        return SITE.equals(site.id()) && site.enabled() && !site.secretKey().isBlank()
                && "https".equals(uri.getScheme()) && "api.deepseek.com".equals(uri.getRawAuthority())
                && Set.of("/chat/completions", "/v1/chat/completions").contains(uri.getPath())
                && uri.getRawQuery() == null && uri.getRawFragment() == null && site.headers().isEmpty();
    }

    static List<Request> readRequests(Path root) throws IOException {
        var file = root.resolve("huhutalk_social/policy.json");
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("requests")
                .asMap().values().stream().map(value -> JSON.fromJson(value, Request.class)).toList();
    }

    static long epochDay() {
        return Math.floorDiv(System.currentTimeMillis(), Duration.ofDays(1).toMillis());
    }

    private static void writeFatal(String code) throws IOException {
        Files.createDirectories(output());
        var checks = new LinkedHashMap<String, Object>();
        for (String id : CHECKS) {
            String file = id + ".json";
            write(file, Map.of("status", "not_run", "fixtureSetupFailure", code));
            checks.put(id, Map.of("status", "failed", "evidence", List.of(file)));
        }
        write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "model", MODEL, "completed", true, "checks", checks));
    }

    private static void write(String file, Object value) throws IOException {
        Files.writeString(output().resolve(file), JSON.toJson(value));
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
