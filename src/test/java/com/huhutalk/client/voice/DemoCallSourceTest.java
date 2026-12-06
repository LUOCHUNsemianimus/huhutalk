package com.huhutalk.client.voice;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Actor;
import com.huhutalk.api.phone.demo.DemoPhoneHost.ActorKind;
import com.huhutalk.api.phone.demo.DemoPhoneHost.CallDisplay;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Group;
import com.huhutalk.api.phone.demo.DemoPhoneHost.IncomingCall;
import com.huhutalk.client.space.DemoGroupSource;
import com.huhutalk.client.space.DemoSpaceSource;
import java.util.List;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class DemoCallSourceTest {
    private static final UUID CALLER = new UUID(0, 1);
    private static final UUID OUTSIDER = new UUID(0, 2);
    private static final UUID GROUP = new UUID(0, 3);
    private static final UUID CALL = new UUID(0, 4);
    private static final UUID OTHER_CALL = new UUID(0, 5);

    private DemoCallSource source() {
        var actors = new DemoSpaceSource();
        actors.putActor(new Actor(CALLER, ActorKind.MAID, "Caller", null));
        actors.putActor(new Actor(OUTSIDER, ActorKind.PLAYER, "Outsider", null));
        var groups = new DemoGroupSource(actors);
        groups.define(new Group(GROUP, "Group", List.of(CALLER)));
        return new DemoCallSource(actors, groups);
    }

    @Test public void validatesBeforeChangingStateAndKeepsCompletedEventIds() {
        var source = source();
        var overlay = new IncomingCall(CALL, CALLER, CallDisplay.OVERLAY, null);
        var group = new IncomingCall(OTHER_CALL, CALLER, CallDisplay.PHONE_FULLSCREEN, GROUP);
        assertThrows(NullPointerException.class, () -> source.show(new IncomingCall(CALL, CALLER, null, null)));
        assertThrows(NullPointerException.class, () -> source.show(new IncomingCall(null, CALLER, CallDisplay.OVERLAY, null)));
        assertThrows(IllegalArgumentException.class, () -> source.show(new IncomingCall(CALL, OUTSIDER, CallDisplay.OVERLAY, GROUP)));
        assertThrows(IllegalArgumentException.class, () -> source.show(new IncomingCall(CALL, GROUP, CallDisplay.OVERLAY, null)));
        assertThrows(IllegalArgumentException.class, () -> source.show(new IncomingCall(CALL, CALLER, CallDisplay.OVERLAY, CALL)));
        assertTrue(source.show(overlay));
        assertFalse(source.show(new IncomingCall(CALL, CALLER, CallDisplay.OVERLAY, null)));
        assertThrows(IllegalArgumentException.class, () -> source.show(new IncomingCall(CALL, CALLER, CallDisplay.OVERLAY, GROUP)));
        assertThrows(IllegalStateException.class, () -> source.show(group));
        assertFalse(source.hangUp(overlay));
        assertTrue(source.reject(overlay));
        assertFalse(source.show(overlay));
        assertTrue(source.show(group));
        assertFalse(source.answer(overlay));
        assertTrue(source.answer(group));
        assertFalse(source.reject(group));
        assertFalse(source.answer(group));
        assertTrue(source.hangUp(group));
        assertFalse(source.hangUp(group));
        assertFalse(source.show(group));
    }

    @Test public void closingInvalidatesActionsAndNewSessionCanReplay() {
        var call = new IncomingCall(CALL, CALLER, CallDisplay.PHONE_FULLSCREEN, GROUP);
        var source = source();
        assertTrue(source.show(call));
        assertTrue(source.answer(call));
        source.close();
        source.close();
        assertFalse(source.hangUp(call));
        assertThrows(IllegalStateException.class, () -> source.show(call));
        assertTrue(source().show(call));
    }
}
