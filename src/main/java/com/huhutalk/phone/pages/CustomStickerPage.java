package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.CustomStickerLibrary;
import com.huhutalk.client.PlayerStickerCatalog;
import com.huhutalk.client.space.SpaceImagePicker;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

final class CustomStickerPage extends PhonePage {
    private final CustomStickerLibrary library = new CustomStickerLibrary(
            Minecraft.getInstance().gameDirectory.toPath().resolve("huhutalk/custom_stickers"));
    private final Selection selection;
    private final Function<String, Path> localImagePath;
    private final List<PlayerStickerCatalog.Entry> resources;
    private final Map<String, SpaceDisplay.Texture> previews = new HashMap<>();
    private final java.util.Set<String> invalidPreviews = new java.util.HashSet<>();
    private List<String> files = List.of();
    private String status = "";

    interface Selection {
        void use(byte[] png) throws IOException;
    }

    CustomStickerPage(boolean includeResources, Selection selection) {
        this(includeResources, selection, null);
    }

    CustomStickerPage(boolean includeResources, Selection selection, Function<String, Path> localImagePath) {
        this.selection = selection;
        this.localImagePath = localImagePath;
        resources = includeResources ? PlayerStickerCatalog.list(false) : List.of();
    }

    static String label(String key) {
        return PhoneText.tr("gui.huhutalk.custom_sticker." + key);
    }

    @Override protected String title() { return label("title"); }

    @Override public void onOpen() { reload(); }

    @Override public void onClose() {
        previews.values().forEach(SpaceDisplay.Texture::release);
        previews.clear();
        invalidPreviews.clear();
    }

    private void reload() {
        try {
            files = library.list();
        } catch (IOException | RuntimeException error) {
            fail(error);
        }
    }

    private void fail(Throwable error) {
        HuhuTalk.LOGGER.warn("Custom sticker operation failed", error);
        status = label("failed");
    }

    int headerHeight() { return PhoneText.px(24); }
    private int rowHeight() { return PhoneText.px(34); }

    @Override protected int contentHeight() {
        return headerHeight() * 2 + rowHeight() * Math.max(1, files.size() + resources.size());
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        drawLibrary(g, x, y, w, h, scrollOffset());
    }

    void drawLibrary(GuiGraphics g, int x, int y, int w, int h, int scroll) {
        int header = headerHeight();
        int row = rowHeight();
        int side = PhoneText.px(26);
        int gap = PhoneText.px(5);
        drawLabel(g, label("import"), x + gap, y - scroll, w - gap * 2, header, true);
        drawLabel(g, status, x + gap, y + header - scroll, w - gap * 2, header, false);
        if (files.isEmpty() && resources.isEmpty() && status.isEmpty()) {
            drawLabel(g, label("empty"), x + gap, y + header * 2 - scroll, w - gap * 2, row, false);
        }
        int first = net.minecraft.util.Mth.clamp((scroll - header * 2) / row, 0, files.size());
        int last = net.minecraft.util.Mth.clamp((scroll + h - header * 2) / row + 1, first, files.size());
        List<String> visible = files.subList(first, last);
        previews.entrySet().removeIf(entry -> {
            if (visible.contains(entry.getKey())) return false;
            entry.getValue().release();
            return true;
        });
        for (int i = first; i < last; i++) {
            String name = files.get(i);
            int top = y + header * 2 + i * row - scroll;
            var texture = previews.get(name);
            if (texture == null && !invalidPreviews.contains(name)) {
                try {
                    texture = SpaceDisplay.Texture.load(library.read(name));
                    previews.put(name, texture);
                } catch (IOException | RuntimeException error) {
                    invalidPreviews.add(name);
                    fail(error);
                }
            }
            if (texture != null) texture.draw(g, x + gap, top + (row - side) / 2, side, side);
            else drawLabel(g, "×", x + gap, top, side, row, false);
            drawLabel(g, label("use"), x + gap + side, top, w / 2 - gap - side, row, true);
            drawLabel(g, label("delete"), x + w / 2 + gap, top, w / 2 - gap * 2, row, true);
        }
        for (int i = Math.max(0, (scroll - header * 2) / row - files.size()); i < resources.size(); i++) {
            int top = header * 2 + (files.size() + i) * row - scroll;
            if (top >= h) break;
            if (top + row <= 0) continue;
            var sticker = resources.get(i);
            PhoneImages.drawFit(g, sticker.loc(), x + gap, y + top + (row - side) / 2, side, side,
                    sticker.w(), sticker.h());
            drawLabel(g, label("use"), x + gap + side, y + top, w - gap * 2 - side, row, true);
        }
    }

    private void drawLabel(GuiGraphics g, String text, int x, int y, int w, int h, boolean action) {
        float scale = PhoneText.scale(0.85f);
        String fitted = PhoneText.truncate(font(), text, Math.max(1, w), scale);
        PhoneText.drawCenteredIn(g, font(), fitted, x, y, w, h,
                action ? colors().textPrimary() : colors().textSecondary(), scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        return clickLibrary(x, logicalY(y), width());
    }

    boolean clickLibrary(double x, int logical, int w) {
        int header = headerHeight();
        if (logical < 0 || x < 0 || x >= w) return false;
        try {
            if (logical < header) {
                String title = label("import");
                byte[] png = localImagePath == null ? SpaceImagePicker.choose(title)
                        : SpaceImagePicker.choose(title, localImagePath);
                String imported = library.add(png);
                status = label(imported == null ? "cancelled" : "imported");
                if (imported != null) reload();
            } else if (logical >= header * 2) {
                int index = (logical - header * 2) / rowHeight();
                if (index < files.size()) {
                    String name = files.get(index);
                    if (x >= w / 2.0) {
                        library.delete(name);
                        var texture = previews.remove(name);
                        if (texture != null) texture.release();
                        invalidPreviews.remove(name);
                        status = label("deleted");
                        reload();
                    } else selection.use(library.read(name));
                } else if (index - files.size() < resources.size()) {
                    var loc = resources.get(index - files.size()).loc();
                    try (var stream = Minecraft.getInstance().getResourceManager().open(loc)) {
                        selection.use(stream.readNBytes(PlayerImageMessageProtocol.MAX_IMAGE_BYTES + 1));
                    }
                }
            }
        } catch (IOException | RuntimeException | LinkageError error) {
            fail(error);
        }
        PhoneOverlay.requestRedraw();
        return true;
    }
}
