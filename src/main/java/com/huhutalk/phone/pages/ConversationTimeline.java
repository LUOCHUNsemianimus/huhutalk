package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.common.chat.ConversationArchive.Scope;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import com.huhutalk.network.ConversationTimelinePayloads.Read;
import com.huhutalk.network.ConversationTimelinePayloads.Result;
import com.huhutalk.phone.PhoneOverlay;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

final class ConversationTimeline {
    private UUID pending;
    private long deadline;
    private Consumer<Result> complete;

    static boolean available() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection, Read.TYPE.id())
                && NetworkRegistry.hasChannel(connection, Result.TYPE.id());
    }

    boolean pending() {
        if (pending != null && System.nanoTime() >= deadline) {
            receive(new Result(pending, Status.ERROR, null));
        }
        return pending != null;
    }

    boolean request(Scope scope, Direction direction, long sequence, String target, Consumer<Result> complete) {
        if (pending() || !available()) return false;
        pending = UUID.randomUUID();
        deadline = System.nanoTime() + 8_000_000_000L;
        this.complete = complete;
        PacketDistributor.sendToServer(new Read(pending, scope, direction, sequence, target));
        PhoneOverlay.requestRedraw();
        return true;
    }

    void receive(Result result) {
        if (!result.id().equals(pending)) return;
        var callback = complete;
        clear();
        callback.accept(result);
        PhoneOverlay.requestRedraw();
    }

    void clear() {
        pending = null;
        complete = null;
    }
}
