package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.mojang.serialization.Codec;

/**
 * 在当前 LLM 工具回合里读取当前目标与女仆附近有限、已加载的真实服务端观察。
 *
 * <p>观察只覆盖女仆附近固定半径与数量的已加载区域，不触发区块加载、不扫描全服、
 * 不读取玩家私有信息或其他维度。未开采/未拾取时不会返回完成状态或实物进度。</p>
 */
public class AgentGoalObserveTool implements ITool<AgentGoalObserveTool.Result> {

    public static final String TOOL_ID = "huhutalk_agent_goal_observe";

    private static final Codec<Result> CODEC = Codec.unit(Result.INSTANCE);

    private static final String TOOL_DESC = """
            Read the maid's current server-side goal and a bounded, real observation of her immediate
            loaded surroundings. Use it after beginning a goal, before deciding what to do next, and
            after an action to check what actually changed.
            The result includes the goal status, dimension, position, day/night, local light, health,
            aggregated backpack contents, and raw block-state samples around the maid's feet. The
            backpack reports slots read/total, total items, distinct types, and per-type counts, with
            explicit truncation flags when slot or item-type caps are reached. Nearby samples only
            count air at feet/head and water/lava at feet inside loaded chunks; they do NOT test
            walkability, paths, support, collision, or notable blocks.
            Up to six iron-ore blocks matched by the Minecraft iron-ore tag are listed when they are
            inside the nearby loaded range and have a clear conservative air corridor from the maid's
            eyes. Each ore sample reports its block id and observed position. Occluded or unconfirmed
            lines are omitted without any candidate or occlusion counts, and hidden blocks do not
            consume the visible-sample allowance. If a seventh visible block is found, the scan stops
            and the result is marked ores.more_visible. Chunks in the scan area that are not loaded
            are skipped and reported through unloaded_positions, ores.chunks, and the unknown list;
            they are never loaded for this tool. Ore samples are observations only: they do NOT mean
            the ore is reachable, mineable, reserved, or obtained.
            Unknown or partially unavailable fields are explicitly marked unknown; ores.partial means
            the bounded scan hit unloaded positions or a position/visible-result cap, not that hidden
            ore was counted.
            This is a read-only snapshot: not mining or picking anything up does NOT mean the goal is
            complete, and the result carries no fabricated completion or item progress.
            Stable failures include no_active_goal, goal_invalidated, and chunk_unavailable.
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
                    "observe_goal is only usable during a normal online HuhuTalk phone text chat. "
                            + "Nothing was read.", toolCallId);
        }
        return callback.addToolResult(AgentGoalService.observe(phone), toolCallId);
    }

    public record Result() {
        public static final Result INSTANCE = new Result();
    }
}
