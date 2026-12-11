package com.huhutalk.client.chat;

import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.InboxRequest;
import com.huhutalk.network.GroupChatPayloads.InboxResponse;
import com.huhutalk.network.GroupChatPayloads.OptionsUpdate;
import com.huhutalk.network.GroupChatPayloads.ReadThrough;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupChatPayloads.Summary;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class GroupInboxClient {
    private static final Map<UUID, Summary> ROWS = new LinkedHashMap<>();
    private static ClientPacketListener session;
    private static UUID cursor;
    private static UUID pending;
    private static boolean more;
    private static long nextRequest;
    private static long deadline;
    private static int timeouts;
    private static UUID newMessageNotice;
    private static List<Long> newMessageSequences = List.of();

    private GroupInboxClient() {}

    public static boolean available() {
        return session != null && NetworkRegistry.hasChannel(session, InboxRequest.TYPE.id())
                && NetworkRegistry.hasChannel(session, InboxResponse.TYPE.id())
                && NetworkRegistry.hasChannel(session, Request.TYPE.id())
                && NetworkRegistry.hasChannel(session, Response.TYPE.id());
    }

    private static void checkSession() {
        var connection = Minecraft.getInstance().getConnection();
        if (connection != session) {
            session = connection;
            ROWS.clear();
            pending = cursor = null;
            more = false;
            nextRequest = 0;
            newMessageNotice = null;
        }
    }

    public static List<Summary> rows() {
        checkSession();
        return List.copyOf(ROWS.values());
    }

    public static void refresh() {
        checkSession();
        if (pending == null && !more) {
            cursor = null;
            more = available();
            timeouts = 0;
        }
    }

    public static void tick() {
        checkSession();
        if (!more || !available()) return;
        long now = System.nanoTime();
        if (pending != null && now - deadline >= 0) {
            pending = null;
            if (++timeouts >= 2) {
                more = false;
                return;
            }
        }
        if (pending != null || now - nextRequest < 0) return;
        pending = UUID.randomUUID();
        deadline = now + 8_000_000_000L;
        nextRequest = now + 200_000_000L;
        PacketDistributor.sendToServer(new Request(pending, Action.INBOX, cursor, 0, "", List.of()).payload());
    }

    public static void receive(InboxResponse response, Player player) {
        checkSession();
        if (player != Minecraft.getInstance().player || !response.request().equals(pending)) return;
        pending = null;
        timeouts = 0;
        for (Summary row : response.summaries()) {
            UUID id = row.group().id();
            var previous = ROWS.get(id);
            if (previous == null || row.activity() >= previous.activity()
                    || row.latest() != null && previous.latest() == null) ROWS.put(id, row);
            cursor = id;
        }
        more = response.more();
        PhoneScreenTarget.markDirty();
    }

    public static void receive(Response response, Player player) {
        checkSession();
        if (player != Minecraft.getInstance().player || !available()) return;
        if (pending != null && pending.equals(response.request())) {
            pending = null;
            if (response.status() != Status.BUSY) more = false;
            return;
        }
        if (response.status() != Status.OK || response.groups().size() != 1) return;
        if (response.request() == null) {
            newMessageNotice = null;
            newMessageSequences = List.of();
        }
        var group = response.groups().getFirst();
        var previous = ROWS.get(group.id());
        var latest = previous == null ? null : previous.latest();
        int unread = previous == null ? 0 : previous.unread();
        long activity = previous == null ? System.currentTimeMillis() : previous.activity();
        if (!response.messages().isEmpty()) {
            var added = response.messages().getLast();
            if (latest == null || added.sequence() > latest.sequence()) {
                if (response.request() == null) {
                    long previousSequence = latest == null ? 0 : latest.sequence();
                    var self = Actor.player(player.getUUID());
                    newMessageSequences = response.messages().stream()
                            .filter(row -> row.sequence() > previousSequence && !row.sender().equals(self)).map(row -> row.sequence()).toList();
                    unread += newMessageSequences.size();
                    if (!newMessageSequences.isEmpty()) newMessageNotice = group.id();
                }
                latest = added;
                activity = added.timestampMillis();
            }
        }
        ROWS.put(group.id(), new Summary(group, latest, activity, unread));
        PhoneScreenTarget.markDirty();
    }

    /** The server follows a live message push with its existing, recipient-specific notice. */
    public static List<Long> consumeMessageNotice(UUID group) {
        if (!group.equals(newMessageNotice)) return List.of();
        var sequences = newMessageSequences;
        newMessageNotice = null;
        newMessageSequences = List.of();
        return sequences;
    }

    public static void receive(OptionsUpdate update, Player player) {
        checkSession();
        if (player != Minecraft.getInstance().player) return;
        if (update.removed()) {
            ROWS.remove(update.group());
        } else if (update.clearedThrough() > 0) {
            var previous = ROWS.get(update.group());
            if (previous != null && previous.latest() != null
                    && previous.latest().sequence() <= update.clearedThrough()) {
                ROWS.put(update.group(), new Summary(previous.group(), null, previous.activity(), 0));
            }
        }
        PhoneScreenTarget.markDirty();
    }

    public static Summary row(UUID id) {
        checkSession();
        return ROWS.get(id);
    }

    public static void receive(ReadThrough receipt, Player player) {
        checkSession();
        if (player != Minecraft.getInstance().player) return;
        var row = ROWS.get(receipt.group());
        if (row != null && row.latest() != null && receipt.sequence() >= row.latest().sequence()) {
            ROWS.put(receipt.group(), new Summary(row.group(), row.latest(), row.activity(), 0));
            PhoneScreenTarget.markDirty();
        }
    }
}
