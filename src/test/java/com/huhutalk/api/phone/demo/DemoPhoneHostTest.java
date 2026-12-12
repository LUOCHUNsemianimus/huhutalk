package com.huhutalk.api.phone.demo;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Actor;
import com.huhutalk.api.phone.demo.DemoPhoneHost.ActorKind;
import com.huhutalk.api.phone.demo.DemoPhoneHost.CallDisplay;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Group;
import com.huhutalk.api.phone.demo.DemoPhoneHost.GroupMessage;
import com.huhutalk.api.phone.demo.DemoPhoneHost.IncomingCall;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.space.DemoGroupSource;
import com.huhutalk.client.space.DemoSpaceSource;
import com.huhutalk.client.voice.DemoCallSource;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class DemoPhoneHostTest {
    @Test
    public void exposesTheMethodsTheAddonDiscovers() throws ReflectiveOperationException {
        var session = DemoPhoneHost.Session.class;
        assertEquals(void.class, session.getMethod("preparePhone", Runnable.class).getReturnType());
        assertEquals(void.class, session.getMethod("openPrivateChat", ChatPage.class).getReturnType());
        assertEquals(void.class, session.getMethod("showIncomingCall", IncomingCall.class).getReturnType());
        assertEquals(void.class, session.getMethod("loadConversations", List.class).getReturnType());
        assertEquals(boolean.class, PhoneOverlay.class.getMethod("isPhoneEntered").getReturnType());
        assertEquals(void.class, PhotoLibrary.class.getMethod("releaseCaptured", String.class).getReturnType());
    }

    @Test
    public void demoGroupAndCallValidateAuthorsAndReuseOnlyTheirOwnState() {
        var actors = new DemoSpaceSource();
        var groups = new DemoGroupSource(actors);
        var calls = new DemoCallSource(actors, groups);
        UUID viewer = UUID.randomUUID();
        UUID peer = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        actors.putActor(new Actor(viewer, ActorKind.PLAYER, "Viewer", null));
        actors.putActor(new Actor(peer, ActorKind.MAID, "Peer", null));
        actors.putActor(new Actor(outsider, ActorKind.PLAYER, "Outsider", null));
        groups.define(new Group(group, "Demo group", List.of(viewer, peer)));
        var message = new GroupMessage(UUID.randomUUID(), group, peer, 100, "Demo");
        assertTrue(groups.add(message));
        assertFalse(groups.add(message));
        assertEquals(1, groups.view(group).messages().size());
        assertThrows(IllegalArgumentException.class, () -> calls.show(
                new IncomingCall(UUID.randomUUID(), outsider, CallDisplay.OVERLAY, group)));
        var call = new IncomingCall(UUID.randomUUID(), peer, CallDisplay.PHONE_FULLSCREEN, group);
        assertTrue(calls.show(call));
        assertTrue(calls.answer(call));
        assertFalse(calls.reject(call));
        assertTrue(calls.hangUp(call));
        assertFalse(calls.show(call));
        calls.close();
        groups.close();
        actors.close();
        assertThrows(IllegalStateException.class, () -> groups.view(group));
    }
}
