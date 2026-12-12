package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.EntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.GeckoEntityMaidRenderer;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = EntityMaidRenderer.class, remap = false)
public interface EntityMaidVideoRendererAccessor {
    @Accessor(value = "geckoEntityMaidRenderer", remap = false)
    GeckoEntityMaidRenderer<Mob> huhutalk$videoRenderer();
}
