package com.huhutalk.phone.pages;

import com.huhutalk.client.ConversationTimelineClient;
import com.huhutalk.common.chat.ConversationArchive.*;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import com.huhutalk.network.ConversationTimelinePayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import java.util.UUID;
import java.util.function.Consumer;

final class ConversationTimeline {
    private UUID pending;
    private long deadline;
    private net.minecraft.client.multiplayer.ClientLevel level;
    private Consumer<Result> complete;
    boolean older;
    boolean newer;

    static boolean available() {
        return ConversationTimelineClient.supportsWindows();
    }

    void request(Scope scope, Direction direction, long sequence, String target, Consumer<Result> callback) {
        if (pending != null || !available()) return;
        var id = UUID.randomUUID();
        if (ConversationTimelineClient.read(new Read(id, scope, direction, sequence, target), this::receive)) {
            level = net.minecraft.client.Minecraft.getInstance().level;
            pending = id;
            deadline = System.nanoTime() + 8_000_000_000L;
            complete = callback;
        }
    }

    boolean pending() { return pending != null; }

    void tick() {
        if (pending != null && System.nanoTime() - deadline >= 0) receive(new Result(pending, Status.ERROR, null));
    }

    void receive(Result result) {
        if (!result.id().equals(pending) || !available()) return;
        if (level != net.minecraft.client.Minecraft.getInstance().level) {
            clear();
            return;
        }
        var callback = complete;
        clear();
        callback.accept(result);
        PhoneOverlay.requestRedraw();
    }

    void update(Window<?> window, Direction direction) {
        if (direction != Direction.NEWER) older = window.older();
        if (direction != Direction.OLDER) newer = window.newer();
    }

    void clear() {
        level = null;
        pending = null;
        complete = null;
    }

    static String maidIdentity(String original, String voice, String transfer) {
        if (original != null) return original;
        if (voice != null) return voice;
        return transfer == null || transfer.isBlank() ? null : "transfer:" + transfer;
    }
}
