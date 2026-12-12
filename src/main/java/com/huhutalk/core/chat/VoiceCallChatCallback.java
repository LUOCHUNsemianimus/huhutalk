package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.Message;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.common.voice.VoiceCallCues;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.core.voice.VoiceSendIntent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.http.HttpRequest;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 实时语音通话的 LLM 回调。
 *
 * <p>继承 {@link HuhuTalkChatCallback} 以保留所有 {@code ITool instanceof} 兼容，但
 * <b>绝不调用</b>父类 {@code onSuccess/onFailure}：TLM 父类会触发世界 TTS 和聊天气泡，
 * 普通 HuhuTalk 父类还会走 SignalDelayManager / 手机语音消息。这里只在服务端主线程、
 * 且 call/turn 仍活跃时手动写一次 assistant 历史与归档，然后把 TTS 文本交给
 * {@link VoiceCallService} 自动分块发声。</p>
 */
public class VoiceCallChatCallback extends HuhuTalkChatCallback {

    private static final Logger LOGGER = LoggerFactory.getLogger("huhutalk.voice_call");
    private static final String CALL_SYSTEM_PROMPT = """
            你正在和主人进行实时语音通话，而不是普通文字聊天。
            你的普通回复会被自动转成语音读出来，主人会直接听到。
            - 请用简短、自然、适合口语的语句回答，像真的在打电话。
            - 不要要求主人点击气泡、查看消息或“点开语音”。
            - 本轮普通回复已经会自动发声，不要发送独立语音消息。若当前台词确实需要，可调用
              send_voice 为本轮设置可选的说话风格和视觉表情；它不会生成第二条消息。
            - send_voice 的 expression 是可选视觉表情，instruction 是不朗读的说话风格；
              只在台词确实符合时选择，不确定或没有需要就留空。
            - 可自然选择少量视觉动作标记（思考）、（点头）、（眯眼笑），或不使用动作；标记不会读出。
            - 除这些动作标记外不要输出舞台说明、括号旁白或大段书面排版。
            """.trim() + "\n" + VoiceExpression.VISUAL_GUIDE + "\n" + VoiceExpression.TOOL_TAG_GUIDE;

    public static String videoPerformancePrompt() {
        return """
                聊天文本与 TTS 文本使用同一种语言、同一段台词；即使角色配置另指定 TTS 语言，也不要翻译。
                %s
                视觉动作保持少量自然出现。有明确动作请求时，在台词前或中间输出合法行内动作标记，例如（wave）或（挥手）；
                instruction 和口述不会执行动作。只说交流台词，不要声称动作已执行或客户端已成功执行。
                语气和声音标签写入实际 TTS 文本，聊天文本保留台词。两类标签可与视觉动作同句混用。
                """.formatted(VoiceExpression.VIDEO_VOICE_GUIDE).trim();
    }

    // Optional debug observer, scoped to one immutable call/turn token.
    private static volatile VoiceCallService.CallToken observedToken;
    private static volatile java.util.function.Consumer<Map<String, String>> observer;

    public static void observeTurn(VoiceCallService.CallToken token,
                                   java.util.function.Consumer<Map<String, String>> sink) {
        observedToken = token;
        observer = sink;
    }

    private void observe(String kind, String first, String second) {
        var sink = observer;
        if (sink != null && token.equals(observedToken)) {
            Map<String, String> event = new HashMap<>();
            event.put("kind", kind);
            event.put("first", first);
            event.put("second", second);
            sink.accept(event);
        }
    }

    private final MaidAIChatManager manager;
    private final Map<String, String> cameraToolResults = new HashMap<>();
    private final VoiceCallService.CallToken token;
    private final String replyArchiveMessageId;
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private volatile String callInstruction = "";
    private VoiceExpression.Visual callExpression;
    private boolean instructionAttached;

    public VoiceCallChatCallback(MaidAIChatManager chatManager, List<LLMMessage> messages,
                                 ServerPlayer sender, String stableId,
                                 ArchiveTurnContext archiveTurn, VoiceCallService.CallToken token) {
        // subagents=true：不创建世界等待气泡；immersive=true：即使误走父类也不出气泡。
        super(chatManager, messages, sender, stableId, true, archiveTurn);
        this.token = token;
        this.manager = chatManager;
        this.replyArchiveMessageId = UUID.randomUUID().toString();
    }

