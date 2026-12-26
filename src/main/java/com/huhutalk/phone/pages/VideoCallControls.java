package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.network.transport.PacketTransport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.UUID;

final class VideoCallControls {
    static final int ANSWER = 0xFF168466;
    static final int HANGUP = 0xFFE63558;
    static final int MUTED = 0xFFFFD6E4;
    static final int DISABLED = 0xFF655D6B;
    static final int NEUTRAL = 0xFF504158;
    static final int INK = 0xFFFFFAFD;

    private VideoCallControls() {}

    static boolean hasServerChannel() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.getConnection().isConnected()
                && PacketTransport.supports(connection.getConnection());
    }

    static void backdrop(GuiGraphics g, int x, int y, int width, int height) {
        g.fillGradient(x, y, x + width, y + height, 0xFF51334F, 0xFF201D31);
    }

    static void portrait(GuiGraphics g, int x, int y, int size, Runnable avatar) {
        if (size <= 0) return;
        int halo = Math.max(2, size / 12);
        PhoneShapes.fillRoundedRect(g, x - halo, y - halo, size + halo * 2, size + halo * 2,
                size / 2 + halo, 0x24FFB9DB);
        PhoneShapes.fillRoundedRect(g, x - 1, y - 1, size + 2, size + 2, size / 2 + 1, 0xFFFADBE9);
        if (avatar != null) ModernInbox.round(g, x, y, size, avatar);
    }

    static int identity(GuiGraphics g, UUID peer, String name, int x, int y, int width, int availableHeight) {
        int size = Math.min(90, Math.min(width, availableHeight) * 6 / 7);
        if (size < 8) return y;

        int halo = Math.max(2, size / 12);
        if (size + 2 * halo > width || size + 2 * halo > availableHeight) return y;

        int left = x + (width - size) / 2;
        int top = y + halo;
        var connection = Minecraft.getInstance().getConnection();
        if (peer != null && connection != null && connection.getPlayerInfo(peer) != null) {
            portrait(g, left, top, size, () -> PhoneImages.drawPlayerHead(g, peer, left, top, size));
        } else {
            portrait(g, left, top, size, null);
            ModernInbox.initial(g, left, top, size, name);
        }
        return top + size + halo;
    }

    static void circle(GuiGraphics g, Font font, String label, CallIcon icon,
                       int x, int y, CallControlLayout.Bounds bounds, int color, float scale, boolean hover) {
        int left = x + bounds.x();
        int top = y + bounds.y();
        int size = bounds.width();
        if (size < 5) return;
        if (hover && color != DISABLED) {
            PhoneShapes.fillRoundedRect(g, left - 1, top - 1, size + 2, size + 2, size / 2 + 1, 0xB8FFF2F9);
        }
        PhoneShapes.fillRoundedRect(g, left, top, size, size, size / 2, color);
        int ink = color == MUTED ? 0xFF902448 : color == DISABLED ? 0xFFD7CBD6 : INK;
        if (icon == null) {
            float captionScale = Math.min(scale, Math.min(
                    (size - 4f) / Math.max(1, font.width(label)), (size - 4f) / font.lineHeight));
            PhoneText.drawCenteredIn(g, font, label, left, top, size, size, ink, captionScale);
            return;
        }
        int side = Math.round(size * (color == ANSWER || color == HANGUP ? .57f : .51f));
        if (!ModernInk.callIcon(g, icon, left + size / 2f, top + size / 2f, side, ink)) {
            int inset = (size - side) / 2;
            PhoneShapes.fillRoundedRect(g, left + inset - 1, top + inset - 1,
                    side + 2, side + 2, side / 2 + 1, INK);
            g.flush();
            icon.draw(g, left + inset, top + inset, side);
        }
    }

    static void button(GuiGraphics g, Font font, String label, CallIcon icon, int x, int y,
                       int width, int height, int color, float scale) {
        if (width < 5 || height < 5) return;
        PhoneShapes.fillRoundedRect(g, x + 1, y + 1, width - 2, height - 2, (height - 2) / 2, color);
        int ink = color == MUTED ? 0xFF902448 : color == DISABLED ? 0xFFD7CBD6 : INK;
        int inset = Math.max(2, PhoneText.px(4));
        int size = Math.min(height - 4, PhoneText.px(10));
        int gap = Math.max(2, PhoneText.px(3));
        int textWidth = width - 2 * inset;
        if (icon != null && size > 0 && PhoneText.width(font, label, scale) + size + gap <= textWidth) {
            int left = x + (width - PhoneText.width(font, label, scale) - size - gap) / 2;
            if (!ModernInk.callIcon(g, icon, left + size / 2f, y + height / 2f, size, ink)) {
                PhoneShapes.fillRoundedRect(g, left - 1, y + (height - size) / 2 - 1,
                        size + 2, size + 2, (size + 2) / 2, INK);
                g.flush();
                icon.draw(g, left, y + (height - size) / 2, size);
            }
            x = left + size + gap;
            width = PhoneText.width(font, label, scale);
        } else {
            label = PhoneText.truncate(font, label, textWidth, scale);
        }
        PhoneText.drawCenteredIn(g, font, label, x, y, width, height, ink, scale);
    }
}
