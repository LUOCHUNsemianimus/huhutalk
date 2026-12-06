package com.huhutalk.core.voice;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceIds;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 百炼 Qwen-Audio 非流式 TTS 客户端：提交合成、解析 {@code output.audio.url}、
 * 再下载 MP3。
 *
 * <h2>协议</h2>
 * <pre>
 * POST {endpoint}
 * Authorization: Bearer &lt;key&gt;
 * {"model":"qwen-audio-3.1-tts-flash",
 *  "input":{"text":"...","voice":"longanhuan_v3.1","format":"mp3","sample_rate":24000}}
 * </pre>
 * 生产默认端点为北京旧域名 {@value #DEFAULT_ENDPOINT_TEXT}；迁移时可显式传入
 * workspace 端点（{@link #endpointForWorkspace(String)}）或任意 endpoint 覆盖，
 * 不从 OpenAI-compatible 路径拼 TTS 路径。
 *
 * <h2>真实返回兼容（2026-11-04 上游 probe）</h2>
 * <p>百炼实际返回的 {@code output.audio.url} 是
 * {@code http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/...}。生产策略
 * <b>只</b>把该精确主机的标准 {@code http:80}、无 userinfo 地址升级为
 * {@code https:443}，保留 path/query；其他 http、非官方域名、userinfo 或异常端口
 * 一律拒绝。不做 {@code endsWith} 域名匹配。</p>
 *
 * <h2>线程与资源</h2>
 * <ul>
 *   <li>凭据 supplier 在<b>调用线程</b>同步执行（生产为
 *       {@link BailianVoiceCredentials#load()}），后台只持有快照。</li>
 *   <li>每个 client 最多 2 个进行中的合成任务；满则 {@link VoiceException.Code#BUSY}。</li>
 *   <li>HTTP 使用 {@code sendAsync} + 有界 BodySubscriber；30s 单请求 / 90s 总预算
 *       到期会取消底层 exchange、Flow.Subscription 并完成 TIMEOUT，不让后台
 *       body 读取永久阻塞。</li>
 *   <li>超时调度器为进程内固定 daemon 线程；不在每次请求新建不关闭的线程。</li>
 * </ul>
 *
 * <h2>取消契约</h2>
 * <p>调用方对返回的 future 执行 {@code cancel(true)} 时，立即标记 aborted、取消当前
 * HTTP exchange 与 body subscription，然后释放并发位；取消后的合成响应不会继续
 * 进入下载。取消与 transfer 登记竞争时，后登记的 transfer 也会看到 aborted 并关闭。</p>
 *
 * <h2>错误安全</h2>
 * <p>从公开 future 传播的异常只含固定说明、HTTP 状态和白名单内的 error code；
 * 不保留可能带 key、签名 URL 或响应体的原始 cause/suppressed。HTTP 原始 error code
 * 不在白名单时只显示 {@code unknown}。</p>
 */
public final class QwenTtsClient {

    public static final String MODEL = VoiceIds.MODEL;
    public static final String VOICE = VoiceIds.DEFAULT_VOICE;
    public static final String FORMAT = "mp3";
    public static final int SAMPLE_RATE = 24000;
    private static final double DEFAULT_SPEECH_RATE = 1.1;
    public static final String MIME_TYPE = "audio/mpeg";

    public static final String VOICE_ENROLLMENT_MODEL = "voice-enrollment";
    public static final String CREATE_VOICE_ACTION = "create_voice";
    /** 音色创建与音色合成共用域名，但使用不同的固定路径。 */
    public static final String CUSTOMIZATION_PATH = "/api/v1/services/audio/tts/customization";

    public static final int MAX_TEXT_CHARS = 500;
    public static final int MAX_JSON_BYTES = 64 * 1024;
    /** 创建响应含 base64 预览，上限独立放宽到 3 MiB。 */
    public static final int MAX_CREATION_JSON_BYTES = 3 * 1024 * 1024;
    public static final int MAX_AUDIO_BYTES = 2 * 1024 * 1024;
    public static final int MAX_CONCURRENT_TASKS = 2;

    public static final int MAX_PREFIX_CHARS = 10;
    public static final int MAX_VOICE_PROMPT_CHARS = 500;
    public static final int MIN_PREVIEW_TEXT_CHARS = 15;
    public static final int MAX_PREVIEW_TEXT_CHARS = 200;
    public static final int MAX_AUDIO_URL_CHARS = 8192;
    /** base64 字符数上限，对应解码后 {@link #MAX_AUDIO_BYTES}。 */
    public static final int MAX_BASE64_CHARS = 4 * ((MAX_AUDIO_BYTES + 2) / 3);

    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    public static final Duration TOTAL_BUDGET = Duration.ofSeconds(90);

    public static final String DEFAULT_ENDPOINT_TEXT =
            "https://dashscope.aliyuncs.com/api/v1/services/audio/tts/SpeechSynthesizer";
    public static final URI DEFAULT_ENDPOINT = URI.create(DEFAULT_ENDPOINT_TEXT);

    /** 本阶段唯一允许的百炼北京 OSS 返回主机（精确匹配，不支持后缀匹配）。 */
    public static final String OFFICIAL_OSS_HOST =
            "dashscope-result-bj.oss-cn-beijing.aliyuncs.com";

    private static final Gson GSON = new Gson();
    private static final Pattern SAFE_ERROR_CODE = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern SAFE_HTTP_MESSAGE =
            Pattern.compile("HTTP \\d{3}( \\(error code [A-Za-z0-9._-]{1,64}\\))?");
    private static final Pattern SAFE_PREFIX = Pattern.compile("[A-Za-z0-9]{1,10}");
    private static final String DATA_URI_WAV_PREFIX = "data:audio/wav;base64,";
    private static final String DATA_URI_MPEG_PREFIX = "data:audio/mpeg;base64,";
    /**
     * 只回显固定的已知错误代码；未知代码（即使字符集合法且恰好等于 key）
     * 一律折叠为 {@code unknown}。
     */
    private static final Set<String> KNOWN_ERROR_CODES = Set.of(
            "InvalidParameter", "InvalidApiKey", "AccessDenied", "Throttling",
            "InternalError", "BadRequest", "Unauthorized", "Forbidden", "NotFound",
            "QuotaExceeded", "DataInspectionFailed", "UnsupportedOperation");
    private static final ScheduledExecutorService TIMEOUT_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "huhutalk-voice-timeout");
                thread.setDaemon(true);
                return thread;
            });

    private final HttpClient httpClient;
    private final URI endpoint;
    private final URI customizationEndpoint;
    private final VoiceDownloadPolicy downloadPolicy;
    private final Supplier<BailianVoiceCredentials> credentialsSupplier;
    private final Duration requestTimeout;
    private final Duration totalBudget;
    private final Semaphore permits = new Semaphore(MAX_CONCURRENT_TASKS, true);

    public QwenTtsClient(HttpClient httpClient, URI endpoint,
                         VoiceDownloadPolicy downloadPolicy,
                         Supplier<BailianVoiceCredentials> credentialsSupplier) {
        this(httpClient, endpoint, downloadPolicy, credentialsSupplier, REQUEST_TIMEOUT, TOTAL_BUDGET);
    }

    /** 测试可注入更短超时；生产语义不变。 */
    QwenTtsClient(HttpClient httpClient, URI endpoint,
                  VoiceDownloadPolicy downloadPolicy,
                  Supplier<BailianVoiceCredentials> credentialsSupplier,
                  Duration requestTimeout, Duration totalBudget) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.customizationEndpoint = deriveCustomizationEndpoint(endpoint);
        this.downloadPolicy = Objects.requireNonNull(downloadPolicy, "downloadPolicy");
        this.credentialsSupplier = Objects.requireNonNull(credentialsSupplier, "credentialsSupplier");
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        this.totalBudget = Objects.requireNonNull(totalBudget, "totalBudget");
        // 注入的 client 也必须禁止重定向，避免 Authorization / 站点 header 被带到别的主机。
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException(
                    "QwenTtsClient requires an HttpClient with Redirect.NEVER");
        }
    }

    /**
     * 生产实例：默认北京端点、官方 OSS 下载策略、TLM 只读凭据 supplier。
     */
    public static QwenTtsClient production() {
        return production(BailianVoiceCredentials::load);
    }

    /**
     * 生产实例，使用调用方提供的凭据快照来源。凭据 supplier 在<b>调用线程</b>
     * 执行一次；后台线程只持有 {@link BailianVoiceCredentials} 快照。
     * 下一张卡可用独立 key 来源（例如包内 {@code fromConfiguredKey}）构造 supplier，
     * 而无需改 TTS 客户端。
     */
    public static QwenTtsClient production(Supplier<BailianVoiceCredentials> credentialsSupplier) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new QwenTtsClient(client, DEFAULT_ENDPOINT, publicHttpsPolicy(),
                Objects.requireNonNull(credentialsSupplier, "credentialsSupplier"));
    }

    /** workspace 端点 + 显式凭据来源；下一张卡可据此接入独立 key。 */
    public static QwenTtsClient productionForWorkspace(String workspaceId,
                                                       Supplier<BailianVoiceCredentials> credentialsSupplier) {
        Objects.requireNonNull(credentialsSupplier, "credentialsSupplier");
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new QwenTtsClient(client, endpointForWorkspace(workspaceId),
                publicHttpsPolicy(), credentialsSupplier);
    }

    /**
     * 由当前端点推导音色创建/克隆端点：保留 scheme/host/port，固定使用
     * {@value #CUSTOMIZATION_PATH}。不接受调用方传入路径，避免把音色 ID 当路径。
     */
    private static URI deriveCustomizationEndpoint(URI endpoint) {
        String scheme = endpoint.getScheme();
        String host = endpoint.getHost();
        if (scheme == null || host == null) {
            throw new IllegalArgumentException("voice endpoint must be an absolute URI");
        }
        try {
            return new URI(scheme, null, host, endpoint.getPort(), CUSTOMIZATION_PATH, null, null);
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("cannot derive voice customization endpoint");
        }
    }

    /** 迁移用显式 workspace 端点；不改变默认端点。 */
    public static URI endpointForWorkspace(String workspaceId) {
        if (workspaceId == null || !workspaceId.matches("[A-Za-z0-9][A-Za-z0-9-]{0,63}")) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "workspaceId must be 1-64 chars of letters, digits or '-'");
        }
        try {
            return new URI("https", workspaceId + ".cn-beijing.maas.aliyuncs.com",
                    "/api/v1/services/audio/tts/SpeechSynthesizer", null, null);
        } catch (URISyntaxException exception) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "cannot build workspace endpoint");
        }
    }

    /** 生产下载策略：官方北京 OSS 精确主机 + HTTPS。 */
    public static VoiceDownloadPolicy publicHttpsPolicy() {
        return PublicOfficialOssPolicy.INSTANCE;
    }

    /** 测试专用：只允许回环地址（synthesis 与下载都可用 http），不暴露给生产。 */
    static VoiceDownloadPolicy loopbackTestPolicy() {
        return LoopbackTestPolicy.INSTANCE;
    }

    /**
     * 异步合成并下载 MP3，使用默认音色 {@link VoiceIds#DEFAULT_VOICE}。
     * 凭据 supplier 在本方法返回前于调用线程执行一次。
     * 并发满时立即返回 {@link VoiceException.Code#BUSY}。
     */
    public CompletableFuture<VoiceSynthesis> synthesize(String text) {
        return synthesize(text, VOICE, "");
    }

    /**
     * 异步合成并下载 MP3，音色由本次请求不可变地传递到 HTTP {@code input.voice}；
     * 不使用任何可变全局音色。空音色不会回退默认值，调用方需要显式传
     * {@link VoiceIds#DEFAULT_VOICE} 或使用 {@link #synthesize(String)}。
     * 本重载不携带风格 instruction，HTTP 体与旧值等价。
     */
    public CompletableFuture<VoiceSynthesis> synthesize(String text, String voiceId) {
        return synthesize(text, voiceId, "");
    }

    /**
     * 异步合成并下载 MP3，可选 {@code input.instruction} 只影响朗读风格，不朗读、不写入
     * 文本。null/空白 instruction 折叠为空且不发送该字段；校验在调用线程完成，
     * 请求生命周期与旧重载完全一致。
     */
    public CompletableFuture<VoiceSynthesis> synthesize(String text, String voiceId,
                                                        String instruction) {
        return synthesize(text, voiceId, instruction, this::resolveCredentials, null);
    }

    /** Uses only the supplied key and only the requested model. */
    public CompletableFuture<VoiceSynthesis> synthesizeExplicit(String text, String voiceId,
                                                                String key, String requiredModel) {
        return synthesize(text, voiceId, "", () -> BailianVoiceCredentials.fromConfiguredKey(key),
                Objects.requireNonNull(requiredModel));
    }

    private CompletableFuture<VoiceSynthesis> synthesize(String text, String voiceId, String instruction,
            Supplier<BailianVoiceCredentials> source, String requiredModel) {
        final String validatedVoice;
        try {
            validatedVoice = VoiceIds.validate(voiceId);
        } catch (VoiceException exception) {
            return CompletableFuture.failedFuture(sanitize(exception));
        }
        final String validatedText;
        final String validatedInstruction;
        final String model;
        final BailianVoiceCredentials credentials;
        try {
            model = VoiceIds.modelForVoice(validatedVoice);
            if (requiredModel != null && !requiredModel.equals(model)) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Voice model mismatch"));
            }
            if (VoiceIds.COSYVOICE_MODEL.equals(model)) {
                // CosyVoice 不识别 Qwen 内联标签：只删已知标签后沿用同一文本校验；
                // 未知括号保留。转换只作用在本次请求，不回写调用方文本或存档。
                validatedText = validateText(VoiceExpression.stripQwenTags(text));
                // 最终 HTTP 指令允许默认+当轮组合超过单字段 500，上限 1100；
                // 发给 CosyVoice 前再按 code point 与保守权重截断。
                validatedInstruction = VoiceExpression.limitCosyInstruction(
                        VoiceExpression.normalizeSynthesisInstruction(instruction));
            } else {
                validatedText = validateText(VoiceExpression.stripDisabledTags(text));
                // 最终 HTTP 指令允许默认+当轮组合超过单字段 500，上限 1100。
                validatedInstruction = VoiceExpression.normalizeSynthesisInstruction(instruction);
            }
            credentials = Objects.requireNonNull(source.get());
        } catch (VoiceException exception) {
            return CompletableFuture.failedFuture(sanitize(exception));
        } catch (RuntimeException exception) {
            return CompletableFuture.failedFuture(new VoiceException(
                    VoiceException.Code.NO_CREDENTIALS, "cannot resolve Bailian voice credential"));
        }
        return executeRequest("voice synthesis exceeded total budget",
                "voice synthesis was cancelled",
                state -> performSynthesis(validatedText, validatedVoice, model,
                        validatedInstruction, credentials, state));
    }

    /**
     * 音色设计：提交描述文本生成新音色。响应中的音色 ID 一旦合法即视为创建成功；
     * 预览音频缺失/损坏只返回 {@code previewAvailable=false}，不会重试创建。
     */
    public CompletableFuture<VoiceCreation> createDesignedVoice(String prefix, String voicePrompt,
                                                                String previewText) {
        final String validatedPrefix;
        final String validatedPrompt;
        final String validatedPreview;
        try {
            validatedPrefix = validatePrefix(prefix);
            validatedPrompt = validateVoicePrompt(voicePrompt);
            validatedPreview = validatePreviewText(VoiceExpression.stripDisabledTags(previewText));
        } catch (VoiceException exception) {
            return CompletableFuture.failedFuture(sanitize(exception));
        }
        return createVoice(() -> designBody(validatedPrefix, validatedPrompt, validatedPreview));
    }

    /**
     * 音色克隆：音频样本以 HTTPS URL 或受限的 wav/mpeg data URI 形式随请求发送。
     * 本客户端<b>不下载</b>用户样本 URL，也不会给样本 URL 发送认证 header。
     */
    public CompletableFuture<VoiceCreation> createClonedVoice(String prefix, String audioSource) {
        final String validatedPrefix;
        final String validatedAudio;
        try {
            validatedPrefix = validatePrefix(prefix);
            validatedAudio = validateAudioSource(audioSource);
        } catch (VoiceException exception) {
            return CompletableFuture.failedFuture(sanitize(exception));
        }
        return createVoice(() -> cloneBody(validatedPrefix, validatedAudio));
    }

    private BailianVoiceCredentials resolveCredentials() {
        BailianVoiceCredentials credentials = credentialsSupplier.get();
        if (credentials == null || !credentials.configured()) {
            throw new VoiceException(VoiceException.Code.NO_CREDENTIALS,
                    "no Bailian voice credential is configured for site '"
                            + BailianVoiceCredentials.SITE_ID + "'");
        }
        return credentials;
    }

    private CompletableFuture<VoiceCreation> createVoice(Supplier<JsonObject> bodyFactory) {
        final BailianVoiceCredentials credentials;
        try {
            credentials = resolveCredentials();
        } catch (VoiceException exception) {
            return CompletableFuture.failedFuture(sanitize(exception));
        } catch (RuntimeException exception) {
            return CompletableFuture.failedFuture(new VoiceException(
                    VoiceException.Code.NO_CREDENTIALS, "cannot resolve Bailian voice credential"));
        }
        return executeRequest("voice creation exceeded total budget",
                "voice creation was cancelled",
                state -> performCreate(bodyFactory.get(), credentials, state));
    }

    /**
     * 统一请求生命周期：并发许可、30s 单请求/90s 总预算、future 取消后的
     * transfer 关闭与许可释放。合成、设计、克隆共用同一实现，不新增线程池。
     */
    private <T> CompletableFuture<T> executeRequest(
            String budgetMessage, String cancelMessage,
            Function<RequestState, CompletableFuture<T>> operation) {
        if (!permits.tryAcquire()) {
            return CompletableFuture.failedFuture(new VoiceException(
                    VoiceException.Code.BUSY, "voice synthesis is busy; retry later"));
        }

        CompletableFuture<T> result = new CompletableFuture<>();
        RequestState state = new RequestState(budgetMessage, cancelMessage);
        ScheduledFuture<?> totalTimer = TIMEOUT_SCHEDULER.schedule(() -> {
            state.aborted.set(true);
            ActiveTransfer transfer = state.active.get();
            if (transfer != null) {
                transfer.cancelTimeout(budgetMessage);
            }
            result.completeExceptionally(new VoiceException(
                    VoiceException.Code.TIMEOUT, budgetMessage));
        }, totalBudget.toMillis(), TimeUnit.MILLISECONDS);
        result.whenComplete((value, error) -> {
            totalTimer.cancel(false);
            // 调用方 cancel：先终止正在进行的 transfer，再释放并发位。即使取消发生在
            // transfer 登记之前，send() 登记后也会看到 aborted 并关闭该 transfer。
            if (result.isCancelled()) {
                state.aborted.set(true);
                ActiveTransfer transfer = state.active.getAndSet(null);
                if (transfer != null) {
                    transfer.cancelAborted(cancelMessage);
                }
            }
            permits.release();
        });

        try {
            operation.apply(state).whenComplete((value, error) -> {
                if (error != null) {
                    result.completeExceptionally(unwrap(error));
                } else {
                    result.complete(value);
                }
            });
        } catch (RuntimeException exception) {
            result.completeExceptionally(unwrap(exception));
        }
        return result;
    }

    private CompletableFuture<VoiceSynthesis> performSynthesis(
            String text, String voiceId, String model, String instruction,
            BailianVoiceCredentials credentials, RequestState state) {
        JsonObject body = new JsonObject();
        body.addProperty("model", model);
        JsonObject input = new JsonObject();
        input.addProperty("text", text);
        input.addProperty("voice", voiceId);
        input.addProperty("format", FORMAT);
        input.addProperty("sample_rate", SAMPLE_RATE);
        input.addProperty("rate", DEFAULT_SPEECH_RATE);
        if (!instruction.isEmpty()) {
            // 实际协议字段是 input.instruction，不是 parameters.instruction。
            input.addProperty("instruction", instruction);
        }
        body.add("input", input);

        HttpRequest synthesisRequest = HttpRequest.newBuilder(endpoint)
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Authorization", "Bearer " + credentials.secretKey())
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8))
                .build();

        return send(synthesisRequest, MAX_JSON_BYTES, VoiceException.Code.PARSE,
                "TTS JSON response exceeds " + MAX_JSON_BYTES + " bytes", state)
                .thenCompose(synthesisResponse -> {
                    requireSuccess(synthesisResponse.status(), synthesisResponse.body());
                    URI rawAudioUrl = parseAudioUrl(synthesisResponse.body());
                    URI audioUrl = downloadPolicy.prepare(rawAudioUrl);
                    downloadPolicy.check(audioUrl);
                    if (state.aborted.get()) {
                        return CompletableFuture.failedFuture(new VoiceException(
                                VoiceException.Code.TIMEOUT, "voice synthesis exceeded total budget"));
                    }
                    HttpRequest download = HttpRequest.newBuilder(audioUrl)
                            .header("Accept", MIME_TYPE)
                            .GET()
                            .build();
                    return send(download, MAX_AUDIO_BYTES, VoiceException.Code.AUDIO_TOO_LARGE,
                            "audio exceeds " + MAX_AUDIO_BYTES + " bytes", state)
                            .thenApply(downloadResponse -> {
                                requireSuccess(downloadResponse.status(), downloadResponse.body());
                                validateMp3(downloadResponse.body());
                                return new VoiceSynthesis(downloadResponse.body(), billedCharacters(synthesisResponse.body()),
                                        text.codePointCount(0, text.length()));
                            });
                });
    }

    private CompletableFuture<VoiceCreation> performCreate(
            JsonObject body, BailianVoiceCredentials credentials, RequestState state) {
        HttpRequest request = HttpRequest.newBuilder(customizationEndpoint)
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Authorization", "Bearer " + credentials.secretKey())
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8))
                .build();
        return send(request, MAX_CREATION_JSON_BYTES, VoiceException.Code.PARSE,
                "voice creation JSON response exceeds " + MAX_CREATION_JSON_BYTES + " bytes", state)
                .thenApply(response -> {
                    requireSuccess(response.status(), response.body());
                    return parseVoiceCreation(response.body());
                });
    }

    private static JsonObject designBody(String prefix, String voicePrompt, String previewText) {
        JsonObject body = creationBody(prefix);
        JsonObject input = body.getAsJsonObject("input");
        input.addProperty("voice_prompt", voicePrompt);
        input.addProperty("preview_text", previewText);
        return body;
    }

    private static JsonObject cloneBody(String prefix, String audioSource) {
        JsonObject body = creationBody(prefix);
        body.getAsJsonObject("input").addProperty("audio", audioSource);
        return body;
    }

    private static JsonObject creationBody(String prefix) {
        JsonObject body = new JsonObject();
        body.addProperty("model", VOICE_ENROLLMENT_MODEL);
        JsonObject input = new JsonObject();
        input.addProperty("action", CREATE_VOICE_ACTION);
        input.addProperty("target_model", MODEL);
        input.addProperty("prefix", prefix);
        body.add("input", input);
        JsonObject parameters = new JsonObject();
        parameters.addProperty("sample_rate", SAMPLE_RATE);
        parameters.addProperty("response_format", FORMAT);
        body.add("parameters", parameters);
        return body;
    }

    private CompletableFuture<Response> send(HttpRequest request, int max,
                                             VoiceException.Code tooLargeCode, String tooLargeMessage,
                                             RequestState state) {
        if (state.aborted.get()) {
            return CompletableFuture.failedFuture(new VoiceException(
                    VoiceException.Code.TIMEOUT, state.budgetMessage));
        }
        BoundedBodySubscriber subscriber = new BoundedBodySubscriber(max, tooLargeCode, tooLargeMessage);
        CompletableFuture<Response> response = new CompletableFuture<>();
        CompletableFuture<HttpResponse<byte[]>> exchange;
        try {
            exchange = httpClient.sendAsync(request, info -> subscriber);
        } catch (RuntimeException exception) {
            return CompletableFuture.failedFuture(new VoiceException(
                    VoiceException.Code.IO, "cannot start HTTP request"));
        }
        ActiveTransfer transfer = new ActiveTransfer(exchange, subscriber, response);
        state.active.set(transfer);
        if (state.aborted.get()) {
            // 取消与登记竞争：取消方可能已取走 active 或在取走前看到 null。
            transfer.cancelAborted(state.cancelMessage);
            state.active.compareAndSet(transfer, null);
            return response;
        }
        ScheduledFuture<?> requestTimer = TIMEOUT_SCHEDULER.schedule(
                () -> transfer.cancelTimeout("HTTP request timed out after " + requestTimeout),
                requestTimeout.toMillis(), TimeUnit.MILLISECONDS);

        exchange.thenCompose(httpResponse ->
                        subscriber.body().thenApply(bytes ->
                                new Response(httpResponse.statusCode(), bytes)))
                .whenComplete((value, error) -> {
                    if (error != null) {
                        response.completeExceptionally(error);
                    } else {
                        response.complete(value);
                    }
                });
        response.whenComplete((value, error) -> {
            requestTimer.cancel(false);
            if (error != null) {
                exchange.cancel(true);
                subscriber.cancel();
            }
            state.active.compareAndSet(transfer, null);
        });
        return response;
    }

    static String validateText(String text) {
        if (text == null || text.isBlank()) {
            throw new VoiceException(VoiceException.Code.TEXT_EMPTY, "TTS text must not be blank");
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new VoiceException(VoiceException.Code.TEXT_TOO_LONG,
                    "TTS text exceeds " + MAX_TEXT_CHARS + " characters");
        }
        return text;
    }

    static String validatePrefix(String prefix) {
        if (prefix == null || !SAFE_PREFIX.matcher(prefix).matches()) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "voice prefix must be 1-" + MAX_PREFIX_CHARS + " letters or digits");
        }
        return prefix;
    }

    static String validateVoicePrompt(String voicePrompt) {
        if (voicePrompt == null || voicePrompt.isBlank()
                || voicePrompt.length() > MAX_VOICE_PROMPT_CHARS) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "voice prompt must be 1-" + MAX_VOICE_PROMPT_CHARS + " non-blank characters");
        }
        return voicePrompt;
    }

    static String validatePreviewText(String previewText) {
        if (previewText == null || previewText.isBlank()
                || previewText.length() < MIN_PREVIEW_TEXT_CHARS
                || previewText.length() > MAX_PREVIEW_TEXT_CHARS) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "preview text must be " + MIN_PREVIEW_TEXT_CHARS + "-"
                            + MAX_PREVIEW_TEXT_CHARS + " non-blank characters");
        }
        return previewText;
    }

    /**
     * 克隆样本只接受安全的 HTTPS URL 或两种受限 data URI。URL 不做 DNS/网络访问；
     * data URI 在本地解码以执行 2 MiB 上限，但不会把解码内容当路径或写盘。
     */
    static String validateAudioSource(String audioSource) {
        if (audioSource == null || audioSource.isEmpty()) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "clone audio source must not be empty");
        }
        String dataPrefix = null;
        if (startsWithIgnoreCase(audioSource, DATA_URI_WAV_PREFIX)) {
            dataPrefix = DATA_URI_WAV_PREFIX;
        } else if (startsWithIgnoreCase(audioSource, DATA_URI_MPEG_PREFIX)) {
            dataPrefix = DATA_URI_MPEG_PREFIX;
        }
        if (dataPrefix != null) {
            String payload = audioSource.substring(dataPrefix.length());
            if (payload.isEmpty()) {
                throw new VoiceException(VoiceException.Code.VALIDATION,
                        "clone data URI has no base64 payload");
            }
            if (payload.length() > MAX_BASE64_CHARS) {
                throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                        "clone audio data URI exceeds " + MAX_AUDIO_BYTES + " decoded bytes");
            }
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(payload);
            } catch (IllegalArgumentException exception) {
                throw new VoiceException(VoiceException.Code.VALIDATION,
                        "clone audio data URI is not valid base64");
            }
            if (decoded.length > MAX_AUDIO_BYTES) {
                throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                        "clone audio data URI exceeds " + MAX_AUDIO_BYTES + " decoded bytes");
            }
            return audioSource;
        }
        if (audioSource.startsWith("data:") || audioSource.regionMatches(true, 0, "data:", 0, 5)) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "clone data URI must be audio/wav or audio/mpeg base64");
        }
        if (audioSource.length() > MAX_AUDIO_URL_CHARS) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "clone audio URL exceeds " + MAX_AUDIO_URL_CHARS + " characters");
        }
        URI uri;
        try {
            uri = new URI(audioSource);
        } catch (URISyntaxException exception) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "clone audio source is not a valid HTTPS URL");
        }
        if (uri.getScheme() == null || !uri.getScheme().equalsIgnoreCase("https")
                || uri.getHost() == null || uri.getHost().isEmpty()
                || uri.getRawUserInfo() != null || uri.getFragment() != null) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "clone audio URL must be absolute HTTPS without userinfo or fragment");
        }
        if (uri.getPort() != -1 && uri.getPort() != 443) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "clone audio URL must use the standard HTTPS port");
        }
        return audioSource;
    }

    private static boolean startsWithIgnoreCase(String value, String prefix) {
        return value.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static VoiceCreation parseVoiceCreation(byte[] json) {
        try {
            JsonElement rootElement = GSON.fromJson(
                    new String(json, StandardCharsets.UTF_8), JsonElement.class);
            if (rootElement == null || !rootElement.isJsonObject()) {
                throw parseFailure("voice creation response is not a JSON object");
            }
            JsonObject root = rootElement.getAsJsonObject();
            JsonObject output = objectField(root, "output");
            if (output == null) {
                throw parseFailure("voice creation response has no output object");
            }
            JsonElement voiceIdElement = output.get("voice_id");
            if (voiceIdElement == null || voiceIdElement.isJsonNull()
                    || !voiceIdElement.isJsonPrimitive()
                    || !voiceIdElement.getAsJsonPrimitive().isString()) {
                throw parseFailure("voice creation response has no output.voice_id string");
            }
            String voiceId = voiceIdElement.getAsString();
            try {
                VoiceIds.validate(voiceId);
            } catch (VoiceException exception) {
                throw parseFailure("voice creation response has an invalid voice id");
            }
            JsonElement targetElement = output.get("target_model");
            if (targetElement != null && !targetElement.isJsonNull()) {
                if (!targetElement.isJsonPrimitive()
                        || !targetElement.getAsJsonPrimitive().isString()
                        || !MODEL.equals(targetElement.getAsString())) {
                    throw parseFailure("voice creation response target model does not match");
                }
            }
            return new VoiceCreation(voiceId, MODEL, parsePreviewAudio(output));
        } catch (VoiceException exception) {
            throw exception;
        } catch (JsonParseException | IllegalStateException exception) {
            throw parseFailure("cannot parse voice creation response");
        }
    }

    /**
     * 预览是可选成功事实：任何缺失、格式不符、base64 损坏或非 MP3 都折叠为无预览，
     * 绝不因此丢弃已生成的 voice_id，也不触发自动重建。
     */
    private static byte[] parsePreviewAudio(JsonObject output) {
        try {
            JsonObject preview = objectField(output, "preview_audio");
            if (preview == null) {
                return new byte[0];
            }
            JsonElement data = preview.get("data");
            if (data == null || data.isJsonNull() || !data.isJsonPrimitive()
                    || !data.getAsJsonPrimitive().isString()) {
                return new byte[0];
            }
            JsonElement format = preview.get("format");
            if (format != null && !format.isJsonNull()
                    && (!format.isJsonPrimitive() || !format.getAsJsonPrimitive().isString()
                    || !FORMAT.equalsIgnoreCase(format.getAsString()))) {
                return new byte[0];
            }
            JsonElement sampleRate = preview.get("sample_rate");
            if (sampleRate != null && !sampleRate.isJsonNull()
                    && (!sampleRate.isJsonPrimitive() || !sampleRate.getAsJsonPrimitive().isNumber()
                    || sampleRate.getAsInt() != SAMPLE_RATE)) {
                return new byte[0];
            }
            String base64 = data.getAsString();
            if (base64.isEmpty() || base64.length() > MAX_BASE64_CHARS) {
                return new byte[0];
            }
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(base64);
            } catch (IllegalArgumentException exception) {
                return new byte[0];
            }
            if (decoded.length == 0 || decoded.length > MAX_AUDIO_BYTES) {
                return new byte[0];
            }
            validateMp3(decoded);
            return decoded;
        } catch (RuntimeException ignored) {
            // 预览损坏只影响试听可用性，不影响已创建的音色 ID。
            return new byte[0];
        }
    }

    private static JsonObject objectField(JsonObject parent, String name) {
        JsonElement element = parent.get(name);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static VoiceException parseFailure(String message) {
        return new VoiceException(VoiceException.Code.PARSE, message);
    }

    static void validateMp3(byte[] audio) {
        if (audio == null || audio.length == 0) {
            throw new VoiceException(VoiceException.Code.AUDIO_EMPTY, "downloaded audio is empty");
        }
        if (audio.length > MAX_AUDIO_BYTES) {
            throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                    "downloaded audio exceeds " + MAX_AUDIO_BYTES + " bytes");
        }
        boolean id3 = audio.length >= 3
                && audio[0] == 'I' && audio[1] == 'D' && audio[2] == '3';
        boolean frameSync = audio.length >= 4
                && (audio[0] & 0xFF) == 0xFF && (audio[1] & 0xE0) == 0xE0;
        if (!id3 && !frameSync) {
            throw new VoiceException(VoiceException.Code.AUDIO_INVALID,
                    "downloaded audio is not an MP3 (missing ID3 tag or MPEG frame sync)");
        }
    }

    /**
     * 只把官方北京 OSS 的标准 http:80 / 无 userinfo 地址升级为 https:443；
     * 其余 http、非官方 host、userinfo、异常端口一律拒绝。path/query 原样保留。
     */
    static URI normalizeOfficialDownloadUrl(URI raw) {
        if (raw == null) {
            throw rejected("audio download URL must not be null");
        }
        if (raw.getRawUserInfo() != null) {
            throw rejected("audio download URL must not contain userinfo");
        }
        String scheme = raw.getScheme();
        String host = raw.getHost();
        if (scheme == null || host == null || !host.equalsIgnoreCase(OFFICIAL_OSS_HOST)) {
            throw rejected("audio download URL host is not the official Bailian OSS host");
        }
        int port = raw.getPort();
        boolean http = scheme.equalsIgnoreCase("http") && (port == -1 || port == 80);
        boolean https = scheme.equalsIgnoreCase("https") && (port == -1 || port == 443);
        if (!http && !https) {
            throw rejected("audio download URL must use http:80 or https:443");
        }
        String path = raw.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        String query = raw.getRawQuery();
        try {
            return URI.create("https://" + OFFICIAL_OSS_HOST + path
                    + (query == null ? "" : "?" + query));
        } catch (IllegalArgumentException exception) {
            throw rejected("audio download URL cannot be upgraded safely");
        }
    }

    private static VoiceException rejected(String message) {
        return new VoiceException(VoiceException.Code.URL_REJECTED, message);
    }

    private static Long billedCharacters(byte[] body) {
        JsonObject usage = objectField(GSON.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class), "usage");
        if (usage == null || !usage.has("characters")) return null;
        var value = usage.get("characters");
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return null;
        try {
            long count = value.getAsBigDecimal().longValueExact();
            return count < 0 ? null : count;
        } catch (ArithmeticException failure) {
            return null;
        }
    }

    private static URI parseAudioUrl(byte[] json) {
        try {
            JsonElement rootElement = GSON.fromJson(new String(json, StandardCharsets.UTF_8), JsonElement.class);
            if (rootElement == null || !rootElement.isJsonObject()) {
                throw new VoiceException(VoiceException.Code.PARSE, "TTS response is not a JSON object");
            }
            JsonObject root = rootElement.getAsJsonObject();
            JsonObject output = root.has("output") && root.get("output").isJsonObject()
                    ? root.getAsJsonObject("output") : null;
            JsonObject audio = output != null && output.has("audio") && output.get("audio").isJsonObject()
                    ? output.getAsJsonObject("audio") : null;
            JsonElement urlElement = audio == null ? null : audio.get("url");
            if (urlElement == null || urlElement.isJsonNull() || !urlElement.isJsonPrimitive()
                    || !urlElement.getAsJsonPrimitive().isString()) {
                throw new VoiceException(VoiceException.Code.PARSE,
                        "TTS response has no output.audio.url string");
            }
            String url = urlElement.getAsString().trim();
            if (url.isEmpty()) {
                throw new VoiceException(VoiceException.Code.PARSE, "TTS response audio URL is empty");
            }
            try {
                return new URI(url);
            } catch (URISyntaxException exception) {
                throw new VoiceException(VoiceException.Code.PARSE,
                        "TTS response audio URL is not a valid URI");
            }
        } catch (VoiceException exception) {
            throw exception;
        } catch (JsonParseException | IllegalStateException exception) {
            throw new VoiceException(VoiceException.Code.PARSE,
                    "cannot parse TTS JSON response");
        }
    }

    private static void requireSuccess(int status, byte[] body) {
        if (status >= 200 && status < 300) {
            return;
        }
        throw new VoiceException(VoiceException.Code.HTTP,
                "HTTP " + status + " (error code " + safeErrorCode(body) + ")");
    }

    /** 只提取受控的错误代码；绝不把响应体拼进异常消息。 */
    private static String safeErrorCode(byte[] body) {
        if (body == null || body.length == 0) {
            return "unknown";
        }
        try {
            JsonElement root = GSON.fromJson(new String(body, StandardCharsets.UTF_8), JsonElement.class);
            if (root == null || !root.isJsonObject()) {
                return "unknown";
            }
            JsonObject object = root.getAsJsonObject();
            JsonElement code = object.get("code");
            if (code == null && object.has("error") && object.get("error").isJsonObject()) {
                code = object.getAsJsonObject("error").get("code");
            }
            if (code != null && code.isJsonPrimitive() && code.getAsJsonPrimitive().isString()) {
                String value = code.getAsString();
                if (SAFE_ERROR_CODE.matcher(value).matches() && KNOWN_ERROR_CODES.contains(value)) {
                    return value;
                }
            }
        } catch (JsonParseException | IllegalStateException ignored) {
            // 只返回 unknown，不回显响应体。
        }
        return "unknown";
    }

    private static VoiceException unwrap(Throwable throwable) {
        Throwable current = throwable;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        if (current instanceof VoiceException voice) {
            return sanitize(voice);
        }
        if (current instanceof CancellationException) {
            return new VoiceException(VoiceException.Code.TIMEOUT,
                    "voice task was cancelled");
        }
        return new VoiceException(VoiceException.Code.IO, "voice task failed");
    }

    /**
     * 公开边界：只保留 code 与受控说明/HTTP 状态，不复制 cause 或 suppressed，
     * 从而保证原始 key、签名 URL、响应体不会随异常链传播。
     */
    private static VoiceException sanitize(VoiceException voice) {
        VoiceException.Code code = voice.code();
        if (code == VoiceException.Code.HTTP) {
            String message = voice.getMessage();
            if (message == null || !SAFE_HTTP_MESSAGE.matcher(message).matches()) {
                message = "HTTP request failed";
            }
            return new VoiceException(code, message);
        }
        return new VoiceException(code, fixedMessage(code));
    }

    private static String fixedMessage(VoiceException.Code code) {
        return switch (code) {
            case TEXT_EMPTY -> "TTS text must not be blank";
            case TEXT_TOO_LONG -> "TTS text exceeds " + MAX_TEXT_CHARS + " characters";
            case NO_CREDENTIALS -> "no Bailian voice credential is configured for site '"
                    + BailianVoiceCredentials.SITE_ID + "'";
            case BUSY -> "voice synthesis is busy; retry later";
            case TIMEOUT -> "voice synthesis timed out";
            case PARSE -> "cannot parse TTS response";
            case URL_REJECTED -> "audio download URL was rejected";
            case AUDIO_EMPTY -> "downloaded audio is empty";
            case AUDIO_TOO_LARGE -> "downloaded audio exceeds " + MAX_AUDIO_BYTES + " bytes";
            case AUDIO_INVALID -> "downloaded audio is not a valid MP3";
            case IO -> "voice task failed";
            case VALIDATION -> "voice request is invalid";
            default -> "voice request failed";
        };
    }

    private record Response(int status, byte[] body) {
    }

    /** 单次请求生命周期状态：active transfer、取消标记与公开超时说明。 */
    private static final class RequestState {
        private final AtomicReference<ActiveTransfer> active = new AtomicReference<>();
        private final AtomicBoolean aborted = new AtomicBoolean(false);
        private final String budgetMessage;
        private final String cancelMessage;

        private RequestState(String budgetMessage, String cancelMessage) {
            this.budgetMessage = budgetMessage;
            this.cancelMessage = cancelMessage;
        }
    }

    private static final class ActiveTransfer {
        private final CompletableFuture<HttpResponse<byte[]>> exchange;
        private final BoundedBodySubscriber subscriber;
        private final CompletableFuture<Response> response;

        private ActiveTransfer(CompletableFuture<HttpResponse<byte[]>> exchange,
                               BoundedBodySubscriber subscriber,
                               CompletableFuture<Response> response) {
            this.exchange = exchange;
            this.subscriber = subscriber;
            this.response = response;
        }

        private void cancelTimeout(String message) {
            // 先让调用方看到确定的 TIMEOUT，再取消底层 exchange/subscription；
            // 否则取消触发的 IO/Cancellation 可能先完成 future。
            response.completeExceptionally(new VoiceException(VoiceException.Code.TIMEOUT, message));
            subscriber.timeout(message);
            exchange.cancel(true);
        }

        /** future 被调用方取消：先取消订阅和 exchange，再让 response 完成清理。 */
        private void cancelAborted(String message) {
            subscriber.cancel();
            exchange.cancel(true);
            response.completeExceptionally(new VoiceException(VoiceException.Code.TIMEOUT, message));
        }
    }

    /**
     * 有界 BodySubscriber：记录 Flow.Subscription，超限或超时立即 cancel 并完成异常，
     * 避免 future 先超时而后台 body 读取永久阻塞。
     */
    private static final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final int max;
        private final VoiceException.Code tooLargeCode;
        private final String tooLargeMessage;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private volatile Flow.Subscription subscription;

        private BoundedBodySubscriber(int max, VoiceException.Code tooLargeCode, String tooLargeMessage) {
            this.max = max;
            this.tooLargeCode = tooLargeCode;
            this.tooLargeMessage = tooLargeMessage;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            if (this.subscription != null) {
                subscription.cancel();
                return;
            }
            this.subscription = subscription;
            // 登记后再检查：timeout/取消可能发生在初次 isDone 检查与本赋值之间，
            // 此时 subscription 尚未被取消，必须在此补取消，避免 body 永久读取。
            if (body.isDone()) {
                subscription.cancel();
                return;
            }
            subscription.request(Long.MAX_VALUE);
            if (body.isDone()) {
                subscription.cancel();
            }
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (body.isDone()) {
                return;
            }
            int incoming = 0;
            for (ByteBuffer item : items) {
                incoming += item.remaining();
            }
            if ((long) out.size() + incoming > max) {
                body.completeExceptionally(new VoiceException(tooLargeCode, tooLargeMessage));
                Flow.Subscription current = subscription;
                if (current != null) {
                    current.cancel();
                }
                return;
            }
            for (ByteBuffer item : items) {
                byte[] chunk = new byte[item.remaining()];
                item.get(chunk);
                out.write(chunk, 0, chunk.length);
            }
        }

        @Override
        public void onError(Throwable throwable) {
            if (body.isDone()) {
                return;
            }
            if (throwable instanceof HttpTimeoutException) {
                body.completeExceptionally(new VoiceException(
                        VoiceException.Code.TIMEOUT, "HTTP body read timed out"));
            } else {
                body.completeExceptionally(new VoiceException(
                        VoiceException.Code.IO, "HTTP body read failed"));
            }
        }

        @Override
        public void onComplete() {
            if (!body.isDone()) {
                body.complete(out.toByteArray());
            }
        }

        @Override
        public CompletableFuture<byte[]> getBody() {
            return body;
        }

        private CompletableFuture<byte[]> body() {
            return body;
        }

        private void timeout(String message) {
            body.completeExceptionally(new VoiceException(VoiceException.Code.TIMEOUT, message));
            Flow.Subscription current = subscription;
            if (current != null) {
                current.cancel();
            }
        }

        private void cancel() {
            Flow.Subscription current = subscription;
            if (current != null) {
                current.cancel();
            }
        }
    }

    /** 一次成功下载的 MP3 + 元数据。 */
    public static final class VoiceSynthesis {
        private final byte[] mp3;

        private final Long billedCharacters;
        private final long requestedCharacters;

        private VoiceSynthesis(byte[] mp3, Long billedCharacters, long requestedCharacters) {
            this.billedCharacters = billedCharacters;
            this.requestedCharacters = requestedCharacters;
            this.mp3 = mp3.clone();
        }

        /** 防御性复制，调用方可安全修改返回值。 */
        public Long billedCharacters() { return billedCharacters; }

        public long requestedCharacters() { return requestedCharacters; }

        public byte[] mp3() {
            return mp3.clone();
        }

        public int byteSize() {
            return mp3.length;
        }

        public String mimeType() {
            return MIME_TYPE;
        }

        public String codec() {
            return FORMAT;
        }

        public int sampleRate() {
            return SAMPLE_RATE;
        }
    }

    /**
     * 音色设计/克隆成功事实。{@code voiceId} 一旦返回即已创建；预览可能缺失，
     * 调用方应以 {@link #previewAvailable()} 决定是否展示试听。
     */
    public static final class VoiceCreation {
        private final String voiceId;
        private final String targetModel;
        private final byte[] previewMp3;

        private VoiceCreation(String voiceId, String targetModel, byte[] previewMp3) {
            this.voiceId = voiceId;
            this.targetModel = targetModel;
            this.previewMp3 = previewMp3 == null ? new byte[0] : previewMp3.clone();
        }

        public String voiceId() {
            return voiceId;
        }

        /** 总是当前目标模型 {@link #MODEL}。 */
        public String targetModel() {
            return targetModel;
        }

        /** 防御性复制；没有可用预览时返回空数组而不是 null。 */
        public byte[] previewMp3() {
            return previewMp3.clone();
        }

        public boolean previewAvailable() {
            return previewMp3.length > 0;
        }

        public int previewByteSize() {
            return previewMp3.length;
        }
    }

    /** 下载 URL 策略；生产实现见 {@link #publicHttpsPolicy()}。 */
    public interface VoiceDownloadPolicy {
        /** 在 check 前规范化 URL；默认原样返回（测试 loopback 用）。 */
        default URI prepare(URI uri) {
            return uri;
        }

        void check(URI uri);
    }

    private static final class PublicOfficialOssPolicy implements VoiceDownloadPolicy {
        private static final PublicOfficialOssPolicy INSTANCE = new PublicOfficialOssPolicy();

        @Override
        public URI prepare(URI uri) {
            return normalizeOfficialDownloadUrl(uri);
        }

        @Override
        public void check(URI uri) {
            if (uri == null || uri.getScheme() == null
                    || !uri.getScheme().equalsIgnoreCase("https")) {
                throw rejected("audio download URL must use HTTPS");
            }
            if (uri.getRawUserInfo() != null) {
                throw rejected("audio download URL must not contain userinfo");
            }
            String host = uri.getHost();
            if (host == null || !host.equalsIgnoreCase(OFFICIAL_OSS_HOST)) {
                throw rejected("audio download URL host is not the official Bailian OSS host");
            }
            if (uri.getPort() != -1 && uri.getPort() != 443) {
                throw rejected("audio download URL must use the standard HTTPS port");
            }
            if (uri.getFragment() != null) {
                throw rejected("audio download URL must not contain a fragment");
            }
        }
    }

    private static final class LoopbackTestPolicy implements VoiceDownloadPolicy {
        private static final LoopbackTestPolicy INSTANCE = new LoopbackTestPolicy();

        @Override
        public void check(URI uri) {
            if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
                throw rejected("test audio download URL must be absolute");
            }
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) {
                throw rejected("test audio download URL must use HTTP(S)");
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (!host.equals("127.0.0.1") && !host.equals("localhost")
                    && !host.equals("[::1]") && !host.equals("::1")) {
                throw rejected("test policy only allows loopback hosts: " + host);
            }
        }
    }
}
