package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.chat.PlayerTextMessageClient;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.space.SpaceSubject;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.UUID;

final class SpaceDisplay {
    private SpaceDisplay() {}

    static String name(SpaceSubject subject) {
        return name(subject, "");
    }

    static String name(SpaceSubject subject, String savedName) {
        String known = knownName(subject);
        if (!known.isEmpty()) return known;
        if (savedName != null && !savedName.isBlank()) return savedName;
        return SpacePhonePage.tr(subject.kind() == SpaceSubject.Kind.PLAYER ? "player" : "maid");
    }

    static String knownName(SpaceSubject subject) {
        var mc = Minecraft.getInstance();
        if (subject.kind() == SpaceSubject.Kind.PLAYER) {
            UUID id = UUID.fromString(subject.id());
            var connection = mc.getConnection();
            var info = connection == null ? null : connection.getPlayerInfo(id);
            if (info != null) return info.getProfile().getName();
            var player = mc.player;
            if (player != null && player.getUUID().equals(id)) return player.getGameProfile().getName();
            return PlayerTextMessageClient.knownPlayerName(id);
        }
        for (var maid : MaidListCache.getList()) {
            if (maid.stableId().equals(subject.id()) && !maid.name().isBlank()) return maid.name();
        }
        if (mc.level != null) {
            for (var entity : mc.level.entitiesForRendering()) {
                if (entity instanceof StableIdProvider maid && subject.id().equals(maid.getStableId())) {
                    return entity.getDisplayName().getString();
                }
            }
        }
        return "";
    }

    static void avatar(GuiGraphics g, SpaceSubject subject, int x, int y, int size, int fallback) {
        if (subject.kind() == SpaceSubject.Kind.PLAYER) {
            var client = Minecraft.getInstance();
            UUID id = UUID.fromString(subject.id());
            var info = client.getConnection() == null ? null : client.getConnection().getPlayerInfo(id);
            var skin = info == null ? net.minecraft.client.resources.DefaultPlayerSkin.getDefaultSkin(id)
                    : info.getSkinLocation();
            net.minecraft.client.gui.components.PlayerFaceRenderer.draw(g, skin, x, y, size);
            return;
        }
        var texture = MaidAvatarManager.getOrLoadTexture(subject.id());
        if (texture != null) {
            int[] dim = MaidAvatarManager.getTextureSize(subject.id());
            PhoneImages.withAvatarState(g, () -> PhoneImages.drawCover(g, texture, x, y, size, size, dim[0], dim[1]));
        } else {
            g.fill(x, y, x + size, y + size, fallback);
        }
    }

    static String time(long millis) {
        var locale = Minecraft.getInstance().getLanguageManager().getSelected().equals("zh_cn")
                ? java.util.Locale.SIMPLIFIED_CHINESE : java.util.Locale.US;
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale)
                .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(millis));
    }

    /** Space attachments never enter the shared gallery or disk cache. */
    static void maskCorners(GuiGraphics g, int x, int y, int w, int h, int radius, int color) {
        int r = Math.min(radius, Math.min(w, h) / 2);
        for (int row = 0; row < r; row++) {
            double dy = r - row - 0.5;
            int inset = (int) Math.round(r - Math.sqrt(r * r - dy * dy));
            if (inset == 0) break;
            int top = y + row;
            int bottom = y + h - 1 - row;
            g.fill(x, top, x + inset, top + 1, color);
            g.fill(x + w - inset, top, x + w, top + 1, color);
            g.fill(x, bottom, x + inset, bottom + 1, color);
            g.fill(x + w - inset, bottom, x + w, bottom + 1, color);
        }
    }

    record Texture(ResourceLocation id, int width, int height) {
        static Texture load(byte[] png) throws IOException {
            NativeImage image = NativeImage.read(new ByteArrayInputStream(png));
            var id = new ResourceLocation(HuhuTalk.MOD_ID, "space/" + UUID.randomUUID());
            var texture = new Texture(id, image.getWidth(), image.getHeight());
            Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(image));
            return texture;
        }

        void release() { Minecraft.getInstance().getTextureManager().release(id); }

        void drawCover(GuiGraphics g, int x, int y, int w, int h) {
            PhoneImages.drawCover(g, id, x, y, w, h, width, height);
        }

        void draw(GuiGraphics g, int x, int y, int w, int h) {
            PhoneImages.drawFit(g, id, x, y, w, h, width, height);
        }
    }
}
