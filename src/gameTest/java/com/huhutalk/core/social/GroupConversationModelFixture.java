package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.voice.BailianVoiceCredentials;
import com.huhutalk.core.voice.QwenTtsClient;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

final class GroupConversationModelFixture implements AutoCloseable {
    record Turn(String instruction, JsonObject context, String output) {}

    private final Gson json = new Gson();
    private final String id = "group-acceptance-" + UUID.randomUUID();
    private final HttpServer http;
    private final LLMOpenAISite site;
    private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentLinkedQueue<Turn> turns = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> errors = new ConcurrentLinkedQueue<>();
    private final AtomicInteger requests = new AtomicInteger();
    private final String priorProxy;
    private final String loopback;
    private final Function<JsonObject, String> answer;
    private final ConcurrentLinkedQueue<String> synthesis = new ConcurrentLinkedQueue<>();
    private Runnable restoreTts = () -> {};
    private volatile CompletableFuture<Void> privateDelay = CompletableFuture.completedFuture(null);

    GroupConversationModelFixture() throws IOException {
        this(context -> null);
    }

    GroupConversationModelFixture(Function<JsonObject, String> answer) throws IOException {
        this.answer = answer;
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        loopback = "127.0.0.1:" + http.getAddress().getPort();
        site = new LLMOpenAISite(id, ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                "http://" + loopback + "/chat/completions", true, "fixture",
                Map.of(), List.of(new LLMOpenAISite.ModelEntry(id)));
        AvailableSites.LLM_SITES.put(id, site);
        http.setExecutor(workers);
        http.createContext("/", this::reply);
        http.start();
        // The dedicated host supplies a dead-end proxy for all TLM traffic. The test endpoint
        // temporarily answers in its place and rejects all other destinations without forwarding.
        priorProxy = AIConfig.LLM_PROXY_ADDRESS.get();
        AIConfig.LLM_PROXY_ADDRESS.set(loopback);
    }

    void configure(EntityMaid maid) {
        var manager = maid.getAiChatManager();
        manager.llmSite = id;
        manager.llmModel = id;
        manager.chatLanguage = "en_us";
    }

    void holdPrivate() { privateDelay = new CompletableFuture<>(); }

    void releasePrivate() { privateDelay.complete(null); }

    List<Turn> turns() { return List.copyOf(turns); }

    List<String> synthesis() { return List.copyOf(synthesis); }

