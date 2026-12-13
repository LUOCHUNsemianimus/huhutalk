package com.huhutalk;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.context.GameContextRegister;
import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.api.ILittleMaid;
import com.github.tartaricacid.touhoulittlemaid.api.bauble.IMaidBauble;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.api.LittleMaidExtension;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.GeckoEntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.github.tartaricacid.touhoulittlemaid.item.bauble.BaubleManager;
import com.huhutalk.client.render.PhoneInHandLayer;
import com.huhutalk.core.agent.AgentGoalBeginTool;
import com.huhutalk.core.agent.AgentGoalCancelTool;
import com.huhutalk.core.agent.AgentGoalObserveTool;
import com.huhutalk.core.agent.AgentNavigateTool;
import com.huhutalk.core.agent.AgentReturnToOwnerTool;
import com.huhutalk.core.agent.AgentMineTool;
import com.huhutalk.core.agent.AgentReachInteractTool;
import com.huhutalk.core.agent.AgentProspectStairsTool;
import com.huhutalk.core.agent.AgentGatherStoneTool;
import com.huhutalk.core.agent.AgentGatherLogTool;
import com.huhutalk.core.agent.AgentAutonomousWork;
import com.huhutalk.core.agent.AgentNativeFishing;
import com.huhutalk.core.agent.TaskAutonomousWork;
import com.huhutalk.core.archive.GetPhoneMessageTool;
import com.huhutalk.core.archive.SearchPhoneHistoryTool;
import com.huhutalk.core.chat.CommentMaidSpaceTool;
import com.huhutalk.core.chat.ReplyMaidSpaceTool;
import com.huhutalk.core.chat.ListMaidSpacePostsTool;
import com.huhutalk.core.chat.MaidPhoneContexts;
import com.huhutalk.core.chat.SendEmoteTool;
import com.huhutalk.core.move.MoveToTool;
import com.huhutalk.core.move.TaskMoveTo;
import com.huhutalk.core.supply.TaskRemoteSupply;
import com.huhutalk.core.transfer.SendItemTool;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.common.MinecraftForge;

/**
 * 车万女仆(TLM)扩展入口。
 * <p>
 * 通过 {@link LittleMaidExtension} 注解被 TLM 扫描发现（见 AnnotatedInstanceUtil），
 * 需要提供无参构造。这里把本模组的手机物品绑定为女仆配饰，
 * 使它们能被放入女仆配饰栏，并被 {@code BaubleItemHandler.containsItem} 检测到。
 */
@LittleMaidExtension
public class HuhuTalkTLMExtension implements ILittleMaid {
    private static boolean agentListenersRegistered;

    @Override
    public void bindMaidBauble(BaubleManager manager) {
        manager.bind(HuhuTalkItems.PHONE_WATCH.get(), new PhoneBauble());
        manager.bind(HuhuTalkItems.PHONE_SMART.get(), new PhoneBauble());
    }

    private static final class PhoneBauble implements IMaidBauble {
        @Override
        public boolean syncClient(EntityMaid maid, ItemStack baubleItem) {
            return true;
        }

        @Override
        public void onTick(EntityMaid maid, ItemStack baubleItem) {
            // The phone ticket manager owns the per-tick behavior.
        }
    }

    @Override
    public void addMaidTask(TaskManager manager) {
        manager.add(TaskAutonomousWork.INSTANCE);
        if (!agentListenersRegistered) {
            MinecraftForge.EVENT_BUS.addListener(AgentAutonomousWork::onMaidTick);
            AgentNativeFishing.listen();
            agentListenersRegistered = true;
        }
        manager.add(TaskMoveTo.INSTANCE);
        // 远程补给：主人血量/饱食度低时自动从她背包里出东西（需求 2.1，图标金苹果）
        manager.add(TaskRemoteSupply.INSTANCE);
        manager.add(com.huhutalk.integration.maid.MaidPicnicMovement.TASK);
    }

    @Override
    public void registerAITool(ToolRegister register) {
        register.register(new MoveToTool());
        register.register(new SendEmoteTool());
        if (com.huhutalk.integration.gazette.PublicGazetteIssues.isAvailable()) {
            register.register(new com.huhutalk.core.news.WorldNewsTool());
        }
        register.register(new ListMaidSpacePostsTool());
        register.register(new ReplyMaidSpaceTool());
        register.register(new CommentMaidSpaceTool());
        register.register(new com.huhutalk.core.chat.SetMaidSpaceVisibilityTool());
        register.register(new com.huhutalk.core.chat.PublishMaidPhotoTool());
        register.register(new com.huhutalk.core.chat.FileMaidAlbumPhotoTool());
        register.register(new com.huhutalk.core.chat.MaidAgreementTool());
        register.register(new com.huhutalk.core.chat.TakeMaidSelfieTool());
        register.register(new com.huhutalk.core.voice.SendVoiceTool());
        register.register(new com.huhutalk.core.voice.AdjustVideoCameraTool());
        // 传文件（M→P）：女仆把自己身上/隙间里的物品发给主人，主人聊天里点气泡领取
        register.register(new SendItemTool());
        // 手机归档检索/按 ID 读取；只允许 HuhuTalk 手机会话，quote=true 才挂引用
        register.register(new SearchPhoneHistoryTool());
        register.register(new GetPhoneMessageTool());
        register.register(new AgentGoalBeginTool());
        register.register(new AgentGoalObserveTool());
        register.register(new AgentGoalCancelTool());
        register.register(new AgentNavigateTool());
        register.register(new AgentReturnToOwnerTool());
        register.register(new AgentMineTool());
        register.register(new AgentReachInteractTool());
        register.register(new AgentProspectStairsTool());
        register.register(new AgentGatherStoneTool());
        register.register(new AgentGatherLogTool());
    }

    /**
     * 女仆的「手机 / 远程支援」常识：注册进 TLM 的上下文知识库。
     * <p>她因此<b>本来就知道</b>自己能远程支援主人，不需要在救援提示词里每次重讲一遍
     * （重讲会把她的注意力拉到"让主人看消息"上）。详见 {@link MaidPhoneContexts}。
     */
    @Override
    public void registerAIMaidContext(GameContextRegister register) {
        MaidPhoneContexts.registerAll(register);
    }

    /**
     * 给女仆的 Gecko 渲染器加一个「手机挂手上」的渲染层（仅在手机来源窗口内显示）。
     * <p>
     * 这是 TLM 的官方扩展点（{@code ILittleMaid#addAdditionGeckoMaidLayer}），
     * 由 {@code GeckoEntityMaidRenderer} 构造时回调，内部走公开的
     * {@code addGeoLayerRenderer} → {@code addLayer}。挂点用模型自带的
     * {@code RightHandLocator} 骨骼，所以**不需要改动任何模型文件**。
     * <p>
     * {@code @OnlyIn(Dist.CLIENT)}：方法签名引用了客户端类，必须标注，
     * 否则专用服务端加载本类时会因 RuntimeDistCleaner 之外的原因解析失败。
     */
    @Override
    @OnlyIn(Dist.CLIENT)
    public void addAdditionGeckoMaidLayer(GeckoEntityMaidRenderer<? extends Mob> renderer,
                                          EntityRendererProvider.Context context) {
        renderer.addGeoLayerRenderer(new PhoneInHandLayer<>(renderer, context.getItemInHandRenderer()));
    }
}
