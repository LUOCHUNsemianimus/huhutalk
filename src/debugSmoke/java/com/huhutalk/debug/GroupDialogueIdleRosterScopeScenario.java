package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatService.OrdinaryMode;
import com.huhutalk.core.social.GroupChatService.OrdinaryParticipation;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Change;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.minecraft.server.MinecraftServer;

import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.*;

final class GroupDialogueIdleRosterScopeScenario {
    static final String CHECK = "group-idle-roster-selected-runtime";
    private static final Gson JSON = new Gson();
    private static final List<String> NAMES = List.of("FixtureRosterIris", "FixtureRosterFern");
    private static final List<String> LINES = List.of("The lantern is ready.", "I will leave it by the door.",
            "The path looks clear.", "We can leave the gate open.");
    private static final int QUIET_SECONDS = 5;
    private static final int FOLLOWUP_SECONDS = 2;
    private static final int SPONSOR_LIMIT = 8;
    private static final long COOLDOWN = TimeUnit.SECONDS.toNanos(20);

    record Exchange(String account, JsonObject payload, JsonObject prompt, JsonObject cycle,
                    long receivedNanos, int status, JsonObject answer) {}

    private final UUID host;
    private final UUID peer;
    private final UUID request = UUID.randomUUID();
    private final UUID group;
    private final List<Exchange> http = new CopyOnWriteArrayList<>();
    private final Map<String, Object> facts = new LinkedHashMap<>();
    private volatile Map<String, Actor> maids = Map.of();
    private Path settings;
    private Path archive;
    private Snapshot initial;
    private Snapshot latest;
    private OrdinaryParticipation selected;
    private CompletableFuture<Boolean> pending;
    private boolean worldComplete;
    private int firstTick = -1;
    private long firstTickAt;
    private long selectedEnabledAt;
    private long closedAt;
    private long allEnabledAt;
    private long nextSample;
    private List<Message> hostPosts = List.of();
    private List<Message> peerPosts = List.of();

