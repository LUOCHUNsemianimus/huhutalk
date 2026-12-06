package com.huhutalk.debug;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.network.GroupChatPayloads.*;
import com.huhutalk.network.GroupItemPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.GroupItemPage;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import net.minecraft.client.Minecraft;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneFileUnavailableScenario implements AutoCloseable {
    static final String CHECK = "group-player-file-unavailable";
    private static final String CAPTION = "File access after leaving";
    private static final int SLOT = 8;
    private static final Preview PREVIEW = new Preview("minecraft:amethyst_shard", 1);
    private enum Stage { SETUP, HISTORY, OPEN, LEAVE, DENIED, COMPLETE }

    private final MinecraftServer server;
    private final Actor viewer;
    private final Actor sender;
    private final Actor recipient;
    private final DiamondCoopLocalPlayer peer;
    private final Queue<TransferResult> peerResults;
    private final Function<Request, Response> serverRequest;
    private final Queue<TransferResult> phoneResults = new ConcurrentLinkedQueue<>();
    private final UUID sendId = UUID.randomUUID();
    private Stage stage = Stage.SETUP;
    private CompletableFuture<Group> setup;
    private CompletableFuture<Response> leaving;
    private Group group;
    private GroupChatPage chat;
    private GroupItemPage detail;
    private Message file;
    private TransferResult sent;
    private TransferResult before;
    private TransferRequest refresh;
    private ChannelPipeline pipeline;

    GroupPhoneFileUnavailableScenario(MinecraftServer server, Actor viewer, Actor sender, Actor recipient,
                                      DiamondCoopLocalPlayer peer, Queue<TransferResult> peerResults,
                                      Function<Request, Response> serverRequest) {
        this.server = server;
        this.viewer = viewer;
        this.sender = sender;
        this.recipient = recipient;
        this.peer = peer;
        this.peerResults = peerResults;
        this.serverRequest = serverRequest;
    }

    boolean tick() throws IOException, ReflectiveOperationException {
        switch (stage) {
            case SETUP -> {
                if (setup == null) {
                    setup = server.submit(this::createGroup);
                    return false;
                }
                if (!setup.isDone()) return false;
                group = setup.join();
                pipeline = Minecraft.getInstance().getConnection().getConnection().channel().pipeline();
                pipeline.addBefore(HandlerNames.PACKET_HANDLER, CHECK, new ChannelInboundHandlerAdapter() {
                    @Override public void channelRead(ChannelHandlerContext context, Object message) {
                        if (message instanceof ClientboundCustomPayloadPacket packet
                                && packet.payload() instanceof TransferResult result) phoneResults.add(result);
                        context.fireChannelRead(message);
                    }
                });
                peer.sendPayload(new TransferRequest(sendId, group.id(), Operation.SEND, null, CAPTION,
                        List.of(SLOT), List.of(recipient), null));
                stage = Stage.HISTORY;
            }
            case HISTORY -> {
                if (sent == null) sent = receipt(peerResults, sendId);
                if (sent == null) return false;
                require(sent.result() == Result.OK && group.id().equals(sent.group()), "Group file SEND failed: " + sent);
                if (chat == null) {
                    chat = GroupChatPage.class.cast(method(GroupChatPage.class, "chat", Group.class)
                            .invoke(null, group));
                    PhoneOverlay.pushPage(chat);
                    return false;
                }
                var bubble = openBubble();
                if (bubble == null) return false;
                capture(chat, "group-player-file-before-leave", Map.of("group", group.id(), "message", file,
                        "status", bubble.status()));
                stage = Stage.OPEN;
            }
            case OPEN -> {
                if (PhoneOverlay.getCurrentPage() == chat) {
                    var bubble = openBubble();
                    if (bubble != null && fileRequestReady()) clickContent(chat, bubble.x(), bubble.y());
                    return false;
                }
                detail = GroupItemPage.class.cast(PhoneOverlay.getCurrentPage());
                before = field(detail, "details", TransferResult.class);
                if (before == null) return false;
                require(file.attachment().equals(field(detail, "attachment", UUID.class))
                        && before.result() == Result.OK && before.state() == State.OPEN
                        && before.previews().equals(List.of(PREVIEW))
                        && before.claimants().isEmpty(),
                        "Unexpected initial details for " + file);
                leaving = server.submit(() -> serverRequest.apply(new Request(UUID.randomUUID(), Action.LEAVE,
                        group.id(), 0, "", List.of())));
                stage = Stage.LEAVE;
            }
            case LEAVE -> {
                if (!leaving.isDone() || !fileRequestReady()) return false;
                require(leaving.join().status() == Status.OK && PhoneOverlay.getCurrentPage() == detail,
                        "Group leave failed or closed the open file detail");
                clickContent(detail, width() / 2, layout(detail, "pad") + layout(detail, "rowHeight") / 2);
                refresh = field(detail, "pending", TransferRequest.class);
                require(refresh != null && refresh.operation() == Operation.INSPECT
                        && group.id().equals(refresh.group()) && file.attachment().equals(refresh.attachment()),
                        "Detail refresh did not inspect the original attachment");
                stage = Stage.DENIED;
            }
            case DENIED -> {
                var denied = receipt(phoneResults, refresh.request());
                if (denied == null || field(detail, "pending", TransferRequest.class) != null) return false;
                String feedback = field(detail, "feedback", String.class);
                require(PhoneOverlay.getCurrentPage() == detail && group.id().equals(denied.group())
                        && denied.result() == Result.DENIED && denied.state() == null
                        && denied.previews().isEmpty() && denied.claimants().isEmpty()
                        && field(detail, "details", TransferResult.class) == null && layout(detail, "rows") == 0
                        && feedback.equals(method(GroupItemPage.class, "tr", String.class, Object[].class)
                                .invoke(null, "result_denied", new Object[0])),
                        "Unexpected file denial or visible metadata: " + denied + " / " + feedback);
                var evidence = Map.ofEntries(Map.entry("group", group.id()), Map.entry("message", file),
                        Map.entry("send", sent), Map.entry("initialInspect", before), Map.entry("leave", leaving.join()),
                        Map.entry("refresh", refresh), Map.entry("response", denied), Map.entry("feedback", feedback),
                        Map.entry("detailRows", 0), Map.entry("viewer", viewer), Map.entry("recipient", recipient));
                write("group-player-file-unavailable-receipts.json", evidence);
                capture(detail, CHECK, evidence);
                stage = Stage.COMPLETE;
            }
            case COMPLETE -> {
                back();
                if (PhoneOverlay.getCurrentPage() == chat) back();
                close();
                return true;
            }
        }
        return false;
    }

    private Group createGroup() {
        var created = serverRequest.apply(new Request(UUID.randomUUID(), Action.CREATE, null, 0,
                "File Access Fixture", List.of(sender, recipient)));
        require(created.status() == Status.OK && created.groups().size() == 1
                && created.groups().getFirst().member(sender) != null
                && created.groups().getFirst().member(recipient) != null, "File fixture group creation failed");
        var inventory = peer.joinedPlayer().getInventory();
        require(inventory.getItem(SLOT).isEmpty(), "File fixture sender slot is occupied");
        inventory.setItem(SLOT, new ItemStack(Items.AMETHYST_SHARD, PREVIEW.count()));
        return created.groups().getFirst();
    }

    private FileBubble openBubble() throws ReflectiveOperationException {
        if (!field(chat, "historyLoaded", Boolean.class)) return null;
        for (Object entry : field(chat, "messages", Map.class).values()) {
            if (entry instanceof Message message && message.type() == MessageType.ITEM
                    && sender.equals(message.sender()) && CAPTION.equals(message.text())) {
                file = message;
                var result = TransferResult.class.cast(method(GroupChatPage.class, "itemResult", Message.class)
                        .invoke(chat, file));
                if (result == null || result.result() != Result.OK || result.state() != State.OPEN) return null;
                require(result.previews().equals(List.of(PREVIEW)), "Unexpected preview for " + file);
                return visibleFileBubble(chat, file, PREVIEW, Items.AMETHYST_SHARD, false);
            }
        }
        return null;
    }

    private static TransferResult receipt(Queue<TransferResult> results, UUID request) {
        return results.stream().filter(result -> request.equals(result.request())).findFirst().orElse(null);
    }

    @Override public void close() {
        if (pipeline != null) {
            pipeline.remove(CHECK);
            pipeline = null;
        }
    }
}
