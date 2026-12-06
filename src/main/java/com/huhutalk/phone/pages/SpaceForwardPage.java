package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.client.contact.PlayerContactClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.space.GroupSpaceForwardClient;
import com.huhutalk.common.contact.PlayerContactProtocol.Status;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.S2CSpacePacket.Forwarded;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class SpaceForwardPage extends SpacePhonePage {
    private final UUID postId;
    private final Map<SpaceSubject, String> saved = new LinkedHashMap<>();
    private List<Recipient> recipients = List.of();
    private UUID contactRequest;
    private int savedPage;
    private long contactAt;
    private boolean moreSaved = true;
    private boolean sending;
    private String status = "";
    private boolean requestedMaids;

    private record Recipient(SpaceSubject identity, String name) {}

    SpaceForwardPage(UUID postId) {
        this.postId = postId;
    }

    @Override protected String title() { return tr("forward_to"); }

    @Override void update(long now) {
        if (!requestedMaids && MaidModPresence.isLoaded()) {
            requestedMaids = true;
            PacketDistributor.sendToServer(new C2SRequestMaidListPacket());
        }
        updateSaved(now);
        Map<SpaceSubject, String> available = new LinkedHashMap<>(saved);
        for (var conversation : PlayerConversationClient.conversations()) {
            if (!PlayerConversationClient.hasInteraction(conversation.peer())) continue;
            var identity = SpaceSubject.player(conversation.peer());
            available.putIfAbsent(identity, SpaceDisplay.name(identity, conversation.name()));
        }
        var mc = Minecraft.getInstance();
        for (var entry : mc.getConnection().getOnlinePlayers()) {
            var profile = entry.getProfile();
            if (!profile.getId().equals(mc.player.getUUID())) {
                available.put(SpaceSubject.player(profile.getId()), profile.getName());
            }
        }
        if (MaidModPresence.isLoaded()) {
            for (var maid : MaidListCache.getList()) available.put(SpaceSubject.maid(maid.stableId()), maid.name());
        }
        var rows = available.entrySet().stream().map(entry -> new Recipient(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing((Recipient row) -> row.identity().kind())
                        .thenComparing(Recipient::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(row -> row.identity().id())).toList();
        if (!rows.equals(recipients)) {
            recipients = rows;
            setScrollOffset(scrollOffset());
            dirty();
        }
    }

    private void updateSaved(long now) {
        if (contactRequest != null) {
            var result = PlayerContactClient.take(contactRequest);
            if (result != null) {
                contactRequest = null;
                if (result.status() == Status.OK) {
                    for (var entry : result.entries()) saved.put(SpaceSubject.player(entry.id()), entry.name());
                    moreSaved = result.hasMore();
                    savedPage++;
                } else if (result.status() != Status.RATE_LIMITED) {
                    moreSaved = false;
                }
            } else if (now - contactAt > TimeUnit.SECONDS.toNanos(5)) {
                PlayerContactClient.cancel(contactRequest);
                contactRequest = null;
            }
        }
        if (moreSaved && contactRequest == null && now >= contactAt + REQUEST_GAP && PlayerContactClient.available()) {
            contactRequest = PlayerContactClient.saved(savedPage);
            contactAt = now;
        }
    }

    private int rowHeight() { return 2 * topBarLineHeight() + pad(); }

    @Override protected int bottomInset() { return status.isEmpty() ? 0 : controlHeight(); }

    private int groupRows() {
        return GroupChatPage.available() && GroupSpaceForwardClient.available() ? 1 : 0;
    }

    @Override protected int contentHeight() { return (groupRows() + recipients.size()) * rowHeight(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        int view = contentViewHeight();
        if (!status.isEmpty()) message(g, status, x, y + view, w, controlHeight());
        if (recipients.isEmpty() && groupRows() == 0) {
            message(g, tr(contactRequest != null ? "loading" : "forward_empty"), x, y, w, view);
            return;
        }
        int rowHeight = rowHeight();
        g.enableScissor(x, y, x + w, y + view);
        try {
            int groupRows = groupRows();
            if (groupRows != 0) {
                PhoneText.drawCenteredIn(g, font(), tr("forward_group"), x, y + scrollY(0), w, rowHeight,
                        colors().textPrimary(), topBarTextScale());
            }
            for (int i = Math.max(0, logicalY(0) / rowHeight - groupRows); i < recipients.size(); i++) {
                int top = y + scrollY((i + groupRows) * rowHeight);
                if (top >= y + view) break;
                var row = recipients.get(i);
                int size = rowHeight - pad();
                SpaceDisplay.avatar(g, row.identity(), x + pad(), top + pad() / 2, size, colors().textMuted());
                int left = x + 2 * pad() + size;
                float scale = topBarTextScale();
                String name = PhoneText.truncate(font(), row.name(), x + w - pad() - left, scale);
                PhoneText.drawLeftIn(g, font(), name, left, top, x + w - pad() - left, rowHeight,
                        0, colors().textPrimary(), scale);
                g.fill(x + pad(), top + rowHeight - 1, x + w - pad(), top + rowHeight, colors().divider());
            }
        } finally {
            g.disableScissor();
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || !primary(button, action) || y < 0 || y >= contentViewHeight()) return false;
        int index = logicalY(y) / rowHeight();
        if (sending) return true;
        int groupRows = groupRows();
        if (groupRows != 0 && index == 0) {
            PhoneOverlay.pushPage(GroupChatPage.forwardPicker(postId));
            return true;
        }
        index -= groupRows;
        if (index < 0 || index >= recipients.size()) return false;
        var row = recipients.get(index);
        sending = true;
        status = tr("forward_sending");
        request(SpaceClient.forward(postId, row.identity()), result -> {
            sending = false;
            if (result instanceof Forwarded) {
                PhoneOverlay.popPage();
                PhoneOverlay.pushPage(row.identity().kind() == SpaceSubject.Kind.MAID
                        ? new ChatPage(row.identity().id(), row.name())
                        : new ChatPage(UUID.fromString(row.identity().id()), row.name()));
            } else {
                status = error(result);
            }
        });
        dirty();
        return true;
    }

    @Override void invalidate() {
        if (sending) status = tr("unavailable");
        sending = false;
    }

    @Override void clear() {
        PlayerContactClient.cancel(contactRequest);
        contactRequest = null;
        savedPage = 0;
        moreSaved = true;
        saved.clear();
        recipients = List.of();
        requestedMaids = sending = false;
        status = "";
        setScrollOffset(0);
    }
}
