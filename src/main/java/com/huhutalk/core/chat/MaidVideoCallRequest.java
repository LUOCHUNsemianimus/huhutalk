package com.huhutalk.core.chat;

import java.util.Locale;

final class MaidVideoCallRequest {
    private MaidVideoCallRequest() {}

    static boolean matches(String text) {
        if (text == null) return false;
        String phrase = text.strip().toLowerCase(Locale.ROOT).replaceFirst("[。！!？?.]+$", "").strip();
        return switch (phrase) {
            case "给我打视频", "给我打个视频", "给我打个视频电话", "给我打视频电话",
                 "请给我打视频", "请给我打个视频", "请给我打个视频电话", "请给我打视频电话",
                 "你给我打个视频", "你给我打个视频电话", "能给我打个视频吗", "能给我打个视频电话吗",
                 "video call me", "please video call me", "can you video call me" -> true;
            default -> false;
        };
    }
}
