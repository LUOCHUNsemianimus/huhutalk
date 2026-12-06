package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.client.render.CallIcon;
import net.minecraft.client.gui.GuiGraphics;

final class VideoCallControls {
    enum Icon {
        MINIMIZE(CallIcon.MINIMIZE), FLIP(CallIcon.FLIP), INTERRUPT(CallIcon.INTERRUPT),
        MIC(CallIcon.MIC), SPEAKER(CallIcon.SPEAKER), ANSWER(CallIcon.ANSWER), HANGUP(CallIcon.HANGUP);

        private final CallIcon glyph;

        Icon(CallIcon glyph) {
            this.glyph = glyph;
        }

        CallIcon glyph(boolean muted) {
            if (muted && this == MIC) return CallIcon.MIC_MUTED;
            if (muted && this == SPEAKER) return CallIcon.SPEAKER_MUTED;
            return glyph;
        }
    }

    record Button(int x, int y, int size) {
        boolean hit(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + size && mouseY >= y && mouseY < y + size;
        }

        void draw(GuiGraphics graphics, int originX, int originY, Icon icon, int color, boolean muted) {
            int left = originX + x;
            int top = originY + y;
            PhoneShapes.fillRoundedRect(graphics, left, top, size, size, size / 2, color);
            icon.glyph(muted).drawCentered(graphics, left, top, size, size, Math.max(1, size * 4 / 5));
        }
    }

    static final int NEUTRAL = 0xFFF9F5F6;
    static final int DISABLED = 0xFFAD9FA6;
    static final int MUTED = 0xFFFFC2CE;
    static final int ANSWER = CallIcon.ANSWER_BACKGROUND;
    static final int HANGUP = CallIcon.HANGUP_BACKGROUND;

    private VideoCallControls() {}

    static Button bottomButton(int width, int height, int size, int gap, int margin, int count, int index) {
        int groupWidth = count * size + (count - 1) * gap;
        return new Button((width - groupWidth) / 2 + index * (size + gap), height - margin - size, size);
    }
}
