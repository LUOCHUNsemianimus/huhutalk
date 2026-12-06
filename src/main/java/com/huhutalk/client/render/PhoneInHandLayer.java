package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.GeoLayerRenderer;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.IGeoEntityRenderer;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.ILocationModel;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.util.RenderUtils;
import com.huhutalk.client.PhoneChatSourceCache;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.VoiceCallClientState;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.init.MaidPhoneTier;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * 把手机模型挂到女仆右手上的渲染层（「使用手机」动画期间显示）。
 *
 * <h2>挂点：模型自带的 {@code RightHandLocator} 骨骼</h2>
 * TLM 的 gecko 模型里每个女仆模型都自带一根 {@code RightHandLocator} 骨骼
 * （父级链 {@code RightHand → RightForeArm → RightArm → Arm → UpperBody …}）。
 * {@link RenderUtils#prepMatrixForLocator} 会沿这条父级链把每一根骨骼的
 * rotation / position / scale 依次应用到 PoseStack 上，因此：
 * <ul>
 *   <li>手机**自动继承整套手臂动画**（包括我们在 {@code huhutalk_phone_*} 里写的
 *       {@code RightArm} / {@code RightForeArm} 关键帧），不需要额外计算；</li>
 *   <li>如果想让手机相对手再偏一点/转一点，**直接在动画 JSON 里加 {@code RightHandLocator} 的
 *       position/rotation 关键帧**即可，逐帧可控 —— TLM 自己的 {@code use_mainhand:spyglass}
 *       就是这么把望远镜对准眼睛的：
 *       <pre>"RightHandLocator": { "rotation": [0.99, 0.014, -180.2], "position": [0, -2, 1.5] }</pre></li>
 *   <li>该骨骼的 scale 为 0 时（{@code prepMatrixForLocator} 返回 true）本层不渲染，可当作显示开关。</li>
 * </ul>
 *
 * <h2>可调的三层数值（按"由粗到细"排列）</h2>
 * <ol>
 *   <li><b>手机本体相对手的出厂朝向</b>：物品模型 JSON 的 {@code display.thirdperson_righthand}
 *       （rotation / translation / scale）。属于美术资源，改它不用改 Java。</li>
 *   <li><b>本层的基准变换</b>：{@link #BASE_TRANSLATE_Y} / {@link #BASE_TRANSLATE_Z} /
 *       {@link #BASE_ROTATE_X} / {@link #SCALE} —— 与 TLM {@code GeckoLayerMaidHeld} 保持一致，
 *       因为物品渲染器期望"手部局部坐标系"。改这几个常量即可整体挪动手机。</li>
 *   <li><b>逐帧微调</b>：动画 JSON 里 {@code RightHandLocator} 的关键帧（级别最高，覆盖上面两者）。</li>
 * </ol>
 *
 * <h2>与 TLM 自带手持层的分工</h2>
 * {@code GeckoLayerMaidHeld} 已经在 {@code RightHandLocator}/{@code LeftHandLocator} 上渲染
 * **女仆真正手持的物品**。两者用的是同一根骨骼，不能同时画，所以按下述规则二选一：
 * <ul>
 *   <li><b>手机窗口开着</b> → 本层画手机;TLM 那一层由
 *       {@code GeckoLayerMaidHeldMixin} 把**右手**的手持物压掉（左手/副手不受影响）。</li>
 *   <li><b>窗口关着</b> → 本层不画,手持物照常由 TLM 渲染。</li>
 * </ul>
 * 判定入口是 {@link #isUsingPhone(Entity)}，两边共用同一个条件。
 *
 * <h2>本地语音/视频通话姿势</h2>
 * 除发消息窗口外，发起者视角里已接通、stableId 匹配的女仆也会持机：视频页
 * （{@link VideoCallPage} 在当前导航栈页）用视频姿势，其余通话页用语音贴耳姿势。
 * 手机界面隐藏时 {@link PhoneOverlay#getCurrentPage()} 仍是栈顶页，所以模式不丢；
 * 切回非视频页即回到语音姿势。拨号/失败/挂断只认 {@link VoiceCallClientState.Status#ACTIVE}，
 * 因此不会误触发。手机本体、挂点和渲染仍完全复用本层，未新增网络或通话状态。
 */
public class PhoneInHandLayer<T extends Mob, R extends IGeoEntityRenderer<T>> extends GeoLayerRenderer<T, R> {

    /** 与 TLM {@code GeckoLayerMaidHeld} 相同的基准变换（物品渲染器需要"手部局部系"） */
    private static final float BASE_TRANSLATE_Y = -0.0625F;
    private static final float BASE_TRANSLATE_Z = -0.1F;
    private static final float BASE_ROTATE_X = -90.0F;
    /** 手机整体缩放（1.0 = 与手持物品同比例；真正的尺寸旋钮是模型自带的 display.scale） */
    private static final float SCALE = 1.0F;

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static String lastDiag = "";
    private static long lastDiagAt = 0L;

    /** 诊断日志：同一条消息最多每 5 秒打一次，避免刷屏 */
    private static void diag(String msg) {
        long now = System.currentTimeMillis();
        if (msg.equals(lastDiag) && now - lastDiagAt < 5000L) {
            return;
        }
        lastDiag = msg;
        lastDiagAt = now;
        LOGGER.info("[HuhuTalk/Hand] {}", msg);
    }

    private final ItemInHandRenderer itemInHandRenderer;

    public PhoneInHandLayer(R entityRendererIn, ItemInHandRenderer itemInHandRenderer) {
        super(entityRendererIn);
        this.itemInHandRenderer = itemInHandRenderer;
    }

    @Override
    public GeoLayerRenderer<T, R> copy(R entityRendererIn) {
        return new PhoneInHandLayer<>(entityRendererIn, this.itemInHandRenderer);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, int packedLight,
                       T entity, float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks,
                       float netHeadYaw, float headPitch) {
        if (!(entity instanceof EntityMaid maid)) {
            diag("skip: entity is not EntityMaid");
            return;
        }
        // 只在「手机来源窗口」内渲染 —— 与 huhutalk_phone_* 动画用的是同一个客户端窗口缓存，
        // 因此手机的出现/消失天然与 raise/hold/lower 同步，不需要额外同步协议。
        String stableId = (maid instanceof StableIdProvider provider) ? provider.getStableId() : null;
        boolean callPose = isCallPose(maid);
        if (VideoCallView.isMaidCamera(maid)
                || !(callPose || PhoneChatSourceCache.isActive(stableId))) {
            diag("skip: chat window/call inactive, stableId=" + stableId);
            return;
        }
        // 主手物品此时已被 {@code GeckoLayerMaidHeldMixin} 隐藏掉了（她正拿着手机，
        // 不该再画一件手持物），所以这里**不再**因「主手非空」早退 ——
        // 否则女仆手里只要拿着工具/武器，手机就永远看不到。
        // 两者用的是同一根 RightHandLocator，必须"要么画手持物、要么画手机"，由谁来画
        // 完全取决于手机窗口是否开着（见 isUsingPhone）。
        ItemStack phone = phoneOf(maid);
        if (phone.isEmpty()) {
            // 客户端看不到手机 = 服务端没把配饰同步下来。dump 出客户端这份配饰栏的内容，
            // 一眼就能区分「客户端配饰栏是空的」和「同步了但物品不对」。
            diag("skip: maid has no phone tier (PhoneHelper.getPhoneTier), clientBaubles=" + baubleDump(maid));
            return;
        }
        ILocationModel geoModel = getLocationModel(entity);
        if (geoModel == null) {
            diag("skip: getLocationModel returned null");
            return;
        }
        if (geoModel.rightHandBones().isEmpty()) {
            diag("skip: rightHandBones() empty (model has no RightHandLocator)");
            return;
        }
        // 世界通话缺右臂姿势所需骨骼时，不画手机也不改骨骼，让基础动画和原手持物保持原样。
        if (callPose && !hasCallArmBones(geoModel)) {
            diag("skip: call pose needs RightArm/RightForeArm bones");
            return;
        }

        // 大正视频通话使用手机挂点校准，并按通话角度做镜头微调。
        boolean wineFoxVideo = MaidVideoPhoneRig.isWineFox(maid) && isCallVideoPose(maid);
        boolean wineFoxRail = wineFoxVideo;
        PoseStack headStack = null;
        if (wineFoxRail) {
            headStack = new PoseStack();
            headStack.last().pose().set(poseStack.last().pose());
            RenderUtils.prepMatrixForLocator(headStack, geoModel.headBones());
        }
        poseStack.pushPose();
        boolean scaleIsZero = RenderUtils.prepMatrixForLocator(poseStack, geoModel.rightHandBones());
        if (!scaleIsZero) {
            if (wineFoxRail) {
                MaidVideoPhoneRig.apply(poseStack, headStack.last().pose());
                if (wineFoxVideo) {
                    MaidVideoPhoneRig.applyOffsets(poseStack, VoiceCallClient.videoCameraAngles(stableId));
                }
            } else {
                poseStack.translate(0, BASE_TRANSLATE_Y, BASE_TRANSLATE_Z);
                poseStack.mulPose(Axis.XP.rotationDegrees(BASE_ROTATE_X));
                poseStack.scale(SCALE, SCALE, SCALE);
            }
            this.itemInHandRenderer.renderItem(maid, phone, wineFoxRail ? ItemDisplayContext.NONE : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
                    false, poseStack, bufferSource, packedLight);
            diag("RENDERED " + phone.getItem() + " bones=" + geoModel.rightHandBones().size() + " SCALE=" + SCALE);
        } else {
            diag("skip: locator scale is zero");
        }
        poseStack.popPose();
    }

    /**
     * 该女仆此刻是否「正在用手机」：手机来源窗口开着，且客户端知道她戴着手机。
     * <p>
     * {@code GeckoLayerMaidHeldMixin} 用它来**隐藏女仆右手上的真实手持物** ——
     * 手机和手持物挂的是同一根 {@code RightHandLocator} 骨骼，只能画一个。
     * 这里的条件必须与 {@link #render} 里"真的要画手机"的条件一致，
     * 否则会出现「手持物被藏了但手机没画」的空手窗口。
     * <p>
     * 世界通话额外要求本帧手机实际可绘制：手机配饰存在、右臂姿势所需骨骼存在、
     * {@code RightHandLocator} 链可用且缩放不把挂点压成空。缺任一项时保留基础动画
     * 和原有右手手持物。离屏相机/探针仍沿用原判据，不改变其完整构图。
     *
     * @param entity   任意实体；非 {@link EntityMaid} 一律返回 false
     * @param geoModel 本帧实际参与渲染的 Gecko 模型；离屏相机判据不依赖它
     */
    public static boolean isUsingPhone(Entity entity, ILocationModel geoModel) {
        if (!(entity instanceof EntityMaid maid)) {
            return false;
        }
        if (VideoCallView.isMaidCamera(maid)) {
            // 离屏主体/探针（含普通女仆自拍快照）不经过本层的世界绘制，
            // 保持原有的手持物抑制语义：镜头就在手机上，不能把手机背壳画进画面。
            return hasPhone(maid);
        }
        String stableId = (maid instanceof StableIdProvider provider) ? provider.getStableId() : null;
        boolean callPose = isCallPose(maid);
        if (!callPose && !PhoneChatSourceCache.isActive(stableId)) {
            return false;
        }
        if (!hasPhone(maid) || !hasDrawableAttachment(geoModel)) {
            return false;
        }
        // 通话复用视频持机右臂；缺右臂骨骼时保守退回原行为。
        return !callPose || hasCallArmBones(geoModel);
    }

    /** 客户端是否知道该女仆佩戴了可绘制的手机物品。 */
    static boolean hasPhone(EntityMaid maid) {
        return PhoneHelper.getPhoneTier(maid) != null;
    }

    /**
     * 本帧 {@code RightHandLocator} 链是否真的能落笔：存在完整父级链且未被零缩放压掉。
     * <p>
     * 与 {@link #render} 使用同一个 {@link RenderUtils#prepMatrixForLocator} 判据，
     * 只读骨骼状态，不改动调用方的 PoseStack。
     */
    static boolean hasDrawableAttachment(ILocationModel geoModel) {
        if (geoModel == null || geoModel.rightHandBones().isEmpty()) {
            return false;
        }
        return !RenderUtils.prepMatrixForLocator(new PoseStack(), geoModel.rightHandBones());
    }

    /** 世界通话姿势需要的右臂骨骼是否齐全；缺失时保留基础动画。 */
    static boolean hasCallArmBones(ILocationModel geoModel) {
        if (!(geoModel instanceof AnimatedGeoModel animated)) {
            return false;
        }
        return animated.bones().containsKey("RightArm")
                && animated.bones().containsKey("RightForeArm");
    }

    /**
     * 本地发起者视角里，该女仆是否是「已接通通话」的对方。
     * <p>
     * 只读 {@link VoiceCallClient} 的既有已接通状态和 stableId，不读取 transcript，
     * 也不新增客户端状态。DIALING/失败/挂断/断线都返回 false。
     */
    static boolean isCallPose(Entity entity) {
        if (!(entity instanceof EntityMaid maid)
                || VoiceCallClient.status() != VoiceCallClientState.Status.ACTIVE) {
            return false;
        }
        String stableId = (maid instanceof StableIdProvider provider) ? provider.getStableId() : null;
        return stableId != null && stableId.equals(VoiceCallClient.maidId());
    }

    /**
     * 通话是否处于本地视频模式：当前导航栈页是匹配本通电话的视频页。
     * <p>
     * 隐藏手机界面不会改动栈顶页，因此仍沿用视频姿势；切回语音通话页或别的页面
     * 立刻变为语音姿势。画面档位（真实/性能）不影响模式判断。
     */
    static boolean isCallVideoPose(Entity entity) {
        return isCallPose(entity)
                && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && !page.isVoiceCall() && page.callMaidId().equals(VoiceCallClient.maidId());
    }

    /** 已接通通话且当前不是视频页 → 语音贴耳姿势。 */
    static boolean isCallVoicePose(Entity entity) {
        return isCallPose(entity) && !isCallVideoPose(entity);
    }

    /** 女仆实际佩戴的手机物品（Pro 优先）；没戴手机则不渲染。 */
    private static ItemStack phoneOf(EntityMaid maid) {
        MaidPhoneTier tier = PhoneHelper.getPhoneTier(maid);
        if (tier == MaidPhoneTier.SMART) {
            return new ItemStack(HuhuTalkItems.PHONE_SMART.get());
        }
        if (tier == MaidPhoneTier.WATCH) {
            return new ItemStack(HuhuTalkItems.PHONE_WATCH.get());
        }
        return ItemStack.EMPTY;
    }

    /** 诊断用：把客户端这份配饰栏里非空的格子列出来 */
    private static String baubleDump(EntityMaid maid) {
        var handler = maid.getMaidBauble();
        if (handler == null) {
            return "handler=null";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack stack = handler.getStackInSlot(i);
            if (!stack.isEmpty()) {
                if (sb.length() > 1) {
                    sb.append(", ");
                }
                sb.append(i).append('=').append(stack.getItem());
            }
        }
        return sb.append(']').toString();
    }
}
