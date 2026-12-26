package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneRow;
import com.huhutalk.api.phone.ui.PhoneSlider;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import net.minecraft.client.StringSplitter;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class SettingsMicrophoneLayoutTest {
    private static final int WIDTH = 101;
    private static final int HEIGHT = 132;

    @Test
    public void narrowMicrophoneRowsFitAndUseTheirDrawnControlBounds() throws Exception {
        var fontScale = HuhuTalkClientSettings.class.getDeclaredField("uiFontScale");
        fontScale.setAccessible(true);
        float previous = fontScale.getFloat(null);
        try {
            for (float scale : new float[]{0.5f, 1f, 2f}) {
                fontScale.setFloat(null, scale);
                verifyRows();
            }
        } finally {
            fontScale.setFloat(null, previous);
        }
    }

    private void verifyRows() {
        MeasuringFont font = new MeasuringFont();
        int margin = SettingsPage.settingsCardPad(WIDTH);
        int width = WIDTH - 2 * margin;
        int viewHeight = HEIGHT - 34 - SettingsPage.settingsBottomInset(true, 60);
        assertEquals(98, viewHeight);

        PhoneSwitch auto = new PhoneSwitch();
        PhoneSlider gate = new PhoneSlider();
        PhoneSlider quiet = new PhoneSlider();
        var saved = new AtomicReference<Double>();
        quiet.onCommit(saved::set);

        PhoneRow autoRow = PhoneRow.of("Automatic speech recognition", auto)
                .pad(2).adaptiveLabel(() -> "Auto");
        PhoneRow help = PhoneRow.of("When off, hold V to talk and release to transcribe.")
                .pad(2).labelScale(0.8f).adaptiveLabel(null);
        PhoneRow gateRow = PhoneRow.of("Threshold -30 dB", gate)
                .pad(2).adaptiveLabel(() -> "Gate -30 dB");
        PhoneRow quietRow = PhoneRow.of("Stop after 600 ms of silence", quiet)
                .pad(2).adaptiveLabel(() -> "Quiet 600 ms");

        int y = 0;
        for (PhoneRow row : List.of(autoRow, help, gateRow, quietRow)) {
            row.layout(font, margin, y, width);
            assertTrue(font.lineCount >= 1 && font.lineCount <= 3);
            assertTrue(row.height() >= font.lineCount + 2);
            y += row.height() + 1;
        }
        assertTrue(help.y() > autoRow.y() + autoRow.height());
        assertTrue(gateRow.y() > help.y() + help.height());
        assertTrue(quiet.x() + quiet.width() <= WIDTH - margin);
        assertTrue(quiet.y() + quiet.height() <= quietRow.y() + quietRow.height());
        assertFalse(quietRow.mousePressed(quiet.x() - 1, quiet.y(), 0));
        assertTrue(quietRow.mousePressed(quiet.x() + quiet.width() / 2.0, quiet.y(), 0));
        assertTrue(quietRow.mouseReleased(quiet.x(), quiet.y(), 0));
        assertEquals(0.5, saved.get(), 0.001);
        assertTrue(autoRow.mousePressed(auto.x() + 1, auto.y() + 1, 0));
        assertTrue(auto.value());
    }

    /** Uses Minecraft wrapping with deterministic advances and no client or glyph textures. */
    private static final class MeasuringFont extends Font {
        private final StringSplitter splitter = new StringSplitter((codePoint, style) -> codePoint == ' ' ? 4 : 6);
        int lineCount;

        MeasuringFont() {
            super(id -> null, false);
        }

        @Override
        public int width(String text) {
            return (int) splitter.stringWidth(text);
        }

        @Override
        public List<FormattedCharSequence> split(FormattedText text, int width) {
            var lines = splitter.splitLines(text, width, Style.EMPTY);
            lineCount = lines.size();
            return lines.stream().map(line -> FormattedCharSequence.EMPTY).toList();
        }
    }
}
