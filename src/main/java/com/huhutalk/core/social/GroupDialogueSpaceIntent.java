package com.huhutalk.core.social;

import com.google.gson.JsonElement;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.social.GroupDialogueScheduler.Event;
import com.huhutalk.core.social.GroupDialogueScheduler.Request;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.GroupMediaOutletPayloads;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class GroupDialogueSpaceIntent {
    enum State { WRITE_UNKNOWN, PUBLISHED, REJECTED }

    record Receipt(UUID event, Actor maid, long source, Actor originAuthor, long origin, State state, UUID postId) {}
    record Status(long source, State state) {}

    static boolean requested(JsonElement flag) {
        return flag != null && flag.isJsonPrimitive() && flag.getAsJsonPrimitive().isBoolean()
                && flag.getAsBoolean();
    }

    static boolean settled(GroupPaymentService.Entry payment, UUID operation, Request request, Member maid,
                           Message source) {
        return operation.equals(payment.operationId()) && request.scope().group().equals(payment.group())
                && payment.call() == null && maid.actor().id().equals(payment.maid())
                && payment.stage() == GroupPaymentService.Stage.REPLY && payment.trigger() == request.trigger()
                && request.event().equals(payment.event())
                && new Event(Source.GROUP_MESSAGE, source.sequence()).equals(payment.event())
                && Actor.player(request.player()).equals(source.sender())
                && request.player().equals(payment.requester()) && request.player().equals(payment.payer())
                && payment.payerType() == GroupPaymentService.PayerType.PERSONAL
                && payment.status() == GroupPaymentService.Status.SUCCEEDED
                && payment.submittedAt() != null && payment.settledAt() != null;
    }

    static UUID key(UUID group, UUID cycle, Actor maid, UUID owner) {
        return UUID.nameUUIDFromBytes((group + ":" + cycle + ":" + maid.id() + ":space_owner:" + owner)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static ServerPlayer owner(MinecraftServer server, GroupChatStore store, UUID group, Member maid,
                                      Entity entity) throws IOException {
        if (!server.isSameThread() || entity.isRemoved() || entity.getServer() != server) return null;
        var roster = store.group(group);
        var owner = server.getPlayerList().getPlayer(maid.owner());
        if (roster == null || !maid.equals(roster.member(maid.actor())) || owner == null
                || owner.hasDisconnected() || owner.isSpectator()
                || roster.member(Actor.player(maid.owner())) == null
                || MaidGroupChatMembers.replyContact(server, maid).maid() != entity) return null;
        return owner;
    }

    private static boolean textSource(GroupChatStore.AuthorizedHistory history, Actor author, long sequence) {
        return history.messages().stream().anyMatch(row -> row.sequence() == sequence
                && row.sender().equals(author) && row.type() == MessageType.TEXT);
    }

    private static boolean exactText(GroupChatStore.AuthorizedHistory history, Message message) {
        return message.type() == MessageType.TEXT && history.messages().stream().anyMatch(row ->
                row.sequence() == message.sequence() && row.sender().equals(message.sender())
                        && row.type() == message.type() && row.timestampMillis() == message.timestampMillis()
                        && row.text().equals(message.text()));
    }

    static boolean eligible(MinecraftServer server, GroupChatStore store, UUID group, Member maid, Entity entity,
                            Message source, GroupChatStore.AuthorizedHistory frozen) throws IOException {
        if (source == null || frozen == null || source.sender().kind() != Kind.PLAYER
                || !exactText(frozen, source)
                || !store.spaceOutlet(group, maid.actor().id(), maid.owner())
                || owner(server, store, group, maid, entity) == null) return false;
        var settings = GroupChatSchedulingSettings.load(server.getWorldPath(LevelResource.ROOT), false);
        var scope = new SocialPolicyStore.Scope(maid.owner(), maid.actor().id().toString());
        return GroupChatSchedulingSettings.mediaOutlets(server.getWorldPath(LevelResource.ROOT), group)
                        .profile().policy(GroupMediaOutletPayloads.Kind.SPACE).enabled()
                && settings.highBudget(group) && !settings.disabledGroups().contains(group)
                && !settings.disabledMaids().contains(maid.actor().id())
                && SpaceService.socialPolicy(server).effective(scope).allows(SocialPolicyStore.Stage.GROUP_PLAYER)
                && store.canSeeMessage(group, Actor.player(maid.owner()), null, source.sequence());
    }

    static void deliver(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot bound,
                        Message posted, Member maid, Entity entity, Message source,
                        GroupChatStore.AuthorizedHistory frozen) throws IOException {
        if (!server.isSameThread() || source == null || frozen == null
                || !GroupDialoguePrivateIntent.committed(store, bound, posted, maid)) return;
        UUID group = bound.group();
        UUID cycle = bound.cycle().id();
        UUID event = key(group, cycle, maid.actor(), maid.owner());
        var rows = new ArrayList<>(store.spaceOutletReceipts(group, cycle));
        if (rows.stream().anyMatch(row -> event.equals(row.event()))) return;
        int index = rows.size();
        rows.add(new Receipt(event, maid.actor(), posted.sequence(), source.sender(), source.sequence(),
                State.WRITE_UNKNOWN, null));
        store.writeSpaceOutletReceipts(group, cycle, rows);
        var post = SpaceService.publishAutonomousGroupNote(owner(server, store, group, maid, entity), entity,
                maid.actor().id().toString(), event, SpaceService.AutonomousGroupNote.GROUP_ACTIVITY_UPDATE, () -> {
                    try {
                        if (!GroupDialoguePrivateIntent.committed(store, bound, posted, maid)
                                || !eligible(server, store, group, maid, entity, source, frozen)
                                || !store.canSeeMessage(group, Actor.player(maid.owner()), null, posted.sequence())) {
                            return false;
                        }
                        var history = GroupChatService.publicAuthorizedHistory(server, entity, group);
                        if (!exactText(history, source) || !exactText(history, posted)) return false;
                        var rules = GroupChatSchedulingSettings.mediaOutlets(server.getWorldPath(LevelResource.ROOT), group)
                                .profile().policy(GroupMediaOutletPayloads.Kind.SPACE);
                        return rules.enabled() && store.tryClaimOutletTempo(group, GroupMediaOutletPayloads.Kind.SPACE,
                                server.overworld().getGameTime(), rules.intervalSeconds());
                    } catch (IOException | SecurityException failure) {
                        HuhuTalk.LOGGER.warn("Could not revalidate Space outlet for source {}", posted.sequence());
                        return false;
                    }
                });
        rows.set(index, new Receipt(event, maid.actor(), posted.sequence(), source.sender(), source.sequence(),
                post.isPresent() ? State.PUBLISHED : State.REJECTED, post.orElse(null)));
        store.writeSpaceOutletReceipts(group, cycle, rows);
    }

    static List<Status> visible(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot snapshot,
                                Member viewer, Entity entity, GroupChatStore.AuthorizedHistory history)
            throws IOException {
        if (snapshot == null || history == null || snapshot.cycle() == null
                || !snapshot.cycle().highProfile() || !snapshot.cycle().state().active()
                || history.committedThrough() != snapshot.ledgerThrough()) return List.of();
        var group = store.group(snapshot.group());
        var cycle = snapshot.cycle().id();
        var results = new ArrayList<Status>();
        for (var row : store.spaceOutletReceipts(group.id(), cycle)) {
            var maid = group.member(row.maid());
            if (maid == null || !key(group.id(), cycle, maid.actor(), maid.owner()).equals(row.event())
                    || !textSource(history, row.originAuthor(), row.origin())
                    || !textSource(history, row.maid(), row.source())) continue;
            var publisher = maid.equals(viewer) ? entity : MaidGroupChatMembers.replyContact(server, maid).maid();
            if (publisher == null || owner(server, store, group.id(), maid, publisher) == null
                    || !store.canSeeMessage(group.id(), Actor.player(maid.owner()), null, row.origin())
                    || !store.canSeeMessage(group.id(), Actor.player(maid.owner()), null, row.source())) continue;
            var current = GroupChatService.publicAuthorizedHistory(server, publisher, group.id());
            if (textSource(current, row.originAuthor(), row.origin()) && textSource(current, row.maid(), row.source())) {
                results.add(new Status(row.source(), row.state()));
            }
        }
        return List.copyOf(results);
    }
}
