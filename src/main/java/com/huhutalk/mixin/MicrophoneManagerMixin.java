package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.client.sound.record.MicrophoneManager;
import com.huhutalk.client.voice.CallSpeechInput;
import com.huhutalk.phone.voice.VoiceInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.sound.sampled.AudioFormat;
import java.util.function.Consumer;

@Mixin(value = MicrophoneManager.class, remap = false)
public abstract class MicrophoneManagerMixin {

    @ModifyVariable(method = "startRecord", at = @At("HEAD"), argsOnly = true)
    private static Consumer<byte[]> huhutalk$captureCurrentVoiceSession(Consumer<byte[]> original) {
        return VoiceInput.wrapMicrophoneConsumer(original);
    }

    /**
     * 通话已生成完整 WAV 时，只消费本次 prepared ticket：把 WAV 交给原 STTConsumer，
     * 然后取消真实麦克风录音。没有票据时原样执行 TLM 录音。
     */
    @Inject(method = "startRecord", at = @At("HEAD"), cancellable = true)
    private static void huhutalk$consumePreparedCallAudio(String deviceName,
                                                          AudioFormat format,
                                                          Consumer<byte[]> consumer,
                                                          CallbackInfo ci) {
        if (CallSpeechInput.consumePrepared(consumer)) {
            ci.cancel();
        }
    }
}
