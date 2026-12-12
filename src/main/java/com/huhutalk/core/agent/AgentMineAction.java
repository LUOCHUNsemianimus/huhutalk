package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * 旧铁矿开采工具的执行入口。
 *
 * <p>{@link AgentGoalService} 已完成当前目标、所有权、维度、边界、距离、已加载区块和
 * “没有运行中的导航”判断。实际采集与掉落证明由 {@link AgentResourceAction} 与原木/石头
 * 共用；本类保留旧工具只允许铁矿的边界和既有 JSON 字段，避免出现第二套破坏/拾取路径。</p>
 */
final class AgentMineAction {

    /** 从女仆眼睛到目标方块中心的最大距离（格）。 */
    static final double MAX_REACH = AgentResourceAction.MAX_REACH;

    private AgentMineAction() {
    }

    static String execute(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target) {
        return AgentResourceAction.execute(level, maid, goal, target);
    }
}
