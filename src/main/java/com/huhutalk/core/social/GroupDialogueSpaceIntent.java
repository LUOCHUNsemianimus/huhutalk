package com.huhutalk.core.social;

import com.google.gson.JsonObject;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.social.GroupDialogueScheduler.Event;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.GroupMediaOutletPayloads;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class GroupDialogueSpaceIntent {
    enum State { WRITE_UNKNOWN, PUBLISHED, REJECTED }

    record Receipt(UUID event, Actor maid, long source, Actor originAuthor, long origin, State state, UUID postId) {}
    record Status(long source, State state) {}

    static boolean takeFlag(JsonObject envelope) {
        var flag = envelope.remove("space_owner");
        return flag != null && flag.isJsonPrimitive() && flag.getAsJsonPrimitive().isBoolean()
                && flag.getAsBoolean();
    }

    static boolean paid(GroupPaymentService.Entry entry, UUID operation, GroupDialogueCycle.Snapshot bound,
                        Message origin, Member maid) {
        return bound.cycle().activeRequest().equals(entry.requestId()) && settled(entry, operation, bound, origin, maid);
    }

    static boolean settled(GroupPaymentService.Entry entry, UUID operation, GroupDialogueCycle.Snapshot bound,
                           Message origin, Member maid) {
        return origin.sender().kind() == Kind.PLAYER
                && operation.equals(entry.operationId()) && bound.group().equals(entry.group()) && entry.call() == null
                && entry.trigger() == Trigger.EXPLICIT && entry.stage() == GroupPaymentService.Stage.REPLY
                && new Event(Source.GROUP_MESSAGE, origin.sequence()).equals(entry.event())
                && maid.actor().id().equals(entry.maid()) && origin.sender().id().equals(entry.requester())
                && entry.payerType() == GroupPaymentService.PayerType.PERSONAL
                && origin.sender().id().equals(entry.payer()) && entry.status() == GroupPaymentService.Status.SUCCEEDED
                && entry.submittedAt() != null && entry.settledAt() != null;
    }

    private static UUID key(UUID group, UUID cycle, Member maid) {
        return UUID.nameUUIDFromBytes((group + ":" + cycle + ":" + maid.actor().id() + ":space_owner:" + maid.owner())
                .getBytes(StandardCharsets.UTF_8));
    }

    static boolean eligible(MinecraftServer server, GroupChatStore store, UUID group, Member maid, Entity entity,
                            Message origin, GroupChatStore.AuthorizedHistory history) throws IOException {
        var owner = server.getPlayerList().getPlayer(maid.owner());
        var scope = GroupDialoguePrivateIntent.scope(maid);
        return owner != null && !owner.isSpectator() && owner.connection != null
                && owner.connection.connection.isConnected()
                && origin.type() == com.huhutalk.common.chat.GroupChat.MessageType.TEXT
                && matches(history, origin) && store.spaceOutlet(group, maid.actor().id(), maid.owner())
                && store.ownerSeesPublicRow(group, maid.owner(), origin.sequence(), origin.sender())
                && MaidGroupChatMembers.replyContact(server, maid) == entity
                && SpaceService.socialPolicy(server).effective(scope).allows(SocialPolicyStore.Stage.GROUP_PLAYER)
                && SpaceService.mayPublishGroupNote(server, entity, maid.owner(), scope.maidId());
    }

    static void deliver(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot bound,
                        Message posted, Member maid, Entity entity, Message origin, long version) throws IOException {
        if (!server.isSameThread()) return;
        submit(store, bound, posted, maid, origin, event -> {
            var group = bound.group();
            var root = server.getWorldPath(LevelResource.ROOT);
            var settings = GroupChatSchedulingSettings.load(root, false);
            var media = GroupChatSchedulingSettings.mediaOutlets(root, group);
            var rules = media.profile().spaceOutlet();
            var roster = store.group(group);
            var scope = GroupDialoguePrivateIntent.scope(maid);
            if (media.version() != version || !rules.enabled() || !settings.highBudget(group)
                    || settings.disabledGroups().contains(group) || settings.disabledMaids().contains(maid.actor().id())
                    || roster == null || roster.member(origin.sender()) == null) {
                return Optional.empty();
            }
            var history = store.publicAuthorizedHistory(group, maid, id -> server.getPlayerList().getPlayer(id) != null);
            if (!eligible(server, store, group, maid, entity, origin, history) || !matches(history, posted)
                    || !store.tryClaimOutletTempo(group, GroupMediaOutletPayloads.Kind.SPACE,
                            server.overworld().getGameTime(), rules.intervalSeconds())) return Optional.empty();
            return SpaceService.publishGroupActivityNote(server, entity, maid.owner(), scope.maidId(), event);
        });
    }

    @FunctionalInterface
    interface Publisher {
        Optional<UUID> publish(UUID event) throws IOException;
    }

    static void submit(GroupChatStore store, GroupDialogueCycle.Snapshot bound, Message posted, Member maid,
                       Message origin, Publisher publisher) throws IOException {
        if (!GroupDialoguePrivateIntent.committed(store, bound, posted, maid)
                || origin.sender().kind() != Kind.PLAYER || origin.sequence() != bound.cycle().triggerSequence()) return;
        var group = bound.group();
        var cycle = bound.cycle().id();
        var event = key(group, cycle, maid);
        var receipts = new ArrayList<>(store.spaceOutletReceipts(group, cycle));
        if (receipts.stream().anyMatch(receipt -> receipt.event().equals(event))) return;
        int index = receipts.size();
        receipts.add(new Receipt(event, maid.actor(), posted.sequence(), origin.sender(), origin.sequence(),
                State.WRITE_UNKNOWN, null));
        store.writeSpaceOutletReceipts(group, cycle, receipts);
        var post = store.spaceOutlet(group, maid.actor().id(), maid.owner())
                && store.ownerSeesPublicRow(group, maid.owner(), origin.sequence(), origin.sender())
                && store.ownerSeesPublicRow(group, maid.owner(), posted.sequence(), posted.sender())
                ? publisher.publish(event) : Optional.<UUID>empty();
        receipts.set(index, new Receipt(event, maid.actor(), posted.sequence(), origin.sender(), origin.sequence(),
                post.isPresent() ? State.PUBLISHED : State.REJECTED, post.orElse(null)));
        store.writeSpaceOutletReceipts(group, cycle, receipts);
    }

    static List<Status> visible(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot snapshot,
                                GroupChatStore.AuthorizedHistory history) throws IOException {
        var cycle = snapshot.cycle();
        if (cycle == null || !cycle.highProfile() || !cycle.state().active()
                || history.committedThrough() != snapshot.ledgerThrough()) return List.of();
        var group = snapshot.group();
        var roster = store.group(group);
        if (roster == null) return List.of();
        var statuses = new ArrayList<Status>();
        for (var receipt : store.spaceOutletReceipts(group, cycle.id())) {
            var maid = roster.member(receipt.maid());
            if (maid == null || !receipt.event().equals(key(group, cycle.id(), maid))
                    || receipt.source() > cycle.committedThrough()
                    || !hasRow(history, receipt.origin(), receipt.originAuthor())
                    || !hasRow(history, receipt.source(), receipt.maid())
                    || !store.ownerSeesPublicRow(group, maid.owner(), receipt.origin(), receipt.originAuthor())
                    || !store.ownerSeesPublicRow(group, maid.owner(), receipt.source(), receipt.maid())
                    || MaidGroupChatMembers.replyContact(server, maid) == null
                    || server.getPlayerList().getPlayer(maid.owner()) == null) continue;
            var current = store.publicAuthorizedHistory(group, maid, id -> server.getPlayerList().getPlayer(id) != null);
            if (hasRow(current, receipt.origin(), receipt.originAuthor())
                    && hasRow(current, receipt.source(), receipt.maid())) {
                statuses.add(new Status(receipt.source(), receipt.state()));
            }
        }
        return List.copyOf(statuses);
    }

    private static boolean matches(GroupChatStore.AuthorizedHistory history, Message message) {
        return history.messages().stream().anyMatch(row -> row.sequence() == message.sequence()
                && row.sender().equals(message.sender()) && row.timestampMillis() == message.timestampMillis()
                && row.type() == message.type() && row.text().equals(message.text()));
    }

    private static boolean hasRow(GroupChatStore.AuthorizedHistory history, long sequence, Actor sender) {
        return history.messages().stream().anyMatch(row -> row.sequence() == sequence && row.sender().equals(sender));
    }
}
