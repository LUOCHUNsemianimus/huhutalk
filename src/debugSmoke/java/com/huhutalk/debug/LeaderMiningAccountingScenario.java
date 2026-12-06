package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.DefaultLLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.common.vision.VisionProviders;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huhutalk.debug.SocialAccountingLocalAcceptanceDriver.require;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

final class LeaderMiningAccountingScenario {
    static final String SITE = SocialAccountingLocalAcceptanceDriver.SITE;
    static final String MODEL = SocialAccountingLocalAcceptanceDriver.MODEL;
    private static final String UNSENT = "s02-mining-model-known-unsent";
    private static final String SENT = "s02-mining-model-one-world-and-activity";
    static final List<String> CHECKS = List.of(UNSENT, SENT);
    private static final String INVALID_HEADER = "Synthetic Invalid Header";
    private static final int TOKENS = 41;
    private final MinecraftServer server;
    private final Path output;
    private final SocialPolicyStore policy;
    private final AtomicInteger hits = new AtomicInteger();
    private Runnable restoreSites;
    private HttpServer http;
    private URI uri;
    private LLMOpenAISite site;
    private volatile boolean validHeader;
    private volatile Map<String, Object> wire;
    private volatile String httpFailure;
    private Request first;
    private Request second;

    LeaderMiningAccountingScenario(MinecraftServer server, Path output) throws IOException {
        this.server = server;
        this.output = output;
        policy = SpaceService.socialPolicy(server);
    }

    static boolean enabled() {
        return Boolean.getBoolean("huhutalk.acceptanceMiningAccountingOnly");
    }

    void start() throws IOException {
        Files.createDirectories(output);
        Path root = output.toRealPath().getParent();
        Path game = Path.of("").toRealPath();
        require(!server.isDedicatedServer() && output.toRealPath().equals(root.resolve("results"))
                && game.equals(root.resolve("game"))
                && world(server).toRealPath().equals(game.resolve("saves/voice-bubble-smoke")),
                "unexpected_host_isolation");
        boolean before = AIConfig.LLM_ENABLED.get();
        require(!before && AIConfig.LLM_PROXY_ADDRESS.get().isBlank(), "unsafe_startup_ai_config");
        verifyStartupSites();
        require(used() == 0 && requests().isEmpty(), "existing_social_ledger");
        var startupSites = new HashMap<>(AvailableSites.LLM_SITES);
        restoreSites = () -> {
            AIConfig.LLM_ENABLED.set(before);
            AvailableSites.LLM_SITES.clear();
            AvailableSites.LLM_SITES.putAll(startupSites);
        };
        AvailableSites.LLM_SITES.clear();
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        uri = URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/chat/completions");
        http.createContext("/", this::handle);
        http.start();
        installSite(Map.of(INVALID_HEADER, "synthetic"));
    }

    void verifyLeader(EntityMaid leader) {
        SocialAccountingLocalAcceptanceDriver.verifySite(site, leader, uri);
        AIConfig.LLM_ENABLED.set(true);
        verifySelection(leader);
    }

    private void verifySelection(EntityMaid leader) {
        SocialAccountingLocalAcceptanceDriver.verifySite(site, leader, uri);
        var selected = MaidSocialModel.directDecision(leader).orElseThrow();
        require(SITE.equals(selected.provider()) && MODEL.equals(selected.modelName()), "mining_model_changed");
    }

