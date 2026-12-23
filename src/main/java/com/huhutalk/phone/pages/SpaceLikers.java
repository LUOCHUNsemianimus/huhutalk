package com.huhutalk.phone.pages;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Liker;

import static com.huhutalk.common.space.SpaceModels.LIKER_PAGE_SIZE;
import com.huhutalk.network.SpaceLikersPayloads;
import net.minecraft.client.Minecraft;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class SpaceLikers {
    private final SpacePhonePage page;
    private final Set<UUID> denied = new HashSet<>();
    private UUID open;
    private CompletableFuture<SpaceLikersPayloads.Result> pending;
    private List<Liker> entries = List.of();
    private int next;
    private boolean failed;
    long revision;

    SpaceLikers(SpacePhonePage page) { this.page = page; }

    boolean available() { return page.demo != null || SpaceClient.likersAvailable(); }
    boolean open(UUID id) { return id.equals(open); }
    boolean denied(UUID id) { return denied.contains(id); }
    List<Liker> entries() { return entries; }

    String status() {
        if (pending != null) return "loading";
        if (failed) return "liker_failed";
        return entries.isEmpty() ? "liker_empty" : null;
    }

    boolean hasNext() { return next != 0; }

    void collapse() {
        if (open == null) return;
        open = null;
        var request = pending;
        pending = null;
        if (request != null) request.cancel(false);
        entries = List.of();
        next = 0;
        failed = false;
        revision++;
    }

    void clear() {
        collapse();
        if (!denied.isEmpty()) {
            denied.clear();
            revision++;
        }
    }

    void toggle(UUID id) {
        boolean wasOpen = open(id);
        collapse();
        if (!wasOpen && available()) load(id, 0);
    }

    void more(UUID id) {
        if (open(id) && hasNext() && available()) load(id, next);
    }

    private void load(UUID id, int cursor) {
        open = id;
        entries = List.of();
        next = 0;
        failed = false;
        revision++;
        if (page.demo != null) {
            var local = page.demo.source.likers(id);
            int end = Math.min(cursor + LIKER_PAGE_SIZE, local.size());
            entries = List.copyOf(local.subList(cursor, end));
            next = end < local.size() ? end : 0;
            return;
        }
        var request = SpaceClient.likers(id, cursor);
        pending = request;
        request.whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            if (pending != request) return;
            pending = null;
            if (!page.current() || !available() || !ChatPage.modern()) {
                collapse();
            } else if (error != null) {
                failed = true;
            } else if (!result.allowed()) {
                denied.add(id);
                collapse();
            } else {
                denied.remove(id);
                entries = result.entries();
                next = result.nextCursor();
            }
            revision++;
            SpacePhonePage.dirty();
        }));
    }
}
