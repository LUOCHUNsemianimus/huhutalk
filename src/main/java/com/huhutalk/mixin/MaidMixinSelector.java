package com.huhutalk.mixin;

import java.util.List;
import java.util.Set;
import net.minecraftforge.fml.loading.FMLLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class MaidMixinSelector implements IMixinConfigPlugin {
    private static final Set<String> MAID_MIXINS = Set.of(
            "EntityMaidMixin", "MaidTrackingMixin", "ChatBubbleManagerMixin", "PlayerListRescueMixin",
            "GeckoMaidEntityMixin", "GeckoModelLoaderMixin", "GeckoLayerMaidHeldMixin", "MicrophoneManagerMixin",
            "MaidMouthBedrockModelMixin", "MaidMouthGeckoRendererMixin", "ChatBubbleRendererMixin",
            "EntityMaidVideoRendererAccessor", "MaidWirelessStorageMixin", "MaidFarmHarvestMixin", "MaidAgreementWirelessMixin");

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String mixin = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return !MAID_MIXINS.contains(mixin) || FMLLoader.getLoadingModList().getModFileById("touhou_little_maid") != null;
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo info) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo info) {}
}