    GroupDialogueIdleRosterScopeScenario(UUID host, UUID peer) {
        this.host = host;
        this.peer = peer;
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + host + ":" + request).getBytes(StandardCharsets.UTF_8));
    }

    UUID group() { return group; }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    synchronized Exchange reply(String account, JsonObject payload, JsonObject prompt, long receivedNanos)
            throws IOException {
        int index = http.size();
        var cycle = read(archive).getAsJsonObject("cycle");
        var actor = maids.get(prompt.get("character").getAsString());
        boolean valid = index < LINES.size() && "host".equals(account) && actor != null;
        var answer = new JsonObject();
        if (valid) {
            answer.addProperty("mode", "public");
            answer.addProperty("text", LINES.get(index));
            if (index == 0) {
                answer.addProperty("nextActor", actor.id().toString());
            } else if (index == 2) {
                var other = maids.values().stream().filter(candidate -> !candidate.equals(actor)).findFirst().orElseThrow();
                answer.addProperty("nextActor", other.id().toString());
            } else {
                answer.addProperty("dialogueDecision", "end_v1");
            }
        }
        var row = new Exchange(account, payload, prompt, cycle, receivedNanos, valid ? 200 : 400, answer);
        http.add(row);
        return row;
    }

    boolean tick(MinecraftServer server, NightGroupVideoMediaProbe ownerMedia, NightGroupVideoMediaProbe peerMedia) {
        hostPosts = ownerMedia.groupMessages();
        peerPosts = peerMedia.groupMessages();
        if (pending != null) {
            if (!pending.isDone()) return false;
            worldComplete = pending.join();
            pending = null;
        }
        if (worldComplete) {
            if (hostPosts.size() < latest.posts().size() || peerPosts.size() < latest.posts().size()) return false;
            require(latest.posts().equals(hostPosts) && latest.posts().equals(peerPosts),
                    "Roster broadcasts did not match durable posts on both connections");
            return true;
        }
        long now = System.nanoTime();
        if (now >= nextSample) {
            nextSample = now + TimeUnit.MILLISECONDS.toNanos(100);
            pending = server.submit(() -> {
                try {
                    return advance(server);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
        }
        return false;
    }

    private boolean advance(MinecraftServer server) throws IOException {
        if (firstTick < 0) {
            firstTick = server.getTickCount();
            firstTickAt = System.nanoTime();
            return false;
        }
        if (initial == null) {
            if (server.getTickCount() <= firstTick
                    || System.nanoTime() - firstTickAt <= TimeUnit.MILLISECONDS.toNanos(100)) return false;
            prepare(server);
            return false;
        }
        var observed = List.copyOf(http);
        latest = snapshot(server, host, group);
        require(observed.size() <= 4 && observed.stream().allMatch(row -> row.status() == 200)
                && latest.posts().size() <= 4 && latest.ledger().size() <= 4, "Unexpected roster activity");
        var owner = server.getPlayerList().getPlayer(host);
        if (closedAt == 0 && endedAt(latest, 2) && observed.size() == 2) {
            verify(observed, 2);
            facts.put("selectedSnapshot", latest);
            facts.put("betweenPhasesSettings", configure(false));
            closedAt = System.nanoTime();
            facts.put("closedAtNanos", closedAt);
        } else if (closedAt != 0 && allEnabledAt == 0) {
            require(latest.equals(facts.get("selectedSnapshot")) && observed.size() == 2,
                    "Selected cycle changed while opening was closed");
            if (System.nanoTime() - closedAt < COOLDOWN) return false;
            var before = GroupChatService.idleParticipation(owner, group, null);
            if (!eligible(before)) return false;
            facts.put("beforeRestore", before);
            facts.put("cooldownWaitNanos", System.nanoTime() - closedAt);
            require(before.equals(selected), "Selected setting changed during the cooldown wait");
            var restored = GroupChatService.idleParticipation(owner, group,
                    new Change(before.version(), OrdinaryMode.ALL, List.of()));
            verifyReadback(server, restored, OrdinaryMode.ALL, List.of());
            require(restored.version() > before.version(), "ALL did not advance the CAS version");
            facts.put("allSettings", configure(true));
            allEnabledAt = System.nanoTime();
            facts.put("allEnabledAtNanos", allEnabledAt);
        } else if (allEnabledAt != 0 && endedAt(latest, 4) && observed.size() == 4) {
            verify(observed, 4);
            facts.put("finalSettings", configure(false));
            return true;
        }
        return false;
    }

    private void prepare(MinecraftServer server) throws IOException {
        var owner = server.getPlayerList().getPlayer(host);
        require(owner != null && server.getPlayerList().getPlayer(peer) != null, "Roster players disconnected");
        settings = root(server).resolve("huhutalk_group_scheduling.json");
        archive = root(server).resolve("huhutalk_group_chat").resolve(group + ".json");
        maids = createGroup(server, host, request, NAMES, "Sponsored idle roster", peer);
        var persisted = JSON.fromJson(read(archive).get("group"), com.huhutalk.common.chat.GroupChat.Group.class);
        require(persisted.members().size() == 4 && persisted.members().getFirst().actor().equals(Actor.player(host))
                && persisted.member(Actor.player(peer)) != null && maids.values().stream().allMatch(actor ->
                        persisted.member(actor) != null && host.equals(persisted.member(actor).owner())),
                "CREATE did not persist the expected owner, peer and owned maids");
        facts.put("createdGroup", persisted);
        facts.put("creationTick", server.getTickCount());
        facts.put("creationNanos", System.nanoTime());
        require(GroupChatScheduler.payments(server).sponsorStatus(owner, group, true).mayEnable(),
                "Owner cannot enable the roster sponsor");
        GroupChatScheduler.payments(server).enableSponsor(owner, group, SPONSOR_LIMIT);
        facts.put("initialSettings", configure(false));
        initial = snapshot(server, host, group);
        require(initial.posts().isEmpty() && initial.cycle() == null && initial.ledger().isEmpty()
                && initial.sponsor().used() == 0, "Roster group was not empty before enabling");
        var before = GroupChatService.idleParticipation(owner, group, null);
        facts.put("beforeSelection", before);
        require(before.mode() == OrdinaryMode.ALL && before.canEdit() && eligible(before),
                "Both owned maids must qualify before roster selection");
        var ids = List.of(maids.get(NAMES.getFirst()).id());
        selected = GroupChatService.idleParticipation(owner, group, new Change(before.version(), OrdinaryMode.SELECTED, ids));
        verifyReadback(server, selected, OrdinaryMode.SELECTED, ids);
        require(selected.version() > before.version(), "SELECTED did not advance the CAS version");
        selectedEnabledAt = System.nanoTime();
        facts.put("selectedSettings", configure(true));
        facts.put("selectedEnabledAtNanos", selectedEnabledAt);
    }

    private void verifyReadback(MinecraftServer server, OrdinaryParticipation saved, OrdinaryMode mode,
                                List<UUID> ids) throws IOException {
        var owner = GroupChatService.idleParticipation(server.getPlayerList().getPlayer(host), group, null);
        var reader = GroupChatService.idleParticipation(server.getPlayerList().getPlayer(peer), group, null);
        facts.put(mode.name() + "Readback", List.of(saved, owner, reader));
        require(saved.equals(owner) && owner.canEdit() && owner.mode() == mode && owner.selected().equals(ids)
                && eligible(owner) && !reader.canEdit() && reader.version() == owner.version()
                && reader.mode() == mode && reader.selected().equals(ids) && eligible(reader),
                "Owner CAS settings or peer read-only view did not match");
    }

    private boolean eligible(OrdinaryParticipation scope) {
        return Set.copyOf(scope.eligible()).equals(maids.values().stream().map(Actor::id).collect(Collectors.toSet()));
    }

    private JsonObject configure(boolean enabled) throws IOException {
        var document = Files.exists(settings) ? read(settings) : new JsonObject();
        int playerRounds = document.has("playerRounds") ? document.get("playerRounds").getAsInt() : 2;
        override(document, "groupOverrides", new Scheduling(enabled, playerRounds, enabled ? 2 : 0));
        override(document, "groupAutonomyOverrides", new AutonomyProfile(QUIET_SECONDS, false, 0));
        override(document, "groupHighCadenceOverrides", FOLLOWUP_SECONDS);
        if (!document.has("highBudgetGroups")) document.add("highBudgetGroups", new JsonArray());
        var high = document.getAsJsonArray("highBudgetGroups").asList();
        high.removeIf(row -> group.toString().equals(row.getAsString()));
        if (enabled) document.getAsJsonArray("highBudgetGroups").add(group.toString());
        Files.writeString(settings, document.toString());
        return read(settings);
    }

    private void override(JsonObject document, String field, Object value) {
        if (!document.has(field)) document.add(field, new JsonObject());
        document.getAsJsonObject(field).add(group.toString(), JSON.toJsonTree(value));
    }

    private static boolean endedAt(Snapshot sample, int count) {
        return sample.posts().size() == count && sample.ledger().size() == count
                && sample.ledger().stream().allMatch(row -> row.settledAt() != null) && sample.cycle() != null
                && "ENDED".equals(sample.cycle().get("state").getAsString());
    }

    private void verify(List<Exchange> observed, int count) {
        var sponsor = latest.sponsor();
        require(sponsor.own() && sponsor.enabled() && !sponsor.paused() && sponsor.dailyLimit() == SPONSOR_LIMIT
                && sponsor.version() == initial.sponsor().version() && sponsor.used() == count
                && sponsor.confirmed() == count && sponsor.reserved() == 0 && sponsor.unknown() == 0,
                "Roster charges did not settle under the original sponsor");
        var opening = observed.get(count - 2);
        var followup = observed.getLast();
        long continuation = followup.receivedNanos() - opening.receivedNanos();
        require(continuation >= TimeUnit.SECONDS.toNanos(FOLLOWUP_SECONDS) && continuation < COOLDOWN
                && opening.cycle().get("id").equals(followup.cycle().get("id"))
                && latest.cycle().get("committedThrough").getAsLong() == count,
                "Expected a short continuation within the same durable round");
        var selectedId = maids.get(NAMES.getFirst()).id().toString();
        require(observed.getFirst().receivedNanos() - selectedEnabledAt >= TimeUnit.SECONDS.toNanos(QUIET_SECONDS),
                "SELECTED opened before the configured quiet interval");
        require(latest.ledger().stream().map(GroupPaymentService.Entry::operationId).distinct().count() == count
                && latest.ledger().stream().map(GroupPaymentService.Entry::requestId).distinct().count() == count,
                "Each model turn must have its own request and operation");
        if (count == 4) {
            require(opening.receivedNanos() >= allEnabledAt && !opening.cycle().get("id").equals(observed.getFirst().cycle().get("id"))
                    && !latest.posts().get(2).sender().equals(latest.posts().get(3).sender()),
                    "ALL did not start a new round with two distinct speakers");
        }
        for (int i = 0; i < count; i++) {
            var row = observed.get(i);
            var post = latest.posts().get(i);
            var character = row.prompt().get("character").getAsString();
            var actor = maids.get(character);
            var roster = row.prompt().getAsJsonArray("roster").asList().stream()
                    .map(value -> value.getAsJsonObject().get("id").getAsString()).collect(Collectors.toSet());
            if (i < 2) require(roster.equals(Set.of(selectedId)) && selectedId.equals(actor.id().toString()),
                    "Unselected maid entered the SELECTED prompt or replied");
            if (i == 2) require(roster.equals(maids.values().stream().map(item -> item.id().toString())
                    .collect(Collectors.toSet())), "ALL opening omitted an eligible maid");
            if (i % 2 == 1) require(actor.id().toString().equals(observed.get(i - 1).answer().get("nextActor").getAsString()),
                    "Continuation ignored the supplied next actor");
            var charge = latest.ledger().stream()
                    .filter(entry -> entry.requestId().toString().equals(row.cycle().get("replyRequest").getAsString()))
                    .findFirst().orElseThrow();
            require(post.type() == MessageType.TEXT && post.sequence() == i + 1 && post.sender().equals(actor)
                    && post.text().equals(LINES.get(i)) && row.cycle().get("committedThrough").getAsLong() == i
                    && charge.operationId().toString().equals(row.cycle().get("paymentOperation").getAsString())
                    && group.equals(charge.requester()) && charge.call() == null
                    && charge.trigger() == Trigger.IDLE && charge.event().source() == Source.IDLE_EPOCH
                    && charge.event().sequence() == (i < 2 ? 1 : 3)
                    && charge.stage() == GroupPaymentService.Stage.REPLY && charge.maid().equals(actor.id())
                    && charge.payerType() == GroupPaymentService.PayerType.SPONSOR && host.equals(charge.payer())
                    && charge.authorizationVersion() == sponsor.version() && charge.submittedAt() != null
                    && charge.status() == GroupPaymentService.Status.SUCCEEDED && charge.units() == 1
                    && new GroupPaymentService.Usage(3L, 2L, 5L, null, null, null, null).equals(charge.usage()),
                    "HTTP exchange, persisted sender and paid IDLE REPLY did not correlate");
        }
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<>(facts);
        result.put("group", group);
        result.put("host", host);
        result.put("peer", peer);
        result.put("maids", maids);
        result.put("initial", initial);
        result.put("latest", latest);
        result.put("http", List.copyOf(http));
        result.put("hostBroadcasts", hostPosts);
        result.put("peerBroadcasts", peerPosts);
        return result;
    }
}
