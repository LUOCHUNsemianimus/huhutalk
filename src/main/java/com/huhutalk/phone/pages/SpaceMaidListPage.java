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
            int size = topBarLineHeight() * 2;
            SpaceDisplay.avatar(g, SpaceSubject.maid(maid.stableId()), x + pad(), y + top,
                    Math.min(size, controlHeight()), colors().textMuted());
            PhoneText.drawLeftIn(g, font(), maid.name(),
                    x + size + 2 * pad(), y + top, w - size - 2 * pad(), controlHeight(), 0, colors().textPrimary(), topBarTextScale());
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
