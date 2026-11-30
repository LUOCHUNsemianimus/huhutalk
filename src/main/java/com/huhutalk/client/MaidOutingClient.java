package com.huhutalk.client;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.network.S2CMaidOutingPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;

public final class MaidOutingClient {
    private MaidOutingClient() {}

    public static String display(String body) {
        return PhoneText.tr("gui.huhutalk.chat.maid_initiated", body);
    }

    public static void receive(S2CMaidOutingPacket packet) {
        if (!ChatHistoryStorage.appendMaidOuting(packet.stableId(), packet.messageId(), packet.body())) return;
        String text = display(packet.body());
        if (PhoneOverlay.getCurrentPage() instanceof ChatPage chat && chat.matchesMaid(packet.stableId())) {
            chat.onMaidOuting(text);
            if (PhoneOverlay.isVisible()) return;
        }
        NotificationManager.addUnread(packet.stableId(), 1, text);
    }
}
