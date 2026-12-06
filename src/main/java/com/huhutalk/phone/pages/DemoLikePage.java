package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.space.SpaceModels.Liker;
import net.minecraft.client.gui.GuiGraphics;
import java.util.List;
import java.util.UUID;

final class DemoLikePage extends SpacePhonePage {
    private final UUID postId;
    private List<Liker> likers = List.of();
    DemoLikePage(DemoSpacePages demo, UUID postId) {
        super(demo);
        this.postId = postId;
        refreshDemo();
    }
    @Override protected String title() { return tr("liker_total", likers.size()); }
    @Override void refreshDemo() { likers = demo.source.likers(postId); }
    private int rowHeight(Liker liker) {
        return Math.max(controlHeight(), SpacePostCards.lines(this, liker.name(), nameWidth()).size() * lineHeight()) + pad();
    }
    private int nameWidth() { return Math.max(1, width() - 3 * pad() - 2 * lineHeight()); }
    @Override protected int contentHeight() {
        int height = 2 * pad();
        for (var liker : likers) height += rowHeight(liker);
        return height;
    }
    @Override protected int pageBackground() { return spaceContentColor(); }
    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        g.enableScissor(x, y, x + w, y + contentViewHeight());
        try {
            int offset = pad();
            for (var liker : likers) {
                int top = y + scrollY(offset);
                int height = rowHeight(liker);
                offset += height;
                if (top + height <= y || top >= y + contentViewHeight()) continue;
                int size = Math.min(controlHeight(), 2 * lineHeight());
                demo.avatar(g, liker.subject(), x + pad(), top, size, colors().textMuted());
                int lineTop = top;
                for (var line : SpacePostCards.lines(this, liker.name(), nameWidth())) {
                    PhoneText.draw(g, font(), line, x + 2 * pad() + size, lineTop,
                            colors().textPrimary(), PhoneText.scale(1.0f));
                    lineTop += lineHeight();
                }
            }
        } finally { g.disableScissor(); }
    }
}
