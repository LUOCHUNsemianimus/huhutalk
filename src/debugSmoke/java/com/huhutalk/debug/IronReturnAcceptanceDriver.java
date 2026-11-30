package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.inventory.container.backpack.BigBackpackContainer;
import com.google.gson.Gson;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.core.agent.AgentGoal;
import com.huhutalk.core.agent.AgentGoalSavedData;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.debug.NightIronAcceptanceDriver.Run;
import com.huhutalk.network.C2SClaimTransferPacket;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.phone.ItemTransfer;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.huhutalk.debug.NightIronAcceptanceDriver.field;
import static com.huhutalk.debug.NightIronAcceptanceDriver.require;
import static com.huhutalk.debug.NightIronAcceptanceDriver.write;

/** Adds the two delivery scenarios to the natural survival first-iron fixture. */
public final class IronReturnAcceptanceDriver {
    private static final String PROFILE = "iron-return";
    private static final String SEND = "先把东西发给我";
    private static final List<String> CHECKS = List.of("manual-pickup", "early-attachment", "return-continues", "no-duplicate");
    private static final Gson JSON = new Gson();
    private static final String TRACE = "return-timeline.jsonl";
    private static final String RECEIPTS = "huhutalk_iron_return_receipts";

    private enum Scene { MANUAL, ATTACHMENT, REOPENED }
    private enum Action { NONE, OPEN_BACKPACK, TAKE_INGOT, SEND_ATTACHMENT, CLAIM, REPEAT_CLAIM, REPLAY_REQUEST, REPLAY_CLAIM }

    private final Map<String, Object> checks = new LinkedHashMap<>();
    private volatile Scene scene = Scene.MANUAL;
    private volatile Trial trial = new Trial();
    private String firstGoal;
    private String attachmentId;
    private int savedTokens;

    boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"));
    }

    boolean reopening() {
        return scene == Scene.REOPENED;
    }

    String worldName() {
        return scene == Scene.MANUAL ? "iron-return-manual" : "iron-return-attachment";
    }

    private static Path root() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    Path output() {
        return root().resolve(switch (scene) {
            case MANUAL -> "manual";
            case ATTACHMENT -> "attachment";
            case REOPENED -> "reopened";
        });
    }

    void advanceWorld(boolean reopen) {
        trial = new Trial();
        scene = reopen ? Scene.REOPENED : Scene.ATTACHMENT;
    }

    void clientTick(Minecraft client, Run run) {
        if (client.player == null || client.level == null || client.gameMode == null) return;
        Trial current = trial;
        current.bubbles = ChatHistoryStorage.getMessages(run.stableId).stream()
                .filter(message -> !message.isPlayer() && message.item() != null)
                .map(ChatHistoryStorage.ChatMessageEntry::item).toList();
        Action action = current.requested;
        if (action == current.dispatched) return;
        switch (action) {
            case OPEN_BACKPACK -> {
                var maid = client.level.getEntity(run.maid.getId());
                if (maid == null || client.screen != null) return;
                var inventory = client.player.getInventory();
                for (int slot = 0; slot < 9; ++slot) {
                    if (!inventory.getItem(slot).isEmpty()) continue;
                    inventory.selected = slot;
                    client.gameMode.interact(client.player, maid, InteractionHand.MAIN_HAND);
                    current.dispatched = action;
                    return;
                }
                throw new IllegalStateException("no_empty_hand_for_backpack_interaction");
            }
            case TAKE_INGOT -> {
                if (!(client.player.containerMenu instanceof BigBackpackContainer menu)) return;
                var slot = menu.slots.stream().filter(candidate -> candidate.getItem().is(Items.IRON_INGOT))
                        .findFirst().orElse(null);
                if (slot == null) return;
                client.gameMode.handleInventoryMouseClick(menu.containerId, slot.index, 0, ClickType.QUICK_MOVE, client.player);
            }
            case SEND_ATTACHMENT, REPLAY_REQUEST -> {
                if (client.screen != null) return;
                PacketDistributor.sendToServer(new C2SMaidChatPacket(run.stableId, SEND, false, false));
            }
            case CLAIM, REPEAT_CLAIM, REPLAY_CLAIM ->
                    PacketDistributor.sendToServer(new C2SClaimTransferPacket(run.stableId, attachmentId));
            case NONE -> throw new IllegalStateException("unexpected_return_action_reset");
        }
        current.dispatched = action;
    }

    void serverTick(Run run) throws IOException, ReflectiveOperationException {
        Trial current = trial;
        if (reopening()) {
            checkReopened(run, current);
            return;
        }
        if (run.goal.status() != AgentGoal.Status.COMPLETED) {
            require(!run.goal.status().terminal(), "production_" + run.goal.status().jsonName() + ": " + run.goal.statusReason());
            require(run.ownerIngots() == 0 && run.ingots() == 0, "iron_present_before_furnace_collection");
            if (current.waitingStand == null && run.trip != null && run.trip.has("production")
                    && "smelting".equals(run.trip.getAsJsonObject("production").get("phase").getAsString())) {
                current.waitingStand = moveOwner(run, 20, "owner-waits-away-from-furnace.json");
            }
            return;
        }

        ReturnState returning = returnState(run);
        require(returning != null, "completed_goal_has_no_return_state");
        writeSample(run, current, returning);
        require(!"INTERRUPTED".equals(returning.phase()), "iron_return_interrupted: " + returning.reason());
        if (!current.provedProduction) {
            require(run.ingots() == 1 && run.ownerIngots() == 0, "furnace_pickup_inventory_mismatch");
            run.verifyProduction();
            current.provedProduction = true;
        }
        if ("RETURNING".equals(returning.phase())) current.sawReturning = true;
        if (scene == Scene.MANUAL) {
            checkManual(run, current, returning);
        } else {
            checkAttachment(run, current, returning);
        }
    }

    private void checkManual(Run run, Trial current, ReturnState state) throws IOException {
        require(current.bubbles.isEmpty(), "unexpected_attachment_in_manual_scene");
        if (current.requested != Action.TAKE_INGOT || run.ownerIngots() == 0) {
            require(run.ownerIngots() == 0 && run.ingots() == 1, "iron_moved_before_manual_pickup");
        }
        if (!"ARRIVED".equals(state.phase())) return;
        if (current.requested == Action.NONE) {
            checkArrival(run, current, state);
            require(current.distanceWalked >= 2, "manual_return_did_not_cover_ground");
            write("arrival-before-pickup.json", facts(run, state));
            current.requested = Action.OPEN_BACKPACK;
        } else if (current.requested == Action.OPEN_BACKPACK && run.owner.containerMenu instanceof BigBackpackContainer) {
            current.requested = Action.TAKE_INGOT;
        } else if (current.requested == Action.TAKE_INGOT && run.ownerIngots() == 1) {
            require(run.ingots() == 0, "manual_pickup_not_conserved");
            firstGoal = run.goal.id();
            write("manual-pickup.json", Map.of("interaction", "TLM BigBackpackContainer QUICK_MOVE", "result", facts(run, state)));
            run.saveInventories("end");
            pass("manual-pickup", "manual/start-inventory.json", "manual/agent-actions.json", "manual/" + TRACE,
                    "manual/arrival-before-pickup.json", "manual/manual-pickup.json", "manual/end-inventory.json");
            NightIronAcceptanceDriver.advanceReturnWorld(false);
        }
    }

    private void checkAttachment(Run run, Trial current, ReturnState state) throws IOException {
        require(!run.goal.id().equals(firstGoal), "new_world_reused_first_goal");
        if (current.requested == Action.NONE) {
            require("RETURNING".equals(state.phase()) && run.maid.distanceToSqr(run.owner) > 9
                    && run.ingots() == 1 && run.ownerIngots() == 0, "missing_remote_return_window");
            if (HuhuTalkChatCallback.isPhoneChatActive(run.maid)) return;
            current.tokensBeforeSend = run.tokens();
            write("attachment-request.json", Map.of("request", SEND, "entrance", "C2SMaidChatPacket", "before", facts(run, state)));
            current.requested = Action.SEND_ATTACHMENT;
            return;
        }
        if (current.requested == Action.SEND_ATTACHMENT) {
            require(run.ownerIngots() == 0, "attachment_inserted_before_claim");
            if (current.bubbles.isEmpty()) return;
            var bubble = oneIngotBubble(current, 1);
            require("RETURNING".equals(state.phase()) && run.maid.distanceToSqr(run.owner) > 9 && run.ingots() == 0,
                    "attachment_not_debited_remotely_during_return");
            require(run.maid.getPersistentData().getCompound(RECEIPTS).getBoolean(bubble.transferId), "maid_debit_receipt_missing");
            attachmentId = bubble.transferId;
            write("attachment-queued.json", Map.of("bubble", bubble, "ledger", ledger(run, "QUEUED"), "state", facts(run, state)));
            current.debitPosition = run.maid.position();
            current.oldTarget = run.owner.blockPosition();
            current.movedTarget = moveOwner(run, 12, "owner-relocates-after-attachment.json");
            require(current.oldTarget.distSqr(current.movedTarget) >= 16, "owner_relocation_too_small");
            current.requested = Action.CLAIM;
            return;
        }

        require(run.ingots() == 0 && run.ownerIngots() <= 1, "iron_duplicated_after_attachment");
        if (state.target().equals(current.movedTarget)) current.sawRetarget = true;
        if ("RETURNING".equals(state.phase()) && !run.maid.getNavigation().isDone()
                && run.maid.position().distanceTo(current.debitPosition) >= 2) current.walkedAfterDebit = true;
        if (current.requested == Action.CLAIM && run.ownerIngots() == 1 && hasClaimAck(current)) {
            require(run.owner.getPersistentData().getCompound(RECEIPTS).getBoolean(attachmentId), "player_claim_receipt_missing");
            write("attachment-claimed.json", Map.of("bubble", oneIngotBubble(current, 0),
                    "ledger", ledger(run, "CLAIMED"), "state", facts(run, state)));
            current.requested = Action.REPEAT_CLAIM;
            current.retryAt = run.level.getGameTime();
            pass("early-attachment", "attachment/start-inventory.json", "attachment/agent-actions.json",
                    "attachment/attachment-request.json", "attachment/attachment-queued.json", "attachment/attachment-claimed.json");
        }
        if (!"ARRIVED".equals(state.phase()) || current.dispatched != Action.REPEAT_CLAIM
                || run.level.getGameTime() < current.retryAt + 20 || HuhuTalkChatCallback.isPhoneChatActive(run.maid)) return;
        checkArrival(run, current, state);
        require(current.sawRetarget && current.walkedAfterDebit && current.movedTarget.equals(state.target()),
                "return_did_not_walk_to_updated_owner_after_attachment");
        require(run.tokens() > current.tokensBeforeSend && run.ownerIngots() == 1 && hasClaimAck(current),
                "missing_real_attachment_response_or_repeated_claim_not_conserved");
        savedTokens = run.tokens();
        write("arrival-after-attachment.json", Map.of("arrival", facts(run, state), "bubble", oneIngotBubble(current, 0),
                "initialTarget", current.oldTarget.toShortString(), "updatedTarget", current.movedTarget.toShortString(),
                "walkedAfterDebit", true, "repeatClaimSent", true, "provider", run.usage(),
                "attachmentRequestTokens", savedTokens - current.tokensBeforeSend));
        run.saveInventories("end");
        pass("return-continues", "attachment/" + TRACE, "attachment/owner-relocates-after-attachment.json",
                "attachment/arrival-after-attachment.json", "attachment/end-inventory.json");
        NightIronAcceptanceDriver.advanceReturnWorld(true);
    }

    private void checkReopened(Run run, Trial current) throws IOException, ReflectiveOperationException {
        require(System.nanoTime() < current.createdAt + TimeUnit.SECONDS.toNanos(180), "reopened_replay_timed_out");
        var state = returnState(run);
        require(state != null && "ARRIVED".equals(state.phase()), "return_state_not_restored");
        require(run.ownerIngots() == 1 && run.ingots() == 0
                        && run.owner.getPersistentData().getCompound(RECEIPTS).getBoolean(attachmentId)
                        && run.maid.getPersistentData().getCompound(RECEIPTS).getBoolean(attachmentId),
                "reopened_inventory_or_transfer_receipts_mismatch");
        if (current.requested == Action.NONE) {
            require(run.tokens() == savedTokens, "usage_not_preserved_across_reopen");
            write("reopened-before-replay.json", Map.of("attachmentId", attachmentId, "state", facts(run, state),
                    "ledger", ledger(run, "CLAIMED"), "provider", run.usage()));
            current.requested = Action.REPLAY_REQUEST;
        } else if (current.requested == Action.REPLAY_REQUEST && current.dispatched == Action.REPLAY_REQUEST
                && !HuhuTalkChatCallback.isPhoneChatActive(run.maid) && run.tokens() > savedTokens) {
            current.requested = Action.REPLAY_CLAIM;
            current.retryAt = run.level.getGameTime();
        } else if (current.dispatched == Action.REPLAY_CLAIM && run.level.getGameTime() >= current.retryAt + 20
                && hasClaimAck(current)) {
            write("reopened-after-replay.json", Map.of("request", SEND, "repeatClaim", attachmentId, "state", facts(run, state),
                    "bubble", oneIngotBubble(current, 0), "ledger", ledger(run, "CLAIMED"), "provider", run.usage(),
                    "replayRequestTokens", run.tokens() - savedTokens));
            run.saveInventories("end");
            pass("no-duplicate", "attachment/arrival-after-attachment.json", "reopened/reopened-before-replay.json",
                    "reopened/reopened-after-replay.json", "reopened/end-inventory.json");
            NightIronAcceptanceDriver.finish(null);
        }
    }

    private String ledger(Run run, String stage) throws IOException {
        Path path = run.server.getWorldPath(LevelResource.ROOT).resolve("data/huhutalk_iron_return_transfers.nbt");
        var contents = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
        require(contents.getAllKeys().equals(java.util.Set.of(attachmentId)), "unexpected_attachments_in_saved_ledger");
        var entry = contents.getCompound(attachmentId);
        var item = net.minecraft.world.item.ItemStack.parse(run.level.registryAccess(), entry.getCompound("stack"));
        require(stage.equals(entry.getString("stage")) && run.goal.id().equals(entry.getString("goal"))
                        && run.stableId.equals(entry.getString("stable_id")) && run.maid.getUUID().equals(entry.getUUID("maid"))
                        && run.owner.getUUID().equals(entry.getUUID("owner"))
                        && item.filter(stack -> stack.is(Items.IRON_INGOT) && stack.getCount() == 1).isPresent(),
                "saved_transfer_ledger_mismatch");
        return contents.toString();
    }

    private static void checkArrival(Run run, Trial current, ReturnState state) {
        require(current.sawReturning && state.target().equals(run.owner.blockPosition())
                        && run.maid.onGround() && run.maid.distanceToSqr(run.owner) <= 9 && run.maid.hasLineOfSight(run.owner),
                "arrival_did_not_reach_current_owner");
    }

    private static ItemTransfer.Payload oneIngotBubble(Trial current, int pending) {
        var bubbles = current.bubbles;
        require(bubbles.size() == 1, "duplicate_or_unexpected_phone_attachments");
        var bubble = bubbles.getFirst();
        require(ItemTransfer.isIronReturn(bubble.transferId) && !bubble.used && bubble.total == 1 && bubble.pending == pending
                        && bubble.previews.size() == 1 && "minecraft:iron_ingot".equals(bubble.previews.getFirst().itemId)
                        && bubble.previews.getFirst().count == 1, "unexpected_phone_attachment");
        return bubble;
    }

    private boolean hasClaimAck(Trial current) {
        var bubbles = current.bubbles;
        if (bubbles.isEmpty() || bubbles.getFirst().pending != 0) return false;
        return attachmentId.equals(oneIngotBubble(current, 0).transferId);
    }

    private static BlockPos moveOwner(Run run, int radius, String evidence) throws IOException {
        BlockPos start = run.owner.blockPosition();
        BlockPos best = start;
        var previous = new HashMap<BlockPos, BlockPos>();
        var queue = new ArrayDeque<BlockPos>();
        previous.put(start, start);
        queue.add(start);
        while (!queue.isEmpty()) {
            BlockPos here = queue.remove();
            if (here.distSqr(run.maid.blockPosition()) > best.distSqr(run.maid.blockPosition())) best = here;
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos next = here.relative(direction).above(dy);
                    if (start.distSqr(next) > radius * radius || previous.containsKey(next) || !run.isDryStand(next)) continue;
                    BlockPos stepClearance = dy > 0 ? here.above(2) : next.above(2);
                    if (dy != 0 && !run.level.getBlockState(stepClearance).getCollisionShape(run.level, stepClearance).isEmpty()) continue;
                    previous.put(next, here);
                    queue.add(next);
                }
            }
        }
        require(best.distSqr(start) >= 16 && best.distSqr(run.maid.blockPosition()) > 36, "no_remote_walkable_owner_stand");
        var path = new ArrayList<String>();
        for (BlockPos pos = best; !pos.equals(start); pos = previous.get(pos)) path.add(pos.toShortString());
        path.add(start.toShortString());
        Collections.reverse(path);
        run.owner.teleportTo(best.getX() + .5, best.getY(), best.getZ() + .5);
        write(evidence, Map.of("tick", run.level.getGameTime(), "dimension", run.level.dimension().location().toString(),
                "movement", "fixture repositions owner between connected dry stands", "connectedStands", path));
        return best;
    }

    private static ReturnState returnState(Run run) throws ReflectiveOperationException {
        var records = Map.class.cast(field(AgentGoalSavedData.class, "ironReturns").get(AgentGoalSavedData.get(run.server)));
        Object record = records.get(run.maid.getUUID());
        if (record == null) return null;
        String goal = String.class.cast(field(record.getClass(), "goalId").get(record));
        require(run.goal.id().equals(goal), "return_goal_identity_changed");
        return new ReturnState(field(record.getClass(), "phase").get(record).toString(),
                String.class.cast(field(record.getClass(), "reason").get(record)),
                BlockPos.class.cast(field(record.getClass(), "target").get(record)));
    }

    private void writeSample(Run run, Trial current, ReturnState state) throws IOException {
        Vec3 position = run.maid.position();
        if (current.lastPosition != null) {
            double movement = position.distanceTo(current.lastPosition);
            require(movement < 2, "maid_position_jump_during_return: " + movement);
            if (current.sawReturning) current.distanceWalked += movement;
        }
        current.lastPosition = position;
        Files.writeString(output().resolve(TRACE), JSON.toJson(facts(run, state)) + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static Map<String, Object> facts(Run run, ReturnState state) {
        BlockPos feet = run.maid.blockPosition();
        BlockPos waypoint = run.maid.getNavigation().getTargetPos();
        return Map.ofEntries(Map.entry("tick", run.level.getGameTime()), Map.entry("goal", run.goal.id()),
                Map.entry("maid", run.maid.getUUID()), Map.entry("owner", run.owner.getUUID()),
                Map.entry("maidPosition", run.maid.position()), Map.entry("ownerPosition", run.owner.position()),
                Map.entry("maidFeet", feet.toShortString()), Map.entry("grounded", run.maid.onGround()),
                Map.entry("feetSupport", run.level.getBlockState(feet.below()).getBlock().toString()),
                Map.entry("launchHeadroom", run.level.getBlockState(feet.above(2)).getBlock().toString()),
                Map.entry("navigationTarget", waypoint == null ? "" : waypoint.toShortString()),
                Map.entry("ownerTarget", state.target().toShortString()), Map.entry("returnPhase", state.phase()),
                Map.entry("returnReason", state.reason()), Map.entry("navigationMoving", !run.maid.getNavigation().isDone()),
                Map.entry("maidIngots", run.ingots()), Map.entry("ownerIngots", run.ownerIngots()));
    }

    private void pass(String check, String... paths) {
        checks.put(check, Map.of("status", "passed", "evidence", List.of(paths)));
    }

    void finish(Throwable failure) throws IOException {
        String failedEvidence = root().relativize(output().resolve("failure.json")).toString().replace('\\', '/');
        for (String check : CHECKS) {
            checks.putIfAbsent(check, Map.of("status", "failed", "evidence", List.of(failedEvidence)));
        }
        var result = Map.of("schema", 1, "profile", PROFILE, "model", NightIronAcceptanceDriver.MODEL,
                "completed", failure == null, "checks", checks);
        Files.writeString(root().resolve("acceptance.json"), JSON.toJson(result));
    }

    private record ReturnState(String phase, String reason, BlockPos target) {}

    private static final class Trial {
        final long createdAt = System.nanoTime();
        volatile Action requested = Action.NONE;
        volatile Action dispatched = Action.NONE;
        volatile List<ItemTransfer.Payload> bubbles = List.of();
        BlockPos waitingStand;
        boolean provedProduction;
        boolean sawReturning;
        Vec3 lastPosition;
        double distanceWalked;
        Vec3 debitPosition;
        BlockPos oldTarget;
        BlockPos movedTarget;
        boolean sawRetarget;
        boolean walkedAfterDebit;
        int tokensBeforeSend;
        long retryAt;
    }
}
