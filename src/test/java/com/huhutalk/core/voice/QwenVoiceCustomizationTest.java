package com.huhutalk.core.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 本地 loopback 下的音色指定合成与音色设计/克隆 HTTP 契约测试。不使用真实 key、
 * 不访问云端，也不下载用户提供的克隆样本 URL。
 */
public class QwenVoiceCustomizationTest {

    private static final String TEST_KEY = "test-key-not-real";
    private static final byte[] MP3 = {'I', 'D', '3', 4, 0, 0, 0, 0, 0, 0};
    private static final String PREVIEW_TEXT = "这是一段足够长的音色预览文本，用于本地协议测试。";

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String base;
    private volatile String synthesisMode = "ok";
    private volatile String creationMode = "ok";

    private final AtomicReference<String> synthesisBody = new AtomicReference<>();
    private final AtomicReference<String> synthesisAuthorization = new AtomicReference<>();
    private final AtomicReference<String> creationBody = new AtomicReference<>();
    private final AtomicReference<String> creationAuthorization = new AtomicReference<>();
    private final AtomicInteger synthesisRequests = new AtomicInteger();
    private final AtomicInteger creationRequests = new AtomicInteger();
    private final AtomicInteger sampleRequests = new AtomicInteger();
    private final CountDownLatch creationBodyClosed = new CountDownLatch(1);

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "voice-custom-test-http");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(serverExecutor);
        server.createContext("/tts", this::handleSynthesis);
        server.createContext("/audio", this::handleAudio);
        server.createContext(QwenTtsClient.CUSTOMIZATION_PATH, this::handleCreation);
        server.createContext("/sample-audio", this::handleSample);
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
        synthesisAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        synthesisBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        if (synthesisMode.equals("http500")) {
            respond(exchange, 500, "{\"code\":\"InvalidParameter\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        respond(exchange, 200,
                ("{\"output\":{\"audio\":{\"url\":\"" + base + "/audio\"}}}")
                        .getBytes(StandardCharsets.UTF_8));
    }

    private void handleAudio(HttpExchange exchange) throws IOException {
        respond(exchange, 200, MP3);
    }

    private void handleSample(HttpExchange exchange) throws IOException {
        sampleRequests.incrementAndGet();
        respond(exchange, 200, MP3);
    }

    private void handleCreation(HttpExchange exchange) throws IOException {
        creationRequests.incrementAndGet();
        creationAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        creationBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String mode = creationMode;
        if (mode.equals("stall")) {
            stall(exchange);
            return;
        }
        if (mode.equals("http500")) {
            respond(exchange, 500, "{\"code\":\"InvalidApiKey\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        respond(exchange, 200, creationResponse(mode).getBytes(StandardCharsets.UTF_8));
    }

    private String creationResponse(String mode) {
        String preview = "\"preview_audio\":{\"data\":\""
                + Base64.getEncoder().encodeToString(MP3)
                + "\",\"format\":\"mp3\",\"sample_rate\":24000}";
        return switch (mode) {
            case "badid" -> "{\"output\":{\"voice_id\":\"bad id!\",\"target_model\":\""
                    + QwenTtsClient.MODEL + "\"}}";
            case "targetMismatch" -> "{\"output\":{\"voice_id\":\"designed_voice_01\",\"target_model\":\"other-model\"}}";
            case "badPreview" -> "{\"output\":{\"voice_id\":\"designed_voice_01\",\"target_model\":\""
                    + QwenTtsClient.MODEL + "\",\"preview_audio\":{\"data\":\""
                    + Base64.getEncoder().encodeToString("not-mp3".getBytes(StandardCharsets.UTF_8))
                    + "\",\"format\":\"mp3\",\"sample_rate\":24000}}}";
            case "noPreview" -> "{\"output\":{\"voice_id\":\"designed_voice_01\",\"target_model\":\""
                    + QwenTtsClient.MODEL + "\"}}";
            default -> "{\"output\":{\"voice_id\":\"designed_voice_01\",\"target_model\":\""
                    + QwenTtsClient.MODEL + "\"," + preview + "}}";
        };
    }

    private void stall(HttpExchange exchange) {
        try {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().flush();
            sleep(700L);
            byte[] chunk = new byte[8192];
            for (int i = 0; i < 8; i++) {
                exchange.getResponseBody().write(chunk);
                exchange.getResponseBody().flush();
            }
            exchange.getResponseBody().close();
        } catch (IOException exception) {
            creationBodyClosed.countDown();
        } finally {
            exchange.close();
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static void respond(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        }
        exchange.close();
    }

    private QwenTtsClient client() {
        return client(QwenTtsClient.REQUEST_TIMEOUT, Duration.ofSeconds(5));
    }

    private QwenTtsClient client(Duration timeout, Duration totalBudget) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new QwenTtsClient(httpClient, URI.create(base + "/tts"),
                QwenTtsClient.loopbackTestPolicy(),
                () -> BailianVoiceCredentials.forTesting(TEST_KEY),
                timeout, totalBudget);
    }

    private QwenTtsClient clientWithSupplier(java.util.function.Supplier<BailianVoiceCredentials> supplier) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new QwenTtsClient(httpClient, URI.create(base + "/tts"),
                QwenTtsClient.loopbackTestPolicy(), supplier);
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

    private static VoiceException expectThrows(Runnable runnable) {
        try {
            runnable.run();
            fail("expected VoiceException");
            return null;
        } catch (VoiceException exception) {
            return exception;
        }
    }

    @Test
    public void synthesizeUsesPerRequestVoiceAndKeepsDefaultCompatibility() throws Exception {
        QwenTtsClient client = client();

        client.synthesize("你好", "custom_voice-1").get(5, TimeUnit.SECONDS);
        JsonObject custom = JsonParser.parseString(synthesisBody.get()).getAsJsonObject();
        assertEquals(QwenTtsClient.MODEL, custom.get("model").getAsString());
        assertEquals("custom_voice-1", custom.getAsJsonObject("input").get("voice").getAsString());
        assertEquals("Bearer " + TEST_KEY, synthesisAuthorization.get());

        client.synthesize("默认音色").get(5, TimeUnit.SECONDS);
        JsonObject legacy = JsonParser.parseString(synthesisBody.get()).getAsJsonObject();
        assertEquals(QwenTtsClient.VOICE, legacy.getAsJsonObject("input").get("voice").getAsString());
        assertEquals("longanhuan_v3.1", legacy.getAsJsonObject("input").get("voice").getAsString());
    }

    @Test
    public void invalidVoiceIdsFailBeforeAnyRequest() {
        QwenTtsClient client = client();
        int before = synthesisRequests.get();
        expectFailure(client.synthesize("你好", null), VoiceException.Code.VALIDATION);
        expectFailure(client.synthesize("你好", ""), VoiceException.Code.VALIDATION);
        expectFailure(client.synthesize("你好", "bad voice"), VoiceException.Code.VALIDATION);
        expectFailure(client.synthesize("你好", "-leading"), VoiceException.Code.VALIDATION);
        expectFailure(client.synthesize("你好", "x".repeat(257)), VoiceException.Code.VALIDATION);
        assertEquals("invalid voice ids must not hit HTTP", before, synthesisRequests.get());
    }

    @Test
    public void designedVoiceBodyMatchesEnrollmentProtocol() throws Exception {
        QwenTtsClient.VoiceCreation creation = client()
                .createDesignedVoice("p1", "温柔女声，语速稍慢", PREVIEW_TEXT)
                .get(5, TimeUnit.SECONDS);

        assertEquals("designed_voice_01", creation.voiceId());
        assertEquals(QwenTtsClient.MODEL, creation.targetModel());
        assertTrue(creation.previewAvailable());
        assertArrayEquals(MP3, creation.previewMp3());
        assertEquals("Bearer " + TEST_KEY, creationAuthorization.get());

        JsonObject body = JsonParser.parseString(creationBody.get()).getAsJsonObject();
        assertEquals("voice-enrollment", body.get("model").getAsString());
        JsonObject input = body.getAsJsonObject("input");
        assertEquals("create_voice", input.get("action").getAsString());
        assertEquals(QwenTtsClient.MODEL, input.get("target_model").getAsString());
        assertEquals("p1", input.get("prefix").getAsString());
        assertEquals("温柔女声，语速稍慢", input.get("voice_prompt").getAsString());
        assertEquals(PREVIEW_TEXT, input.get("preview_text").getAsString());
        assertFalse(input.has("audio"));

        JsonObject parameters = body.getAsJsonObject("parameters");
        assertEquals(24000, parameters.get("sample_rate").getAsInt());
        assertEquals("mp3", parameters.get("response_format").getAsString());

        byte[] copy = creation.previewMp3();
        copy[0] = 'X';
        assertEquals("preview must be defensively copied", 'I', creation.previewMp3()[0]);
    }

    @Test
    public void clonedVoiceAcceptsHttpsUrlWithoutFetchingItAndDataUri() throws Exception {
        QwenTtsClient client = client();
        // 克隆样本 URL 只允许标准 443；本测试确认客户端不会把它当下载请求发出。
        String httpsUrl = "https://127.0.0.1/sample-audio";

        QwenTtsClient.VoiceCreation byUrl = client.createClonedVoice("clonea", httpsUrl)
                .get(5, TimeUnit.SECONDS);
        assertEquals("designed_voice_01", byUrl.voiceId());
        assertEquals(httpsUrl, JsonParser.parseString(creationBody.get())
                .getAsJsonObject().getAsJsonObject("input").get("audio").getAsString());
        assertEquals("sample URL must not be fetched locally", 0, sampleRequests.get());

        String dataUri = "data:audio/wav;base64,"
                + Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4});
        client.createClonedVoice("cloneb", dataUri).get(5, TimeUnit.SECONDS);
        JsonObject input = JsonParser.parseString(creationBody.get())
                .getAsJsonObject().getAsJsonObject("input");
        assertEquals(dataUri, input.get("audio").getAsString());
        assertEquals("create_voice", input.get("action").getAsString());
        assertEquals(QwenTtsClient.MODEL, input.get("target_model").getAsString());
        assertEquals("cloneb", input.get("prefix").getAsString());
        assertEquals(0, sampleRequests.get());
    }

    @Test
    public void audioSourceBoundsAndUnsafeUrlsAreRejected() {
        String twoMiB = "data:audio/mpeg;base64,"
                + Base64.getEncoder().encodeToString(new byte[QwenTtsClient.MAX_AUDIO_BYTES]);
        assertEquals(twoMiB, QwenTtsClient.validateAudioSource(twoMiB));

        String tooLarge = "data:audio/wav;base64,"
                + Base64.getEncoder().encodeToString(new byte[QwenTtsClient.MAX_AUDIO_BYTES + 1]);
        assertEquals(VoiceException.Code.AUDIO_TOO_LARGE,
                expectThrows(() -> QwenTtsClient.validateAudioSource(tooLarge)).code());

        String[] rejected = {
                "data:audio/ogg;base64,AAAA",
                "data:text/plain;base64,AAAA",
                "http://example.com/sample.wav",
                "https://user:pass@example.com/sample.wav",
                "https://example.com/sample.wav#fragment",
                "https://example.com:8443/sample.wav",
                "not a url"
        };
        for (String source : rejected) {
            assertEquals("source=" + source, VoiceException.Code.VALIDATION,
                    expectThrows(() -> QwenTtsClient.validateAudioSource(source)).code());
        }
        assertEquals(VoiceException.Code.VALIDATION,
                expectThrows(() -> QwenTtsClient.validateAudioSource(null)).code());
    }

    @Test
    public void invalidIdOrTargetModelFailsButBadPreviewKeepsCreatedId() throws Exception {
        creationMode = "badid";
        expectFailure(client().createDesignedVoice("p1", "prompt", PREVIEW_TEXT),
                VoiceException.Code.PARSE);

        creationMode = "targetMismatch";
        expectFailure(client().createDesignedVoice("p1", "prompt", PREVIEW_TEXT),
                VoiceException.Code.PARSE);

        creationMode = "badPreview";
        QwenTtsClient.VoiceCreation badPreview = client()
                .createDesignedVoice("p1", "prompt", PREVIEW_TEXT)
                .get(5, TimeUnit.SECONDS);
        assertEquals("designed_voice_01", badPreview.voiceId());
        assertFalse(badPreview.previewAvailable());
        assertEquals(0, badPreview.previewMp3().length);

        creationMode = "noPreview";
        QwenTtsClient.VoiceCreation noPreview = client()
                .createDesignedVoice("p1", "prompt", PREVIEW_TEXT)
                .get(5, TimeUnit.SECONDS);
        assertEquals("designed_voice_01", noPreview.voiceId());
        assertFalse(noPreview.previewAvailable());
    }

    @Test
    public void creationTimeoutAndCancellationReleasePermits() throws Exception {
        creationMode = "stall";
        QwenTtsClient timingOut = client(Duration.ofMillis(150), Duration.ofSeconds(3));
        expectFailure(timingOut.createDesignedVoice("p1", "prompt", PREVIEW_TEXT),
                VoiceException.Code.TIMEOUT);
        assertTrue("stalled creation body must be closed",
                creationBodyClosed.await(2, TimeUnit.SECONDS));

        creationMode = "ok";
        assertEquals("designed_voice_01", timingOut
                .createDesignedVoice("p1", "prompt", PREVIEW_TEXT)
                .get(2, TimeUnit.SECONDS).voiceId());

        creationMode = "stall";
        QwenTtsClient cancellable = client(Duration.ofSeconds(5), Duration.ofSeconds(10));
        int before = creationRequests.get();
        CompletableFuture<QwenTtsClient.VoiceCreation> pending = cancellable
                .createDesignedVoice("p1", "prompt", PREVIEW_TEXT);
        waitForRequests(before + 1);
        assertFalse(pending.isDone());
        assertTrue(pending.cancel(true));
        assertTrue(pending.isCancelled());

        creationMode = "ok";
        assertEquals("designed_voice_01", cancellable
                .createDesignedVoice("p1", "prompt", PREVIEW_TEXT)
                .get(2, TimeUnit.SECONDS).voiceId());
    }

    @Test
    public void credentialAndHttpFailuresStaySafe() {
        int before = creationRequests.get();
        QwenTtsClient throwing = clientWithSupplier(() -> {
            throw new IllegalStateException("leaked-secret " + TEST_KEY);
        });
        VoiceException supplierFailure = expectFailure(
                throwing.createDesignedVoice("p1", "prompt", PREVIEW_TEXT),
                VoiceException.Code.NO_CREDENTIALS);
        assertFalse(supplierFailure.getMessage().contains(TEST_KEY));
        assertEquals("credential failure must not hit HTTP", before, creationRequests.get());

        QwenTtsClient empty = clientWithSupplier(() -> BailianVoiceCredentials.forTesting(""));
        expectFailure(empty.synthesize("你好"), VoiceException.Code.NO_CREDENTIALS);
        expectFailure(empty.createClonedVoice("p1", "https://example.com/a.wav"),
                VoiceException.Code.NO_CREDENTIALS);

        creationMode = "http500";
        expectFailure(client().createDesignedVoice("p1", "prompt", PREVIEW_TEXT),
                VoiceException.Code.HTTP);
    }

    private void waitForRequests(int expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (creationRequests.get() < expected && System.nanoTime() < deadline) {
            sleep(10L);
        }
        assertTrue("creation request must reach local server", creationRequests.get() >= expected);
    }
}
