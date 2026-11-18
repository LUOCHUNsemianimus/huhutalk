package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.core.voice.QwenTtsClient;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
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
    // 真实服务端 call 状态只读探针
    // ------------------------------------------------------------------

    public record CallInfo(String callId, String maidStableId, int turn, int part,
                           VoiceCallState.Phase phase, boolean muted,
                           int completedTurn, int completedPart, int pieceCount,
                           String refMessageId, String refContentHash,
                           int refByteSize, long refDurationMillis) {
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
            return new CallInfo(String.valueOf(field(call, "callId")),
                    String.valueOf(field(call, "maidStableId")), turn, part,
                    phase instanceof VoiceCallState.Phase value ? value : null,
                    Boolean.TRUE.equals(field(call, "muted")),
                    intField(call, "completedTurn"), intField(call, "completedPart"),
                    pieceCount, refMessageId, refHash, refBytes, refDuration);
        } catch (Throwable throwable) {
            error("callInfo", throwable);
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
