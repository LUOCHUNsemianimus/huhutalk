package com.huhutalk.integration.maid.mixin.targets;

import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.task.MaidFollowOwnerTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 让仍可继续执行的“单个铁锭”委托暂时压过普通跟随主人。
 *
 * <p>注入点位于 {@code MaidFollowOwnerTask.start} 读取 {@code getRestrictRadius()} 之前，
 * 也就是呼吸紧急救援分支之后：紧急救援、游泳、主人失效/召回、守家、坐下和危险目标
 * 都先按原逻辑处理；只有 {@link AgentGoalService#shouldYieldFollowOwner(EntityMaid)}
 * 明确授权时才取消普通跟随/传送分支。目标结束、阻塞、取消、过期、卸载或召回后该
 * 查询立即返回 false，下一 tick 的跟随恢复原有行为。</p>
 */
@Mixin(MaidFollowOwnerTask.class)
public abstract class MaidFollowOwnerTaskMixin {

    @Inject(
            method = "start(Lnet/minecraft/server/level/ServerLevel;"
                    + "Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;J)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/"
                            + "EntityMaid;getRestrictRadius()F"),
            cancellable = true
    )
    private void huhutalk$yieldFollowForFirstIron(ServerLevel level, EntityMaid maid,
                                                  long gameTime, CallbackInfo ci) {
        if (MaidPicnicMovement.ownsMovement(maid) || AgentGoalService.shouldYieldFollowOwner(maid)) {
            ci.cancel();
        }
    }
}
