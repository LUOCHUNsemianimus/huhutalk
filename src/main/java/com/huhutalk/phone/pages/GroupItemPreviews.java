package com.huhutalk.phone.pages;

import com.huhutalk.network.GroupItemPayloads.Result;
import com.huhutalk.network.GroupItemPayloads.TransferResult;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class GroupItemPreviews {
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(3);
    private final Map<UUID, Snapshot> snapshots = new HashMap<>();
    private Set<UUID> visible = Set.of();
    private Request pending;

    record Snapshot(TransferResult result, long refreshAt) {}
    private record Request(UUID id, UUID attachment, long deadline) {}

    void clear() {
        snapshots.clear();
        visible = Set.of();
        pending = null;
    }

    boolean retainVisible(Set<UUID> attachments) {
        visible = Set.copyOf(attachments);
        return snapshots.keySet().retainAll(visible);
    }

    Snapshot snapshot(UUID attachment) {
        return snapshots.get(attachment);
    }

    UUID next(Set<UUID> orderedVisible, long now) {
        if (pending != null) return null;
        UUID next = null;
        long oldest = 0;
        for (UUID attachment : orderedVisible) {
            Snapshot snapshot = snapshots.get(attachment);
            if (snapshot == null) return attachment;
            long elapsed = now - snapshot.refreshAt();
            if (elapsed >= 0 && (next == null || elapsed > oldest)) {
                next = attachment;
                oldest = elapsed;
            }
        }
        return next;
    }

    void begin(UUID request, UUID attachment, long now) {
        pending = new Request(request, attachment, now + TIMEOUT);
    }

    boolean expire(long now) {
        if (pending == null || now - pending.deadline() < 0) return false;
        UUID attachment = pending.attachment();
        pending = null;
        if (!visible.contains(attachment)) return false;
        snapshots.put(attachment, new Snapshot(null, now + TIMEOUT));
        return true;
    }

    boolean receive(TransferResult response, long now) {
        if (pending == null || !pending.id().equals(response.request()) || now - pending.deadline() >= 0) {
            return false;
        }
        UUID attachment = pending.attachment();
        pending = null;
        if (!visible.contains(attachment)) return false;
        int seconds = response.result() == Result.BUSY ? 1 : 5;
        snapshots.put(attachment, new Snapshot(response, now + TimeUnit.SECONDS.toNanos(seconds)));
        return true;
    }
}
