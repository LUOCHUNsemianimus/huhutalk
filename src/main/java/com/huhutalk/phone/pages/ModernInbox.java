package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.*;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import static com.huhutalk.api.phone.ui.PhoneText.px;

/** Shared controls for the modern conversation and contact lists. */
public final class ModernInbox {
    static final int PAPER = 0xFFFFFCFD, INK = 0xFF402F3E, MUTED = 0xFF796773, ROSE = 0xFFA63058;
    static int paper() { return com.huhutalk.client.theme.ThemeManager.modern(PAPER); }
    static int ink() { return com.huhutalk.client.theme.ThemeManager.modern(INK); }
    static int muted() { return com.huhutalk.client.theme.ThemeManager.modern(MUTED); }
    static int rose() { return com.huhutalk.client.theme.ThemeManager.modern(ROSE); }
    static final int PAD = 8;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM/dd");
    private final PhoneTextArea field = new PhoneTextArea().visibleLines(1).maxLength(64);
    private String query = "";

    boolean update(boolean modern) {
        String next = modern ? field.value().strip().toLowerCase(Locale.ROOT) : "";
        if (query.equals(next)) return false;
        query = next;
        return true;
    }

    boolean filtering() { return !query.isEmpty(); }
    boolean matches(String name) { return !filtering() || name != null && name.toLowerCase(Locale.ROOT).contains(query); }

    static int avatar() { return net.minecraft.util.Mth.clamp(px(25), 18, 34); }
    static int searchHeight(int width) { return searchHeight(width, px(29)); }

    static int searchHeight(int width, int scaledHeight) {
        return width <= 110 ? Math.min(25, scaledHeight) : scaledHeight;
    }

    static int bottomPadding(int width, int scaledPadding) {
        // At 150%, the floating navigation occupies 36 px plus a 4 px lift.
        return width <= 110 ? Math.min(40, scaledPadding) : scaledPadding;
    }

    private static int searchRadius(int height) { return Math.min(px(10), (height - 1) / 2); }

    static boolean searchContains(double x, double y, int width, int height, int inset, int radius) {
        int top = height / 2 - radius;
        return x >= inset && x < width - inset && y >= top && y < top + 2 * radius;
    }
    private static int clearStart(int w) { return w - px(29); }

    boolean click(double x, double y, int w, int button, int action) {
        int height = searchHeight(w);
        if (y < 0 || y >= height) return false;
        if (button == 0 && action == 1 && searchContains(x, y, w, height, px(PAD), searchRadius(height))) {
            if (!field.value().isEmpty() && x >= clearStart(w)) {
                field.value("");
                PhoneOverlay.requestRedraw();
            } else field.startEditing();
        }
        return true;
    }

    void search(GuiGraphics g, int x, int y, int w, int h, boolean empty) {
        int height = searchHeight(w);
        int cy = y + height / 2, r = searchRadius(height);
        int tint = field.focused() ? rose() : muted();
        PhoneShapes.fillRoundedRect(g, x + px(PAD), cy - r, w - px(2 * PAD), 2*r, r, com.huhutalk.client.theme.ThemeManager.modern(0xFFF2EBEF));
        int lead = px(14);
        int end = field.value().isEmpty() ? w - px(PAD) : clearStart(w);
        field.bounds(px(PAD), cy - y - r, end - px(PAD), 2*r);
        String label = PhoneText.tr("gui.huhutalk.conversation_archive.search");
        if (field.focused()) field.placeholder(label).render(g, x, y, com.huhutalk.client.theme.ThemeManager.modern(0xFFF2EBEF), lead);
        else line(g, field.value().isEmpty() ? label : field.value(), x + px(26), cy, end - px(29), .92f, tint);
        icon(g, 9, x + px(17), cy, px(11), tint, "?");
        if (!field.value().isEmpty()) icon(g, 8, x + w - px(18), cy, px(13), rose(), "×");
        if (empty && filtering()) {
            PhoneText.drawCenteredIn(g, Minecraft.getInstance().font, label + " · 0", x, y + height, w,
                    Math.max(0, h - height), muted(), PhoneText.scale(1));
        }
    }

    static void header(GuiGraphics g, int x, int y, int w, int h, String title, boolean plus) {
        g.fill(x, y, x+w, y+h, paper());
        int size = h - px(4), left = x + px(6), top = y + (h-size)/2;
        var player = Minecraft.getInstance().player;
        int tx = x + w/3 + px(4);
        if (player != null) {
            round(g, left, top, size, () -> PhoneImages.drawSkinHead(g, player.getSkinTextureLocation(),
                    left, top, size));
            int start = left + size + px(5);
            int nameWidth = Math.max(0, x + w / 3 - start);
            String name = player.getGameProfile().getName();
            String shown = PhoneText.truncate(Minecraft.getInstance().font, name, nameWidth, PhoneText.scale(.84f));
            if (!"…".equals(shown) && !shown.isEmpty()) line(g, name, start, y+h/2, nameWidth, .84f, muted());
            else tx = start;
        }
        line(g, title, tx, y+h/2, w - (tx-x) - (plus ? h : px(5)), 1.04f, ink());
        if (plus) icon(g,4,x+w-h/2,y+h/2,Math.min(h-2,px(15)),rose(),"+");
    }

