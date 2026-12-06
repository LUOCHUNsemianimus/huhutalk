package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.DefaultLLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.vision.VisionProviders;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.social.MaidAgreementStore;
import com.huhutalk.core.social.MaidAgreementStore.Milestone;
import com.huhutalk.core.social.MaidLifeFacts;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidStorageTasks;
import com.huhutalk.core.social.SocialPersona;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidAgreements;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static com.huhutalk.debug.SocialAccountingLocalAcceptanceDriver.*;

final class SocialAccountingLocalScenario {
    private static final Gson JSON = new Gson();
    private static final String ITEM = "minecraft:wheat";
    private static final String INVALID_HEADER = "Synthetic Invalid Header";
    private static final SocialPersona PERSONA = new SocialPersona(.1, .2, .3, .4, .5, .6, .7);

    enum Scene {
        PERSONA("persona-http", Stage.PERSONA, 17),
        LIFE("life-facts-http", Stage.LIFE_FACTS, 23),
        STORAGE("storage-notice-http", Stage.STORAGE_NOTICE, 31),
        AGREEMENT("agreement-progress-http", Stage.AGREEMENT_PROGRESS, 43),
        LATE("social-late-original-id", Stage.AGREEMENT_PROGRESS, 59),
        PREFLIGHT("social-preflight-zero", Stage.STORAGE_NOTICE, 0);

        final String key;
        final Stage stage;
        final int tokens;

        Scene(String key, Stage stage, int tokens) {
            this.key = "s02-" + key;
            this.stage = stage;
            this.tokens = tokens;
        }

        String message() { return "Synthetic result " + key; }
        String response() {
            if (this == PERSONA) return JSON.toJson(SocialAccountingLocalScenario.PERSONA);
            String outlet = stage == Stage.AGREEMENT_PROGRESS ? "PRIVATE" : "private";
            return JSON.toJson(Map.of("outlet", outlet, "body", message()));
        }
    }

    record Wire(int ordinal, String model, String inputSha256, boolean factsMatched) {}

    final MinecraftServer server;
    final ServerPlayer owner;
    private final Path output;
    private final Path world;
    private final Map<String, Object> checks = new LinkedHashMap<>();
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private final AtomicInteger hits = new AtomicInteger();
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile Wire wire;
    private volatile String tracedInput;
    private volatile String httpError;
    private volatile boolean responseWritten;
    volatile ClientSample clientSample;
    volatile EntityMaid maid;
    volatile Scope scope;
    volatile Scene scene;

    private final NarrationAccountingLocalScenario narration;
    final NarrationLateOfflineLocalScenario lateOffline;
    private SocialPolicyStore policy;
    private HttpServer http;
    private URI uri;
    private LLMOpenAISite site;
    private long clock;
    private int index;
    private int hitsBefore;
    private int usedBefore;
    private long clientBefore;
    private long archiveBefore;
    private long deadline;
    private long settledTick = -1;
    private Set<UUID> previousIds;
    private volatile String reference;
    private UUID expectedAgreementRequestId;
    private volatile MaidStorageTasks.Target storageTarget;
    private UUID originalAgreement;
    private MaidAgreementStore journal;
    private Request beforeLate;
    private UUID observedId;

    SocialAccountingLocalScenario(MinecraftServer server, ServerPlayer owner, Path output) {
        this.server = server;
        this.owner = owner;
        this.output = output;
        this.lateOffline = narrationLateOfflineOnly() ? new NarrationLateOfflineLocalScenario(this, output) : null;
        this.narration = narrationOnly() ? new NarrationAccountingLocalScenario(this, output) : null;
        this.world = SocialLifeFactsAcceptanceDriver.world(server);
    }