    public synchronized String adjustVideoCamera(String toolCallId, int pitch, int yaw, int roll, boolean reset, Optional<String> facing) {
        MinecraftServer server = currentServer();
        if (server != null && !server.isSameThread()) throw new IllegalStateException("Camera tool must run on the server thread");
        if (cameraToolResults.containsKey(toolCallId)) return cameraToolResults.get(toolCallId);
        String response;
        if (server == null) {
            response = "Video camera is unavailable; nothing was adjusted.";
        } else if (facing.isPresent()) {
            String direction = facing.get();
            if (!direction.equals("front") && !direction.equals("rear")) {
                response = "Unknown camera facing; use front or rear. Nothing was changed.";
            } else if (VoiceCallService.setMaidVideoCameraFacing(token, getSender(), direction.equals("rear"))) {
                response = "Camera facing set to " + direction + "; angle offsets were not changed.";
            } else {
                response = "Camera facing is unavailable; nothing was changed.";
            }
        } else {
            var angles = VoiceCallService.adjustVideoCamera(token, getSender(), pitch, yaw, roll, reset);
            response = angles == null ? "Video camera is unavailable; nothing was adjusted."
                    : "Actual offsets from default in degrees (after limits): pitch=" + angles.pitch()
                    + ", yaw=" + angles.yaw() + ", roll=" + angles.roll() + ".";
        }
        cameraToolResults.put(toolCallId, response);
        return response;
    }

    /** 通话本轮专用的 SYSTEM 说明。 */
    public static String callSystemPrompt() {
        return CALL_SYSTEM_PROMPT;
    }

    public boolean isVoiceCall() {
        return true;
    }

    /**
     * 通话中 send_voice 只借用其可选的风格 instruction，不生成第二条语音消息；
     * 普通回复本身仍自动发声。旧调用没有视觉表情时保持无表情。
     */
    public synchronized VoiceSendIntent.AttachResult attachCallInstruction(
            String requestedInstruction) {
        return attachCallInstruction(requestedInstruction, null);
    }

    /**
     * 同时附加可选的风格 instruction 与视觉表情。视觉表情缺失或无法识别时回退无表情，
     * 不因此拒绝本次风格；两者任一与已附加内容不同都按冲突处理，避免中途换脸。
     */
    public synchronized VoiceSendIntent.AttachResult attachCallInstruction(
            String requestedInstruction, String requestedExpression) {
        observe("send_voice", requestedInstruction, requestedExpression);
        String normalized;
        try {
            normalized = VoiceExpression.normalizeInstruction(requestedInstruction);
        } catch (VoiceException exception) {
            return VoiceSendIntent.AttachResult.REJECTED;
        }
        VoiceExpression.Visual expression = VoiceExpression.Visual.fromWire(requestedExpression);
        if (instructionAttached) {
            return callInstruction.equals(normalized) && callExpression == expression
                    ? VoiceSendIntent.AttachResult.DUPLICATE
                    : VoiceSendIntent.AttachResult.CONFLICT;
        }
        instructionAttached = true;
        callInstruction = normalized;
        callExpression = expression;
        return VoiceSendIntent.AttachResult.ATTACHED;
    }

    private synchronized CallOptions consumeCallOptions() {
        String value = callInstruction;
        VoiceExpression.Visual expression = callExpression;
        callInstruction = "";
        callExpression = null;
        instructionAttached = false;
        return new CallOptions(value, expression);
    }

    private record CallOptions(String instruction, VoiceExpression.Visual expression) {
    }

