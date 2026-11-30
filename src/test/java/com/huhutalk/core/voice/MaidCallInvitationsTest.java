package com.huhutalk.core.voice;

import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.MaidCallInvitation.Decision;
import com.huhutalk.common.voice.VoiceCallProtocol.ErrorCode;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

import static org.junit.Assert.*;

public class MaidCallInvitationsTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final MaidCallInvitation invite = new MaidCallInvitation(UUID.randomUUID(), "maid", "Maid");
    private final MaidCallInvitations calls = new MaidCallInvitations();

    @Test
    public void invitationPacketCarriesBothModesAndScopedClose() {
        for (var mode : MaidCallInvitation.Mode.values()) {
            var offer = new MaidCallInvitation(UUID.randomUUID(), "maid", "Maid", mode);
            roundTrip(new S2CMaidCallInvitationPacket(offer.id(), offer));
            roundTrip(new S2CMaidCallInvitationPacket(offer.id(), null));
        }
    }

    private static void roundTrip(S2CMaidCallInvitationPacket packet) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            S2CMaidCallInvitationPacket.STREAM_CODEC.encode(buffer, packet);
            assertEquals(packet, S2CMaidCallInvitationPacket.STREAM_CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void voiceInvitationRechecksPermissionAtAnswer() {
        var voice = new MaidCallInvitation(UUID.randomUUID(), "maid", "Maid", MaidCallInvitation.Mode.VOICE);
        var allowed = new AtomicBoolean(true);
        assertTrue(calls.offer(owner, voice, 0, allowed::get));
        allowed.set(false);
        var pending = calls.take(owner, voice.id());
        assertEquals(MaidCallInvitation.Mode.VOICE, pending.invitation().mode());
        assertFalse(pending.accepts(Decision.ACCEPT, 1));
        assertFalse(calls.hasPlayer(owner));
        assertFalse(calls.offer(owner, voice, 2));
    }

    @Test
    public void onlyTheRecipientCanConsumeTheExactInvitationOnce() {
        assertTrue(calls.offer(owner, invite, 0));
        assertNull(calls.take(other, invite.id()));
        assertNull(calls.take(owner, UUID.randomUUID()));
        assertTrue(calls.hasPlayer(owner));
        assertTrue(calls.hasMaid(invite.maidId()));
        assertFalse(calls.offer(owner, new MaidCallInvitation(UUID.randomUUID(), "another", "Another"), 1));

        var pending = calls.take(owner, invite.id());
        assertEquals(invite, pending.invitation());
        assertTrue(pending.accepts(Decision.ACCEPT, 1));
        assertFalse(calls.hasPlayer(owner));
        assertFalse(calls.hasMaid(invite.maidId()));
        assertNull(calls.take(owner, invite.id()));
        assertFalse(calls.offer(owner, invite, 2));
    }

    @Test
    public void rejectAndExpiryReleaseTheReservationWithoutAllowingReplay() {
        assertTrue(calls.offer(owner, invite, 0));
        assertFalse(calls.take(owner, invite.id()).accepts(Decision.REJECT, 1));
        assertFalse(calls.hasPlayer(owner));
        assertFalse(calls.offer(owner, invite, 2));

        var later = new MaidCallInvitation(UUID.randomUUID(), invite.maidId(), invite.displayName());
        assertTrue(calls.offer(owner, later, 0));
        var expired = new ArrayList<UUID>();
        calls.expire(MaidCallInvitations.RING_TICKS - 1, (player, id) -> fail("expired early"));
        calls.expire(MaidCallInvitations.RING_TICKS, (player, id) -> {
            assertEquals(owner, player);
            expired.add(id);
        });
        assertEquals(List.of(later.id()), expired);
        assertNull(calls.take(owner, later.id()));
        assertFalse(calls.offer(owner, later, MaidCallInvitations.RING_TICKS));
    }

    @Test
    public void answerAtExpiryAndAnswerAfterLogoutCannotConnect() {
        assertTrue(calls.offer(owner, invite, 0));
        assertFalse(calls.take(owner, invite.id()).accepts(Decision.ACCEPT, MaidCallInvitations.RING_TICKS));
        var later = new MaidCallInvitation(UUID.randomUUID(), invite.maidId(), invite.displayName());
        assertTrue(calls.offer(owner, later, 0));
        calls.logout(owner);
        assertNull(calls.take(owner, later.id()));
        assertFalse(calls.hasPlayer(owner));
    }

    @Test
    public void currentMaidPermissionRequiresLifeOwnershipAndPhone() {
        assertNull(MaidCallInvitations.permission(true, () -> true, () -> true));
        assertEquals(ErrorCode.MAID_OFFLINE, MaidCallInvitations.permission(false, () -> {
            throw new AssertionError("offline maid must be rejected before checking ownership");
        }, () -> true));
        assertEquals(ErrorCode.NO_PERMISSION, MaidCallInvitations.permission(true, () -> false, () -> {
            throw new AssertionError("a different owner's maid must be rejected before checking phone");
        }));
        assertEquals(ErrorCode.NO_PHONE, MaidCallInvitations.permission(true, () -> true, () -> false));
    }
}
