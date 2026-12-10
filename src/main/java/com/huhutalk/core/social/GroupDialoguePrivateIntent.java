package com.huhutalk.core.social;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.S2CMaidOutingPacket;
import com.huhutalk.network.GroupMediaOutletPayloads;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

record GroupDialoguePrivateIntent(String text) {
    enum State { ARCHIVE_UNKNOWN, ARCHIVED_NOTIFICATION_UNKNOWN, NOTIFICATION_SUBMITTED, REJECTED }
    record Receipt(UUID key, Actor maid, long source, State state) {
        Receipt {
            Objects.requireNonNull(key);
            Objects.requireNonNull(maid);
            Objects.requireNonNull(state);
            if (source < 1) throw new IllegalArgumentException("Missing public source");
        }
    }

    record Ledger(UUID cycle, List<Receipt> receipts) {
        Ledger {
            Objects.requireNonNull(cycle);
            receipts = List.copyOf(receipts);
        }

        Ledger update(Receipt receipt) {
            var next = new ArrayList<>(receipts);
            next.removeIf(row -> row.key().equals(receipt.key()));
            next.add(receipt);
            return new Ledger(cycle, next);
        }
    }

    record Status(long source, State state) {}

    static GroupDialoguePrivateIntent parse(String value) {
        var reply = object(value);
        if (reply == null || !(reply.get("private_owner") instanceof JsonObject intent)
                || !intent.keySet().equals(java.util.Set.of("text"))
                || !intent.get("text").isJsonPrimitive()
                || !intent.getAsJsonPrimitive("text").isString()) return null;
        String text = intent.get("text").getAsString().strip();
        return text.isBlank() || text.length() > 240 ? null : new GroupDialoguePrivateIntent(text);
    }

    static String publicReply(String value) {
        var reply = object(value);
        if (reply == null) return null;
        reply.remove("private_owner");
        return reply.toString();
    }

    static JsonObject object(String value) {
        try {
            return JsonParser.parseString(value).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException invalid) {
            return null;
        }
    }