    @Override
    public void onSuccess(ResponseChat responseChat) {
        MinecraftServer server = currentServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> complete(server, responseChat));
            return;
        }
        complete(server, responseChat);
    }

    private void complete(MinecraftServer server, ResponseChat response) {
        if (!server.isSameThread() || !finished.compareAndSet(false, true)) {
            return;
        }
        if (!isCurrent(server) || !VoiceCallService.isActive(token)) {
            return;
        }
        observe("response", response == null ? null : response.getChatText(),
                response == null ? null : response.getTtsText());
        String chatText = response == null ? null : response.getChatText();
        String ttsText = response == null ? null : response.getTtsText();
        if (ttsText == null || ttsText.isBlank()) {
            ttsText = chatText;
        }
        if (chatText == null || chatText.isBlank()) {
            chatText = ttsText;
        }
        if (chatText == null || chatText.isBlank()) {
            VoiceCallService.failReply(token, VoiceCallProtocol.ErrorCode.CHAT_FAILED);
            return;
        }
        boolean video = VoiceCallService.isCurrentVideoTurn(token, getSender(), getStableId());
        VoiceCallCues.Parsed parsed = video ? VoiceCallCues.selectVideoReply(chatText, ttsText)
                : VoiceCallCues.select(chatText, ttsText);
        CallOptions options = consumeCallOptions();
        if (VoiceCallCues.unsupportedWaveClaim(chatText, VoiceCallService.isVideoCall(token, getSender()),
                parsed, options.expression()) || VoiceCallCues.unsupportedWaveClaim(video ? parsed.text() : ttsText,
                VoiceCallService.isVideoCall(token, getSender()), parsed, options.expression())) {
            LOGGER.warn("[HuhuTalk] Video reply rejected: unsupported wave claim");
            observe("rejected_unsupported_wave_claim", chatText, ttsText);
            VoiceCallService.failReply(token, VoiceCallProtocol.ErrorCode.CHAT_FAILED);
            return;
        }
        String cleanChat = VoiceCallCues.parse(chatText).text();
        if (video) {
            cleanChat = VoiceExpression.stripQwenTags(cleanChat).strip();
            if (cleanChat.isEmpty()) cleanChat = VoiceExpression.stripQwenTags(parsed.text()).strip();
        }
        if (!video || !cleanChat.isBlank()) {
            manager.addAssistantHistory(new ResponseChat(cleanChat, parsed.text()).toString());
            archive(server, cleanChat);
        }
        VoiceCallService.deliverReply(token, parsed, options.instruction(),
                options.expression());
    }

    private void archive(MinecraftServer server, String replyText) {
        ArchiveTurnContext turn = getArchiveTurn();
        EntityMaid maid = getMaid();
        if (turn == null || maid == null) {
            return;
        }
        try {
            ArchiveService.recordMaidReply(server, maid, turn,
                    replyArchiveMessageId, replyText);
        } catch (ArchiveException exception) {
            LOGGER.error("[HuhuTalk] 通话女仆回复归档失败 turnId={}", turn.turnId(), exception);
        }
    }

    @Override
    public void onFailure(HttpRequest request, Throwable throwable, int errorCode) {
        MinecraftServer server = currentServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> fail(server));
            return;
        }
        fail(server);
    }

    private void fail(MinecraftServer server) {
        if (!server.isSameThread() || !finished.compareAndSet(false, true)) {
            return;
        }
        if (!isCurrent(server) || !VoiceCallService.isActive(token)) {
            return;
        }
        closePhoneSource();
        VoiceCallService.failReply(token, VoiceCallProtocol.ErrorCode.CHAT_FAILED);
    }

    @Override
    public void onFunctionCall(Message choice, LLMClient client) {
        // LLM 回调可能来自异步线程：必须先回到 currentServer 的主线程，再重新核对
        // player/token 后调用 super，绝不能在异步线程直接读服务状态或执行工具。
        MinecraftServer server = currentServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> functionCallOnMain(server, choice, client));
            return;
        }
        functionCallOnMain(server, choice, client);
    }

    private void functionCallOnMain(MinecraftServer server, Message choice, LLMClient client) {
        // 挂断/中断/超时后旧回调不得再发起新的工具调用；已提交的异步世界工具不追溯回滚。
        if (!server.isSameThread() || !isCurrent(server) || !VoiceCallService.isActive(token)) {
            return;
        }
        super.onFunctionCall(choice, client);
    }

    @Override
    public void refreshWaitingChatBubble(String summary) {
        // 通话不创建/刷新世界等待气泡。
    }

    public void refreshWaitingChatBubble(Component summaryComponent) {
        // 通话不创建/刷新世界等待气泡。
    }

    private MinecraftServer currentServer() {
        ServerPlayer sender = getSender();
        return sender == null ? null : sender.getServer();
    }

    private boolean isCurrent(MinecraftServer server) {
        ServerPlayer sender = getSender();
        return sender != null && sender.getServer() == server
                && server.getPlayerList().getPlayer(sender.getUUID()) == sender;
    }

    private void closePhoneSource() {
        EntityMaid maid = getMaid();
        if (maid != null) {
            PhoneChatSourceController.close(maid);
        }
    }
}