    private static void verifyStartupSites() {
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

    void tick(GroupActivity activity, Scope scope, EntityMaid leader, int rawIron,
              boolean invalidHeaderFailure, Map<String, List<String>> passed) throws IOException {
        verifySelection(leader);
        require(httpFailure == null, httpFailure);
        var rows = requests();
        require(rows.size() <= (first == null ? 1 : 2) && hits.get() <= (first == null ? 0 : 1),
                "unexpected_mining_request");
        if (rows.isEmpty()) return;
        int activityUsed = activity.mining().used();
        if (first == null) {
            var candidate = receipt(rows, activity, scope, 1);
            require(activity.phase() == GroupActivity.Phase.ACTIVE && rawIron == 0
                    && activity.mining().rawIron().isEmpty() && invalidHeaderFailure
                    && candidate.dispatch().state() == DispatchState.RELEASED
                    && candidate.status() == Status.UNKNOWN && "not_dispatched".equals(candidate.result())
                    && candidate.dispatch().httpStatus() == null && candidate.usage() == null
                    && used() == 0 && activityUsed == 0, "first_milestone_not_known_unsent");
            first = candidate;
            save(UNSENT, passed, Map.of("receipt", first, "plan", activity.plan().id(), "worldUsed", used(),
                    "activityUsed", activityUsed, "httpHits", hits.get(), "endpoint", uri.toString(),
                    "stimulus", INVALID_HEADER));
            installSite(Map.of());
            validHeader = true;
            verifySelection(leader);
            return;
        }
        require(first.equals(receipt(rows, activity, scope, 1)), "first_receipt_changed");
        if (rows.size() < 2) return;
        var candidate = receipt(rows, activity, scope, 2);
        if (candidate.status() == Status.RESERVED) return;
        require(!candidate.id().equals(first.id()) && first.day() == candidate.day()
                && rawIron > 0 && candidate.status() == Status.SUCCEEDED && "decision".equals(candidate.result())
                && candidate.dispatch().state() == DispatchState.RESPONDED
                && Objects.equals(candidate.dispatch().httpStatus(), 200)
                && SITE.equals(candidate.dispatch().provider()) && MODEL.equals(candidate.dispatch().model())
                && candidate.usage() != null && candidate.usage().totalTokens() == TOKENS
                && hits.get() == 1 && wire != null && used() == 1 && activityUsed == 1,
                "second_milestone_accounting_mismatch");
        if (second == null) {
            require(activity.phase() == GroupActivity.Phase.ACTIVE, "second_receipt_outside_active_plan");
            second = candidate;
            save(SENT, passed, Map.of("receipts", List.of(first, second), "activity", activity,
                    "worldUsed", used(), "activityUsed", activityUsed, "httpHits", hits.get(),
                    "http", wire, "endpoint", uri.toString(), "leaderRawIron", rawIron));
        }
        require(second.equals(candidate), "second_receipt_changed");
    }

    private List<Request> requests() throws IOException {
        Path root = world(server);
        return Files.exists(root.resolve("huhutalk_social/policy.json"))
                ? SocialLifeFactsAcceptanceDriver.readRequests(root) : List.of();
    }

    private Request receipt(List<Request> rows, GroupActivity activity, Scope scope, int milestone) {
        String reference = activity.plan().id() + "/iron/" + milestone;
        var row = rows.stream().filter(request -> reference.equals(request.reference())).findFirst().orElseThrow();
        require(row.stage() == Stage.GROUP_MINING && scope.equals(row.scope()) && row.dispatch() != null
                && policy.receipt(row.id()).filter(row::equals).isPresent(), "mining_receipt_identity_mismatch");
        return row;
    }

    private int used() {
        return policy.usedToday(System.currentTimeMillis());
    }

    boolean complete() {
        return second != null;
    }

    Map<String, Object> diagnostic() {
        var sample = new LinkedHashMap<String, Object>();
        sample.put("phase", first == null ? "known_unsent" : second == null ? "first_iron_http" : "settled");
        sample.put("httpHits", hits.get());
        sample.put("http", wire);
        sample.put("httpFailure", httpFailure);
        sample.put("worldUsed", used());
        sample.put("first", first);
        sample.put("second", second);
        return sample;
    }

    private void handle(HttpExchange exchange) {
        int ordinal = hits.incrementAndGet();
        try (exchange) {
            require(validHeader && ordinal == 1 && "POST".equals(exchange.getRequestMethod())
                    && uri.getPath().equals(exchange.getRequestURI().toString())
                    && "Bearer fixture".equals(exchange.getRequestHeaders().getFirst("Authorization")),
                    "unexpected_loopback_request");
            byte[] bytes = exchange.getRequestBody().readNBytes(65_537);
            require(bytes.length <= 65_536, "oversized_loopback_request");
            var body = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            String input = body.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
            require(MODEL.equals(body.get("model").getAsString())
                    && input.matches("Mining goal: [0-9]+ raw iron per miner for 3 active miners[.] "
                            + "Verified raw iron acquired so far: [1-9][0-9]* Decide whether the team should keep working or return early[.]"),
                    "unexpected_mining_input");
            byte[] response = new Gson().toJson(Map.of("choices", List.of(Map.of("message",
                            Map.of("role", "assistant", "content", "CONTINUE"), "finish_reason", "stop")),
                    "usage", Map.of("prompt_tokens", TOKENS - 1, "completion_tokens", 1, "total_tokens", TOKENS)))
                    .getBytes(StandardCharsets.UTF_8);
            wire = Map.of("ordinal", ordinal, "method", "POST", "authenticated", true, "model", MODEL,
                    "input", input, "status", 200, "usage", TOKENS);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        } catch (IOException | RuntimeException error) {
            httpFailure = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        }
    }

    private void save(String key, Map<String, List<String>> passed, Map<String, Object> evidence) throws IOException {
        String file = key + ".json";
        SocialAccountingLocalScenario.write(output, file, evidence);
        passed.put(key, List.of(file));
    }

    void close() {
        if (restoreSites != null) restoreSites.run();
        if (http != null) http.stop(0);
    }
}