    static UUID key(UUID group, UUID cycle, Actor maid, UUID owner) {
        return UUID.nameUUIDFromBytes((group + ":" + cycle + ":" + maid.id() + ":private_owner:" + owner)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static ServerPlayer recipient(MinecraftServer server, Member maid, Entity entity) throws IOException {
        var owner = server.getPlayerList().getPlayer(maid.owner());
        String maidId = maid.actor().id().toString();
        return owner != null && !owner.isSpectator() && !owner.hasDisconnected()
                && owner.connection.getConnection().isConnected()
                && NetworkRegistry.hasChannel(owner.connection, S2CMaidOutingPacket.TYPE.id())
                && MaidSocialModel.phoneGate(owner, entity, maidId) == OutingService.Why.CHOSEN
                && SpaceService.socialPolicy(server).effective(new SocialPolicyStore.Scope(maid.owner(), maidId))
                        .privateChat() ? owner : null;
    }

    static void deliver(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot bound,
                        Message posted, Member maid, Entity entity, GroupDialoguePrivateIntent intent,
                        boolean enabled) throws IOException {
        if (!committed(store, bound, posted, maid)) return;
        UUID group = bound.group();
        UUID cycle = bound.cycle().id();
        var ledger = store.privateOutletLedger(group, cycle);
        UUID id = key(group, cycle, maid.actor(), maid.owner());
        if (ledger.receipts().stream().anyMatch(row -> row.key().equals(id))) return;
        var rules = enabled ? GroupChatSchedulingSettings.mediaOutlets(server.getWorldPath(LevelResource.ROOT), group)
                .profile().policy(GroupMediaOutletPayloads.Kind.PRIVATE) : null;
        var owner = rules != null && rules.enabled() ? recipient(server, maid, entity) : null;
        var state = owner == null ? State.REJECTED : State.ARCHIVE_UNKNOWN;
        ledger = ledger.update(new Receipt(id, maid.actor(), posted.sequence(), state));
        store.writePrivateOutletLedger(group, ledger);
        if (owner == null) return;
        String maidId = maid.actor().id().toString();
        if (MaidSocialModel.hasArchivedLifeMessage(owner, entity, maidId, id)) {
            store.writePrivateOutletLedger(group, ledger.update(
                    new Receipt(id, maid.actor(), posted.sequence(), State.ARCHIVED_NOTIFICATION_UNKNOWN)));
            return;
        }
        if (!store.tryClaimOutletTempo(group, GroupMediaOutletPayloads.Kind.PRIVATE,
                server.overworld().getGameTime(), rules.intervalSeconds())) {
            store.writePrivateOutletLedger(group, ledger.update(new Receipt(id, maid.actor(), posted.sequence(), State.REJECTED)));
            return;
        }
        if (!MaidSocialModel.archiveLifeMessage(owner, entity, maidId, id, intent.text())) return;
        ledger = ledger.update(new Receipt(id, maid.actor(), posted.sequence(), State.ARCHIVED_NOTIFICATION_UNKNOWN));
        store.writePrivateOutletLedger(group, ledger);
        PacketDistributor.sendToPlayer(owner, new S2CMaidOutingPacket(maidId, id, intent.text()));
        store.writePrivateOutletLedger(group, ledger.update(
                new Receipt(id, maid.actor(), posted.sequence(), State.NOTIFICATION_SUBMITTED)));
    }

    static boolean committed(GroupChatStore store, GroupDialogueCycle.Snapshot bound, Message posted, Member maid)
            throws IOException {
        if (bound == null || !bound.cycle().highProfile() || !maid.actor().equals(bound.cycle().pendingActor())
                || !posted.sender().equals(maid.actor())
                || (posted.replyTurn() == null ? posted.sequence() != bound.ledgerThrough() + 1
                    : !posted.replyTurn().equals(bound.cycle().activeRequest())
                        || posted.sequence() <= bound.ledgerThrough())) return false;
        UUID group = bound.group();
        var current = store.dialogueSnapshot(group);
        var cycle = current.cycle();
        var roster = store.group(group);
        return cycle != null && cycle.id().equals(bound.cycle().id())
                && cycle.version() == bound.cycle().version() + 1 && cycle.committedThrough() == posted.sequence()
                && current.ledgerThrough() == posted.sequence()
                && roster != null && maid.equals(roster.member(maid.actor()));
    }

    static boolean visibleSource(Group roster, UUID cycle, Receipt row, GroupChatStore.AuthorizedHistory history) {
        var maid = roster.member(row.maid());
        return maid != null && row.key().equals(key(roster.id(), cycle, row.maid(), maid.owner()))
                && history.messages().stream().anyMatch(message ->
                        message.sequence() == row.source() && message.sender().equals(row.maid()));
    }

    static List<Status> visible(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot snapshot,
                                GroupChatStore.AuthorizedHistory history, boolean enabled) throws IOException {
        var cycle = snapshot.cycle();
        if (cycle == null || !cycle.highProfile() || !cycle.state().active()
                || history.committedThrough() != snapshot.ledgerThrough()) return List.of();
        var ledger = store.privateOutletLedger(snapshot.group(), cycle.id());
        var roster = store.group(snapshot.group());
        var statuses = new ArrayList<Status>();
        for (var row : ledger.receipts()) {
            if (row.source() > cycle.committedThrough()
                    || !visibleSource(roster, cycle.id(), row, history)) continue;
            var state = row.state();
            if (enabled && state == State.ARCHIVE_UNKNOWN) {
                var maid = roster.member(row.maid());
                var entity = MaidGroupChatMembers.replyContact(server, maid).maid();
                var owner = recipient(server, maid, entity);
                if (owner != null && MaidSocialModel.hasArchivedLifeMessage(owner, entity,
                        row.maid().id().toString(), row.key())) {
                    state = State.ARCHIVED_NOTIFICATION_UNKNOWN;
                    ledger = ledger.update(new Receipt(row.key(), row.maid(), row.source(), state));
                    store.writePrivateOutletLedger(snapshot.group(), ledger);
                }
            }
            statuses.add(new Status(row.source(), state));
        }
        return List.copyOf(statuses);
    }
}
