package com.huhutalk.mixin.maid;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.ai.manager.setting.CharacterSetting", remap = false)
public interface CharacterSettingAccessor {
    @Accessor("rawSetting")
    String huhutalk$getRawSetting();
}
