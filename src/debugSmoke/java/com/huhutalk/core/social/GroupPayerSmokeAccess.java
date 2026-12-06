package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.MinecraftServer;

public final class GroupPayerSmokeAccess {
    private GroupPayerSmokeAccess() {}

    public static java.util.Map<String, Object> picnicReadiness(ServerPlayer owner, UUID groupId, Actor host)
            throws IOException {
        var server = owner.server;
        if (!server.isSameThread()) throw new IllegalStateException("Readiness requires the server thread");
        var group = GroupChatService.store(server).group(groupId);
        if (group == null) return java.util.Map.of("groupPresent", false);
        var organizer = group.member(host);
        var settings = GroupChatSchedulingSettings.load(
                server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT), false);
        var policy = com.huhutalk.core.space.SpaceService.socialPolicy(server);
        var limits = GroupPicnic.outingPolicy(server, groupId);
        var activity = com.huhutalk.core.space.SpaceService.groupActivities(server);
        var candidates = new java.util.ArrayList<java.util.Map<String, Object>>();
        var hostEntity = organizer == null ? null
                : com.huhutalk.integration.maid.MaidGroupChatMembers.find(server, organizer);
        var places = hostEntity == null ? List.<GroupActivity.Place>of()
                : com.huhutalk.integration.maid.MaidPicnicMovement.candidates(hostEntity);
        for (var member : group.members()) {
            if (member.actor().kind() != com.huhutalk.common.chat.GroupChat.Kind.MAID) continue;
            var maid = com.huhutalk.integration.maid.MaidGroupChatMembers.find(server, member);
            if (maid == null) {
                candidates.add(java.util.Map.of("maid", member.actor().id(), "entityPresent", false));
                continue;
            }
            var scope = new SocialPolicyStore.Scope(member.owner(), member.actor().id().toString());
            candidates.add(java.util.Map.of("maid", member.actor().id(), "entity", maid.getUUID(),
                    "position", maid.position(), "ownerDistanceSquared", maid.distanceToSqr(owner),
                    "tracked", activity.observes(scope, maid.getUUID()),
                    "mayLeave", com.huhutalk.integration.maid.MaidPicnicMovement.canLeave(maid),
                    "authorized", GroupPicnic.allowsAutonomous(settings, group, member, policy),
                    "priority", com.huhutalk.integration.maid.MaidSpacePublishing.observeGroupActivity(maid).priority(),
                    "willing", GroupPicnic.willing(server, policy, member, maid),
                    "reachable", places.stream()
                            .filter(place -> com.huhutalk.integration.maid.MaidPicnicMovement.canReach(maid, place))
                            .toList()));
        }
        return java.util.Map.of("serverTick", server.getTickCount(), "policy", limits,
                "owner", owner.position(), "candidates", candidates);
    }

    public static List<GroupActivity> picnicOutings(MinecraftServer server, UUID group) throws IOException {
        return com.huhutalk.core.space.SpaceService.groupActivities(server).outings(group);
    }

    public static com.google.gson.JsonObject picnicEvidence(MinecraftServer server, Entity maid, UUID group)
            throws IOException {
        var store = GroupChatService.store(server);
        var snapshot = store.dialogueSnapshot(group);
        var result = new com.google.gson.JsonObject();
        if (snapshot == null || snapshot.cycle() == null) return result;
        var cycle = snapshot.cycle().id();
        var gson = new com.google.gson.Gson();
        result.add("receipts", gson.toJsonTree(store.outingReceipts(group, cycle)));
        result.add("spaceReceipts", gson.toJsonTree(store.spaceOutletReceipts(group, cycle)));
        result.add("visible", gson.toJsonTree(GroupDialogueOutingIntent.visible(server, store, snapshot,
                GroupChatService.publicAuthorizedHistory(server, maid, group))));
        return result;
    }

    public static List<com.huhutalk.common.chat.GroupChat.Message> seedSummaryOriginals(
            ServerPlayer author, UUID group, String marker, int recent, int originalLength) throws IOException {
        var server = author.server;
        if (!server.isSameThread()) throw new IllegalStateException("History seed requires the server thread");
        var store = GroupChatService.store(server);
        var sender = Actor.player(author.getUUID());
        var messages = new java.util.ArrayList<com.huhutalk.common.chat.GroupChat.Message>();
        for (int i = 0; i < 24; i++) {
            String prefix = i == 0 ? marker + " The cedar gate is blue. I propose repainting it. Who will check it? "
                    : "Original public observation " + i + " ";
            messages.add(store.send(group, sender, null, UUID.randomUUID(),
                    prefix + "a".repeat(originalLength - prefix.length())).message());
        }
        for (int i = 0; i < recent; i++) {
            messages.add(store.send(group, sender, null, UUID.randomUUID(), "Recent public note " + i).message());
        }
        return List.copyOf(messages);
    }

    public static com.google.gson.JsonObject readSummary(MinecraftServer server, Entity maid, UUID group)
            throws IOException {
        var summary = GroupChatService.readPublicSummary(server, maid, group);
        return summary.isEmpty() ? null : new com.google.gson.Gson().toJsonTree(summary.get()).getAsJsonObject();
    }

    public static List<com.huhutalk.common.chat.GroupChat.Message> readSummaryHistory(ServerPlayer owner, UUID group)
            throws IOException {
        var store = GroupChatService.store(owner.server);
        var actor = Actor.player(owner.getUUID());
        var messages = new java.util.ArrayList<com.huhutalk.common.chat.GroupChat.Message>();
        long before = 0;
        while (true) {
            var page = store.history(group, actor, null, before);
            messages.addAll(0, page.messages());
            if (!page.more()) return List.copyOf(messages);
            before = page.messages().getFirst().sequence();
        }
    }

    public static long seedPublicHistory(ServerPlayer author, Entity maid, UUID group, String original)
            throws IOException {
        var server = author.server;
        if (!server.isSameThread()) throw new IllegalStateException("History seed requires the server thread");
        var store = GroupChatService.store(server);
        var sender = Actor.player(author.getUUID());
        long sequence = store.send(group, sender, null, UUID.randomUUID(), original).message().sequence();
        for (int i = 1; i <= 32; i++) {
            store.send(group, sender, null, UUID.randomUUID(), "Fixture recent note " + i);
        }
        var prepared = GroupChatService.preparePublicSummary(server, maid, group, sequence).orElseThrow();
        GroupChatService.commitPublicSummary(server, maid, group, prepared,
                new GroupHistorySummaryStore.Content("The group recorded an earlier observation.",
                        List.of(), List.of()));
        return sequence;
    }

    public static boolean creationGreeting(MinecraftServer server, UUID group) throws IOException {
        return GroupChatService.store(server).createGreeting(group);
    }

    public static com.huhutalk.common.chat.GroupChat.Group persistedGroup(MinecraftServer server, UUID group)
            throws IOException {
        return GroupChatService.store(server).group(group);
    }

    public static List<com.huhutalk.common.chat.GroupChat.Message> persistedMessages(ServerPlayer owner, UUID group)
            throws IOException {
        return GroupChatService.store(owner.server).history(group, Actor.player(owner.getUUID()), null, 0).messages();
    }

    public static com.google.gson.JsonObject persistedCycle(MinecraftServer server, UUID group) throws IOException {
        var cycle = GroupChatService.store(server).dialogueSnapshot(group).cycle();
        var result = new com.google.gson.JsonObject();
        result.addProperty("state", cycle == null ? "" : cycle.state().name());
        if (cycle != null) result.addProperty("successfulTurns", cycle.successfulTurns());
        return result;
    }

    public static void disableMaid(MinecraftServer server, UUID maid) throws IOException {
        var file = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("huhutalk_group_scheduling.json");
        var settings = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonObject();
        var disabled = settings.has("disabledMaids") ? settings.getAsJsonArray("disabledMaids")
                : new com.google.gson.JsonArray();
        disabled.add(maid.toString());
        settings.add("disabledMaids", disabled);
        java.nio.file.Files.writeString(file, settings.toString());
    }

    public static void install(MinecraftServer server,
            com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments fixture) throws IOException {
        GroupChatScheduler.installTestPayments(server, (authority, voices) ->
                new GroupChatScheduler.PaymentAssembly(fixture.open(authority),
                        fixture.transport(voices)));
    }
}
