package com.huhutalk.core.social;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.GroupMediaOutletPayloads.Kind;
import com.huhutalk.network.S2CMaidOutingPacket;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PacketTransport;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;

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

    static JsonObject envelope(String response) {
        if (response == null) return null;
        try {
            return JsonParser.parseString(response) instanceof JsonObject object ? object : null;
        } catch (JsonParseException invalid) {
            return null;
        }
    }

    static GroupDialoguePrivateIntent take(JsonObject envelope) {
        var outlet = envelope.remove("private_owner");
        envelope.remove("messages");
        if (!(outlet instanceof JsonObject field)) return null;
        var value = field.get("text");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return null;
        String body = value.getAsString().strip();
        var publicText = envelope.get("text");
        if (!body.isEmpty() && publicText != null && publicText.isJsonPrimitive()
                && publicText.getAsString().contains(body)) envelope.remove("text");
        return field.size() == 1 && !body.isEmpty() && body.length() <= 240
                ? new GroupDialoguePrivateIntent(body) : null;
    }

    static UUID key(UUID group, UUID cycle, Member maid) {
        return UUID.nameUUIDFromBytes((group + ":" + cycle + ":" + maid.actor().id() + ":private_owner:" + maid.owner())
                .getBytes(StandardCharsets.UTF_8));
    }

    static SocialPolicyStore.Scope scope(Member maid) {
        return new SocialPolicyStore.Scope(maid.owner(), maid.actor().id().toString());
    }

    private static ServerPlayer connectedOwner(MinecraftServer server, Member maid) {
        var owner = server.getPlayerList().getPlayer(maid.owner());
        return owner != null && !owner.isSpectator() && owner.connection != null
                && owner.connection.connection.isConnected()
                && PacketTransport.supports(owner.connection.connection) ? owner : null;
    }

    static boolean committed(GroupChatStore store, GroupDialogueCycle.Snapshot bound, Message posted, Member maid)
            throws IOException {
        if (bound == null || bound.cycle() == null) return false;
        var before = bound.cycle();
        if (!before.highProfile() || before.paymentOperation() == null || !maid.actor().equals(before.pendingActor())
                || !maid.actor().equals(posted.sender()) || posted.sequence() != bound.ledgerThrough() + 1) return false;
        UUID group = bound.group();
        var after = store.dialogueSnapshot(group);
        var cycle = after.cycle();
        var roster = store.group(group);
        return cycle != null && cycle.id().equals(before.id()) && cycle.version() == before.version() + 1
                && cycle.successfulTurns() == before.successfulTurns() + 1
                && posted.sequence() == cycle.committedThrough() && posted.sequence() == after.ledgerThrough()
                && roster != null && maid.equals(roster.member(maid.actor()))
                && store.hasCommittedPublicReply(group, before.activeRequest());
    }

    void deliver(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot bound,
                 Message posted, Member maid, Entity entity, SocialPolicyStore.OutingPermission permission)
            throws IOException {
        if (!committed(store, bound, posted, maid)) return;
        UUID group = bound.group();
        UUID cycle = bound.cycle().id();
        UUID id = key(group, cycle, maid);
        var ledger = store.privateOutletLedger(group, cycle);
        if (ledger.receipts().stream().anyMatch(receipt -> receipt.key().equals(id))) return;
        var root = server.getWorldPath(LevelResource.ROOT);
        var settings = GroupChatSchedulingSettings.load(root, false);
        var rules = GroupChatSchedulingSettings.mediaOutlets(root, group).profile().policy(Kind.PRIVATE);
        var owner = connectedOwner(server, maid);
        String maidId = scope(maid).maidId();
        boolean allowed = settings.highBudget(group) && !settings.disabledGroups().contains(group)
                && !settings.disabledMaids().contains(maid.actor().id()) && rules.enabled()
                && owner != null && entity == MaidGroupChatMembers.replyContact(server, maid)
                && SpaceService.socialPolicy(server).canDeliver(scope(maid), permission)
                && MaidSocialModel.phoneAvailable(owner, entity, maidId);
        long source = posted.sequence();
        if (!allowed) {
            store.writePrivateOutletLedger(group, ledger.update(new Receipt(id, maid.actor(), source, State.REJECTED)));
            return;
        }
        ledger = ledger.update(new Receipt(id, maid.actor(), source, State.ARCHIVE_UNKNOWN));
        store.writePrivateOutletLedger(group, ledger);
        boolean archived = MaidSocialModel.hasArchivedLifeMessage(owner, entity, maidId, id);
        if (!archived && !store.tryClaimOutletTempo(group, Kind.PRIVATE, server.overworld().getGameTime(),
                rules.intervalSeconds())) {
            store.writePrivateOutletLedger(group, ledger.update(new Receipt(id, maid.actor(), source, State.REJECTED)));
            return;
        }
        if (!archived && !MaidSocialModel.archiveLifeMessage(owner, entity, maidId, id, text)) return;
        ledger = ledger.update(new Receipt(id, maid.actor(), source, State.ARCHIVED_NOTIFICATION_UNKNOWN));
        store.writePrivateOutletLedger(group, ledger);
        if (archived) return;
        PacketDistributor.sendToPlayer(owner, new S2CMaidOutingPacket(maidId, id, text));
        store.writePrivateOutletLedger(group, ledger.update(new Receipt(id, maid.actor(), source, State.NOTIFICATION_SUBMITTED)));
    }

    static List<Status> visible(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot snapshot,
                                GroupChatStore.AuthorizedHistory history) throws IOException {
        var cycle = snapshot.cycle();
        if (cycle == null || !cycle.highProfile() || !cycle.state().active()
                || history.committedThrough() != snapshot.ledgerThrough()) return List.of();
        var roster = store.group(snapshot.group());
        if (roster == null) return List.of();
        var ledger = store.privateOutletLedger(snapshot.group(), cycle.id());
        var results = new ArrayList<Status>();
        for (var receipt : ledger.receipts()) {
            var maid = roster.member(receipt.maid());
            if (maid == null || !receipt.key().equals(key(roster.id(), cycle.id(), maid))
                    || receipt.source() > cycle.committedThrough()
                    || history.messages().stream().noneMatch(row -> row.sequence() == receipt.source()
                            && row.sender().equals(receipt.maid()))) continue;
            var state = receipt.state();
            if (state == State.ARCHIVE_UNKNOWN) {
                var owner = connectedOwner(server, maid);
                if (owner != null && MaidSocialModel.hasArchivedLifeMessage(owner,
                        MaidGroupChatMembers.replyContact(server, maid), scope(maid).maidId(), receipt.key())) {
                    state = State.ARCHIVED_NOTIFICATION_UNKNOWN;
                    ledger = ledger.update(new Receipt(receipt.key(), receipt.maid(), receipt.source(), state));
                    store.writePrivateOutletLedger(snapshot.group(), ledger);
                }
            }
            results.add(new Status(receipt.source(), state));
        }
        return List.copyOf(results);
    }
}
