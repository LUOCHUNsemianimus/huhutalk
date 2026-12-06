package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.S2CMaidListPacket.MaidDisplayInfo;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.List;

final class SpaceMaidListPage extends SpacePhonePage {
    private List<MaidDisplayInfo> maids = List.of();
    private boolean requested;
    private List<MaidDisplayInfo> source;

    @Override protected String title() { return tr("maid_spaces"); }

    @Override void update(long now) {
        if (!requested) {
            requested = true;
            var connection = Minecraft.getInstance().getConnection();
            if (connection != null && NetworkRegistry.hasChannel(connection, C2SRequestMaidListPacket.TYPE.id())) {
                PacketDistributor.sendToServer(new C2SRequestMaidListPacket());
            }
        }
        var current = MaidListCache.getList();
        if (source != current) {
            source = current;
            maids = current.stream().sorted(java.util.Comparator.comparing(MaidDisplayInfo::name)
                    .thenComparing(MaidDisplayInfo::stableId)).toList();
            dirty();
        }
    }

    @Override void clear() {
        maids = List.of();
        requested = false;
        source = null;
    }

    private int rowHeight() { return controlHeight() + pad(); }
    @Override protected int contentHeight() { return (maids.size() + 1) * rowHeight(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        if (maids.isEmpty()) {
            message(g, tr(current() ? "no_maids" : "unavailable"), x, y, w, h);
            return;
        }
        for (int i = 0; i < maids.size(); i++) {
            int top = scrollY(pad() + i * rowHeight());
            if (top + controlHeight() <= 0 || top >= h) continue;
            var maid = maids.get(i);
            drawMaid(this, g, maid.stableId(), maid.name(), "", x, y + top, w, controlHeight(), topBarTextScale());
        }
    }

    static void drawMaid(SpacePhonePage page, GuiGraphics g, String id, String name, String detail,
                         int x, int y, int width, int height, float textScale) {
        int gap = page.pad();
        int size = Math.min(height, page.lineHeight() * 2);
        SpaceDisplay.avatar(g, SpaceSubject.maid(id), x + gap, y + (height - size) / 2,
                size, page.uiColors().textMuted());
        int left = x + size + 2 * gap;
        int textWidth = width - size - 3 * gap;
        int line = detail.isEmpty() ? height : height / 2;
        PhoneText.drawLeftIn(g, page.uiFont(), name, left, y, textWidth, line, 0,
                page.uiColors().textPrimary(), textScale);
        if (!detail.isEmpty()) {
            PhoneText.drawLeftIn(g, page.uiFont(), detail, left, y + line, textWidth, height - line, 0,
                    page.uiColors().textSecondary(), textScale);
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || logicalY(y) < pad()) return false;
        int row = (logicalY(y) - pad()) / rowHeight();
        if (row >= maids.size() || (logicalY(y) - pad()) % rowHeight() >= controlHeight()) return false;
        PhoneOverlay.pushPage(new AuthorSpacePage(SpaceSubject.maid(maids.get(row).stableId())));
        return true;
    }
}
