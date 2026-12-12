package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.chat.InventorySaveReceipt;
import com.huhutalk.core.chat.PlayerItemInventoryTransfer;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.GroupItemPayloads.Operation;
import com.huhutalk.network.GroupItemPayloads.Preview;
import com.huhutalk.network.GroupItemPayloads.Result;
import com.huhutalk.network.GroupItemPayloads.State;
import com.huhutalk.network.GroupItemPayloads.TransferRequest;
import com.huhutalk.network.GroupItemPayloads.TransferResult;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import com.huhutalk.network.transport.PacketDistributor;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** The server thread is the only writer. The group document commits each intent before inventory changes. */
public final class GroupItemService {
    private static final String RECEIPTS = "huhutalk_group_item_receipts";
    private static final WeakHashMap<MinecraftServer, Recovery> RECOVERY = new WeakHashMap<>();
    private static final WeakHashMap<ServerPlayer, Long> LAST_REQUEST = new WeakHashMap<>();

    private static final class Recovery {
        final Set<UUID> groups = new HashSet<>();
        boolean loaded;
    }

    private GroupItemService() {}

    public static void handle(ServerPlayer player, TransferRequest request) {
        var server = player.getServer();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player) return;
        long now = System.nanoTime();
        Long previous = LAST_REQUEST.get(player);
        if (previous != null && now - previous < TimeUnit.MILLISECONDS.toNanos(100)) {
            PacketDistributor.sendToPlayer(player, result(request, Result.BUSY));
            return;
        }
        LAST_REQUEST.put(player, now);
        TransferResult response;
        try {
            response = request.operation() == Operation.SEND ? send(player, request) : item(player, request);
        } catch (SecurityException denied) {
            response = result(request, Result.DENIED);
        } catch (IllegalArgumentException invalid) {
            response = result(request, Result.INVALID);
        } catch (IllegalStateException conflict) {
            response = result(request, Result.UNAVAILABLE);
        } catch (IOException | CompletionException failure) {
            HuhuTalk.LOGGER.warn("Could not process group item request {}", request.request(), failure);
            response = result(request, Result.ERROR);
        }
        PacketDistributor.sendToPlayer(player, response);
    }

    private static TransferResult send(ServerPlayer player, TransferRequest request) throws IOException {
        var server = player.getServer();
        var store = GroupChatService.store(server);
        UUID group = request.group();
        var sender = Actor.player(player.getUUID());
        var existing = store.outgoing(group, sender, request.request(), request.text(), request.slots(), request.targets());
        if (existing != null) {
            if (existing.stage() != GroupItemEscrow.Stage.PREPARED || reconcileDebit(server, store, group, existing)) {
                return result(request, Result.OK);
            }
        }
        if (!player.isAlive() || player.isSpectator()) throw new SecurityException("Sender unavailable");
        var next = PlayerItemInventoryTransfer.snapshot(player);
        var stacks = PlayerItemInventoryTransfer.planDebit(request.slots(), next);
        var item = store.prepareItem(group, sender, request.request(), request.text(), request.slots(),
                request.targets(), stacks, gameTime(server));
        RECOVERY.computeIfAbsent(server, ignored -> new Recovery()).groups.add(group);
        PlayerItemInventoryTransfer.apply(player, next);
        mark(player, item.id());
        reconcileDebit(server, store, group, item);
        return result(request, Result.OK);
    }

    private static TransferResult item(ServerPlayer player, TransferRequest request) throws IOException {
        var server = player.getServer();
        var store = GroupChatService.store(server);
        UUID group = request.group();
        UUID playerId = player.getUUID();
        var view = store.item(group, Actor.player(playerId), request.attachment());
        if (view.item().split()) return splitItem(player, request, store, view);
        var item = store.expireItem(group, view.item(), gameTime(server));
        var claimants = view.group().members().stream()
                .filter(member -> controlledBy(member, playerId) && item.eligible(view.group(), member)).toList();
        if (request.operation() == Operation.INSPECT) return details(request, item, claimants, Result.OK);

        var recipient = claimants.stream().filter(member -> member.actor().equals(request.claimant())).findFirst()
                .orElseThrow(() -> new SecurityException("Pickup actor unavailable"));
        if (item.stage() != GroupItemEscrow.Stage.OPEN || !player.isAlive() || player.isSpectator()) {
            return details(request, item, claimants, Result.UNAVAILABLE);
        }
        Entity destination = recipient.actor().kind() == Kind.PLAYER ? player
                : MaidModPresence.isLoaded() ? MaidGroupChatMembers.pickupMaid(player, recipient) : null;
        if (destination == null) return details(request, item, claimants, Result.UNAVAILABLE);
        var plan = planDelivery(destination, item);
        if (plan == null) return details(request, item, claimants, Result.FULL);
        var delivered = deliver(server, store, group, item, recipient, destination, plan);
        return details(request, delivered, claimants, Result.OK);
    }

    private static TransferResult splitItem(ServerPlayer player, TransferRequest request, GroupChatStore store,
                                            GroupChatStore.ItemView view) throws IOException {
        var server = player.getServer();
        var shares = new java.util.ArrayList<GroupItemEscrow>();
        Result result = Result.OK;
        boolean attempted = false;
        for (var saved : store.itemShares(request.group(), view.item())) {
            var share = store.expireItem(request.group(), saved, gameTime(server));
            var member = share.targets().get(0);
            if (request.operation() == Operation.CLAIM && member.actor().equals(request.claimant())
                    && controlledBy(member, player.getUUID()) && share.eligible(view.group(), member)) {
                attempted = true;
                result = Result.UNAVAILABLE;
                if (share.stage() == GroupItemEscrow.Stage.OPEN && player.isAlive() && !player.isSpectator()
                        && MaidModPresence.isLoaded()) {
                    var destination = MaidGroupChatMembers.pickupMaid(player, member);
                    if (destination != null) {
                        var plan = planDelivery(destination, share);
                        result = plan == null ? Result.FULL : Result.OK;
                        if (plan != null) share = deliver(server, store, request.group(), share, member, destination, plan);
                    }
                }
            }
            shares.add(share);
        }
        if (request.operation() == Operation.CLAIM && !attempted) throw new SecurityException("Invalid item claimant");
        var claimants = shares.stream().filter(share -> share.stage() == GroupItemEscrow.Stage.OPEN)
                .filter(share -> share.eligible(view.group(), share.targets().get(0)))
                .map(share -> share.targets().get(0)).filter(member -> controlledBy(member, player.getUUID())).toList();
        State state;
        if (shares.stream().anyMatch(share -> share.stage() == GroupItemEscrow.Stage.OPEN)) state = State.OPEN;
        else if (shares.stream().anyMatch(share -> share.stage() == GroupItemEscrow.Stage.CLAIMING)) state = State.RESERVED;
        else if (shares.stream().anyMatch(share -> share.stage() == GroupItemEscrow.Stage.RETURN
                || share.stage() == GroupItemEscrow.Stage.RETURNING)) state = State.RETURN_PENDING;
        else if (shares.stream().anyMatch(share -> share.stage() == GroupItemEscrow.Stage.RETURNED)) state = State.RETURNED;
        else state = State.CLAIMED;
        var previews = view.item().stacks().stream().map(stack -> new Preview(stack.itemId(), stack.count())).toList();
        return new TransferResult(request.request(), request.group(), result, state, previews, claimants);
    }

    private static void autoDeliver(MinecraftServer server, GroupChatStore store, UUID group,
                                    GroupItemEscrow share) throws IOException {
        if (share.parent() == null || share.expired(gameTime(server)) || !MaidModPresence.isLoaded()) return;
        var member = share.targets().get(0);
        var current = store.group(group);
        if (current == null || current.member(share.sender()) == null || !share.eligible(current, member)) return;
        var owner = server.getPlayerList().getPlayer(member.owner());
        if (owner == null || !owner.isAlive() || owner.isSpectator()) return;
        var destination = MaidGroupChatMembers.pickupMaid(owner, member);
        if (destination == null) return;
        var plan = planDelivery(destination, share);
        if (plan != null) deliver(server, store, group, share, member, destination, plan);
    }

    private static boolean controlledBy(Member member, UUID player) {
        return member.actor().kind() == Kind.PLAYER ? member.actor().id().equals(player) : player.equals(member.owner());
    }

    private static TransferResult result(TransferRequest request, Result status) {
        return new TransferResult(request.request(), request.group(), status, null, List.of(), List.of());
    }

    private static TransferResult details(TransferRequest request, GroupItemEscrow item, List<Member> claimants,
                                          Result status) {
        State state = switch (item.stage()) {
            case OPEN -> State.OPEN;
            case CLAIMING -> State.RESERVED;
            case CLAIMED -> State.CLAIMED;
            case RETURN, RETURNING -> State.RETURN_PENDING;
            case RETURNED -> State.RETURNED;
            case PREPARED -> throw new IllegalStateException("Unpublished group item");
        };
        var previews = item.stacks().stream().map(stack -> new Preview(stack.itemId(), stack.count())).toList();
        return new TransferResult(request.request(), request.group(), status, state, previews,
                state == State.OPEN ? claimants : List.of());
    }

    public static void tick(MinecraftServer server) {
        long now = gameTime(server);
        if (now % 20 != 0) return;
        var recovery = RECOVERY.computeIfAbsent(server, ignored -> new Recovery());
        var store = GroupChatService.store(server);
        if (!recovery.loaded) {
            try {
                recovery.groups.addAll(store.activeItemGroups());
                recovery.loaded = true;
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Could not initialize group item recovery", failure);
            }
        }
        var groups = recovery.groups.iterator();
        while (groups.hasNext()) {
            UUID group = groups.next();
            try {
                var entries = store.activeItems(group);
                if (entries.isEmpty()) groups.remove();
                for (var entry : entries) {
                    try {
                        recover(server, store, group, entry, now);
                    } catch (IOException | CompletionException failure) {
                        HuhuTalk.LOGGER.warn("Could not recover group item {}", entry.id(), failure);
                    }
                }
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Could not read group item escrow {}", group, failure);
            }
        }
    }

    private static void recover(MinecraftServer server, GroupChatStore store, UUID group, GroupItemEscrow entry,
                                long now) throws IOException {
        var item = store.expireItem(group, entry, now);
        switch (item.stage()) {
            case PREPARED -> reconcileDebit(server, store, group, item);
            case CLAIMING, RETURNING -> reconcileDelivery(server, store, group, item);
            case RETURN -> {
                var sender = server.getPlayerList().getPlayer(item.sender().id());
                if (sender == null || !sender.isAlive() || sender.isSpectator()) return;
                var plan = planDelivery(sender, item);
                if (plan == null) return;
                var recipient = new Member(item.sender(), sender.getGameProfile().getName(), null);
                deliver(server, store, group, item, recipient, sender, plan);
            }
            case OPEN -> autoDeliver(server, store, group, item);
            case CLAIMED, RETURNED -> { }
        }
    }

    private static long gameTime(MinecraftServer server) {
        return server.overworld().getGameTime();
    }

    private static boolean reconcileDebit(MinecraftServer server, GroupChatStore store, UUID group,
                                          GroupItemEscrow item) throws IOException {
        var sender = server.getPlayerList().getPlayer(item.sender().id());
        boolean debited = inventorySaved(server, sender, item.sender().id(), item.id());
        var sent = store.finishItemSend(group, item, debited);
        if (sender != null) forget(sender, item.id());
        if (sent != null) {
            GroupChatService.broadcastItem(server, sent);
            if (item.split()) {
                for (var share : store.itemShares(group, item)) {
                    try {
                        autoDeliver(server, store, group, share);
                    } catch (IOException | CompletionException failure) {
                        HuhuTalk.LOGGER.warn("Could not deliver group item share {}", share.id(), failure);
                    }
                }
            }
            if (sender != null) GroupChatScheduler.receive(server, sender, sent);
        }
        return debited;
    }

    private static GroupItemEscrow deliver(MinecraftServer server, GroupChatStore store, UUID group,
                                           GroupItemEscrow item, Member recipient, Entity destination, Runnable plan)
            throws IOException {
        var delivery = new GroupItemEscrow.Delivery(recipient, destination.getUUID(), UUID.randomUUID());
        var reserved = store.reserveItem(group, item, delivery, gameTime(server));
        plan.run();
        mark(destination, delivery.receipt());
        return reconcileDelivery(server, store, group, reserved);
    }

    private static GroupItemEscrow reconcileDelivery(MinecraftServer server, GroupChatStore store, UUID group,
                                                     GroupItemEscrow item) throws IOException {
        var intent = item.delivery();
        UUID physical = intent.entity();
        UUID receipt = intent.receipt();
        Entity destination;
        if (intent.recipient().actor().kind() == Kind.PLAYER) {
            destination = server.getPlayerList().getPlayer(physical);
        } else {
            destination = null;
            for (var level : server.getAllLevels()) {
                destination = level.getEntity(physical);
                if (destination != null) break;
            }
            // An unloaded entity's absence is not evidence that the inventory was unchanged.
            if (destination == null) return item;
        }
        boolean credited = inventorySaved(server, destination, physical, receipt);
        var resolved = store.finishItemDelivery(group, item, credited, gameTime(server));
        if (destination != null) forget(destination, receipt);
        if (resolved.stage() == GroupItemEscrow.Stage.RETURNED && destination instanceof ServerPlayer player) {
            player.displayClientMessage(Component.translatable("gui.huhutalk.group_chat.items.returned"), true);
        }
        return resolved;
    }

    private static boolean inventorySaved(MinecraftServer server, Entity entity, UUID player, UUID id) throws IOException {
        boolean playerInventory = entity == null || entity instanceof ServerPlayer;
        Predicate<CompoundTag> receipt = data -> scope(data, playerInventory).getCompound(RECEIPTS).getBoolean(id.toString());
        if (entity == null) return InventorySaveReceipt.offlinePlayerHasSaved(server, player, receipt);
        if (!receipt.test(entity.getPersistentData())) return false;
        if (entity instanceof ServerPlayer online) {
            if (!InventorySaveReceipt.playerHasSaved(online, receipt)) InventorySaveReceipt.savePlayer(online, receipt);
        } else {
            InventorySaveReceipt.saveEntity(entity, receipt);
        }
        return true;
    }

    private static void mark(Entity entity, UUID id) {
        var persistent = entity.getPersistentData();
        boolean player = entity instanceof ServerPlayer;
        var data = scope(persistent, player);
        var receipts = data.getCompound(RECEIPTS);
        receipts.putBoolean(id.toString(), true);
        data.put(RECEIPTS, receipts);
        if (player) persistent.put(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG, data);
    }

    private static void forget(Entity entity, UUID id) {
        var data = scope(entity.getPersistentData(), entity instanceof ServerPlayer);
        var receipts = data.getCompound(RECEIPTS);
        receipts.remove(id.toString());
        if (receipts.isEmpty()) data.remove(RECEIPTS);
    }

    private static CompoundTag scope(CompoundTag data, boolean player) {
        // Forge carries this player subtag across respawn.
        return player ? data.getCompound(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG) : data;
    }

    private static Runnable planDelivery(Entity destination, GroupItemEscrow item) throws IOException {
        var stacks = PlayerItemInventoryTransfer.decode(item.stacks());
        if (destination instanceof ServerPlayer player) {
            var next = PlayerItemInventoryTransfer.snapshot(player);
            for (ItemStack stack : stacks) {
                if (!PlayerItemInventoryTransfer.planInsertion(next, stack, (slot, incoming) -> incoming.getMaxStackSize())) {
                    return null;
                }
            }
            return () -> PlayerItemInventoryTransfer.apply(player, next);
        }
        var bag = MaidGroupChatMembers.pickupBackpack(destination);
        var next = new ItemStack[bag.getSlots()];
        for (int slot = 0; slot < next.length; slot++) next[slot] = bag.getStackInSlot(slot).copy();
        for (ItemStack stack : stacks) {
            if (!PlayerItemInventoryTransfer.planInsertion(next, stack, (slot, incoming) -> bag.isItemValid(slot, incoming)
                    ? Math.min(bag.getSlotLimit(slot), incoming.getMaxStackSize()) : 0)) return null;
        }
        return () -> {
            for (int slot = 0; slot < next.length; slot++) {
                if (!ItemStack.matches(next[slot], bag.getStackInSlot(slot))) bag.setStackInSlot(slot, next[slot]);
            }
        };
    }
}
