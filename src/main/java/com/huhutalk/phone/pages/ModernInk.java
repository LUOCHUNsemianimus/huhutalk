package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

import com.huhutalk.client.render.CallIcon;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;

/** Client-only bitmap atlas. Minecraft still determines wrapping, cursor positions and hit boxes. */
final class ModernInk {
    private static final int SIDE = 512, CELL = 32, COLS = SIDE / CELL;
    private static final ResourceLocation ID = new ResourceLocation("huhutalk", "modern_chat");
    private static final LinkedHashMap<Integer,Integer> cells = new LinkedHashMap<>(256,.75f,true);
    private static final java.util.ArrayDeque<Integer> spare = new java.util.ArrayDeque<>();
    private static DynamicTexture texture;
    private static java.awt.Font face;
    private static boolean unavailable;

    static void release() {
        if (texture == null) return;
        Minecraft.getInstance().getTextureManager().release(ID);
        texture = null;
        cells.clear();
        spare.clear();
    }

    private static boolean ready() {
        if (!HuhuTalkClientSettings.isModernChat() || unavailable) return false;
        if (texture != null) return true;
        try {
            if (face == null) {
                face = new java.awt.Font("SansSerif",java.awt.Font.PLAIN,26);
                for (String name : new String[]{"Microsoft YaHei UI","PingFang SC","Noto Sans CJK SC"}) {
                    var f = new java.awt.Font(name,java.awt.Font.PLAIN,26);
                    if (f.getFamily().equalsIgnoreCase(name) && f.canDisplay('雨')) { face=f; break; }
                }
                face.canDisplay('A');
            }
            texture = new DynamicTexture(SIDE,SIDE,true);
            Minecraft.getInstance().getTextureManager().register(ID,texture);
            return true;
        } catch (RuntimeException | LinkageError | java.awt.AWTError ex) {
            unavailable = true;
            return false;
        }
    }

    static void draw(GuiGraphics g, Font font, FormattedCharSequence line, float x, float y, int color, float scale) {
        if (ready()) {
            var s = new StringBuilder();
            if (line.accept((index,style,cp) -> {
                if (!style.isEmpty()) return false;
                s.appendCodePoint(cp);
                return true;
            }) && paint(g,font,s.toString(),x,y,color,scale)) return;
        }
        PhoneText.draw(g,font,line,x,y,color,scale);
    }

    static void draw(GuiGraphics g, Font font, String s, float x, float y, int color, float scale) {
        if (!ready() || !paint(g,font,s,x,y,color,scale)) PhoneText.draw(g,font,s,x,y,color,scale);
    }

    static boolean trySettings(GuiGraphics g, Font font, String text, float x, float y, int color, float scale) {
        return ready() && paint(g, font, text, x, y, color, scale);
    }

    private static boolean paint(GuiGraphics g, Font font, String s, float x, float y, int color, float scale) {
        if (s == null || s.isEmpty()) return true;
        // Keep complex shaping, emoji and formatting codes in the original renderer.
        for (int i=0; i<s.length(); i++) {
            char c=s.charAt(i);
            if (!(c >= 32 && c <= 126 || c >= 0x4e00 && c <= 0x9fff || c >= 0x3000 && c <= 0x303f
                    || c == 0x00b7 || c == 0x2713 || c == 0x203a || c >= 0xff01 && c <= 0xff60 || c >= 0x2010 && c <= 0x2026
                    || ModernSettingsText.active() && "·›‹→←↑↓✓×≈≤≥￥°—∞".indexOf(c) >= 0) || !face.canDisplay(c)) return false;
        }
        // Match Font's alpha handling for RGB text colors.
        if ((color & 0xFC000000) == 0) color |= 0xFF000000;
        // Finish before the next avatar changes the scissor or the active texture.
        BufferBuilder batch=null;
        for (int i=0; i<s.length(); i++) {
            char c=s.charAt(i);
            float w=font.width(String.valueOf(c))*scale;
            if (c!=' ' && w>0) {
                float h=font.lineHeight*scale;
                float width=Math.min(w,h);
                if (batch == null) batch=begin(g);
                quad(g,batch,c,x+(w-width)*.5f,y,width,h,color);
            }
            x+=w;
            if ((i & 63)==63 && batch!=null) {
                finish(batch);
                batch=null;
            }
        }
        if (batch!=null) finish(batch);
        return true;
    }

