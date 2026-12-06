package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.social.AgentTaskReports;
import com.huhutalk.core.social.AgentTaskReports.Kind;
import com.huhutalk.core.social.OutingService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.SocialPolicyStore.Request;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.S2CMaidOutingPacket;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class TaskReportLocalAcceptanceDriver {
    private static final String PROFILE = "task-report-local";
    private static final String EVIDENCE = "task-report-local.json";
    private static final String LANGUAGE = "en_us";
    private static final String INVALID_HEADER = "Synthetic Invalid Header";
    private static final Gson GSON = new Gson();
    private static final Scene[] SCENES = Scene.values();

    private enum Scene {
        UNDISPATCHED("undispatched", 0),
        HTTP_USAGE("http-usage", 23),
        LATE_HTTP("late-http", 41);

        final String slug;
        final int tokens;

        Scene(String slug, int tokens) {
            this.slug = slug;
            this.tokens = tokens;
        }

        String key() { return "s02-task-report-" + slug; }
        String site() { return "s02-fixture-" + slug; }
        String model() { return "s02-model-" + slug; }
        String goal() { return key() + "-goal"; }
        String fact() { return key() + " synthetic gear count 2"; }
        String remark() { return "Synthetic private remark " + slug + "."; }
        String fallback() { return "I’ve crafted part of the order. " + fact(); }
    }

    private record ClientIdentity(MinecraftServer server, UUID owner) {}
    private record Probe(UUID owner, String maid, UUID event, String expected) {}
    private record ClientReceipt(Probe probe, long count, boolean exact) {}
    private record ArchiveMatch(long count, boolean exact) {}

    private static volatile ClientIdentity client;
    private static volatile Probe probe;
    private static volatile ClientReceipt clientReceipt;
    private static volatile boolean stopClient;
    private static volatile boolean languageFailed;
    private static boolean languageStarted;
    private static volatile boolean languageReady;
    private static boolean finished;
    private static long started;
    private static Run run;

    private TaskReportLocalAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank()
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank();
    }

    private static boolean isolated(MinecraftServer server) {
        return server != null && !server.isDedicatedServer()
                && SocialLifeFactsAcceptanceDriver.world(server).equals(SocialLifeFactsAcceptanceDriver.expectedWorld());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (enabled() && event.getLevel() instanceof ServerLevel level && isolated(level.getServer())
                && event.getEntity() instanceof EntityMaid maid && (run == null || run.maid != maid)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (stopClient) {
            stopClient = false;
            mc.stop();
            return;
        }
        if (!languageStarted) {
            languageStarted = true;
            var languages = mc.getLanguageManager();
            if (LANGUAGE.equals(languages.getSelected())) languageReady = true;
            else {
                languages.setSelected(LANGUAGE);
                mc.reloadResourcePacks().whenComplete((unused, failure) -> {
                    languageReady = failure == null;
                    languageFailed = failure != null;
                });
            }
        }
        var server = mc.getSingleplayerServer();
        if (!languageReady || mc.player == null || !isolated(server)) {
            client = null;
            return;
        }
        var owner = mc.player.getUUID();
        client = new ClientIdentity(server, owner);
        var current = probe;
        if (current == null || !owner.equals(current.owner())) return;
        var messages = ChatHistoryStorage.getMessages(current.maid()).stream()
                .filter(message -> current.event().equals(message.outingId())).toList();
        clientReceipt = new ClientReceipt(current, messages.size(),
                messages.size() == 1 && !messages.getFirst().isPlayer()
                        && current.expected().equals(messages.getFirst().text()));
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Pre event) {
        var server = event.getServer();
        if (!enabled() || finished || !isolated(server)) return;
        if (started == 0) started = System.nanoTime();
        try {
            require(!languageFailed, "client_language_reload");
            require(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(90), "fixture_timeout");
            // Fail closed even for maids that were loaded before the join guard.
            for (var level : server.getAllLevels()) {
                for (var entity : level.getAllEntities()) {
                    require(!(entity instanceof EntityMaid maid) || (run != null && run.maid == maid),
                            "foreign_maid_already_loaded");
                }
            }
            if (run == null) {
                var identity = client;
                var players = server.getPlayerList().getPlayers();
                if (identity == null || identity.server() != server || players.size() != 1) return;
                var owner = players.getFirst();
                if (!owner.getUUID().equals(identity.owner()) || !NetworkRegistry.hasChannel(
                        owner.connection, S2CMaidOutingPacket.TYPE.id())) return;
                run = new Run(server, owner);
                run.start();
            }
            if (run.tick()) finish(null);
        } catch (IOException | RuntimeException failure) {
            finish(failure instanceof FixtureFailure ? failure.getMessage() : failure.getClass().getSimpleName());
        }
    }

    private static void finish(String error) {
        finished = true;
        try {
            if (run != null) run.close();
            var checks = new LinkedHashMap<String, Object>();
            for (var scene : SCENES) {
                boolean passed = run != null && run.passed.containsKey(scene.key());
                checks.put(scene.key(), Map.of("status", passed ? "passed" : "failed", "evidence", List.of(EVIDENCE)));
            }
            var evidence = new LinkedHashMap<String, Object>();
            evidence.put("scenes", run == null ? Map.of() : run.passed);
            if (error != null) {
                evidence.put("failure", error);
                evidence.put("stage", run == null ? "owner_handshake" : run.phase);
                if (run != null) evidence.put("active", run.current);
            }
            var output = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
            Files.createDirectories(output);
            Files.writeString(output.resolve(EVIDENCE), GSON.toJson(evidence));
            Files.writeString(output.resolve("acceptance.json"), GSON.toJson(
                    Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks)));
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Task report fixture evidence failure ({})", failure.getClass().getSimpleName());
        } finally {
            stopClient = true;
        }
    }

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer owner;
        final Map<String, Object> passed = new LinkedHashMap<>();
        final Map<String, Object> current = new LinkedHashMap<>();
        final AtomicInteger hits = new AtomicInteger();
        final CountDownLatch release = new CountDownLatch(1);
        volatile boolean validInput;
        volatile String httpFailure;
        SocialPolicyStore policy;
        HttpServer http;
        EntityMaid maid;
        LLMOpenAISite site;
        Scope scope;
        volatile Scene scene;
        UUID event;
        UUID requestId;
        int index;
        int usedBefore;
        long observedTick;
        long replayUntil;
        long deadline;
        String phase = "setup";

        Run(MinecraftServer server, ServerPlayer owner) {
            this.server = server;
            this.owner = owner;
        }

        void start() throws IOException {
            require(owner.serverLevel() == server.overworld(), "owner_not_in_overworld");
            require(owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                    || owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone");
            policy = SpaceService.socialPolicy(server);
            policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.ACTIVE,
                    used() + 3, false, true, SocialPolicyStore.Interaction.OFF));
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            http.createContext("/chat/completions", this::handle);
            http.start();
            setup();
        }

        void setup() {
            scene = SCENES[index];
            phase = "setup_" + scene.slug;
            current.clear();
            current.put("check", scene.key());
            validInput = false;
            usedBefore = used();
            var level = owner.serverLevel();
            maid = new EntityMaid(level);
            maid.setPos(owner.getX() + 1, owner.getY(), owner.getZ());
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setNoAi(true);
            maid.setPersistenceRequired();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            var manager = maid.getAiChatManager();
            manager.llmSite = scene.site();
            manager.llmModel = scene.model();
            manager.chatLanguage = LANGUAGE;
            manager.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            site = fixtureSite(Map.of());
            require(AvailableSites.LLM_SITES.putIfAbsent(scene.site(), site) == null, "fixture_site_collision");
            require(level.addFreshEntity(maid), "fixture_maid_join");
            scope = new Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(maid));
            verifySelection();
            if (scene == Scene.UNDISPATCHED) {
                var invalid = fixtureSite(Map.of(INVALID_HEADER, "synthetic"));
                try {
                    HttpRequest.newBuilder(URI.create(invalid.url())).header(INVALID_HEADER, "synthetic");
                    throw new FixtureFailure("invalid_header_accepted");
                } catch (IllegalArgumentException expected) {
                    require(AvailableSites.LLM_SITES.replace(scene.site(), site, invalid), "fixture_site_replacement");
                    site = invalid;
                }
                verifySelection();
            }
            event = stableId(scene.goal() + "/private-task/" + Kind.CRAFTED);
            requestId = stableId("TASK_REPORT/" + scope.owner() + "/" + scope.maidId() + "/" + event + "/1");
            require(policy.taskReportReceipt(scope, event).isEmpty(), "existing_receipt");
            require(archive("").count() == 0, "existing_archive");
            current.put("world", SocialLifeFactsAcceptanceDriver.world(server).getFileName().toString());
            current.put("owner", owner.getUUID());
            current.put("maid", scope.maidId());
            current.put("maidEntity", maid.getUUID());
            current.put("event", event);
            current.put("request", requestId);
            current.put("usedBefore", usedBefore);
            String expected = scene == Scene.HTTP_USAGE ? scene.fallback() + "\n" + scene.remark() : scene.fallback();
            probe = new Probe(owner.getUUID(), scope.maidId(), event, expected);
            observedTick = server.overworld().getGameTime();
            observe();
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(22);
            phase = "await_" + scene.slug;
        }

        private LLMOpenAISite fixtureSite(Map<String, String> headers) {
            return new LLMOpenAISite(scene.site(),
                    ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                    "http://127.0.0.1:" + http.getAddress().getPort() + "/chat/completions",
                    true, "fixture", headers, List.of(new LLMOpenAISite.ModelEntry(scene.model())));
        }

        private void verifySelection() {
            var selected = MaidSocialModel.directDecision(maid).orElseThrow(() -> new FixtureFailure("missing_decision"));
            require(maid.getAiChatManager().getLLMSite() == site && scene.site().equals(selected.provider())
                    && scene.model().equals(selected.modelName()), "wrong_direct_decision");
            require(MaidSocialModel.phoneGate(owner, maid, scope.maidId()) == OutingService.Why.CHOSEN
                    && LANGUAGE.equals(MaidSocialModel.chatLanguage(maid)), "maid_phone_or_language");
        }

        private void observe() {
            AgentTaskReports.observe(server, scope.owner(), maid.getUUID(), scope.maidId(), scene.goal(),
                    Kind.CRAFTED, "Synthetic gear order", scene.fact(), observedTick, maid);
        }

        boolean tick() {
            var identity = client;
            require(identity != null && identity.server() == server && identity.owner().equals(owner.getUUID())
                    && server.getPlayerList().getPlayers().size() == 1
                    && server.getPlayerList().getPlayer(owner.getUUID()) == owner, "owner_disconnected");
            require(System.nanoTime() < deadline, "stage_timeout");
            require(httpFailure == null, httpFailure);
            int count = hits.get() - (scene == Scene.LATE_HTTP ? 1 : 0);
            require(count >= 0 && count <= (scene == Scene.UNDISPATCHED ? 0 : 1), "unexpected_http_count");
            var receipt = policy.taskReportReceipt(scope, event).orElse(null);
            var activeProbe = probe;
            var local = clientReceipt;
            var archived = archive(activeProbe.expected());
            current.put("httpHits", count);
            current.put("inputMatched", validInput);
            current.put("used", used());
            current.put("archive", archived);
            if (local != null && local.probe() == activeProbe) {
                current.put("client", Map.of("owner", activeProbe.owner(), "outingId", activeProbe.event(),
                        "count", local.count(), "exact", local.exact()));
                require(local.count() <= 1 && (local.count() == 0 || local.exact()), "wrong_client_message");
            }
            require(archived.count() <= 1 && (archived.count() == 0 || archived.exact()), "wrong_archive_message");
            if (receipt == null) return false;
            require(receipt.id().equals(requestId) && receipt.scope().equals(scope)
                    && event.toString().equals(receipt.reference()), "wrong_receipt_identity");
            current.put("receipt", receiptFacts(receipt));
            boolean delivered = archived.exact() && local != null && local.probe() == activeProbe && local.exact();
            if (scene == Scene.UNDISPATCHED) {
                if (receipt.status() == Status.RESERVED) return false;
                require(receipt.dispatch().state() == DispatchState.RELEASED && receipt.status() == Status.UNKNOWN
                        && "not_dispatched".equals(receipt.result()) && receipt.dispatch().provider() == null
                        && receipt.dispatch().model() == null && receipt.dispatch().httpStatus() == null
                        && receipt.usage() == null && used() == usedBefore, "wrong_released_receipt");
                if (!delivered) return false;
            } else {
                if (count == 0 || !validInput) return false;
                require(scene.site().equals(receipt.dispatch().provider())
                        && scene.model().equals(receipt.dispatch().model()) && used() == usedBefore + 1,
                        "wrong_dispatched_receipt");
                if (scene == Scene.LATE_HTTP && release.getCount() != 0) {
                    require(receipt.dispatch().state() == DispatchState.UNKNOWN
                            && receipt.dispatch().httpStatus() == null && receipt.usage() == null, "wrong_pending_receipt");
                    if (!delivered) return false;
                    current.put("beforeRelease", Map.of("receipt", receiptFacts(receipt), "used", used(),
                            "archive", archived, "client", current.get("client"), "httpHits", count));
                    phase = "await_late_response";
                    release.countDown();
                    return false;
                }
                if (receipt.status() == Status.RESERVED || receipt.usage() == null) return false;
                require(receipt.dispatch().state() == DispatchState.RESPONDED
                        && Objects.equals(receipt.dispatch().httpStatus(), 200)
                        && receipt.usage().totalTokens() == scene.tokens, "wrong_response_receipt");
                if (scene == Scene.HTTP_USAGE) require(receipt.status() == Status.SUCCEEDED, "wrong_success_status");
                if (!delivered) return false;
                if (scene == Scene.LATE_HTTP) {
                    long now = server.overworld().getGameTime();
                    if (replayUntil == 0) {
                        phase = "observe_replay";
                        observe();
                        replayUntil = now + 100;
                        return false;
                    }
                    if (now < replayUntil) return false;
                    current.put("replayObserved", true);
                }
            }
            passed.put(scene.key(), new LinkedHashMap<>(current));
            closeScene();
            if (++index == SCENES.length) return true;
            setup();
            return false;
        }

        private ArchiveMatch archive(String expected) {
            var records = ArchiveService.snapshot(server, owner.getUUID(), scope.maidId()).stream()
                    .flatMap(snapshot -> snapshot.records().stream())
                    .filter(record -> event.toString().equals(record.messageId())).toList();
            boolean exact = records.size() == 1 && records.getFirst().role() == ArchiveRole.MAID
                    && records.getFirst().source() == ArchiveSource.MAID_INITIATED_LIFE
                    && expected.equals(records.getFirst().text());
            return new ArchiveMatch(records.size(), exact);
        }

        private int used() {
            return policy.usedToday(System.currentTimeMillis());
        }

        private void handle(HttpExchange exchange) {
            hits.incrementAndGet();
            try (exchange) {
                var body = JsonParser.parseString(new String(exchange.getRequestBody().readNBytes(65_537),
                        StandardCharsets.UTF_8)).getAsJsonObject();
                var input = JsonParser.parseString(body.getAsJsonArray("messages").get(1).getAsJsonObject()
                        .get("content").getAsString()).getAsJsonObject();
                Scene requested = scene;
                require(requested != Scene.UNDISPATCHED && "POST".equals(exchange.getRequestMethod())
                        && requested.model().equals(body.get("model").getAsString())
                        && Kind.CRAFTED.name().equals(input.get("event").getAsString())
                        && LANGUAGE.equals(input.get("language").getAsString())
                        && requested.fact().equals(input.get("fact").getAsString()), "wrong_http_input");
                validInput = true;
                if (requested == Scene.LATE_HTTP) {
                    require(release.await(15, TimeUnit.SECONDS), "late_response_gate_timeout");
                }
                var decision = GSON.toJson(Map.of("body", requested.remark(), "photo", false));
                byte[] response = GSON.toJson(Map.of("choices", List.of(Map.of("message", Map.of(
                        "role", "assistant", "content", decision))), "usage", Map.of("total_tokens", requested.tokens)))
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                httpFailure = "http_handler_interrupted";
            } catch (IOException | RuntimeException failure) {
                httpFailure = failure instanceof FixtureFailure ? failure.getMessage() : "http_handler_failed";
            }
        }

        private void closeScene() {
            if (maid != null) {
                maid.discard();
                maid = null;
            }
            if (site != null) {
                AvailableSites.LLM_SITES.remove(site.id(), site);
                site = null;
            }
        }

        void close() {
            release.countDown();
            if (http != null) http.stop(0);
            closeScene();
        }
    }

    private static Map<String, Object> receiptFacts(Request receipt) {
        var facts = new LinkedHashMap<String, Object>();
        facts.put("id", receipt.id());
        facts.put("event", receipt.reference());
        facts.put("status", receipt.status());
        facts.put("dispatch", receipt.dispatch());
        facts.put("usage", receipt.usage());
        if ("not_dispatched".equals(receipt.result())) facts.put("result", receipt.result());
        return facts;
    }

    private static UUID stableId(String input) {
        return UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8));
    }

    private static void require(boolean condition, String code) {
        if (!condition) throw new FixtureFailure(code);
    }

    private static final class FixtureFailure extends RuntimeException {
        FixtureFailure(String code) { super(code); }
    }
}
