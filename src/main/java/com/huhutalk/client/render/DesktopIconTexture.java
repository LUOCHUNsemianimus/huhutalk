package com.huhutalk.client.render;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.mojang.blaze3d.platform.GlStateManager.DestFactor;
import com.mojang.blaze3d.platform.GlStateManager.SourceFactor;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.stb.STBImageResize;
import org.lwjgl.system.MemoryUtil;

/** Prefilters large transparent illustrations for the handset's small desktop slots. */
public final class DesktopIconTexture extends SimpleTexture {
    public static final int SIZE = 128;
    private static final String FILTERED_PREFIX = "desktop_filtered/";
    private final ResourceLocation source;

    private DesktopIconTexture(ResourceLocation source) {
        super(source);
        this.source = source;
    }

    public static ResourceLocation get(ResourceLocation source) {
        ResourceLocation filtered = source.withPrefix(FILTERED_PREFIX);
        var textures = Minecraft.getInstance().getTextureManager();
        if (textures.getTexture(filtered, null) == null) {
            textures.register(filtered, new DesktopIconTexture(source));
        }
        return filtered;
    }

    public static void draw(GuiGraphics graphics, ResourceLocation texture, int x, int y, int width, int height,
                            int textureWidth, int textureHeight) {
        if (!texture.getPath().startsWith(FILTERED_PREFIX)) {
            PhoneImages.draw(graphics, texture, x, y, width, height, textureWidth, textureHeight);
            return;
        }

        // Flush the tile background before changing blend state for GuiGraphics' immediate blit.
        graphics.flush();
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(SourceFactor.SRC_ALPHA, DestFactor.ONE_MINUS_SRC_ALPHA,
                SourceFactor.ONE, DestFactor.ONE_MINUS_SRC_ALPHA);
        try {
            PhoneImages.draw(graphics, texture, x, y, width, height, textureWidth, textureHeight);
        } finally {
            RenderSystem.disableBlend();
            RenderSystem.defaultBlendFunc();
        }
    }

    @Override
    protected TextureImage getTextureImage(ResourceManager manager) {
        try (var stream = manager.open(source); var input = NativeImage.read(NativeImage.Format.RGBA, stream)) {
            return new TextureImage(new TextureMetadataSection(true, false), resize(input));
        } catch (IOException e) {
            return new TextureImage(e);
        }
    }

    private static NativeImage resize(NativeImage input) throws IOException {
        int[] pixels = input.getPixelsRGBA();
        var sourcePixels = MemoryUtil.memAlloc(Math.multiplyExact(pixels.length, Integer.BYTES));
        try {
            sourcePixels.asIntBuffer().put(pixels);
            var outputPixels = MemoryUtil.memAlloc(SIZE * SIZE * Integer.BYTES);
            try {
                // Use straight-alpha sRGB filtering so dark RGB beneath transparent pixels does not bleed in.
                boolean resized = STBImageResize.stbir_resize_uint8_generic(
                        sourcePixels, input.getWidth(), input.getHeight(), 0,
                        outputPixels, SIZE, SIZE, 0, 4, 3, 0,
                        STBImageResize.STBIR_EDGE_CLAMP, STBImageResize.STBIR_FILTER_CATMULLROM,
                        STBImageResize.STBIR_COLORSPACE_SRGB);
                if (!resized) throw new IOException("Cannot resize desktop illustration");
                NativeImage scaled = new NativeImage(SIZE, SIZE, false);
                var rgba = outputPixels.asIntBuffer();
                for (int y = 0; y < SIZE; y++) {
                    for (int x = 0; x < SIZE; x++) {
                        int pixel = rgba.get();
                        scaled.setPixelRGBA(x, y, (pixel >>> 24) <= 8 ? 0 : pixel);
                    }
                }
                return scaled;
            } finally {
                MemoryUtil.memFree(outputPixels);
            }
        } finally {
            MemoryUtil.memFree(sourcePixels);
        }
    }
}