    void installTts(MinecraftServer server) throws ReflectiveOperationException {
        String base = "http://" + loopback;
        http.createContext("/tts", exchange -> {
            try (exchange) {
                var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8)).getAsJsonObject();
                synthesis.add(body.getAsJsonObject("input").get("text").getAsString());
                byte[] response = json.toJson(Map.of("output", Map.of("audio", Map.of("url",
                        base + "/audio?" + synthesis.size())))).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        http.createContext("/audio", exchange -> {
            try (exchange) {
                // One silent MPEG-1 Layer III frame. A trailing ID3v1 tag gives each turn a distinct wire hash.
                byte[] audio = audio(Integer.parseInt(exchange.getRequestURI().getQuery()));
                exchange.getResponseHeaders().set("Content-Type", "audio/mpeg");
                exchange.sendResponseHeaders(200, audio.length);
                exchange.getResponseBody().write(audio);
            }
        });
        var priorSite = AvailableSites.LLM_SITES.put(BailianVoiceCredentials.SITE_ID, site);
        BailianVoiceCredentials credentials;
        try {
            credentials = BailianVoiceCredentials.load();
        } finally {
            AvailableSites.LLM_SITES.remove(BailianVoiceCredentials.SITE_ID, site);
            if (priorSite != null) AvailableSites.LLM_SITES.put(BailianVoiceCredentials.SITE_ID, priorSite);
        }
        var client = new QwenTtsClient(HttpClient.newHttpClient(), URI.create(base + "/tts"), uri -> {
            if (!loopback.equals(uri.getAuthority())) throw new IllegalArgumentException("Audio must stay on fixture loopback");
        }, () -> credentials);
        // Match the debug smoke transport substitution while retaining production synthesis and delivery.
        var previous = VoiceSettingsService.client(server);
        var statesField = VoiceSettingsService.class.getDeclaredField("STATES");
        statesField.setAccessible(true);
        if (!(statesField.get(null) instanceof Map<?, ?> states)) throw new IllegalStateException("Voice states missing");
        Object state = states.get(server);
        var clientField = state.getClass().getDeclaredField("client");
        clientField.setAccessible(true);
        clientField.set(state, client);
        restoreTts = () -> {
            try {
                clientField.set(state, previous);
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException(failure);
            }
        };
    }

    static byte[] audio(int sequence) {
        int frameLength = 417;
        byte[] audio = new byte[frameLength + 128];
        audio[0] = (byte) 0xff;
        audio[1] = (byte) 0xfb;
        audio[2] = (byte) 0x90;
        audio[3] = (byte) 0xc0;
        audio[frameLength] = 'T';
        audio[frameLength + 1] = 'A';
        audio[frameLength + 2] = 'G';
        audio[frameLength + 3] = (byte) sequence;
        return audio;
    }

    String diagnostics() {
        return "endpoint=" + site.url() + ", active=" + !workers.isShutdown() + ", proxy="
                + (loopback.equals(AIConfig.LLM_PROXY_ADDRESS.get()) ? "fixture" : "other")
                + ", requests=" + requests.get() + ", decoded=" + turns.size() + ", errors=" + errors;
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod()) || !"/chat/completions".equals(exchange.getRequestURI().getPath())
                    || !loopback.equals(exchange.getRequestHeaders().getFirst("Host"))) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            requests.incrementAndGet();
            byte[] bytes;
            try {
                bytes = response(exchange);
            } catch (RuntimeException failure) {
                errors.add(failure.getClass().getSimpleName() + ": " + failure.getMessage());
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException failure) {
            errors.add(failure.getClass().getSimpleName() + ": " + failure.getMessage());
            throw failure;
        }
    }

    private byte[] response(HttpExchange exchange) throws IOException {
        int limit = 256 * 1024;
        byte[] input = exchange.getRequestBody().readNBytes(limit + 1);
        if (input.length > limit) throw new IllegalArgumentException("Model request exceeds fixture limit");
        var request = JsonParser.parseString(new String(input, StandardCharsets.UTF_8)).getAsJsonObject();
        var messages = request.getAsJsonArray("messages").asList();
        String instruction = messages.getFirst().getAsJsonObject().get("content").getAsString();
        String user = messages.getLast().getAsJsonObject().get("content").getAsString();
        JsonObject context = new JsonObject();
        if (messages.size() == 2 && user.startsWith("{")) context = JsonParser.parseString(user).getAsJsonObject();
        boolean text = context.has("group") && context.has("speaker");
        String output = text || context.has("participants")
                ? context.get("speaker").getAsString() + " checked the work." : "I remember our conversation.";
        var delay = privateDelay;
        String controlled = answer.apply(context);
        if (controlled != null) output = controlled;
        if (context.has("authorizedPrivateExcerpt")) output = context.get("authorizedPrivateExcerpt").getAsString();
        if (text) output = json.toJson(Map.of("choice", "group", "message", output));
        turns.add(new Turn(instruction, context, output));
        if (context.has("authorizedPrivateExcerpt")) delay.orTimeout(10, TimeUnit.SECONDS).join();
        return json.toJson(Map.of("id", id, "object", "chat.completion", "model", id,
                "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                        "message", Map.of("role", "assistant", "content", output))),
                "usage", Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2)))
                .getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        releasePrivate();
        restoreTts.run();
        if (loopback.equals(AIConfig.LLM_PROXY_ADDRESS.get())) AIConfig.LLM_PROXY_ADDRESS.set(priorProxy);
        http.stop(0);
        workers.shutdownNow();
        AvailableSites.LLM_SITES.remove(id, site);
    }
}
