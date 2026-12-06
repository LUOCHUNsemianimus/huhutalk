package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.space.SpaceModels.ContactPrivacy;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupSpaceForwardPayloads;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneSpaceForwardScenario {
    static final String CHECK = "d04-group-space-forward";
    private static final String BODY = "D04 group phone reference from the logged-in author";
    private enum Step { START, PUBLISH, SHARE, PICK, ACK, PEER_HISTORY, PEER_DETAIL, MESSAGE, DETAIL,
        REOPEN, HISTORY, HISTORY_DETAIL, CHANGE_PRIVACY, REVOKE, DENIED, DONE }

    private final Group group;
    private final UUID host;
    private final Actor author;
    private final DiamondCoopLocalPlayer peer;
    private final Queue<Response> history;
    private final Queue<S2CSpacePacket> space;
    private Step step = Step.START;
    private UUID exchange;
    private UUID submission;
    private Post post;
    private String capturedBubble;
    private Message delivered;
    private GroupChatPage chat;
    private CompletableFuture<S2CSpacePacket.Result> denied;
    private long deniedAt;
    private final List<String> deniedStatuses = new ArrayList<>();
    private static final long DETAIL_INTERVAL_NANOS = 250_000_000L;
    private static final int DETAIL_MAX_ATTEMPTS = 4;
    private ContactPrivacy previousPrivacy;

    GroupPhoneSpaceForwardScenario(Group group, UUID host, Actor author, DiamondCoopLocalPlayer peer,
                                   Queue<Response> history, Queue<S2CSpacePacket> space) {
        this.group = group;
        this.host = host;
        this.author = author;
        this.peer = peer;
        this.history = history;
        this.space = space;
    }

    String stage() { return step.name(); }

    boolean tick(Minecraft mc) throws IOException, ReflectiveOperationException {
        peer.requireConnected();
        switch (step) {
            case START -> {
                require(peer.hasPlayChannel(GroupSpaceForwardPayloads.Request.TYPE.id())
                                && peer.hasPlayChannel(GroupSpaceForwardPayloads.Result.TYPE.id()),
                        "D04 author peer lacks negotiated forwarding channels");
                send(mc, new C2SSpacePacket.ReadContactPrivacy(host));
                step = Step.PUBLISH;
            }
            case PUBLISH -> {
                var result = response();
                if (result == null) return false;
                require(result instanceof S2CSpacePacket.ContactPreferences preferences && !preferences.rules().denyAccess(),
                        "D04 host was denied before the fixture started: " + result);
                previousPrivacy = S2CSpacePacket.ContactPreferences.class.cast(result).rules();
                send(mc, new C2SSpacePacket.Publish(UUID.randomUUID(), PlayerVisibility.PUBLIC, BODY));
                step = Step.SHARE;
            }
            case SHARE -> {
                var result = response();
                if (result == null) return false;
                require(result instanceof S2CSpacePacket.Published, "D04 publish failed: " + result);
                post = S2CSpacePacket.Published.class.cast(result).post();
                require(post.author().equals(SpaceSubject.player(author.id())) && BODY.equals(post.text()),
                        "D04 published author/body mismatch: " + post);
                write("d04-original.json", Map.of("post", post, "protocolAuthor", author, "uiPlayer", host));
                var type = Class.forName("com.huhutalk.phone.pages.SpaceForwardPage");
                var constructor = type.getDeclaredConstructor(UUID.class);
                constructor.setAccessible(true);
                var share = PhonePage.class.cast(constructor.newInstance(post.id()));
                PhoneOverlay.pushPage(share);
                step = Step.PICK;
            }
            case PICK -> {
                if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage picker)) {
                    var share = PhonePage.class.cast(PhoneOverlay.getCurrentPage());
                    require(share.getClass().getSimpleName().equals("SpaceForwardPage"), "D04 share page was lost");
                    if (layout(share, "groupRows") == 0) return false;
                    clickContent(share, width() / 2, layout(share, "rowHeight") / 2);
                    return false;
                }
                if (field(picker, "pending", Request.class) != null) return false;
                var groups = new ArrayList<>(field(picker, "groups", Map.class).keySet());
                int row = groups.indexOf(group.id());
                require(row >= 0, "D04 target group not in production share picker: " + groups);
                int height = layout(picker, "rowHeight");
                int y = layout(picker, "rowsTop") + row * height - layout(picker, "scrollOffset") + height / 2;
                int view = layout(picker, "contentViewHeight");
                if (y >= view) {
                    picker.mouseScrolled(width() / 2.0, layout(picker, "contentTop") + view / 2.0, -1);
                    return false;
                }
                clickRow(picker, "rowsTop", row);
                submission = UUID.class.cast(field(picker, "forwardRequests", Map.class).get(group.id()));
                require(submission != null, "D04 click did not start the group submission");
                step = Step.ACK;
            }
            case ACK -> {
                var picker = GroupChatPage.class.cast(PhoneOverlay.getCurrentPage());
                if (field(picker, "forwardAttempt", Object.class) != null) return false;
                String status = field(picker, "status", String.class);
                require(status.equals(Component.translatable("gui.huhutalk.space.forward_group_sent").getString()),
                        "D04 production submission failed: " + status);
                capture(picker, "d04-submission", Map.of("request", submission, "postId", post.id(),
                        "group", group.id(), "acknowledgment", status));
                exchange = UUID.randomUUID();
                peer.send(new Request(exchange, Action.HISTORY, group.id(), 0, "", List.of()));
                step = Step.PEER_HISTORY;
            }
            case PEER_HISTORY -> {
                var result = history.stream().filter(r -> exchange.equals(r.request())).findFirst().orElse(null);
                if (result == null) return false;
                require(result.status() == Status.OK, "D04 protocol history failed: " + result.status());
                delivered = result.messages().stream().filter(m -> post.id().equals(m.attachment())).findFirst().orElseThrow();
                require(delivered.type() == MessageType.SPACE_POST && delivered.sender().equals(Actor.player(host)),
                        "D04 protocol history has wrong type or forwarder: " + delivered);
                write("d04-protocol-history.json", Map.of("group", group.id(), "reader", author, "request", exchange,
                        "message", delivered, "mixedChannels", "unverified: local peer negotiates the registered channels"));
                send(mc, new C2SSpacePacket.Detail(post.id()));
                step = Step.PEER_DETAIL;
            }
            case PEER_DETAIL -> {
                var result = response();
                if (result == null) return false;
                require(result instanceof S2CSpacePacket.Details details && details.view().post().equals(post),
                        "D04 protocol author could not read original detail: " + result);
                write("d04-protocol-detail.json", Map.of("reader", author, "request", exchange, "post", post));
                openChat();
                step = Step.MESSAGE;
            }
            case MESSAGE, HISTORY -> {
                if (!clickBubble(post.id(), step == Step.MESSAGE ? "d04-message" : "d04-history")) return false;
                step = step == Step.MESSAGE ? Step.DETAIL : Step.HISTORY_DETAIL;
            }
            case DETAIL, HISTORY_DETAIL -> {
                var detail = PhonePage.class.cast(PhoneOverlay.getCurrentPage());
                require(detail.getClass().getSimpleName().equals("SpacePostPage")
                                && post.id().equals(field(detail, "postId", UUID.class)),
                        "D04 bubble did not open its production detail");
                var view = field(detail, "post", PostView.class);
                if (view == null) return false;
                require(view.post().equals(post), "D04 UI detail did not return the original post");
                capture(detail, step == Step.DETAIL ? "d04-detail" : "d04-history-detail",
                        Map.of("reader", host, "post", view.post()));
                step = step == Step.DETAIL ? Step.REOPEN : Step.CHANGE_PRIVACY;
            }
            case REOPEN -> {
                openChat();
                step = Step.HISTORY;
            }
            case CHANGE_PRIVACY -> {
                send(mc, new C2SSpacePacket.SetContactPrivacy(host,
                        new ContactPrivacy(previousPrivacy.hideFromFeed(), true)));
                step = Step.REVOKE;
            }
            case REVOKE -> {
                var result = response();
                if (result == null) return false;
                require(result instanceof S2CSpacePacket.ContactPreferences preferences && preferences.rules().denyAccess(),
                        "D04 privacy change failed: " + result);
                deniedAt = System.nanoTime() + DETAIL_INTERVAL_NANOS;
                openChat();
                step = Step.DENIED;
            }
            case DENIED -> {
                if (denied == null) {
                    if (System.nanoTime() - deniedAt < 0) return false;
                    denied = SpaceClient.detail(post.id());
                    return false;
                }
                if (!denied.isDone()) return false;
                var result = denied.join();
                if (deniedStatuses.size() < DETAIL_MAX_ATTEMPTS) {
                    deniedStatuses.add(result.toString());
                    write("d04-revoked-detail-attempts.json", Map.of("statuses", deniedStatuses,
                            "rateLimitedCount", deniedStatuses.stream().filter(s -> s.contains("RATE_LIMITED")).count()));
                    if (result instanceof S2CSpacePacket.Failure failure && failure.code().name().equals("RATE_LIMITED")
                            && deniedStatuses.size() < DETAIL_MAX_ATTEMPTS) {
                        denied = null;
                        deniedAt = System.nanoTime() + DETAIL_INTERVAL_NANOS;
                        return false;
                    }
                }
                require(result instanceof S2CSpacePacket.Failure failure && failure.code().name().equals("NOT_FOUND"),
                        "D04 revoked reader received unexpected detail: " + result);
                if (!clickBubble(GroupChat.UNAVAILABLE_SPACE_POST_ID, "d04-revoked")) return false;
                require(PhoneOverlay.getCurrentPage() == chat, "D04 revoked bubble still has an active detail action");
                write("d04-revoked-detail.json", Map.of("reader", host, "postId", post.id(),
                        "privacyRequest", exchange, "detail", result, "clickOpenedDetail", false));
                step = Step.DONE;
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private void openChat() throws ReflectiveOperationException {
        chat = GroupChatPage.class.cast(method(GroupChatPage.class, "chat", Group.class).invoke(null, group));
        PhoneOverlay.pushPage(chat);
    }

    private boolean clickBubble(UUID attachment, String shot) throws ReflectiveOperationException {
        if (field(chat, "pending", Request.class) != null) return false;
        int top = (Integer) method(GroupChatPage.class, "firstBubbleY", int.class)
                .invoke(chat, layout(chat, "contentViewHeight"));
        for (var row : List.class.cast(method(GroupChatPage.class, "bubbles").invoke(chat))) {
            var message = field(row, "message", Message.class);
            if (message.sequence() == delivered.sequence()) {
                require(message.type() == MessageType.SPACE_POST && message.sender().equals(delivered.sender())
                                && attachment.equals(message.attachment()),
                        "D04 UI row type, sender or reference mismatch: " + message);
                var cards = field(chat, "forwardBubbles", Object.class);
                boolean allowed = attachment.equals(post.id());
                if (allowed) {
                    var entry = field(cards, "entries", Map.class).get(post.id());
                    if (entry == null || field(entry, "post", Post.class) == null) return false;
                    require(post.equals(field(entry, "post", Post.class)), "D04 bubble loaded a different post");
                }
                var type = cards.getClass();
                int height = (Integer) method(type, "height").invoke(null);
                int body = top + layout(chat, "authorHeight");
                var bounds = method(type, "bounds", int.class, int.class, int.class, boolean.class)
                        .invoke(null, 0, body + height, width(), true);
                int x = layout(bounds, "left") + layout(bounds, "width") / 2;
                int y = body + height / 2;
                require(y >= layout(chat, "historyTop") && y < layout(chat, "contentViewHeight"),
                        "D04 bubble is outside the visible phone viewport");
                if (!shot.equals(capturedBubble)) {
                    capture(chat, shot, Map.of("group", group.id(), "message", message,
                            "x", x, "y", y, "postResolved", allowed));
                    capturedBubble = shot;
                    return false;
                }
                clickContent(chat, x, y);
                return true;
            }
            top += (Integer) method(GroupChatPage.class, "bubbleRowHeight", row.getClass()).invoke(chat, row);
        }
        return false;
    }

    private void send(Minecraft mc, C2SSpacePacket.Operation operation) {
        exchange = UUID.randomUUID();
        var packet = new C2SSpacePacket(exchange, mc.level.dimension().location(), operation);
        if (operation instanceof C2SSpacePacket.PrivacyOperation) {
            peer.sendPayload(new C2SSpacePacket.PrivacyPacket(packet));
        } else {
            peer.sendPayload(packet);
        }
    }

    private S2CSpacePacket.Result response() {
        return space.stream().filter(packet -> exchange.equals(packet.exchange())).findFirst()
                .map(S2CSpacePacket::result).orElse(null);
    }
}
