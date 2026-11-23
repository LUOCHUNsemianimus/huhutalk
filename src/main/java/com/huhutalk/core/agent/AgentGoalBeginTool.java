package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.mojang.serialization.Codec;

/**
 * 在真实普通手机文本回合里为当前女仆建立一个服务端目标。
 *
 * <p>目标文本不由模型重复输入：工具直接使用本轮回调保存的真实玩家原话。
 * 只有通过共用校验的当前在线手机文本会话可以调用；语音、图片、系统注入等入口拒绝。</p>
 */
public class AgentGoalBeginTool implements ITool<AgentGoalBeginTool.Result> {

    public static final String TOOL_ID = "huhutalk_agent_goal_begin";

    private static final Codec<Result> CODEC = Codec.unit(Result.INSTANCE);

    private static final String TOOL_DESC = """
            Start one server-side goal for this maid when the master clearly asks her to do a real
            in-world job (for example gathering a resource, going somewhere, or fetching something).
            For the exact request 寻找矿洞并撤离, start a goal using this tool.
            Single-block orders can use the literal format 放置 圆石 x y z or 破坏 石头 x y z.
            Do NOT call this for casual chat, questions, or vague wishes.
            No parameters: the server already has the master's actual request text for this phone
            turn, so never retype or invent the goal text.
            Only one goal per maid may be active. If a goal already exists this returns busy with its
            goal_id; do not overwrite it. To change the goal, cancel the current one first.
            For an autonomous job, acknowledge a successful registration and finish this chat turn.
            The server starts background planning after your reply; do not repeatedly observe or
            try to complete the job inside this chat turn.
            The result contains the goal_id needed by huhutalk_agent_goal_observe/cancel.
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
        return callback.addToolResult(AgentGoalService.begin(phone), toolCallId);
    }

    public record Result() {
        public static final Result INSTANCE = new Result();
    }
}
