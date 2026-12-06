package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.network.C2SPlayerItemTransferPacket;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import com.huhutalk.network.S2CPlayerItemTransferPacket.Operation;
import com.huhutalk.network.S2CPlayerItemTransferPacket.Result;
import com.huhutalk.phone.ItemTransfer;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.MessageListPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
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

final class GroupPhonePrivateAttachmentsScenario {
    private enum Stage { SEED, DELIVERY, CLAIM, HISTORY, COMPLETE }
    private record Inventory(boolean senderSlotEmpty, int recipientCount) {}
    private record Bubble(int x, int y, String status) {}

    private static final int SLOT = 8;
    private static final int COUNT = 4;
    private final MinecraftServer server;
    private final UUID owner;
    private final UUID sender;
    private final String name;
    private final DiamondCoopLocalPlayer connection;
    private final Queue<S2CPlayerItemTransferPacket> receipts;
    private final UUID sendId = UUID.randomUUID();
    private final UUID historyId = UUID.randomUUID();
    private CompletableFuture<Inventory> inventory;
    private Inventory before;
    private Inventory debit;
    private ChatPage chat;
    private MessageListPage inbox;
    private S2CPlayerItemTransferPacket sent;
    private S2CPlayerItemTransferPacket update;
    private PlayerItemMessage file;
    private UUID claimId;
    private Stage stage = Stage.SEED;

    GroupPhonePrivateAttachmentsScenario(MinecraftServer server, UUID owner, UUID sender, String name,
                                         DiamondCoopLocalPlayer connection, Queue<S2CPlayerItemTransferPacket> receipts) {
        this.server = server;
        this.owner = owner;
        this.sender = sender;
        this.name = name;
        this.connection = connection;
        this.receipts = receipts;
    }

    String stage() {
        return stage.name();
    }

    boolean tick() throws IOException, ReflectiveOperationException {
        connection.requireConnected();
        switch (stage) {
            case SEED -> {
                if (inventory == null) {
                    require(connection.hasPlayChannel(C2SPlayerItemTransferPacket.TYPE.id())
                                    && connection.hasPlayChannel(S2CPlayerItemTransferPacket.TYPE.id()),
                            "Registered sender lacks private file channels");
                    inventory = server.submit(() -> {
                        Inventory initial = snapshot();
                        require(initial.senderSlotEmpty(), "Private file fixture slot is occupied");
                        connection.joinedPlayer().getInventory().setItem(SLOT, new ItemStack(Items.AMETHYST_SHARD, COUNT));
                        return initial;
                    });
                    return false;
                }
                if (!inventory.isDone()) return false;
                before = inventory.join();
                inbox = new MessageListPage();
                PhoneOverlay.pushPage(inbox);
                chat = new ChatPage(sender, name);
                PhoneOverlay.pushPage(chat);
                connection.sendPayload(new C2SPlayerItemTransferPacket(sendId, owner,
                        C2SPlayerItemTransferPacket.Operation.SEND, List.of(SLOT), null, 0));
                stage = Stage.DELIVERY;
            }
            case DELIVERY -> {
                if (sent == null) {
                    sent = receipt(Operation.SEND, sendId);
                    if (sent == null) return false;
                    require(sent.result() == Result.OK && owner.equals(sent.peer()), "Private SEND failed: " + sent);
                    file = sent.messages().getFirst();
                    require(file.pending() && sendId.equals(file.requestId()) && sender.equals(file.sender())
                            && owner.equals(file.recipient()), "Unexpected private file envelope: " + file);
                    inventory = server.submit(this::snapshot);
                }
                if (!inventory.isDone()) return false;
                debit = inventory.join();
                require(debit.senderSlotEmpty() && debit.recipientCount() == before.recipientCount(),
                        "Unexpected private SEND inventory delta");
                var bubble = bubble(false);
                if (bubble == null) return false;
                capture(chat, "u04-private-file-open", Map.of("send", sent, "status", bubble.status()));
                stage = Stage.CLAIM;
            }
            case CLAIM -> {
                if (claimId == null) {
                    var bubble = bubble(false);
                    if (bubble == null) return false;
                    click(bubble.x(), bubble.y());
                    var states = field(PlayerConversationClient.class, null, "states", Map.class);
                    var pending = field(states.get(sender), "itemClaims", Map.class).get(file.messageId());
                    require(pending != null, "Private bubble click did not issue CLAIM");
                    claimId = field(pending, "request", UUID.class);
                }
                if (update == null) {
                    update = receipt(Operation.UPDATE, null);
                    if (update == null) return false;
                    var claimed = update.messages().getFirst();
                    require(file.messageId().equals(claimed.claimRequestId()) && sendId.equals(claimed.requestId())
                                    && update.result() == Result.OK && owner.equals(update.peer()) && sameFile(claimed),
                            "Unexpected private CLAIM update: " + update);
                    inventory = server.submit(this::snapshot);
                }
                if (bubble(true) == null) return false;
                var states = field(PlayerConversationClient.class, null, "states", Map.class);
                var recipientState = states.get(sender);
                if (field(recipientState, "itemClaims", Map.class).containsKey(file.messageId())) return false;
                require("".equals(field(recipientState, "error", String.class)), "Private CLAIM recipient reported an error");
                back();
                require(PhoneOverlay.getCurrentPage() == inbox, "Private chat did not return to the inbox");
                chat = null;
                connection.sendPayload(new C2SPlayerItemTransferPacket(historyId, owner,
                        C2SPlayerItemTransferPacket.Operation.HISTORY, List.of(), null, file.sequence() - 1));
                stage = Stage.HISTORY;
            }
            case HISTORY -> {
                if (chat == null && !reopenChat()) return false;
                var history = receipt(Operation.HISTORY, historyId);
                var bubble = bubble(true);
                if (history == null || bubble == null || !inventory.isDone()) return false;
                require(history.result() == Result.OK && owner.equals(history.peer())
                                && history.messages().contains(update.messages().getFirst()),
                        "Private HISTORY lost the claimed file: " + history);
                var after = inventory.join();
                require(after.senderSlotEmpty() && after.recipientCount() == before.recipientCount() + COUNT,
                        "Unexpected private CLAIM inventory delta");
                var evidence = Map.of("send", sent, "claimRequestId", claimId, "claimUpdate", update, "history", history,
                        "before", before, "afterSend", debit, "afterClaim", after, "status", bubble.status());
                capture(chat, "u04-private-file-reopened", evidence);
                write("u04-private-file-receipts.json", evidence);
                stage = Stage.COMPLETE;
            }
            case COMPLETE -> { return true; }
        }
        return false;
    }

