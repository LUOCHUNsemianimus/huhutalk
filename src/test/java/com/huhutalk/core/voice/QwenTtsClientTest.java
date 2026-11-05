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
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
 * 本地假 HTTP server 下的 Qwen TTS 协议/错误/资源释放测试。不使用任何真实 key
 * 或云端地址。
 */
public class QwenTtsClientTest {

    private static final String TEST_KEY = "test-key-not-real";
    private static final byte[] MP3 = {'I', 'D', '3', 4, 0, 0, 0, 0, 0, 0};
    private static final String OSS_HOST = QwenTtsClient.OFFICIAL_OSS_HOST;
    private static final String FAKE_SECRET = "sk-FAKE-SECRET-0123456789";
    private static final String FAKE_SIGNED_URL = "https://" + OSS_HOST
            + "/audio/mp3?Expires=999&Signature=FAKE-SIGNATURE";

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String base;
    private volatile String synthesisMode = "ok";
    private volatile String downloadMode = "ok";
    private final AtomicReference<String> synthesisAuthorization = new AtomicReference<>();
    private final AtomicReference<String> downloadAuthorization = new AtomicReference<>();
    private final AtomicReference<String> synthesisBody = new AtomicReference<>();
    private final AtomicInteger downloadRequests = new AtomicInteger();
    private final CountDownLatch synthesisBodyClosed = new CountDownLatch(1);
    private final CountDownLatch downloadBodyClosed = new CountDownLatch(1);
    private final CountDownLatch twoStallsEntered = new CountDownLatch(2);
    private final CountDownLatch twoStallBodiesClosed = new CountDownLatch(2);

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "voice-test-http");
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
        synthesisAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        synthesisBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String mode = synthesisMode;
        if (mode.equals("stall")) {
            twoStallsEntered.countDown();
            stall(exchange, synthesisBodyClosed, twoStallBodiesClosed);
            return;
        }
        if (mode.equals("slow")) {
            sleep(1_000L);
        }
        if (mode.equals("http500")) {
            respond(exchange, 500, "{\"code\":\"InvalidParameter\",\"message\":\"SECRET_RESPONSE_BODY\"}"
                    .getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (mode.equals("http500SecretCode")) {
            respond(exchange, 500, ("{\"code\":\"" + FAKE_SECRET + "\"}")
                    .getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (mode.equals("leakyBadJson")) {
            respond(exchange, 200, ("not-json " + FAKE_SECRET + " " + FAKE_SIGNED_URL)
                    .getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (mode.equals("leakyBadUri")) {
            String badUrl = "https://" + OSS_HOST + "/x.mp3?Expires=1&Signature="
                    + FAKE_SECRET + " bad";
            respond(exchange, 200,
                    ("{\"output\":{\"audio\":{\"url\":\"" + badUrl + "\"}}}")
                            .getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (mode.equals("badjson")) {
            respond(exchange, 200, "not-json".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (mode.equals("bigjson")) {
            respond(exchange, 200, new byte[QwenTtsClient.MAX_JSON_BYTES + 1]);
            return;
        }
        if (mode.equals("emptyurl")) {
            respond(exchange, 200, "{\"output\":{\"audio\":{\"url\":\"\"}}}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (mode.equals("redirect")) {
            exchange.getResponseHeaders().add("Location", base + "/audio");
            respond(exchange, 302, new byte[0]);
            return;
        }
        String json = "{\"output\":{\"audio\":{\"url\":\"" + base + "/audio\"}}}";
        respond(exchange, 200, json.getBytes(StandardCharsets.UTF_8));
    }

    private void handleAudio(HttpExchange exchange) throws IOException {
        downloadAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        downloadRequests.incrementAndGet();
        String mode = downloadMode;
        if (mode.equals("stall")) {
            stall(exchange, downloadBodyClosed, twoStallBodiesClosed);
            return;
        }
        try {
            if (mode.equals("empty")) {
                respond(exchange, 200, new byte[0]);
            } else if (mode.equals("big")) {
                respond(exchange, 200, new byte[QwenTtsClient.MAX_AUDIO_BYTES + 1]);
            } else if (mode.equals("bad")) {
                respond(exchange, 200, "definitely-not-mp3".getBytes(StandardCharsets.UTF_8));
            } else if (mode.equals("http500")) {
                respond(exchange, 500, "download failed".getBytes(StandardCharsets.UTF_8));
            } else {
                respond(exchange, 200, MP3);
            }
        } catch (IOException ignored) {
            // 客户端在超限/超时时提前关闭连接，服务端写入可能失败。
        }
    }

    /** 发出响应头后不结束 body；客户端超时/取消断开连接后，写入应当失败。 */
    private static void stall(HttpExchange exchange, CountDownLatch closed,
                              CountDownLatch allClosed) {
        boolean observedClose = false;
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
            observedClose = true;
            closed.countDown();
        } finally {
            if (observedClose) {
                allClosed.countDown();
            }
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
        return client(QwenTtsClient.loopbackTestPolicy(), QwenTtsClient.REQUEST_TIMEOUT, Duration.ofSeconds(5));
    }

    private QwenTtsClient client(QwenTtsClient.VoiceDownloadPolicy policy, Duration timeout) {
        return client(policy, timeout, Duration.ofSeconds(5));
    }

    private QwenTtsClient client(QwenTtsClient.VoiceDownloadPolicy policy, Duration timeout,
                                 Duration totalBudget) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new QwenTtsClient(httpClient, URI.create(base + "/tts"), policy,
                () -> BailianVoiceCredentials.forTesting(TEST_KEY),
                timeout, totalBudget);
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
    public void sendsExpectedProtocolAndDownloadsWithoutAuthorization() throws Exception {
        QwenTtsClient.VoiceSynthesis synthesis = client().synthesize("主人，今天也辛苦了。")
                .get(5, TimeUnit.SECONDS);

        assertArrayEquals(MP3, synthesis.mp3());
        assertEquals("audio/mpeg", synthesis.mimeType());
        assertEquals("mp3", synthesis.codec());
        assertEquals(24000, synthesis.sampleRate());

        assertEquals("Bearer " + TEST_KEY, synthesisAuthorization.get());
        JsonObject body = JsonParser.parseString(synthesisBody.get()).getAsJsonObject();
        assertEquals("qwen-audio-3.1-tts-flash", body.get("model").getAsString());
        JsonObject input = body.getAsJsonObject("input");
        assertEquals("longanhuan_v3.1", input.get("voice").getAsString());
        assertEquals("mp3", input.get("format").getAsString());
        assertEquals(24000, input.get("sample_rate").getAsInt());
        assertEquals("主人，今天也辛苦了。", input.get("text").getAsString());

        // 下载请求不得泄露 Bearer 或站点 header。
        assertNull("download must not carry Authorization", downloadAuthorization.get());
    }

    @Test
    public void emptyBlankAndTooLongTextFailBeforeAnyRequest() {
        expectFailure(client().synthesize(""), VoiceException.Code.TEXT_EMPTY);
        expectFailure(client().synthesize("   "), VoiceException.Code.TEXT_EMPTY);
        expectFailure(client().synthesize(null), VoiceException.Code.TEXT_EMPTY);
        expectFailure(client().synthesize("x".repeat(QwenTtsClient.MAX_TEXT_CHARS + 1)),
                VoiceException.Code.TEXT_TOO_LONG);
        assertNull("synthesis must not be sent", synthesisAuthorization.get());
    }

    @Test
    public void missingCredentialFailsExplicitly() {
        HttpClient httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER).build();
        QwenTtsClient client = new QwenTtsClient(httpClient, URI.create(base + "/tts"),
                QwenTtsClient.loopbackTestPolicy(),
                () -> BailianVoiceCredentials.forTesting(""));
        expectFailure(client.synthesize("你好"), VoiceException.Code.NO_CREDENTIALS);
        assertNull(synthesisAuthorization.get());
    }

    @Test
    public void httpErrorIsReportedWithoutRawBodyOrSecret() {
        synthesisMode = "http500";
        VoiceException exception = expectFailure(client().synthesize("你好"), VoiceException.Code.HTTP);
        assertTrue(exception.getMessage().contains("500"));
        assertTrue(exception.getMessage().contains("InvalidParameter"));
        assertFalse("raw body must not be exposed", exception.getMessage().contains("SECRET_RESPONSE_BODY"));
        assertFalse(exception.getMessage().contains(TEST_KEY));
    }

    @Test
    public void publicExceptionChainNeverLeaksSecretOrSignedUrl() {
        synthesisMode = "leakyBadJson";
        VoiceException badJson = expectFailure(client().synthesize("你好"), VoiceException.Code.PARSE);
        assertNoLeak(badJson, FAKE_SECRET, FAKE_SIGNED_URL);

        synthesisMode = "leakyBadUri";
        VoiceException badUri = expectFailure(client().synthesize("你好"), VoiceException.Code.PARSE);
        assertNoLeak(badUri, FAKE_SECRET, FAKE_SIGNED_URL);

        // 原始 code 字符集合法且恰好等于 key，也不得回显；白名单外只显示 unknown。
        synthesisMode = "http500SecretCode";
        VoiceException secretCode = expectFailure(client().synthesize("你好"), VoiceException.Code.HTTP);
        assertTrue(secretCode.getMessage().contains("500"));
        assertNoLeak(secretCode, FAKE_SECRET, FAKE_SIGNED_URL);

        HttpClient httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER).build();
        QwenTtsClient supplierClient = new QwenTtsClient(httpClient, URI.create(base + "/tts"),
                QwenTtsClient.loopbackTestPolicy(), () -> {
                    throw new IllegalStateException(
                            "cannot resolve " + FAKE_SECRET + " via " + FAKE_SIGNED_URL);
                });
        VoiceException supplierFailure = expectFailure(
                supplierClient.synthesize("你好"), VoiceException.Code.NO_CREDENTIALS);
        assertNoLeak(supplierFailure, FAKE_SECRET, FAKE_SIGNED_URL);
    }

    @Test
    public void malformedJsonAndMissingUrlAreReported() {
        synthesisMode = "badjson";
        expectFailure(client().synthesize("你好"), VoiceException.Code.PARSE);
        synthesisMode = "emptyurl";
        expectFailure(client().synthesize("你好"), VoiceException.Code.PARSE);
    }

    @Test
    public void oversizedJsonIsRejected() {
        synthesisMode = "bigjson";
        expectFailure(client().synthesize("你好"), VoiceException.Code.PARSE);
    }

    @Test
    public void audioErrorsAreExplicit() {
        downloadMode = "empty";
        expectFailure(client().synthesize("你好"), VoiceException.Code.AUDIO_EMPTY);
        downloadMode = "bad";
        expectFailure(client().synthesize("你好"), VoiceException.Code.AUDIO_INVALID);
        downloadMode = "big";
        expectFailure(client().synthesize("你好"), VoiceException.Code.AUDIO_TOO_LARGE);
        downloadMode = "http500";
        expectFailure(client().synthesize("你好"), VoiceException.Code.HTTP);
    }

    @Test
    public void downloadRedirectIsNotFollowed() {
        synthesisMode = "redirect";
        expectFailure(client().synthesize("你好"), VoiceException.Code.HTTP);
        assertNull("redirect target must not be requested", downloadAuthorization.get());
    }

    @Test
    public void requestTimeoutIsExplicit() {
        synthesisMode = "slow";
        QwenTtsClient client = client(QwenTtsClient.loopbackTestPolicy(), Duration.ofMillis(150));
        expectFailure(client.synthesize("你好"), VoiceException.Code.TIMEOUT);
    }

    @Test
    public void stalledSynthesisBodyIsCancelledAndPermitReleased() throws Exception {
        synthesisMode = "stall";
        QwenTtsClient client = client(QwenTtsClient.loopbackTestPolicy(),
                Duration.ofMillis(150), Duration.ofSeconds(3));
        expectFailure(client.synthesize("你好"), VoiceException.Code.TIMEOUT);
        assertTrue("synthesis body must be closed", synthesisBodyClosed.await(2, TimeUnit.SECONDS));

        // 同一个 client 的超时任务释放后，正常请求仍可完成。
        synthesisMode = "ok";
        assertArrayEquals(MP3, client.synthesize("你好").get(2, TimeUnit.SECONDS).mp3());
    }

    @Test
    public void stalledDownloadBodyIsCancelledAndPermitReleased() throws Exception {
        downloadMode = "stall";
        QwenTtsClient client = client(QwenTtsClient.loopbackTestPolicy(),
                Duration.ofMillis(150), Duration.ofSeconds(3));
        expectFailure(client.synthesize("你好"), VoiceException.Code.TIMEOUT);
        assertTrue("download body must be closed", downloadBodyClosed.await(2, TimeUnit.SECONDS));

        downloadMode = "ok";
        assertArrayEquals(MP3, client.synthesize("你好").get(2, TimeUnit.SECONDS).mp3());
    }

    @Test
    public void concurrentLimitReturnsBusyAndRecovers() throws Exception {
        synthesisMode = "stall";
        QwenTtsClient client = client(QwenTtsClient.loopbackTestPolicy(),
                Duration.ofMillis(300), Duration.ofSeconds(5));
        CompletableFuture<QwenTtsClient.VoiceSynthesis> first = client.synthesize("第一");
        CompletableFuture<QwenTtsClient.VoiceSynthesis> second = client.synthesize("第二");
        // 有界线程池下两个 stall handler 都真正进入；单线程默认 executor 会让第二个
        // 请求排在旧 handler 之后，造成恢复请求被误判超时。
        assertTrue("both stall handlers must be entered",
                twoStallsEntered.await(2, TimeUnit.SECONDS));

        expectFailure(client.synthesize("第三"), VoiceException.Code.BUSY);
        expectFailure(first, VoiceException.Code.TIMEOUT);
        expectFailure(second, VoiceException.Code.TIMEOUT);
        assertTrue("both stalled connections must be closed",
                twoStallBodiesClosed.await(3, TimeUnit.SECONDS));

        synthesisMode = "ok";
        assertArrayEquals(MP3, client.synthesize("恢复").get(2, TimeUnit.SECONDS).mp3());
    }

    @Test
    public void cancelAbortsActiveTransferAndAllowsNewTask() throws Exception {
        synthesisMode = "stall";
        QwenTtsClient client = client(QwenTtsClient.loopbackTestPolicy(),
                Duration.ofSeconds(5), Duration.ofSeconds(10));
        CompletableFuture<QwenTtsClient.VoiceSynthesis> first = client.synthesize("第一");
        CompletableFuture<QwenTtsClient.VoiceSynthesis> second = client.synthesize("第二");
        assertTrue("both stall handlers must be entered",
                twoStallsEntered.await(2, TimeUnit.SECONDS));
        assertFalse("must not complete before cancel", first.isDone());
        assertFalse("must not complete before cancel", second.isDone());

        assertTrue(first.cancel(true));
        assertTrue(second.cancel(true));
        assertTrue(first.isCancelled());
        assertTrue(second.isCancelled());
        assertTrue("cancelled connections must be closed",
                twoStallBodiesClosed.await(3, TimeUnit.SECONDS));
        assertEquals("cancelled synthesis must not enter download",
                0, downloadRequests.get());

        synthesisMode = "ok";
        assertArrayEquals(MP3, client.synthesize("恢复").get(2, TimeUnit.SECONDS).mp3());
    }

    @Test
    public void injectedRedirectClientIsRejected() {
        HttpClient redirecting = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .build();
        try {
            new QwenTtsClient(redirecting, URI.create(base + "/tts"),
                    QwenTtsClient.loopbackTestPolicy(),
                    () -> BailianVoiceCredentials.forTesting(TEST_KEY));
            fail("redirecting client must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Redirect.NEVER"));
        }
    }

    @Test
    public void officialHttpUrlIsUpgradedAndNonOfficialHttpIsRejected() {
        QwenTtsClient.VoiceDownloadPolicy policy = QwenTtsClient.publicHttpsPolicy();
        URI raw = URI.create("http://" + OSS_HOST
                + "/api/v1/audio/abc.mp3?Expires=1&Signature=a%2Fb");
        URI upgraded = policy.prepare(raw);
        assertEquals("https", upgraded.getScheme());
        assertEquals(OSS_HOST, upgraded.getHost());
        assertEquals(-1, upgraded.getPort());
        assertEquals(raw.getRawPath(), upgraded.getRawPath());
        assertEquals(raw.getRawQuery(), upgraded.getRawQuery());
        assertNull(upgraded.getRawUserInfo());
        policy.check(upgraded);

        URI alreadyHttps = URI.create("https://" + OSS_HOST + "/x.mp3");
        assertEquals(alreadyHttps.getPath(), policy.prepare(alreadyHttps).getPath());

        String[] rejectedHttp = {
                "http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com.evil.example/x.mp3",
                "http://evil-dashscope-result-bj.oss-cn-beijing.aliyuncs.com/x.mp3",
                "http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com:8080/x.mp3",
                "http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com:443/x.mp3",
                "http://user:pass@dashscope-result-bj.oss-cn-beijing.aliyuncs.com/x.mp3",
                "http://other.example/x.mp3",
                "ftp://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/x.mp3"
        };
        for (String url : rejectedHttp) {
            VoiceException exception = expectThrows(() -> policy.prepare(URI.create(url)));
            assertEquals("url=" + url, VoiceException.Code.URL_REJECTED, exception.code());
        }
    }

    @Test
    public void publicPolicyRejectsUnsafeDownloadUrls() {
        QwenTtsClient.VoiceDownloadPolicy policy = QwenTtsClient.publicHttpsPolicy();
        String[] rejected = {
                "http://dashscope.aliyuncs.com/audio.mp3",
                "https://localhost/audio.mp3",
                "https://foo.localhost/audio.mp3",
                "https://127.0.0.1/audio.mp3",
                "https://192.168.1.4/audio.mp3",
                "https://10.0.0.2/audio.mp3",
                "https://169.254.9.9/audio.mp3",
                "https://[::1]/audio.mp3",
                "https://evil-" + OSS_HOST + "/audio.mp3",
                "https://" + OSS_HOST + ":8443/audio.mp3",
                "https://user@" + OSS_HOST + "/audio.mp3"
        };
        for (String url : rejected) {
            VoiceException exception = expectThrows(() -> {
                URI prepared = policy.prepare(URI.create(url));
                policy.check(prepared);
            });
            assertEquals("url=" + url, VoiceException.Code.URL_REJECTED, exception.code());
        }
        // 官方 HTTPS 地址本身允许（不联网、不解析 DNS）。
        URI official = URI.create("https://" + OSS_HOST + "/audio.mp3");
        policy.check(official);
    }

    @Test
    public void unsafeDownloadUrlIsRejectedBeforeDownload() {
        QwenTtsClient client = client(QwenTtsClient.publicHttpsPolicy(), QwenTtsClient.REQUEST_TIMEOUT);
        expectFailure(client.synthesize("你好"), VoiceException.Code.URL_REJECTED);
        assertNull(downloadAuthorization.get());
    }

    @Test
    public void credentialAndWorkspaceEndpointDoNotLeakOrGuessPaths() {
        BailianVoiceCredentials credentials = BailianVoiceCredentials.forTesting("super-secret-key");
        assertFalse(credentials.toString().contains("super-secret-key"));
        assertTrue(credentials.configured());

        URI endpoint = QwenTtsClient.endpointForWorkspace("ws-123");
        assertEquals("https", endpoint.getScheme());
        assertEquals("ws-123.cn-beijing.maas.aliyuncs.com", endpoint.getHost());
        assertEquals("/api/v1/services/audio/tts/SpeechSynthesizer", endpoint.getPath());
        assertEquals("https", QwenTtsClient.DEFAULT_ENDPOINT.getScheme());
        assertEquals("dashscope.aliyuncs.com", QwenTtsClient.DEFAULT_ENDPOINT.getHost());
        assertTrue(QwenTtsClient.DEFAULT_ENDPOINT.getPath()
                .endsWith("/services/audio/tts/SpeechSynthesizer"));

        expectThrows(() -> QwenTtsClient.endpointForWorkspace("../escape"));
        expectThrows(() -> QwenTtsClient.endpointForWorkspace(null));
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

    /** 把完整异常链（含 message、cause、suppressed）打印出来供泄漏断言。 */
    private static void assertNoLeak(Throwable throwable, String... sensitiveValues) {
        StringWriter writer = new StringWriter();
        throwable.printStackTrace(new PrintWriter(writer));
        String printed = writer.toString();
        for (String sensitive : sensitiveValues) {
            assertFalse("exception chain leaked '" + sensitive + "':\n" + printed,
                    printed.contains(sensitive));
        }
    }
}
