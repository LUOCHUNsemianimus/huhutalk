package com.huhutalk.client.render;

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

/** Filters the two desktop illustrations before the GUI scales them down. */
public final class DesktopIconTexture extends SimpleTexture {
    public static final int SIZE = 128;
    public static final ResourceLocation HUHUTALK = new ResourceLocation("huhutalk", "textures/icon/huhutalk_app.png");
    public static final ResourceLocation MANUAL = new ResourceLocation("huhutalk", "textures/icon/manual_app.png");

    private final ResourceLocation illustration;

    private DesktopIconTexture(ResourceLocation illustration) {
        super(illustration);
        this.illustration = illustration;
    }

    public static void draw(GuiGraphics graphics, ResourceLocation icon, int x, int y,
                            int width, int height, int textureWidth, int textureHeight) {
        // Flush queued tiles before either immediate icon blit.
        graphics.flush();
        if (!HUHUTALK.equals(icon) && !MANUAL.equals(icon)) {
            graphics.blit(icon, x, y, width, height, 0f, 0f,
                    textureWidth, textureHeight, textureWidth, textureHeight);
            return;
        }

        ResourceLocation filtered = new ResourceLocation(icon.getNamespace(), "desktop_filtered/" + icon.getPath());
        var manager = Minecraft.getInstance().getTextureManager();
        if (manager.getTexture(filtered, null) == null) {
            manager.register(filtered, new DesktopIconTexture(icon));
        }
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(SourceFactor.SRC_ALPHA, DestFactor.ONE_MINUS_SRC_ALPHA,
                SourceFactor.ONE, DestFactor.ONE_MINUS_SRC_ALPHA);
        try {
            graphics.blit(filtered, x, y, width, height, 0f, 0f, SIZE, SIZE, SIZE, SIZE);
        } finally {
            RenderSystem.disableBlend();
            RenderSystem.defaultBlendFunc();
        }
    }

    @Override
    protected TextureImage getTextureImage(ResourceManager resources) {
        try (var stream = resources.getResourceOrThrow(illustration).open();
             var image = NativeImage.read(NativeImage.Format.RGBA, stream)) {
            int[] pixels = image.getPixelsRGBA();
            var input = MemoryUtil.memAlloc(Math.multiplyExact(pixels.length, Integer.BYTES));
            try {
                input.asIntBuffer().put(pixels);
                var output = MemoryUtil.memAlloc(SIZE * SIZE * Integer.BYTES);
                try {
                    // The fourth channel is straight alpha. Filter color in sRGB and clamp at the image edges.
                    if (!STBImageResize.stbir_resize_uint8_generic(
                            input, image.getWidth(), image.getHeight(), 0, output, SIZE, SIZE, 0,
                            4, 3, 0, STBImageResize.STBIR_EDGE_CLAMP,
                            STBImageResize.STBIR_FILTER_CATMULLROM, STBImageResize.STBIR_COLORSPACE_SRGB)) {
                        throw new IOException("Cannot resize desktop illustration " + illustration);
                    }

                    var result = new NativeImage(SIZE, SIZE, false);
                    var rgba = output.asIntBuffer();
                    for (int y = 0; y < SIZE; y++) {
                        for (int x = 0; x < SIZE; x++) {
                            int pixel = rgba.get();
                            result.setPixelRGBA(x, y, (pixel >>> 24) > 8 ? pixel : 0);
                        }
                    }
                    return new TextureImage(new TextureMetadataSection(true, false), result);
                } finally {
                    MemoryUtil.memFree(output);
                }
            } finally {
                MemoryUtil.memFree(input);
            }
        } catch (IOException failure) {
            return new TextureImage(failure);
        }
    }
}
