package com.huhutalk.phone.pages;

import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.space.GroupSpaceForwardClient;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupSpaceForwardPayloads.Outcome;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.List;
import java.util.Map;
import java.util.UUID;

final class SpaceForwardGroupPage extends SpacePhonePage {
    private final UUID post;
    private final Map<UUID, UUID> requests;
    private final Runnable invalidateParent;
    private List<Group> groups = List.of();
    private Object attempt;
    private boolean refreshed;
    private String status = "";

    SpaceForwardGroupPage(UUID post, Map<UUID, UUID> requests, Runnable invalidateParent) {
        this.post = post;
        this.requests = requests;
        this.invalidateParent = invalidateParent;
    }

    @Override protected String title() { return tr("forward_group"); }

    @Override void update(long now) {
        if (!GroupSpaceForwardClient.available()) {
            if (refreshed) invalidate();
            return;
        }
        if (!refreshed) {
            GroupInboxClient.refresh();
            refreshed = true;
        }
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        var self = Actor.player(player.getUUID());
        var rows = GroupInboxClient.rows().stream().map(row -> row.group())
                .filter(group -> group.member(self) != null).toList();
        if (!rows.equals(groups)) {
            groups = rows;
            setScrollOffset(scrollOffset());
            dirty();
        }
    }

    @Override void clear() {
        attempt = null;
        groups = List.of();
        refreshed = false;
        status = "";
        setScrollOffset(0);
        dirty();
    }

    @Override void invalidate() {
        clear();
        invalidateParent.run();
    }

    @Override void sessionChanged() { invalidate(); }

    private int rowHeight() { return 2 * topBarLineHeight() + pad(); }

    @Override protected int contentHeight() { return (groups.size() + 1) * rowHeight(); }

    @Override protected int bottomInset() { return status.isEmpty() ? 0 : controlHeight(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        int view = contentViewHeight();
        if (!status.isEmpty()) message(g, status, x, y + view, w, controlHeight());
        g.enableScissor(x, y, x + w, y + view);
        try {
            pill(g, tr("forward_refresh_groups"), x + pad(), y + scrollY(0), w - 2 * pad(),
                    rowHeight() - 1, GroupSpaceForwardClient.available() && attempt == null);
            if (groups.isEmpty()) {
                message(g, tr(GroupSpaceForwardClient.available() ? "forward_empty" : "unavailable"),
                        x, y + scrollY(rowHeight()), w, rowHeight());
            }
            for (int i = Math.max(0, logicalY(0) / rowHeight() - 1); i < groups.size(); i++) {
                int top = y + scrollY((i + 1) * rowHeight());
                if (top >= y + view) break;
                Group group = groups.get(i);
                SpaceForwardLayout.draw(this, g, x, top, w, rowHeight(), group.name(),
                        (left, avatarTop, size) -> GroupAvatar.draw(g, group, left, avatarTop, size,
                                uiColors().textMuted()), attempt == null);
            }
        } finally {
            g.disableScissor();
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || !available() || !GroupSpaceForwardClient.available() || !primary(button, action)
                || attempt != null || y < 0 || y >= contentViewHeight()
                || x < pad() || x >= width() - pad()) return false;
        int index = logicalY(y) / rowHeight();
        if (index == 0) {
            GroupInboxClient.refresh();
            return true;
        }
        if (index < 1 || index > groups.size()) return false;
        send(groups.get(index - 1).id());
        return true;
    }

    private void send(UUID group) {
        var mc = Minecraft.getInstance();
        var player = mc.player;
        var token = new Object();
        attempt = token;
        status = tr("forward_sending");
        dirty();
        UUID request = requests.computeIfAbsent(group, ignored -> UUID.randomUUID());
        GroupSpaceForwardClient.submit(request, group, post).whenComplete((outcome, error) -> mc.execute(() -> {
            if (attempt != token || !current() || !available() || mc.player != player) return;
            attempt = null;
            status = tr(error == null && outcome == Outcome.SENT ? "forward_group_sent" : "forward_group_failed");
            dirty();
        }));
    }
}
