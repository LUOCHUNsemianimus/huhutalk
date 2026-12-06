package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.core.voice.BailianVoiceCredentials;
import com.huhutalk.core.voice.QwenTtsClient;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.init.HuhuTalkItems;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 实时语音通话隔离验收的服务端适配器。
 *
 * <p>只做三件事：给 TLM 的 aliyun 站点写一个<b>假</b> key（让真实 dial 的凭据检查通
 * 过，绝不读取真实 key / 不访问云端）；把 VoiceSettingsService 的共享 Qwen 客户端
 * 临时换成指向 127.0.0.1 的实例；提供只读的服务端 call 状态探针、卸下/装回手机以及
 * 停用后的清理。</p>
 *
 * <p>不替服务端改 phase/turn/ref，也不构造 PLAYED；所有状态仍由真实
 * {@link VoiceCallService} 和真实客户端包驱动。</p>
 */
public final class VoiceCallSmokeBackend {
    public static final String PROP_ENABLED = "huhutalk.voiceCallSmoke";
    public static final String PROP_OUTPUT = "huhutalk.voiceCallSmokeOutput";
    public static final String FAKE_KEY = "test-key-not-real-voice-call-smoke";

    private static final String SITE_ID = "aliyun";

    private static final Map<String, Object> CHECKS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<Consumer<MinecraftServer>> SERVER_ACTIONS =
            new ConcurrentLinkedQueue<>();

    private static volatile boolean fakeCredentialInjected;
    private static volatile boolean localTtsInjected;
    private static String oldSecretKey;

    private VoiceCallSmokeBackend() {
    }

    public static void requestServer(Consumer<MinecraftServer> action) {
        if (action != null) {
            SERVER_ACTIONS.add(action);
        }
    }

