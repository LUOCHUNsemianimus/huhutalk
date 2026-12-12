package com.huhutalk.client.voice;

import com.huhutalk.client.voice.GroupVideoClient.CallKey;
import com.huhutalk.client.voice.GroupVideoClient.CallModes;
import com.huhutalk.network.GroupVideoPayloads.Snapshot;
import com.huhutalk.network.GroupVideoPayloads.Status;
import java.util.List;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupVideoClientModeTest {
    @Test
    public void invitationButtonsRequireMatchingModeAndRenderedCall() {
        var modes = new CallModes();
        UUID group = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var voiceInvite = invitation(group, first, Status.INVITED);
        modes.invited(CallKey.of(voiceInvite), true);
        assertFalse(modes.matchesInvitation(voiceInvite, group, null, false));
        assertTrue(modes.matchesInvitation(voiceInvite, group, null, true));
        assertTrue(modes.matchesInvitation(invitation(group, first, Status.INVITED), group, first, true));
        assertFalse(modes.matchesInvitation(invitation(group, first, Status.ENDED), group, first, true));
        assertFalse(modes.matchesInvitation(voiceInvite, UUID.randomUUID(), first, true));

        var replacement = invitation(group, second, Status.INVITED);
        modes.invited(CallKey.of(replacement), true);
        assertFalse(modes.matchesInvitation(replacement, group, first, true));
        assertTrue(modes.matchesInvitation(replacement, group, null, true));

        modes.invited(CallKey.of(replacement), false);
        assertFalse(modes.matchesInvitation(replacement, group, second, true));
        assertTrue(modes.matchesInvitation(replacement, group, null, false));
    }

    private static Snapshot invitation(UUID group, UUID call, Status status) {
        return new Snapshot(group, "Group", call, null, status, List.of(), List.of(), List.of());
    }

    @Test
    public void joinedVoiceSurvivesInvitePressureAndDuplicateSnapshots() {
        var modes = new CallModes();
        var active = new CallKey(UUID.randomUUID(), UUID.randomUUID());
        modes.mark(active);
        modes.joined(active, modes.consume(active));
        for (int index = 0; index < 96; index++) {
            var invite = new CallKey(UUID.randomUUID(), UUID.randomUUID());
            modes.mark(invite);
            modes.invited(invite, modes.consume(invite));
            assertTrue(modes.isVoice(invite));
            modes.forgetOffer(invite.group());
        }
        assertFalse(modes.consume(active));
        assertTrue(modes.isVoice(active));
        modes.joined(active, modes.isVoice(active));
        assertTrue(modes.isVoice(active));
    }

    @Test
    public void markersAndRequestsAreScopedAndResetWithTheConnection() {
        var modes = new CallModes();
        var voice = new CallKey(UUID.randomUUID(), UUID.randomUUID());
        var replacement = new CallKey(voice.group(), UUID.randomUUID());
        modes.mark(voice);
        assertFalse(modes.consume(new CallKey(UUID.randomUUID(), voice.call())));
        assertFalse(modes.consume(voice));
        modes.invited(voice, true);
        modes.request(voice.group(), voice.call());
        assertTrue(modes.expectsVoice(voice));
        assertFalse(modes.expectsVoice(replacement));
        modes.joined(voice, true);
        modes.joined(replacement, false);
        modes.end(voice);
        assertTrue(modes.ended(voice));
        assertFalse(modes.isVoice(voice));
        assertFalse(modes.isVoice(replacement));

        modes.request(voice.group(), null);
        modes.mark(voice);
        modes.reset();
        assertFalse(modes.ended(voice));
        assertFalse(modes.expectsVoice(voice));
        assertFalse(modes.consume(voice));
    }
}
