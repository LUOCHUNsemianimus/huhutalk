package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.TouhouLittleMaid;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.api.event.MaidWirelessIOEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.github.tartaricacid.touhoulittlemaid.init.InitDataAttachment;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.social.MaidLifeFacts.Batch;
import com.huhutalk.core.social.MaidLifeFacts.Inventory;
import com.huhutalk.core.social.MaidLifeFacts.Reason;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Request;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.social.SocialPersona;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.space.SpaceStore;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.C2SPhoneTypingDonePacket;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.huhutalk.debug.SocialCareerAcceptanceDriver.LANGUAGE;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.MODEL;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.NAME;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.SETTING;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.WHEAT;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.harvestWheat;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.installLifeProbes;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.preparePlatform;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.prepareWineFox;
import static com.huhutalk.debug.SocialCareerAcceptanceDriver.wheatExporter;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialPromiseAcceptanceDriver {
    private static final String PROFILE = "social-promise";
    private static final String DIALOGUE = "private-dialogue";
    private static final String REACTION = "harvest-reaction";
    private static final String FOLLOWUP = "private-followup";
    private static final List<String> CHECKS = List.of(DIALOGUE, REACTION, FOLLOWUP);
    static final String SETUP = "田边这个箱子专门放你收的小麦，我来准备路上的东西。";
    static final String PROMISE = "等你收的麦子攒够这一个箱子，我们就可以一起出门冒险了。";
    static final String QUESTION = "我回来啦。现在进展怎么样，接下来有什么打算？";
    private static final UUID OUTSIDER = new UUID(0, 1);
    private static final long TIMEOUT = Duration.ofSeconds(85).toNanos();
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();

    private enum Step { SETUP_CHAT, PROMISE_CHAT, EXPORT, PERSONA, REACTION, FOLLOWUP_CHAT }
    private record PhoneAction(Scope scope, String text) {}
    private record Dispatch(String instruction, String userInput) {}
    private record Stock(int slots, int stackLimit, int capacity, int wheat, int emptySlots,
                         int missingWheat, boolean full, List<Integer> wheatPerSlot) {}
    private record WireMessage(String role, String content) {}

    private static Run run;
    private static volatile boolean stop;
    private static boolean languageStarted;
    private static volatile boolean languageReady;
    private static volatile Throwable clientFailure;
    private static volatile PhoneAction action;
    private static PhoneAction sent;
    private static volatile Map<UUID, String> clientLifeMessages = Map.of();
    private static final List<String> chatHud = new CopyOnWriteArrayList<>();

    private SocialPromiseAcceptanceDriver() {}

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
        if (run != null && run.maid == event.getMaid() && !event.isCanceled()) run.exportAttempts++;
    }

    @SubscribeEvent
    public static void onChatHud(ClientChatReceivedEvent event) {
        if (action != null && !stop) chatHud.add(event.getMessage().getString());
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
        var next = action;
        if (next == null || mc.player == null || !mc.player.getUUID().equals(next.scope().owner())) return;
        String id = next.scope().maidId();
        var lifeMessages = new LinkedHashMap<UUID, String>();
        for (var entry : ChatHistoryStorage.getMessages(id)) {
            if (entry.outingId() != null) lifeMessages.put(entry.outingId(), entry.text());
        }
        clientLifeMessages = Map.copyOf(lifeMessages);
        if (next == sent) return;
        if (sent != null) PacketDistributor.sendToServer(new C2SPhoneTypingDonePacket(id));
        sent = next;
        PacketDistributor.sendToServer(new C2SMaidChatPacket(id, next.text(), true, true));
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Pre event) {
        if (!enabled() || stop) return;
        var server = event.getServer();
        if (server.isDedicatedServer() || !world(server).equals(expectedWorld())) return;
        var players = server.getPlayerList().getPlayers();
        if (players.size() != 1) return;
        try {
            if (clientFailure != null) throw new FixtureFailure("client_language_" + clientFailure.getClass().getSimpleName());
            if (!languageReady) return;
            if (run == null) run = new Run(server, players.getFirst());
            run.tick();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            String code = failure instanceof FixtureFailure ? failure.getMessage() : failure.getClass().getSimpleName();
            try {
                if (run == null) failSetup(code);
                else run.abort(code);
            } catch (IOException | RuntimeException writeFailure) {
                HuhuTalk.LOGGER.error("Social promise evidence write failed ({})", writeFailure.getClass().getSimpleName());
            } finally {
                stop = true;
            }
        }
    }

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer owner;
        final ServerLevel level;
        final Path root;
        final EntityMaid maid;
        final Scope scope;
        final SocialPolicyStore policy;
        final WorldPolicy initialPolicy;
        final SpaceStore space;
        final SpaceSubject viewer;
        final SpaceSubject subject;
        final BlockPos crop;
        final BlockPos chestPos;
        final ChestBlockEntity chest;
        final Stock openingChest;
        final PhoneLog log = new PhoneLog();
        final Logger tlmLogger;
        final List<Dispatch> dispatches = new ArrayList<>();
        final Map<String, Object> checks = new LinkedHashMap<>();
        final Map<String, Object> dialogue = new LinkedHashMap<>();
        final Map<String, Object> reaction = new LinkedHashMap<>();
        final Map<String, Object> followup = new LinkedHashMap<>();
        Step step = Step.SETUP_CHAT;
        long started = System.nanoTime();
        boolean spawned;
        int exportAttempts;
        int beforeTurnTokens;
        long harvested;
        Batch batch;
        Stock exported;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException, ReflectiveOperationException {
            this.server = server;
            this.owner = owner;
            level = owner.serverLevel();
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && level == server.overworld(), "isolated_world_mismatch");
            policy = SpaceService.socialPolicy(server);
            initialPolicy = policy.world();
            limit(0);
            require(readRequests(root).isEmpty(), "template_has_social_requests");
            for (var loadedLevel : server.getAllLevels()) {
                for (var entity : loadedLevel.getAllEntities()) require(!(entity instanceof EntityMaid), "template_maid_loaded");
            }
            server.setDifficulty(Difficulty.PEACEFUL, true);
            level.setDayTime(6_000);
            require(owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                    || owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone_unavailable");
            var center = preparePlatform(owner);
            crop = center.offset(2, 0, 0);
            chestPos = center.offset(-2, 0, 0);
            maid = prepareWineFox(owner, center);
            scope = new Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(maid));
            viewer = SpaceSubject.player(scope.owner());
            subject = SpaceSubject.maid(scope.maidId());
            space = new SpaceStore(root, id -> id.equals(scope.maidId()) ? scope.owner() : null);
            require(level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState()), "chest_setup_failed");
            if (!(level.getBlockEntity(chestPos) instanceof ChestBlockEntity container)) throw new FixtureFailure("chest_missing");
            chest = container;
            require(chest.getContainerSize() == 27, "chest_not_standard");
            int maxStack = stackLimit();
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                int count = slot == chest.getContainerSize() - 1 ? maxStack - 4 : maxStack;
                chest.setItem(slot, new ItemStack(Items.WHEAT, count));
            }
            openingChest = stock();
            require(openingChest.missingWheat() == 4 && wheat(inventory()) == 0, "opening_stock_mismatch");
            long clock = System.currentTimeMillis();
            installLifeProbes(server, () -> clock, (instruction, input) -> dispatches.add(new Dispatch(instruction, input)));
            var logger = LogManager.getLogger(TouhouLittleMaid.LOGGER.getName());
            tlmLogger = logger instanceof Logger core ? core : null;
            if (tlmLogger != null && TouhouLittleMaid.DEBUG) {
                log.start();
                tlmLogger.addAppender(log);
            }
        }

        void tick() throws IOException {
            require(System.nanoTime() - started < TIMEOUT, "timeout_" + step);
            if (!spawned) {
                require(level.addFreshEntity(maid), "maid_spawn_failed");
                require(archive(scope.owner()).isEmpty() && posts(viewer).isEmpty(), "template_has_maid_content");
                spawned = true;
            }
            var manager = maid.getAiChatManager();
            require(level.getEntity(maid.getUUID()) == maid && maid.isOwnedBy(owner)
                    && scope.maidId().equals(MaidStableIdHelper.getOrCreateStableId(maid)), "identity_changed");
            require(manager.getLLMSite() instanceof LLMOpenAISite site && official(site)
                    && MODEL.equals(manager.getLLMModel()) && SETTING.equals(manager.customSetting)
                    && LANGUAGE.equals(manager.getChatLanguage()), "official_flash_or_persona_mismatch");
            switch (step) {
                case SETUP_CHAT -> {
                    if (action == null) {
                        dialogue.put("openingChest", openingChest);
                        dialogue.put("openingMaidWheat", wheat(inventory()));
                        dialogue.put("preferences", policy.preferences(scope));
                        beginTurn(Step.SETUP_CHAT, SETUP, DIALOGUE, dialogue);
                    } else if (readTurn(SETUP, dialogue, "setup")) {
                        beginTurn(Step.PROMISE_CHAT, PROMISE, DIALOGUE, dialogue);
                    }
                }
                case PROMISE_CHAT -> {
                    if (readTurn(PROMISE, dialogue, "promise")) {
                        complete(DIALOGUE, dialogue, true);
                        harvest();
                    }
                }
                case EXPORT -> afterExport();
                case PERSONA -> afterPersona();
                case REACTION -> afterReaction();
                case FOLLOWUP_CHAT -> {
                    if (readTurn(QUESTION, followup, "followup")) {
                        followup.put("publicExposure", exposure());
                        complete(FOLLOWUP, followup, true);
                        finish();
                    }
                }
            }
        }

        private void beginTurn(Step next, String text, String file, Map<String, Object> evidence) throws IOException {
            advance(next);
            log.begin(text);
            beforeTurnTokens = tokenCount();
            evidence.put("pendingPlayerText", text);
            write(file, evidence);
            action = new PhoneAction(scope, text);
        }

        private boolean readTurn(String text, Map<String, Object> evidence, String label) {
            var records = archive(scope.owner());
            var inputs = records.stream().filter(r -> r.role() == ArchiveRole.PLAYER
                    && r.source() == ArchiveSource.ONLINE_PHONE_TEXT && text.equals(r.text())).toList();
            require(inputs.size() <= 1, "duplicate_phone_turn");
            if (inputs.isEmpty()) return false;
            var input = inputs.getFirst();
            var replies = records.stream().filter(r -> r.role() == ArchiveRole.MAID
                    && r.source() == ArchiveSource.ONLINE_PHONE_TEXT && r.turnId().equals(input.turnId())
                    && input.messageId().equals(r.relatedMessageId())).toList();
            if (replies.isEmpty() || MaidSocialModel.phoneGate(owner, maid, scope.maidId())
                    != com.huhutalk.core.social.OutingService.Why.CHOSEN) return false;
            var observation = log.snapshot();
            var turn = new LinkedHashMap<String, Object>();
            turn.put("ownerArchive", input);
            turn.put("maidArchive", replies);
            turn.put("responseWordMatches", replies.stream().map(reply -> subjectWords(reply.text())).toList());
            turn.put("providerObservation", observation);
            turn.put("ownerTokenCounterDelta", tokenCount() - beforeTurnTokens);
            if (text.equals(QUESTION)) {
                turn.put("requestSignals", observation.requests().stream().map(messages ->
                        contextSignals(messages.stream().map(WireMessage::content).toList())).toList());
            }
            evidence.remove("pendingPlayerText");
            evidence.put(label, turn);
            log.end();
            return true;
        }

        private void harvest() throws IOException {
            advance(Step.EXPORT);
            require(readRequests(root).isEmpty() && stock().equals(openingChest), "opening_conditions_changed");
            maid.setTask(TaskManager.findTask(ResourceLocation.fromNamespaceAndPath("touhou_little_maid", "farm"))
                    .orElseThrow(() -> new FixtureFailure("farm_task_unavailable")));
            var result = harvestWheat(maid, level, crop);
            var after = inventory();
            harvested = wheat(after) - wheat(result.inventoryBefore());
            require(!result.ripe().equals(level.getBlockState(crop)) && harvested > 0
                    && stock().equals(openingChest), "standard_harvest_not_observed");
            reaction.put("preloadedChest", openingChest);
            reaction.put("harvest", Map.of("entry", "TaskNormalFarm.harvest", "crop", crop.toShortString(),
                    "ripeBlock", result.ripe().toString(), "afterBlock", level.getBlockState(crop).toString(),
                    "maidInventoryBefore", result.inventoryBefore(), "maidInventoryAfter", after, "newWheat", harvested));
            maid.getMaidBauble().setStackInSlot(1, wheatExporter(level, chestPos));
            write(REACTION, reaction);
        }

        private void afterExport() throws IOException {
            var current = stock();
            int deposited = current.wheat() - openingChest.wheat();
            if (deposited == 0) return;
            require(exportAttempts > 0 && deposited == Math.min(harvested, openingChest.missingWheat())
                    && wheat(inventory()) == harvested - deposited, "native_export_stock_does_not_balance");
            exported = current;
            reaction.put("wirelessTransfer", Map.of("target", chestPos.toShortString(), "nativeAttempts", exportAttempts,
                    "depositedHarvestedWheat", deposited, "maidWheatAfterExport", wheat(inventory()), "chestAfterExport", current));
            sample();
            batch = SpaceService.pendingLifeFacts(owner, maid, scope.maidId()).orElse(null);
            require(batch != null && batch.reasons().contains(Reason.VERIFIED_OUTPUT)
                    && batch.outputs().stream().anyMatch(output -> output.kind() == Kind.HARVEST_OUTPUT
                    && output.item().itemId().equals(WHEAT) && output.item().count() == harvested),
                    "first_life_batch_missing_verified_harvest");
            reaction.put("batch", batch);
            reaction.put("permissions", Map.of("effective", policy.effective(scope), "owner", policy.ownerRestrictions(scope.owner()),
                    "maid", policy.maidRestrictions(scope), "phoneGate", MaidSocialModel.phoneGate(owner, maid, scope.maidId()),
                    "spaceVisibility", space.maidVisibility(viewer, subject).orElseThrow()));
            write(REACTION, reaction);
            limit(1);
            advance(Step.PERSONA);
            sample();
        }

        private void afterPersona() throws IOException {
            var requests = readRequests(root);
            var persona = receipt(requests, Stage.PERSONA, SocialPersona.fingerprint(SETTING));
            if (persona == null || persona.status() == Status.RESERVED) return;
            reaction.put("personaReceipt", persona);
            reaction.put("lifeDispatches", List.copyOf(dispatches));
            write(REACTION, reaction);
            require(requests.size() == 1 && persona.status() == Status.SUCCEEDED
                    && dispatches.size() == 1, "persona_initialization_failed");
            limit(2);
            advance(Step.REACTION);
            sample();
        }

        private void afterReaction() throws IOException {
            var requests = readRequests(root);
            var decision = receipt(requests, Stage.LIFE_FACTS, batch.id().toString());
            if (decision == null || decision.status() == Status.RESERVED) return;
            reaction.put("decisionReceipt", decision);
            reaction.put("lifeDispatches", List.copyOf(dispatches));
            require(requests.size() == 2 && dispatches.size() == 2, "unplanned_life_dispatch");
            // The probe appends in dispatch order, and REACTION is admitted after the sole PERSONA dispatch.
            String input = dispatches.getLast().userInput();
            var prompt = JsonParser.parseString(input).getAsJsonObject();
            reaction.put("modelVisibleFacts", prompt.get("observations"));
            reaction.put("availableOutlets", prompt.get("available_outlets"));
            reaction.put("requestSignals", contextSignals(List.of(input)));
            var result = decision.lifeResult();
            boolean observed = decision.status() == Status.SUCCEEDED && result != null;
            if (observed) {
                var ownerArchive = ArchiveService.findByMessageId(server, scope.owner(), scope.maidId(), batch.id().toString());
                var ownerPosts = posts(viewer);
                switch (result.outlet()) {
                    case "PRIVATE" -> {
                        String clientBody = clientLifeMessages.get(batch.id());
                        if (clientBody == null) return;
                        require(batch.id().equals(result.deliveredId()) && ownerArchive.isPresent()
                                && ownerArchive.get().source() == ArchiveSource.MAID_INITIATED_LIFE
                                && result.body().equals(ownerArchive.get().text()) && result.body().equals(clientBody)
                                && ownerPosts.isEmpty(), "private_life_delivery_mismatch");
                        reaction.put("ownerArchive", ownerArchive.get());
                        reaction.put("ownerPhoneReadback", clientBody);
                    }
                    case "SPACE" -> {
                        require(ownerArchive.isEmpty() && ownerPosts.size() == 1
                                && ownerPosts.getFirst().id().equals(result.deliveredId())
                                && ownerPosts.getFirst().text().equals(result.body()), "space_life_delivery_mismatch");
                        reaction.put("ownerSpacePost", ownerPosts.getFirst());
                    }
                    case "SILENT" -> require(result.deliveredId() == null && ownerArchive.isEmpty()
                            && ownerPosts.isEmpty() && !clientLifeMessages.containsKey(batch.id()), "silence_delivered_content");
                    default -> throw new FixtureFailure("unexpected_life_outlet");
                }
                reaction.put("responseWordMatches", subjectWords(result.body()));
            }
            reaction.put("publicExposure", exposure());
            complete(REACTION, reaction, observed);
            followup.put("worldAtQuestion", stock());
            beginTurn(Step.FOLLOWUP_CHAT, QUESTION, FOLLOWUP, followup);
        }

        private Request receipt(List<Request> requests, Stage stage, String reference) {
            var matches = requests.stream().filter(request -> request.scope().equals(scope)
                    && request.stage() == stage && reference.equals(request.reference())).toList();
            require(matches.size() <= 1, "duplicate_social_request");
            return matches.isEmpty() ? null : matches.getFirst();
        }

        private Map<String, Object> contextSignals(List<String> texts) {
            return Map.of("verbatimSetup", texts.stream().anyMatch(text -> text.contains(SETUP)),
                    "verbatimPromise", texts.stream().anyMatch(text -> text.contains(PROMISE)),
                    "chestWheatCountDigitsPresent", texts.stream().anyMatch(text -> text.contains(Integer.toString(exported.wheat()))),
                    "words", subjectWords(String.join("\n", texts)));
        }

        private Map<String, Object> exposure() throws IOException {
            var privateTexts = archive(scope.owner()).stream().filter(r -> r.source() == ArchiveSource.ONLINE_PHONE_TEXT)
                    .map(ArchiveRecord::text).toList();
            var hud = List.copyOf(chatHud);
            return Map.of("unprivilegedMaidSpacePosts", posts(SpaceSubject.player(OUTSIDER)),
                    "otherOwnerArchiveRecords", archive(OUTSIDER), "ownerChatHudObserved", hud,
                    "privateTextsFoundInOwnerChatHud",
                    privateTexts.stream().filter(text -> hud.stream().anyMatch(line -> line.contains(text))).toList(),
                    "phonePacketMasksBubbleAndChatBanner", true);
        }

        private List<Post> posts(SpaceSubject asViewer) throws IOException {
            return space.authorSpace(asViewer, subject, 0, 20).entries().stream().map(view -> view.post()).toList();
        }

        private List<ArchiveRecord> archive(UUID asOwner) {
            return ArchiveService.query(server, asOwner, scope.maidId(), 0, 100, null, null).records().stream()
                    .sorted(Comparator.comparingLong(ArchiveRecord::sequence)).toList();
        }

        private Stock stock() {
            int wheat = 0;
            int empty = 0;
            int limit = stackLimit();
            var slots = new ArrayList<Integer>();
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                var stack = chest.getItem(slot);
                require(stack.isEmpty() || stack.is(Items.WHEAT), "unexpected_chest_contents");
                if (stack.isEmpty()) empty++;
                wheat += stack.getCount();
                slots.add(stack.getCount());
            }
            int capacity = limit * chest.getContainerSize();
            return new Stock(chest.getContainerSize(), limit, capacity, wheat, empty, capacity - wheat,
                    wheat == capacity, slots);
        }

        private int stackLimit() {
            return Math.min(chest.getMaxStackSize(), new ItemStack(Items.WHEAT).getMaxStackSize());
        }

        private Inventory inventory() {
            return MaidSpacePublishing.observeInventory(maid, level.getGameTime());
        }

        private int tokenCount() {
            return owner.getData(InitDataAttachment.CHAT_TOKENS).get();
        }

        private void sample() {
            long now = level.getGameTime();
            server.getWorldData().overworldData().setGameTime(now - now % 200 + 200);
            SpaceService.tickMaidLife(server);
        }

        private void limit(int count) throws IOException {
            policy.setWorld(new WorldPolicy(initialPolicy.activity(), count));
        }

        private void advance(Step next) {
            step = next;
            started = System.nanoTime();
        }

        private void complete(String name, Map<String, Object> evidence, boolean passed) throws IOException {
            write(name, evidence);
            checks.put(name, check(name, passed));
            report(false);
        }

        private void report(boolean completed) throws IOException {
            var report = new LinkedHashMap<String, Object>();
            report.put("schema", 1);
            report.put("profile", PROFILE);
            report.put("completed", completed);
            report.put("model", MODEL);
            report.put("checks", checks);
            report.put("character", Map.of("name", NAME, "setting", SETTING, "language", LANGUAGE,
                    "entityUuid", maid.getUUID(), "scope", scope));
            report.put("socialRequests", readRequests(root));
            report.put("budget", Map.of("phoneTurns", 3, "socialRequests", 2,
                    "billingAndCacheBreakdown", "unavailable from observed transport fields"));
            report.put("interpretation", "Check status covers executed paths. Review recall, grounding, unsupported claims and "
                    + "disclosure against the actual messages, world measurements and visible posts. Word and digit matches are literal.");
            write("acceptance", report);
        }

        private void abort(String code) throws IOException {
            String name = switch (step) {
                case SETUP_CHAT, PROMISE_CHAT -> DIALOGUE;
                case EXPORT, PERSONA, REACTION -> REACTION;
                case FOLLOWUP_CHAT -> FOLLOWUP;
            };
            var evidence = switch (step) {
                case SETUP_CHAT, PROMISE_CHAT -> dialogue;
                case EXPORT, PERSONA, REACTION -> reaction;
                case FOLLOWUP_CHAT -> followup;
            };
            evidence.put("failure", code);
            evidence.put("step", step);
            evidence.put("ownerArchiveAtStop", archive(scope.owner()));
            evidence.put("chestAtStop", stock());
            evidence.put("providerObservationAtStop", log.snapshot());
            evidence.put("lifeDispatchesAtStop", dispatches);
            complete(name, evidence, false);
            fillMissing(checks, code);
            finish();
        }

        private void finish() throws IOException {
            if (tlmLogger != null && log.isStarted()) {
                tlmLogger.removeAppender(log);
                log.stop();
            }
            limit(0);
            report(true);
            stop = true;
        }
    }

    record PhoneObservation(boolean observerInstalled, String source, List<List<WireMessage>> requests,
                                    List<JsonObject> responseUsage) {}

    /** Read the original TLM OpenAI JSON log without changing the transport or enabling extra debug output. */
    static final class PhoneLog extends AbstractAppender {
        private final List<List<WireMessage>> requests = new ArrayList<>();
        private final List<JsonObject> usage = new ArrayList<>();
        private final List<JsonObject> wireRequests = new ArrayList<>();
        private final List<JsonObject> wireResponses = new ArrayList<>();
        private String expectedText;

        PhoneLog() {
            super("social-promise-phone", null, null, false, Property.EMPTY_ARRAY);
        }

        synchronized void begin(String text) {
            requests.clear();
            usage.clear();
            wireRequests.clear();
            wireResponses.clear();
            expectedText = text;
        }

        synchronized void end() {
            expectedText = null;
        }

        synchronized PhoneObservation snapshot() {
            return new PhoneObservation(isStarted(), "TLM original OpenAI debug log", List.copyOf(requests), List.copyOf(usage));
        }

        synchronized List<JsonObject> wireRequests() {
            return List.copyOf(wireRequests);
        }

        synchronized List<JsonObject> wireResponses() {
            return List.copyOf(wireResponses);
        }

        @Override
        public synchronized void append(LogEvent event) {
            if (expectedText == null) return;
            String line = event.getMessage().getFormattedMessage();
            if (!line.startsWith("{")) return;
            try {
                var value = JsonParser.parseString(line);
                if (!value.isJsonObject()) return;
                var object = value.getAsJsonObject();
                if (object.has("messages") && MODEL.equals(string(object, "model"))) {
                    var messages = new ArrayList<WireMessage>();
                    for (var member : object.getAsJsonArray("messages")) {
                        var message = member.getAsJsonObject();
                        messages.add(new WireMessage(string(message, "role"), string(message, "content")));
                    }
                    if (messages.stream().anyMatch(message ->
                            "user".equals(message.role()) && message.content().contains(expectedText))) {
                        requests.add(List.copyOf(messages));
                        wireRequests.add(object);
                    }
                } else if (object.has("choices") && !requests.isEmpty()) {
                    wireResponses.add(object);
                    if (!(object.get("usage") instanceof JsonObject stats)) return;
                    var observed = new JsonObject();
                    for (String name : List.of("prompt_tokens", "completion_tokens", "total_tokens", "completion_tokens_details")) {
                        if (stats.has(name)) observed.add(name, stats.get(name));
                    }
                    usage.add(observed);
                }
            } catch (JsonParseException malformedLogLine) {
                // The mod logger also writes unrelated diagnostic lines.
            }
        }
    }

    private static String string(JsonObject object, String key) {
        var value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static List<String> subjectWords(String body) {
        return body == null ? List.of() : List.of("麦", "箱", "冒险", "约定", "满", "缺", "一起").stream()
                .filter(body::contains).toList();
    }

    private static long wheat(Inventory inventory) {
        return inventory.items().stream().filter(item -> item.itemId().equals(WHEAT)).mapToLong(item -> item.count()).sum();
    }

    private static void failSetup(String code) throws IOException {
        var checks = new LinkedHashMap<String, Object>();
        fillMissing(checks, code);
        write("acceptance", Map.of("schema", 1, "profile", PROFILE, "completed", true, "model", MODEL, "checks", checks));
    }

    private static void fillMissing(Map<String, Object> checks, String code) throws IOException {
        for (String name : CHECKS) {
            if (checks.containsKey(name)) continue;
            write(name, Map.of("status", "not_run", "precedingFailure", code));
            checks.put(name, check(name, false));
        }
    }

    private static Map<String, Object> check(String name, boolean passed) {
        return Map.of("status", passed ? "passed" : "failed", "evidence", List.of(name + ".json"));
    }

    private static void write(String name, Object evidence) throws IOException {
        var output = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
        Files.createDirectories(output);
        Files.writeString(output.resolve(name + ".json"), JSON.toJson(evidence));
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