    static void initial(GuiGraphics g, int x, int y, int size, String name) {
        PhoneShapes.fillRoundedRect(g, x, y, size, size, size / 2, 0xFFF2D6E2);
        if (name == null || name.isBlank()) return;
        String text = name.strip();
        String letter = text.substring(0, text.offsetByCodePoints(0, 1));
        Font font = Minecraft.getInstance().font;
        float scale = Math.min(PhoneText.scale(1.1f), size * .6f / Math.max(font.lineHeight, font.width(letter)));
        ModernInk.draw(g, font, letter, x + (size - font.width(letter) * scale) / 2,
                y + (size - font.lineHeight * scale) / 2, rose(), scale);
    }

    static void maidAvatar(GuiGraphics g, net.minecraft.resources.ResourceLocation texture,
                           String stableId, String name, int x, int y, int size) {
        if (texture == null) {
            initial(g, x, y, size, name);
            return;
        }
        int[] dimensions = com.huhutalk.client.MaidAvatarManager.getTextureSize(stableId);
        round(g, x, y, size, () -> PhoneImages.draw(g, texture, x, y, size, size,
                dimensions == null ? size : dimensions[0], dimensions == null ? size : dimensions[1]));
    }

    static int bubble(boolean own) {
        return com.huhutalk.client.theme.ThemeManager.modern(own ? 0xFFF3CFDD : 0xFFF2EBEF);
    }

    static void round(GuiGraphics g, int x, int y, int size, Runnable draw) {
        PhoneImages.withAvatarState(g, () -> GroupAvatar.drawRound(g, x, y, size, draw));
    }

    static void line(GuiGraphics g, String text, int x, int cy, int width, float factor, int color) {
        if (width <= 0 || text == null || text.isEmpty()) return;
        Font font = Minecraft.getInstance().font;
        float scale = PhoneText.scale(factor);
        ModernInk.draw(g, font, PhoneText.truncate(font,text,width,scale),x,
                cy - PhoneText.height(font,scale)/2f,color,scale);
    }

    static void icon(GuiGraphics g,int key,int x,int y,int size,int color,String fallback) {
        if (!ModernInk.icon(g,key,x,y,size,color))
            PhoneText.drawCenteredIn(g,Minecraft.getInstance().font,fallback,x-size/2,y-size/2,size,size,color,PhoneText.scale(.85f));
    }

    static void row(GuiGraphics g,int x,int y,int w,int h,boolean pin) {
        if (pin) {
            g.fill(x,y,x+w,y+h,com.huhutalk.client.theme.ThemeManager.modern(0xFFFBEAF0));
            icon(g,13,x+w-px(12),y+h/2+px(6),px(10),rose(),"•");
        }
        g.fill(x+avatar()+px(15),y+h-1,x+w-px(7),y+h,com.huhutalk.client.theme.ThemeManager.modern(0xFFEDE5EA));
    }

    static void conversation(GuiGraphics g,int x,int y,int w,int h,String name,String preview,long activity,
                             int unread,boolean pinned,boolean pending) {
        Font f = Minecraft.getInstance().font;
        int left=x+avatar()+px(14), right=x+w-px(7), mid=y+h/2;
        String time="";
        if (activity > 0) {
            var date=Instant.ofEpochMilli(activity).atZone(ZoneId.systemDefault());
            time=(date.toLocalDate().equals(LocalDate.now()) ? TIME : DATE).format(date);
        }
        int tw=PhoneText.width(f,time,PhoneText.scale(.74f));
        if (right-left-tw < px(24)) { time=""; tw=0; }
        line(g,time,right-tw,mid-px(6),tw+1,.74f,muted());
        line(g,name,left,mid-px(6),right-left-tw-px(3),1.03f,ink());
        int end=right-(pinned?px(13):0), cy=mid+px(6);
        if (unread>0) {
            String label=unread>99?"99+":String.valueOf(unread);
            int bh=px(11), bw=Math.max(bh,PhoneText.width(f,label,PhoneText.scale(.75f))+px(6));
            PhoneShapes.fillRoundedRect(g,end-bw,cy-bh/2,bw,bh,bh/2,rose());
            ModernInk.draw(g,f,label,end-(bw+PhoneText.width(f,label,PhoneText.scale(.75f)))/2f,
                    cy-PhoneText.height(f,PhoneText.scale(.75f))/2f,-1,PhoneText.scale(.75f));
            end-=bw+px(3);
        }
        if (pending) { line(g,"!",left,cy,px(6),.9f,rose()); left+=px(6); }
        line(g,preview.replace('\n',' '),left,cy,end-left,.84f,muted());
    }

    public static void navigation(GuiGraphics g,int x,int y,int w,int h,int active,float position,String[] labels) {
        int slot=w/labels.length;
        PhoneShapes.fillRoundedRect(g,x,y,w,h,h/2,com.huhutalk.client.theme.ThemeManager.modern(0xFFF5EDF2));
        PhoneShapes.fillRoundedRect(g,x+Math.round(position*slot)+1,y+1,slot-2,h-2,(h-2)/2,com.huhutalk.client.theme.ThemeManager.modern(0xFFF3CFDD));
        Font f=Minecraft.getInstance().font;
        for(int i=0;i<labels.length;i++) {
            int color=i==active?rose():muted();
            int cx=x+i*slot+slot/2;
            icon(g, 10 + i, cx, y + h / 3, Math.min(px(12), h / 2), color,
                    String.valueOf(i + 1));
            String label=PhoneText.truncate(f,PhoneText.tr(labels[i]),slot-4,PhoneText.scale(.76f));
            int tw=PhoneText.width(f,label,PhoneText.scale(.76f));
            line(g,label,cx-tw/2,y+h*3/4,tw+1,.76f,color);
        }
    }
}

