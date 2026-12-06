package com.huhutalk.core.space;

import com.huhutalk.common.space.ProfileAlbum.Details;
import com.huhutalk.common.space.ProfileAlbum.Photo;
import com.huhutalk.common.space.ProfileAlbum.PostPhoto;
import com.huhutalk.common.space.SpaceSubject;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Persisted beside the space timeline so posting and simultaneous album filing commit together. */
record StoredProfile(SpaceSubject subject, UUID owner, UUID publishingOwner, Details details, List<Entry> entries, Map<UUID, Entry> receipts) {
    StoredProfile {
        entries = List.copyOf(entries);
        receipts = Map.copyOf(receipts);
    }

    static StoredProfile empty(SpaceSubject subject, UUID owner) {
        return new StoredProfile(subject, owner, null, Details.EMPTY, List.of(), Map.of());
    }

    StoredProfile withDetails(Details value) {
        return new StoredProfile(subject, owner, publishingOwner, value, entries, receipts);
    }

    StoredProfile withPublishing(boolean enabled) {
        return new StoredProfile(subject, owner, enabled ? owner : null, details, entries, receipts);
    }

    StoredProfile withEntry(UUID request, Entry entry) {
        var updated = new ArrayList<>(entries);
        if (!updated.contains(entry)) updated.addFirst(entry);
        var updatedReceipts = new HashMap<>(receipts);
        updatedReceipts.put(request, entry);
        return new StoredProfile(subject, owner, publishingOwner, details, updated, updatedReceipts);
    }

    StoredProfile withoutEntry(UUID id) {
        return new StoredProfile(subject, owner, publishingOwner,
                new Details(details.name(), details.signature(), id.equals(details.cover()) ? null : details.cover(),
                        details.featured().stream().filter(photo -> !id.equals(photo)).toList()),
                entries.stream().filter(entry -> !id.equals(entry.photo().id())).toList(), receipts);
    }

    record Entry(Photo photo, PostPhoto source, String chatMessageId) {}
}
