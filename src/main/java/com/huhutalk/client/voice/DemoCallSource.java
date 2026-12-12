package com.huhutalk.client.voice;

import com.huhutalk.api.phone.demo.DemoPhoneHost.IncomingCall;
import com.huhutalk.client.space.DemoGroupSource;
import com.huhutalk.client.space.DemoSpaceSource;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Session-owned event history and local call state. */
public final class DemoCallSource {
    private final DemoSpaceSource actors;
    private final DemoGroupSource groups;
    private final Map<UUID, IncomingCall> events = new HashMap<>();
    private IncomingCall current;
    private boolean connected;
    private boolean closed;

    public DemoCallSource(DemoSpaceSource actors, DemoGroupSource groups) {
        this.actors = actors;
        this.groups = groups;
    }

    public boolean show(IncomingCall call) {
        if (closed) throw new IllegalStateException("Demo calls are closed");
        Objects.requireNonNull(call.id(), "call.id");
        Objects.requireNonNull(call.display(), "call.display");
        actors.actor(Objects.requireNonNull(call.callerId(), "call.callerId"));
        if (call.groupId() != null && !groups.view(call.groupId()).definition().memberIds().contains(call.callerId())) {
            throw new IllegalArgumentException("Caller is outside demo group " + call.groupId());
        }
        var previous = events.get(call.id());
        if (previous != null) {
            if (previous.equals(call)) return false;
            throw new IllegalArgumentException("Conflicting demo call " + call.id());
        }
        if (current != null) throw new IllegalStateException("Another demo call is active");
        events.put(call.id(), call);
        current = call;
        return true;
    }

    public boolean answer(IncomingCall call) {
        if (call == null || current != call || connected) return false;
        connected = true;
        return true;
    }

    public boolean reject(IncomingCall call) {
        if (call == null || current != call || connected) return false;
        current = null;
        return true;
    }

    public boolean hangUp(IncomingCall call) {
        if (call == null || current != call || !connected) return false;
        current = null;
        connected = false;
        return true;
    }

    public void close() {
        current = null;
        connected = false;
        events.clear();
        closed = true;
    }
}
