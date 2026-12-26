package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.network.GroupPlanPayloads.Plan;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import static com.huhutalk.api.phone.ui.PhoneText.px;

/** Shared four-way selection. The strong fill always belongs to the server value. */
final class PlanBar {
    static int index(int x, int width) {
        return Math.max(0, Math.min(3, x * 4 / Math.max(1, width)));
    }

    static void draw(GuiGraphics g,int left,int barY,int w,ColorScheme colors,Plan current,
                     Plan target,int previous,long animation) {
        boolean modern = ChatPage.modern();
        int ink = modern ? ModernInbox.ink() : colors.textPrimary();
        int accent = modern ? ModernInbox.rose() : colors.topBarBg();
        int tint = modern ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF8EAF0) : colors.accentSoft();
        int h = px(26);
        box(g,left,barY,w,h,tint);
        int activeIndex = current.ordinal();
        double t = animation == 0 ? 1 : Math.max(0, Math.min(1, (System.nanoTime() - animation) / 160_000_000.0));
        int start = left + (int)Math.round((activeIndex + (previous-activeIndex)*Math.pow(1-t,3))*w/4.0);
        int padding = Math.max(1,px(1));
        if (target != null && target != current) {
            int preview = left+w*target.ordinal()/4;
            int soft = net.minecraft.util.FastColor.ARGB32.lerp(.32f,tint,accent);
            box(g,preview+padding,barY+padding,w/4-2*padding,h-2*padding,soft);
        }
        box(g,start+padding,barY+padding,w/4-2*padding,h-2*padding,accent);
        for (var option : Plan.values()) {
            int i = option.ordinal();
            int l = left+w*i/4, right = left+w*(i+1)/4;
            if (!modern && i>0) g.fill(l,barY,l+1,barY+h,colors.cardBg());
            text(g,GroupBudgetPage.tr(option.name()),l,barY,right-l,h,Math.abs((l+right)/2-(start+w/8))<w/8 ? -1 : ink,.91f,true);
        }
    }

    static void box(GuiGraphics g,int x,int y,int w,int h,int color) {
        if (ChatPage.modern()) PhoneShapes.fillRoundedRect(g,x,y,w,h,Math.min(px(6),h/2),color);
        else g.fill(x,y,x+w,y+h,color);
    }
    static void text(GuiGraphics g,String s,int x,int y,int w,int h,int color,float size,boolean center) {
        var font = Minecraft.getInstance().font;
        float scale = PhoneText.scale(size);
        int length = PhoneText.width(font,s,scale);
        if (length > w) scale *= Math.max(.79f,(w-1f)/length);
        String shown = PhoneText.truncate(font,s,w,scale);
        if (ChatPage.modern()) {
            int left = center ? x + (w - PhoneText.width(font,shown,scale))/2 : x;
            ModernInk.draw(g,font,shown,left,y+(h-Math.round(font.lineHeight*scale))/2,color,scale);
            return;
        }
        if (center) PhoneText.drawCenteredIn(g, font,shown,x,y,w,h,color,scale);
        else PhoneText.drawLeftIn(g,font,shown,x,y,w,h,0,color,scale);
    }
}
