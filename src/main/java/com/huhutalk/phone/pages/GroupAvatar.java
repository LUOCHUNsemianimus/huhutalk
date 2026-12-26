package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.client.space.SpaceImagePicker;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.PhoneOverlay;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

public final class GroupAvatar {
    private static final int MAX_CACHED = 96;
    private static final LinkedHashMap<UUID, Entry> ENTRIES = new LinkedHashMap<>(16, .75f, true);
    private static ClientPacketListener connection;
    private static Entry reading;

    private static final class Entry {
        ResourceLocation texture;
        int width;
        int height;
        byte[] png;
        boolean loaded;
        int failures;
    }

    private GroupAvatar() {}

    public static void clear() {
        for (Entry entry : ENTRIES.values()) release(entry);
        ENTRIES.clear();
        reading = null;
        connection = null;
    }

    public static void invalidate(UUID group) {
        Entry entry = ENTRIES.remove(group);
        if (entry != null) release(entry);
        PhoneOverlay.requestRedraw();
    }

    private static void release(Entry entry) {
        if (entry.texture != null) Minecraft.getInstance().getTextureManager().release(entry.texture);
    }

    static void draw(GuiGraphics graphics, Group group, int x, int y, int size, int background) {
        boolean ready = GroupMediaClient.avatarReadReady();
        var active = Minecraft.getInstance().getConnection();
        if (active != connection) {
            clear();
            connection = active;
        }
        Entry entry = ENTRIES.computeIfAbsent(group.id(), id -> new Entry());
        if (ENTRIES.size() > MAX_CACHED) {
            UUID oldest = ENTRIES.keySet().iterator().next();
            release(ENTRIES.remove(oldest));
        }
        if (!entry.loaded && reading == null && ready) {
            reading = entry;
            GroupMediaClient.readAvatar(group.id()).whenComplete((bytes, error) -> {
                if (reading == entry) reading = null;
                if (active != Minecraft.getInstance().getConnection() || ENTRIES.get(group.id()) != entry) return;
                entry.loaded = error == null || ++entry.failures >= 3;
                if (error == null && bytes != null) {
                    try {
                        var image = NativeImage.read(bytes);
                        entry.width = image.getWidth();
                        entry.height = image.getHeight();
                        entry.texture = Minecraft.getInstance().getTextureManager().register("huhutalk_group", new DynamicTexture(image));
                        entry.png = bytes;
                    } catch (IOException invalidImage) {
                        // The default avatar remains visible for unreadable images.
                    }
                }
                PhoneOverlay.requestRedraw();
            });
        }
        graphics.fill(x, y, x + size, y + size, background);
        if (entry.texture != null) {
            PhoneImages.withAvatarState(graphics, () -> PhoneImages.drawFit(graphics, entry.texture, x, y, size, size, entry.width, entry.height));
        } else {
            var font = Minecraft.getInstance().font;
            String initial = group.name().isEmpty() ? "?" : group.name().substring(0, group.name().offsetByCodePoints(0, 1));
            int center = background & 0xffffff;
            int red = center >> 16;
            int green = center >> 8 & 255;
            int blue = center & 255;
            int ink = 299 * red + 587 * green + 114 * blue >= 128000 ? 0xff231820 : 0xffffffff;
            PhoneText.drawCenteredIn(graphics, font, initial, x, y, size, size, ink, PhoneText.scale(0.85f));
        }
    }

    static boolean canEdit(Group group) {
        var player = Minecraft.getInstance().player;
        var row = GroupInboxClient.row(group.id());
        return player != null && row != null
                && row.group().members().get(0).actor().equals(Actor.player(player.getUUID()));
    }

    static boolean canDownload(Group group) {
        var entry = ENTRIES.get(group.id());
        return Minecraft.getInstance().getConnection() == connection
                && GroupInboxClient.row(group.id()) != null && entry != null && entry.png != null;
    }

    static void download(Group group) {
        if (canDownload(group)) ImageActionDrawer.download(ENTRIES.get(group.id()).png);
    }

    static void openPicker(Group group) {
        if (!canEdit(group)) return;
        if (!GroupMediaClient.avatarsAvailable()) {
            PhoneOverlay.showBubble(GroupChatPage.label("avatar.unavailable"));
            return;
        }
        PhoneOverlay.pushPage(new Picker(group));
    }

