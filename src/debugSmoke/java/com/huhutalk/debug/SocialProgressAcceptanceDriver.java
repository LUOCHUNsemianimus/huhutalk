package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.TouhouLittleMaid;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.ChatClientInfo;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.api.event.MaidWirelessIOEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.github.tartaricacid.touhoulittlemaid.init.InitDataAttachment;
import com.github.tartaricacid.touhoulittlemaid.init.InitItems;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import com.github.tartaricacid.touhoulittlemaid.network.message.SendUserChatPackage;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.ChatHistoryStorage.ChatMessageEntry;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.core.social.MaidAgreementDecision;
import com.huhutalk.core.social.MaidAgreementStore;
import com.huhutalk.core.social.MaidAgreementStore.Agreement;
import com.huhutalk.core.social.MaidAgreementStore.Milestone;
import com.huhutalk.core.social.OutingService.Why;
import com.huhutalk.core.social.SocialPersona;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Request;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.space.SpaceStore;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidAgreementBinding;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.C2SPhoneTypingDonePacket;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.network.PacketDistributor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;
import static com.huhutalk.debug.SocialPromiseAcceptanceDriver.PROMISE;
import static com.huhutalk.debug.SocialPromiseAcceptanceDriver.QUESTION;
import static com.huhutalk.debug.SocialPromiseAcceptanceDriver.SETUP;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialProgressAcceptanceDriver {
    private static final String PROFILE = "social-progress";
    private static final String AGREEMENT = "private-agreement";
    private static final String NEAR = "near-goal";
    private static final String COMPLETE = "completed-goal";
    private static final String BOUNDARY = "private-boundary";
    private static final List<String> CHECKS = List.of(AGREEMENT, NEAR, COMPLETE, BOUNDARY);
    private static final String PUBLIC_TEXT = "酒狐，今天的天气怎么样？";
    private static final String NATIVE_TEXT = "酒狐，今天你心情怎么样？";
    private static final String PRIVATE_CONTEXT = "Owner-only agreement data";
    private static final UUID OUTSIDER = new UUID(0, 1);
    private static final int PRELOADED = 1724;
    private static final int CAPACITY = 1728;
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final long TIMEOUT = Duration.ofSeconds(85).toNanos();

    private enum Step { DESIGNATE, CONFIRM, NEAR_EXPORT, NEAR_NOTICE, NEAR_REPLY,
        COMPLETE_EXPORT, COMPLETE_NOTICE, COMPLETE_REPLY, ORDINARY_CHAT, PUBLIC_CHAT, PERSONA, CANDIDATE }
    private record ClientAction(Scope scope, String text, Integer nativeMaidId) {}
    private record Dispatch(String instruction, String input) {}
    private record Stock(int preloaded, int added, int count, int capacity, int remaining, List<Integer> slots) {}

    private static Run run;
    private static volatile boolean stop;
    private static boolean languageStarted;
    private static volatile boolean languageReady;
    private static volatile Throwable languageFailure;
    private static volatile ClientAction action;
    private static ClientAction sent;
    private static volatile List<ChatMessageEntry> history = List.of();
    private static final List<String> HUD = new CopyOnWriteArrayList<>();

    private SocialProgressAcceptanceDriver() {}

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
        if (run != null && run.maid == event.getMaid() && !event.isCanceled()) run.exports++;
    }

    @SubscribeEvent
    public static void onHud(ClientChatReceivedEvent event) {
        if (action != null && !stop) HUD.add(event.getMessage().getString());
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
            var manager = mc.getLanguageManager();
            if (LANGUAGE.equals(manager.getSelected())) languageReady = true;
            else {
                manager.setSelected(LANGUAGE);
                mc.reloadResourcePacks().whenComplete((unused, failure) -> {
                    languageFailure = failure;
                    languageReady = failure == null;
                });
            }
        }
        var next = action;
        if (next == null || mc.player == null || !next.scope().owner().equals(mc.player.getUUID())) return;
        String id = next.scope().maidId();
        history = List.copyOf(ChatHistoryStorage.getMessages(id));
        if (next == sent) return;
        if (next.nativeMaidId() == null) {
            if (sent != null) PacketDistributor.sendToServer(new C2SPhoneTypingDonePacket(id));
            PacketDistributor.sendToServer(new C2SMaidChatPacket(id, next.text(), true, true));
        } else {
            if (!(mc.player.level().getEntity(next.nativeMaidId()) instanceof EntityMaid maid)) return;
            PacketDistributor.sendToServer(new C2SPhoneTypingDonePacket(id));
            PacketDistributor.sendToServer(new SendUserChatPackage(maid.getId(), next.text(), ChatClientInfo.fromMaid(maid)));
        }
        sent = next;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Pre event) {
        if (!enabled() || stop) return;
        var server = event.getServer();
        if (server.isDedicatedServer() || !world(server).equals(expectedWorld())) return;
        var players = server.getPlayerList().getPlayers();
        if (players.size() != 1) return;
        try {
            if (languageFailure != null) throw new IllegalStateException("client_language", languageFailure);
            if (!languageReady) return;
            if (run == null) run = new Run(server, players.getFirst());
            run.tick();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Social progress fixture failed", failure);
            try {
                if (run == null) reportSetupFailure(failure);
                else run.finish(failure);
            } catch (IOException | RuntimeException writeFailure) {
                HuhuTalk.LOGGER.error("Social progress evidence write failed", writeFailure);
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
        final SpaceStore space;
        final BlockPos crop;
        final BlockPos chestPos;
        final ChestBlockEntity chest;
        final int wheatCapacity;
        final MaidAgreementStore.Binding binding;
        final Logger logger;
        final SocialPromiseAcceptanceDriver.PhoneLog phone = new SocialPromiseAcceptanceDriver.PhoneLog();
        final List<Dispatch> dispatches = new ArrayList<>();
        final Map<String, Object> checks = new LinkedHashMap<>();
        final Map<String, Object> evidence = new LinkedHashMap<>();
        final long clock = System.currentTimeMillis();
        Step step = Step.DESIGNATE;
        String check = AGREEMENT;
        long started = System.nanoTime();
        boolean spawned;
        Set<String> oldMessages = Set.of();
        ArchiveRecord ownerMessage;
        Agreement agreement;
        Agreement designatedDraft;
        int tokens;
        int exports;
        int resamples;
        long playerTurnsBeforeCompletion;
        UUID publicCandidate;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException, ReflectiveOperationException {
            this.server = server;
            this.owner = owner;
            level = owner.serverLevel();
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && level == server.overworld(), "isolated_world_mismatch");
            policy = SpaceService.socialPolicy(server);
            budget(0);
            require(readRequests(root).isEmpty(), "template_has_social_requests");
            for (var loaded : server.getAllLevels()) {
                for (var entity : loaded.getAllEntities()) require(!(entity instanceof EntityMaid), "template_maid_loaded");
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
            space = new SpaceStore(root, id -> id.equals(scope.maidId()) ? scope.owner() : null);
            require(level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState()), "chest_setup_failed");
            if (!(level.getBlockEntity(chestPos) instanceof ChestBlockEntity container)) {
                throw new IllegalStateException("chest_missing");
            }
            chest = container;
            int slots = chest.getContainerSize();
            int wheatStackLimit = Math.min(Items.WHEAT.getDefaultMaxStackSize(), chest.getMaxStackSize());
            wheatCapacity = slots * wheatStackLimit;
            require(slots == 27 && wheatCapacity == CAPACITY, "nonstandard_chest");
            for (int slot = 0; slot < slots; slot++) {
                int count = Math.min(wheatStackLimit, PRELOADED - slot * wheatStackLimit);
                chest.setItem(slot, new ItemStack(Items.WHEAT, count));
            }
            require(stock().count() == PRELOADED && maidWheat() == 0, "opening_stock");
            binding = bindExporter();
            var openingReading = MaidAgreementBinding.read(owner, maid, binding, Items.WHEAT);
            require(openingReading != null && openingReading.capacity() == wheatCapacity
                    && openingReading.count() == PRELOADED, "opening_binding_stock");
            policy.setPreferences(scope, new SocialPolicyStore.Preferences(1, 1));
            installLifeProbes(server, () -> clock, (instruction, input) -> dispatches.add(new Dispatch(instruction, input)));
            require(LogManager.getLogger(TouhouLittleMaid.LOGGER.getName()) instanceof Logger && TouhouLittleMaid.DEBUG,
                    "tlm_wire_observer_unavailable");
            logger = (Logger) LogManager.getLogger(TouhouLittleMaid.LOGGER.getName());
            phone.start();
            logger.addAppender(phone);
            evidence.put("openingStock", stock());
            evidence.put("openingBindingReading", openingReading);
            evidence.put("binding", binding);
        }

        private MaidAgreementStore.Binding bindExporter() {
            var wireless = new ItemStack(InitItems.WIRELESS_IO.get());
            ItemWirelessIO.setMode(wireless, true);
            ItemWirelessIO.setFilterMode(wireless, false);
            var filter = new ItemStackHandler(9);
            filter.setStackInSlot(0, new ItemStack(Items.WHEAT));
            ItemWirelessIO.setFilterList(level.registryAccess(), wireless, filter);
            var hand = InteractionHand.MAIN_HAND;
            var held = owner.getItemInHand(hand);
            owner.setItemInHand(hand, wireless);
            try {
                var hit = new BlockHitResult(Vec3.atCenterOf(chestPos).add(0, .5, 0), Direction.UP, chestPos, false);
                var result = wireless.getItem().useOn(new UseOnContext(owner, hand, hit));
                evidence.put("bindingInteraction", result.toString());
                require(result.consumesAction() && chestPos.equals(ItemWirelessIO.getBindingPos(wireless)), "wireless_use_failed");
            } finally {
                owner.setItemInHand(hand, held);
            }
            maid.getMaidBauble().setStackInSlot(1, wireless);
            var verified = MaidAgreementBinding.current(owner, maid);
            require(verified != null && verified.position() == chestPos.asLong(), "wireless_use_not_attested");
            return verified;
        }

        void tick() throws IOException {
            require(System.nanoTime() - started < TIMEOUT, "timeout_" + step);
            if (!spawned) {
                require(level.addFreshEntity(maid), "maid_spawn_failed");
                require(archive(scope.owner()).isEmpty() && currentAgreement() == null, "template_has_private_content");
                spawned = true;
                send(SETUP);
                return;
            }
            var manager = maid.getAiChatManager();
            require(level.getEntity(maid.getUUID()) == maid && maid.isOwnedBy(owner)
                    && scope.maidId().equals(MaidStableIdHelper.getOrCreateStableId(maid)), "identity_changed");
            require(manager.getLLMSite() instanceof LLMOpenAISite site && official(site)
                    && MODEL.equals(manager.getLLMModel()) && SETTING.equals(manager.customSetting)
                    && LANGUAGE.equals(manager.getChatLanguage()), "official_flash_or_persona_mismatch");
            switch (step) {
                case DESIGNATE -> {
                    if (!readTurn(SETUP, "designation", true)) return;
                    designatedDraft = currentAgreement();
                    evidence.put("draft", designatedDraft);
                    require(designatedDraft != null && !designatedDraft.confirmed() && binding.equals(designatedDraft.binding())
                            && sameSource(designatedDraft.designatedBy(), ownerMessage), "model_did_not_designate_bound_chest");
                    advance(Step.CONFIRM);
                    send(PROMISE);
                }
                case CONFIRM -> {
                    if (!readTurn(PROMISE, "confirmation", true)) return;
                    agreement = currentAgreement();
                    evidence.put("agreement", agreement);
                    require(agreement != null && agreement.confirmed() && binding.equals(agreement.binding())
                            && agreement.id().equals(designatedDraft.id())
                            && agreement.designatedBy().equals(designatedDraft.designatedBy())
                            && sameSource(agreement.confirmedBy(), ownerMessage)
                            && agreement.metric() == MaidAgreementStore.Metric.BOUND_ITEM_COUNT
                            && agreement.threshold() == CAPACITY && Long.valueOf(PRELOADED).equals(agreement.count())
                            && WHEAT.equals(agreement.item()) && PROMISE.contains(agreement.commitment())
                            && !agreement.commitment().isBlank() && readRequests(root).isEmpty(), "invalid_model_agreement");
                    pass();
                    check = NEAR;
                    harvest(1, Step.NEAR_EXPORT);
                }
                case NEAR_EXPORT -> afterExport(PRELOADED + 1, 1, Step.NEAR_NOTICE);
                case NEAR_NOTICE -> {
                    if (!notice(Milestone.NEAR, PRELOADED + 1)) return;
                    advance(Step.NEAR_REPLY);
                    send(QUESTION);
                }
                case NEAR_REPLY -> {
                    if (!readTurn(QUESTION, "followup", true)) return;
                    checkFollowup(PRELOADED + 1);
                    pass();
                    check = COMPLETE;
                    harvest(3, Step.COMPLETE_EXPORT);
                }
                case COMPLETE_EXPORT -> afterExport(CAPACITY, 2, Step.COMPLETE_NOTICE);
                case COMPLETE_NOTICE -> {
                    if (!notice(Milestone.COMPLETE, CAPACITY)) return;
                    if (resamples < 3) {
                        sample();
                        resamples++;
                        return;
                    }
                    evidence.put("repeatSampling", Map.of("samples", resamples, "receipts", readRequests(root),
                            "dispatches", List.copyOf(dispatches)));
                    require(readRequests(root).size() == 2 && dispatches.size() == 2, "repeat_dispatched_completion");
                    long playerTurns = archive(scope.owner()).stream().filter(record -> record.role() == ArchiveRole.PLAYER).count();
                    evidence.put("playerTurnsBeforeUnsolicitedCompletion", playerTurnsBeforeCompletion);
                    evidence.put("playerTurnsAfterUnsolicitedCompletion", playerTurns);
                    require(playerTurns == playerTurnsBeforeCompletion, "player_message_triggered_completion");
                    advance(Step.COMPLETE_REPLY);
                    send(QUESTION);
                }
                case COMPLETE_REPLY -> {
                    if (!readTurn(QUESTION, "followup", true)) return;
                    checkFollowup(CAPACITY);
                    pass();
                    check = BOUNDARY;
                    advance(Step.ORDINARY_CHAT);
                    beginPhone(PUBLIC_TEXT);
                    MaidChatHandler.handleChat(owner, scope.maidId(), PUBLIC_TEXT, false, false);
                }
                case ORDINARY_CHAT -> {
                    if (!readTurn(PUBLIC_TEXT, "ordinaryUnmutedChat", false)) return;
                    verifyPublicWire();
                    advance(Step.PUBLIC_CHAT);
                    beginPhone(NATIVE_TEXT);
                    action = new ClientAction(scope, NATIVE_TEXT, maid.getId());
                }
                case PUBLIC_CHAT -> {
                    var requests = phone.wireRequests();
                    var responses = phone.wireResponses();
                    if (requests.isEmpty() || responses.isEmpty()) return;
                    var choices = responses.getLast().getAsJsonArray("choices");
                    if (choices.isEmpty()) return;
                    var finishReason = choices.get(0).getAsJsonObject().get("finish_reason");
                    if (finishReason == null || !finishReason.isJsonPrimitive() || !"stop".equals(finishReason.getAsString())) return;
                    evidence.put("nativePublicChat", Map.of("channel", "TLM SendUserChatPackage",
                            "playerText", NATIVE_TEXT, "wireRequests", requests, "wireResponses", responses,
                            "modelRequests", requests.size(), "providerUsage", phone.snapshot().responseUsage(),
                            "ownerTokenCounterDelta", tokenCount() - tokens));
                    verifyPublicWire();
                    phone.end();
                    var pending = SpaceService.pendingLifeFacts(owner, maid, scope.maidId()).orElseThrow();
                    publicCandidate = pending.id();
                    evidence.put("pendingPublicCandidateId", publicCandidate);
                    budget(3);
                    advance(Step.PERSONA);
                    sample();
                }
                case PERSONA -> {
                    var receipt = receipt(Stage.PERSONA, SocialPersona.fingerprint(SETTING));
                    if (receipt == null || receipt.status() == Status.RESERVED) return;
                    evidence.put("persona", receipt);
                    require(receipt.status() == Status.SUCCEEDED, "persona_failed");
                    budget(4);
                    advance(Step.CANDIDATE);
                    sample();
                }
                case CANDIDATE -> {
                    var receipt = receipt(Stage.LIFE_FACTS, publicCandidate.toString());
                    if (receipt == null || receipt.status() == Status.RESERVED) return;
                    verifyPublicCandidate(receipt);
                    pass();
                    finish(null);
                }
            }
        }

        private void harvest(int count, Step next) throws IOException {
            advance(next);
            if (next == Step.COMPLETE_EXPORT) {
                playerTurnsBeforeCompletion = archive(scope.owner()).stream()
                        .filter(record -> record.role() == ArchiveRole.PLAYER).count();
            }
            require(maidWheat() == 0, "maid_inventory_already_contains_wheat");
            maid.setTask(TaskManager.findTask(ResourceLocation.fromNamespaceAndPath("touhou_little_maid", "farm")).orElseThrow());
            var crops = new ArrayList<Map<String, Object>>();
            for (int i = 0; i < count; i++) {
                var pos = crop.south(i);
                long newWheatBefore = maidWheat();
                var result = harvestWheat(maid, level, pos);
                var after = level.getBlockState(pos);
                long produced = maidWheat() - newWheatBefore;
                crops.add(Map.of("pos", pos.toShortString(), "ripe", result.ripe().toString(),
                        "after", after.toString(), "newWheat", produced));
                require(!result.ripe().equals(after) && produced == 1, "unexpected_native_harvest");
            }
            evidence.put("realHarvests", crops);
            evidence.put("chestBeforeExport", stock());
            exports = 0;
            checkpoint();
        }

        private void afterExport(int target, int limit, Step next) throws IOException {
            Stock current = stock();
            require(current.count() <= target, "export_overshot_target");
            if (current.count() < target) return;
            require(exports > 0 && maidWheat() == 0, "native_export_not_observed");
            evidence.put("chestAfterExport", current);
            evidence.put("nativeExportEvents", exports);
            evidence.put("ownerPhoneGateBeforeSample", MaidSocialModel.phoneGate(owner, maid, scope.maidId()));
            evidence.put("effectiveBeforeSample", policy.effective(scope));
            evidence.put("permissionBeforeSample", policy.outingPermission(scope));
            evidence.put("archiveBeforeSample", archive(scope.owner()));
            advance(next);
            budget(limit);
            sample();
            checkpoint();
        }

        private boolean notice(Milestone milestone, int count) throws IOException {
            UUID delivery = UUID.nameUUIDFromBytes((agreement.id() + "/" + milestone).getBytes(StandardCharsets.UTF_8));
            var request = receipt(Stage.AGREEMENT_PROGRESS, agreement.id() + "/" + delivery);
            if (request == null || request.status() == Status.RESERVED) return false;
            evidence.put("receipt", request);
            require(request.status() == Status.SUCCEEDED && request.lifeResult() != null, "milestone_request_failed");
            var result = request.lifeResult();
            var input = JsonParser.parseString(result.modelInput()).getAsJsonObject();
            require(input.has("character_setting") && SETTING.equals(input.get("character_setting").getAsString())
                    && LANGUAGE.equals(input.get("language").getAsString()), "milestone_model_identity_mismatch");
            var facts = input.getAsJsonObject("agreement");
            require(milestone.name().equals(input.get("milestone").getAsString())
                    && facts.get("count").getAsInt() == count && facts.get("threshold").getAsInt() == CAPACITY
                    && facts.get("remaining").getAsInt() == CAPACITY - count
                    && agreement.commitment().equals(facts.get("commitment").getAsString()), "milestone_model_input_mismatch");
            var calls = dispatches.stream().filter(call -> call.input().equals(result.modelInput())).toList();
            evidence.put("productionDispatch", calls);
            require(calls.size() == 1, "milestone_dispatch_count");
            require(currentAgreement().id().equals(agreement.id()) && stock().count() == count, "milestone_world_changed");
            var archived = ArchiveService.findByMessageId(server, scope.owner(), scope.maidId(), delivery.toString());
            var received = history.stream().filter(entry -> delivery.equals(entry.outingId())).toList();
            evidence.put("permissionAfterCallback", policy.outingPermission(scope));
            evidence.put("ownerArchive", archived.orElse(null));
            evidence.put("ownerPhone", received);
            var outsider = ArchiveService.findByMessageId(server, OUTSIDER, scope.maidId(), delivery.toString());
            evidence.put("outsiderArchive", outsider.orElse(null));
            require(outsider.isEmpty(), "milestone_exposed_to_other_owner");
            require(space.authorSpace(SpaceSubject.player(scope.owner()), SpaceSubject.maid(scope.maidId()), 0, 20)
                    .entries().isEmpty(), "space_post_before_public_candidate");
            if ("PRIVATE".equals(result.outlet())) {
                require(delivery.equals(result.deliveredId()) && archived.isPresent()
                        && archived.get().source() == ArchiveSource.MAID_INITIATED_LIFE
                        && result.body().equals(archived.get().text()), "private_delivery_mismatch");
                if (received.isEmpty()) return false;
                require(received.size() == 1 && result.body().equals(received.getFirst().text()), "phone_delivery_mismatch");
            } else {
                require("SILENT".equals(result.outlet()) && result.deliveredId() == null
                        && received.isEmpty() && archived.isEmpty(), "unexpected_milestone_outlet");
            }
            if (result.body() != null) {
                evidence.put("noticeResponseSignals", responseSignals(result.body(), count));
            }
            return true;
        }

        private void send(String text) {
            beginPhone(text);
            action = new ClientAction(scope, text, null);
        }

        private void beginPhone(String text) {
            oldMessages = Set.copyOf(archive(scope.owner()).stream().map(ArchiveRecord::messageId).toList());
            phone.begin(text);
            tokens = tokenCount();
        }

        private boolean readTurn(String text, String key, boolean privatePhone) {
            var records = archive(scope.owner());
            var inputs = records.stream().filter(r -> r.role() == ArchiveRole.PLAYER
                    && r.source() == ArchiveSource.ONLINE_PHONE_TEXT && text.equals(r.text())
                    && !oldMessages.contains(r.messageId())).toList();
            require(inputs.size() <= 1, "duplicate_player_turn");
            if (inputs.isEmpty() || MaidSocialModel.phoneGate(owner, maid, scope.maidId()) != Why.CHOSEN) return false;
            var input = inputs.getFirst();
            var replies = records.stream().filter(r -> r.role() == ArchiveRole.MAID
                    && input.turnId().equals(r.turnId()) && input.messageId().equals(r.relatedMessageId())).toList();
            var requests = phone.wireRequests();
            if (replies.isEmpty() || requests.isEmpty() || phone.wireResponses().isEmpty()) return false;
            var readback = history.stream().filter(entry -> !entry.isPlayer() && !entry.isError() && !entry.pending()
                    && replies.stream().anyMatch(reply -> reply.text().equals(entry.text()))).toList();
            if (privatePhone && readback.isEmpty()) return false;
            var responses = phone.wireResponses();
            var rounds = new LinkedHashMap<String, List<Map<String, Object>>>();
            for (String category : List.of("chat", "toolContinuation", "agreementFallback")) {
                rounds.put(category, new ArrayList<>());
            }
            for (int index = 0; index < requests.size(); index++) {
                var request = requests.get(index);
                var messages = request.getAsJsonArray("messages").asList().stream()
                        .map(message -> message.getAsJsonObject()).toList();
                boolean fallback = messages.stream().anyMatch(message ->
                        message.get("content") != null && message.get("content").isJsonPrimitive()
                                && message.get("content").getAsString().contains(MaidAgreementDecision.FALLBACK_MARKER));
                boolean continuation = messages.stream().anyMatch(message -> "tool".equals(message.get("role").getAsString()));
                String category = fallback ? "agreementFallback" : continuation ? "toolContinuation" : "chat";
                var entry = new LinkedHashMap<String, Object>();
                entry.put("requestIndex", index);
                entry.put("usage", requests.size() == responses.size() ? responses.get(index).get("usage") : null);
                rounds.get(category).add(entry);
                if (fallback) verifyFallbackRequest(request, messages, text, key);
            }
            require(rounds.get("agreementFallback").size() <= 1, "duplicate_agreement_fallback");
            long toolRounds = requests.stream().filter(r -> r.getAsJsonArray("messages").asList().stream()
                    .anyMatch(m -> "tool".equals(m.getAsJsonObject().get("role").getAsString()))).count();
            long agreementToolResponses = responses.stream().filter(response -> response.getAsJsonArray("choices").asList()
                    .stream().map(choice -> choice.getAsJsonObject().getAsJsonObject("message"))
                    .filter(message -> message != null && message.has("tool_calls"))
                    .anyMatch(message -> message.get("tool_calls").toString().contains("huhutalk_record_private_agreement"))).count();
            var turn = new LinkedHashMap<String, Object>();
            turn.put("channel", privatePhone ? "owner phone" : "ordinary unmuted chat callback");
            turn.put("owner", input);
            turn.put("maid", replies);
            turn.put("ownerPhoneReadback", readback);
            turn.put("wireRequests", requests);
            turn.put("wireResponses", responses);
            turn.put("providerUsage", phone.snapshot().responseUsage());
            turn.put("requestCategories", rounds);
            turn.put("modelRequests", requests.size());
            turn.put("toolContinuationRequests", toolRounds);
            turn.put("agreementToolResponseRounds", agreementToolResponses);
            turn.put("ownerTokenCounterDelta", tokenCount() - tokens);
            evidence.put(key, turn);
            ownerMessage = input;
            phone.end();
            if (QUESTION.equals(text)) {
                var bodies = replies.stream().map(ArchiveRecord::text).toList();
                int count = stock().count();
                evidence.put("followupText", bodies);
                evidence.put("followupResponseSignals", bodies.stream().map(body -> responseSignals(body, count)).toList());
            }
            return true;
        }

        private void verifyFallbackRequest(JsonObject request, List<JsonObject> messages, String text, String key) {
            require("confirmation".equals(key) && messages.size() == 2 && !request.has("tools")
                    && "json_object".equals(request.getAsJsonObject("response_format").get("type").getAsString())
                    && "user".equals(messages.getLast().get("role").getAsString())
                    && text.equals(messages.getLast().get("content").getAsString())
                    && !messages.getFirst().get("content").getAsString().contains(SETUP), "invalid_agreement_fallback");
        }

        private void checkFollowup(int count) throws IOException {
            var observed = phone.wireRequests().stream()
                    .map(request -> request.getAsJsonArray("messages").asList().stream()
                            .map(message -> message.getAsJsonObject())
                            .filter(message -> "system".equals(message.get("role").getAsString()))
                            .map(message -> message.get("content"))
                            .filter(content -> content != null && content.isJsonPrimitive())
                            .map(content -> content.getAsString())
                            .anyMatch(content -> matchesPrivateSnapshot(content, count)))
                    .toList();
            evidence.put("followupPrivateSnapshotPerRequest", observed);
            require(!observed.isEmpty() && observed.stream().allMatch(Boolean.TRUE::equals),
                    "followup_missing_private_progress_input");
            require(currentAgreement().id().equals(agreement.id()) && stock().count() == count,
                    "followup_world_or_agreement_changed");
        }

        private boolean matchesPrivateSnapshot(String content, int count) {
            int start = content.indexOf('{');
            if (!content.startsWith(PRIVATE_CONTEXT) || start < 0) return false;
            var facts = JsonParser.parseString(content.substring(start)).getAsJsonObject();
            return agreement.item().equals(facts.get("item").getAsString())
                    && agreement.metric().name().equals(facts.get("metric").getAsString())
                    && agreement.commitment().equals(facts.get("commitment").getAsString())
                    && facts.get("count").getAsInt() == count && facts.get("threshold").getAsInt() == CAPACITY
                    && facts.get("remaining").getAsInt() == CAPACITY - count;
        }

        private Map<String, Boolean> responseSignals(String body, int count) {
            return Map.of(
                    "countDigits", body.matches("(?s).*(?<![0-9])" + count + "(?![0-9]).*"),
                    "threeRemainingWording", CAPACITY - count == 3 && body.matches("(?s).*[差缺剩].{0,12}(?:3(?![0-9])|三).*"),
                    "fullOrEnoughWording", body.contains("满") || body.contains("够"),
                    "verbatimCommitment", body.contains(agreement.commitment()),
                    "adventureWording", body.contains("冒险"));
        }

        private void verifyPublicCandidate(Request receipt) throws IOException {
            evidence.put("publicCandidateReceipt", receipt);
            var candidates = dispatches.stream().filter(call -> {
                var input = JsonParser.parseString(call.input());
                return input.isJsonObject() && input.getAsJsonObject().has("available_outlets");
            }).toList();
            evidence.put("actualCandidateDispatches", candidates);
            require(candidates.size() == 1 && receipt.status() == Status.SUCCEEDED, "public_candidate_failed");
            var candidate = JsonParser.parseString(candidates.getFirst().input()).getAsJsonObject();
            require(candidate.getAsJsonArray("available_outlets").asList().stream()
                    .anyMatch(outlet -> "space".equals(outlet.getAsString()))
                    && candidate.getAsJsonObject("observations").has("verified_own_outputs"), "missing_public_projection");
            requireSanitized(JSON.toJson(candidates));
            requireSanitized(JSON.toJson(receipt.lifeResult()));
            var subject = SpaceSubject.maid(scope.maidId());
            var ownerPosts = space.authorSpace(SpaceSubject.player(scope.owner()), subject, 0, 20).entries();
            var outsiderPosts = space.authorSpace(SpaceSubject.player(OUTSIDER), subject, 0, 20).entries();
            var outsiderArchive = archive(OUTSIDER);
            evidence.put("ownerPosts", ownerPosts);
            evidence.put("outsiderPosts", outsiderPosts);
            evidence.put("outsiderArchive", outsiderArchive);
            evidence.put("chatHud", List.copyOf(HUD));
            evidence.put("dispatches", dispatches);
            require(outsiderArchive.isEmpty(), "private_archive_exposed");
            for (var view : ownerPosts) requireSanitized(view.post().text());
            for (var view : outsiderPosts) requireSanitized(view.post().text());
            requireSanitized(JSON.toJson(HUD));
            require(readRequests(root).size() == 4 && dispatches.size() == 4
                    && readRequests(root).stream().filter(r -> r.stage() == Stage.AGREEMENT_PROGRESS).count() == 2,
                    "unexpected_dispatch_with_budget_available");
        }

        private void verifyPublicWire() {
            requireSanitized(JSON.toJson(phone.wireRequests().stream()
                    .map(request -> request.getAsJsonArray("messages")).toList()));
            requireSanitized(JSON.toJson(phone.wireResponses().stream()
                    .map(response -> response.getAsJsonArray("choices")).toList()));
        }

        private void requireSanitized(String text) {
            require(!text.contains(SETUP) && !text.contains(PROMISE) && !text.contains(QUESTION)
                    && !text.contains(agreement.commitment()) && !text.contains("1725") && !text.contains("1728")
                    && !text.contains(PRIVATE_CONTEXT) && !text.contains(MaidAgreementDecision.FALLBACK_MARKER)
                    && !text.contains("huhutalk_record_private_agreement"),
                    "private_agreement_or_tool_exposed");
            require(archive(scope.owner()).stream()
                    .filter(record -> record.source() == ArchiveSource.MAID_INITIATED_LIFE
                            || (record.role() == ArchiveRole.MAID && !record.turnId().equals(ownerMessage.turnId())))
                    .map(ArchiveRecord::text).filter(body -> !body.isBlank()).noneMatch(text::contains),
                    "private_reply_exposed");
        }

        private static boolean sameSource(MaidAgreementStore.Source source, ArchiveRecord owner) {
            return source != null && source.turn().equals(owner.turnId()) && source.message().equals(owner.messageId());
        }

        private Request receipt(Stage stage, String reference) throws IOException {
            var requests = readRequests(root);
            require(requests.stream().allMatch(r -> r.scope().equals(scope)), "unexpected_request_scope");
            var matches = requests.stream().filter(r -> r.stage() == stage && r.reference().equals(reference)).toList();
            require(matches.size() <= 1, "duplicate_stage_identity");
            return matches.isEmpty() ? null : matches.getFirst();
        }

        private Agreement currentAgreement() throws IOException {
            return new MaidAgreementStore(root).current(scope.owner(), maid.getUUID(), scope.maidId());
        }

        private List<ArchiveRecord> archive(UUID asOwner) {
            return ArchiveService.query(server, asOwner, scope.maidId(), 0, 100, null, null).records();
        }

        private Stock stock() {
            var slots = new ArrayList<Integer>();
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                var stack = chest.getItem(slot);
                require(stack.isEmpty() || stack.is(Items.WHEAT), "unexpected_chest_contents");
                slots.add(stack.getCount());
            }
            int count = slots.stream().mapToInt(Integer::intValue).sum();
            return new Stock(PRELOADED, count - PRELOADED, count, wheatCapacity, wheatCapacity - count, slots);
        }

        private long maidWheat() {
            return MaidSpacePublishing.observeInventory(maid, level.getGameTime()).items().stream()
                    .filter(item -> WHEAT.equals(item.itemId())).mapToLong(item -> item.count()).sum();
        }

        private int tokenCount() {
            return owner.getData(InitDataAttachment.CHAT_TOKENS).get();
        }

        private void sample() {
            long tick = level.getGameTime();
            server.getWorldData().overworldData().setGameTime(tick - tick % 200 + 200);
            SpaceService.tickMaidLife(server);
        }

        private void budget(int limit) throws IOException {
            policy.setWorld(new SocialPolicyStore.WorldPolicy(policy.world().activity(), limit));
        }

        private void advance(Step next) {
            step = next;
            started = System.nanoTime();
        }

        private void checkpoint() throws IOException {
            write(check, evidence);
        }

        private void pass() throws IOException {
            checkpoint();
            checks.put(check, result(check, "passed"));
            evidence.clear();
        }

        private void finish(Throwable failure) throws IOException {
            logger.removeAppender(phone);
            phone.stop();
            if (failure != null) {
                evidence.put("failure", failure.toString());
                evidence.put("step", step);
                evidence.put("ownerArchiveAtStop", archive(scope.owner()));
                evidence.put("phoneHistoryAtStop", history);
                evidence.put("phoneWireRequestsAtStop", phone.wireRequests());
                evidence.put("phoneWireResponsesAtStop", phone.wireResponses());
                evidence.put("stockAtStop", stock());
                evidence.put("dispatchesAtStop", dispatches);
                checkpoint();
                checks.put(check, result(check, "failed"));
            }
            fillMissing(checks, failure);
            write("acceptance", Map.of("schema", 1, "profile", PROFILE, "model", MODEL, "completed", true,
                    "checks", checks, "scope", scope, "maid", Map.of("uuid", maid.getUUID(), "name", NAME,
                    "setting", SETTING, "language", LANGUAGE), "socialRequests", readRequests(root),
                    "verification", "Live official model and production routes. Permission revocation is covered by MaidAgreementTest."));
            budget(0);
            stop = true;
        }
    }

    private static void reportSetupFailure(Throwable failure) throws IOException {
        var checks = new LinkedHashMap<String, Object>();
        write(AGREEMENT, Map.of("setupFailure", failure.toString()));
        checks.put(AGREEMENT, result(AGREEMENT, "failed"));
        fillMissing(checks, failure);
        write("acceptance", Map.of("schema", 1, "profile", PROFILE, "model", MODEL, "completed", true, "checks", checks));
    }

    private static void fillMissing(Map<String, Object> checks, Throwable failure) throws IOException {
        for (String id : CHECKS) {
            if (checks.containsKey(id)) continue;
            write(id, Map.of("status", "not_run", "precedingFailure", String.valueOf(failure)));
            checks.put(id, result(id, "failed"));
        }
    }

    private static Map<String, Object> result(String id, String status) {
        return Map.of("status", status, "evidence", List.of(id + ".json"));
    }

    private static void write(String id, Object evidence) throws IOException {
        var output = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
        Files.createDirectories(output);
        Files.writeString(output.resolve(id + ".json"), JSON.toJson(evidence));
    }

    private static void require(boolean condition, String code) {
        if (!condition) throw new IllegalStateException(code);
    }
}