    public static void onServerTick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        Consumer<MinecraftServer> action;
        while ((action = SERVER_ACTIONS.poll()) != null) {
            try {
                action.accept(server);
            } catch (Throwable throwable) {
                error("voiceCallServerAction", throwable);
                check("voiceCallServerAction", false,
                        throwable.getClass().getName() + ": " + throwable.getMessage());
            }
        }
    }

    public static void check(String name, boolean ok, String detail) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("ok", ok);
        entry.put("detail", detail);
        CHECKS.put(name, entry);
    }

    public static void error(String where, Throwable throwable) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("where", where);
        entry.put("error", throwable.getClass().getName());
        entry.put("message", String.valueOf(throwable.getMessage()));
        StringBuilder stack = new StringBuilder();
        for (StackTraceElement element : throwable.getStackTrace()) {
            stack.append(element).append('\n');
        }
        entry.put("stacktrace", stack.toString());
        CHECKS.put("error:" + where, Map.of("ok", false,
                "detail", throwable.getClass().getName()));
    }

    public static Map<String, Object> checks() {
        return CHECKS;
    }

    public static boolean trueCheck(String name) {
        Object value = CHECKS.get(name);
        return value instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get("ok"));
    }

    public static boolean fakeCredentialInjected() {
        return fakeCredentialInjected;
    }

    public static boolean localTtsInjected() {
        return localTtsInjected;
    }

    // ------------------------------------------------------------------
    // 服务端替换：假凭据 / 本地 HTTP Qwen 客户端
    // ------------------------------------------------------------------

    public static void installFakeCredentials() {
        if (fakeCredentialInjected) {
            check("fakeCredentialInjected", true, "already injected in this run");
            return;
        }
        try {
            LLMSite site = AvailableSites.LLM_SITES.get(SITE_ID);
            if (!(site instanceof LLMOpenAISite openAi)) {
                check("fakeCredentialInjected", false,
                        "TLM aliyun site missing or not LLMOpenAISite");
                return;
            }
            oldSecretKey = openAi.secretKey();
            openAi.setSecretKey(FAKE_KEY);
            fakeCredentialInjected = true;
            check("fakeCredentialInjected", FAKE_KEY.equals(openAi.secretKey()),
                    "in-memory fake key only; real key file never opened");
        } catch (Throwable throwable) {
            error("installFakeCredentials", throwable);
            check("fakeCredentialInjected", false, throwable.getClass().getName());
        }
    }

    public static void restoreFakeCredentials() {
        if (!fakeCredentialInjected) {
            check("fakeCredentialRestored", true, "nothing to restore");
            return;
        }
        try {
            LLMSite site = AvailableSites.LLM_SITES.get(SITE_ID);
            if (site instanceof LLMOpenAISite openAi) {
                openAi.setSecretKey(oldSecretKey == null ? "" : oldSecretKey);
            }
            fakeCredentialInjected = false;
            check("fakeCredentialRestored", true,
                    "old TLM key reference restored; value never logged");
        } catch (Throwable throwable) {
            error("restoreFakeCredentials", throwable);
            check("fakeCredentialRestored", false, throwable.getClass().getName());
        } finally {
            oldSecretKey = null;
        }
    }

    public static void installLocalTts(MinecraftServer server, QwenTtsClient client) {
        try {
            // 先让现有 service 建立 State（生产 client 只构造，不发请求）。
            VoiceSettingsService.client(server);
            Field statesField = VoiceSettingsService.class.getDeclaredField("STATES");
            statesField.setAccessible(true);
            Object statesObject = statesField.get(null);
            if (!(statesObject instanceof Map<?, ?> states)) {
                check("localTtsInjected", false, "VoiceSettingsService.STATES unavailable");
                return;
            }
            Object state = states.get(server);
            if (state == null) {
                check("localTtsInjected", false, "VoiceSettingsService state missing");
                return;
            }
            Field storeField = state.getClass().getDeclaredField("store");
            storeField.setAccessible(true);
            Object store = storeField.get(state);
            String workspace = "";
            if (store instanceof com.huhutalk.core.voice.VoiceSettingsStore settingsStore) {
                workspace = settingsStore.workspaceId();
            }
            Field clientField = state.getClass().getDeclaredField("client");
            clientField.setAccessible(true);
            clientField.set(state, client);
            Field workspaceField = state.getClass().getDeclaredField("clientWorkspace");
            workspaceField.setAccessible(true);
            workspaceField.set(state, workspace);
            localTtsInjected = true;
            check("localTtsInjected", VoiceSettingsService.client(server) == client,
                    "VoiceSettingsService shared client points to 127.0.0.1");
        } catch (Throwable throwable) {
            error("installLocalTts", throwable);
            check("localTtsInjected", false, throwable.getClass().getName());
        }
    }

    public static void restoreLocalTts(MinecraftServer server) {
        try {
            Field statesField = VoiceSettingsService.class.getDeclaredField("STATES");
            statesField.setAccessible(true);
            Object statesObject = statesField.get(null);
            if (statesObject instanceof Map<?, ?> states) {
                Object state = states.get(server);
                if (state != null) {
                    Field clientField = state.getClass().getDeclaredField("client");
                    clientField.setAccessible(true);
                    clientField.set(state, null);
                    Field workspaceField = state.getClass().getDeclaredField("clientWorkspace");
                    workspaceField.setAccessible(true);
                    workspaceField.set(state, null);
                }
            }
            localTtsInjected = false;
            check("localTtsRestored", true, "shared client cache cleared; next use rebuilds production client");
        } catch (Throwable throwable) {
            error("restoreLocalTts", throwable);
            check("localTtsRestored", false, throwable.getClass().getName());
        }
    }

    // ------------------------------------------------------------------
    // 本地回环 HTTP TTS 夹具（供 maid-call-animation 驱动复用）
    // ------------------------------------------------------------------

    /**
     * 只监听 127.0.0.1 的最小 Qwen TTS HTTP 夹具；音频内容来自调用方提供的
     * probe.mp3 字节。与 VoiceCallSmokeDriver 中的实现保持同一协议形状。
     */
    public static LocalTtsFixture startLocalTtsFixture(byte[] mp3) throws IOException {
        if (mp3 == null || mp3.length == 0) {
            throw new IOException("probe MP3 is empty");
        }
        return LocalTtsFixture.start(mp3);
    }

    /** 构造指向本地夹具的正式 QwenTtsClient；下载策略只允许 127.0.0.1。 */
    public static QwenTtsClient newLoopbackTtsClient(LocalTtsFixture fixture) {
        if (fixture == null) {
            throw new IllegalArgumentException("local TTS fixture is missing");
        }
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        URI endpoint = URI.create(fixture.baseUrl() + "/api/v1/services/audio/tts/SpeechSynthesizer");
        QwenTtsClient.VoiceDownloadPolicy policy = new QwenTtsClient.VoiceDownloadPolicy() {
                    @Override
                    public void check(URI uri) {
                        if (uri == null || !"127.0.0.1".equals(uri.getHost())) {
                            throw new IllegalArgumentException(
                                    "maid call acceptance only allows 127.0.0.1 audio downloads");
                        }
                    }
                };
        String keyFile = System.getenv("HUHUTALK_DIALOGUE_QWEN_KEY_FILE");
        if (keyFile != null && !keyFile.isBlank()) {
            return com.huhutalk.core.voice.DialogueQwenBridge.loopback(http, endpoint, policy);
        }
        return new QwenTtsClient(http, endpoint, policy, BailianVoiceCredentials::load);
    }

    public static final class LocalTtsFixture {
        private final HttpServer server;
        private final ExecutorService executor;
        private final byte[] mp3;
        private final String baseUrl;
        private volatile int synthesisRequests;
        private volatile int audioDownloads;
        private volatile long lastSynthesisNanos;
        private final java.util.concurrent.ConcurrentLinkedQueue<String> synthesisTexts = new java.util.concurrent.ConcurrentLinkedQueue<>();
        private final java.util.concurrent.ConcurrentHashMap<Integer, SynthesisHold> markedAudio = new java.util.concurrent.ConcurrentHashMap<>();
        private volatile SynthesisHold hold;

        record SynthesisHold(int index, String marker, byte[] audio, java.util.concurrent.CompletableFuture<Void> arrived,
                             java.util.concurrent.CompletableFuture<Void> released,
                             java.util.concurrent.CompletableFuture<Void> downloaded) {
            void release() { released.complete(null); }
        }

        private volatile byte[] dialogueMp3;
        private final java.util.List<String> dialogueRequests = new java.util.concurrent.CopyOnWriteArrayList<>();
        private volatile int dialogueDownloads;
        private final java.util.List<String> dialogueInstructions = new java.util.concurrent.CopyOnWriteArrayList<>();
        private volatile boolean dialogueLive;
        private volatile boolean dialogueReady;
        private volatile String dialogueFailure;
        private final java.util.concurrent.atomic.AtomicInteger qwenRequests = new java.util.concurrent.atomic.AtomicInteger();
        private final java.util.concurrent.atomic.AtomicBoolean liveClaimed = new java.util.concurrent.atomic.AtomicBoolean();
        private java.nio.file.Path dialogueOutput;

        public void beginDialogue(byte[] audio) { dialogueMp3 = audio; }
        public void beginLiveDialogue(java.nio.file.Path output) {
            dialogueOutput = output;
            dialogueLive = true;
        }
        public void endDialogue() { dialogueLive = false; dialogueMp3 = null; }
        public boolean dialogueReady() { return dialogueReady; }
        public String dialogueFailure() { return dialogueFailure; }
        public int qwenRequests() { return qwenRequests.get(); }
        public byte[] dialogueAudio() { return dialogueMp3; }
        public java.util.List<String> dialogueRequests() { return java.util.List.copyOf(dialogueRequests); }
        public int dialogueDownloads() { return dialogueDownloads; }
        public java.util.List<String> dialogueInstructions() { return java.util.List.copyOf(dialogueInstructions); }

        private LocalTtsFixture(HttpServer server, ExecutorService executor, byte[] mp3) {
            this.server = server;
            this.executor = executor;
            this.mp3 = mp3;
            this.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private static LocalTtsFixture start(byte[] mp3) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "huhutalk-maid-call-acceptance-tts-http");
                thread.setDaemon(true);
                return thread;
            });
            server.setExecutor(executor);
            LocalTtsFixture local = new LocalTtsFixture(server, executor, mp3);
            server.createContext("/api/v1/services/audio/tts/SpeechSynthesizer",
                    local::handleSynthesis);
            server.createContext("/audio", local::handleAudio);
            server.start();
            return local;
        }

        public String baseUrl() {
            return baseUrl;
        }

        public int synthesisRequests() {
            return synthesisRequests;
        }

        public int audioDownloads() {
            return audioDownloads;
        }

        java.util.List<String> synthesisTexts() { return java.util.List.copyOf(synthesisTexts); }
        long lastSynthesisNanos() { return lastSynthesisNanos; }

        SynthesisHold holdSynthesis(String marker) {
            int index = markedAudio.size() + 1;
            // ID3 padding distinguishes the same fixture tone on the wire for each model turn.
            byte[] tagged = new byte[mp3.length + 10 + index];
            byte[] header = {'I', 'D', '3', 4, 0, 0, 0, 0, 0, (byte) index};
            System.arraycopy(header, 0, tagged, 0, header.length);
            System.arraycopy(mp3, 0, tagged, 10 + index, mp3.length);
            var gate = new SynthesisHold(index, marker, tagged, new java.util.concurrent.CompletableFuture<>(),
                    new java.util.concurrent.CompletableFuture<>(), new java.util.concurrent.CompletableFuture<>());
            markedAudio.put(index, gate);
            hold = gate;
            return gate;
        }

        public void close() {
            if (hold != null) hold.release();
            try {
                server.stop(0);
            } catch (Throwable ignored) {
                // already stopped
            }
            executor.shutdownNow();
        }

        private void handleSynthesis(HttpExchange exchange) throws IOException {
            lastSynthesisNanos = System.nanoTime();
            synthesisRequests++;
            byte[] request = exchange.getRequestBody().readAllBytes();
            var input = com.google.gson.JsonParser.parseString(new String(request, StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("input");
            String text = input.get("text").getAsString();
            synthesisTexts.add(text);
            if (dialogueMp3 != null || dialogueLive) {
                dialogueRequests.add(text);
                String instruction = input.has("instruction")
                        ? input.get("instruction").getAsString() : "";
                dialogueInstructions.add(instruction);
                if (dialogueLive) {
                    if (!liveClaimed.compareAndSet(false, true)) {
                        dialogueFailure = "multiple dialogue synthesis requests";
                        respond(exchange, 503, new byte[0], "application/json");
                        return;
                    }
                    try {
                        byte[] audio = com.huhutalk.core.voice.DialogueQwenBridge.synthesize(
                                System.getenv("HUHUTALK_DIALOGUE_QWEN_KEY_FILE"), text, instruction,
                                qwenRequests::incrementAndGet);
                        if (!dialogueLive) {
                            respond(exchange, 503, new byte[0], "application/json");
                            return;
                        }
                        java.nio.file.Files.write(dialogueOutput, audio);
                        dialogueMp3 = audio;
                        dialogueReady = true;
                    } catch (Exception exception) {
                        dialogueFailure = "Qwen synthesis or credential/output preparation failed ("
                                + exception.getClass().getSimpleName() + ")";
                        respond(exchange, 503, new byte[0], "application/json");
                        return;
                    }
                }
            }
            var gate = hold;
            String audioPath = "/audio";
            if (gate != null && text.contains(gate.marker())) {
                gate.arrived().complete(null);
                gate.released().completeOnTimeout(null, 15, java.util.concurrent.TimeUnit.SECONDS).join();
                audioPath += "?" + gate.index();
            }
            String json = "{\"output\":{\"audio\":{\"url\":\"" + baseUrl + audioPath + "\"}}}";
            respond(exchange, 200, json.getBytes(StandardCharsets.UTF_8), "application/json");
        }

        private void handleAudio(HttpExchange exchange) throws IOException {
            audioDownloads++;
            String query = exchange.getRequestURI().getQuery();
            var marked = query == null ? null : markedAudio.get(Integer.parseInt(query));
            byte[] dialogue = marked == null ? dialogueMp3 : null;
            if (dialogue != null) dialogueDownloads++;
            byte[] audio = marked != null ? marked.audio() : dialogue != null ? dialogue : mp3;
            respond(exchange, 200, audio, "audio/mpeg");
            if (marked != null) marked.downloaded().complete(null);
        }

        private static void respond(HttpExchange exchange, int status, byte[] body,
                                    String contentType) throws IOException {
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(body);
                }
            }
            exchange.close();
        }
    }

    // ------------------------------------------------------------------
    // 真实服务端 call 状态只读探针
    // ------------------------------------------------------------------

    public record CallInfo(String callId, String maidStableId, int turn, int part,
                           VoiceCallState.Phase phase, boolean muted,
                           int completedTurn, int completedPart, int pieceCount,
                           String refMessageId, String refContentHash,
                           int refByteSize, long refDurationMillis,
                           String visualExpression) {
    }

    public static CallInfo callInfo(MinecraftServer server, UUID playerId) {
        try {
            Object call = findCall(server, playerId);
            if (call == null) {
                return null;
            }
            Class<?> type = call.getClass();
            int turn = intField(call, "turn");
            int part = intField(call, "part");
            Object phase = field(call, "phase");
            Object ref = field(call, "currentRef");
            Object pieces = field(call, "pieces");
            int pieceCount = pieces instanceof java.util.List<?> list ? list.size() : 0;
            String refMessageId = null;
            String refHash = null;
            int refBytes = 0;
            long refDuration = 0L;
            if (ref instanceof VoiceMessageRef messageRef) {
                refMessageId = messageRef.messageId();
                refHash = messageRef.contentHash();
                refBytes = messageRef.byteSize();
                refDuration = messageRef.durationMillis();
            }
            Object visual = field(call, "visualExpression");
            String expression = visual instanceof VoiceExpression.Visual value
                    ? value.wireName() : null;
            return new CallInfo(String.valueOf(field(call, "callId")),
                    String.valueOf(field(call, "maidStableId")), turn, part,
                    phase instanceof VoiceCallState.Phase value ? value : null,
                    Boolean.TRUE.equals(field(call, "muted")),
                    intField(call, "completedTurn"), intField(call, "completedPart"),
                    pieceCount, refMessageId, refHash, refBytes, refDuration, expression);
        } catch (Throwable throwable) {
            error("callInfo", throwable);
            return null;
        }
    }

    public record CameraInfo(String callId, int revision, boolean enabled) {
    }

    /** Called on the server thread for the selected player's active call. */
    public static CameraInfo cameraInfo(MinecraftServer server, UUID playerId) {
        try {
            Object call = findCall(server, playerId);
            return call == null ? null : new CameraInfo(String.valueOf(field(call, "callId")),
                    intField(call, "cameraRevision"), Boolean.TRUE.equals(field(call, "videoCameraEnabled")));
        } catch (Exception exception) {
            error("cameraInfo", exception);
            return null;
        }
    }

    public static int serverCallCount(MinecraftServer server) {
        try {
            Object state = state(server);
            if (state == null) {
                return 0;
            }
            Object byCallId = field(state, "byCallId");
            return byCallId instanceof Map<?, ?> map ? map.size() : 0;
        } catch (Throwable throwable) {
            error("serverCallCount", throwable);
            return -1;
        }
    }

    private static Object findCall(MinecraftServer server, UUID playerId) throws Exception {
        Object state = state(server);
        if (state == null) {
            return null;
        }
        Object byCallId = field(state, "byCallId");
        if (!(byCallId instanceof Map<?, ?> calls)) {
            return null;
        }
        for (Object call : calls.values()) {
            Object candidate = field(call, "playerId");
            if (playerId.equals(candidate)) {
                return call;
            }
        }
        return null;
    }

    private static Object state(MinecraftServer server) throws Exception {
        Field statesField = VoiceCallService.class.getDeclaredField("STATES");
        statesField.setAccessible(true);
        Object states = statesField.get(null);
        return states instanceof Map<?, ?> map ? map.get(server) : null;
    }

    private static Object field(Object target, String name) throws Exception {
        for (Class<?> current = target.getClass(); current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // continue with superclass
            }
        }
        throw new NoSuchFieldException(target.getClass().getName() + "#" + name);
    }

    private static int intField(Object target, String name) throws Exception {
        Object value = field(target, name);
        return value instanceof Number number ? number.intValue() : 0;
    }

    // ------------------------------------------------------------------
    // 手机装备/卸下
    // ------------------------------------------------------------------

    public static void removePhone(MinecraftServer server, String stableId) {
        try {
            EntityMaid maid = MaidStableIdHelper.findMaid(server, stableId);
            if (maid == null) {
                check("phoneRemoved", false, "maid missing");
                return;
            }
            maid.getMaidBauble().setStackInSlot(0, ItemStack.EMPTY);
            check("phoneRemoved", !PhoneHelper.hasPhone(maid),
                    "bauble phone removed while call active");
        } catch (Throwable throwable) {
            error("removePhone", throwable);
            check("phoneRemoved", false, throwable.getClass().getName());
        }
    }

    public static void restorePhone(MinecraftServer server, String stableId) {
        try {
            EntityMaid maid = MaidStableIdHelper.findMaid(server, stableId);
            if (maid == null) {
                check("phoneRestored", false, "maid missing");
                return;
            }
            if (!PhoneHelper.hasPhone(maid)) {
                maid.getMaidBauble().setStackInSlot(0,
                        new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            }
            check("phoneRestored", PhoneHelper.hasPhone(maid), "bauble phone reinstalled");
        } catch (Throwable throwable) {
            error("restorePhone", throwable);
            check("phoneRestored", false, throwable.getClass().getName());
        }
    }
}
