package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatService.OrdinaryMode;
import com.huhutalk.core.social.GroupChatService.OrdinaryParticipation;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Change;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.*;

final class GroupDialogueHighCadenceOverlapScenario {
    static final String CHECK = "group-high-cadence-overlap-runtime";
    private static final Gson JSON = new Gson();
    private static final List<String> NAMES = List.of("FixtureOverlapAster", "FixtureOverlapBirch");
    private static final int CADENCE = 8;
    private static final long CADENCE_MS = CADENCE * 1000L;
    private static final long COOLDOWN_MS = 20_000;
    private static final long ADMISSION_NS = 150_000_000L;
    private static final List<String> LINES = List.of(
            "The garden lantern is lit.", "I can check the side gate.", "Then we can close the garden gate.");

    private record Exchange(String account, JsonObject payload, JsonObject prompt, long nanos,
                            long millis, int status, JsonObject answer) {}

    private final UUID host;
    private final UUID peer;
    private final UUID primaryCreate = UUID.randomUUID();
    private final UUID secondaryCreate = UUID.randomUUID();
    private final UUID mentionRequest = UUID.randomUUID();
    final UUID primary;
    private final UUID secondary;
    private final long setupObserved = System.nanoTime();
    private final List<Exchange> http = new CopyOnWriteArrayList<>();
    private final Map<String, Object> facts = new LinkedHashMap<>();
    private volatile Map<String, Actor> maids = Map.of();
    private CompletableFuture<Boolean> pending;
    private long primaryCreated;
    private SponsorStatus sponsor;
    private OrdinaryParticipation selected;
    private Snapshot opening;
    private Snapshot main;
    private Snapshot side;
    private Actor a;
    private Actor b;
    private String bName;
    private volatile String question;
    private long openingObserved;
    private long mentionSent;
    private long freshRead;
    private GroupChatPayloads.Response mentionReceipt;
    private List<Message> ownerPosts = List.of();
    private List<Message> peerPosts = List.of();
    private Message secondaryBroadcast;

    UUID peerObservedGroup() {
        return mentionSent != 0 && secondaryBroadcast == null ? secondary : primary;
    }

    GroupDialogueHighCadenceOverlapScenario(UUID host, UUID peer) {
        this.host = host;
        this.peer = peer;
        primary = groupId(primaryCreate);
        secondary = groupId(secondaryCreate);
    }