    void start() throws IOException, ReflectiveOperationException {
        if (narration != null || lateOffline != null) verifyStartupSites();
        require(!AvailableSites.LLM_SITES.containsKey(SITE), "fixture_site_collision");
        policy = SpaceService.socialPolicy(server);
        clock = Math.floorDiv(System.currentTimeMillis(), TimeUnit.DAYS.toMillis(1))
                * TimeUnit.DAYS.toMillis(1) + TimeUnit.HOURS.toMillis(12);
        require(used() == 0 && requests().isEmpty(), "existing_social_ledger");
        policy.setWorld(new WorldPolicy(Activity.ACTIVE, 0, false, true, Interaction.OFF));
        require(owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                || owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone");
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        uri = URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/chat/completions");
        if (lateOffline != null) http.createContext("/", lateOffline::handle);
        else if (narration != null) http.createContext("/", narration::handle);
        else http.createContext(uri.getPath(), this::handle);
        http.start();

        var center = SocialCareerAcceptanceDriver.preparePlatform(owner);
        maid = SocialCareerAcceptanceDriver.prepareWineFox(owner, center);
        maid.setNoAi(true);
        maid.setTask(TaskManager.findTask(ResourceLocation.fromNamespaceAndPath("touhou_little_maid", "farm"))
                .orElseThrow());
        var manager = maid.getAiChatManager();
        manager.llmSite = SITE;
        manager.llmModel = MODEL;
        // This disposable game config needs no template sites. Do not inspect credentials.
        AvailableSites.LLM_SITES.clear();
        installSite(Map.of());
        require(owner.serverLevel().addFreshEntity(maid), "maid_join");
        scope = new Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(maid));
        verifySite(site, maid, uri);
        if (lateOffline != null) {
            AIConfig.LLM_ENABLED.set(true);
            lateOffline.start(uri);
            return;
        }
        if (narration != null) {
            narration.start(uri);
            AIConfig.LLM_ENABLED.set(true);
            return;
        }
        SocialCareerAcceptanceDriver.installLifeProbes(server, () -> clock, (instruction, input) -> {
            verifySite(site, maid, uri);
            require(tracedInput == null, "duplicate_production_dispatch");
            tracedInput = sha256(input);
        });
        AIConfig.LLM_ENABLED.set(true);
        poll();
        begin();
    }

    static void verifyStartupSites() {
        var defaults = List.of(DefaultLLMSite.DEEPSEEK, DefaultLLMSite.PLAYER2, DefaultLLMSite.ALIYUN,
                DefaultLLMSite.SILICONFLOW, DefaultLLMSite.DOUBAO, DefaultLLMSite.ZHIPU, DefaultLLMSite.MINIMAX,
                DefaultLLMSite.KIMI, DefaultLLMSite.GEMINI, DefaultLLMSite.GROK, DefaultLLMSite.OPEN_ROUTER,
                new LLMOpenAISite.Serializer().defaultSite());
        var visionDefaults = VisionProviders.injectable();
        for (var entry : AvailableSites.LLM_SITES.entrySet()) {
            require(entry.getValue() instanceof LLMOpenAISite existing
                    && entry.getKey().equals(existing.id())
                    && (defaults.stream().anyMatch(candidate -> candidate instanceof LLMOpenAISite template
                            && entry.getKey().equals(template.id()) && existing.secretKey().isBlank()
                            && template.url().equals(existing.url()) && template.enabled() == existing.enabled()
                            && template.headers().equals(existing.headers()))
                        || (existing.enabled() && existing.secretKey().isEmpty() && existing.headers().isEmpty()
                            && visionDefaults.stream().anyMatch(provider -> provider.siteId().equals(entry.getKey())
                                    && provider.injectUrl().equals(existing.url())))), "unexpected_startup_site");
        }
    }

    private void installSite(Map<String, String> headers) {
        site = new LLMOpenAISite(SITE, ResourceLocation.fromNamespaceAndPath("huhutalk",
                "textures/huhutalk_symbol_legacy.png"), uri.toString(), true, "fixture", headers,
                List.of(new LLMOpenAISite.ModelEntry(MODEL)));
        AvailableSites.LLM_SITES.put(SITE, site);
    }

