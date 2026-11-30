package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.PlayerStickerCatalog;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.integration.maid.MaidModPresence;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.List;

final class GroupAvatar {
    private static final int BACKGROUND = 0xFFB0BEC5;
    private static final int[] INITIAL_COLORS = {0xFF526B88, 0xFF716086, 0xFF8B535B, 0xFF4D7165, 0xFF805E45};
    private static List<PlayerStickerCatalog.Entry> stickers = List.of();

    private GroupAvatar() {}

    static void refreshStickers() {
        stickers = MaidModPresence.isLoaded() ? PlayerStickerCatalog.list(false) : List.of();
    }

    static void draw(GuiGraphics g, Group group, int x, int y, int size) {
        g.fill(x, y, x + size, y + size, BACKGROUND);
        if (!stickers.isEmpty()) {
            var sticker = stickers.get(Math.floorMod(group.id().hashCode(), stickers.size()));
            if (Minecraft.getInstance().getResourceManager().getResource(sticker.loc()).isPresent()) {
                PhoneImages.drawFit(g, sticker.loc(), x, y, size, size, sticker.w(), sticker.h());
                return;
            }
        }
        var players = group.members().stream().filter(member -> member.actor().kind() == Kind.PLAYER).limit(9).toList();
        int columns = players.size() <= 4 ? 2 : 3;
        int tile = Math.max(1, (size - columns - 1) / columns);
        int rows = (players.size() + columns - 1) / columns;
        int top = y + (size - (rows * tile + rows - 1)) / 2;
        for (int row = 0; row < rows; row++) {
            int count = Math.min(columns, players.size() - row * columns);
            int left = x + (size - (count * tile + count - 1)) / 2;
            for (int col = 0; col < count; col++) {
                drawMember(g, players.get(row * columns + col), left + col * (tile + 1), top + row * (tile + 1), tile);
            }
        }
    }

    static void drawRoundMember(GuiGraphics g, Member member, int x, int y, int size) {
        drawRound(g, x, y, size, () -> drawMember(g, member, x, y, size));
    }

    static void drawRound(GuiGraphics g, int x, int y, int size, Runnable draw) {
        double radius = size * 0.5;
        for (int row = 0; row < size; ) {
            int inset = circleInset(row, radius);
            int end = row + 1;
            while (end < size && circleInset(end, radius) == inset) end++;
            g.enableScissor(x + inset, y + row, x + size - inset, y + end);
            try {
                draw.run();
            } finally {
                g.disableScissor();
            }
            row = end;
        }
    }

    private static int circleInset(int row, double radius) {
        double dy = row + 0.5 - radius;
        return (int) Math.round(radius - Math.sqrt(radius * radius - dy * dy));
    }

    static void drawMember(GuiGraphics g, Member member, int x, int y, int size) {
        if (member.actor().kind() == Kind.PLAYER) {
            PhoneImages.drawPlayerHead(g, member.actor().id(), x, y, size);
            return;
        }
        String id = member.actor().id().toString();
        var texture = MaidModPresence.isLoaded() ? MaidAvatarManager.getOrLoadTexture(id) : null;
        int[] dimensions = texture == null ? null : MaidAvatarManager.getTextureSize(id);
        if (texture != null && dimensions != null) {
            PhoneImages.draw(g, texture, x, y, size, size, dimensions[0], dimensions[1]);
        } else {
            int color = INITIAL_COLORS[Math.floorMod(member.actor().id().hashCode(), INITIAL_COLORS.length)];
            g.fill(x, y, x + size, y + size, color);
            String initial = member.name().strip();
            initial = initial.substring(0, initial.offsetByCodePoints(0, 1));
            var font = Minecraft.getInstance().font;
            float scale = Math.min(1f, (size - 2f) / Math.max(font.lineHeight, font.width(initial)));
            PhoneText.drawCenteredIn(g, font, initial, x, y, size, size, 0xFFFFFFFF, scale);
        }
    }
}
