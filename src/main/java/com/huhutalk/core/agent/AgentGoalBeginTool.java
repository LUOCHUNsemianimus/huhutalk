package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 在真实普通手机文本回合里为当前女仆建立一个服务端目标。
 *
 * <p>目标文本不由模型重复输入：工具直接使用本轮回调保存的真实玩家原话。
 * 只有通过共用校验的当前在线手机文本会话可以调用；语音、图片、系统注入等入口拒绝。</p>
 */
public class AgentGoalBeginTool implements ITool<AgentGoalBeginTool.Result> {

    public static final String TOOL_ID = "huhutalk_agent_goal_begin";

    private static final Codec<Result> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("item", "").forGetter(Result::item),
            Codec.INT.optionalFieldOf("count", 0).forGetter(Result::count)
    ).apply(instance, Result::new));

    private static final String TOOL_DESC = """
            Start one server-side goal for this maid when the master clearly asks her to do a real
            in-world job (for example gathering a resource, going somewhere, or fetching something).
            For the exact request 寻找矿洞并撤离, start a goal using this tool.
            Single-block orders can use the literal format 放置 圆石 x y z or 破坏 石头 x y z.
            Do NOT call this for casual chat, questions, or vague wishes.
            The server already has the master's actual request text for this phone turn.
            For messages starting with %s or %s followed by a job, call this same tool.
            The server reads the mode marker directly from the player's message.
            For %s, supported gathering orders (1-64) include specific logs, stems, wood, planks,
            crops, sweet berries, sand, red sand, clay balls and clay blocks. One iron ingot
            (item minecraft:iron_ingot, count 1) is also supported.
            Supply the exact requested item registry ID and count. Ask for clarification if the
            item or quantity is ambiguous. The server finds resources and runs the job.
            The maid walks back to the master with the iron ingot in her backpack for manual pickup.
            Use the iron_return status in goal observation to distinguish production from arrival.
            For enchanted book orders, including named enchantments and levels in Chinese, call
            this tool without item and count. The server validates the order from the master’s text.
            For other messages omit item and count.
            Only one goal per maid may be active. If a goal already exists this returns busy with its
            goal_id. Only overwrite when the owner's message starts with 换任务： or replace task:,
            followed by a new job. Otherwise the owner can clear the current task first.
            For an autonomous job, acknowledge a successful registration and finish this chat turn.
            The server starts background planning after your reply; do not repeatedly observe or
            try to complete the job inside this chat turn.
            The result contains the goal_id needed by huhutalk_agent_goal_observe/cancel.
            """.formatted(AgentDelegation.LIMITED_PREFIX, AgentDelegation.UNLIMITED_PREFIX,
                    AgentDelegation.UNLIMITED_PREFIX).trim();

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
        root.addProperties("item", StringParameter.create().setDescription("Exact supported item registry ID for an unlimited-perception order"), false);
        root.addProperties("count", IntegerParameter.create().setDescription("Requested number of items"), false);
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
                    "begin_goal is only usable during a normal online HuhuTalk phone text chat. "
                            + "Nothing was created.", toolCallId);
        }
        return callback.addToolResult(AgentGoalService.begin(phone, result), toolCallId);
    }

    public record Result(String item, int count) {
        public static final Result INSTANCE = new Result("", 0);
    }
}