    static boolean icon(GuiGraphics g,int index,float cx,float cy,float size,int color) {
        if (!ready()) return false;
        var batch=begin(g);
        quad(g,batch,-1-index,cx-size/2,cy-size/2,size,size,color);
        finish(batch);
        return true;
    }

    private static BufferBuilder begin(GuiGraphics g) {
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        try {
            g.flush();
        } finally {
            if (depth) RenderSystem.enableDepthTest();
            else RenderSystem.disableDepthTest();
        }
        BufferBuilder batch = Tesselator.getInstance().getBuilder();
        batch.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        return batch;
    }

    private static void finish(BufferBuilder batch) {
        var shader = RenderSystem.getShader();
        int shaderTexture = RenderSystem.getShaderTexture(0);
        int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int dstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
        int bound = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            RenderSystem.setShaderTexture(0, ID);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableDepthTest();
            BufferUploader.drawWithShader(batch.end());
        } finally {
            RenderSystem.setShader(() -> shader);
            RenderSystem.setShaderTexture(0, shaderTexture);
            RenderSystem.activeTexture(GL13.GL_TEXTURE0);
            GlStateManager._bindTexture(bound);
            RenderSystem.activeTexture(unit);
            RenderSystem.blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            if (!blend) RenderSystem.disableBlend();
            if (depth) RenderSystem.enableDepthTest();
        }
    }

    private static void quad(GuiGraphics g,BufferBuilder out,int key,float x,float y,float w,float h,int color) {
        Integer slot=cells.get(key);
        if (slot==null) {
            if (cells.size()==COLS*COLS) {
                // Each immediate batch references at most 64 recently used cells.
                var oldest = cells.values().iterator();
                for (int n = 0; n < 32; n++) {
                    spare.add(oldest.next());
                    oldest.remove();
                }
            }
            slot=spare.isEmpty() ? cells.size() : spare.removeFirst();
            raster(key,slot%COLS*CELL,slot/COLS*CELL);
            cells.put(key,slot);
        }
        float u=(slot%COLS*CELL+1f)/SIDE,v=(slot/COLS*CELL+1f)/SIDE,d=(CELL-2f)/SIDE;
        var pose=g.pose().last().pose();
        out.vertex(pose,x,y,0).uv(u,v).color(color >> 16 & 255, color >> 8 & 255, color & 255, color >>> 24).endVertex();
        out.vertex(pose,x,y+h,0).uv(u,v+d).color(color >> 16 & 255, color >> 8 & 255, color & 255, color >>> 24).endVertex();
        out.vertex(pose,x+w,y+h,0).uv(u+d,v+d).color(color >> 16 & 255, color >> 8 & 255, color & 255, color >>> 24).endVertex();
        out.vertex(pose,x+w,y,0).uv(u+d,v).color(color >> 16 & 255, color >> 8 & 255, color & 255, color >>> 24).endVertex();
    }

    private static void raster(int key,int left,int top) {
        var tile=new BufferedImage(CELL,CELL,BufferedImage.TYPE_INT_ARGB);
        var pen=tile.createGraphics();
        try {
            pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            pen.setColor(Color.WHITE);
            if (key<0) symbol(pen,-1-key);
            else {
                var glyph=face.createGlyphVector(pen.getFontRenderContext(),String.valueOf((char)key));
                var metrics=face.getLineMetrics("Ag",pen.getFontRenderContext());
                float advance=glyph.getGlyphMetrics(0).getAdvanceX();
                float sx=Math.min(4f,27f/Math.max(1f,advance));
                float sy=Math.min(1f,30f/metrics.getHeight());
                pen.translate(16,16+(metrics.getAscent()-metrics.getDescent())*sy/2);
                pen.scale(sx,sy);
                pen.fill(glyph.getOutline(-advance/2,0));
            }
        } finally { pen.dispose(); }
        NativeImage pixels=texture.getPixels();
        for(int j=0;j<CELL;j++) for(int i=0;i<CELL;i++)
            pixels.setPixelRGBA(left+i,top+j,tile.getRGB(i,j)|0xffffff);
        int bound = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            texture.bind();
            pixels.upload(0, left, top, left, top, CELL, CELL, true, true, false, false);
        } finally {
            GlStateManager._bindTexture(bound);
        }
    }

    // Keep call pictograms in their own range of the existing antialiased icon atlas.
    private static final int CALL_BASE = 64;

    static boolean callIcon(GuiGraphics g, CallIcon glyph, float cx, float cy, float size, int color) {
        int key = switch (glyph) {
            case MIC -> 0;
            case VIDEO -> 16;
            case MINIMIZE, FLIP, INTERRUPT, MIC_MUTED, SPEAKER, SPEAKER_MUTED, ANSWER, HANGUP, MEMBERS ->
                    CALL_BASE + glyph.ordinal();
            default -> -1;
        };
        return key >= 0 && icon(g, key, cx, cy, size, color);
    }

    private static void callSymbol(Graphics2D p, CallIcon glyph) {
        switch (glyph) {
            case MINIMIZE -> p.drawPolyline(new int[]{5, 16, 27}, new int[]{11, 22, 11}, 3);
            case FLIP -> {
                p.drawArc(5, 5, 22, 22, 22, 140);
                p.drawArc(5, 5, 22, 22, 202, 140);
                p.drawPolyline(new int[]{20, 27, 27}, new int[]{12, 12, 5}, 3);
                p.drawPolyline(new int[]{5, 5, 12}, new int[]{27, 20, 20}, 3);
                p.drawOval(13, 13, 6, 6);
            }
            case INTERRUPT -> {
                p.drawRoundRect(6, 6, 20, 20, 6, 6);
                p.fillRoundRect(12, 12, 8, 8, 3, 3);
            }
            case MIC_MUTED -> {
                p.drawArc(11, 3, 10, 10, 0, 165);
                p.drawLine(21, 8, 21, 15);
                p.drawArc(7, 6, 18, 18, 180, 125);
                p.drawLine(16, 24, 16, 28);
                p.drawLine(12, 28, 20, 28);
                p.drawLine(4, 4, 28, 28);
            }
            case SPEAKER, SPEAKER_MUTED -> {
                p.drawPolygon(new int[]{4, 10, 17, 17, 10, 4}, new int[]{12, 12, 6, 26, 20, 20}, 6);
                if (glyph == CallIcon.SPEAKER_MUTED) {
                    p.drawLine(22, 13, 28, 19);
                    p.drawLine(22, 19, 28, 13);
                } else {
                    p.drawArc(12, 10, 12, 12, -44, 88);
                    p.drawArc(7, 5, 22, 22, -44, 88);
                }
            }
            case ANSWER, HANGUP -> {
                if (glyph == CallIcon.ANSWER) p.rotate(-Math.PI * .75, 16, 16);
                var handset = new Path2D.Float();
                handset.moveTo(3, 18);
                handset.curveTo(4, 7, 28, 7, 29, 18);
                handset.quadTo(29, 21, 27, 21);
                handset.lineTo(22, 20);
                handset.quadTo(21, 20, 21, 17);
                handset.quadTo(16, 15, 11, 17);
                handset.quadTo(11, 20, 10, 20);
                handset.lineTo(5, 21);
                handset.quadTo(3, 21, 3, 18);
                p.draw(handset);
            }
            case MEMBERS -> {
                p.drawOval(6, 6, 10, 10);
                p.drawArc(3, 19, 16, 14, 0, 180);
                p.drawArc(15, 6, 10, 10, -80, 160);
                p.drawArc(14, 19, 15, 14, 0, 78);
            }
            default -> throw new IllegalArgumentException("Unexpected call glyph " + glyph);
        }
    }

    private static void symbol(Graphics2D p,int icon) {
        p.setStroke(new BasicStroke(2.3f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
        if (icon == 128) {
            p.drawArc(5, 5, 22, 22, 25, 140);
            p.drawArc(5, 5, 22, 22, 205, 140);
            p.drawPolyline(new int[]{20, 27, 27}, new int[]{11, 11, 5}, 3);
            p.drawPolyline(new int[]{12, 5, 5}, new int[]{21, 21, 27}, 3);
            return;
        }
        if (icon >= CALL_BASE) {
            callSymbol(p, CallIcon.values()[icon - CALL_BASE]);
            return;
        }
        switch(icon) {
            case 0 -> {
                p.drawRoundRect(11,3,10,16,10,10); p.drawArc(7,6,18,18,180,180);
                p.drawLine(16,24,16,28); p.drawLine(12,28,20,28);
            }
            case 1 -> {
                var path=new Path2D.Float();
                path.moveTo(5,16); path.lineTo(5,5); path.lineTo(12,10);
                path.quadTo(16,9,20,10); path.lineTo(27,5); path.lineTo(27,16);
                path.curveTo(30,30,2,30,5,16); path.closePath(); p.draw(path);
                p.fillOval(10,16,3,4); p.fillOval(19,16,3,4); p.drawLine(15,22,17,22);
            }
            case 2 -> {
                p.drawRoundRect(4,5,24,22,6,6); p.fillOval(9,9,5,5);
                p.drawPolyline(new int[]{5,12,17,22,27},new int[]{23,16,21,15,20},5);
            }
            case 3 -> {
                p.drawRoundRect(3,8,26,18,6,6); p.drawOval(11,12,10,10);
                p.drawPolyline(new int[]{10,12,20,22},new int[]{8,5,5,8},4);
            }
            case 4 -> {p.drawOval(4,4,24,24);p.drawLine(10,16,22,16);p.drawLine(16,10,16,22);}
            case 20 -> p.drawPolyline(new int[]{7, 13, 25}, new int[]{16, 22, 9}, 3);
            case 16 -> {
                p.drawRoundRect(4,7,16,18,4,4);
                p.drawPolygon(new int[]{20,28,28,20},new int[]{14,9,23,18},4);
            }
            case 17 -> {
                p.drawPolyline(new int[]{5,6,10,15,19,23,27,25,20,13,7,4,5},
                        new int[]{9,5,5,11,16,17,22,27,27,23,17,11,9},13);
                p.drawLine(15,11,12,14);p.drawLine(12,14,18,20);p.drawLine(18,20,21,17);
            }
            case 19 -> {
                var heart = new Path2D.Float();
                heart.moveTo(16, 27);
                heart.curveTo(12, 23, 3, 17, 3, 11);
                heart.curveTo(3, 4, 12, 2, 16, 9);
                heart.curveTo(20, 2, 29, 4, 29, 11);
                heart.curveTo(29, 17, 20, 23, 16, 27);
                heart.closePath();
                p.draw(heart);
            }
            case 18 -> {
                p.drawRoundRect(4,9,24,17,4,4);p.drawPolyline(new int[]{5,5,13,16},new int[]{12,6,6,9},4);
            }
            case 14 -> p.drawPolyline(new int[]{6,16,26},new int[]{11,21,11},3);
            case 15 -> p.drawPolyline(new int[]{11,21,11},new int[]{6,16,26},3);
            case 9 -> {p.drawOval(5,5,16,16);p.drawLine(19,19,27,27);}
            case 10 -> {
                p.drawRoundRect(3,5,26,19,9,9);p.drawLine(10,24,8,28);
                for (int x=9;x<=21;x+=6) p.fillOval(x-1,13,3,3);
            }
            case 11 -> {p.drawOval(11,4,10,10);p.drawArc(5,18,22,18,0,180);}
            case 12 -> {p.drawOval(3,3,26,26);p.drawPolygon(new int[]{10,14,22,18},new int[]{22,14,10,18},4);}
            case 13 -> {
                p.drawPolygon(new int[]{10,22,20,24,8,12},new int[]{5,5,14,19,19,14},6);p.drawLine(16,20,16,27);
            }
            case 7 -> {
                p.drawLine(6,16,26,16); p.drawLine(26,16,17,7); p.drawLine(26,16,17,25);
            }
            case 8 -> {p.drawLine(8,8,24,24);p.drawLine(8,24,24,8);}
            case 5 -> {p.drawLine(6,16,26,16);p.drawLine(6,16,15,7);p.drawLine(6,16,15,25);}
            case 6 -> {
                p.drawOval(7,7,18,18);p.drawOval(13,13,6,6);
                for(int i=0;i<8;i++){p.drawLine(16,4,16,7);p.rotate(Math.PI/4,16,16);}
            }
        }
    }
}
