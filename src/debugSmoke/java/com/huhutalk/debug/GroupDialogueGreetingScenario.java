package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Entry;
import com.huhutalk.network.GroupChatPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueGreetingScenario {
    static final String CHECK = "ordered-join-greeting-replay";
    private static final Gson JSON = new Gson();
    private static final List<String> NAMES = List.of("FixtureJoinElm", "FixtureJoinIris", "FixtureJoinCedar");
    private static final List<String> LINES = List.of("Hello, I brought a lantern.", "Hello, I can help with the lantern.",
            "Welcome, both of you. Let us put the lantern by the door.");
    private static final int DAILY_LIMIT = 8;

    record Observation(String account, String instruction, JsonObject prompt, int status, JsonObject answer,
                       JsonObject boundCycle, List<Entry> inFlightLedger) {}
    private record Snapshot(JsonObject document, List<Message> posts, List<Entry> ledger,
                            GroupPaymentService.SponsorStatus sponsor, boolean oldRoomUnchanged) {}

    final UUID group;
    private final UUID oldRoom;
    private final UUID host;
    private final UUID wave;
    private final UUID creation = UUID.randomUUID();
    private final UUID joinRequest = UUID.randomUUID();
    private final List<Observation> http = new CopyOnWriteArrayList<>();
    private GroupChatPayloads.Request join;
    private GroupChatPayloads.Response joined;
    private GroupChatPayloads.Response replayed;
    private List<Actor> maids;
    private Message beforeJoin;
    private String oldDocument;
    private List<Entry> oldLedger;
    private JsonObject enabledSettings;
    private JsonObject removedSettings;
    private Snapshot initial;
    private Snapshot settled;
    private Snapshot beforeStop;
    private volatile Snapshot afterReopen;
    private volatile RuntimeException reopenFailure;
    private Snapshot afterReplay;
    private long replayAt;
    private CompletableFuture<Snapshot> sample;

    GroupDialogueGreetingScenario(UUID host, UUID oldRoom) {
        this.host = host;
        this.oldRoom = oldRoom;
        group = id("huhutalk:group:" + host + ":" + creation);
        wave = id("huhutalk:greeting:" + group + ":" + host + ":" + joinRequest);
    }

    void start(MinecraftServer server) {
        try {
            var owner = server.getPlayerList().getPlayer(host);
            require(owner != null, "Greeting fixture owner disconnected");
            var entities = new ArrayList<EntityMaid>();
            for (String name : NAMES) {
                entities.add(NightGroupVideoAcceptanceDriver.spawnMaid(owner,
                        owner.blockPosition().east(4).south(entities.size()), name));
            }
            maids = entities.stream().map(maid ->
                    Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)))).toList();
            GroupChatService.handle(owner, new GroupChatPayloads.Request(creation, GroupChatPayloads.Action.CREATE,
                    null, 0, "Join greeting fixture", List.of(maids.getLast())));
            oldDocument = Files.readString(document(server, oldRoom));
            oldLedger = ledger(server, oldRoom);
            beforeJoin = GroupChatService.sendAsMaid(server, entities.getLast(), group, UUID.randomUUID(),
                    "Pre-join marker: the violet telescope is already packed.");
            GroupChatScheduler.payments(server).enableSponsor(owner, group, DAILY_LIMIT);
            initial = snapshot(server);
            require(initial.posts().equals(List.of(beforeJoin)) && initial.ledger().isEmpty()
                            && initial.sponsor().enabled() && initial.sponsor().own() && initial.sponsor().used() == 0,
                    "Greeting fixture did not start with exactly one committed maid message and a fresh sponsor");
            settings(server, true);
            join = new GroupChatPayloads.Request(joinRequest, GroupChatPayloads.Action.INVITE,
                    group, 0, "", maids.subList(0, 2));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void settings(MinecraftServer server, boolean enable) throws IOException {
        Path file = root(server).resolve("huhutalk_group_scheduling.json");
        var settings = read(file);
        var greetings = overrides(settings, "groupGreetingOverrides");
        var scheduling = overrides(settings, "groupOverrides");
        if (enable) {
            require(!greetings.has(group.toString()) && !scheduling.has(group.toString()),
                    "Greeting fixture group settings already exist");
            greetings.addProperty(group.toString(), true);
            scheduling.add(group.toString(), JSON.toJsonTree(new Scheduling(true, 0, 1)));
            enabledSettings = settings.deepCopy();
        } else {
            greetings.remove(group.toString());
            scheduling.remove(group.toString());
            removedSettings = settings.deepCopy();
        }
        Files.writeString(file, settings.toString());
    }

    private static JsonObject overrides(JsonObject settings, String key) {
        if (!settings.has(key) || settings.get(key).isJsonNull()) settings.add(key, new JsonObject());
        return settings.getAsJsonObject(key);
    }

    void submit() {
        PacketDistributor.sendToServer(join.payload());
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    Observation reply(MinecraftServer server, String account, String instruction, JsonObject prompt) {
        int index = http.size();
        boolean valid = index < NAMES.size() && "host".equals(account)
                && NAMES.get(index).equals(prompt.get("character").getAsString());
        var answer = new JsonObject();
        if (valid) {
            answer.addProperty("mode", "public");
            answer.addProperty("text", LINES.get(index));
        }
        var bound = server.submit(() -> snapshot(server)).join();
        var row = new Observation(account, instruction, prompt, valid ? 200 : 400, answer,
                bound.document().getAsJsonObject("cycle"), bound.ledger());
        http.add(row);
        return row;
    }

    void captureReopen(MinecraftServer server, GroupPayerSmokePayments fixture) {
        if (afterReopen != null || reopenFailure != null || http.isEmpty()) return;
        try {
            var current = snapshot(server);
            require(http.size() == 1, "Second greeting reached HTTP before the service reopen");
            if (current.posts().size() < 2) return;
            beforeStop = current;
            var cycle = current.document().getAsJsonObject("cycle");
            var firstRequest = step(maids.getFirst());
            var first = entry(current.ledger(), firstRequest);
            var post = current.posts().getLast();
            require(current.posts().size() == 2 && post.sender().equals(maids.getFirst())
                            && post.text().equals(LINES.getFirst()) && post.sequence() == beforeJoin.sequence() + 1
                            && storedPosts(current, firstRequest) == 1
                            && current.ledger().size() == 1 && first.status() == GroupPaymentService.Status.SUCCEEDED
                            && first.submittedAt() != null && first.settledAt() != null
                            && current.sponsor().confirmed() == 1 && current.sponsor().reserved() == 0
                            && wave.toString().equals(cycle.get("id").getAsString())
                            && "CONTINUING".equals(cycle.get("state").getAsString())
                            && cycle.get("successfulTurns").getAsInt() == 1
                            && cycle.get("committedThrough").getAsLong() == post.sequence()
                            && unbound(cycle, "pendingActor") && unbound(cycle, "paymentOperation"),
                    "Unsafe greeting reopen window: expected one committed and settled step and an unbound continuation");
            GroupChatScheduler.stop(server);
            GroupPayerSmokeAccess.install(server, fixture);
            var reopened = snapshot(server);
            require(reopened.equals(current), "Reopening changed the saved greeting or its ledger");
            afterReopen = reopened;
        } catch (IOException failure) {
            reopenFailure = new UncheckedIOException(failure);
        } catch (RuntimeException failure) {
            reopenFailure = failure;
        }
    }

    static boolean unbound(JsonObject cycle, String field) {
        return !cycle.has(field) || cycle.get(field).isJsonNull();
    }

    private UUID step(Actor maid) {
        return id(wave + ":greeting-step:" + maid.id());
    }

    private static long storedPosts(Snapshot snapshot, UUID request) {
        return snapshot.document().getAsJsonArray("entries").asList().stream()
                .filter(row -> request.toString().equals(row.getAsJsonObject().get("request").getAsString()))
                .count();
    }

    boolean tick(MinecraftServer server, NightGroupVideoMediaProbe media) {
        var lifecycleFailure = reopenFailure;
        if (lifecycleFailure != null) throw lifecycleFailure;
        var ack = media.takeResponse(joinRequest);
        if (ack != null) {
            verifyMembership(ack);
            if (joined == null) joined = ack;
            else replayed = ack;
        }
        var observed = List.copyOf(http);
        require(observed.size() <= 3 && observed.stream().allMatch(row -> row.status() == 200),
                "Unexpected greeting supplier request, order or account");
        var delivered = media.groupMessages().stream().filter(post -> post.sequence() > beforeJoin.sequence()
                && maids.contains(post.sender())).distinct().toList();
        require(delivered.size() <= 3, "Unexpected extra greeting broadcast");
        if (joined == null || observed.size() < 3 || delivered.size() < 3) return false;
        if (settled == null) {
            var current = sample(server);
            if (current == null) return false;
            verify(current, observed, delivered);
            settled = current;
            replayAt = System.nanoTime();
            submit();
            return false;
        }
        if (replayed == null || System.nanoTime() - replayAt < TimeUnit.SECONDS.toNanos(5)) return false;
        if (sample == null) {
            sample = server.submit(() -> {
                var current = snapshot(server);
                try {
                    settings(server, false);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                return current;
            });
        }
        if (!sample.isDone()) return false;
        afterReplay = sample.join();
        verify(afterReplay, observed, delivered);
        require(afterReplay.equals(settled), "Replayed add changed the stored greeting, history or charges");
        return true;
    }

    private Snapshot sample(MinecraftServer server) {
        if (sample == null) sample = server.submit(() -> snapshot(server));
        if (!sample.isDone()) return null;
        var result = sample.join();
        sample = null;
        return result;
    }

    private void verifyMembership(GroupChatPayloads.Response ack) {
        require(ack.status() == GroupChatPayloads.Status.OK && ack.groups().size() == 1
                        && ack.groups().getFirst().id().equals(group)
                        && ack.groups().getFirst().members().stream().map(member -> member.actor()).toList()
                        .equals(List.of(Actor.player(host), maids.getLast(), maids.getFirst(), maids.get(1))),
                "Real add-maids acknowledgment did not contain the expected group and ordered members");
    }

    private void verify(Snapshot current, List<Observation> observed, List<Message> delivered) {
        var reopened = afterReopen;
        require(reopened != null, "Greeting completed without the required service reopen");
        var original = reopened.ledger().getFirst();
        require(entry(current.ledger(), original.requestId()).equals(original)
                        && storedPosts(current, original.requestId()) == 1
                        && observed.get(1).inFlightLedger().contains(original),
                "First greeting or its charge changed after reopening");
        var successor = entry(current.ledger(), step(maids.get(1)));
        require(successor.payer().equals(original.payer())
                        && successor.authorizationVersion() == original.authorizationVersion()
                        && successor.llmVersion() == original.llmVersion()
                        && successor.ttsVersion() == original.ttsVersion()
                        && successor.provider().equals(original.provider()),
                "Second greeting changed the original payer binding");
        var posts = current.posts();
        var cycle = current.document().getAsJsonObject("cycle");
        var waves = current.document().getAsJsonArray("greetingWaves");
        require(posts.size() == 4 && posts.getFirst().equals(beforeJoin) && posts.subList(1, 4).equals(delivered)
                        && current.oldRoomUnchanged() && waves.size() == 1 && current.ledger().size() == 3
                        && current.ledger().stream().map(Entry::operationId).distinct().count() == 3
                        && current.sponsor().enabled() && current.sponsor().own()
                        && current.sponsor().dailyLimit() == DAILY_LIMIT && current.sponsor().used() == 3
                        && current.sponsor().confirmed() == 3 && current.sponsor().unknown() == 0
                        && current.sponsor().reserved() == 0
                        && "ENDED".equals(cycle.get("state").getAsString())
                        && cycle.get("successfulTurns").getAsInt() == 3
                        && cycle.get("committedThrough").getAsLong() == posts.getLast().sequence(),
                "Greeting fixture did not persist exactly three delivered replies and confirmed sponsor charges");
        var storedWave = waves.get(0).getAsJsonObject();
        require(joinRequest.toString().equals(storedWave.get("request").getAsString())
                        && storedWave.get("joinedAfter").getAsLong() == beforeJoin.sequence(),
                "Persisted greeting wave did not come from the client add request");
        for (int i = 0; i < maids.size(); i++) {
            var maid = maids.get(i);
            var step = step(maid);
            var row = observed.get(i);
            var post = posts.get(i + 1);
            var history = row.prompt().getAsJsonArray("messages").asList().stream()
                    .map(message -> JSON.fromJson(message, Message.class)).toList();
            require(row.prompt().has("role")
                            && JSON.toJsonTree(NAMES.subList(0, 2)).equals(row.prompt().get("newMembers"))
                            && row.instruction().startsWith(i < 2 ? "You have just joined" : "Briefly welcome")
                            && history.equals(posts.subList(i < 2 ? 1 : 0, i + 1))
                            && post.sender().equals(maid) && post.type() == MessageType.TEXT
                            && post.sequence() == beforeJoin.sequence() + i + 1 && post.text().equals(LINES.get(i)),
                    "Greeting prompt violated identity, join order or the authorized history window");
            var finalEntry = entry(current.ledger(), step);
            var inFlight = entry(row.inFlightLedger(), step);
            var bound = row.boundCycle();
            require("join-greeting".equals(bound.get("profile").getAsString())
                            && wave.toString().equals(bound.get("id").getAsString())
                            && step.toString().equals(bound.get("replyRequest").getAsString())
                            && finalEntry.operationId().toString().equals(bound.get("paymentOperation").getAsString())
                            && JSON.toJsonTree(maid).equals(bound.get("pendingActor"))
                            && inFlight.operationId().equals(finalEntry.operationId())
                            && inFlight.status() == GroupPaymentService.Status.UNKNOWN && inFlight.submittedAt() != null
                            && inFlight.settledAt() == null
                            && finalEntry.status() == GroupPaymentService.Status.SUCCEEDED
                            && finalEntry.group().equals(group) && finalEntry.call() == null
                            && finalEntry.stage() == GroupPaymentService.Stage.REPLY
                            && finalEntry.trigger() == Trigger.IDLE && finalEntry.event().source() == Source.IDLE_EPOCH
                            && finalEntry.event().sequence() == beforeJoin.sequence() + 1
                            && host.equals(finalEntry.requester()) && maid.id().equals(finalEntry.maid())
                            && finalEntry.payerType() == GroupPaymentService.PayerType.SPONSOR
                            && host.equals(finalEntry.payer()) && finalEntry.authorizationVersion() == current.sponsor().version()
                            && finalEntry.units() == 1 && finalEntry.submittedAt().equals(inFlight.submittedAt())
                            && finalEntry.settledAt() != null
                            && new GroupPaymentService.Usage(3L, 2L, 5L, null, null, null, null).equals(finalEntry.usage()),
                    "Greeting step did not bind and settle on the common event with the fixed sponsor");
        }
    }

    private static Entry entry(List<Entry> ledger, UUID request) {
        return ledger.stream().filter(row -> request.equals(row.requestId())).findFirst().orElseThrow();
    }

    private Snapshot snapshot(MinecraftServer server) {
        try {
            var document = read(document(server, group));
            var posts = document.getAsJsonArray("entries").asList().stream()
                    .map(row -> JSON.fromJson(row.getAsJsonObject().get("message"), Message.class)).toList();
            return new Snapshot(document, posts, ledger(server, group),
                    GroupChatScheduler.payments(server).sponsorStatus(server.getPlayerList().getPlayer(host), group, true),
                    oldDocument.equals(Files.readString(document(server, oldRoom))) && oldLedger.equals(ledger(server, oldRoom)));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static List<Entry> ledger(MinecraftServer server, UUID group) throws IOException {
        return GroupChatScheduler.payments(server).ledger().stream().filter(row -> group.equals(row.group())).toList();
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("host", host);
        result.put("oldRoom", oldRoom);
        result.put("wave", wave);
        result.put("addRequest", join);
        result.put("added", joined);
        result.put("replayed", replayed);
        result.put("initial", initial);
        result.put("beforeServiceStop", beforeStop);
        result.put("afterServiceReopen", afterReopen);
        if (afterReopen != null) {
            result.put("lifecycle", "Scheduler and payment service reopened in the same Minecraft process");
        }
        result.put("httpRequestCount", http.size());
        result.put("http", List.copyOf(http));
        result.put("settled", settled);
        result.put("afterReplay", afterReplay);
        result.put("enabledSettings", enabledSettings);
        result.put("settingsAfterCleanup", removedSettings);
        return result;
    }

    static UUID id(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    private static Path root(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT);
    }

    static Path document(MinecraftServer server, UUID group) {
        return root(server).resolve("huhutalk_group_chat").resolve(group + ".json");
    }

    static JsonObject read(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
