package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.core.voice.BailianVoiceCredentials;
import com.huhutalk.core.voice.QwenTtsClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceLocation;

final class NightGroupVideoLoopback implements AutoCloseable {
    static final String SITE = "group-video-loopback-fixture";
    private static final String KEY = "fixture-only-group-video-model";
    private final HttpServer http;
    private final URI endpoint;
    private final Map<String, LLMSite> original = new HashMap<>();
    private final Map<String, LLMSite> installed = new HashMap<>();
    private final Map<String, String> endpoints = new HashMap<>();
    private final List<Object> requests = new CopyOnWriteArrayList<>();
    private final List<Object> lifecycle = new CopyOnWriteArrayList<>();
    private final List<Object> selections = new CopyOnWriteArrayList<>();
    private final Gson gson = new Gson();

    NightGroupVideoLoopback(String model, String milestone, Supplier<String> stage,
                           BiFunction<String, JsonObject, String> reply) throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = URI.create("http://127.0.0.1:" + http.getAddress().getPort());
        try {
            var ids = new ArrayList<>(AvailableSites.LLM_SITES.keySet());
            for (String id : List.of("aliyun", "deepseek", SITE, milestone)) {
                if (!ids.contains(id)) ids.add(id);
            }
            for (String id : ids) {
                String label = id.equals(milestone) ? milestone : model;
                String path = id.equals(SITE) ? "/direct" : id.equals(milestone) ? "/milestone" : "/suppressed/" + id;
                String url = endpoint.resolve(path).toString();
                var site = new LLMOpenAISite(id,
                        ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                        url, true, id.equals("aliyun") ? VoiceCallSmokeBackend.FAKE_KEY : KEY,
                        Map.of(), List.of(new LLMOpenAISite.ModelEntry(label)));
                original.put(id, AvailableSites.LLM_SITES.put(id, site));
                installed.put(id, site);
                endpoints.put(id, url);
            }
            http.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String phase = stage.get();
                String label = "";
                String result = "suppressed fallback or unknown endpoint";
                String answer = null;
                try (exchange) {
                    try {
                        boolean paid = path.equals("/llm");
                        boolean direct = path.equals("/direct") || path.equals("/milestone");
                        String key = paid ? GroupPayerSmokePayments.key("host", "llm") : KEY;
                        if ((paid || direct) && exchange.getRequestMethod().equals("POST")
                                && ("Bearer " + key).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                            var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8)).getAsJsonObject();
                            label = body.get("model").getAsString();
                            String expected = paid ? "qwen-plus" : path.equals("/milestone") ? milestone : model;
                            result = "unexpected model";
                            if (expected.equals(label)) {
                                var messages = body.getAsJsonArray("messages");
                                if (path.equals("/direct") && phase.equals("PRIVATE_SEED") && messages.size() >= 2
                                        && "system".equals(messages.get(0).getAsJsonObject().get("role").getAsString())) {
                                    var last = messages.get(messages.size() - 1).getAsJsonObject();
                                    if ("user".equals(last.get("role").getAsString())) {
                                        answer = reply.apply(phase + path, last);
                                    }
                                    result = answer == null ? "unexpected seed record" : "accepted";
                                } else {
                                var input = JsonParser.parseString(messages.get(1).getAsJsonObject()
                                        .get("content").getAsString()).getAsJsonObject();
                                result = "unexpected production input fields " + input.keySet();
                                answer = reply.apply(phase + path, input);
                                if (answer != null) result = "accepted";
                                }
                            }
                        }
                    } catch (RuntimeException malformed) {
                        result = "invalid request envelope or production input: " + malformed.getClass().getSimpleName();
                    }
                    requests.add(Map.of("stage", phase, "path", path, "model", label, "result", result,
                            "nanos", System.nanoTime()));
                    if (answer == null) {
                        exchange.sendResponseHeaders(400, -1);
                    } else {
                        byte[] bytes = gson.toJson(Map.of("choices", List.of(Map.of("message",
                                        Map.of("role", "assistant", "content", answer))),
                                "usage", Map.of("prompt_tokens", 3, "completion_tokens", 2, "total_tokens", 5)))
                                .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                }
            });
            http.start();
            event("initialized", stage.get());
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    URI endpoint() { return endpoint; }

    QwenTtsClient speech(VoiceCallSmokeBackend.LocalTtsFixture fixture) {
        var target = URI.create(fixture.baseUrl() + "/api/v1/services/audio/tts/SpeechSynthesizer");
        endpoints.put("directTts", target.toString());
        return new QwenTtsClient(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                target, uri -> {
                    if (!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost())
                            || uri.getPort() != target.getPort()) {
                        throw new IllegalArgumentException("Unexpected fixture audio endpoint");
                    }
                }, BailianVoiceCredentials::load);
    }

    void selection(String phase, String worker, String site, String model) {
        selections.add(Map.of("stage", phase, "worker", worker, "site", site, "model", model));
    }

    void event(String event, String phase) {
        lifecycle.add(Map.of("event", event, "stage", phase, "nanos", System.nanoTime()));
    }

    void ttsSample(String phase, List<String> texts, int downloads) {
        lifecycle.add(Map.of("event", "TTS counters at stage boundary", "stage", phase,
                "synthesisTexts", List.copyOf(texts), "downloads", downloads, "nanos", System.nanoTime()));
    }

    Map<String, Object> evidence() {
        return Map.of("mode", "fixture-only", "endpoints", endpoints, "paymentEndpoint", endpoint.toString(),
                "requests", requests, "modelSelections", selections, "lifecycle", lifecycle,
                "fallback", "registered alternatives redirected to a rejecting loopback endpoint");
    }

    @Override public void close() {
        http.stop(0);
        installed.forEach((id, site) -> AvailableSites.LLM_SITES.computeIfPresent(id,
                (ignored, current) -> current == site ? original.get(id) : current));
        event("registry restored and router closed", "cleanup");
    }
}
