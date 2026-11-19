package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 在匹配的当前目标下执行一次有界的近距铁矿开采。
 *
 * <p>只接受真实普通在线手机文本回调；目标必须是当前 {@code goal_id} 指定的、女仆眼睛
 * 四格以内、同维度且已加载的 {@code BlockTags.IRON_ORES} 方块。主手必须是适配该方块
 * 的正确镐，且没有仍在运行的导航。工具只返回本次实际发生的破坏、真实掉落实体与库存
 * 净增证据；掉落未取或背包不足会明确标为 partial/unproven，不宣称完成。</p>
 */
public class AgentMineTool implements ITool<AgentMineTool.Result> {

    public static final String TOOL_ID = "huhutalk_agent_mine";

    private static final String GOAL_ID = "goal_id";
    private static final String X = "x";
    private static final String Y = "y";
    private static final String Z = "z";

    private static final Codec<Result> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf(GOAL_ID).forGetter(Result::goalId),
            Codec.INT.fieldOf(X).forGetter(Result::x),
            Codec.INT.fieldOf(Y).forGetter(Result::y),
            Codec.INT.fieldOf(Z).forGetter(Result::z)
    ).apply(instance, Result::new));

    private static final String TOOL_DESC = """
            Mine one nearby iron-ore block under the current server-side goal.
            Pass the exact current goal_id and the ore's x,y,z in the maid's current dimension.
            The maid must have no navigation still running, the ore must be within 4 blocks of her
            eyes, inside the world border and build height, in already-loaded terrain, and reachable
            through a clear conservative air corridor from her eyes. Only blocks in the Minecraft
            iron-ore tag are accepted. Her main hand must already hold a pickaxe that is correct for
            this block; this tool never equips or switches items.
            On success it performs one real block break, spawns the real drops, lets the maid pick
            them up, and uses one point of tool durability. It does NOT teleport, load chunks, or
            repeat the break on a second call.
            Returns status mined with block_before/block_after, tool damage, and pickup evidence.
            pickup.status is complete only when every spawned drop entity decreased and the maid
            inventory gained the same items in this call. drop_remaining or a full inventory is
            partial or unproven, and an unproven drop stays in the world. Stable failures include
            no_active_goal, goal_id_mismatch, goal_invalidated, target_too_far,
            target_out_of_bounds, target_chunk_unloaded, navigation_in_progress,
            external_navigation, target_not_iron_ore, wrong_tool, target_not_visible,
            destroy_not_permitted, and block_not_broken.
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
        StringParameter goalId = StringParameter.create()
                .setDescription("The exact current goal_id from begin_goal or observe_goal");
        IntegerParameter x = IntegerParameter.create().setDescription("Iron ore X coordinate");
        IntegerParameter y = IntegerParameter.create().setDescription("Iron ore Y coordinate");
        IntegerParameter z = IntegerParameter.create().setDescription("Iron ore Z coordinate");
        root.addProperties(GOAL_ID, goalId);
        root.addProperties(X, x);
        root.addProperties(Y, y);
        root.addProperties(Z, z);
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
                    "mine is only usable during a normal online HuhuTalk phone text chat. "
                            + "No block was changed.", toolCallId);
        }
        return callback.addToolResult(
                AgentGoalService.mine(phone, result.goalId(), result.x(), result.y(), result.z()),
                toolCallId);
    }

    public record Result(String goalId, int x, int y, int z) {
    }
}
