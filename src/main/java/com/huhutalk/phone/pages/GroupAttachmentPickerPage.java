package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.phone.PhoneOverlay;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

final class GroupAttachmentPickerPage extends PhonePage {
    private static final String STICKER_FOLDER = "textures/chat_bubble/maid_emoji";

    private record Entry(String photo, ResourceLocation sticker, int sourceWidth, int sourceHeight) {
        byte[] read() throws IOException {
            if (photo != null) return PhotoLibrary.readBytes(photo);
            var resource = Minecraft.getInstance().getResourceManager().getResource(sticker).orElseThrow();
            try (var input = resource.open()) {
                return input.readNBytes(PlayerImageMessageProtocol.MAX_IMAGE_BYTES + 1);
            }
        }
    }

    private final GroupChatPage chat;
    private final MessageType type;
    private List<Entry> entries = List.of();

    GroupAttachmentPickerPage(GroupChatPage chat, MessageType type) {
        this.chat = chat;
        this.type = type;
    }

    @Override public void onOpen() {
        if (type == MessageType.IMAGE) {
            entries = PhotoLibrary.listGallery().stream().map(key -> new Entry(key, null, 0, 0)).toList();
            return;
        }
        var stickers = Minecraft.getInstance().getResourceManager().listResources(STICKER_FOLDER,
                id -> id.getPath().endsWith(".png"));
        var loaded = new ArrayList<Entry>();
        stickers.entrySet().stream().sorted(Comparator.comparing(entry -> entry.getKey().toString()))
                .forEach(entry -> {
                    try (var input = entry.getValue().open(); var image = NativeImage.read(input)) {
                        loaded.add(new Entry(null, entry.getKey(), image.getWidth(), image.getHeight()));
                    } catch (IOException ignored) {
                        // Skip unreadable resource pack entries.
                    }
                });
        entries = loaded;
    }

    @Override protected String title() {
        return GroupChatPage.label(type == MessageType.IMAGE ? "media.gallery" : "media.stickers");
    }

    private final PhoneList<Entry> list = new PhoneList<>() {
        @Override protected List<Entry> items() { return entries; }
        @Override protected int itemHeight() { return PhoneText.px(type == MessageType.IMAGE ? 60 : 42); }

        @Override protected void renderItem(GuiGraphics graphics, int index, Entry entry, int x, int y,
                                            int w, int h, boolean hovered) {
            var texture = entry.photo() == null ? entry.sticker() : PhotoLibrary.getOrLoadTexture(entry.photo());
            if (texture == null) return;
            int[] size = entry.photo() == null ? new int[]{entry.sourceWidth(), entry.sourceHeight()}
                    : PhotoLibrary.getTextureSize(entry.photo());
            PhoneImages.drawFit(graphics, texture, x + 2, y + 2, w - 4, h - 4, size[0], size[1]);
        }

        @Override protected void onItemClick(int index, Entry entry) {
            byte[] bytes;
            try {
                bytes = entry.read();
            } catch (IOException failure) {
                chat.groupMediaFailed();
                return;
            }
            if (bytes == null) {
                chat.groupMediaFailed();
                return;
            }
            byte[] scaled = PhotoLibrary.downscalePng(bytes, 512);
            if (scaled == null) {
                chat.groupMediaFailed();
                return;
            }
            PhoneOverlay.popPage();
            chat.sendMedia(type, scaled);
        }
    };

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        list.setViewport(0, 0, w, h);
        list.render(graphics, x, y);
        if (entries.isEmpty()) {
            PhoneText.drawCenteredIn(graphics, font(), GroupChatPage.label("media.empty"),
                    x, y, w, PhoneText.px(25), colors().textSecondary(), PhoneText.scale(0.85f));
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        return list.mouseClicked(x, y, button, action);
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        return y >= contentTop() && list.mouseScrolled(delta);
    }
}
