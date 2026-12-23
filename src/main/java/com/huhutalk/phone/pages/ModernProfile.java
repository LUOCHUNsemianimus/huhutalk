package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.IPhonePage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import static com.huhutalk.api.phone.ui.PhoneText.px;

public final class ModernProfile {
    private ModernProfile() {}
    static final int BACKGROUND = 0xFFF7F2F5;
    static int background() { return com.huhutalk.client.theme.ThemeManager.modern(BACKGROUND); }

    public static boolean usesLightBar(IPhonePage page) {
        return page instanceof ProfileOverviewPage || page instanceof ContactSettingsPage || page instanceof MaidInfoPage;
    }

    static void cover(GuiGraphics g, int x, int y, int w, int h) {
        g.fillGradient(x, y, x+w, y+h, 0xFFEBC4D6, 0xFFFFECE4);
        int d = Math.min(w/3, h*3/4);
        PhoneShapes.fillRoundedRect(g, x+w-d-px(12), y+h/8, d, d, d/2, 0x50FFF9EB);
        ModernInbox.icon(g, 3, x+w-px(14), y+px(12), px(13), ModernInbox.rose(), "+");
    }

    static void avatar(GuiGraphics g, SpaceSubject person, String name, int x, int y, int size) {
        PhoneShapes.fillRoundedRect(g,x-2,y-2,size+4,size+4,size/2+2,ModernInbox.paper());
        drawAvatarContent(g, person, name, x, y, size);
    }

    static void drawAvatarContent(GuiGraphics g, SpaceSubject person, String name, int x, int y, int size) {
        if (person.kind() == SpaceSubject.Kind.MAID && MaidAvatarManager.getOrLoadTexture(person.id()) == null) {
            ModernInbox.initial(g,x,y,size,name);
        } else {
            ModernInbox.round(g,x,y,size,() -> SpaceDisplay.avatar(g,person,x,y,size,0xFFF2D6E2));
        }
    }

    static void card(GuiGraphics g, int x, int y, int w, int h) {
        int r = Math.min(px(10),h/2);
        PhoneShapes.fillRoundedRect(g,x,y+1,w,h,r,0x16582440);
        PhoneShapes.fillRoundedRect(g,x,y,w,h,r,ModernInbox.paper());
    }

    static void center(GuiGraphics g, String label, int x, int cy, int width, float factor, int color) {
        var font = Minecraft.getInstance().font;
        float scale = PhoneText.scale(factor);
        String text = PhoneText.truncate(font,label,width,scale);
        ModernInk.draw(g,font,text,x+(width-PhoneText.width(font,text,scale))/2f,
                cy-PhoneText.height(font,scale)/2f,color,scale);
    }

    static void action(GuiGraphics g, int x, int y, int w, int h, int icon, String label, boolean primary, boolean enabled) {
        int ink = !enabled ? 0xFF766C73 : primary ? -1 : ModernInbox.rose();
        int bg = !enabled ? 0xFFE8E3E6 : primary ? ModernInbox.rose() : com.huhutalk.client.theme.ThemeManager.modern(0xFFF8E3EC);
        PhoneShapes.fillRoundedRect(g,x,y,w,h,Math.min(px(9),h/2),bg);
        int size = Math.min(px(14),h/2);
        ModernInbox.icon(g,icon,x+w/2,y+h/3,size,ink,"•");
        float scale = Math.min(PhoneText.scale(.86f), (w-4f)/Math.max(1,Minecraft.getInstance().font.width(label)));
        var font = Minecraft.getInstance().font;
        ModernInk.draw(g,font,label,x+(w-PhoneText.width(font,label,scale))/2f,
                y+h*3/4f-PhoneText.height(font,scale)/2f,ink,scale);
    }
}

