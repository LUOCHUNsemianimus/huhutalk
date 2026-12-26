package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

final class ChatVoiceBubble {
    private static final int[] WAVE_HEIGHTS = {40, 68, 92, 55, 100, 74, 48, 86, 62, 100, 44, 78};

    private ChatVoiceBubble() {}

    static void draw(GuiGraphics g, Font font, VoiceMessageRef ref, VoicePlaybackSession.State state,
                     boolean isPlayer, int left, int top, int width, int height) {
        if (width <= 0 || height <= 0) return;
        float textScale = PhoneText.scale(0.85f);
        // 紧凑高度下先按比例收横向留白；极窄时退到最小间距，优先保住播放图标与时长。
        int padX = Math.min(Math.max(1, PhoneText.px(6)), Math.max(1, width / 6));
        int gap = Math.min(Math.max(1, PhoneText.px(4)), Math.max(1, width / 12));
        int iconSize = Math.max(6, height - PhoneText.px(10));
        if (padX * 2 + iconSize + gap + 1 > width) {
            padX = 1;
            gap = 1;
            iconSize = Math.max(1, Math.min(iconSize, width - 3));
        }
        // 文案与图标各占一端；极窄时继续收小横距与图标，先让时长/状态文案放得下。
        String fullStatus = voiceStatusText(state, ref);
        int fullStatusW = PhoneText.width(font, fullStatus, textScale);
        int textMaxW = Math.max(0, width - padX * 2 - iconSize - gap);
        if (textMaxW < fullStatusW) {
            padX = 1;
            gap = 1;
            int slot = Math.max(0, width - 2 - iconSize - gap);
            if (slot < fullStatusW) {
                iconSize = Math.max(3, Math.min(iconSize, width - 2 - gap - fullStatusW));
            }
            textMaxW = Math.max(0, width - padX * 2 - iconSize - gap);
        }
        iconSize = Math.max(1, Math.min(iconSize, Math.max(1, width - 3)));
        textMaxW = Math.max(0, width - padX * 2 - iconSize - gap);
        String status = PhoneText.truncate(font, fullStatus, textMaxW, textScale);
        int textW = PhoneText.width(font, status, textScale);
        int iconX = isPlayer
                ? left + width - padX - iconSize
                : left + padX;
        int textX = isPlayer
                ? left + padX
                : left + width - padX - textW;
        int textY = top + (height - PhoneText.height(font, textScale)) / 2;

        PhoneText.draw(g, font, status, textX, textY, 0xFFFFFFFF, textScale);
        drawVoiceGlyph(g, state, iconX, top + (height - iconSize) / 2,
                iconSize, 0xFFFFFFFF);

        int waveGap = Math.max(1, gap / 2);
        int waveLeft = isPlayer ? textX + textW + waveGap : iconX + iconSize + waveGap;
        int waveRight = isPlayer ? iconX - waveGap : textX - waveGap;
        drawVoiceWaveform(g, waveLeft, top, waveRight - waveLeft, height, isPlayer);
    }

    private static long voiceSeconds(VoiceMessageRef ref) {
        if (ref == null) {
            return 1L;
        }
        return Math.max(1L, (ref.durationMillis() + 999L) / 1000L);
    }

    private static String voiceStatusText(VoicePlaybackSession.State state, VoiceMessageRef ref) {
        return switch (state) {
            case LOADING -> PhoneText.tr("gui.huhutalk.chat.voice_loading");
            case FAILED -> PhoneText.tr("gui.huhutalk.chat.voice_play_failed");
            default -> PhoneText.tr("gui.huhutalk.chat.voice_seconds", voiceSeconds(ref));
        };
    }

    private static void drawVoiceGlyph(GuiGraphics g, VoicePlaybackSession.State state,
                                       int x, int y, int size, int color) {
        if (state == VoicePlaybackSession.State.PLAYING) {
            int barW = Math.max(1, size / 3);
            int gap = Math.max(1, size / 5);
            int left = x + (size - (barW * 2 + gap)) / 2;
            g.fill(left, y, left + barW, y + size, color);
            g.fill(left + barW + gap, y, left + barW * 2 + gap, y + size, color);
            return;
        }
        if (state == VoicePlaybackSession.State.LOADING) {
            int dot = Math.max(1, size / 4);
            int gap = Math.max(1, size / 5);
            int total = dot * 3 + gap * 2;
            int left = x + (size - total) / 2;
            int top = y + (size - dot) / 2;
            for (int i = 0; i < 3; i++) {
                int dx = left + i * (dot + gap);
                g.fill(dx, top, dx + dot, top + dot, color);
            }
            return;
        }
        if (state == VoicePlaybackSession.State.FAILED) {
            int barW = Math.max(1, size / 4);
            int left = x + (size - barW) / 2;
            g.fill(left, y + 1, left + barW, y + size - Math.max(2, size / 3), color);
            g.fill(left, y + size - Math.max(1, size / 6), left + barW, y + size, color);
            return;
        }
        // IDLE / PAUSED：实心右向三角。
        for (int i = 0; i < size; i++) {
            int half = size / 2;
            int len = Math.max(1, half - Math.abs(i - half));
            g.fill(x, y + i, x + len, y + i + 1, color);
        }
    }

    /**
     * 密集白色声纹：柱数按可用宽度与字体缩放动态计算，窄气泡按可用宽度收窄/减柱。
     * 柱宽取最小可见像素 {@code PhoneText.px(1)}；所有柱共用同一底边，紧凑高度下缩小纵向
     * 内边距以保留高低变化；玩家侧左右镜像，总绘制不越界。
     */
    private static void drawVoiceWaveform(GuiGraphics g, int left, int top, int width, int height,
                                          boolean mirrored) {
        if (width <= 0) {
            return;
        }
        // 固定不规则高度序列（百分比），循环采样；镜像时反向取值即可左右对称。
        int barW = Math.max(1, PhoneText.px(1));
        int minGap = Math.max(1, PhoneText.px(2));
        // 按「柱宽 + 最小间隙」估算能放下的柱数，柱宽与间隙都随 PhoneText 缩放。
        int count = Math.max(1, (width + minGap) / (barW + minGap));
        if (barW > width) {
            barW = width;
            count = 1;
        }
        // 剩余宽度均分进间隙；柱数按最小间隙估算，所以间隙不会再小于 1 像素。
        int gap = count > 1 ? Math.max(1, (width - count * barW) / (count - 1)) : 0;
        int total = count * barW + (count - 1) * gap;
        int start = left + Math.max(0, (width - total) / 2);
        // 紧凑气泡高度只有一行文字左右：收紧上下留白，底边仍对齐，柱高保留明显起伏。
        int vPad = Math.max(0, Math.min(Math.max(1, PhoneText.px(2)), (height - 2) / 2));
        int maxH = Math.max(2, height - vPad * 2);
        int bottom = top + height - vPad;
        int color = 0xE6FFFFFF;
        for (int i = 0; i < count; i++) {
            int seq = i % WAVE_HEIGHTS.length;
            int factor = WAVE_HEIGHTS[mirrored ? WAVE_HEIGHTS.length - 1 - seq : seq];
            int barH = Math.max(2, maxH * factor / 100);
            int x = start + i * (barW + gap);
            int y = bottom - barH;
            g.fill(x, y, x + barW, bottom, color);
        }
    }
}
