package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.common.space.SpaceModels.ContactPrivacy;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.C2SPlayerTextHistoryPacket;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.S2CPlayerTextPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.MessageListPage;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhonePrivateSpaceForwardScenario {
    static final String CHECK = "d04-private-space-forward";
    private static final String BODY = "D04 private phone reference from the logged-in author";
    private static final int MAX_ATTEMPTS = 4;
    private static final long RETRY_DELAY = 500_000_000L;
    private enum Step { READ, PUBLISH, FORWARD, MESSAGE, SERVER_HISTORY, DETAIL, REOPEN, HISTORY, HISTORY_DETAIL,
        REVOKE, WAIT_FOR_REVOCATION, DENIED, REENTER, REVOKED_CARD, RESTORE, DONE }
    private final UUID host, author;
    private final String name;
    private final DiamondCoopLocalPlayer peer;
    private final Queue<S2CSpacePacket> space;
    private final Queue<S2CPlayerTextPacket> texts;
    private Step step = Step.READ;
    private UUID exchange, forwardRequest, historyRequest;
    private ContactPrivacy previous;
    private Post post;
    private PlayerTextMessage delivered;
    private MessageListPage inbox;
    private ChatPage chat;
    private CompletableFuture<S2CSpacePacket.Result> denied;
    private long retryAt;
    private SpaceClient.Subscription revocationObserver;
    private S2CSpacePacket.Result revokeAck;
    private final List<Map<String, Object>> revocationEvents = new ArrayList<>();
    private final List<Map<String, Object>> detailAttempts = new ArrayList<>();
    private final List<Map<String, Object>> cardAttempts = new ArrayList<>();
    private boolean invalidated;
    private String captured;

    GroupPhonePrivateSpaceForwardScenario(UUID host, UUID author, String name, DiamondCoopLocalPlayer peer,
                                           Queue<S2CSpacePacket> space, Queue<S2CPlayerTextPacket> texts) {
        this.host = host; this.author = author; this.name = name; this.peer = peer;
        this.space = space; this.texts = texts;
    }

    String stage() { return step.name(); }

    void closeObserver() {
        if (revocationObserver != null) revocationObserver.close();
    }

    Map<String, Object> revocationEvidence() {
        return Map.of("events", revocationEvents, "detailAttempts", detailAttempts, "cardAttempts", cardAttempts);
    }

    private void recordRevocationEvent(String event) {
        revocationEvents.add(Map.of("event", event, "observedAtMillis", System.currentTimeMillis(),
                "sequence", revocationEvents.size() + 1));
    }

    private void observeRevokeAck() {
        if (revokeAck != null) return;
        revokeAck = response();
        if (revokeAck != null) recordRevocationEvent("AUTHOR_ACK");
    }

    boolean tick(Minecraft mc) throws IOException, ReflectiveOperationException {
        peer.requireConnected();
        switch (step) {
            case READ -> { send(mc, new C2SSpacePacket.ReadContactPrivacy(host)); step = Step.PUBLISH; }
            case PUBLISH -> {
                var result = response(); if (result == null) return false;
                require(result instanceof S2CSpacePacket.ContactPreferences p && !p.rules().denyAccess(),
                        "Private author already denies host: " + result);
                previous = S2CSpacePacket.ContactPreferences.class.cast(result).rules();
                send(mc, new C2SSpacePacket.Publish(UUID.randomUUID(), PlayerVisibility.PUBLIC, BODY));
                step = Step.FORWARD;
            }
            case FORWARD -> {
                var result = response(); if (result == null) return false;
                require(result instanceof S2CSpacePacket.Published, "Private publish failed: " + result);
                post = S2CSpacePacket.Published.class.cast(result).post();
                require(post.author().equals(SpaceSubject.player(author)) && BODY.equals(post.text()), "Wrong private original");
                write("d04-private-original.json", Map.of("post", post, "author", author));
                inbox = new MessageListPage(); PhoneOverlay.pushPage(inbox);
                chat = new ChatPage(author, name); PhoneOverlay.pushPage(chat);
                send(mc, new C2SSpacePacket.Forward(post.id(), SpaceSubject.player(host)));
                forwardRequest = exchange; step = Step.MESSAGE;
            }
            case MESSAGE -> {
                var result = response(); if (result == null) return false;
                require(result instanceof S2CSpacePacket.Forwarded, "Private forward failed: " + result);
                var receipt = texts.stream().filter(p -> p.kind() == S2CPlayerTextPacket.Kind.FORWARDED
                        && p.requestId().equals(forwardRequest)).findFirst().orElse(null);
                if (receipt == null) return false;
                require(receipt.status() == S2CPlayerTextPacket.Status.OK && receipt.peer().equals(host), "Wrong forward receipt");
                delivered = receipt.messages().getFirst();
                require(delivered.sender().equals(author) && post.id().equals(delivered.postId()), "Wrong private envelope");
                if (!PlayerConversationClient.messages(author).contains(delivered)) return false;
                write("d04-private-forward.json", Map.of("request", forwardRequest, "receipt", receipt, "message", delivered));
                historyRequest = UUID.randomUUID();
                peer.sendPayload(new C2SPlayerTextHistoryPacket(historyRequest, host, delivered.sequence() - 1, 1));
                step = Step.SERVER_HISTORY;
            }
            case SERVER_HISTORY -> {
                var receipt = texts.stream().filter(p -> p.kind() == S2CPlayerTextPacket.Kind.HISTORY
                        && historyRequest.equals(p.requestId())).findFirst().orElse(null);
                if (receipt == null) return false;
                require(receipt.status() == S2CPlayerTextPacket.Status.OK && host.equals(receipt.peer()), "Wrong private history receipt");
                require(receipt.messages().size() == 1 && delivered.equals(receipt.messages().getFirst())
                        && author.equals(receipt.messages().getFirst().sender())
                        && post.id().equals(receipt.messages().getFirst().postId())
                        && post.author().equals(SpaceSubject.player(author)), "Wrong private server history message");
                write("d04-private-server-history.json", Map.of("request", historyRequest, "receipt", receipt,
                        "originalAuthor", post.author(), "forwarder", author, "postId", post.id(), "messageId", delivered.messageId()));
                if (!clickCard("d04-private-message", true)) return false;
                step = Step.DETAIL;
            }
            case DETAIL, HISTORY_DETAIL -> {
                var page = PhonePage.class.cast(PhoneOverlay.getCurrentPage());
                require(page.getClass().getSimpleName().equals("SpacePostPage")
                        && post.id().equals(field(page, "postId", UUID.class)), "Private card opened wrong detail");
                var view = field(page, "post", PostView.class); if (view == null) return false;
                require(post.equals(view.post()), "Private detail differs from original");
                capture(page, step == Step.DETAIL ? "d04-private-detail" : "d04-private-history-detail", Map.of("post", view.post()));
                step = step == Step.DETAIL ? Step.REOPEN : Step.REVOKE;
            }
            case REOPEN -> { back(); back(); require(PhoneOverlay.getCurrentPage() == inbox, "Private inbox lost"); chat = null; step = Step.HISTORY; }
            case HISTORY -> { if (chat == null && !reopen()) return false; if (!clickCard("d04-private-history", true)) return false; step = Step.HISTORY_DETAIL; }
            case REVOKE -> {
                revocationObserver = SpaceClient.observe(update -> {
                    if (update != SpaceClient.Update.INVALIDATED || invalidated || step != Step.WAIT_FOR_REVOCATION) return;
                    observeRevokeAck();
                    recordRevocationEvent("READER_INVALIDATED");
                    invalidated = true;
                });
                send(mc, new C2SSpacePacket.SetContactPrivacy(host, new ContactPrivacy(previous.hideFromFeed(), true)));
                step = Step.WAIT_FOR_REVOCATION;
            }
            case WAIT_FOR_REVOCATION -> {
                observeRevokeAck();
                if (revokeAck == null) return false;
                require(revokeAck instanceof S2CSpacePacket.ContactPreferences p
                        && p.rules().equals(new ContactPrivacy(previous.hideFromFeed(), true)), "Private revoke failed: " + revokeAck);
                if (!invalidated) return false;
                write("d04-private-revoke.json", Map.of("request", exchange, "author", author, "host", host,
                        "result", revokeAck, "events", revocationEvents));
                step = Step.DENIED;
            }
            case DENIED -> {
                if (denied == null) {
                    if (System.nanoTime() < retryAt) return false;
                    denied = SpaceClient.detail(post.id());
                    return false;
                }
                if (!denied.isDone()) return false;
                boolean cancelled = denied.isCancelled();
                var result = cancelled ? null : denied.join();
                recordAttempt(detailAttempts, cancelled ? "CANCELLED" : result);
                if (cancelled || isFailure(result, "RATE_LIMITED")) {
                    require(detailAttempts.size() < MAX_ATTEMPTS, "Private detail retries exhausted: " + detailAttempts);
                    denied = null;
                    retryAt = System.nanoTime() + RETRY_DELAY;
                    return false;
                }
                require(isFailure(result, "NOT_FOUND"), "Private detail not denied: " + result);
                write("d04-private-denied.json", Map.of("postId", post.id(), "result", result,
                        "attempts", detailAttempts.size(), "completedAttempts", detailAttempts));
                back(); back(); require(PhoneOverlay.getCurrentPage() == inbox, "Private revoke did not leave chat");
                chat = null; step = Step.REENTER;
            }
            case REENTER -> {
                if (System.nanoTime() < retryAt || !reopen()) return false;
                step = Step.REVOKED_CARD;
            }
            case REVOKED_CARD -> {
                if (!clickCard("d04-private-revoked", false)) return false;
                require(PhoneOverlay.getCurrentPage() == chat, "Revoked card opened original detail");
                write("d04-private-revoked-click.json", Map.of("postId", post.id(), "messageId", delivered.messageId(),
                        "result", "remained_in_chat", "cardFailure", "NOT_FOUND", "completedAttempts", cardAttempts));
                send(mc, new C2SSpacePacket.SetContactPrivacy(host, previous)); step = Step.RESTORE;
            }
            case RESTORE -> {
                var result = response(); if (result == null) return false;
                require(result instanceof S2CSpacePacket.ContactPreferences p && p.rules().equals(previous), "Private privacy restore failed");
                write("d04-private-restored.json", Map.of("privacy", previous, "request", exchange, "result", result)); step = Step.DONE;
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private boolean reopen() throws ReflectiveOperationException {
        var rows = field(inbox, "conversationIds", List.class);
        var list = field(inbox, "list", PhoneList.class);
        for (int i = 0; i < rows.size(); i++) {
            var conversation = field(rows.get(i), "player", PlayerConversationClient.Conversation.class);
            if (conversation == null || !author.equals(conversation.peer())) continue;
            int y = list.itemY(i) + (int) method(MessageListPage.class, "itemH").invoke(null) / 2;
            int view = layout(inbox, "contentViewHeight");
            if (y < 0 || y >= view) { scroll(inbox, 0, view, y < 0 ? 1 : -1); return false; }
            clickContent(inbox, width() / 2, y); chat = ChatPage.class.cast(PhoneOverlay.getCurrentPage());
            require(chat.matchesPlayer(author), "Reopened wrong private chat"); return true;
        }
        return false;
    }

    private static boolean isFailure(S2CSpacePacket.Result result, String code) {
        return result instanceof S2CSpacePacket.Failure failure && failure.code().name().equals(code);
    }

    private static void recordAttempt(List<Map<String, Object>> attempts, Object result) {
        attempts.add(Map.of("attempt", attempts.size() + 1, "completedAtMillis", System.currentTimeMillis(),
                "result", result));
    }

    private boolean clickCard(String shot, boolean allowed) throws ReflectiveOperationException {
        var messages = field(chat, "messages", List.class);
        if (messages.isEmpty()) return false;
        var message = messages.getLast();
        if (!post.id().equals(method(message.getClass(), "postId").invoke(message))) return false;
        require(!(boolean) method(message.getClass(), "isPlayer").invoke(message), "Wrong private sender");
        var cards = field(chat, "forwardBubbles", Object.class);
        var entry = field(cards, "entries", Map.class).get(post.id());
        if (entry == null) return false;
        var loaded = field(entry, "post", Post.class);
        if (allowed && loaded == null) return false;
        if (allowed) require(post.equals(loaded), "Private card resolved another post");
        else {
            if (field(entry, "request", CompletableFuture.class) != null) return false;
            var failure = field(entry, "failure", S2CSpacePacket.Result.class);
            if (isFailure(failure, "RATE_LIMITED")) {
                recordAttempt(cardAttempts, failure);
                require(cardAttempts.size() < MAX_ATTEMPTS, "Revoked card retries exhausted: " + cardAttempts);
                back();
                require(PhoneOverlay.getCurrentPage() == inbox, "Private card retry did not leave chat");
                chat = null;
                retryAt = System.nanoTime() + RETRY_DELAY;
                step = Step.REENTER;
                return false;
            }
            require(loaded == null && isFailure(failure, "NOT_FOUND"), "Revoked card did not read denial: " + failure);
            if (!shot.equals(captured)) recordAttempt(cardAttempts, failure);
        }
        int bottom = (int) method(ChatPage.class, "historyBottom", int.class).invoke(chat, 0) - 4 + field(chat, "scrollOffset", Integer.class);
        var box = method(cards.getClass(), "bounds", int.class, int.class, int.class, boolean.class).invoke(null, 0, bottom, width(), false);
        int x = layout(box, "left") + layout(box, "width") / 2;
        int y = layout(box, "top") + layout(box, "height") / 2;
        if (!shot.equals(captured)) { capture(chat, shot, Map.of("message", delivered, "postId", post.id(), "allowed", allowed)); captured = shot; return false; }
        if (allowed) click(x, y); else {
            PhoneOverlay.handlePhoneLocalMouse(x, PhoneOverlay.getStatusBarHeight() + y, 0, 1);
            PhoneOverlay.handlePhoneLocalMouse(x, PhoneOverlay.getStatusBarHeight() + y, 0, 0);
        }
        return true;
    }

    private void send(Minecraft mc, C2SSpacePacket.Operation operation) {
        exchange = UUID.randomUUID();
        var packet = new C2SSpacePacket(exchange, mc.level.dimension().location(), operation);
        if (operation instanceof C2SSpacePacket.PrivacyOperation) peer.sendPayload(new C2SSpacePacket.PrivacyPacket(packet));
        else peer.sendPayload(packet);
    }
    private S2CSpacePacket.Result response() {
        return space.stream().filter(p -> exchange.equals(p.exchange())).findFirst().map(S2CSpacePacket::result).orElse(null);
    }
}