    private UUID groupId(UUID request) {
        return UUID.nameUUIDFromBytes(("huhutalk:group:" + host + ":" + request).getBytes(StandardCharsets.UTF_8));
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    synchronized GroupDialogueIdleOpeningScenario.Observation reply(
            String account, JsonObject payload, JsonObject prompt, long nanos) {
        int index = http.size();
        String name = prompt.get("character").getAsString();
        boolean valid = false;
        var answer = new JsonObject();
        if (index == 0 && "host".equals(account) && prompt.has("roster")) {
            var roster = prompt.getAsJsonArray("roster").asList().stream().map(item -> item.getAsJsonObject()).toList();
            valid = roster.size() == 2 && maids.size() == 2 && maids.entrySet().stream().allMatch(actor ->
                    roster.stream().anyMatch(row -> actor.getKey().equals(row.get("name").getAsString())
                            && actor.getValue().id().toString().equals(row.get("id").getAsString())));
            if (valid) {
                var next = roster.stream().filter(row -> !name.equals(row.get("name").getAsString())).findFirst().orElseThrow();
                answer.addProperty("nextActor", next.get("id").getAsString());
            }
        } else if (index == 1 && "peer".equals(account) && question != null && name.equals(bName)) {
            valid = prompt.toString().contains(question);
        } else if (index == 2 && "host".equals(account) && name.equals(bName) && prompt.has("roster")) {
            valid = true;
            answer.addProperty("dialogueDecision", "end_v1");
        }
        if (valid) {
            answer.addProperty("mode", "public");
            answer.addProperty("text", LINES.get(index));
        }
        int status = valid ? 200 : 400;
        http.add(new Exchange(account, payload, prompt, nanos, System.currentTimeMillis(), status, answer));
        return new GroupDialogueIdleOpeningScenario.Observation(account, prompt, nanos, status, answer);
    }

    boolean tick(MinecraftServer server, DiamondCoopLocalPlayer client,
                 NightGroupVideoMediaProbe ownerMedia, NightGroupVideoMediaProbe peerMedia) {
        ownerPosts = ownerMedia.groupMessages();
        var observed = peerMedia.groupMessages();
        secondaryBroadcast = observed.stream().filter(post -> LINES.get(1).equals(post.text()))
                .findFirst().orElse(null);
        peerPosts = observed.stream().filter(post -> !LINES.get(1).equals(post.text())).toList();
        var receipt = peerMedia.takeResponse(mentionRequest);
        if (receipt != null) mentionReceipt = receipt;
        if (pending != null) {
            if (!pending.isDone()) return false;
            boolean complete = pending.join();
            pending = null;
            if (complete) return true;
        }
        if (opening != null && mentionSent == 0
                && ownerPosts.equals(opening.posts()) && peerPosts.equals(opening.posts())) {
            question = "@" + bName + " Can you check the side gate?";
            mentionSent = System.nanoTime();
            client.sendPayload(new GroupChatPayloads.Request(mentionRequest, GroupChatPayloads.Action.SEND_MENTIONS,
                    secondary, 0, question, List.of(), null, null, List.of(new Mention(b, 0))).payload());
        }
        var ownerView = ownerPosts;
        var peerView = peerPosts;
        var sendReceipt = mentionReceipt;
        var sideView = secondaryBroadcast;
        pending = server.submit(() -> {
            try {
                return advance(server, ownerView, peerView, sendReceipt, sideView);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
        return false;
    }

    private boolean advance(MinecraftServer server, List<Message> ownerView, List<Message> peerView,
                            GroupChatPayloads.Response sendReceipt, Message sideView) throws IOException {
        var owner = server.getPlayerList().getPlayer(host);
        var sender = server.getPlayerList().getPlayer(peer);
        require(owner != null && sender != null, "Overlap players disconnected");
        long now = System.nanoTime();
        if (primaryCreated == 0) {
            if (now - setupObserved < ADMISSION_NS) return false;
            maids = createGroup(server, host, primaryCreate, NAMES, "High cadence overlap primary", peer);
            primaryCreated = System.nanoTime();
            return false;
        }
        if (sponsor == null) {
            if (now - primaryCreated < ADMISSION_NS) return false;
            var members = new java.util.ArrayList<>(maids.values());
            members.add(Actor.player(peer));
            GroupChatService.handle(owner, new GroupChatPayloads.Request(secondaryCreate, GroupChatPayloads.Action.CREATE,
                    null, 0, "High cadence overlap secondary", members));
            facts.put("primaryCreateNanos", primaryCreated);
            facts.put("secondaryCreateNanos", System.nanoTime());
            configure(server, owner, sender);
            return false;
        }

        main = roomSnapshot(server, primary);
        side = roomSnapshot(server, secondary);
        var exchanges = List.copyOf(http);
        require(exchanges.size() <= 3 && exchanges.stream().allMatch(row -> row.status() == 200),
                "Unexpected overlap provider requests or payer");
        require(main.posts().size() <= 2 && side.posts().size() <= 2
                && main.ledger().size() <= 2 && side.ledger().size() <= 1, "Unexpected overlap posts or charges");
        if (opening == null) {
            if (main.posts().isEmpty()) return false;
            require(exchanges.size() == 1 && main.posts().size() == 1 && state(main, "CONTINUING"),
                    "First opening did not select a continuation");
            var first = exchanges.getFirst();
            a = maids.get(first.prompt().get("character").getAsString());
            bName = NAMES.stream().filter(name -> !maids.get(name).equals(a)).findFirst().orElseThrow();
            b = maids.get(bName);
            require(b.id().toString().equals(first.answer().get("nextActor").getAsString()), "Model did not select B");
            verifyPayment(main, 0, main.posts().getFirst(), a, host, Trigger.IDLE, PayerType.SPONSOR);
            verifyCycle(main, 1);
            opening = main;
            openingObserved = now;
            facts.put("opening", opening);
            facts.put("AName", first.prompt().get("character").getAsString());
            facts.put("BName", bName);
            facts.put("A", a);
            facts.put("B", b);
            return false;
        }

        long aMillis = opening.posts().getFirst().timestampMillis();
        if (freshRead == 0) {
            require(main.equals(opening), "Primary cycle advanced or changed before secondary proof");
            if (side.posts().size() < 2 || sendReceipt == null || sideView == null) {
                require(System.currentTimeMillis() - aMillis < CADENCE_MS,
                        "Secondary reply and send receipt missed the cadence window");
                return false;
            }
            var submitted = side.posts().getFirst();
            var reply = side.posts().getLast();
            require(sendReceipt.status() == GroupChatPayloads.Status.OK
                    && sendReceipt.groups().stream().anyMatch(group -> group.id().equals(secondary))
                    && sendReceipt.messages().equals(List.of(submitted))
                    && submitted.sender().equals(Actor.player(peer)) && submitted.text().equals(question),
                    "Peer C2S send was not committed and acknowledged");
            var stored = read(root(server).resolve("huhutalk_group_chat").resolve(secondary + ".json"));
            var row = stored.getAsJsonArray("entries").get(0).getAsJsonObject();
            require(mentionRequest.toString().equals(row.get("request").getAsString())
                    && JSON.toJsonTree(List.of(new Mention(b, 0))).equals(row.get("mentions")),
                    "Durable explicit mention does not target the selected B");
            require(exchanges.size() == 2, "Expected one opening and one explicit provider request");
            verifyPayment(side, 0, reply, b, peer, Trigger.EXPLICIT, PayerType.PERSONAL);
            require((side.cycle() == null || state(side, "ENDED")) && !side.sponsor().enabled()
                    && side.ledger().getFirst().event().source() == Source.GROUP_MESSAGE
                    && side.ledger().getFirst().event().sequence() == submitted.sequence()
                    && reply.equals(sideView) && reply.text().equals(LINES.get(1)), "Secondary reply was not isolated");
            var fresh = GroupChatService.idleParticipation(owner, primary, null);
            freshRead = System.nanoTime();
            long readMillis = System.currentTimeMillis();
            facts.put("freshEligibility", fresh);
            facts.put("freshEligibilityMillis", readMillis);
            require(readMillis - aMillis < CADENCE_MS && freshRead - openingObserved < CADENCE_MS * 1_000_000
                    && side.ledger().getFirst().settledAt() - aMillis < CADENCE_MS
                    && reply.timestampMillis() >= aMillis && reply.timestampMillis() <= readMillis
                    && fresh.mode() == OrdinaryMode.SELECTED && fresh.version() == selected.version()
                    && fresh.selected().equals(selected.selected()) && !fresh.eligible().contains(b.id()),
                    "Fresh SELECTED read did not exclude B before the cadence deadline");
            facts.put("secondaryMentionEntry", row);
            facts.put("secondaryProof", side);
            return false;
        }

        if (state(main, "CANCELLED")) {
            require(exchanges.size() == 2 && main.posts().equals(opening.posts()) && main.ledger().equals(opening.ledger())
                    && main.sponsor().used() == 1 && sameWatermark(main, opening)
                    && System.currentTimeMillis() - aMillis >= CADENCE_MS
                    && System.currentTimeMillis() - aMillis < COOLDOWN_MS
                    && System.currentTimeMillis() - side.posts().getLast().timestampMillis() < COOLDOWN_MS,
                    "Cancellation does not match the cross-room cooldown boundary");
            facts.put("cancelledObservedNanos", now);
            facts.put("cancelledObservedMillis", System.currentTimeMillis());
            throw new IllegalStateException("Cross-room cooldown reproduced: B " + b.id()
                    + " settled in secondary " + secondary + " before cadence; primary cycle "
                    + main.cycle().get("id") + " CANCELLED at " + main.cycle().get("committedThrough")
                    + " without a primary B provider request");
        }
        require(System.currentTimeMillis() - aMillis < COOLDOWN_MS,
                "Primary continuation did not complete within the 20 second boundary");
        if (main.posts().size() < 2) return false;
        require(exchanges.size() == 3 && state(main, "ENDED")
                && main.cycle().get("id").equals(opening.cycle().get("id"))
                && main.cycle().get("triggerSequence").equals(opening.cycle().get("triggerSequence"))
                && main.posts().getFirst().equals(opening.posts().getFirst())
                && main.ledger().getFirst().equals(opening.ledger().getFirst())
                && side.equals(facts.get("secondaryProof")), "Continuation changed the original cycle or secondary proof");
        verifyCycle(main, 2);
        var last = main.posts().getLast();
        verifyPayment(main, 1, last, b, host, Trigger.IDLE, PayerType.SPONSOR);
        long elapsed = main.ledger().get(1).submittedAt() - aMillis;
        require(elapsed >= CADENCE_MS && elapsed < COOLDOWN_MS
                && exchanges.get(2).nanos() > freshRead
                && last.text().equals(LINES.getLast()) && main.sponsor().used() == 2,
                "B did not reply at the configured same-cycle cadence");
        facts.put("continuationElapsedMillis", elapsed);
        return main.posts().equals(ownerView) && main.posts().equals(peerView);
    }

    private void configure(MinecraftServer server, ServerPlayer owner, ServerPlayer sender) throws IOException {
        var groupFile = root(server).resolve("huhutalk_group_chat");
        for (UUID id : List.of(primary, secondary)) {
            var group = JSON.fromJson(read(groupFile.resolve(id + ".json")).get("group"), Group.class);
            require(group.members().size() == 4 && group.members().getFirst().actor().equals(Actor.player(host))
                    && group.member(Actor.player(peer)) != null
                    && maids.values().stream().allMatch(maid -> group.member(maid) != null
                            && host.equals(group.member(maid).owner())), "CREATE did not persist the two players and stable maids");
            facts.put(id.toString(), group);
        }
        var payments = GroupChatScheduler.payments(server);
        require(payments.hasPersonalDialoguePath(sender, peer), "Peer PERSONAL path unavailable");
        var before = payments.sponsorStatus(owner, primary, true);
        require(!before.enabled() && payments.configureSponsor(owner, primary, true, before.version(), 2),
                "Primary sponsor CAS failed");
        var configured = payments.sponsorStatus(owner, primary, true);
        require(configured.enabled() && configured.own() && configured.dailyLimit() == 2
                && configured.used() == 0, "Primary sponsor readback failed");

        var cadence = GroupChatService.cadence(owner, new GroupAutonomyPayloads.CadenceRequest(
                UUID.randomUUID(), primary, null, null));
        require(cadence.canEdit() && cadence.snapshot() != null && cadence.snapshot().seconds() != CADENCE,
                "Expected editable, non-fixture starting cadence");
        var changed = GroupChatService.cadence(owner, new GroupAutonomyPayloads.CadenceRequest(
                UUID.randomUUID(), primary, cadence.snapshot(), CADENCE));
        var reread = GroupChatService.cadence(owner, new GroupAutonomyPayloads.CadenceRequest(
                UUID.randomUUID(), primary, null, null));
        facts.put("cadence", List.of(cadence, changed, reread));
        require(changed.snapshot() != null && changed.snapshot().equals(reread.snapshot())
                && reread.snapshot().seconds() == CADENCE
                && reread.snapshot().source() == GroupAutonomyPayloads.CadenceSource.GROUP, "Cadence CAS readback failed");
        var auto = GroupChatService.autonomy(owner, new GroupAutonomyPayloads.Request(UUID.randomUUID(), primary, null, null));
        var quiet = new AutonomyProfile(5, false, 0);
        var applied = GroupChatService.autonomy(owner, new GroupAutonomyPayloads.Request(
                UUID.randomUUID(), primary, auto.snapshot(), quiet));
        require(applied.snapshot() != null && applied.snapshot().profile().equals(quiet), "Quiet CAS failed");
        facts.put("quiet", applied);
        var high = GroupChatService.highBudget(owner, new GroupAutonomyPayloads.HighRequest(UUID.randomUUID(), primary, null, null));
        var enabled = GroupChatService.highBudget(owner, new GroupAutonomyPayloads.HighRequest(
                UUID.randomUUID(), primary, high.snapshot(), true));
        require(enabled.snapshot() != null && enabled.snapshot().effective(), "High budget toggle failed");
        facts.put("high", enabled);

        var scope = GroupChatService.idleParticipation(owner, primary, null);
        var ids = NAMES.stream().map(name -> maids.get(name).id()).toList();
        var saved = GroupChatService.idleParticipation(owner, primary, new Change(scope.version(), OrdinaryMode.SELECTED, ids));
        selected = GroupChatService.idleParticipation(owner, primary, null);
        require(selected.equals(saved) && selected.mode() == OrdinaryMode.SELECTED && selected.canEdit()
                && selected.version() > scope.version() && Set.copyOf(selected.selected()).equals(Set.copyOf(ids))
                && Set.copyOf(selected.eligible()).equals(Set.copyOf(ids)), "Both SELECTED maids must start eligible");
        facts.put("initialEligibility", selected);

        // The group autonomy API edits quiet time, but legacy opening admission still requires openingEnabled.
        var file = root(server).resolve("huhutalk_group_scheduling.json");
        var settings = read(file);
        var overrides = settings.has("groupOverrides") && settings.get("groupOverrides").isJsonObject()
                ? settings.getAsJsonObject("groupOverrides") : new JsonObject();
        int rounds = settings.has("playerRounds") ? settings.get("playerRounds").getAsInt() : 2;
        overrides.add(primary.toString(), JSON.toJsonTree(new Scheduling(true, rounds, 2)));
        overrides.add(secondary.toString(), JSON.toJsonTree(new Scheduling(false, rounds, 0)));
        settings.add("groupOverrides", overrides);
        Files.writeString(file, settings.toString());
        facts.put("openingOverrides", read(file).getAsJsonObject("groupOverrides"));
        var initialPrimary = roomSnapshot(server, primary);
        var initialSecondary = roomSnapshot(server, secondary);
        for (var initial : List.of(initialPrimary, initialSecondary)) {
            require(initial.posts().isEmpty() && initial.ledger().isEmpty() && initial.cycle() == null,
                    "Overlap groups must start with no history, cycle or charges");
        }
        require(!initialSecondary.sponsor().enabled(), "Secondary sponsor must remain off");
        facts.put("initialPrimary", initialPrimary);
        facts.put("initialSecondary", initialSecondary);
        sponsor = configured;
    }

    private Snapshot roomSnapshot(MinecraftServer server, UUID group) {
        var saved = snapshot(server, host, group);
        var ledger = saved.ledger().stream().sorted(Comparator.comparingLong(Entry::reservedAt)).toList();
        return new Snapshot(saved.posts(), saved.cycle(), ledger, saved.sponsor());
    }

    private void verifyPayment(Snapshot snapshot, int index, Message post, Actor actor, UUID payer,
                               Trigger trigger, PayerType type) {
        require(snapshot.ledger().size() > index, "Missing settled reply ledger entry");
        var entry = snapshot.ledger().get(index);
        require(entry.stage() == Stage.REPLY && entry.trigger() == trigger && entry.payerType() == type
                && payer.equals(entry.payer()) && actor.id().equals(entry.maid()) && post.sender().equals(actor)
                && entry.status() == Status.SUCCEEDED && entry.submittedAt() != null && entry.settledAt() != null
                && new Usage(3L, 2L, 5L, null, null, null, null).equals(entry.usage())
                && (type == PayerType.SPONSOR
                    ? entry.authorizationVersion() == sponsor.version() && entry.event().source() == Source.IDLE_EPOCH
                    : peer.equals(entry.requester())), "Reply ledger did not settle under the expected authority");
    }

    private static boolean state(Snapshot snapshot, String state) {
        return snapshot.cycle() != null && state.equals(snapshot.cycle().get("state").getAsString());
    }

    private static boolean sameWatermark(Snapshot current, Snapshot prior) {
        return current.cycle().get("id").equals(prior.cycle().get("id"))
                && current.cycle().get("committedThrough").equals(prior.cycle().get("committedThrough"))
                && current.cycle().get("triggerSequence").equals(prior.cycle().get("triggerSequence"))
                && current.cycle().get("successfulTurns").equals(prior.cycle().get("successfulTurns"));
    }

    private static void verifyCycle(Snapshot snapshot, int turns) {
        require("high-idle-text-cycle".equals(snapshot.cycle().get("profile").getAsString())
                && snapshot.cycle().get("successfulTurns").getAsInt() == turns
                && snapshot.cycle().get("committedThrough").getAsLong() == snapshot.posts().getLast().sequence(),
                "Durable cycle watermark does not match its reply history");
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<>(facts);
        result.put("primary", primary);
        result.put("secondary", secondary);
        result.put("maids", maids);
        result.put("sponsor", sponsor);
        result.put("http", List.copyOf(http));
        result.put("main", main);
        result.put("side", side);
        result.put("openingObservedNanos", openingObserved);
        result.put("mentionSentNanos", mentionSent);
        result.put("freshReadNanos", freshRead);
        result.put("mentionReceipt", mentionReceipt);
        result.put("ownerBroadcast", ownerPosts);
        result.put("peerBroadcast", peerPosts);
        result.put("secondaryBroadcast", secondaryBroadcast);
        return result;
    }
}
