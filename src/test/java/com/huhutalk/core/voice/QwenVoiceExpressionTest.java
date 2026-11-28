package com.huhutalk.core.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.voice.VoiceIds;
import com.mojang.serialization.JsonOps;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Qwen TTS 的 input.instruction HTTP 契约：真实 loopback 捕获、空字段缺省、
 * 并发不串指令、标签逐字保留与调用线程校验。
 */
public class QwenVoiceExpressionTest {

    private static final String TEST_KEY = "test-key-not-real";
    private static final String PLUS_ID =
            "qwen-audio-3.0-tts-plus-bailian-8895f2525a7846d993dc986612b749d1";
    private static final String COSY_ID =
            "cosyvoice-v3.5-plus-bailian-f3f0715ee09b47d29111491c0e6cae79";
    private static final byte[] MP3 = {'I', 'D', '3', 4, 0, 0, 0, 0, 0, 0};

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String base;
    private final AtomicInteger synthesisRequests = new AtomicInteger();
    private final List<String> synthesisBodies =
            Collections.synchronizedList(new ArrayList<>());
    private final AtomicBoolean pairMode = new AtomicBoolean(false);
    private final CountDownLatch pairArrived = new CountDownLatch(2);

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "voice-expression-test-http");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(serverExecutor);
        server.createContext("/tts", this::handleSynthesis);
        server.createContext("/audio", this::handleAudio);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @After
    public void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            try {
                serverExecutor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void handleSynthesis(HttpExchange exchange) throws IOException {
        synthesisRequests.incrementAndGet();
        synthesisBodies.add(new String(exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8));
        if (pairMode.get()) {
            pairArrived.countDown();
            try {
                pairArrived.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        respond(exchange, 200,
                ("{\"output\":{\"audio\":{\"url\":\"" + base + "/audio\"}}}")
                        .getBytes(StandardCharsets.UTF_8));
    }

    private void handleAudio(HttpExchange exchange) throws IOException {
        respond(exchange, 200, MP3);
    }

    private static void respond(HttpExchange exchange, int status, byte[] body)
            throws IOException {
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
        exchange.close();
    }

    private QwenTtsClient client() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new QwenTtsClient(httpClient, URI.create(base + "/tts"),
                QwenTtsClient.loopbackTestPolicy(),
                () -> BailianVoiceCredentials.forTesting(TEST_KEY),
                QwenTtsClient.REQUEST_TIMEOUT, Duration.ofSeconds(5));
    }

    private JsonObject lastBody() {
        String body;
        synchronized (synthesisBodies) {
            body = synthesisBodies.get(synthesisBodies.size() - 1);
        }
        return JsonParser.parseString(body).getAsJsonObject();
    }

    private JsonObject lastInput() {
        return lastBody().getAsJsonObject("input");
    }

    private static VoiceException expectFailure(CompletableFuture<?> future,
                                                VoiceException.Code expected) {
        try {
            future.get(5, TimeUnit.SECONDS);
            fail("expected VoiceException " + expected);
            return null;
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            assertTrue("unexpected cause: " + cause, cause instanceof VoiceException);
            VoiceException voice = (VoiceException) cause;
            assertEquals("unexpected code: " + voice.getMessage(), expected, voice.code());
            return voice;
        } catch (Exception exception) {
            throw new AssertionError("unexpected exception", exception);
        }
    }

    @Test
    public void flashSendsRateAndInstructionAndStripsDisabledTags() throws Exception {
        String text = "[asmr]主人，[whispers]晚安。[empathetic][未知物品]还在桌上。";
        client().synthesize(text, "voice-1", "用中文轻声安慰主人，语速稍慢")
                .get(5, TimeUnit.SECONDS);

        JsonObject input = lastInput();
        assertEquals("主人，晚安。[empathetic][未知物品]还在桌上。", input.get("text").getAsString());
        assertEquals(1.1, input.get("rate").getAsDouble(), 0.0);
        assertEquals("用中文轻声安慰主人，语速稍慢",
                input.get("instruction").getAsString());
        assertEquals("voice-1", input.get("voice").getAsString());
        assertFalse("instruction must live under input, not parameters",
                JsonParser.parseString(synthesisBodies.get(0))
                        .getAsJsonObject().has("parameters"));
    }

    @Test
    public void emptyInstructionOmitsFieldForLegacyOverloads() throws Exception {
        QwenTtsClient client = client();
        client.synthesize("旧调用", "voice-1").get(5, TimeUnit.SECONDS);
        assertFalse(lastInput().has("instruction"));

        client.synthesize("空白指令", "voice-1", "   ").get(5, TimeUnit.SECONDS);
        assertFalse(lastInput().has("instruction"));

        client.synthesize("默认音色旧调用").get(5, TimeUnit.SECONDS);
        assertFalse(lastInput().has("instruction"));
        assertEquals(QwenTtsClient.VOICE, lastInput().get("voice").getAsString());
        assertEquals(QwenTtsClient.MODEL, lastBody().get("model").getAsString());
    }

    @Test
    public void modelPrefixMatchingRequiresSeparator() {
        assertEquals(VoiceIds.MODEL, VoiceIds.modelForVoice("longanhuan_v3.1"));
        assertEquals(VoiceIds.MODEL, VoiceIds.modelForVoice(null));
        assertEquals(VoiceIds.PLUS_MODEL, VoiceIds.modelForVoice(PLUS_ID));
        assertEquals(VoiceIds.PLUS_MODEL,
                VoiceIds.modelForVoice("qwen-audio-3.0-tts-plus-other-voice"));
        assertEquals(VoiceIds.COSYVOICE_MODEL, VoiceIds.modelForVoice(COSY_ID));
        assertEquals(VoiceIds.COSYVOICE_MODEL,
                VoiceIds.modelForVoice("cosyvoice-v3.5-plus_some-voice"));
        // 近似前缀不是匹配：模型名后必须紧跟分隔符。
        assertEquals(VoiceIds.MODEL,
                VoiceIds.modelForVoice("qwen-audio-3.0-tts-plusx-bailian-abc"));
        assertEquals(VoiceIds.MODEL,
                VoiceIds.modelForVoice("cosyvoice-v3.5-plus2-bailian-abc"));
        assertEquals(VoiceIds.MODEL, VoiceIds.modelForVoice("cosyvoice-v3.5-plu"));
    }

    @Test
    public void plusVoiceSendsRateAndKeepsSupportedTagsAndInstruction() throws Exception {
        String text = "[ Whisper ]主人，[ASMR]晚安。[giggles][未知物品]还在桌上。";
        client().synthesize(text, PLUS_ID, "用中文轻声安慰主人，语速稍慢")
                .get(5, TimeUnit.SECONDS);

        JsonObject body = lastBody();
        assertEquals(VoiceIds.PLUS_MODEL, body.get("model").getAsString());
        JsonObject input = body.getAsJsonObject("input");
        assertEquals("主人，晚安。[giggles][未知物品]还在桌上。", input.get("text").getAsString());
        assertEquals(1.1, input.get("rate").getAsDouble(), 0.0);
        assertEquals(PLUS_ID, input.get("voice").getAsString());
        assertEquals("用中文轻声安慰主人，语速稍慢",
                input.get("instruction").getAsString());
    }

    @Test
    public void cosyVoiceUsesExactModelAndStripsOnlyKnownQwenTags() throws Exception {
        String text = "[sad][whispers]主人，晚安。[未知物品]还在桌上。[sighing]";
        client().synthesize(text, COSY_ID, "用中文轻声安慰主人，语速稍慢")
                .get(5, TimeUnit.SECONDS);

        JsonObject body = lastBody();
        assertEquals(VoiceIds.COSYVOICE_MODEL, body.get("model").getAsString());
        JsonObject input = body.getAsJsonObject("input");
        assertEquals("主人，晚安。[未知物品]还在桌上。", input.get("text").getAsString());
        assertEquals(COSY_ID, input.get("voice").getAsString());
        assertEquals(1.1, input.get("rate").getAsDouble(), 0.0);
        assertEquals("用中文轻声安慰主人，语速稍慢",
                input.get("instruction").getAsString());
    }

    @Test
    public void cosyPureTagTextStillFailsTextValidationBeforeHttp() {
        int before = synthesisRequests.get();
        expectFailure(client().synthesize("[sad][sighing]", COSY_ID, ""),
                VoiceException.Code.TEXT_EMPTY);
        assertEquals("pure tag text must not hit HTTP", before, synthesisRequests.get());
    }

    @Test
    public void cosyInstructionIsCodePointSafeAndCjkDoubleWeighted() throws Exception {
        QwenTtsClient client = client();

        client.synthesize("晚安", COSY_ID, "温".repeat(60)).get(5, TimeUnit.SECONDS);
        assertEquals("温".repeat(50), lastInput().get("instruction").getAsString());

        client.synthesize("晚安", COSY_ID, "😀".repeat(150)).get(5, TimeUnit.SECONDS);
        assertEquals("😀".repeat(100), lastInput().get("instruction").getAsString());

        client.synthesize("晚安", COSY_ID, "   ").get(5, TimeUnit.SECONDS);
        assertFalse(lastInput().has("instruction"));
    }

    @Test
    public void concurrentRequestsKeepTheirOwnInstruction() throws Exception {
        pairMode.set(true);
        QwenTtsClient client = client();
        CompletableFuture<QwenTtsClient.VoiceSynthesis> first =
                client.synthesize("第一句", "voice-1", "第一指令");
        CompletableFuture<QwenTtsClient.VoiceSynthesis> second =
                client.synthesize("第二句", "voice-1", "第二指令");

        first.get(5, TimeUnit.SECONDS);
        second.get(5, TimeUnit.SECONDS);
        assertTrue(pairArrived.await(1, TimeUnit.SECONDS));

        List<String> bodies;
        synchronized (synthesisBodies) {
            bodies = new ArrayList<>(synthesisBodies);
        }
        assertEquals(2, bodies.size());
        for (String body : bodies) {
            JsonObject input = JsonParser.parseString(body).getAsJsonObject()
                    .getAsJsonObject("input");
            String text = input.get("text").getAsString();
            String instruction = input.get("instruction").getAsString();
            if (text.equals("第一句")) {
                assertEquals("第一指令", instruction);
            } else {
                assertEquals("第二句", text);
                assertEquals("第二指令", instruction);
            }
        }
    }

    @Test
    public void invalidInstructionFailsBeforeHttpAndFinalBoundIsAccepted() throws Exception {
        QwenTtsClient client = client();
        int before = synthesisRequests.get();

        expectFailure(client.synthesize("你好", "voice-1",
                "x".repeat(1101)), VoiceException.Code.VALIDATION);
        expectFailure(client.synthesize("你好", "voice-1", "a\u0000b"),
                VoiceException.Code.VALIDATION);
        expectFailure(client.synthesize("你好", "voice-1", "a\u0001b"),
                VoiceException.Code.VALIDATION);
        assertEquals("invalid instruction must not hit HTTP", before,
                synthesisRequests.get());

        // 组合后的最终指令允许超过单字段 500，最多 1100。
        String composed = "x".repeat(1000);
        client.synthesize("组合", "voice-1", composed).get(5, TimeUnit.SECONDS);
        assertEquals(composed, lastInput().get("instruction").getAsString());

        String boundary = "x".repeat(1100);
        client.synthesize("边界", "voice-1", boundary).get(5, TimeUnit.SECONDS);
        assertEquals(boundary, lastInput().get("instruction").getAsString());
    }

    @Test
    public void legacySingleFieldToolDecodeDefaultsInstructionEmpty() {
        SendVoiceTool tool = new SendVoiceTool();
        JsonObject legacy = new JsonObject();
        legacy.addProperty("text", "主人，晚安。");
        SendVoiceTool.Result legacyResult = tool.codec().parse(JsonOps.INSTANCE, legacy)
                .result().orElseThrow();
        assertEquals("主人，晚安。", legacyResult.text());
        assertEquals("", legacyResult.instruction());

        JsonObject withInstruction = new JsonObject();
        withInstruction.addProperty("text", "[whispers] 主人，晚安。");
        withInstruction.addProperty("instruction", "用中文轻声安慰主人，语速稍慢");
        SendVoiceTool.Result parsed = tool.codec().parse(JsonOps.INSTANCE, withInstruction)
                .result().orElseThrow();
        assertEquals("[whispers] 主人，晚安。", parsed.text());
        assertEquals("用中文轻声安慰主人，语速稍慢", parsed.instruction());
        assertEquals("", new SendVoiceTool.Result("旧构造").instruction());
    }
}
