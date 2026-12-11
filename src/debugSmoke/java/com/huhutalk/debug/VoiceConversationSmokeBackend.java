package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.ResponseCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTApiType;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTConfig;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.siliconflow.STTSiliconflowSite;
import com.github.tartaricacid.touhoulittlemaid.client.gui.entity.maid.ai.layout.STTSiteFormLayout;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.Message;
import com.huhutalk.core.voice.AdjustVideoCameraTool;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.VoiceCallChatCallback;
import com.huhutalk.core.voice.SendVoiceTool;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.core.voice.VoiceAssetStore;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.core.voice.VoiceSendIntent;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceMessage;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.phone.voice.VoiceInput;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.lang.reflect.Field;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/**
 * 语音会话原生验收的服务端/模拟适配器。
 *
 * <p>STT 与 LLM 都是本地适配器：不打开真实麦克风、不访问云端 STT/LLM；仅女仆 tool
 * 语音这一条按任务卡要求复用用户授权 key 做一次真实 Qwen TTS。所有异常只保留类型和
 * stack frames，不保存异常正文。</p>
 */
public final class VoiceConversationSmokeBackend {
    public static final String PROP_ENABLED = "huhutalk.voiceConversationSmoke";
    public static final String PROP_MODE = "huhutalk.voiceConversationMode";
    /** 固定验收 profile；只有该 profile 的唯一前缀转写允许 MockLlmClient 附加视觉语义。 */
    public static final String ACCEPTANCE_PROFILE_PROP = "huhutalk.acceptanceProfile";
    public static final String MAID_CALL_PROFILE = "maid-call-animation";
    public static final String VISUAL_TRANSCRIPT_PREFIX = "MAIDCALL-VISUAL:";
    /**
     * 手动动作验收开关。为 true 时，固定夹具的 Mock LLM 只把视觉 token 附加到真实
     * 通话回调上，不再派发 AdjustVideoCameraTool；固定自动验收不设置该属性，仍验证
     * 原三条真实镜头角度工具调用。
     */
    public static final String PROP_MANUAL = "huhutalk.maidCallManual";
    public static final String STT_SITE_ID = STTApiType.SILICONFLOW.getName();
    public static final String TOOL_ID = SendVoiceTool.TOOL_ID;
    public static final String PLAYER_TRANSCRIPT = "主人，这是模拟语音识别文本。";
    public static final String PLAYER_FAILED_TRANSCRIPT = "";
    public static final String TOOL_VOICE_TEXT = "女仆模拟语音工具原话。";
    public static final String TOOL_SECOND_TEXT = "第二次应被限频的语音原话。";

    private static final ConcurrentLinkedQueue<Consumer<MinecraftServer>> SERVER_ACTIONS =
            new ConcurrentLinkedQueue<>();
    private static final Map<String, Object> CLIENT = new LinkedHashMap<>();

    private static EntityMaid maid;
    private static ServerPlayer owner;
    private static String stableId;
    private static String worldId;
    private static byte[] toneWav;

    private static LLMSite originalLlmSite;
    private static String originalLlmSiteId;
    private static MockLlmSite mockLlmSite;
    private static boolean llmInstalled;

    private static STTSite originalSttSite;
    private static boolean sttInstalled;
    private static boolean oldSttEnabled;
    private static STTApiType oldSttType;
    private static TestSttSite testSttSite;

    private static boolean fullCredentialsInjected;
    private static String oldFullSecretKey;
    private static volatile String fullCredentialDetail = "not_requested";
    private static volatile boolean fullCredentialFailed;

    private static volatile String toolVoiceMessageId;
    private static volatile String toolSecondMessageId;
    private static volatile String toolVoiceText;
    private static volatile String toolSecondText;

    private static volatile int visualAttachAttempts;
    private static volatile int visualAttachApplied;
    private static volatile int visualAttachRejected;
    private static volatile String lastVisualExpression = "";

