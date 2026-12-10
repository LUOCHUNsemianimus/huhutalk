package com.huhutalk.mixin;

import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 私聊「极高性能」人物画路需要在离屏 pass 内临时关闭实体阴影，并在异常/正常返回后
 * 恢复调用前的真实值。
 *
 * <p>NeoForge 21.1.243 的 {@link EntityRenderDispatcher} 只有
 * {@code setRenderShadow(boolean)}，没有读取 {@code shouldRenderShadow} 的公开方法；
 * 继续无条件写 {@code true} 会覆盖同一帧世界 pass 或其它调用方设置的状态。
 * 这里只增加一个只读 accessor，不新增行为、不改变其它字段。
 */
@Mixin(EntityRenderDispatcher.class)
public interface EntityRenderDispatcherPortraitAccessor {
    @Accessor("shouldRenderShadow")
    boolean huhutalk$shouldRenderShadow();
}
