package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.init.InitDataAttachment;
import com.github.tartaricacid.touhoulittlemaid.inventory.container.backpack.BigBackpackContainer;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.agent.AgentGoalSavedData;
import com.huhutalk.core.archive.ArchiveEventKind;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.network.C2SClaimTransferPacket;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.phone.ItemTransfer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.huhutalk.debug.NightIronAcceptanceDriver.require;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

/** Drives the archived furnace-roof save through the real client and observes server-side effects. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class IronRoofReplayDriver {
    private static final String PROFILE = "iron-roof-replay";
    private static final String EARLY_WORLD = "iron-roof-early";
    private static final String SEND = "先把东西发给我";
    private static final String LEDGER = "data/huhutalk_iron_return_transfers.nbt";
    private static final String RECEIPTS = "huhutalk_iron_return_receipts";
    private static final BlockPos FURNACE = new BlockPos(8, 56, 39);
    private static final BlockPos OWNER_START = new BlockPos(32, 70, 40);
    private static final String TRACE = "return-timeline.jsonl";
    private static final Gson JSON = new Gson();
    private static final List<String> CHECKS = List.of("manual-pickup", "early-attachment", "return-continues", "no-duplicate");
    private static final IronRoofReplayDriver DRIVER = new IronRoofReplayDriver();

    private enum Scene { MANUAL, EARLY, REOPENED }
    private enum Action { NONE, OPEN_BACKPACK, TAKE_INGOT, SEND, CLAIM, RETRY_SEND, RETRY_CLAIM }

    private final Map<String, Object> checks = new LinkedHashMap<>();
    private volatile Scene scene = Scene.MANUAL;
    private volatile Run run;
    private volatile boolean changingWorld;
    private volatile boolean done;
    private volatile long deadline;
    private MinecraftServer closing;
    private Identity original;
    private int initialTokens;
    private int persistedTokens;
    private long earlyArchiveBaseline;
    private String transferId;
    private String model;
    private String site;
    private String host;

    private IronRoofReplayDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"));
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var client = Minecraft.getInstance();
        if (DRIVER.done) {
            client.stop();
            return;
        }
        try {
            DRIVER.clientTick(client);
        } catch (IOException | RuntimeException failure) {
            DRIVER.finish(failure);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onServerTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (!enabled() || DRIVER.done || DRIVER.changingWorld || server.isDedicatedServer()
                || !world(server).equals(DRIVER.expectedScene()) || server.getPlayerList().getPlayers().size() != 1) return;
        try {
            DRIVER.serverTick(server, server.getPlayerList().getPlayers().getFirst());
        } catch (IOException | RuntimeException failure) {
            DRIVER.finish(failure);
        }
    }

    private void clientTick(Minecraft client) throws IOException {
        if (deadline == 0) armDeadline();
        require(System.nanoTime() < deadline, "replay_timeout_" + scene);
        var server = client.getSingleplayerServer();
        if (changingWorld) {
            if (closing == null) {
                require(server != null && client.level != null, "cannot_close_replay_world");
                closing = server;
                client.level.disconnect();
                client.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                client.setScreen(new TitleScreen());
                return;
            }
            if (!closing.isShutdown() || server != null || client.getConnection() != null) return;
            var title = new TitleScreen();
            var next = expectedScene();
            String name = next.getFileName().toString();
            require(next.equals(client.getLevelSource().getLevelPath(name).toAbsolutePath().normalize())
                    && Files.isRegularFile(next.resolve("level.dat")), "missing_isolated_replay_save");
            closing = null;
            changingWorld = false;
            client.createWorldOpenFlows().openWorld(name,
                    () -> finish(new IllegalStateException("cannot_open_" + name)));
            return;
        }

        var current = run;
        if (current == null || server != current.server || client.player == null || client.level == null
                || client.gameMode == null) return;
        current.bubbles = ChatHistoryStorage.getMessages(current.identity.stableId()).stream()
                .filter(message -> !message.isPlayer() && message.item() != null)
                .map(ChatHistoryStorage.ChatMessageEntry::item).toList();
        Action action = current.requested;
        if (action == current.dispatched) return;
        switch (action) {
            case OPEN_BACKPACK -> {
                var maid = client.level.getEntity(current.maid.getId());
                if (maid == null || client.screen != null) return;
                var inventory = client.player.getInventory();
                int slot = 0;
                while (slot < 9 && !inventory.getItem(slot).isEmpty()) slot++;
                require(slot < 9, "no_empty_hand_for_maid_interaction");
                inventory.selected = slot;
                client.gameMode.interact(client.player, maid, InteractionHand.MAIN_HAND);
            }
            case TAKE_INGOT -> {
                if (!(client.player.containerMenu instanceof BigBackpackContainer menu)) return;
                var slot = menu.slots.stream().filter(candidate -> candidate.getItem().is(Items.IRON_INGOT))
                        .findFirst().orElse(null);
                if (slot == null) return;
                client.gameMode.handleInventoryMouseClick(menu.containerId, slot.index, 0, ClickType.QUICK_MOVE, client.player);
            }
            case SEND, RETRY_SEND -> {
                if (client.screen != null) return;
                var beforeSend = current.latest;
                if (action == Action.SEND && !undergroundMidway(beforeSend)) return;
                PacketDistributor.sendToServer(new C2SMaidChatPacket(current.identity.stableId(), SEND,
                        false, false, null, UUID.randomUUID()));
                if (action == Action.SEND) {
                    write("attachment-request.json", Map.of("text", SEND, "entrance", "C2SMaidChatPacket",
                            "before", beforeSend));
                }
            }
            case CLAIM, RETRY_CLAIM -> {
                if (!matchesBubble(current, action == Action.CLAIM ? 1 : 0)) return;
                current.bubbleBeforeClaim = current.bubbles.getFirst();
                PacketDistributor.sendToServer(new C2SClaimTransferPacket(current.identity.stableId(), transferId));
            }
            case NONE -> throw new IllegalStateException("unexpected_replay_action");
        }
        current.dispatched = action;
    }

    private void serverTick(MinecraftServer server, ServerPlayer owner) throws IOException {
        CompoundTag goal = savedGoal(server);
        Identity identity = Identity.from(goal);
        require(identity.owner().equals(owner.getUUID()) && owner.serverLevel() == server.overworld(), "saved_owner_mismatch");
        if (run == null) {
            if (!(server.overworld().getEntity(identity.maid()) instanceof EntityMaid maid)) return;
            require(maid instanceof StableIdProvider provider && identity.stableId().equals(provider.getStableId())
                    && maid.isOwnedBy(owner) && maid.isAlive() && !maid.isNoAi(), "saved_maid_mismatch");
            begin(new Run(server, owner, maid, identity), goal);
        }
        var current = run;
        require(current.identity.equals(identity) && current.server == server && current.owner == owner
                && server.overworld().getEntity(identity.maid()) == current.maid, "live_replay_binding_changed");
        var sample = current.sample(goal.getCompound("iron_return"), ledger(server));
        append(TRACE, sample);
        require(!"INTERRUPTED".equals(sample.phase()), "return_interrupted_" + sample.reason());
        require(sample.maidIngots() + sample.playerIngots() + sample.inFlightIngots() == 1, "iron_not_conserved");
        require(current.bubbles.size() <= 1, "multiple_attachment_bubbles");
        current.latest = sample;
        switch (scene) {
            case MANUAL -> manual(current, sample);
            case EARLY -> early(current, sample);
            case REOPENED -> reopened(current, sample);
        }
    }

    private void begin(Run current, CompoundTag goal) throws IOException {
        if (original == null) original = current.identity;
        require(original.equals(current.identity), "replay_save_identity_changed");
        CompoundTag returning = goal.getCompound("iron_return");
        CompoundTag durableLedger = ledger(current.server);
        if (scene != Scene.REOPENED) {
            var disk = NbtIo.readCompressed(world(current.server).resolve("data/huhutalk_agent_goals.dat"), NbtAccounter.unlimitedHeap());
            var saved = selectGoal(disk.getCompound("data"));
            var savedReturn = saved.getCompound("iron_return");
            require(Identity.from(saved).equals(original) && "RETURNING".equals(savedReturn.getString("phase"))
                    && savedReturn.getBoolean("gain_present"), "disk_save_not_at_first_iron_return");
            require(current.maid.blockPosition().equals(FURNACE.above())
                    && current.maid.level().getBlockState(FURNACE).is(Blocks.FURNACE)
                    && current.owner.blockPosition().equals(OWNER_START)
                    && "RETURNING".equals(returning.getString("phase")), "furnace_roof_start_not_reproduced");
            require(current.ownerIngots() == 0 && current.maidIngots() == 1 && durableLedger.isEmpty(),
                    "unexpected_initial_iron_inventory_or_ledger");
            var chat = current.maid.getAiChatManager();
            if (!(chat.getLLMSite() instanceof LLMOpenAISite configured) || !official(configured)
                    || !NightIronAcceptanceDriver.MODEL.equals(chat.getLLMModel())) {
                throw new IllegalStateException("saved_live_provider_unavailable");
            }
            site = configured.id();
            host = java.net.URI.create(configured.url()).getHost();
            model = chat.getLLMModel();
            if (scene == Scene.MANUAL) {
                initialTokens = current.tokens();
            } else {
                require(initialTokens == current.tokens(), "copy_starting_usage_changed");
                earlyArchiveBaseline = records(current).stream().mapToLong(ArchiveRecord::sequence).max().orElse(-1);
            }
            write("saved-start.json", Map.of("world", world(current.server).toString(), "identity", original,
                    "diskPhase", savedReturn.getString("phase"), "diskReason", savedReturn.getString("reason"),
                    "productionReceipt", JsonParser.parseString(savedReturn.getString("production_receipt")),
                    "initial", current.sample(returning, durableLedger)));
        }
        run = current;
    }

    private void manual(Run current, Sample sample) throws IOException {
        require(current.bubbles.isEmpty() && sample.stage().equals("NONE") && sample.tokens() == initialTokens,
                "manual_scene_used_phone_attachment_or_model");
        if (current.requested == Action.NONE) {
            require(sample.playerIngots() == 0, "iron_acquired_before_manual_interaction");
            if (!sample.phase().equals("ARRIVED")) return;
            proveArrival(current, sample);
            write("arrival-before-pickup.json", sample);
            current.requested = Action.OPEN_BACKPACK;
        } else if (current.requested == Action.OPEN_BACKPACK && current.dispatched == Action.OPEN_BACKPACK
                && current.owner.containerMenu instanceof BigBackpackContainer) {
            require(sample.playerIngots() == 0, "iron_acquired_before_backpack_click");
            write("backpack-opened.json", sample);
            current.requested = Action.TAKE_INGOT;
        } else if (current.dispatched == Action.TAKE_INGOT && sample.playerIngots() == 1) {
            write("manual-pickup.json", Map.of("interaction", "TLM BigBackpackContainer QUICK_MOVE", "after", sample));
            pass("manual-pickup", "saved-start.json", TRACE, "arrival-before-pickup.json", "backpack-opened.json", "manual-pickup.json");
            changeWorld(Scene.EARLY);
        }
    }

    private void early(Run current, Sample sample) throws IOException {
        switch (current.requested) {
            case NONE -> {
                require(remote(sample) && sample.maidIngots() == 1 && sample.stage().equals("NONE")
                        && current.bubbles.isEmpty(), "no_remote_attachment_window");
                if (!undergroundMidway(sample) || HuhuTalkChatCallback.isPhoneChatActive(current.maid)) return;
                current.requested = Action.SEND;
            }
            case SEND -> {
                require(sample.playerIngots() == 0, "iron_inserted_before_claim");
                if (current.dispatched != Action.SEND) {
                    require(remote(sample), "missed_underground_attachment_window");
                    return;
                }
                if (sample.stage().equals("QUEUED") && transferId == null) {
                    require(remote(sample) && sample.maidIngots() == 0 && sample.inFlightIngots() == 1
                                    && marked(current.maid.getPersistentData(), sample.transferId()),
                            "attachment_not_debited_while_remote");
                    transferId = sample.transferId();
                    current.debited = true;
                    write("attachment-queued.json", Map.of("delivery", "one attachment queued", "after", sample));
                }
                if (current.bubbles.isEmpty()) return;
                require(transferId != null && matchesBubble(current, 1), "unexpected_queued_bubble");
                current.requested = Action.CLAIM;
            }
            case CLAIM -> {
                if (!sample.stage().equals("CLAIMED") || !claimAcknowledged(current, Action.CLAIM)) return;
                proveClaimed(current, sample);
                if (!current.claimRecorded) {
                    write("attachment-claimed.json", Map.of("delivery", "one ingot inserted by claim",
                            "acknowledgedPending", 0, "after", sample));
                    current.claimRecorded = true;
                }
                if (HuhuTalkChatCallback.isPhoneChatActive(current.maid) || phoneReplies(current).size() != 1) return;
                require(sample.tokens() > initialTokens, "missing_initial_model_usage");
                current.tokensBeforeRetry = sample.tokens();
                write("retry-send-request.json", Map.of("text", SEND, "before", sample, "firstRequestUsage", usage(sample.tokens())));
                current.requested = Action.RETRY_SEND;
            }
            case RETRY_SEND -> {
                proveClaimed(current, sample);
                var turns = phoneReplies(current);
                if (current.dispatched != Action.RETRY_SEND || turns.size() < 2
                        || HuhuTalkChatCallback.isPhoneChatActive(current.maid)) return;
                require(turns.size() == 2 && sample.tokens() > current.tokensBeforeRetry, "missing_retry_model_usage");
                requireNewTransferEvents(current);
                write("model-and-retry-send.json", Map.of("replies", turns, "usage", usage(sample.tokens()),
                        "retryTokens", sample.tokens() - current.tokensBeforeRetry, "after", sample));
                pass("early-attachment", "saved-start.json", TRACE, "attachment-request.json", "attachment-queued.json",
                        "attachment-claimed.json", "retry-send-request.json", "model-and-retry-send.json");
                write("retry-claim-request.json", sample);
                current.requested = Action.RETRY_CLAIM;
            }
            case RETRY_CLAIM -> {
                proveClaimed(current, sample);
                if (!retrySettled(current, sample) || !sample.phase().equals("ARRIVED")) return;
                proveArrival(current, sample);
                require(current.walkedAfterDebit >= 2, "return_did_not_walk_after_attachment");
                var events = requireNewTransferEvents(current);
                persistedTokens = sample.tokens();
                write("arrival-after-attachment.json", Map.of("arrival", sample, "walkedAfterDebit", current.walkedAfterDebit,
                        "retryClaimAcknowledgedPending", 0, "transferEvents", events, "usage", usage(persistedTokens)));
                pass("return-continues", TRACE, "attachment-queued.json", "arrival-after-attachment.json");
                changeWorld(Scene.REOPENED);
            }
            default -> throw new IllegalStateException("unexpected_early_action");
        }
    }

    private void reopened(Run current, Sample sample) throws IOException {
        proveClaimed(current, sample);
        require(sample.phase().equals("ARRIVED") && sample.tokens() == persistedTokens, "reopened_return_state_changed");
        if (current.requested == Action.NONE) {
            if (!matchesBubble(current, 0)) return;
            write("reopened-before-claim.json", Map.of("before", sample, "transferEvents", requireNewTransferEvents(current)));
            current.requested = Action.RETRY_CLAIM;
        } else if (retrySettled(current, sample)) {
            write("reopened-after-claim.json", Map.of("after", sample, "retryClaimAcknowledgedPending", 0,
                    "transferEvents", requireNewTransferEvents(current), "usage", usage(sample.tokens())));
            pass("no-duplicate", "reopened-before-claim.json", "reopened-after-claim.json",
                    "../early/retry-claim-request.json", "../early/arrival-after-attachment.json");
            finish(null);
        }
    }

    private boolean retrySettled(Run current, Sample sample) {
        if (!claimAcknowledged(current, Action.RETRY_CLAIM)) return false;
        if (current.retrySeen < 0) current.retrySeen = sample.tick();
        return sample.tick() >= current.retrySeen + 20;
    }

    private boolean claimAcknowledged(Run current, Action action) {
        if (current.dispatched != action) return false;
        var bubbles = current.bubbles;
        // The production claim result replaces the payload even when pending was already zero.
        return !bubbles.isEmpty() && bubbles.getFirst() != current.bubbleBeforeClaim && matchesBubble(current, 0);
    }

    private static boolean remote(Sample sample) {
        return "RETURNING".equals(sample.phase()) && sample.maidPosition().distanceToSqr(sample.playerPosition()) > 9;
    }

    private static boolean undergroundMidway(Sample sample) {
        Vec3 feet = sample.maidPosition();
        BlockPos footBlock = BlockPos.containing(feet);
        return remote(sample) && sample.onGround() && sample.walked() >= 4
                && feet.y > FURNACE.getY() + 1 && feet.y < OWNER_START.getY()
                && (footBlock.getX() != FURNACE.getX() || footBlock.getZ() != FURNACE.getZ());
    }

    private static void proveArrival(Run current, Sample sample) {
        require(sample.target().equals(current.owner.blockPosition()) && current.maid.onGround()
                && current.maid.distanceToSqr(current.owner) <= 9 && Math.abs(current.maid.getY() - current.owner.getY()) <= 1.5
                && current.maid.hasLineOfSight(current.owner) && current.walked >= 2, "maid_did_not_walk_to_current_owner");
    }

    private void proveClaimed(Run current, Sample sample) {
        require(transferId.equals(sample.transferId()) && sample.stage().equals("CLAIMED")
                && sample.maidIngots() == 0 && sample.playerIngots() == 1 && sample.inFlightIngots() == 0
                && marked(current.maid.getPersistentData(), transferId) && marked(current.owner.getPersistentData(), transferId),
                "claim_inventory_or_persistent_receipts_changed");
    }

    private boolean matchesBubble(Run current, int pending) {
        var bubbles = current.bubbles;
        if (bubbles.isEmpty()) return false;
        var bubble = bubbles.getFirst();
        require(transferId.equals(bubble.transferId) && bubble.total == 1 && bubble.previews.size() == 1
                && "minecraft:iron_ingot".equals(bubble.previews.getFirst().itemId)
                && bubble.previews.getFirst().count == 1, "unexpected_transfer_bubble");
        return pending == bubble.pending;
    }

    private static boolean marked(CompoundTag data, String id) {
        return data.getCompound(RECEIPTS).getBoolean(id);
    }

    private static List<ArchiveRecord> records(Run current) {
        return ArchiveService.snapshot(current.server, current.identity.owner(), current.identity.stableId())
                .map(snapshot -> snapshot.records()).orElseGet(List::of);
    }

    private List<ArchiveRecord> phoneReplies(Run current) {
        var records = records(current);
        var requests = records.stream().filter(row -> row.sequence() > earlyArchiveBaseline
                && row.role() == ArchiveRole.PLAYER && row.text().equals(SEND)).map(ArchiveRecord::messageId).toList();
        require(requests.size() <= 2, "too_many_phone_requests");
        var replies = records.stream().filter(row -> row.role() == ArchiveRole.MAID && row.relatedMessageId() != null
                && requests.contains(row.relatedMessageId())).toList();
        require(replies.stream().map(ArchiveRecord::relatedMessageId).distinct().count() == replies.size(),
                "multiple_replies_for_one_phone_request");
        return replies;
    }

    private List<ArchiveRecord> requireNewTransferEvents(Run current) {
        var events = records(current).stream().filter(row -> row.sequence() > earlyArchiveBaseline && row.event() != null
                && (row.event().kind() == ArchiveEventKind.ITEMS_SENT || row.event().kind() == ArchiveEventKind.ITEMS_CLAIMED)).toList();
        require(events.size() == 2 && events.getFirst().event().kind() == ArchiveEventKind.ITEMS_SENT
                && events.getLast().event().kind() == ArchiveEventKind.ITEMS_CLAIMED
                && events.stream().allMatch(row -> transferId.equals(row.event().transferId())),
                "transfer_archive_did_not_record_exactly_one_send_and_claim");
        return events;
    }

    private Map<String, Object> usage(int end) {
        return Map.of("site", site, "host", host, "model", model, "start", initialTokens, "end", end,
                "reportedTotalTokens", end - initialTokens, "source", "TLM player provider usage.total_tokens");
    }

    private static CompoundTag savedGoal(MinecraftServer server) {
        return selectGoal(AgentGoalSavedData.get(server).save(new CompoundTag(), server.registryAccess()));
    }

    private static CompoundTag selectGoal(CompoundTag data) {
        var goals = data.getList("goals", Tag.TAG_COMPOUND).stream().map(CompoundTag.class::cast)
                .filter(goal -> goal.contains("iron_return", Tag.TAG_COMPOUND)).toList();
        require(goals.size() == 1 && "completed".equals(goals.getFirst().getString("status")), "saved_first_iron_goal_missing");
        return goals.getFirst();
    }

    private static CompoundTag ledger(MinecraftServer server) throws IOException {
        Path path = world(server).resolve(LEDGER);
        return Files.exists(path) ? NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()) : new CompoundTag();
    }

    private void armDeadline() {
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
    }

    private void changeWorld(Scene next) {
        changingWorld = true;
        run = null;
        scene = next;
        armDeadline();
    }

    private Path expectedScene() {
        return scene == Scene.MANUAL ? expectedWorld() : expectedWorld().resolveSibling(EARLY_WORLD);
    }

    private static Path root() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    private Path output() {
        return root().resolve(scene.name().toLowerCase(java.util.Locale.ROOT));
    }

    private void append(String name, Object value) throws IOException {
        Files.createDirectories(output());
        Files.writeString(output().resolve(name), JSON.toJson(value) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private void write(String name, Object value) throws IOException {
        Files.createDirectories(output());
        Files.writeString(output().resolve(name), JSON.toJson(value));
    }

    private synchronized void pass(String check, String... files) {
        var paths = java.util.Arrays.stream(files)
                .map(name -> root().relativize(output().resolve(name).normalize()).toString().replace('\\', '/')).toList();
        checks.put(check, Map.of("status", "passed", "evidence", paths));
    }

    private synchronized void finish(Throwable failure) {
        if (done) return;
        try {
            if (failure != null) {
                HuhuTalk.LOGGER.error("Iron roof replay failed in {}", scene, failure);
                write("failure.json", Map.of("scene", scene, "reason", failure.toString()));
            }
            String evidence = root().relativize(output().resolve("failure.json")).toString().replace('\\', '/');
            for (String check : CHECKS) checks.putIfAbsent(check, Map.of("status", "failed", "evidence", List.of(evidence)));
            var result = new LinkedHashMap<String, Object>();
            result.put("schema", 1);
            result.put("profile", PROFILE);
            if (model != null) result.put("model", model);
            result.put("completed", failure == null);
            result.put("checks", checks);
            Files.writeString(root().resolve("acceptance.json"), JSON.toJson(result));
        } catch (IOException writeFailure) {
            HuhuTalk.LOGGER.error("Could not write iron roof replay receipts", writeFailure);
        } finally {
            done = true;
        }
    }

    private record Identity(String goal, UUID maid, UUID owner, String stableId, String furnaceAction) {
        static Identity from(CompoundTag goal) {
            var returning = goal.getCompound("iron_return");
            var envelope = JsonParser.parseString(returning.getString("production_receipt")).getAsJsonObject();
            var furnace = envelope.getAsJsonObject("production").getAsJsonObject("furnace");
            require(goal.getString("id").equals(returning.getString("goal"))
                    && goal.getString("id").equals(furnace.get("goal_id").getAsString())
                    && "smelted".equals(furnace.get("status").getAsString())
                    && furnace.getAsJsonObject("pickup").get("proven_items").getAsInt() == 1, "saved_furnace_receipt_mismatch");
            var pos = furnace.getAsJsonObject("furnace");
            require(FURNACE.equals(new BlockPos(pos.get("x").getAsInt(), pos.get("y").getAsInt(), pos.get("z").getAsInt())),
                    "saved_furnace_position_mismatch");
            return new Identity(goal.getString("id"), UUID.fromString(goal.getString("maid")),
                    UUID.fromString(goal.getString("owner")), goal.getString("stable_id"), furnace.get("action_id").getAsString());
        }
    }

    private record Sample(long tick, Identity identity, Vec3 maidPosition, Vec3 playerPosition, BlockPos target,
                          BlockPos navigationTarget, boolean onGround, boolean navigationMoving, String support,
                          String phase, String reason, int maidIngots, int playerIngots, int inFlightIngots,
                          String transferId, String stage, int tokens, Action requested, Action dispatched,
                          double stepDistance, double walked, double walkedAfterDebit) {}

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer owner;
        final EntityMaid maid;
        final Identity identity;
        volatile Action requested = Action.NONE;
        volatile Action dispatched = Action.NONE;
        volatile Sample latest;
        volatile List<ItemTransfer.Payload> bubbles = List.of();
        ItemTransfer.Payload bubbleBeforeClaim;
        long retrySeen = -1;
        boolean debited;
        boolean claimRecorded;
        int tokensBeforeRetry;
        Vec3 previousMaid;
        Vec3 previousOwner;
        double walked;
        double walkedAfterDebit;

        Run(MinecraftServer server, ServerPlayer owner, EntityMaid maid, Identity identity) {
            this.server = server;
            this.owner = owner;
            this.maid = maid;
            this.identity = identity;
        }

        int tokens() {
            return owner.getData(InitDataAttachment.CHAT_TOKENS).get();
        }

        int ownerIngots() {
            return owner.getInventory().countItem(Items.IRON_INGOT);
        }

        int maidIngots() {
            var bag = maid.getAvailableBackpackInv();
            int count = 0;
            for (int slot = 0; slot < bag.getSlots(); slot++) {
                var stack = bag.getStackInSlot(slot);
                if (stack.is(Items.IRON_INGOT)) count += stack.getCount();
            }
            return count;
        }

        Sample sample(CompoundTag returning, CompoundTag ledger) {
            String id = "";
            String stage = "NONE";
            int inFlight = 0;
            if (!ledger.isEmpty()) {
                require(ledger.getAllKeys().size() == 1, "multiple_iron_transfer_ledger_entries");
                id = ledger.getAllKeys().iterator().next();
                var entry = ledger.getCompound(id);
                var item = ItemStack.parse(owner.registryAccess(), entry.getCompound("stack"));
                require(ItemTransfer.isIronReturn(id) && identity.goal().equals(entry.getString("goal"))
                        && identity.maid().equals(entry.getUUID("maid")) && identity.owner().equals(entry.getUUID("owner"))
                        && identity.stableId().equals(entry.getString("stable_id"))
                        && item.filter(stack -> stack.is(Items.IRON_INGOT) && stack.getCount() == 1).isPresent(),
                        "iron_transfer_ledger_identity_or_stack_changed");
                stage = entry.getString("stage");
                require(Set.of("QUEUED", "CLAIMED").contains(stage), "unexpected_durable_transfer_stage_" + stage);
                if ("QUEUED".equals(stage)) inFlight = 1;
            }
            Vec3 position = maid.position();
            Vec3 ownerPosition = owner.position();
            double step = previousMaid == null ? 0 : position.distanceTo(previousMaid);
            require(step < 2 && (previousOwner == null || ownerPosition.distanceTo(previousOwner) < 2),
                    "position_discontinuity_during_replay");
            String phase = returning.getString("phase");
            walked += step;
            if (debited && ("RETURNING".equals(phase) || "ARRIVED".equals(phase))) walkedAfterDebit += step;
            previousMaid = position;
            previousOwner = ownerPosition;
            return new Sample(owner.serverLevel().getGameTime(), identity, position, ownerPosition,
                    BlockPos.of(returning.getLong("target")), maid.getNavigation().getTargetPos(), maid.onGround(),
                    !maid.getNavigation().isDone(), maid.level().getBlockState(maid.blockPosition().below()).getBlock().toString(),
                    phase, returning.getString("reason"), maidIngots(), ownerIngots(), inFlight, id, stage, tokens(),
                    requested, dispatched, step, walked, walkedAfterDebit);
        }
    }
}
