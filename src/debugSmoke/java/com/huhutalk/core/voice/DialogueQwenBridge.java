package com.huhutalk.core.voice;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Debug-only bridge for an explicitly supplied credential and the loopback fixture. */
public final class DialogueQwenBridge {
    public static final String VOICE = "qwen-audio-3.0-tts-plus-bailian-8895f2525a7846d993dc986612b749d1";
    private static final Pattern KEY = Pattern.compile("sk-[A-Za-z0-9_-]+");

    private DialogueQwenBridge() { }

    public static byte[] synthesize(String file, String text, String instruction, Runnable onRequest) throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of(file));
        String contents;
        if (bytes.length >= 2 && (bytes[0] & 255) == 0xff && (bytes[1] & 255) == 0xfe) {
            contents = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        } else if (bytes.length >= 2 && (bytes[0] & 255) == 0xfe && (bytes[1] & 255) == 0xff) {
            contents = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        } else {
            contents = new String(bytes, StandardCharsets.UTF_8);
        }
        Matcher matcher = KEY.matcher(contents);
        if (!matcher.find()) throw new IllegalArgumentException("credential key missing");
        String key = matcher.group();
        if (matcher.find()) throw new IllegalArgumentException("credential key is not unique");
        BailianVoiceCredentials credentials = BailianVoiceCredentials.fromConfiguredKey(key);
        onRequest.run();
        return QwenTtsClient.production(() -> credentials).synthesize(text, VOICE, instruction).get().mp3();
    }

    public static QwenTtsClient loopback(HttpClient http, URI endpoint,
                                         QwenTtsClient.VoiceDownloadPolicy policy) {
        return new QwenTtsClient(http, endpoint, policy, BailianVoiceCredentials::load,
                Duration.ofSeconds(100), Duration.ofSeconds(110));
    }
}
