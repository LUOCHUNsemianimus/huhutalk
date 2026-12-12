// Adapted for Forge 1.20.1 from HuhuTalk v1.2.2 (57cad05), Apache-2.0.
// https://github.com/LUOCHUNsemianimus/huhutalk/tree/57cad05a3006612f51f9fc778e9b88cb1482deef
package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class GroupDialogueOutingIntent {
    enum State { UNKNOWN, REJECTED, PROPOSED, ACTIVE, RETURNING, FINISHED, CANCELLED }

    record Receipt(UUID event, Actor maid, long source, Actor originAuthor, long origin, State state) {}
    record Status(long source, State state) {}

    static UUID key(UUID group, UUID cycle, Actor maid) {
        return UUID.nameUUIDFromBytes((group + ":" + cycle + ":" + maid.id() + ":picnic")
                .getBytes(StandardCharsets.UTF_8));
    }

    static void deliver(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot bound,
                        Message posted, Member maid, Entity entity, Message origin,
                        GroupChatStore.AuthorizedHistory frozen) throws IOException {
        if (!server.isSameThread() || frozen == null || origin.type() != MessageType.TEXT
                || !GroupDialoguePrivateIntent.committed(store, bound, posted, maid)) return;
        UUID group = bound.group();
        UUID cycle = bound.cycle().id();
        UUID event = key(group, cycle, maid.actor());
        var rows = new ArrayList<>(store.outingReceipts(group, cycle));
        var service = SpaceService.groupActivities(server);
        if (rows.stream().anyMatch(row -> row.event().equals(event)) || service.find(event).isPresent()) return;
        if (!contains(frozen, origin.sender(), origin.sequence())) return;
        var current = store.publicAuthorizedHistory(group, maid, id -> server.getPlayerList().getPlayer(id) != null);
        if (current == null || !contains(current, origin.sender(), origin.sequence())
                || !contains(current, maid.actor(), posted.sequence())) return;

        int index = rows.size();
        rows.add(new Receipt(event, maid.actor(), posted.sequence(), origin.sender(), origin.sequence(), State.UNKNOWN));
        store.writeOutingReceipts(group, cycle, rows);
        var settings = GroupChatSchedulingSettings.load(server.getWorldPath(LevelResource.ROOT), false);
        var opportunity = settings.highBudget(group) ? GroupPicnic.autonomousOpportunity(server, store.group(group),
                maid, entity, settings, SpaceService.socialPolicy(server)) : null;
        boolean proposed = opportunity != null
                && GroupPicnic.recordAutonomous(server, store.group(group), posted, opportunity, event, cycle);
        rows.set(index, new Receipt(event, maid.actor(), posted.sequence(), origin.sender(), origin.sequence(),
                proposed ? State.PROPOSED : State.REJECTED));
        store.writeOutingReceipts(group, cycle, rows);
    }

    static List<Status> visible(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot snapshot,
                                GroupChatStore.AuthorizedHistory history) throws IOException {
        if (history == null || history.committedThrough() != snapshot.ledgerThrough()) return List.of();
        var service = SpaceService.groupActivities(server);
        var result = new ArrayList<Status>();
        for (var row : store.outingReceipts(snapshot.group(), snapshot.cycle().id())) {
            if (!contains(history, row.maid(), row.source()) || !contains(history, row.originAuthor(), row.origin())) continue;
            var activity = service.find(row.event());
            var state = activity.map(value -> switch (value.phase()) {
                case PLANNED -> State.PROPOSED;
                case ACTIVE -> State.ACTIVE;
                case RETURNING -> State.RETURNING;
                case FINISHED -> State.FINISHED;
                case CANCELLED -> State.CANCELLED;
            }).orElse(row.state() == State.PROPOSED ? State.UNKNOWN : row.state());
            result.add(new Status(row.source(), state));
        }
        return List.copyOf(result);
    }

    private static boolean contains(GroupChatStore.AuthorizedHistory history, Actor author, long source) {
        return history.messages().stream().anyMatch(row -> row.sequence() == source
                && row.sender().equals(author) && row.type() == MessageType.TEXT);
    }
}
