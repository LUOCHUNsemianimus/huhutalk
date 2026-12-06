package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.GroupVideoPayloads.Action;
import com.huhutalk.network.GroupVideoPayloads.FloorAction;
import com.huhutalk.network.GroupVideoPayloads.FloorInput;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

final class GroupVideoReplyAccountingScenario {
    private enum Case {
        UNSENT("s02-video-reply-known-unsent"),
        LAST_SLOT("s02-video-reply-world-last-slot"),
        LATE("s02-video-reply-late-original-id"),
        JUDGMENT_LAST_SLOT("s02-video-judgment-world-last-slot");

        final String key;
        Case(String key) { this.key = key; }
    }

    private record Sample(List<Entry> entries, SocialPolicyStore.Request world, SocialPolicyStore.Request judgmentWorld, int used, int limit,
                          long privateReplyCount) {}
    private record Wire(String character, String inputSha256, int status, int tokens) {}
    private record JudgmentWire(String method, String inputSha256, int status, int tokens) {}
    private static final String SPOKEN = "The fixture reply.";
    private static final String MARKER = "Fixture sponsored question?";
    // Mirrors GroupChatScheduler.MAID_COOLDOWN, which is package-private.
    private static final long MAID_COOLDOWN_MILLIS = 20_000L;
    private static final Gson JSON = new Gson().newBuilder().setPrettyPrinting().create();
    private final MinecraftServer server;
    private final Map<String, Object> checks = new LinkedHashMap<>();
    private final AtomicInteger judgments = new AtomicInteger();
    private final AtomicInteger replies = new AtomicInteger();
    private final CompletableFuture<Void> release = new CompletableFuture<>();
    private volatile Case current = Case.UNSENT;
    private volatile Wire wire;
    private volatile JudgmentWire judgmentWire;
    private volatile String httpFailure;
    private volatile GroupPayerSmokePayments fixture;
    private SocialPolicyStore policy;
    private CompletableFuture<Integer> baseline;
    private CompletableFuture<Sample> sample;
    private Sample unknown;
    private UUID call;
    private UUID owner;
    private UUID sender;
    private List<UUID> maids;
    private int hostSpeechOffset;
    private int peerSpeechOffset;
    private int receiptOffset;
    private long inputSequence;
    private volatile long judgmentQuote;
    private volatile String candidate;
    private Sample hungUp;
    private long quietUntil;
    private long nextCallAtMillis;

    static boolean enabled() {
        return "group-dialogue-payer".equals(System.getProperty("huhutalk.acceptanceProfile"))
                && Boolean.getBoolean("huhutalk.acceptanceVideoReplyAccountingOnly");
    }

    GroupVideoReplyAccountingScenario(MinecraftServer server, Path world) throws IOException {
        this.server = server;
        Path game = world.getParent().getParent().toRealPath();
        Path output = Path.of(System.getProperty("huhutalk.acceptanceOutput")).toRealPath();
        require(world.toRealPath().equals(game.resolve("saves/voice-bubble-smoke"))
                && output.equals(game.resolveSibling("results")), "Unexpected isolated world or results");
        try (var files = Files.list(output)) {
            require(files.noneMatch(file -> file.getFileName().toString().equals("acceptance.json")
                    || file.getFileName().toString().startsWith("s02-video-reply-")
                    || file.getFileName().toString().equals(Case.JUDGMENT_LAST_SLOT.key + ".json")), "Stale acceptance evidence");
        }
    }

    void install(GroupPayerSmokePayments installed, ServerPlayer main, ServerPlayer peer) throws IOException {
        require(server.isSameThread() && main.server == server && peer.server == server
                && server.getPlayerList().getPlayer(main.getUUID()) == main
                && server.getPlayerList().getPlayer(peer.getUUID()) == peer, "Unexpected fixture players");
        policy = SpaceService.socialPolicy(server);
        require(policy.usedToday(System.currentTimeMillis()) == 0
                && GroupChatScheduler.payments(server).ledger().isEmpty(), "Fixture has existing accounting");
        fixture = installed;
    }

