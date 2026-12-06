package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.Arrays;
import java.util.List;

/**
 * 让女仆在普通手机聊天里拍一张自拍（自己的真实模型 + 身后世界）的 LLM 工具。
 *
 * <p>可选 {@code framing} 与 {@code roll}：普通 {@code portrait} 保持原默认构图；
 * 用户要求展示身后/所在环境时，模型可选择 {@code scenic} 自动选景，或显式选择
 * {@code scenic_left/scenic_center/scenic_right}。{@code roll} 是每张照片的
 * {@code +/-10} 度相对微调，最终受 {@link com.huhutalk.common.voice.VideoCameraAngles} 上限约束。
 * 本类只把本轮自拍意图挂到 {@link HuhuTalkChatCallback}，不读盘、不访问世界、不发送网络包；
 * 真正的拍摄请求要等 LLM 最终成功后才由 {@code HuhuTalkChatCallback.onSuccess}
 * 交服务端主线程做资格核对并发送。工具结果只能说“已排队”，绝不能声称已经发送或已经拍好。</p>
 */
public class TakeMaidSelfieTool implements ITool<TakeMaidSelfieTool.Result> {

    public static final String TOOL_ID = "huhutalk_take_selfie";
    private static final String FRAMING = "framing";
    private static final String ROLL = "roll";
    private static final String DEFAULT_FRAMING = MaidSelfieFraming.PORTRAIT.id();

    private static final Codec<Result> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf(FRAMING, DEFAULT_FRAMING).forGetter(Result::framing),
            Codec.INT.optionalFieldOf(ROLL, 0).forGetter(Result::roll)
    ).apply(instance, Result::new));

    private static final String TOOL_DESC = """
            Take a real selfie or a photo together and send it as a separate image message to your master's
            HuhuTalk phone chat.
            Use it when the master asks you to take/send a selfie or a photo of yourself, or when it
            naturally fits the conversation. When the master asks to take a picture together, asks
            for a group selfie, or says “一起拍照” or “合影”, use framing=group. This frames you and
            the player in this chat in the actual world and requires both of you to be nearby.
            When asked for a photo of the accompanying maids together without the player, use framing=maids.
            It includes you and up to two nearby maids following the same owner.
            Optional framing: portrait (default, normal selfie), scenic (automatically pick the best
            direction behind you and show the environment), scenic_left, scenic_center or scenic_right
            (explicit portrait position in the picture). When the master asks to see what is behind you
            or the place you are in, choose scenic or one of the explicit scenic positions.
            Optional roll is a per-photo relative tilt in degrees, limited to +/-10; omit it normally.
            Calling this tool only QUEUES the selfie for after your final reply. It has NOT been taken or
            sent yet, so never claim it is already delivered, and do not describe a fake photo.
            The selfie is an independent message, not a replacement for your normal text reply.
            One reply sends at most one photo; do not call this tool twice for the same reply.
            """.trim();

    @Override
    public String id() {
        return TOOL_ID;
    }

    @Override
    public String summary(EntityMaid maid) {
        return TOOL_DESC;
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        StringParameter framing = StringParameter.create().setDescription(
                "Optional framing. portrait keeps the normal selfie. scenic picks the background "
                        + "direction behind you automatically; scenic_left/scenic_center/scenic_right also "
                        + "fix where you appear in the picture. group puts both you and the current "
                        + "chat player in the photo when the master asks to take a picture together. "
                        + "maids includes you and up to two nearby accompanying maids, without the player.");
        framing.addEnumValues(Arrays.stream(MaidSelfieFraming.values())
                .map(MaidSelfieFraming::id).toArray(String[]::new));
        root.addProperties(FRAMING, framing, false);
        IntegerParameter roll = IntegerParameter.create().setDescription(
                "Optional relative roll in degrees for this photo, limited to +/-10. "
                        + "Omit unless the master asks for a tilt.");
        root.addProperties(ROLL, roll, false);
        return root;
    }

    @Override
    public Codec<Result> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String toolCallId, Result result, LLMCallback callback) {
        if (!(callback instanceof HuhuTalkChatCallback phone)) {
            return callback.addToolResult(
                    "take_selfie is only usable during a HuhuTalk phone chat. Nothing was queued.",
                    toolCallId);
        }
        Result value = result == null ? new Result(DEFAULT_FRAMING, 0) : result;
        MaidSelfieFraming framing = MaidSelfieFraming.fromId(value.framing());
        if (framing == null) {
            List<String> allowed = Arrays.stream(MaidSelfieFraming.values())
                    .map(MaidSelfieFraming::id).toList();
            return callback.addToolResult(
                    ITool.invalidParam(FRAMING, allowed,
                            "Unknown framing '" + value.framing() + "'"),
                    toolCallId);
        }
        int roll = MaidSelfieFraming.clampRoll(value.roll());
        return callback.addToolResult(switch (phone.attachMaidSelfieIntent(framing, roll)) {
            case ATTACHED -> "Selfie queued for after your final reply with framing=" + framing.id()
                    + " roll=" + roll + ". It has NOT been taken or sent yet; "
                    + "do not claim it was delivered. Keep your normal text reply separate.";
            case DUPLICATE -> "A selfie is already queued for this reply. It has NOT been taken or sent yet; "
                    + "do not queue it again and do not claim it was delivered.";
            case REJECTED -> "A selfie can only be queued during a normal online HuhuTalk phone chat turn. "
                    + "Nothing was queued.";
        }, toolCallId);
    }

    /** 可选取景与滚转增量的工具结果；缺省为普通自拍。 */
    public record Result(String framing, int roll) {
        public static final Result INSTANCE = new Result(DEFAULT_FRAMING, 0);
    }
}
