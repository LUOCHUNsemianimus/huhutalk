package com.huhutalk.mixin;

import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.render.PhonePlayerPose;
import com.mojang.math.Axis;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import org.joml.Vector3f;
import com.huhutalk.init.HuhuTalkItems;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 自拍 pass 里隐藏<b>本地玩家自己举着的那台</b> PHONE_SMART 的第三方手持渲染。
 *
 * <h2>为什么需要它</h2>
 * 自拍离屏 pass（{@link SelfieCameraTarget} 的 {@code renderSelfie}）会完整渲染本地玩家模型。
 * 本地玩家主手/副手举着手机时，{@code ItemInHandLayer.renderArmWithItem} 会把手机本体
 * 以第三人称姿态画在胸前 —— 这是"前置镜头"视角，本机手机本体不应进入画面
 * （否则就成了"用外置镜子拍自己举着手机"）。
 *
 * <h2>它只做什么</h2>
 * 仅当四个条件同时成立时取消这一次物品渲染：
 * <ul>
 *   <li>自拍 pass 正在执行（{@link SelfieCameraTarget#isPlayerSelfiePass()}）；</li>
 *   <li>被渲染的实体就是本地玩家（{@code entity == Minecraft.getInstance().player}）；</li>
 *   <li>被渲染的物品是 PHONE_SMART；</li>
 *   <li>被渲染的手臂就是 {@link SelfieCameraTarget#selfieArm} 选出的持机手。</li>
 * </ul>
 * 只取消"举着的那台手机"：<b>另一侧手持物品照常按正常动作显示</b>，
 * 空手/非持机手完全不受影响；第一人称手持手机（{@link com.huhutalk.client.render.ProPhoneHandRenderer}）
 * 不受影响，其他玩家、其他物品、其他实体全部照常。
 */
@Mixin(ItemInHandLayer.class)
public abstract class ItemInHandLayerSelfieMixin {

    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void huhutalk$hideSelfiePhone(LivingEntity entity, ItemStack stack, ItemDisplayContext context,
                                          HumanoidArm arm, PoseStack poses, MultiBufferSource buffers,
                                          int packedLight, CallbackInfo ci) {
        if (!SelfieCameraTarget.isPlayerSelfiePass() && entity instanceof AbstractClientPlayer player
                && PhonePlayerPose.current == player && stack.is(HuhuTalkItems.PHONE_SMART.get())
                && arm == SelfieCameraTarget.selfieArm(player)) {
            int code = PhonePlayerPose.code(player);
            Object parent = ((ItemInHandLayer<?, ?>) (Object) this).getParentModel();
            if (code != 0 && parent instanceof HumanoidModel<?> model) {
                HumanoidArm usedArm = player.getUsedItemHand() == InteractionHand.MAIN_HAND
                        ? player.getMainArm() : player.getMainArm().getOpposite();
                boolean twoHands = (code & 1) != 0 && !(player.isUsingItem() && usedArm != arm);
                Vector3f center = huhutalk$palm(arm == HumanoidArm.RIGHT ? model.rightArm : model.leftArm, arm);
                if (twoHands) {
                    HumanoidArm other = arm.getOpposite();
                    center.add(huhutalk$palm(other == HumanoidArm.RIGHT ? model.rightArm : model.leftArm, other)).mul(0.5F);
                } else {
                    center.x *= 0.9F;
                }
                poses.pushPose();
                try {
                    poses.translate(center.x, center.y - ((code & 1) == 0 ? 0.10F : 0.065F), center.z);
                    poses.mulPose(Axis.YP.rotation(Mth.clamp(model.head.yRot, -0.6F, 0.6F)));
                    poses.translate(0.0F, 0.0F, -0.145F);
                    poses.mulPose(Axis.ZP.rotationDegrees(180.0F + 90.0F * PhonePlayerPose.gripProgress(player, code)));
                    poses.scale(1.7F, 1.7F, 1.7F);
                    poses.translate(0.0F, 0.03125F, 0.0F);
                    Minecraft.getInstance().getItemRenderer().renderStatic(stack, ItemDisplayContext.NONE, packedLight,
                            OverlayTexture.NO_OVERLAY, poses, buffers, player.level(), player.getId());
                } finally {
                    poses.popPose();
                }
                ci.cancel();
                return;
            }
        }
        if (!SelfieCameraTarget.isPlayerSelfiePass()
                || entity != Minecraft.getInstance().player
                || !stack.is(HuhuTalkItems.PHONE_SMART.get())) {
            return;
        }
        if (arm == SelfieCameraTarget.selfieArm(Minecraft.getInstance().player)) {
            ci.cancel();
        }
    }
    private static Vector3f huhutalk$palm(ModelPart arm, HumanoidArm side) {
        PoseStack local = new PoseStack();
        arm.translateAndRotate(local);
        return local.last().pose().transformPosition(new Vector3f(
                side == HumanoidArm.RIGHT ? -1.0F / 16.0F : 1.0F / 16.0F, 9.5F / 16.0F, 0.0F));
    }

}