    private static final class Picker extends PhonePage {
        private final Group group;
        private final ClientPacketListener session = Minecraft.getInstance().getConnection();
        private List<String> photos = List.of();
        private boolean uploading;

        Picker(Group group) { this.group = group; }

        @Override public void onOpen() { photos = PhotoLibrary.listGallery().stream().toList(); }
        @Override protected String title() { return GroupChatPage.label("avatar.edit"); }

        private boolean canUpload() {
            return !uploading && Minecraft.getInstance().getConnection() == session
                    && GroupMediaClient.avatarsAvailable() && canEdit(group);
        }

        private void upload(byte[] png) {
            if (!canUpload()) {
                PhoneOverlay.showBubble(GroupChatPage.label("avatar.unavailable"));
                return;
            }
            if (png == null) {
                PhoneOverlay.showBubble(GroupChatPage.label("avatar.failed"));
                return;
            }
            uploading = true;
            GroupMediaClient.setAvatar(group.id(), png).whenComplete((result, error) -> {
                uploading = false;
                if (Minecraft.getInstance().getConnection() != session) return;
                if (error == null) {
                    invalidate(group.id());
                    if (PhoneOverlay.getCurrentPage() == Picker.this) PhoneOverlay.popPage();
                } else {
                    PhoneOverlay.showBubble(GroupChatPage.label("avatar.failed"));
                }
            });
        }

        private final PhoneList<String> list = new PhoneList<>() {
            @Override protected List<String> items() { return photos; }
            @Override protected int itemHeight() { return PhoneText.px(60); }

            @Override protected void renderItem(GuiGraphics graphics, int index, String photo,
                                                int x, int y, int width, int height, boolean hovered) {
                var texture = PhotoLibrary.getOrLoadTexture(photo);
                if (texture == null) return;
                int[] size = PhotoLibrary.getTextureSize(photo);
                PhoneImages.drawFit(graphics, texture, x + 2, y + 2, width - 4, height - 4, size[0], size[1]);
            }

            @Override protected void onItemClick(int index, String photo) {
                if (uploading) return;
                byte[] bytes = PhotoLibrary.readBytes(photo);
                upload(bytes == null ? null : PhotoLibrary.downscalePng(bytes, 480));
            }
        };

        @Override protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
            int sourceHeight = PhoneText.px(25);
            graphics.fill(x + 1, y + 1, x + width - 1, y + sourceHeight - 1, colors().cardBg());
            PhoneText.drawCenteredIn(graphics, font(), SpacePhonePage.tr("profile.local"), x, y, width, sourceHeight,
                    canUpload() ? colors().accent() : colors().textSecondary(), PhoneText.scale(0.85f));
            list.setViewport(0, sourceHeight, width, Math.max(0, height - sourceHeight));
            list.render(graphics, x, y);
            if (photos.isEmpty() || uploading) {
                PhoneText.drawCenteredIn(graphics, font(), GroupChatPage.label(uploading ? "loading" : "media.empty"),
                        x, y + sourceHeight, width, PhoneText.px(25), colors().textSecondary(), PhoneText.scale(0.85f));
            }
        }

        @Override protected boolean onContentClick(double x, double y, int button, int action) {
            if (y >= 0 && y < PhoneText.px(25) && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS) {
                if (canUpload()) {
                    try {
                        byte[] png = SpaceImagePicker.choose(SpacePhonePage.tr("profile.local"));
                        if (png != null) upload(png);
                    } catch (IOException failure) {
                        PhoneOverlay.showBubble(GroupChatPage.label("avatar.failed"));
                    }
                }
                return true;
            }
            return list.mouseClicked(x, y, button, action);
        }

        @Override public boolean mouseScrolled(double x, double y, double delta) {
            return y >= contentTop() && list.mouseScrolled(delta);
        }
    }
    static void drawMemberPortrait(GuiGraphics graphics, SpaceSubject subject,
                                   int x, int y, int size, int fallback) {
        if (subject.kind() == SpaceSubject.Kind.PLAYER) {
            PhoneImages.drawPlayerHead(graphics, UUID.fromString(subject.id()), x, y, size);
        } else {
            SpaceDisplay.avatar(graphics, subject, x, y, size, fallback);
        }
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
}