    boolean arm(UUID session, UUID host, UUID peer, UUID first, UUID second,
                NightGroupVideoMediaProbe hostMedia, NightGroupVideoMediaProbe peerMedia) {
        if (baseline == null) {
            call = session;
            owner = host;
            sender = peer;
            maids = List.of(first, second);
            hostSpeechOffset = hostMedia.speechEvents().size();
            peerSpeechOffset = peerMedia.speechEvents().size();
            baseline = server.submit(() -> {
                int used = policy.usedToday(System.currentTimeMillis());
                try {
                    policy.setWorld(policy.world().withBudget(used + (current == Case.JUDGMENT_LAST_SLOT ? 1 : 2), false, false));
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                return used;
            });
        }
        if (!baseline.isDone()) return false;
        baseline.join();
        return true;
    }

    GroupDialoguePayerAcceptanceDriver.Receipt llm(HttpExchange exchange, String account,
                                                  JsonObject prompt, String marker) throws IOException {
        try {
            require("POST".equals(exchange.getRequestMethod())
                    && exchange.getLocalAddress().getAddress().getHostAddress().equals("127.0.0.1")
                    && exchange.getRemoteAddress().getAddress().getHostAddress().equals("127.0.0.1")
                    && "host".equals(account) && fixture != null, "Unexpected accounting HTTP request");
            if (prompt.has("characters")) {
                judgmentQuote = quote(prompt, marker);
                candidate = prompt.getAsJsonArray("characters").get(0).getAsString();
                require(judgments.incrementAndGet() == 1, "Duplicate judgment");
                judgmentWire = new JudgmentWire(exchange.getRequestMethod(), NightGroupVideoMediaProbe.hash(
                        prompt.toString().getBytes(StandardCharsets.UTF_8)), 200, 5);
                if (current == Case.UNSENT) {
                    server.submit(() -> setBlocked(true)).get(10, TimeUnit.SECONDS);
                }
                return new GroupDialoguePayerAcceptanceDriver.Receipt("judgment", account, marker, "", 200);
            }
            require(replies.incrementAndGet() == 1 && current != Case.UNSENT && current != Case.JUDGMENT_LAST_SLOT
                    && marker.equals(prompt.get("request").getAsString())
                    && marker.equals(prompt.get("quotedLine").getAsString())
                    && candidate.equals(prompt.get("character").getAsString()), "Unexpected REPLY HTTP");
            String character = prompt.get("character").getAsString();
            wire = new Wire(character, NightGroupVideoMediaProbe.hash(
                    prompt.toString().getBytes(StandardCharsets.UTF_8)), 200, 5);
            if (current == Case.LATE) release.get(20, TimeUnit.SECONDS);
            return new GroupDialoguePayerAcceptanceDriver.Receipt("reply", account, marker, character, 200);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            httpFailure = "Accounting HTTP interrupted";
            exchange.close();
            throw new IOException(httpFailure, failure);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | RuntimeException failure) {
            httpFailure = "Accounting HTTP fixture rejected or timed out";
            exchange.close();
            throw new IOException(httpFailure, failure);
        }
    }

    String answer(JsonObject prompt, String marker, String spoken) {
        return prompt.has("characters") ? JSON.toJson(Map.of("kind", "followup",
                "candidate", 0, "quote", quote(prompt, marker))) : spoken;
    }

    private static long quote(JsonObject prompt, String marker) {
        return prompt.getAsJsonObject("lines").entrySet().stream()
                .filter(row -> marker.equals(row.getValue().getAsString()))
                .mapToLong(row -> Long.parseLong(row.getKey())).findFirst().orElseThrow();
    }

    boolean tick(UUID group, NightGroupVideoMediaProbe host, NightGroupVideoMediaProbe peer,
                 List<GroupDialoguePayerAcceptanceDriver.Receipt> receipts, String audioHash) throws IOException {
        require(httpFailure == null, httpFailure);
        var lines = GroupVideoClient.visibleLines(group);
        inputSequence = lines.stream().filter(line -> MARKER.equals(line.text()))
                .mapToLong(line -> line.sequence()).findFirst().orElse(inputSequence);
        long output = lines.stream().filter(line -> SPOKEN.equals(line.text())).count();
        var speech = host.speechEvents().stream().skip(hostSpeechOffset).toList();
        var peerSpeech = peer.speechEvents().stream().skip(peerSpeechOffset).toList();
        if (sample == null) sample = server.submit(this::read);
        if (!sample.isDone()) return false;
        Sample observed = sample.join();
        sample = null;
        var entries = observed.entries();
        require(entries.stream().map(Entry::requestId).distinct().count() <= 1, "Duplicate video operation origin");
        Entry reply = entry(entries, Stage.REPLY);
        if (current == Case.JUDGMENT_LAST_SLOT) {
            require(output == 0 && speech.isEmpty() && peerSpeech.isEmpty(), "Unexpected judgment-only playback");
            return judgmentLastSlot(group, observed, receipts);
        }
        if (reply == null || observed.world() == null) return false;
        var world = observed.world();
        int before = baseline.join();
        if (current == Case.LATE && unknown == null) {
            if (wire == null || inputSequence == 0) return false;
            require(reply.status() == Status.UNKNOWN && reply.submittedAt() != null && reply.usage() == null
                    && world.dispatch().state() == DispatchState.UNKNOWN && world.usage() == null
                    && observed.used() == before + 2 && output == 0 && speech.isEmpty(), "REPLY did not enter UNKNOWN");
            unknown = observed;
            GroupVideoClient.action(group, Action.HANGUP);
            return false;
        }
        if (current == Case.LATE && !release.isDone()) {
            if (GroupVideoClient.callId() != null || world.status() == SocialPolicyStore.Status.RESERVED) return false;
            require(world.dispatch().state() == DispatchState.UNKNOWN && observed.used() == before + 2,
                    "Hangup did not preserve original hold");
            hungUp = observed;
            release.complete(null);
            return false;
        }
        if (world.status() == SocialPolicyStore.Status.RESERVED) return false;
        var judgment = entry(entries, Stage.JUDGMENT);
        require(judgment != null && judgment.status() == Status.SUCCEEDED && judgment.submittedAt() != null
                && judgment.usage() != null && Objects.equals(judgment.usage().totalTokens(), 5L)
                && judgment.units() == 1 && judgments.get() == 1
                && world.id().equals(reply.operationId()) && maids.contains(reply.maid())
                && entries.stream().allMatch(row -> call.equals(row.call()) && sender.equals(row.requester())
                    && owner.equals(row.payer()) && row.payerType() == PayerType.SPONSOR
                    && row.event().source() == Source.VIDEO_TRANSCRIPT
                    && row.event().sequence() == judgmentQuote)
                && world.stage() == SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY
                && world.scope().maidId().equals(reply.maid().toString())
                && world.reference().equals(group + "/" + reply.requestId()), "Accounting identity mismatch");
        require(observed.privateReplyCount() == 0, "Unexpected private reply");
        boolean played = current == Case.LAST_SLOT;
        var ack = host.floorEvents().stream().filter(row -> row.payload() instanceof FloorInput input
                && input.action() == FloorAction.PLAYED && call.equals(input.call())
                && speech.stream().anyMatch(clip -> audioHash.equals(clip.audioHash())
                    && clip.maid().equals(reply.maid()) && input.join().equals(clip.join())
                    && input.generation() == clip.generation() && input.value() == clip.turn())).toList();
        if (current == Case.UNSENT) {
            require(reply.status() == Status.RELEASED && reply.submittedAt() == null && reply.units() == 0
                    && world.dispatch().state() == DispatchState.RELEASED && "not_dispatched".equals(world.result())
                    && observed.used() == before + 1 && replies.get() == 0, "Unsent REPLY did not release both holders");
        } else {
            if (reply.usage() == null || world.usage() == null) return false;
            require(wire != null && replies.get() == 1 && reply.submittedAt() != null && reply.units() == 1
                    && Objects.equals(reply.usage().totalTokens(), 5L) && world.usage().totalTokens() == 5
                    && world.dispatch().state() == DispatchState.RESPONDED
                    && Objects.equals(world.dispatch().httpStatus(), 200)
                    && observed.used() == before + 2 && observed.used() == observed.limit(),
                    "Sent REPLY did not settle original last slot");
        }
        if (current == Case.LATE) {
            require(unknown.world().id().equals(world.id()) && hungUp.world().id().equals(world.id())
                    && world.status() == SocialPolicyStore.Status.FAILED
                    && Objects.equals(entry(unknown.entries(), Stage.REPLY).submittedAt(), reply.submittedAt()),
                    "Late response changed the original submission");
        }
        if (played) {
            var tts = entry(entries, Stage.SYNTHESIS);
            if (ack.isEmpty() || output == 0 || tts == null || tts.status() != Status.SUCCEEDED) return false;
            require(output == 1 && tts.submittedAt() != null && tts.units() > 0
                    && world.status() == SocialPolicyStore.Status.SUCCEEDED && reply.status() == Status.SUCCEEDED,
                    "Successful playback accounting mismatch");
        } else {
            require(output == 0 && speech.isEmpty() && peerSpeech.isEmpty()
                    && entry(entries, Stage.SYNTHESIS) == null, "Unexpected playback or synthesis");
        }
        if (quietUntil == 0) quietUntil = System.nanoTime() + 500_000_000L;
        if (System.nanoTime() < quietUntil || inputSequence == 0) return false;
        require(inputSequence == judgmentQuote, "Judgment quote differs from the public transcript");
        var http = List.copyOf(receipts.subList(receiptOffset, receipts.size()));
        if (http.size() < (played ? 4 : current == Case.LATE ? 2 : 1)) return false;
        require(http.size() == (played ? 4 : current == Case.LATE ? 2 : 1)
                && http.stream().allMatch(row -> row.status() == 200), "Unexpected supplier receipts");
        if (current == Case.UNSENT) server.submit(() -> setBlocked(false)).join();
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("group", group);
        evidence.put("call", call);
        evidence.put("usedBefore", before);
        evidence.put("finalAccounting", observed);
        evidence.put("beforeHangup", unknown);
        evidence.put("afterHangupBeforeResponse", hungUp);
        evidence.put("http", http);
        evidence.put("wire", wire);
        evidence.put("replyHits", replies.get());
        evidence.put("publicInputSequence", inputSequence);
        evidence.put("judgmentQuote", judgmentQuote);
        evidence.put("selectedCharacter", candidate);
        evidence.put("publicOutputCount", output);
        evidence.put("hostSpeech", speech);
        evidence.put("peerSpeech", peerSpeech);
        evidence.put("playAcknowledgments", ack);
        writeEvidence(evidence, http, world);
        return true;
    }

    private boolean judgmentLastSlot(UUID group, Sample observed,
                                     List<GroupDialoguePayerAcceptanceDriver.Receipt> receipts) throws IOException {
        var entries = observed.entries();
        var judgment = entry(entries, Stage.JUDGMENT);
        var world = observed.judgmentWorld();
        require(entries.stream().allMatch(row -> row.stage() == Stage.JUDGMENT) && replies.get() == 0
                && observed.privateReplyCount() == 0, "Unexpected judgment-only payment or private reply");
        if (judgment == null || world == null || judgment.status() != Status.SUCCEEDED
                || world.status() == SocialPolicyStore.Status.RESERVED || inputSequence == 0) return false;
        int before = baseline.join();
        require(judgment.submittedAt() != null && judgment.units() == 1 && judgment.maid() == null
                && judgment.usage() != null && Objects.equals(judgment.usage().totalTokens(), 5L)
                && world.id().equals(judgment.operationId())
                && world.reference().equals(group + "/" + judgment.requestId())
                && group.equals(judgment.group()) && call.equals(judgment.call())
                && sender.equals(judgment.requester()) && owner.equals(judgment.payer())
                && judgment.payerType() == PayerType.SPONSOR
                && judgment.event().source() == Source.VIDEO_TRANSCRIPT
                && judgment.event().sequence() == inputSequence && inputSequence == judgmentQuote,
                "Judgment payment or public input identity mismatch");
        require(world.stage() == SocialPolicyStore.Stage.GROUP_JUDGMENT && world.scope() == null
                && new SocialPolicyStore.GroupScope(group, call).equals(world.groupScope())
                && world.status() == SocialPolicyStore.Status.SUCCEEDED
                && world.dispatch().state() == DispatchState.RESPONDED
                && Objects.equals(world.dispatch().httpStatus(), 200)
                && world.usage() != null && world.usage().totalTokens() == 5
                && observed.used() == before + 1 && observed.used() == observed.limit(),
                "Judgment did not settle the world last slot");
        if (quietUntil == 0) quietUntil = System.nanoTime() + 500_000_000L;
        if (System.nanoTime() < quietUntil) return false;
        var http = List.copyOf(receipts.subList(receiptOffset, receipts.size()));
        if (http.isEmpty()) return false;
        require(http.size() == 1 && judgments.get() == 1 && judgmentWire != null
                && http.getFirst().equals(new GroupDialoguePayerAcceptanceDriver.Receipt(
                        "judgment", "host", MARKER, "", 200)), "Unexpected judgment-only HTTP receipts");
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("group", group);
        evidence.put("call", call);
        evidence.put("usedBefore", before);
        evidence.put("finalAccounting", observed);
        evidence.put("http", http);
        evidence.put("judgmentWire", judgmentWire);
        evidence.put("judgmentHits", judgments.get());
        evidence.put("replyHits", replies.get());
        evidence.put("publicInputSequence", inputSequence);
        evidence.put("judgmentQuote", judgmentQuote);
        evidence.put("selectedCharacter", candidate);
        evidence.put("publicOutputCount", 0);
        evidence.put("hostSpeech", List.of());
        evidence.put("peerSpeech", List.of());
        writeEvidence(evidence, http, world);
        return true;
    }

    private void writeEvidence(Map<String, Object> evidence, List<GroupDialoguePayerAcceptanceDriver.Receipt> http,
                               SocialPolicyStore.Request world) throws IOException {
        String file = current.key + ".json";
        Files.writeString(Path.of(System.getProperty("huhutalk.acceptanceOutput")).resolve(file), JSON.toJson(evidence));
        checks.put(current.key, Map.of("status", "passed", "evidence", List.of(file)));
        nextCallAtMillis = world.startedAt() + MAID_COOLDOWN_MILLIS;
        receiptOffset += http.size();
    }

    private Sample read() {
        try {
            var entries = GroupChatScheduler.payments(server).ledger().stream()
                    .filter(row -> call.equals(row.call())).toList();
            Entry reply = entry(entries, Stage.REPLY);
            Entry judgment = entry(entries, Stage.JUDGMENT);
            return new Sample(entries, reply == null ? null : policy.receipt(reply.operationId()).orElse(null),
                    judgment == null ? null : policy.receipt(judgment.operationId()).orElse(null),
                    policy.usedToday(System.currentTimeMillis()), policy.world().dailyLimit(),
                    privateReplyCount());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private long privateReplyCount() {
        return maids.stream().flatMap(maid -> List.of(owner, sender).stream()
                .flatMap(player -> ArchiveService.snapshot(server, player, maid.toString()).stream()))
                .flatMap(snapshot -> snapshot.records().stream())
                .filter(record -> SPOKEN.equals(record.text())).count();
    }

    private static Entry entry(List<Entry> entries, Stage stage) {
        var rows = entries.stream().filter(row -> row.stage() == stage).toList();
        require(rows.size() <= 1, "Duplicate " + stage);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void setBlocked(boolean block) {
        try {
            fixture.isolateReplyEndpoint(block);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    boolean readyToAdvance() {
        return current == Case.JUDGMENT_LAST_SLOT || System.currentTimeMillis() >= nextCallAtMillis;
    }

    boolean advance() {
        if (current == Case.JUDGMENT_LAST_SLOT) return true;
        current = Case.values()[current.ordinal() + 1];
        baseline = null;
        sample = null;
        unknown = null;
        hungUp = null;
        wire = null;
        judgmentWire = null;
        inputSequence = 0;
        judgmentQuote = 0;
        candidate = null;
        quietUntil = 0;
        judgments.set(0);
        replies.set(0);
        return false;
    }

    void cleanup() {
        if (fixture != null) server.submit(() -> setBlocked(false)).join();
        release.completeExceptionally(new IOException("Fixture stopped"));
    }

    void write(Path output, Throwable failure) throws IOException {
        for (Case item : Case.values()) {
            checks.putIfAbsent(item.key, Map.of("status", "failed", "evidence", List.of()));
        }
        Files.writeString(output.resolve("acceptance.json"), JSON.toJson(Map.of(
                "schema", 1, "profile", "group-dialogue-payer", "completed", failure == null,
                "checks", checks, "failure", failure == null ? "" : failure.toString())));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
