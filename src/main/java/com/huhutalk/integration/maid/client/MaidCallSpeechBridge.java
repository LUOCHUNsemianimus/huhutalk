package com.huhutalk.integration.maid.client;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.ResponseCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTApiType;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTConfig;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTSite;
import com.github.tartaricacid.touhoulittlemaid.client.sound.record.MicrophoneManager;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.Mixer;
import java.net.http.HttpRequest;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Adapts optional maid speech services for callers that have checked mod presence. */
public final class MaidCallSpeechBridge {
    private MaidCallSpeechBridge() {
    }

    public static Mixer.Info microphoneInfo(AudioFormat format) {
        return MicrophoneManager.getMicrophoneInfo(format);
    }

    public static BiConsumer<Consumer<String>, Runnable> configuredRecognizer() {
        STTSite site = resolveSite();
        return site == null ? null : (onSuccess, onFailure) -> startRecord(site, onSuccess, onFailure);
    }

    private static void startRecord(STTSite site, Consumer<String> onSuccess, Runnable onFailure) {
        ResponseCallback<String> callback = new ResponseCallback<>() {
            @Override
            public void onSuccess(String text) {
                onSuccess.accept(text);
            }

            @Override
            public void onFailure(HttpRequest request, Throwable throwable, int errorCode) {
                onFailure.run();
            }
        };
        site.client().startRecord(new STTConfig(), callback);
    }

    private static STTSite resolveSite() {
        try {
            if (!AIConfig.STT_ENABLED.get()) {
                return null;
            }
            STTApiType type = AIConfig.STT_TYPE.get();
            if (type == null) {
                return null;
            }
            STTSite site = AvailableSites.getSTTSite(type.getName());
            return site != null && site.enabled() ? site : null;
        } catch (Throwable throwable) {
            return null;
        }
    }
}
