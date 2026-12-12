package com.huhutalk.client.assist;

import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.common.voice.VoiceIds;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

public final class AskAiMaidVoiceRead {
    public record Fact(String id, String source) {}

    private static final Set<String> FOLLOW_UPS = Set.of("还有呢", "还有吗", "然后呢", "继续", "再详细点",
            "more", "what else", "anything else", "and then", "go on");

    private AskAiMaidVoiceRead() {}

    public static CompletableFuture<VoiceSettingsClient.Reply> request(String maidId) {
        return VoiceSettingsClient.snapshot(maidId);
    }

    public static boolean wantsState(String question) {
        String q = question.toLowerCase(Locale.ROOT);
        if (q.matches("(?s).*(how to|how do|how can|怎么|如何|怎样).*")) return false;
        return q.matches("(?s).*(音色|声线|声音|\\bvoice\\b|timbre).*")
                && q.matches("(?s).*(当前|现在|目前|生效|什么|哪个|current|effective|which|what voice).*");
    }

    public static boolean shortFollowUp(String question) {
        return FOLLOW_UPS.contains(question.toLowerCase(Locale.ROOT).strip().replaceFirst("[。！？.!?]+$", ""));
    }

    public static Fact project(VoiceSettingsClient.Reply reply) {
        if (reply == null || !reply.ok() || reply.snapshot() == null || !reply.snapshot().canEditMaid()) return null;
        var snapshot = reply.snapshot();
        String effective;
        try {
            effective = VoiceIds.validate(snapshot.effectiveVoiceId());
        } catch (VoiceException invalid) {
            return null;
        }
        String override = snapshot.maidVoiceId();
        String source = "live_settings_voice_unknown";
        if (effective.equals(override)) source = "live_settings_voice_override";
        else if ((override == null || override.isBlank()) && effective.equals(snapshot.defaultVoiceId())) {
            source = VoiceIds.DEFAULT_VOICE.equals(effective) ? "live_settings_voice_default" : "live_settings_voice_global";
        }
        return new Fact(effective, source);
    }
}
