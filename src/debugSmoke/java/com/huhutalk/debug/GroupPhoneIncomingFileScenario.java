package com.huhutalk.debug;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.network.GroupItemPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.GroupItemPage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneIncomingFileScenario {
    private enum Stage { SEED, RECEIVE, DETAIL, CLAIM, HISTORY, COMPLETE }
    private static final int SLOT = 8;
    private static final Preview PREVIEW = new Preview("minecraft:amethyst_shard", 4);
    private static final String CAPTION = "InviteMaple delivery";

    private record Inventory(ItemStack senderSlot, int recipientCount) {}

    private final MinecraftServer server;
    private final UUID owner;
    private final Group group;
    private final Actor sender;
    private final DiamondCoopLocalPlayer peer;
    private final Queue<TransferResult> peerResults;
    private final DiamondCoopLocalPlayer excluded;
    private final Queue<TransferResult> excludedResults;
    private final UUID sendId = UUID.randomUUID();
    private final UUID deniedId = UUID.randomUUID();
    private final UUID senderInspectId = UUID.randomUUID();
    private Stage stage = Stage.SEED;
    private GroupChatPage chat;
    private Message file;
    private CompletableFuture<Inventory> inventory;
    private Inventory before;
    private TransferResult inspected;
    private TransferResult claimed;
    private UUID claimId;

    GroupPhoneIncomingFileScenario(MinecraftServer server, UUID owner, Group group, Actor sender,
                                   DiamondCoopLocalPlayer peer, Queue<TransferResult> peerResults,
                                   DiamondCoopLocalPlayer excluded, Queue<TransferResult> excludedResults) {
        this.server = server;
        this.owner = owner;
        this.group = group;
        this.sender = sender;
        this.peer = peer;
        this.peerResults = peerResults;
        this.excluded = excluded;
        this.excludedResults = excludedResults;
    }

    boolean tick() throws IOException, ReflectiveOperationException {
        switch (stage) {
            case SEED -> {
                if (inventory == null) {
                    inventory = server.submit(() -> {
                        var slots = peer.joinedPlayer().getInventory();
                        require(slots.getItem(SLOT).isEmpty(), "Peer fixture slot is occupied");
                        slots.setItem(SLOT, new ItemStack(Items.AMETHYST_SHARD, PREVIEW.count()));
                        return snapshot();
                    });
                    return false;
                }
                if (!inventory.isDone()) return false;
                before = inventory.join();
                openChat();
                peer.sendPayload(new TransferRequest(sendId, group.id(), Operation.SEND, null, CAPTION,
                        List.of(SLOT), List.of(Actor.player(owner)), null));
                stage = Stage.RECEIVE;
            }
            case RECEIVE -> {
                var sent = receipt(peerResults, sendId);
                if (sent == null) return false;
                require(sent.result() == Result.OK, "Peer group SEND failed: " + sent);
                if (file == null) {
                    for (Object entry : field(chat, "messages", Map.class).values()) {
                        if (entry instanceof Message item && item.type() == MessageType.ITEM
                                && sender.equals(item.sender()) && CAPTION.equals(item.text())) {
                            file = item;
                            excluded.sendPayload(inspect(deniedId));
                            inventory = server.submit(this::snapshot);
                            break;
                        }
                    }
                }
                if (file == null || !inventory.isDone()) return false;
                var debited = inventory.join();
                require(debited.senderSlot().isEmpty() && debited.recipientCount() == before.recipientCount(),
                        "SEND inventory delta was incorrect");
                var bubble = bubble(State.OPEN);
                if (bubble == null || !fileRequestReady()) return false;
                capture(chat, "group-player-file-open", evidence(bubble));
                stage = Stage.DETAIL;
            }
            case DETAIL -> {
                if (PhoneOverlay.getCurrentPage() == chat) {
                    var bubble = bubble(State.OPEN);
                    if (bubble != null && fileRequestReady()) clickContent(chat, bubble.x(), bubble.y());
                    return false;
                }
                var details = GroupItemPage.class.cast(PhoneOverlay.getCurrentPage());
                inspected = field(details, "details", TransferResult.class);
                if (inspected == null || !fileRequestReady()) return false;
                check(inspected, State.OPEN);
                require(file.attachment().equals(field(details, "attachment", UUID.class))
                                && inspected.claimants().stream().map(member -> member.actor()).toList()
                                .equals(List.of(Actor.player(owner))), "Wrong attachment or pickup actor");
                if (!clickItemRow(details, inspected.previews().size())) return false;
                var request = field(details, "pending", TransferRequest.class);
                require(request != null && request.operation() == Operation.CLAIM
                                && file.attachment().equals(request.attachment()), "Pickup did not issue CLAIM");
                claimId = request.request();
                stage = Stage.CLAIM;
            }
            case CLAIM -> {
                var details = GroupItemPage.class.cast(PhoneOverlay.getCurrentPage());
                if (field(details, "pending", TransferRequest.class) != null) return false;
                claimed = field(details, "details", TransferResult.class);
                require(claimed != null && claimId.equals(claimed.request()), "Missing phone CLAIM receipt");
                check(claimed, State.CLAIMED);
                require(claimed.claimants().isEmpty(), "Claimed file still offers pickup");
                peer.sendPayload(inspect(senderInspectId));
                inventory = server.submit(this::snapshot);
                back();
                require(PhoneOverlay.getCurrentPage() == chat, "Pickup details did not return to chat");
                back();
                openChat();
                write("group-player-file-claim-before-history.json", Map.of(
                        "file", file, "group", group.id(), "claim", claimed));
                stage = Stage.HISTORY;
            }
            case HISTORY -> {
                var bubble = bubble(State.CLAIMED);
                var denied = receipt(excludedResults, deniedId);
                var senderView = receipt(peerResults, senderInspectId);
                if (bubble == null || denied == null || senderView == null || !inventory.isDone()) return false;
                check(senderView, State.CLAIMED);
                require(denied.result() == Result.DENIED && group.id().equals(denied.group())
                                && denied.previews().isEmpty() && denied.claimants().isEmpty() && denied.state() == null,
                        "Excluded player's attachment INSPECT leaked metadata: " + denied);
                var after = inventory.join();
                require(after.senderSlot().isEmpty() && after.recipientCount() == before.recipientCount() + PREVIEW.count(),
                        "CLAIM inventory delta was incorrect");
                capture(chat, "group-player-file-claimed", evidence(bubble));
                write("group-player-file-receipts.json", Map.of("file", file, "group", group.id(),
                        "send", receipt(peerResults, sendId), "recipientInspect", inspected, "claim", claimed,
                        "senderInspect", senderView, "excludedInspect", denied, "senderSlotEmpty", true,
                        "recipientBefore", before.recipientCount(), "recipientAfter", after.recipientCount()));
                stage = Stage.COMPLETE;
            }
            case COMPLETE -> { return true; }
        }
        return false;
    }

    private void openChat() throws ReflectiveOperationException {
        chat = GroupChatPage.class.cast(method(GroupChatPage.class, "chat", Group.class).invoke(null, group));
        PhoneOverlay.pushPage(chat);
    }

    private Inventory snapshot() {
        var recipient = server.getPlayerList().getPlayer(owner).getInventory();
        return new Inventory(peer.joinedPlayer().getInventory().getItem(SLOT).copy(),
                recipient.countItem(Items.AMETHYST_SHARD));
    }

    private TransferRequest inspect(UUID request) {
        return new TransferRequest(request, group.id(), Operation.INSPECT, file.attachment(), "",
                List.of(), List.of(), null);
    }

    private static TransferResult receipt(Queue<TransferResult> results, UUID request) {
        return results.stream().filter(result -> request.equals(result.request())).findFirst().orElse(null);
    }

    private void check(TransferResult result, State expected) {
        require(group.id().equals(result.group()) && result.result() == Result.OK && result.state() == expected
                        && result.previews().equals(List.of(PREVIEW)), "Unexpected file receipt: " + result);
    }

    private FileBubble bubble(State expected) throws ReflectiveOperationException {
        if (!field(chat, "historyLoaded", Boolean.class)
                || !file.equals(field(chat, "messages", Map.class).get(file.sequence()))) return null;
        var result = TransferResult.class.cast(method(GroupChatPage.class, "itemResult", Message.class).invoke(chat, file));
        if (result == null || result.state() != expected) return null;
        check(result, expected);
        return visibleFileBubble(chat, file, PREVIEW, Items.AMETHYST_SHARD, false);
    }

    private Map<String, ?> evidence(FileBubble bubble) {
        return Map.of("group", group.id(), "file", file, "preview", PREVIEW, "status", bubble.status());
    }
}