    private boolean reopenChat() throws ReflectiveOperationException {
        var rows = field(inbox, "conversationIds", List.class);
        var list = field(inbox, "list", PhoneList.class);
        for (int i = 0; i < rows.size(); i++) {
            var conversation = field(rows.get(i), "player", PlayerConversationClient.Conversation.class);
            if (conversation == null || !sender.equals(conversation.peer())) continue;
            int y = list.itemY(i) + (int) method(MessageListPage.class, "itemH").invoke(null) / 2;
            int view = layout(inbox, "contentViewHeight");
            if (y < 0 || y >= view) {
                scroll(inbox, 0, view, y < 0 ? 1 : -1);
                return false;
            }
            clickContent(inbox, width() / 2, y);
            chat = ChatPage.class.cast(PhoneOverlay.getCurrentPage());
            require(chat.matchesPlayer(sender), "Inbox reopened the wrong private chat");
            return true;
        }
        return false;
    }

    private Inventory snapshot() {
        var slots = connection.joinedPlayer().getInventory();
        var recipient = server.getPlayerList().getPlayer(owner).getInventory();
        return new Inventory(slots.getItem(SLOT).isEmpty(), recipient.countItem(Items.AMETHYST_SHARD));
    }

    private S2CPlayerItemTransferPacket receipt(Operation operation, UUID id) {
        return receipts.stream().filter(packet -> packet.operation() == operation
                && java.util.Objects.equals(packet.requestId(), id)
                && (operation != Operation.UPDATE || packet.messages().stream().anyMatch(this::sameFile)))
                .findFirst().orElse(null);
    }

    private boolean sameFile(PlayerItemMessage message) {
        return file.messageId().equals(message.messageId()) && file.sequence() == message.sequence()
                && file.sender().equals(message.sender()) && file.recipient().equals(message.recipient())
                && file.stacks().equals(message.stacks());
    }

    private Bubble bubble(boolean claimed) throws ReflectiveOperationException {
        require(PhoneOverlay.getCurrentPage() == chat, "Private file is outside the production chat");
        var messages = field(chat, "messages", List.class);
        if (messages.isEmpty()) return null;
        var message = messages.getLast();
        var payload = ItemTransfer.Payload.class.cast(method(message.getClass(), "item").invoke(message));
        if (payload == null || !file.messageId().toString().equals(payload.transferId) || payload.claimed() != claimed) return null;
        require(!(boolean) method(message.getClass(), "isPlayer").invoke(message)
                        && payload.total == 1 && payload.previews.size() == 1, "Unexpected private file bubble");
        var preview = payload.previews.getFirst();
        var stack = ItemStack.class.cast(method(ChatPage.class, "previewToStack", ItemTransfer.Preview.class)
                .invoke(null, preview));
        require(stack.is(Items.AMETHYST_SHARD) && preview.count == COUNT, "Wrong private file preview");
        var metrics = method(ChatPage.class, "itemBubbleMetrics", Font.class, int.class, int.class, message.getClass())
                .invoke(chat, Minecraft.getInstance().font, 0, width(), message);
        int left = field(metrics, "left", Integer.class);
        int width = field(metrics, "width", Integer.class);
        int height = (int) method(ChatPage.class, "itemBubbleSize").invoke(chat);
        int bottom = (int) method(ChatPage.class, "historyBottom", int.class).invoke(chat, 0);
        int scroll = field(chat, "scrollOffset", Integer.class);
        String status = field(metrics, "status", String.class);
        require(status.equals(claimed ? PhoneText.tr("gui.huhutalk.chat.received")
                        : PhoneText.tr("gui.huhutalk.chat.pending_files", 1)),
                "Wrong private file bubble status: " + status);
        return new Bubble(left + width / 2, bottom - 4 + scroll - height / 2, status);
    }
}