    private void begin() throws IOException, ReflectiveOperationException {
        Scene next = Scene.values()[index];
        evidence.clear();
        evidence.put("world", world.getFileName().toString());
        evidence.put("scope", scope);
        evidence.put("entity", maid.getUUID());
        evidence.put("stage", next.stage);
        evidence.put("endpoint", uri.toString());
        evidence.put("model", MODEL);
        previousIds = requests().stream().map(Request::id).collect(Collectors.toUnmodifiableSet());
        hitsBefore = hits.get();
        usedBefore = used();
        clientBefore = clientSample == null ? 0 : clientSample.all();
        evidence.put("usedBefore", usedBefore);
        evidence.put("clientBefore", clientBefore);
        archiveBefore = archive().size();
        evidence.put("archiveBefore", archiveBefore);
        reference = null;
        expectedAgreementRequestId = null;
        observedId = null;
        wire = null;
        tracedInput = null;
        responseWritten = false;
        settledTick = -1;
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(16);
        scene = next;
        verifySite(site, maid, uri);

        switch (next) {
            case PERSONA -> {
                reference = SocialPersona.fingerprint(SocialCareerAcceptanceDriver.SETTING);
                recordWork("life", 12);
                poll(); // Capture the real pending batch while the cap is zero.
            }
            case LIFE -> {
                reference = SpaceService.pendingLifeFacts(owner, maid, scope.maidId()).orElseThrow().id().toString();
            }
            case STORAGE, PREFLIGHT -> {
                if (next == Scene.PREFLIGHT) {
                    clock += TimeUnit.MINUTES.toMillis(16);
                    installSite(Map.of(INVALID_HEADER, "synthetic"));
                    verifySite(site, maid, uri);
                    evidence.put("stimulus", "synthetic invalid header name in loopback request construction");
                }
                var position = maid.blockPosition().east(next == Scene.STORAGE ? 1 : 2);
                storageTarget = new MaidStorageTasks.Target(owner.serverLevel().dimension().location().toString(),
                        position.getX(), position.getY(), position.getZ());
                var transfer = new MaidStorageTasks.Transfer(0, 12);
                SpaceService.recordStorageTransfer(server, maid, scope.owner(), scope.maidId(), storageTarget,
                        Map.of(ITEM, transfer));
                var todo = storageTodo();
                reference = todo.id().toString();
                evidence.put("storage", Map.of("todo", todo, "transfer", transfer));
            }
            case AGREEMENT, LATE -> {
                var agreement = seedAgreement(next);
                originalAgreement = agreement.id();
                UUID milestoneKey = UUID.nameUUIDFromBytes(
                        (agreement.id() + "/" + Milestone.COMPLETE).getBytes(StandardCharsets.UTF_8));
                reference = agreement.id() + "/" + milestoneKey;
                expectedAgreementRequestId = UUID.nameUUIDFromBytes(
                        (Stage.AGREEMENT_PROGRESS + "/" + scope.owner() + "/" + scope.maidId()
                                + "/" + reference + "/1").getBytes(StandardCharsets.UTF_8));
                recordWork(next.key, 12);
                var verified = journal.current(scope.owner(), maid.getUUID(), scope.maidId());
                require(verified.completed() && verified.count() == 12, "unverified_agreement");
                evidence.put("verifiedAgreement", verified);
            }
        }
        policy.setWorld(policy.world().withDailyLimit(used() + 1));
        poll();
    }

    private MaidAgreementStore.Agreement seedAgreement(Scene next) throws IOException, ReflectiveOperationException {
        if (journal == null) {
            var accessor = MaidAgreements.class.getDeclaredMethod("store", MinecraftServer.class);
            accessor.setAccessible(true);
            journal = (MaidAgreementStore) accessor.invoke(
                    SpaceService.privateAgreements(owner, maid, scope.maidId()), server);
        }
        var source = new MaidAgreementStore.Source(world.getFileName().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString());
        var agreement = journal.confirm(scope.owner(), maid.getUUID(), scope.maidId(), source,
                MaidAgreementStore.Metric.VERIFIED_WORK_OUTPUT, null, ITEM, next.key, 12, next.key,
                0, server.overworld().getGameTime());
        require(agreement != null && agreement.count() == 0, "agreement_seed_failed");
        return agreement;
    }

