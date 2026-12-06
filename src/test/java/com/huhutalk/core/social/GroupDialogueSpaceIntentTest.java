package com.huhutalk.core.social;

import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.social.GroupDialogueScheduler.*;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import org.junit.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupDialogueSpaceIntentTest {
    @Test
    public void onlyBooleanTrueSelectsTemplate() {
        for (var value : new String[]{"true", "false", "\"true\"", "{}", "null"}) {
            assertEquals(value.equals("true"), GroupDialogueSpaceIntent.requested(JsonParser.parseString(value)));
        }
        assertFalse(GroupDialogueSpaceIntent.requested(null));
    }

    @Test
    public void eventIsStableWithinThePublishingTuple() {
        var group = UUID.randomUUID();
        var cycle = UUID.randomUUID();
        var maid = new Actor(Kind.MAID, UUID.randomUUID());
        var owner = UUID.randomUUID();
        var event = GroupDialogueSpaceIntent.key(group, cycle, maid, owner);
        assertEquals(event, GroupDialogueSpaceIntent.key(group, cycle, maid, owner));
        assertNotEquals(event, GroupDialogueSpaceIntent.key(group, cycle, maid, UUID.randomUUID()));
        assertNotEquals(event, GroupDialogueSpaceIntent.key(group, UUID.randomUUID(), maid, owner));
        assertNotEquals(event, GroupDialogueVideoIntent.key(group, cycle, maid, owner));
    }

    @Test
    public void outletRequiresMatchingSubmittedAndSettledPersonalReply() {
        var player = UUID.randomUUID();
        var operation = UUID.randomUUID();
        var maid = new Member(new Actor(Kind.MAID, UUID.randomUUID()), "Maid", player);
        var source = new Message(7, Actor.player(player), "Hello", 1000);
        var request = new Request(UUID.randomUUID(), new Scope(UUID.randomUUID(), Optional.empty()), player,
                new Event(Source.GROUP_MESSAGE, source.sequence()), Trigger.EXPLICIT, Optional.of(maid.actor().id()));

        var success = reply(request, operation, PayerType.PERSONAL, player, 0, Status.SUCCEEDED, 1001L, 1002L);
        assertTrue(GroupDialogueSpaceIntent.settled(success, operation, request, maid, source));
        assertFalse(GroupDialogueSpaceIntent.settled(success, UUID.randomUUID(), request, maid, source));
        var otherMaid = new Member(new Actor(Kind.MAID, UUID.randomUUID()), "Other maid", player);
        assertFalse(GroupDialogueSpaceIntent.settled(success, operation, request, otherMaid, source));

        for (var status : new Status[]{Status.RESERVED, Status.UNKNOWN, Status.FAILED, Status.RELEASED}) {
            var payment = reply(request, operation, PayerType.PERSONAL, player, 0, status, 1001L, 1002L);
            assertFalse(status.name(), GroupDialogueSpaceIntent.settled(payment, operation, request, maid, source));
        }
        var notSent = reply(request, operation, PayerType.PERSONAL, player, 0, Status.SUCCEEDED, null, 1002L);
        var notSettled = reply(request, operation, PayerType.PERSONAL, player, 0, Status.SUCCEEDED, 1001L, null);
        var sponsored = reply(request, operation, PayerType.SPONSOR, player, 1, Status.SUCCEEDED, 1001L, 1002L);
        var wrongPayer = reply(request, operation, PayerType.PERSONAL, UUID.randomUUID(), 0,
                Status.SUCCEEDED, 1001L, 1002L);
        assertFalse("missing submission", GroupDialogueSpaceIntent.settled(notSent, operation, request, maid, source));
        assertFalse("missing settlement", GroupDialogueSpaceIntent.settled(notSettled, operation, request, maid, source));
        assertFalse("sponsor", GroupDialogueSpaceIntent.settled(sponsored, operation, request, maid, source));
        assertFalse("wrong payer", GroupDialogueSpaceIntent.settled(wrongPayer, operation, request, maid, source));
    }

    private static Entry reply(Request request, UUID operation, PayerType payerType, UUID payer, int units,
                               Status status, Long submittedAt, Long settledAt) {
        return new Entry(request.id(), operation, request.scope().group(), null, request.trigger(),
                request.player(), request.event(), request.targetMaid().orElseThrow(), payerType, payer,
                1, 1, 0, "test", Stage.REPLY, "2026-12-05", units, units, status, Failure.NONE,
                1000L, submittedAt, settledAt, null);
    }
}
