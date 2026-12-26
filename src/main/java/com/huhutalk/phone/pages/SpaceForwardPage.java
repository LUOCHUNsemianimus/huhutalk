package com.huhutalk.phone.pages;

import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.client.space.GroupSpaceForwardClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.contact.PlayerContactClient;
import com.huhutalk.common.contact.PlayerContactProtocol.Entry;
import com.huhutalk.common.contact.PlayerContactProtocol.Status;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class SpaceForwardPage extends SpacePhonePage {
    private final UUID post;
    private final Map<UUID, UUID> groupRequests = new HashMap<>();
    private boolean groupEntry;
    private final Map<UUID, UUID> playerRequests = new HashMap<>();
    private final List<Entry> contacts = new java.util.ArrayList<>();
    private final Map<String, UUID> maidRequests = new HashMap<>();
    private List<com.huhutalk.network.S2CMaidListPacket.MaidDisplayInfo> maids = List.of();
    private boolean requestedMaids;
    private UUID contactRequest;
    private long contactDeadline;
    private int contactPage;
    private boolean moreContacts = true;
    private List<SpaceForwardContacts.Row> players = List.of();
    private boolean openingGroups;
    private int generation;
    private boolean sending;
    private String status = "";

    SpaceForwardPage(UUID post) { this.post = post; }

    @Override protected String title() { return tr("forward_to"); }

    @Override void update(long now) {
        boolean canChooseGroup = groupsAvailable();
        if (groupEntry != canChooseGroup) {
            groupEntry = canChooseGroup;
            setScrollOffset(scrollOffset());
            dirty();
        }
        if (contactRequest != null) {
            var response = PlayerContactClient.take(contactRequest);
            if (response != null || now >= contactDeadline) {
                PlayerContactClient.cancel(contactRequest);
                contactRequest = null;
                if (response != null && response.status() == Status.OK) {
                    contacts.addAll(response.entries());
                    contactDeadline = now + REQUEST_GAP;
                    contactPage++;
                    moreContacts = response.hasMore();
                }
                if (response != null && response.status() != Status.OK && response.status() != Status.RATE_LIMITED) {
                    moreContacts = false;
                }
                dirty();
            }
        }
        if (moreContacts && contactRequest == null && now >= contactDeadline
                && PlayerContactClient.available()) loadContacts(now);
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
        } else if (requestedMaids) {
            requestedMaids = false;
            maids = List.of();
            dirty();
        }
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) return;
        var recent = PlayerConversationClient.conversations().stream()
                .filter(row -> PlayerConversationClient.hasInteraction(row.peer()))
                .map(row -> new SpaceForwardContacts.Row(row.peer(), row.name())).toList();
        var online = mc.getConnection().getOnlinePlayers().stream()
                .map(info -> new SpaceForwardContacts.Row(info.getProfile().getId(), info.getProfile().getName()))
                .toList();
        var merged = SpaceForwardContacts.merge(mc.player.getUUID(), contacts.stream()
                .map(entry -> new SpaceForwardContacts.Row(entry.id(), entry.name())).toList(), recent, online);
        if (!players.equals(merged)) {
            players = merged;
            setScrollOffset(scrollOffset());
            dirty();
        }
    }

    private void sendPlayer(UUID player) {
        UUID request = playerRequests.computeIfAbsent(player, ignored -> UUID.randomUUID());
        int attempt = generation;
        sending = true;
        status = tr("forward_sending");
        dirty();
        SpaceClient.forward(request, post, SpaceSubject.player(player)).thenAccept(result ->
                Minecraft.getInstance().execute(() -> {
                    if (attempt != generation || !current() || !available()) return;
                    sending = false;
                    boolean sent = result instanceof S2CSpacePacket.Forwarded;
                    status = tr(sent ? "forward_player_sent" : "forward_player_failed");
                    if (current()) dirty();
                }));
    }

    private void sendMaid(String stableId) {
        UUID request = maidRequests.computeIfAbsent(stableId, ignored -> UUID.randomUUID());
        int attempt = generation;
        sending = true;
        status = tr("forward_sending");
        dirty();
        SpaceClient.forward(request, post, SpaceSubject.maid(stableId)).thenAccept(result ->
                Minecraft.getInstance().execute(() -> {
                    if (attempt != generation || !current() || !available()) return;
                    sending = false;
                    boolean sent = result instanceof S2CSpacePacket.Forwarded;
                    status = tr(sent ? "forward_maid_sent" : "forward_maid_failed");
                    if (sent) {
                        com.huhutalk.client.ChatHistoryStorage.appendForwardedPost(stableId, request, post);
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
        if (openingGroups) return;
        generation++;
        sending = false;
        status = "";
        playerRequests.clear();
        groupRequests.clear();
        groupEntry = false;
        maidRequests.clear();
        if (contactRequest != null) PlayerContactClient.cancel(contactRequest);
        contactRequest = null;
        contacts.clear();
        players = List.of();
        maids = List.of();
        requestedMaids = false;
        contactPage = 0;
        moreContacts = true;
        contactDeadline = 0;
        setScrollOffset(0);
    }

    private boolean groupsAvailable() {
        return com.huhutalk.client.chat.GroupInboxClient.available() && GroupSpaceForwardClient.available();
    }

    private int rowCount() { return maids.size() + players.size() + (groupsAvailable() ? 1 : 0); }

    private int rowHeight() { return 2 * topBarLineHeight() + pad(); }

    @Override protected int contentHeight() { return rowCount() * rowHeight(); }

    @Override protected int bottomInset() { return status.isEmpty() ? 0 : controlHeight(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        int view = contentViewHeight();
        if (!status.isEmpty()) message(g, status, x, y + view, w, controlHeight());
        int count = rowCount();
        if (count == 0) {
            message(g, tr(contactRequest == null ? "forward_empty" : "loading"), x, y, w, view);
            return;
        }
        boolean groups = groupsAvailable();
        g.enableScissor(x, y, x + w, y + view);
        try {
            for (int i = Math.max(0, logicalY(0) / rowHeight()); i < count; i++) {
                int top = y + scrollY(i * rowHeight());
                if (top >= y + view) break;
                if (groups && i == 0) {
                    pill(g, tr("forward_group"), x + pad(), top, w - 2 * pad(), rowHeight() - 1, !sending);
                    continue;
                }
                int index = i - (groups ? 1 : 0);
                if (index < maids.size()) {
                    var maid = maids.get(index);
                    drawTarget(g, x, top, w, maid.name(), SpaceSubject.maid(maid.stableId()));
                } else {
                    var player = players.get(index - maids.size());
                    drawTarget(g, x, top, w, player.name(), SpaceSubject.player(player.id()));
                }
            }
        } finally {
            g.disableScissor();
        }
    }

    private void drawTarget(GuiGraphics g, int x, int y, int w, String name, SpaceSubject subject) {
        SpaceForwardLayout.draw(this, g, x, y, w, rowHeight(), name,
                (left, top, size) -> SpaceDisplay.avatar(g, subject, left, top, size, colors().textMuted()), !sending);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || !available() || !primary(button, action) || sending
                || y < 0 || y >= contentViewHeight() || x < pad() || x >= width() - pad()) return false;
        int index = logicalY(y) / rowHeight();
        if (index < 0 || index >= rowCount()) return false;
        if (groupsAvailable()) {
            if (index == 0) {
                openingGroups = true;
                try {
                    PhoneOverlay.pushPage(new SpaceForwardGroupPage(post, groupRequests, this::clear));
                } finally {
                    openingGroups = false;
                }
                return true;
            }
            index--;
        }
        if (index < maids.size()) sendMaid(maids.get(index).stableId());
        else sendPlayer(players.get(index - maids.size()).id());
        return true;
    }
}
