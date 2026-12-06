package com.huhutalk;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.context.GameContextRegister;
import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.api.ILittleMaid;
import com.github.tartaricacid.touhoulittlemaid.api.bauble.IMaidBauble;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.world.item.ItemStack;
import com.github.tartaricacid.touhoulittlemaid.api.LittleMaidExtension;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.GeckoEntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.github.tartaricacid.touhoulittlemaid.item.bauble.BaubleManager;
import com.huhutalk.integration.maid.client.MaidGeckoLayerRegistration;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.core.agent.AgentGoalBeginTool;
import com.huhutalk.core.agent.AgentGatherStoneTool;
import com.huhutalk.core.agent.AgentGatherLogTool;
import com.huhutalk.core.agent.AgentAutonomousWork;
import com.huhutalk.core.agent.AgentNativeFishing;
import com.huhutalk.core.agent.TaskAutonomousWork;
import net.neoforged.neoforge.common.NeoForge;
import com.huhutalk.core.agent.AgentGoalCancelTool;
import com.huhutalk.core.agent.AgentGoalObserveTool;
import com.huhutalk.core.agent.AgentMineTool;
import com.huhutalk.core.agent.AgentReachInteractTool;
import com.huhutalk.core.agent.AgentProspectStairsTool;
import com.huhutalk.core.agent.AgentNavigateTool;
import com.huhutalk.core.agent.AgentReturnToOwnerTool;
import com.huhutalk.core.archive.GetPhoneMessageTool;
import com.huhutalk.core.archive.SearchPhoneHistoryTool;
import com.huhutalk.core.chat.MaidPhoneContexts;
import com.huhutalk.core.chat.SendEmoteTool;
import com.huhutalk.core.chat.SetMaidSpaceVisibilityTool;
import com.huhutalk.core.chat.CommentMaidSpaceTool;
import com.huhutalk.core.chat.ListMaidSpacePostsTool;
import com.huhutalk.core.chat.ReplyMaidSpaceTool;
import com.huhutalk.core.chat.TakeMaidSelfieTool;
import com.huhutalk.core.chat.PublishMaidPhotoTool;
import com.huhutalk.core.voice.SendVoiceTool;
import com.huhutalk.core.voice.AdjustVideoCameraTool;
import com.huhutalk.core.move.MoveToTool;
import com.huhutalk.core.move.TaskMoveTo;
import com.huhutalk.core.supply.TaskRemoteSupply;
import com.huhutalk.core.transfer.SendItemTool;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.world.entity.Mob;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 车万女仆(TLM)扩展入口。
 * <p>
 * 通过 {@link LittleMaidExtension} 注解被 TLM 扫描发现（见 AnnotatedInstanceUtil），
 * 需要提供无参构造。这里把本模组的手机物品绑定为女仆配饰，
 * 使它们能被放入女仆配饰栏，并被 {@code BaubleItemHandler.containsItem} 检测到。
 */
@LittleMaidExtension
public class HuhuTalkTLMExtension implements ILittleMaid {

    @Override
    public void bindMaidBauble(BaubleManager manager) {
        manager.bind(HuhuTalkItems.PHONE_WATCH.get(), new PhoneBauble());
        manager.bind(HuhuTalkItems.PHONE_SMART.get(), new PhoneBauble());
    }

    private static final class PhoneBauble implements IMaidBauble {
        @Override
        public boolean syncClient(EntityMaid maid, ItemStack stack) {
            return true;
        }

        @Override
        public void onTick(EntityMaid maid, ItemStack stack) {
            // 手机无逐 tick 行为；票据管理器负责加载。
        }
    }

    @Override
    public void addMaidTask(TaskManager manager) {
        manager.add(TaskMoveTo.INSTANCE);
        manager.add(MaidPicnicMovement.TASK);
        manager.add(TaskAutonomousWork.INSTANCE);
        NeoForge.EVENT_BUS.addListener(AgentAutonomousWork::onMaidTick);
        AgentNativeFishing.listen();
        // 远程补给：主人血量/饱食度低时自动从她背包里出东西（需求 2.1，图标金苹果）
        manager.add(TaskRemoteSupply.INSTANCE);
    }

    @Override
    public void registerAITool(ToolRegister register) {
        register.register(new MoveToTool());
        register.register(new SendEmoteTool());
        // 传文件（M→P）：女仆把自己身上/隙间里的物品发给主人，主人聊天里点气泡领取
        register.register(new SendItemTool());
        // 手机归档检索/按 ID 读取；只允许 HuhuTalk 手机会话，quote=true 才挂引用
        register.register(new SearchPhoneHistoryTool());
        register.register(new GetPhoneMessageTool());
        com.huhutalk.core.news.WorldNewsTool.create().ifPresent(register::register);
        // 手机语音：女仆可自主选择发一条独立语音，主人点击气泡才播放（后台排队，不自动 TTS）
        register.register(new SendVoiceTool());
        register.register(new AdjustVideoCameraTool());
        // 手机自拍：普通在线手机聊天里请求为女仆拍一张真实模型 + 身后世界的独立图片消息
        register.register(new TakeMaidSelfieTool());
        register.register(new PublishMaidPhotoTool(false));
        register.register(new PublishMaidPhotoTool(true));
        register.register(new SetMaidSpaceVisibilityTool());
        register.register(new ListMaidSpacePostsTool());
        register.register(new CommentMaidSpaceTool());
        register.register(new ReplyMaidSpaceTool());
        register.register(new com.huhutalk.core.chat.MaidAgreementTool());
        // Agent 目标：仅在真实普通在线手机文本回合内建立/观察/取消一个服务端目标；
        // 观察只读女仆附近已加载区域，本卡不执行挖掘或拾取动作。
        register.register(new AgentGoalBeginTool());
        register.register(new AgentGoalObserveTool());
        register.register(new AgentGoalCancelTool());
        // 导航动作：只在匹配当前目标时排队，由服务端 tick 推进并给出实际终止原因。
        register.register(new AgentNavigateTool());
        register.register(new AgentReturnToOwnerTool());
        // 近距开采：只在匹配当前目标、无活动导航且主手镐适配时破坏一个铁矿，
        // 并用真实掉落实体与库存净增共同返回拾取证据。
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
        MaidGeckoLayerRegistration.register(renderer, context);
    }
}
