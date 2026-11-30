package com.huhutalk.core.voice;

import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.VoiceCallProtocol.ErrorCode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** A single server's pending invites and issued IDs. The server thread owns all access. */
final class MaidCallInvitations {
    static final int RING_TICKS = 30 * 20;

    record Pending(MaidCallInvitation invitation, long expiresAt, BooleanSupplier stillAllowed) {
        boolean accepts(MaidCallInvitation.Decision decision, long now) {
            return decision == MaidCallInvitation.Decision.ACCEPT && now < expiresAt && stillAllowed.getAsBoolean();
        }
    }

    private final Map<UUID, Pending> byPlayer = new HashMap<>();
    private final Set<UUID> issued = new HashSet<>();

    boolean hasPlayer(UUID player) {
        return byPlayer.containsKey(player);
    }

    boolean hasMaid(String maidId) {
        return byPlayer.values().stream().anyMatch(pending -> pending.invitation().maidId().equals(maidId));
    }

    boolean offer(UUID recipient, MaidCallInvitation invitation, long now) {
        return offer(recipient, invitation, now, () -> true);
    }

    boolean offer(UUID recipient, MaidCallInvitation invitation, long now, BooleanSupplier stillAllowed) {
        if (hasPlayer(recipient) || !issued.add(invitation.id())) return false;
        byPlayer.put(recipient, new Pending(invitation, now + RING_TICKS, stillAllowed));
        return true;
    }

    Pending take(UUID player, UUID invitationId) {
        Pending pending = byPlayer.get(player);
        if (pending == null || !pending.invitation().id().equals(invitationId)) return null;
        byPlayer.remove(player);
        return pending;
    }

    void expire(long now, BiConsumer<UUID, UUID> close) {
        var iterator = byPlayer.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (now < entry.getValue().expiresAt()) continue;
            UUID player = entry.getKey();
            UUID invitation = entry.getValue().invitation().id();
            iterator.remove();
            close.accept(player, invitation);
        }
    }

    void logout(UUID player) {
        byPlayer.remove(player);
    }

    static ErrorCode permission(boolean alive, BooleanSupplier ownedByPlayer, BooleanSupplier hasPhone) {
        if (!alive) return ErrorCode.MAID_OFFLINE;
        if (!ownedByPlayer.getAsBoolean()) return ErrorCode.NO_PERMISSION;
        if (!hasPhone.getAsBoolean()) return ErrorCode.NO_PHONE;
        return null;
    }
}
