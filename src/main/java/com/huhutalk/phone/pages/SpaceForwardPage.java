package com.huhutalk.phone.pages;

import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.space.GroupSpaceForwardClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.contact.PlayerContactClient;
import com.huhutalk.common.contact.PlayerContactProtocol.Entry;
import com.huhutalk.common.contact.PlayerContactProtocol.Status;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupSpaceForwardPayloads.Outcome;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class SpaceForwardPage extends SpacePhonePage {
    private final UUID post;
    private final Map<UUID, UUID> requests = new HashMap<>();
    private final Map<UUID, UUID> playerRequests = new HashMap<>();
    private final List<Entry> contacts = new java.util.ArrayList<>();
    private final Map<String, UUID> maidRequests = new HashMap<>();
    private List<com.huhutalk.network.S2CMaidListPacket.MaidDisplayInfo> maids = List.of();
    private boolean requestedMaids;
    private UUID contactRequest;
    private long contactDeadline;
    private int contactPage;
    private boolean moreContacts = true;
    private List<Group> groups = List.of();
    private boolean refreshed;
    private boolean sending;
    private String status = "";

    SpaceForwardPage(UUID post) { this.post = post; }

    @Override protected String title() { return tr("forward_choose"); }

    @Override void update(long now) {
        if (!refreshed) {
            refreshed = true;
            GroupInboxClient.refresh();
            loadContacts(now);
        }
        if (contactRequest != null) {
            var response = PlayerContactClient.take(contactRequest);
            if (response != null || now >= contactDeadline) {
                PlayerContactClient.cancel(contactRequest);
                contactRequest = null;
                if (response != null && response.status() == Status.OK) {
                    contacts.addAll(response.entries());
                    contactPage++;
                    moreContacts = response.hasMore();
                }
                setScrollOffset(scrollOffset());
                dirty();
            }
        }
        if (com.huhutalk.client.network.ServerFeatureClient.maidSpaceForward()) {
            if (!requestedMaids) {
                requestedMaids = true;
                com.huhutalk.network.transport.PacketDistributor.sendToServer(
                        new com.huhutalk.network.C2SRequestMaidListPacket());
            }
            var currentMaids = com.huhutalk.client.MaidListCache.getList().stream()
                    .filter(maid -> maid.status() == com.huhutalk.common.MaidStatus.ONLINE).toList();
            if (!maids.equals(currentMaids)) {
                maids = currentMaids;
                setScrollOffset(scrollOffset());
                dirty();
            }
        }
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        var self = Actor.player(player.getUUID());
        var current = GroupInboxClient.rows().stream().map(row -> row.group())
                .filter(group -> group.member(self) != null).toList();
        if (!groups.equals(current)) {
            groups = current;
            setScrollOffset(scrollOffset());
            dirty();
        }
    }

    private void sendPlayer(UUID player) {
        UUID request = playerRequests.computeIfAbsent(player, ignored -> UUID.randomUUID());
        sending = true;
        status = tr("forward_sending");
        dirty();
        SpaceClient.forward(request, post, SpaceSubject.player(player)).thenAccept(result ->
                Minecraft.getInstance().execute(() -> {
                    sending = false;
                    boolean sent = result instanceof S2CSpacePacket.Forwarded;
                    status = tr(sent ? "forward_player_sent" : "forward_player_failed");
                    if (sent) playerRequests.remove(player);
                    if (current()) dirty();
                }));
    }

    private void sendMaid(String stableId) {
        UUID request = maidRequests.computeIfAbsent(stableId, ignored -> UUID.randomUUID());
        sending = true;
        status = tr("forward_sending");
        dirty();
        SpaceClient.forward(request, post, SpaceSubject.maid(stableId)).thenAccept(result ->
                Minecraft.getInstance().execute(() -> {
                    sending = false;
                    boolean sent = result instanceof S2CSpacePacket.Forwarded;
                    status = tr(sent ? "forward_maid_sent" : "forward_maid_failed");
                    if (sent) {
                        com.huhutalk.client.ChatHistoryStorage.appendForwardedPost(stableId, request, post);
                        maidRequests.remove(stableId);
                    }
                    if (current()) dirty();
                }));
    }

    private void loadContacts(long now) {
        contactRequest = PlayerContactClient.saved(contactPage);
        contactDeadline = now + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        dirty();
    }

    @Override void clear() {
        if (contactRequest != null) PlayerContactClient.cancel(contactRequest);
        contactRequest = null;
        contacts.clear();
        groups = List.of();
        maids = List.of();
        requestedMaids = false;
        contactPage = 0;
        moreContacts = true;
        refreshed = false;
    }

    private int rowCount() { return maids.size() + contacts.size() + groups.size() + (moreContacts ? 1 : 0); }

    private int rowHeight() { return controlHeight() + pad(); }

    @Override protected int contentHeight() { return rowCount() * rowHeight(); }

    @Override protected int bottomInset() { return status.isEmpty() ? 0 : controlHeight(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        int view = contentViewHeight();
        if (!status.isEmpty()) message(g, status, x, y + view, w, controlHeight());
        if (rowCount() == 0) {
            message(g, tr("forward_empty"), x, y, w, view);
            return;
        }
        g.enableScissor(x, y, x + w, y + view);
        try {
            for (int i = Math.max(0, logicalY(0) / rowHeight()); i < rowCount(); i++) {
                int top = y + scrollY(i * rowHeight());
                if (top >= y + view) break;
                if (i < maids.size()) {
                    pill(g, tr("forward_maid_row", maids.get(i).name()), x + pad(), top,
                            w - 2 * pad(), controlHeight(), !sending);
                    continue;
                }
                int contactIndex = i - maids.size();
                int groupIndex = contactIndex - contacts.size();
                boolean more = groupIndex == groups.size();
                String label = more ? tr("forward_more_players")
                        : groupIndex < 0 ? tr("forward_player_row", contacts.get(contactIndex).name())
                        : tr("forward_group_row", groups.get(groupIndex).name());
                pill(g, label, x + pad(), top, w - 2 * pad(), controlHeight(),
                        !sending && (!more || contactRequest == null));
            }
        } finally {
            g.disableScissor();
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || !primary(button, action) || sending || y < 0 || y >= contentViewHeight()) return false;
        int logical = logicalY(y);
        int index = logical / rowHeight();
        if (index < 0 || index >= rowCount()
                || !hit(pad(), index * rowHeight(), width() - 2 * pad(), controlHeight(), x, logical)) return false;
        if (index < maids.size()) {
            sendMaid(maids.get(index).stableId());
            return true;
        }
        int contactIndex = index - maids.size();
        int groupIndex = contactIndex - contacts.size();
        if (groupIndex < 0) {
            sendPlayer(contacts.get(contactIndex).id());
            return true;
        }
        if (groupIndex == groups.size()) {
            if (contactRequest == null) loadContacts(System.nanoTime());
            return true;
        }
        UUID group = groups.get(groupIndex).id();
        UUID request = requests.computeIfAbsent(group, ignored -> UUID.randomUUID());
        sending = true;
        status = tr("forward_sending");
        dirty();
        GroupSpaceForwardClient.submit(request, group, post).thenAccept(outcome -> Minecraft.getInstance().execute(() -> {
            sending = false;
            status = tr(outcome == Outcome.SENT ? "forward_group_sent" : "forward_group_failed");
            if (outcome == Outcome.SENT) requests.remove(group);
            if (current()) dirty();
        }));
        return true;
    }
}
