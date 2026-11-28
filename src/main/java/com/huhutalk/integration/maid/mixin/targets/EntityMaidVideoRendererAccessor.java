package com.huhutalk.integration.maid.mixin.targets;

import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.EntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.GeckoEntityMaidRenderer;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 女仆视频探针需要越过 {@link EntityMaidRenderer} 包装器读取其实际委托的
 * {@link GeckoEntityMaidRenderer}。只读访问，不改变包装器渲染流程。
 */
@Mixin(EntityMaidRenderer.class)
public interface EntityMaidVideoRendererAccessor {

    @Accessor("geckoEntityMaidRenderer")
    GeckoEntityMaidRenderer<Mob> huhutalk$geckoEntityMaidRenderer();
}