    private VoiceConversationSmokeBackend() {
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
                VoiceBubbleSmokeBackend.error("conversationServerAction", throwable);
                VoiceBubbleSmokeBackend.check("conversationServerAction", false,
                        throwable.getClass().getName());
            }
        }
    }

    // ------------------------------------------------------------------
    // 服务端适配器
    // ------------------------------------------------------------------

    public static void ensureServerState(MinecraftServer server) {
        if (maid != null && owner != null) {
            return;
        }
        stableId = VoiceBubbleSmokeBackend.getStableId();
        worldId = VoiceBubbleSmokeBackend.getWorldId();
        owner = server.getPlayerList().getPlayer(VoiceBubbleSmokeBackend.getOwnerId());
        maid = com.huhutalk.common.MaidStableIdHelper.findMaid(server, stableId);
        if (owner == null || maid == null) {
            throw new IllegalStateException("conversation smoke server identity missing");
        }
        ITool<?> tool = ToolRegister.getTool(TOOL_ID);
        VoiceBubbleSmokeBackend.check("toolRegistered", tool instanceof SendVoiceTool,
                "ToolRegister.getTool(" + TOOL_ID + ")");
    }

    public static void installMockLlm(MinecraftServer server) {
        ensureServerState(server);
        if (llmInstalled) {
            return;
        }
        LLMSite selected = maid.getAiChatManager().getLLMSite();
        if (!(selected instanceof LLMOpenAISite openAi)) {
            VoiceBubbleSmokeBackend.check("llmSiteMocked", false,
                    selected == null ? "selected site null" : selected.getClass().getName());
            return;
        }
        originalLlmSite = selected;
        originalLlmSiteId = selected.id();
        mockLlmSite = new MockLlmSite(openAi);
        AvailableSites.LLM_SITES.put(originalLlmSiteId, mockLlmSite);
        llmInstalled = true;
        VoiceBubbleSmokeBackend.check("llmSiteMocked", true,
                "in-memory replacement id=" + originalLlmSiteId);
    }

    /**
     * 供 maid-call-animation 固定夹具使用：调用方持有隔离女仆与玩家，不依赖
     * VoiceBubbleSmokeBackend 的静态身份。其余安装/替换逻辑与旧入口相同。
     */
    public static void installMockLlm(MinecraftServer server, EntityMaid targetMaid,
                                      ServerPlayer ownerPlayer, String stableIdValue) {
        maid = targetMaid;
        owner = ownerPlayer;
        stableId = stableIdValue;
        worldId = targetMaid == null ? null
                : targetMaid.level().dimension().location().toString();
        installMockLlm(server);
    }

    public static int visualAttachAttempts() {
        return visualAttachAttempts;
    }

    public static int visualAttachApplied() {
        return visualAttachApplied;
    }

    public static int visualAttachRejected() {
        return visualAttachRejected;
    }

    public static String lastVisualExpression() {
        return lastVisualExpression;
    }

    /** 手动动作验收模式：true 时不派发固定夹具的镜头角度工具。 */
    public static boolean manualMode() {
        return Boolean.getBoolean(PROP_MANUAL);
    }

    public static void restoreMockLlm(MinecraftServer server) {
        if (llmInstalled) {
            if (originalLlmSiteId != null && originalLlmSite != null) {
                AvailableSites.LLM_SITES.put(originalLlmSiteId, originalLlmSite);
            }
            llmInstalled = false;
            mockLlmSite = null;
            originalLlmSite = null;
            originalLlmSiteId = null;
        }
        // 先恢复真实站点，再把 full 的临时 aliyun key 写回原站点；顺序不能反。
        restoreFullCredentialKey();
    }

    /** full 也走 pass2 恢复原存档；旧 Backend 的 pass2 明确拒绝注入 key，因此这里
     * 直接读取同一显式 property 的授权文件，仅写隔离站点内存并在 stop/finish 恢复。 */
    public static synchronized void injectFullCredentials(MinecraftServer server) {
        if (fullCredentialsInjected) {
            return;
        }
        String source = System.getProperty(VoiceBubbleSmokeBackend.PROP_CREDENTIAL_SOURCE, "");
        if (source.isBlank()) {
            fullCredentialFailed = true;
            fullCredentialDetail = "credential_source_missing";
            return;
        }
        try {
            JsonElement root = JsonParser.parseString(Files.readString(Path.of(source),
                    StandardCharsets.UTF_8));
            String key = findAliyunSecret(root);
            if (key == null || key.isBlank()) {
                fullCredentialFailed = true;
                fullCredentialDetail = "secret_key_missing";
                return;
            }
            LLMSite site = AvailableSites.LLM_SITES.get("aliyun");
            if (!(site instanceof LLMOpenAISite openAiSite)) {
                fullCredentialFailed = true;
                fullCredentialDetail = "aliyun_site_missing";
                return;
            }
            oldFullSecretKey = openAiSite.secretKey();
            openAiSite.setSecretKey(key);
            fullCredentialsInjected = true;
            fullCredentialFailed = false;
            fullCredentialDetail = "injected";
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("fullCredentialInjection", throwable);
            fullCredentialFailed = true;
            fullCredentialDetail = "read_failed:" + throwable.getClass().getSimpleName();
        }
    }

    public static boolean fullCredentialsInjected() {
        return fullCredentialsInjected;
    }

    public static boolean fullCredentialFailed() {
        return fullCredentialFailed;
    }

    public static String fullCredentialDetail() {
        return fullCredentialDetail;
    }

    public static synchronized void restoreFullCredentials() {
        restoreFullCredentialKey();
    }

    private static synchronized void restoreFullCredentialKey() {
        if (!fullCredentialsInjected) {
            return;
        }
        try {
            LLMSite site = AvailableSites.LLM_SITES.get("aliyun");
            if (site instanceof LLMOpenAISite openAiSite) {
                openAiSite.setSecretKey(oldFullSecretKey);
            }
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("fullCredentialRestore", throwable);
        } finally {
            fullCredentialsInjected = false;
            oldFullSecretKey = null;
            fullCredentialDetail = "restored";
        }
    }

    private static String findAliyunSecret(JsonElement element) {
        if (element == null) {
            return null;
        }
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            JsonElement id = object.get("id");
            if (id != null && id.isJsonPrimitive() && "aliyun".equals(id.getAsString())) {
                JsonElement secret = object.get("secret_key");
                if (secret != null && secret.isJsonPrimitive() && !secret.getAsString().isBlank()) {
                    return secret.getAsString();
                }
            }
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                String found = findAliyunSecret(entry.getValue());
                if (found != null) {
                    return found;
                }
            }
        } else if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (JsonElement child : array) {
                String found = findAliyunSecret(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    public static int llmChatCalls() {
        return mockLlmSite == null ? 0 : mockLlmSite.client.chatCalls;
    }

    public static String llmLastUser() {
        return mockLlmSite == null ? null : mockLlmSite.client.lastUser;
    }

    public static boolean sttInstalled() {
        return sttInstalled;
    }

    public static boolean llmInstalled() {
        return llmInstalled;
    }

    public static String toolVoiceMessageId() {
        return toolVoiceMessageId;
    }

    public static String toolSecondMessageId() {
        return toolSecondMessageId;
    }

    public static String toolVoiceText() {
        return toolVoiceText;
    }

    public static void verifyWavAsset(MinecraftServer server, String messageId, String expectedHash,
                                      String expectedText, String checkPrefix) {
        ensureServerState(server);
        try {
            VoiceAssetStore.VoiceAsset asset = store(server).read(owner.getUUID(), stableId, messageId);
            VoiceMessage message = asset.message();
            VoiceAudioInfo info = VoiceAudioInfo.parse(asset.audio());
            VoiceBubbleSmokeBackend.check(checkPrefix + "ServerHash",
                    expectedHash.equals(message.contentHash()),
                    "messageId=" + messageId);
            VoiceBubbleSmokeBackend.check(checkPrefix + "ServerCodec",
                    "wav".equals(message.codec()) && "wav".equals(info.codec())
                            && info.sampleRate() == VoiceAudioInfo.WAV_SAMPLE_RATE
                            && info.channels() == VoiceAudioInfo.WAV_CHANNELS,
                    "codec=" + message.codec() + " info=" + info.codec());
            VoiceBubbleSmokeBackend.check(checkPrefix + "ServerText",
                    expectedText.equals(message.text()), "stored text matches expected");
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("verifyWavAsset", throwable);
            VoiceBubbleSmokeBackend.check(checkPrefix + "ServerHash", false,
                    throwable.getClass().getName());
            VoiceBubbleSmokeBackend.check(checkPrefix + "ServerCodec", false,
                    throwable.getClass().getName());
            VoiceBubbleSmokeBackend.check(checkPrefix + "ServerText", false,
                    throwable.getClass().getName());
        }
    }

    public static void verifyReplayAsset(MinecraftServer server, String messageId, String expectedHash,
                                         String expectedCodec, String expectedText, String checkPrefix) {
        ensureServerState(server);
        try {
            VoiceAssetStore.VoiceAsset asset = store(server).read(owner.getUUID(), stableId, messageId);
            VoiceMessage message = asset.message();
            VoiceBubbleSmokeBackend.check(checkPrefix + "ReplayServerHash",
                    expectedHash.equals(message.contentHash()), "messageId=" + messageId);
            VoiceBubbleSmokeBackend.check(checkPrefix + "ReplayCodec",
                    expectedCodec.equals(message.codec()), "codec=" + message.codec());
            VoiceBubbleSmokeBackend.check(checkPrefix + "ReplayText",
                    expectedText.equals(message.text()), "stored text");
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("verifyReplayAsset", throwable);
            VoiceBubbleSmokeBackend.check(checkPrefix + "ReplayServerHash", false,
                    throwable.getClass().getName());
            VoiceBubbleSmokeBackend.check(checkPrefix + "ReplayCodec", false,
                    throwable.getClass().getName());
            VoiceBubbleSmokeBackend.check(checkPrefix + "ReplayText", false,
                    throwable.getClass().getName());
        }
    }

    public static void runToolScenario(MinecraftServer server, String replyText) {
        ensureServerState(server);
        try {
            ITool<?> raw = ToolRegister.getTool(TOOL_ID);
            if (!(raw instanceof SendVoiceTool tool)) {
                VoiceBubbleSmokeBackend.check("toolSingleIntentId", false, "tool missing");
                return;
            }
            ArchiveTurnContext turn = ArchiveService.recordPlayerText(server, owner, maid,
                    stableId, "tool smoke user text");
            HuhuTalkChatCallback callback = new HuhuTalkChatCallback(
                    maid.getAiChatManager(), new ArrayList<>(), owner, stableId, false, turn);
            tool.onCall("conversation-tool-1", new SendVoiceTool.Result(TOOL_VOICE_TEXT), callback);
            String firstId = intentMessageId(callback);
            tool.onCall("conversation-tool-2", new SendVoiceTool.Result(TOOL_VOICE_TEXT), callback);
            String secondId = intentMessageId(callback);
            VoiceBubbleSmokeBackend.check("toolSingleIntentId",
                    firstId != null && firstId.equals(secondId),
                    "duplicate tool text keeps one messageId");
            toolVoiceMessageId = firstId;
            toolVoiceText = TOOL_VOICE_TEXT;
            // 必须在 onSuccess 之前确认没有提前归档；READY 后才应出现归档。
            VoiceBubbleSmokeBackend.check("toolNoArchiveBeforeReady",
                    firstId != null && archiveRecord(server, firstId) == null,
                    "no archive before READY");
            callback.onSuccess(new ResponseChat(replyText, replyText));
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("runToolScenario", throwable);
            VoiceBubbleSmokeBackend.check("toolSingleIntentId", false,
                    throwable.getClass().getName());
            VoiceBubbleSmokeBackend.check("toolNoArchiveBeforeReady", false,
                    throwable.getClass().getName());
        }
    }

    /** 第一条 READY 后启动的第二轮，使用真实非 null ArchiveTurnContext，验证限频失败路径。 */
    public static void runRateLimitedToolScenario(MinecraftServer server, String replyText) {
        ensureServerState(server);
        try {
            ITool<?> raw = ToolRegister.getTool(TOOL_ID);
            if (!(raw instanceof SendVoiceTool tool)) {
                VoiceBubbleSmokeBackend.check("toolRateLimitNoVoice", false, "tool missing");
                return;
            }
            ArchiveTurnContext turn = ArchiveService.recordPlayerText(server, owner, maid,
                    stableId, "tool rate limit user text");
            HuhuTalkChatCallback callback = new HuhuTalkChatCallback(
                    maid.getAiChatManager(), new ArrayList<>(), owner, stableId, false, turn);
            tool.onCall("conversation-tool-rate-limit",
                    new SendVoiceTool.Result(TOOL_SECOND_TEXT), callback);
            toolSecondMessageId = intentMessageId(callback);
            toolSecondText = TOOL_SECOND_TEXT;
            callback.onSuccess(new ResponseChat(replyText, replyText));
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("runRateLimitedToolScenario", throwable);
            VoiceBubbleSmokeBackend.check("toolRateLimitNoVoice", false,
                    throwable.getClass().getName());
        }
    }

    public static void verifyToolAssets(MinecraftServer server, String replyNotFixed) {
        ensureServerState(server);
        if (toolVoiceMessageId == null) {
            VoiceBubbleSmokeBackend.check("toolVoiceServerPersisted", false, "no tool message id");
            return;
        }
        try {
            VoiceAssetStore.VoiceAsset asset = store(server).read(owner.getUUID(), stableId,
                    toolVoiceMessageId);
            VoiceMessage message = asset.message();
            VoiceBubbleSmokeBackend.check("toolVoiceServerPersisted",
                    "mp3".equals(message.codec()) && toolVoiceText.equals(message.text())
                            && message.byteSize() > 0, "real Qwen MP3 stored");
            VoiceBubbleSmokeBackend.check("toolVoiceNotFixedPreview",
                    !replyNotFixed.equals(message.text()), "tool text is the model-queued text");
            ArchiveRecord record = archiveRecord(server, toolVoiceMessageId);
            VoiceBubbleSmokeBackend.check("toolArchiveOnlyAfterReady",
                    record != null && record.role() == ArchiveRole.MAID
                            && toolVoiceText.equals(record.text()),
                    "archive exists only for READY tool voice");
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("verifyToolAssets", throwable);
            VoiceBubbleSmokeBackend.check("toolVoiceServerPersisted", false,
                    throwable.getClass().getName());
            VoiceBubbleSmokeBackend.check("toolVoiceNotFixedPreview", false,
                    throwable.getClass().getName());
            VoiceBubbleSmokeBackend.check("toolArchiveOnlyAfterReady", false,
                    throwable.getClass().getName());
        }
    }

    public static void verifyToolRateLimit(MinecraftServer server) {
        ensureServerState(server);
        if (toolSecondMessageId == null) {
            VoiceBubbleSmokeBackend.check("toolRateLimitNoVoice", false, "no second message id");
            VoiceBubbleSmokeBackend.check("toolRateLimitNoArchive", false, "no second message id");
            return;
        }
        boolean noAsset = false;
        try {
            store(server).read(owner.getUUID(), stableId, toolSecondMessageId);
            VoiceBubbleSmokeBackend.check("toolRateLimitStoreRead", false,
                    "rate-limited second tool call unexpectedly has stored audio");
        } catch (VoiceException voiceException) {
            if (voiceException.code() == VoiceException.Code.NOT_FOUND) {
                noAsset = true;
            } else {
                VoiceBubbleSmokeBackend.error("verifyToolRateLimit", voiceException);
            }
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("verifyToolRateLimit", throwable);
        }
        VoiceBubbleSmokeBackend.check("toolRateLimitNoVoice", noAsset,
                "NOT_FOUND only means no stored audio for rate-limited second tool call");
        VoiceBubbleSmokeBackend.check("toolRateLimitNoArchive",
                archiveRecord(server, toolSecondMessageId) == null,
                "no archive for rate-limited second tool call");
    }

    public static int archiveRecordCount(MinecraftServer server) {
        try {
            return ArchiveService.snapshot(server, owner.getUUID(), stableId)
                    .map(snapshot -> snapshot.records().size()).orElse(0);
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("archiveRecordCount", throwable);
            return -1;
        }
    }

    private static ArchiveRecord archiveRecord(MinecraftServer server, String messageId) {
        return ArchiveService.snapshot(server, owner.getUUID(), stableId)
                .flatMap(snapshot -> snapshot.records().stream()
                        .filter(record -> messageId.equals(record.messageId()))
                        .findFirst())
                .orElse(null);
    }

    private static VoiceAssetStore store(MinecraftServer server) {
        return new VoiceAssetStore(server.getWorldPath(LevelResource.ROOT)
                .resolve(Path.of("data", "huhutalk_voice")));
    }

    private static String intentMessageId(HuhuTalkChatCallback callback) throws Exception {
        Object intent = field(callback, "voiceIntent");
        Object value = field(intent, "messageId");
        return value instanceof String text ? text : null;
    }

    private static Object field(Object target, String name) throws Exception {
        for (Class<?> current = target.getClass(); current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // continue
            }
        }
        throw new NoSuchFieldException(target.getClass().getName() + "#" + name);
    }

    // ------------------------------------------------------------------
    // 客户端 STT 适配器 / 测试 WAV
    // ------------------------------------------------------------------

    public static void installSttSite() {
        if (sttInstalled) {
            return;
        }
        oldSttEnabled = AIConfig.STT_ENABLED.get();
        oldSttType = AIConfig.STT_TYPE.get();
        originalSttSite = AvailableSites.STT_SITES.get(STT_SITE_ID);
        testSttSite = new TestSttSite(originalSttSite);
        AvailableSites.STT_SITES.put(STT_SITE_ID, testSttSite);
        AIConfig.STT_ENABLED.set(true);
        AIConfig.STT_TYPE.set(STTApiType.SILICONFLOW);
        sttInstalled = true;
        VoiceBubbleSmokeBackend.check("sttSiteInstalled",
                AvailableSites.getSTTSite(STT_SITE_ID) == testSttSite
                        && VoiceInput.supportsOriginalAudio(),
                "temporary in-memory STT adapter");
        try {
            // 只加载目标类；直接加载 mixin 类会触发 IllegalClassLoadError。
            Class<?> target = Class.forName(
                    "com.github.tartaricacid.touhoulittlemaid.client.sound.record.MicrophoneManager");
            boolean injected = false;
            for (java.lang.reflect.Method method : target.getDeclaredMethods()) {
                if (method.getName().contains("huhutalk$captureCurrentVoiceSession")) {
                    injected = true;
                    break;
                }
            }
            VoiceBubbleSmokeBackend.check("mixinHandlerLoaded", injected,
                    "MicrophoneManager declared huhutalk$captureCurrentVoiceSession; "
                            + "real microphone never started");
        } catch (Throwable throwable) {
            VoiceBubbleSmokeBackend.error("mixinHandlerLoaded", throwable);
            VoiceBubbleSmokeBackend.check("mixinHandlerLoaded", false,
                    throwable.getClass().getName());
        }
    }

    public static void restoreSttSite() {
        if (!sttInstalled) {
            return;
        }
        if (originalSttSite == null) {
            AvailableSites.STT_SITES.remove(STT_SITE_ID);
        } else {
            AvailableSites.STT_SITES.put(STT_SITE_ID, originalSttSite);
        }
        AIConfig.STT_ENABLED.set(oldSttEnabled);
        if (oldSttType != null) {
            AIConfig.STT_TYPE.set(oldSttType);
        }
        sttInstalled = false;
        testSttSite = null;
    }

    public static void sttSuccess(String transcript) {
        if (testSttSite != null) {
            testSttSite.client.setMode(true, transcript);
        }
    }

    public static void sttFailure() {
        if (testSttSite != null) {
            testSttSite.client.setMode(false, "");
        }
    }

    public static void sttDeliverLate(boolean success, String transcript) {
        if (testSttSite != null) {
            testSttSite.client.deliverLate(success, transcript);
        }
    }

    public static String sttObservedHash() {
        return testSttSite == null ? null : testSttSite.client.observedHash;
    }

    public static int sttLateCallbacks() {
        return testSttSite == null ? 0 : testSttSite.client.lateCallbacks;
    }

    public static byte[] toneWav() {
        if (toneWav == null) {
            toneWav = createToneWav();
        }
        return toneWav.clone();
    }

    public static String toneWavHash() {
        return VoiceUploadProtocol.sha256Hex(toneWav());
    }

    /** 合法的 16kHz/mono/16bit、3 秒正弦波；明确是模拟测试音频，不是用户口述。 */
    private static byte[] createToneWav() {
        int sampleRate = 16_000;
        int seconds = 3;
        int samples = sampleRate * seconds;
        int dataBytes = samples * 2;
        ByteBuffer buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(new byte[]{'R', 'I', 'F', 'F'});
        buffer.putInt(36 + dataBytes);
        buffer.put(new byte[]{'W', 'A', 'V', 'E'});
        buffer.put(new byte[]{'f', 'm', 't', ' '});
        buffer.putInt(16);
        buffer.putShort((short) 1);
        buffer.putShort((short) 1);
        buffer.putInt(sampleRate);
        buffer.putInt(sampleRate * 2);
        buffer.putShort((short) 2);
        buffer.putShort((short) 16);
        buffer.put(new byte[]{'d', 'a', 't', 'a'});
        buffer.putInt(dataBytes);
        for (int i = 0; i < samples; i++) {
            double value = Math.sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 0.18;
            buffer.putShort((short) Math.round(value * Short.MAX_VALUE));
        }
        return buffer.array();
    }

    private static final class TestSttSite implements STTSite {
        private final TestSttClient client;

        private TestSttSite(STTSite original) {
            this.client = new TestSttClient(original == null
                    ? ResourceLocation.withDefaultNamespace("textures/misc/unknown_pack.png")
                    : original.icon());
        }

        @Override
        public String id() {
            return STT_SITE_ID;
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public void setEnabled(boolean enabled) {
            // Temporary adapter always enabled for the smoke window.
        }

        @Override
        public ResourceLocation icon() {
            return client.icon;
        }

        @Override
        public String url() {
            return "http://127.0.0.1:1/never-requested-stt";
        }

        @Override
        public Map<String, String> headers() {
            return Map.of();
        }

        @Override
        public String getApiType() {
            return STT_SITE_ID;
        }

        @Override
        public STTClient client() {
            return client;
        }

        @Override
        public STTSiteFormLayout formLayout() {
            return null;
        }
    }

    private static final class TestSttClient implements STTClient {
        private final ResourceLocation icon;
        private ResponseCallback<String> callback;
        private Consumer<byte[]> original;
        private Consumer<byte[]> wrapped;
        private boolean success = true;
        private String transcript = PLAYER_TRANSCRIPT;
        private boolean fed;
        private volatile String observedHash;
        private volatile int lateCallbacks;

        private TestSttClient(ResourceLocation icon) {
            this.icon = icon;
        }

        private void setMode(boolean success, String transcript) {
            this.success = success;
            this.transcript = transcript == null ? "" : transcript;
            this.fed = false;
        }

        @Override
        public synchronized void startRecord(STTConfig config, ResponseCallback<String> callback) {
            this.callback = callback;
            this.fed = false;
            // 原 Consumer 不是 no-op：只有真正收到 wrapped 传入的 WAV 才记录 hash 并
            // 模拟识别回调，确保 STT 与上传看到的是同一份字节。
            this.original = wav -> recognizeFromConsumer(wav);
            Consumer<byte[]> candidate = VoiceInput.wrapMicrophoneConsumer(original);
            this.wrapped = candidate;
            VoiceBubbleSmokeBackend.check("sttWrapCaptured",
                    candidate != null && candidate != original,
                    "wrapMicrophoneConsumer captured a distinct wrapped consumer");
        }

        @Override
        public synchronized void stopRecord(STTConfig config, ResponseCallback<String> callback) {
            if (callback != null) {
                this.callback = callback;
            }
            deliver(false);
        }

        private synchronized void deliver(boolean late) {
            if (wrapped == null || callback == null) {
                return;
            }
            if (!late) {
                if (fed) {
                    return;
                }
                fed = true;
            } else {
                lateCallbacks++;
            }
            byte[] wav = toneWav();
            wrapped.accept(wav);
            if (late) {
                // 取消后 wrapped 里的 receiveWav 可能已拒绝；额外主动发一次迟到 recognition，
                // 验证迟到识别仍不能写历史/触发 LLM。
                if (success) {
                    callback.onSuccess(transcript);
                } else {
                    callback.onFailure((HttpRequest) null,
                            new IllegalStateException("simulated-late-stt-failure"), 0);
                }
            }
        }

        private void recognizeFromConsumer(byte[] wav) {
            observedHash = VoiceUploadProtocol.sha256Hex(wav);
            ResponseCallback<String> current = callback;
            if (current == null) {
                return;
            }
            if (success) {
                current.onSuccess(transcript);
            } else {
                current.onFailure((HttpRequest) null,
                        new IllegalStateException("simulated-stt-failure"), 0);
            }
        }

        private synchronized void deliverLate(boolean success, String transcript) {
            this.success = success;
            this.transcript = transcript == null ? "" : transcript;
            deliver(true);
        }
    }

    private static final class MockLlmSite extends LLMOpenAISite {
        private final MockLlmClient client;

        private MockLlmSite(LLMOpenAISite original) {
            super(original.id(), original.icon(), original.url(), true, original.secretKey(),
                    original.hasThinkingField(), original.headers(), modelList(original));
            this.client = new MockLlmClient();
        }

        private static List<ModelEntry> modelList(LLMOpenAISite original) {
            List<ModelEntry> entries = new ArrayList<>(original.modelEntries().values());
            if (entries.isEmpty()) {
                entries.add(new ModelEntry("conversation-smoke"));
            }
            return entries;
        }

        @Override
        public LLMClient client() {
            return client;
        }
    }

    private static final Map<String, String> CAMERA_RESULTS = new java.util.concurrent.ConcurrentHashMap<>();

    public static String cameraToolResult(String transcript) {
        return transcript == null ? null : CAMERA_RESULTS.get(transcript);
    }

    private static final class MockLlmClient implements LLMClient {
        private final java.util.Set<String> cameraTranscripts = new java.util.HashSet<>();
        private int chatCalls;
        private String lastUser;

        @Override
        public synchronized void chat(com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback callback) {
            chatCalls++;
            lastUser = lastUser(callback.getMessages());
            if (Boolean.getBoolean("huhutalk.privateVideoTextReplay") && lastUser != null
                    && lastUser.startsWith("主人发来的")) {
                VoiceCallSmokeBackend.check("video-text-source", callback instanceof VoiceCallChatCallback
                        && callback.getMessages().stream().anyMatch(message -> "SYSTEM".equals(message.role().name())
                                && message.message().contains("private phone text typed by your owner")),
                        "call actor received typed owner input rather than microphone transcript");
            }
            if (!callback.isOnServerThread()) {
                VoiceBubbleSmokeBackend.check("llmOnServerThread", false,
                        "MaidChatHandler invoked mock client off server thread");
                return;
            }
            VoiceBubbleSmokeBackend.check("llmOnServerThread", true,
                    "mock LLM invoked from real MaidChatHandler on server thread");
            VoiceExpression.Visual visual = maidCallVisual(lastUser);
            String arguments = visual == VoiceExpression.Visual.SMILE2 ? "{\"yaw\":-10}"
                    : visual == VoiceExpression.Visual.CURIOUS ? "{\"pitch\":30,\"yaw\":-30,\"roll\":30}"
                    : visual == VoiceExpression.Visual.LOOK_AROUND ? "{\"reset\":true}" : null;
            if (arguments != null && !((holdDialogue() || "1".equals(System.getenv("HUHUTALK_DIALOGUE_REPLAY_WAVE")))
                    && lastUser != null && lastUser.startsWith("MAIDCALL-DIALOGUE:"))
                    && !VoiceConversationSmokeBackend.manualMode()
                    && callback instanceof VoiceCallChatCallback && cameraTranscripts.add(lastUser)) {
                JsonObject function = new JsonObject();
                function.addProperty("name", AdjustVideoCameraTool.TOOL_ID);
                function.addProperty("arguments", arguments);
                JsonObject call = new JsonObject();
                call.addProperty("id", "camera-" + chatCalls);
                call.addProperty("type", "function");
                call.add("function", function);
                JsonArray calls = new JsonArray();
                calls.add(call);
                JsonObject message = new JsonObject();
                message.addProperty("role", "assistant");
                message.add("tool_calls", calls);
                callback.onFunctionCall(new Gson().fromJson(message, Message.class), this);
                return;
            }
            if (arguments != null && lastUser != null) {
                for (LLMMessage message : callback.getMessages()) {
                    if ("TOOL".equals(message.role().name())) CAMERA_RESULTS.put(lastUser, message.message());
                }
            }
            if ("maid-call-animation".equals(System.getProperty(ACCEPTANCE_PROFILE_PROP))
                    && (holdDialogue() || System.getenv("HUHUTALK_DIALOGUE_SAMPLE_MP3") != null)
                    && lastUser != null && lastUser.startsWith("MAIDCALL-DIALOGUE:")) {
                if (holdDialogue()) {
                    attachMaidCallVisual(callback, lastUser);
                    String reply = "（眯眼笑）嗯——，我听得清，你继续说。";
                    callback.onSuccess(new ResponseChat(reply, reply));
                    return;
                }
                if ("1".equals(System.getenv("HUHUTALK_DIALOGUE_REPLAY_WAVE"))) {
                    attachMaidCallVisual(callback, lastUser);
                    String replay = "（眯眼笑）Hear you loud and clear, Master! Look, I'm waving right here!";
                    callback.onSuccess(new ResponseChat(replay, replay));
                    return;
                }
                String reply = "1".equals(System.getenv("HUHUTALK_DIALOGUE_SOUND_TAGS"))
                        ? "（思考）[clears throat]如果主人想的话，[cough]我现在去你那边也不是不行（点头），[curious]需要我过去嘛（眯眼笑）。"
                        : "（思考）如果主人想的话，我现在去你那边也不是不行（点头），需要我过去嘛（眯眼笑）。";
                callback.onSuccess(new ResponseChat(reply, reply));
                return;
            }
            String reply = "Mock phone reply " + chatCalls + ".";
            attachMaidCallVisual(callback, lastUser);
            callback.onSuccess(new ResponseChat(reply, reply));
        }

        /**
         * 只在 maid-call-animation profile 且 USER 文本带唯一前缀时，向真实的
         * VoiceCallChatCallback 附加视觉枚举；随后仍由原 onSuccess/deliverReply 完成。
         * 其他夹具或其他前缀完全不进入此分支。
         */
        private static void attachMaidCallVisual(
                com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback callback,
                String userText) {
            VoiceExpression.Visual visual = maidCallVisual(userText);
            if (visual == null || !(callback instanceof VoiceCallChatCallback voiceCall)) {
                return;
            }
            visualAttachAttempts++;
            try {
                VoiceSendIntent.AttachResult result =
                        voiceCall.attachCallInstruction(holdDialogue() && userText.startsWith("MAIDCALL-DIALOGUE:")
                                ? "温和自然地把开头的嗯拖长约0.8秒，然后正常讲话。" : "", visual.wireName());
                if (result == VoiceSendIntent.AttachResult.ATTACHED) {
                    visualAttachApplied++;
                    lastVisualExpression = visual.wireName();
                } else {
                    visualAttachRejected++;
                    VoiceBubbleSmokeBackend.check("maidCallVisualAttach", false,
                            "attach result=" + result + " visual=" + visual.wireName());
                }
            } catch (Throwable throwable) {
                visualAttachRejected++;
                VoiceBubbleSmokeBackend.error("maidCallVisualAttach", throwable);
            }
        }

        private static boolean holdDialogue() {
            String mode = System.getenv("HUHUTALK_DIALOGUE_HOLD_SAMPLE");
            return "live".equals(mode) || "replay".equals(mode);
        }

        private static VoiceExpression.Visual maidCallVisual(String userText) {
            if (MAID_CALL_PROFILE.equals(System.getProperty(ACCEPTANCE_PROFILE_PROP))
                    && (holdDialogue() || ("1".equals(System.getenv("HUHUTALK_DIALOGUE_REPLAY_WAVE"))
                    && System.getenv("HUHUTALK_DIALOGUE_SAMPLE_MP3") != null))
                    && userText != null && userText.startsWith("MAIDCALL-DIALOGUE:")) {
                return VoiceExpression.Visual.SMILE2;
            }
            if (!MAID_CALL_PROFILE.equals(System.getProperty(ACCEPTANCE_PROFILE_PROP))
                    || userText == null
                    || !userText.startsWith(VISUAL_TRANSCRIPT_PREFIX)) {
                return null;
            }
            String rest = userText.substring(VISUAL_TRANSCRIPT_PREFIX.length());
            int separator = rest.indexOf(':');
            String wire = separator >= 0 ? rest.substring(0, separator) : rest;
            return VoiceExpression.Visual.fromWire(wire);
        }

        private static String lastUser(List<LLMMessage> messages) {
            String last = null;
            for (LLMMessage message : messages) {
                if ("USER".equals(message.role().name())) {
                    last = message.message();
                }
            }
            return last;
        }
    }
}
