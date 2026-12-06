package com.huhutalk.debug;

import com.google.gson.*;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.space.SpaceModels.MaidVisibility;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.network.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueSpaceOwnerScenario {
    static final String CHECK = "group-space-owner-only-outlet";
    private static final List<String> NAMES = List.of("FixtureSpaceCedar", "FixtureSpaceJuniper", "FixtureSpaceAlder");
    private static final String MARKER = "G06_SPACE_PUBLIC_MATERIAL";
    private static final String TEMPLATE = "记录了一次群活动。";
    private final List<Run> runs = new ArrayList<>();
    private volatile Run active;

    private static final class Run {
        final int kind;
        final String name;
        final UUID group;
        final GroupChatPayloads.Request anchor;
        final UUID owner;
        final UUID peer;
        final Actor maid;
        final MinecraftServer server;
        final Path root;
        final long query;
        final Map<String, Object> observations = new LinkedHashMap<>();
        final List<GroupDialogueHighProfileScenario.Observation> http = new CopyOnWriteArrayList<>();
        final Map<String, UUID> exchanges = new LinkedHashMap<>();
        CompletableFuture<Snapshot> sample;
        Snapshot committed;
        String firstWriteCycleId;
        boolean replayed;
        boolean replayAnswered;

        Run(int kind, UUID group, UUID owner, UUID peer, Actor maid, MinecraftServer server, long query) {
            this.kind = kind;
            this.name = NAMES.get(kind);
            this.group = group;
            this.owner = owner;
            this.peer = peer;
            this.maid = maid;
            this.server = server;
            this.root = server.getWorldPath(LevelResource.ROOT);
            this.query = query;
            anchor = new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.SEND_MENTIONS,
                    group, 0, "@" + name + " " + MARKER, List.of(), null, null, List.of(new Mention(maid, 0)));
        }
    }

    private record Snapshot(JsonObject group, JsonArray receipts, List<JsonObject> posts, List<Entry> payments,
                            boolean ownerListsPeer, boolean peerListsOwner) {}

    UUID group() {
        var run = active;
        return run == null ? null : run.group;
    }

    void start(ServerPlayer owner, ServerPlayer peer, int kind) {
        try {
            var server = owner.server;
            var name = NAMES.get(kind);
            var entity = NightGroupVideoAcceptanceDriver.spawnMaid(owner,
                    owner.blockPosition().south(8).east(kind), name);
            var maid = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(entity)));
            var create = UUID.randomUUID();
            var group = UUID.nameUUIDFromBytes(("huhutalk:group:" + owner.getUUID() + ":" + create)
                    .getBytes(StandardCharsets.UTF_8));
            GroupChatService.handle(owner, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                    null, 0, name, List.of(Actor.player(peer.getUUID()), maid)));
            require(GroupChatScheduler.payments(server).hasPersonalDialoguePath(peer, peer.getUUID()),
                    "Space fixture peer has no PERSONAL path");
            require(!GroupChatService.changeAutonomousSpaceOutlet(peer, group, maid.id(), false, true)
                    && !GroupChatService.changeAutonomousSpaceOutlet(owner, group, maid.id(), true, false)
                    && GroupChatService.changeAutonomousSpaceOutlet(owner, group, maid.id(), false, true),
                    "Space opt-in did not start disabled or did not enforce ownership");
            var settings = GroupDialogueHighProfileScenario.configure(server, group, false);
            long query = 0;
            if (kind == 1) {
                query = GroupPayerSmokeAccess.seedPublicHistory(peer, entity, group, MARKER + " archived original");
                var groups = settings.getAsJsonArray("historyRetrievalGroups");
                if (groups == null) {
                    groups = new JsonArray();
                    settings.add("historyRetrievalGroups", groups);
                }
                groups.add(group.toString());
                Files.writeString(server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_scheduling.json"),
                        settings.toString());
            }
            var run = new Run(kind, group, owner.getUUID(), peer.getUUID(), maid, server, query);
            run.observations.put("optIn", Map.of("default", false, "peerEnabled", false, "ownerEnabled", true));
            var initial = snapshot(run);
            require(initial.posts().isEmpty(), "Space fixture maid already has posts");
            run.observations.put("initial", initial);
            runs.add(run);
            active = run;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    void submit(DiamondCoopLocalPlayer peer) {
        peer.sendPayload(active.anchor.payload());
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    GroupDialogueHighProfileScenario.Observation reply(String account, JsonObject prompt, long nanos, String instruction) {
        var run = active;
        int index = run.http.size();
        require("peer".equals(account) && run.name.equals(prompt.get("character").getAsString())
                && index < (run.kind == 2 ? 1 : 2), "Unexpected Space outlet HTTP request");
        require(instruction.contains("space_owner: true"), "Supplier was not offered the Space outlet");
        var answer = new JsonObject();
        if (run.kind == 1 && index == 0) {
            require(!prompt.has("retrievedHistory") && !prompt.toString().contains(MARKER + " archived original"),
                    "G05 first prompt already contained the archived original");
            var first = run.server.submit(() -> snapshot(run)).join();
            require(first.posts().isEmpty() && first.receipts().isEmpty(),
                    "Outlet wrote before the G05 history query settled");
            run.observations.put("historyQueryInFlight", first);
            answer.addProperty("sequence", run.query);
        } else {
            if (run.kind == 1 || run.kind == 2) {
                run.server.submit(() -> {
                    var during = snapshot(run);
                    require(during.posts().isEmpty() && during.receipts().isEmpty(),
                            "Outlet wrote before the HTTP reply settled");
                    if (run.kind == 1) {
                        var payments = during.payments();
                        require(payments.size() == 2
                                && payments.stream().map(Entry::operationId).distinct().count() == 2
                                && payments.stream().allMatch(row -> row.submittedAt() != null
                                        && row.stage() == Stage.REPLY && row.payerType() == PayerType.PERSONAL
                                        && run.peer.equals(row.payer()) && run.maid.id().equals(row.maid()))
                                && payments.stream().anyMatch(row -> row.status() == Status.SUCCEEDED
                                        && row.settledAt() != null)
                                && payments.stream().anyMatch(row -> row.status() == Status.UNKNOWN
                                        && row.settledAt() == null),
                                "G05 sample missed the interval between the two operations");
                    }
                    run.observations.put("inFlight", during);
                    if (run.kind == 2) {
                        var owner = run.server.getPlayerList().getPlayer(run.owner);
                        try {
                            require(GroupChatService.changeAutonomousSpaceOutlet(owner, run.group, run.maid.id(),
                                    true, false), "Could not revoke in-flight Space opt-in");
                            run.observations.put("revoked", true);
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    }
                }).join();
            }
            if (run.kind == 1) {
                var rows = prompt.getAsJsonArray("retrievedHistory");
                require(rows != null && rows.size() == 1 && rows.get(0).getAsJsonObject()
                        .get("sequence").getAsLong() == run.query && rows.get(0).getAsJsonObject()
                        .get("text").getAsString().equals(MARKER + " archived original"),
                        "G05 final prompt did not retrieve the exact authorized row");
            }
            if (run.kind == 0 && index == 1) {
                var first = run.server.submit(() -> snapshot(run)).join();
                require(first.posts().size() == 1 && first.receipts().size() == 1, "Missing first Space write");
                var receipt = first.receipts().get(0).getAsJsonObject();
                var status = new JsonObject();
                status.add("source", receipt.get("source"));
                status.addProperty("state", "PUBLISHED");
                var statuses = prompt.getAsJsonArray("spaceOutletStatuses");
                var id = receipt.get("postId").getAsString();
                require(statuses != null && statuses.size() == 1 && statuses.get(0).equals(status)
                        && !prompt.toString().contains(id) && !prompt.toString().contains(run.owner.toString()),
                        "Next supplier prompt exposed internal Space fields");
                run.firstWriteCycleId = first.group().getAsJsonObject("cycle").get("id").getAsString();
                run.observations.put("firstWrite", first);
            }
            answer.addProperty("mode", "public");
            answer.addProperty("text", MARKER + (index == 0 ? " garden observation" : " garden observation rephrased"));
            answer.addProperty("space_owner", true);
            if (run.kind == 0 && index == 0) answer.addProperty("nextActor", run.maid.id().toString());
            else answer.addProperty("dialogueDecision", "end_v1");
        }
        var result = new GroupDialogueHighProfileScenario.Observation(account, prompt, nanos, 200, answer);
        run.http.add(result);
        return result;
    }

    boolean tick(DiamondCoopLocalPlayer peer, NightGroupVideoMediaProbe host, NightGroupVideoMediaProbe other,
                 net.minecraft.resources.ResourceLocation dimension) {
        var run = active;
        int calls = run.kind == 2 ? 1 : 2;
        if (run.replayed && !run.replayAnswered) {
            var result = other.takeResponse(run.anchor.id());
            if (result == null) return false;
            require(result.status() == GroupChatPayloads.Status.OK, "Peer replay did not reach the group service");
            run.observations.put("replayResponse", result);
            run.replayAnswered = true;
        }
        if (run.http.size() < calls) return false;
        require(run.http.size() == calls, "Space outlet added an HTTP operation");
        if (run.committed == null || run.replayed) {
            if (run.sample == null) run.sample = run.server.submit(() -> snapshot(run));
            if (!run.sample.isDone()) return false;
            var current = run.sample.join();
            run.sample = null;
            if (current.receipts().isEmpty() || current.payments().size() < calls
                    || current.payments().stream().anyMatch(row -> row.settledAt() == null)) return false;
            int replies = run.kind == 0 ? 2 : 1;
            var published = run.http.stream().filter(row -> row.answer().has("text"))
                    .map(row -> row.answer().get("text").getAsString()).toList();
            var hostReplies = host.groupMessages().stream().filter(row -> run.maid.equals(row.sender())).toList();
            var peerReplies = other.groupMessages().stream().filter(row -> run.maid.equals(row.sender())).toList();
            if (hostReplies.size() < replies || peerReplies.size() < replies) return false;
            require(hostReplies.equals(peerReplies) && hostReplies.stream().map(row -> row.text()).toList()
                    .equals(published), "Space outlet altered the public group replies");
            run.observations.put("ownerBroadcast", hostReplies);
            run.observations.put("peerBroadcast", peerReplies);
            require(current.payments().size() == calls && current.payments().stream().map(Entry::operationId)
                    .distinct().count() == calls && current.payments().stream().allMatch(row ->
                    row.status() == Status.SUCCEEDED && row.stage() == Stage.REPLY
                            && row.payerType() == PayerType.PERSONAL && run.peer.equals(row.payer())
                            && row.submittedAt() != null && row.maid().equals(run.maid.id())),
                    "Space outlet changed the real payment ledger");
            require(current.receipts().size() == 1 && current.posts().size() == (run.kind == 2 ? 0 : 1),
                    "Unexpected durable Space post or receipt count");
            var receipt = current.receipts().get(0).getAsJsonObject();
            require((run.kind == 2 ? "REJECTED" : "PUBLISHED").equals(receipt.get("state").getAsString())
                    && receipt.get("source").getAsLong() == hostReplies.getFirst().sequence(),
                    "Space receipt was not bound to the first committed public reply");
            if (run.kind != 2) {
                var post = current.posts().getFirst().getAsJsonObject("post");
                require(post.get("id").equals(receipt.get("postId")) && TEMPLATE.equals(post.get("text").getAsString())
                        && !post.toString().contains(MARKER), "Durable Space post differs from the neutral template");
            }
            if (run.replayed) {
                require(run.committed.equals(current), "Real replay changed the group, Space or payment state");
                run.observations.put("afterReplay", current);
                return true;
            }
            if (run.kind == 0) {
                var cycle = current.group().getAsJsonObject("cycle");
                require(cycle != null && run.firstWriteCycleId.equals(cycle.get("id").getAsString()),
                        "Space outlet did not finish the cycle that published the first reply");
                if (!"ENDED".equals(cycle.get("state").getAsString())) return false;
            }
            run.committed = current;
            if (run.kind != 0) return true;
        }
        var id = UUID.fromString(run.committed.receipts().get(0).getAsJsonObject().get("postId").getAsString());
        if (!verifyPackets(run, peer, host, other, dimension, id)) return false;
        var original = other.takeResponse(run.anchor.id());
        require(original != null, "Missing original peer send response before replay");
        run.observations.put("anchorResponse", original);
        run.replayed = true;
        submit(peer);
        return false;
    }

    private static boolean verifyPackets(Run run, DiamondCoopLocalPlayer peer, NightGroupVideoMediaProbe host,
                                         NightGroupVideoMediaProbe other, net.minecraft.resources.ResourceLocation dim,
                                         UUID id) {
        if (!space(run, "visibility", dim, new C2SSpacePacket.WritePolicy(SpaceSubject.maid(run.maid.id().toString()),
                MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY), host, null)) return false;
        if (!space(run, "ownerDetail", dim, new C2SSpacePacket.Detail(id), host, null)) return false;
        if (!space(run, "peerDetail", dim, new C2SSpacePacket.Detail(id), other, peer)) return false;
        if (!space(run, "privateForward", dim, new C2SSpacePacket.Forward(id, SpaceSubject.player(run.peer)),
                host, null)) return false;
        var request = run.exchanges.get("groupForward");
        if (request == null) {
            request = UUID.randomUUID();
            run.exchanges.put("groupForward", request);
            host.watchSpace(request);
            PacketDistributor.sendToServer(new GroupSpaceForwardPayloads.Request(request, run.group, id));
        }
        var result = host.takeSpaceGroupForward(request);
        if (result == null) return false;
        require(result.outcome() == GroupSpaceForwardPayloads.Outcome.NOT_FOUND, "Owner group forward escaped gate");
        run.observations.put("groupForward", result);
        return true;
    }

    private static boolean space(Run run, String label, net.minecraft.resources.ResourceLocation dim,
                                 C2SSpacePacket.Operation operation, NightGroupVideoMediaProbe probe,
                                 DiamondCoopLocalPlayer peer) {
        if (run.observations.containsKey(label)) return true;
        var exchange = run.exchanges.get(label);
        if (exchange == null) {
            exchange = UUID.randomUUID();
            run.exchanges.put(label, exchange);
            probe.watchSpace(exchange);
            var packet = new C2SSpacePacket(exchange, dim, operation);
            if (peer == null) PacketDistributor.sendToServer(packet);
            else peer.sendPayload(packet);
        }
        var packet = probe.takeSpace(exchange);
        if (packet == null) return false;
        var response = packet.result();
        boolean valid = switch (operation) {
            case C2SSpacePacket.WritePolicy ignored ->
                    response instanceof S2CSpacePacket.Policy policy && policy.visibility() == MaidVisibility.PUBLIC;
            case C2SSpacePacket.Detail detail when peer == null ->
                    response instanceof S2CSpacePacket.Details details && details.view().post().id().equals(detail.postId())
                            && TEMPLATE.equals(details.view().post().text()) && details.view().post().images().isEmpty()
                            && details.view().post().voice() == null;
            default -> response instanceof S2CSpacePacket.Failure failure && failure.code().name().equals("NOT_FOUND");
        };
        require(valid, "Unexpected Space response for " + label + ": " + response);
        run.observations.put(label, packet);
        return true;
    }

    List<Map<String, Object>> evidence() {
        return runs.stream().map(run -> {
            Map<String, Object> out = new LinkedHashMap<>(run.observations);
            out.put("group", run.group);
            out.put("owner", run.owner);
            out.put("peer", run.peer);
            out.put("anchor", run.anchor);
            out.put("http", List.copyOf(run.http));
            out.put("committed", run.committed);
            return out;
        }).toList();
    }

    private static Snapshot snapshot(Run run) {
        try {
            var directory = run.root.resolve("huhutalk_group_chat");
            var group = read(directory.resolve(run.group + ".json"));
            var cycle = group.has("cycle") && group.get("cycle").isJsonObject() ? group.getAsJsonObject("cycle") : null;
            var receiptFile = cycle == null ? null : directory.resolve(run.group + "."
                    + cycle.get("id").getAsString() + ".space-outlet");
            var receipts = receiptFile == null || Files.notExists(receiptFile) ? new JsonArray()
                    : JsonParser.parseString(Files.readString(receiptFile)).getAsJsonArray();
            var space = run.root.resolve("huhutalk_space/space.json");
            List<JsonObject> posts = Files.notExists(space) ? List.of() : read(space).getAsJsonArray("posts").asList()
                    .stream().map(JsonElement::getAsJsonObject).filter(row -> row.getAsJsonObject("post")
                            .getAsJsonObject("author").get("id").getAsString().equals(run.maid.id().toString())).toList();
            var payments = GroupChatScheduler.payments(run.server).ledger().stream()
                    .filter(row -> run.group.equals(row.group())).toList();
            var contacts = PlayerContactBook.get(run.server);
            var owner = new PlayerIdentity(run.owner);
            var peer = new PlayerIdentity(run.peer);
            return new Snapshot(group, receipts, posts, payments,
                    contacts.list(owner).containsKey(peer), contacts.list(peer).containsKey(owner));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static JsonObject read(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