    private void recordWork(String fact, int count) {
        SpaceService.recordMaidWorkOutput(owner.serverLevel(), maid.getUUID(), scope.owner(), scope.maidId(),
                Kind.HARVEST_OUTPUT, fact, List.of(new MaidLifeFacts.ItemCount(ITEM, count)));
    }

    private void poll() {
        long tick = server.overworld().getGameTime();
        server.getWorldData().overworldData().setGameTime(tick - tick % 200 + 200);
        SpaceService.tickMaidLife(server);
    }

    boolean tick() throws IOException, ReflectiveOperationException {
        verifySite(site, maid, uri);
        require(AIConfig.LLM_ENABLED.get(), "llm_disabled_mid_scene");
        if (lateOffline != null) return lateOffline.tick();
        var selected = MaidSocialModel.directDecision(maid).orElseThrow();
        require(SITE.equals(selected.provider()) && MODEL.equals(selected.modelName()), "direct_selection_changed");
        if (narration != null) return narration.tick();
        var fresh = requests().stream().filter(row -> !previousIds.contains(row.id())).toList();
        int calls = hits.get() - hitsBefore;
        evidence.put("httpHits", calls);
        evidence.put("usedAfter", used());
        evidence.put("ledger", fresh);
        evidence.put("http", wire);
        evidence.put("productionInputSha256", tracedInput);
        evidence.put("responseWritten", responseWritten);
        var sample = clientSample;
        if (sample != null && scene.key.equals(sample.key())) evidence.put("client", sample);
        require(httpError == null, httpError);
        require(System.nanoTime() < deadline, "scene_timeout");
        require(calls <= (scene == Scene.PREFLIGHT ? 0 : 1) && fresh.size() <= 1, "duplicate_request");
        if (fresh.isEmpty()) return false;
        var request = fresh.getFirst();
        if (observedId == null) observedId = request.id();
        require(observedId.equals(request.id()) && request.stage() == scene.stage && scope.equals(request.scope())
                && (reference == null || reference.equals(request.reference()))
                && (expectedAgreementRequestId == null || expectedAgreementRequestId.equals(request.id()))
                && request.dispatch() != null && policy.receipt(request.id()).filter(request::equals).isPresent(),
                "receipt_identity_mismatch");
        var archive = archive();
        var archived = archive.stream().filter(record -> scene.message().equals(record.text())).toList();
        evidence.put("archiveAfter", archive.size());
        evidence.put("archive", archived.stream().map(record -> record.messageId()).toList());
        if (scene == Scene.LATE && calls == 1 && wire != null && beforeLate == null) {
            require(request.dispatch().state() == DispatchState.UNKNOWN && request.dispatch().httpStatus() == null
                    && request.usage() == null && used() == usedBefore + 1
                    && request.status() == Status.RESERVED && archived.isEmpty(), "late_request_not_held");
            beforeLate = request;
            evidence.put("beforeRelease", Map.of("receipt", request, "used", used(), "httpHits", calls,
                    "privateAllowed", policy.effective(scope).privateChat(), "archiveCount", archived.size()));
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withBlocked(Channel.PRIVATE_CHAT, true));
            require(!policy.effective(scope).privateChat(), "late_revoke_failed");
            evidence.put("privateAllowedAfterRevocation", policy.effective(scope).privateChat());
            release.countDown();
            return false;
        }
        if (request.status() == Status.RESERVED) return false;
        if (scene == Scene.PREFLIGHT) {
            require(request.dispatch().state() == DispatchState.RELEASED && "not_dispatched".equals(request.result())
                    && request.dispatch().httpStatus() == null && request.usage() == null
                    && used() == usedBefore && tracedInput != null, "preflight_not_released");
        } else {
            if (wire == null || !responseWritten) return false;
            require(calls == 1 && wire.factsMatched() && wire.inputSha256().equals(tracedInput)
                    && request.dispatch().state() == DispatchState.RESPONDED
                    && Objects.equals(request.dispatch().httpStatus(), 200) && request.usage() != null
                    && request.usage().totalTokens() == scene.tokens && SITE.equals(request.dispatch().provider())
                    && MODEL.equals(request.dispatch().model()) && used() == usedBefore + 1, "wrong_http_receipt");
        }
        boolean delivers = scene == Scene.LIFE || scene == Scene.STORAGE || scene == Scene.AGREEMENT;
        if (delivers) {
            require(request.status() == Status.SUCCEEDED && request.lifeResult() != null
                    && scene.message().equals(request.lifeResult().body()) && archived.size() == 1
                    && archived.getFirst().messageId().equals(request.lifeResult().deliveredId().toString()),
                    "archive_delivery_mismatch");
        } else {
            require(archived.isEmpty(), "unexpected_archive_output");
        }
        if (scene == Scene.PERSONA) {
            var persona = new SocialPolicyStore(world).persona(scope, reference).orElseThrow();
            require(request.status() == Status.SUCCEEDED && PERSONA.equals(persona), "persona_readback_mismatch");
            evidence.put("persona", persona);
        }
        if (scene == Scene.LATE) {
            require(beforeLate != null && beforeLate.id().equals(request.id()) && request.status() == Status.FAILED
                    && "evidence_or_eligibility_changed".equals(request.result())
                    && journal.current(scope.owner(), maid.getUUID(), scope.maidId()).id().equals(originalAgreement),
                    "late_original_receipt_mismatch");
        }
        if (sample == null || !scene.key.equals(sample.key())
                || sample.matches() != (delivers ? 1 : 0)) return false;
        long tick = server.overworld().getGameTime();
        if (settledTick < 0) {
            settledTick = tick;
            evidence.put("firstSettled", request);
            if (scene == Scene.LATE) {
                recordWork(scene.key, 12); // Same verified work event and same agreement.
                poll();
            }
            return false;
        }
        if (tick < settledTick + 30) return false;
        require(sample.all() == clientBefore + (delivers ? 1 : 0), "unexpected_client_output");
        require(archive.size() == archiveBefore + (delivers ? 1 : 0), "unexpected_archive_output_count");
        save(scene, "passed", evidence);
        if (++index == Scene.values().length) return true;
        if (scene == Scene.LATE) {
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withBlocked(Channel.PRIVATE_CHAT, false));
        }
        begin();
        return false;
    }

    private List<com.huhutalk.core.archive.ArchiveRecord> archive() {
        return ArchiveService.snapshot(server, owner.getUUID(), scope.maidId()).stream()
                .flatMap(snapshot -> snapshot.records().stream()).toList();
    }

    private MaidStorageTasks.Todo storageTodo() throws IOException {
        var active = JsonParser.parseString(Files.readString(world.resolve("huhutalk_social/maid-life.json")))
                .getAsJsonObject().getAsJsonObject("profiles").getAsJsonObject(scope.owner() + "/" + scope.maidId())
                .getAsJsonObject("storage").getAsJsonObject("active");
        return active.asMap().values().stream().map(value -> JSON.fromJson(value, MaidStorageTasks.Todo.class))
                .filter(todo -> storageTarget.equals(todo.target()) && ITEM.equals(todo.item()) && !todo.notified())
                .findFirst().orElseThrow();
    }

    List<Request> requests() throws IOException {
        if (!Files.exists(world.resolve("huhutalk_social/policy.json"))) return List.of();
        return SocialLifeFactsAcceptanceDriver.readRequests(world);
    }

    int used() { return policy.usedToday(clock); }

    void verifyLoopback() { verifySite(site, maid, uri); }

    SocialPolicyStore policy() { return policy; }

    private void handle(HttpExchange exchange) {
        int ordinal = hits.incrementAndGet();
        Scene active = scene;
        try (exchange) {
            byte[] bytes = exchange.getRequestBody().readNBytes(65_537);
            require(bytes.length <= 65_536 && active != null && active != Scene.PREFLIGHT
                    && "POST".equals(exchange.getRequestMethod()) && uri.getPath().equals(exchange.getRequestURI().toString()),
                    "unexpected_loopback_request");
            var body = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            var messages = body.getAsJsonArray("messages");
            String model = body.get("model").getAsString();
            String input = messages.get(1).getAsJsonObject().get("content").getAsString();
            boolean facts = matches(active, input);
            wire = new Wire(ordinal, model, sha256(input), facts);
            require(MODEL.equals(model) && facts, "loopback_facts_mismatch");
            if (active == Scene.LATE) require(release.await(10, TimeUnit.SECONDS), "late_release_timeout");
            byte[] response = JSON.toJson(Map.of("choices", List.of(Map.of("message",
                    Map.of("role", "assistant", "content", active.response()), "finish_reason", "stop")),
                    "usage", Map.of("prompt_tokens", active.tokens - 1, "completion_tokens", 1,
                            "total_tokens", active.tokens))).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            responseWritten = true;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            httpError = "loopback_interrupted";
        } catch (IOException | RuntimeException error) {
            httpError = error instanceof FixtureFailure ? error.getMessage() : "loopback_handler_failed";
        }
    }

    private boolean matches(Scene active, String input) {
        if (active == Scene.PERSONA) return SocialCareerAcceptanceDriver.SETTING.equals(input);
        var facts = JsonParser.parseString(input).getAsJsonObject();
        return switch (active) {
            case LIFE -> facts.getAsJsonObject("observations").getAsJsonArray("verified_own_outputs").asList()
                    .stream().map(value -> value.getAsJsonObject()).anyMatch(output ->
                            ITEM.equals(output.get("item").getAsString())
                                    && "HARVEST_OUTPUT".equals(output.get("event").getAsString())
                                    && output.get("count").getAsLong() == 12);
            case STORAGE -> {
                var blocked = facts.getAsJsonObject("blocked_storage");
                yield ITEM.equals(blocked.get("item").getAsString())
                        && JSON.toJsonTree(storageTarget).equals(blocked.get("target"));
            }
            case AGREEMENT, LATE -> {
                var agreement = facts.getAsJsonObject("agreement");
                yield "COMPLETE".equals(facts.get("milestone").getAsString())
                        && "VERIFIED_WORK_OUTPUT".equals(agreement.get("metric").getAsString())
                        && ITEM.equals(agreement.get("item").getAsString())
                        && agreement.get("count").getAsLong() == 12
                        && active.key.equals(agreement.get("commitment").getAsString());
            }
            default -> false;
        };
    }

    private static String sha256(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    void close() throws ReflectiveOperationException {
        AIConfig.LLM_ENABLED.set(false);
        if (site != null) AvailableSites.LLM_SITES.remove(SITE, site);
        if (lateOffline != null) lateOffline.close();
        if (http != null) http.stop(0);
        release.countDown();
        if (maid != null) maid.discard();
        if (narration != null) narration.close();
    }

    private void save(Scene target, String status, Map<String, Object> sample) throws IOException {
        String file = target.key + ".json";
        write(output, file, sample);
        checks.put(target.key, Map.of("status", status, "evidence", List.of(file)));
    }

    void report(String failure) throws IOException {
        if (lateOffline != null) {
            lateOffline.report(failure);
            return;
        }
        if (narration != null) {
            narration.report(failure);
            return;
        }
        for (Scene target : Scene.values()) {
            if (checks.containsKey(target.key)) continue;
            var sample = target == scene ? new LinkedHashMap<>(evidence) : new LinkedHashMap<String, Object>();
            sample.put("failure", target == scene || scene == null ? Objects.toString(failure, "incomplete") : "scene_not_reached");
            save(target, "failed", sample);
        }
        write(output, "acceptance.json", Map.of("schema", 1, "profile", PROFILE,
                "completed", failure == null, "checks", checks));
    }

    static void reportSetupFailure(Path output, String failure) throws IOException {
        new SocialAccountingLocalScenario(output).report(failure);
    }

    private SocialAccountingLocalScenario(Path output) {
        this.output = output;
        this.lateOffline = narrationLateOfflineOnly() ? new NarrationLateOfflineLocalScenario(this, output) : null;
        this.narration = narrationOnly() ? new NarrationAccountingLocalScenario(this, output) : null;
        this.server = null;
        this.owner = null;
        this.world = null;

    }



    static void write(Path output, String name, Object value) throws IOException {
        Files.writeString(output.resolve(name), JSON.toJson(value));
    }
}


