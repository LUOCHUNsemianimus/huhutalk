package com.huhutalk.debug;

import com.google.gson.JsonObject;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.debug.MaidSpaceCommentFixtureServer.Receipt;
import com.huhutalk.debug.MaidSpaceCommentFixtureServer.SelectionReceipt;
import com.huhutalk.debug.MaidSpaceCommentFixtureServer.Selector;
import com.huhutalk.debug.MaidSpaceCommentFixtureServer.Targets;
import com.huhutalk.debug.MaidSpaceCommentFixtureServer.Turn;
import com.huhutalk.debug.MaidSpacePrivacyAcceptanceDriver.Run;
import com.huhutalk.debug.MaidSpacePrivacyFixtureServer.Scene;
import com.huhutalk.network.S2CMaidListPacket.MaidDisplayInfo;
import com.huhutalk.phone.PhoneInputScreen;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.util.MessageSplitter;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.huhutalk.debug.MaidSpaceCommentFixtureServer.COMMENT_TEXT;
import static com.huhutalk.debug.MaidSpacePrivacyAcceptanceDriver.*;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.MAID_NAME;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.read;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.require;

final class MaidSpaceCommentAcceptance {
    private enum Step { TARGET, OPEN_POST, COPY, CONTACTS, MAID, SEND, REPLY, WAIT_READER,
        BOB_READY, FIRST_READ, WAIT_FINAL, REOPEN, FINAL_READ, SELECT_SEND, SELECT_REPLY, DONE }

    private final Run run;
    private final Scene scene;
    private final List<String> screenshots = new ArrayList<>();
    private Step step = Step.TARGET;
    private Turn turn = Turn.FIRST;
    private Targets targets;
    private String invitation;
    private Comment firstComment;
    private int messagesBeforeSend;
    private int exactSendIndex;
    private Object exactSentMessage;
    private int selectorIndex;

    MaidSpaceCommentAcceptance(Run run, Scene scene) {
        this.run = run;
        this.scene = scene;
    }

    List<String> screenshots() { return List.copyOf(screenshots); }

    boolean tick(Minecraft mc) throws Exception {
        run.observations.put("commentStep", step.name() + "/" + turn.name() + "/" + selectorIndex);
        if (!settled()) return false;
        switch (step) {
            case TARGET -> {
                var file = run.sceneDir.resolve("comment-targets.json");
                if (!ready(file)) return false;
                targets = read(file, Targets.class);
                require(targets.publicPost().author().equals(scene.author())
                                && targets.publicPost().text().equals(MaidSpacePrivacyFixtureServer.NEW_TEXT),
                        "Unexpected public target from the fixed scene");
                PhoneOverlay.switchTab(PhoneOverlay.Tab.FEED);
                step = Step.OPEN_POST;
            }
            case OPEN_POST, REOPEN -> {
                if (!isPage("FeedPage") || run.timelinePost(targets.publicPost()) == null) return false;
                run.openDiscussion(targets.publicPost());
                step = step == Step.REOPEN ? Step.FINAL_READ : run.alice ? Step.COPY : Step.BOB_READY;
            }
            case COPY -> {
                PostView detail = run.detail(targets.publicPost());
                if (detail == null || field(page(), "card") == null) return false;
                require(detail.commentCount() == 0 && Boolean.TRUE.equals(invoke(page(), "showMaidCommentRequest")),
                        "Expected an empty public post detail with a maid invitation");
                contentClick(midX(), number(page(), "maidCommentTop") + 2, "copy current post invitation");
                invitation = mc.keyboardHandler.getClipboard();
                require(invitation.equals(prompt(targets.publicPost().id()))
                                && PhoneText.tr("gui.huhutalk.space.maid_comment_copied").equals(field(page(), "status")),
                        "Copy action did not put the current post invitation on the clipboard");
                run.observations.put("commentInvitation", Map.of("postId", targets.publicPost().id(), "clipboard",
                        invitation, "stableId", scene.stableId(), "sender", scene.owner()));
                capture("maid-comment-copy.png", Step.CONTACTS);
            }
            case CONTACTS -> {
                PhoneOverlay.switchTab(PhoneOverlay.Tab.CONTACT);
                step = Step.MAID;
            }
            case MAID -> {
                if (!isPage("ContactListPage")) return false;
                var rows = list(page(), "rows");
                for (int i = 0; i < rows.size(); i++) {
                    Object row = rows.get(i);
                    if (invoke(row, "maid") instanceof MaidDisplayInfo maid && scene.stableId().equals(maid.stableId())) {
                        var contacts = PhoneList.class.cast(field(page(), "list"));
                        click(PhoneText.px(10), PhoneOverlay.getStatusBarHeight() + number(page(), "contentTop")
                                + contacts.itemY(i) + 2, "open the fixture maid contact");
                        require(isPage("ContactInfoPage"), "Maid contact did not open its profile");
                        step = Step.SEND;
                        break;
                    }
                }
            }
            case SEND -> {
                if (isPage("ContactInfoPage")) {
                    contentClick(PhoneOverlay.getPhoneWidth() * 5 / 6.0, number(page(), "actionsY") + 2,
                            "open the maid's phone text chat");
                    return false;
                }
                require(page() instanceof ChatPage && scene.stableId().equals(field(page(), "stableId")),
                        "Expected the fixture maid's normal phone chat");
                if (turn == Turn.FIRST && !run.peerSignal("bob", "comment-detail-open")) return false;
                if (turn != Turn.PRIVATE) {
                    require(invitation.equals(mc.keyboardHandler.getClipboard()), "Copied invitation changed before send");
                }
                String text = turn == Turn.PRIVATE ? prompt(targets.privatePostId()) : invitation;
                messagesBeforeSend = list(page(), "messages").size();
                send(mc, ChatPage.class.cast(page()), text);
                run.observations.put("commentSent" + turn.name(), Map.of("text", text, "sender", scene.owner(),
                        "stableId", scene.stableId(), "source", turn == Turn.PRIVATE ? "synthetic target ID" : "clipboard"));
                step = Step.REPLY;
            }
            case REPLY -> {
                Receipt receipt = receipt(turn);
                if (!hasReply(turn.phoneReply) || receipt == null) return false;
                run.observations.put("commentPhone" + turn.name(), Map.of("sender", scene.owner(),
                        "receipt", receipt, "displayedReply", turn.phoneReply));
                switch (turn) {
                    case FIRST -> capture("maid-comment-published.png", Step.WAIT_READER);
                    case REPEAT -> {
                        turn = Turn.PRIVATE;
                        capture("maid-comment-duplicate.png", Step.SEND);
                    }
                    case PRIVATE -> capture("maid-comment-private-denied.png", Step.SELECT_SEND);
                }
            }
            case WAIT_READER -> {
                if (!run.peerSignal("bob", "comment-first-read")) return false;
                turn = Turn.REPEAT;
                step = Step.SEND;
            }
            case BOB_READY -> {
                PostView detail = run.detail(targets.publicPost());
                if (detail == null) return false;
                require(detail.commentCount() == 0, "Bob's public detail already has a comment");
                run.observations.put("commentBefore", Map.of("reader", mc.player.getUUID(), "detail", detail));
                run.signal("comment-detail-open");
                step = Step.FIRST_READ;
            }
            case FIRST_READ, FINAL_READ -> {
                Receipt receipt = receipt(step == Step.FIRST_READ ? Turn.FIRST : Turn.REPEAT);
                if (receipt == null || step == Step.FINAL_READ && receipt(Turn.PRIVATE) == null) return false;
                PostView detail = run.detail(targets.publicPost());
                if (detail == null || detail.commentCount() == 0 || field(page(), "card") == null
                        || list(page(), "commentRows").isEmpty()) return false;
                var comments = list(page(), "comments");
                require(detail.commentCount() == 1 && comments.size() == 1 && field(page(), "nextCursor").equals(0L),
                        "Bob's normal discussion did not show exactly one comment: " + detail);
                Comment comment = Comment.class.cast(comments.getFirst());
                var name = displayName(comment.author());
                run.observations.put("commentRead" + step.name(), Map.of("receipt", receipt,
                        "reader", mc.player.getUUID(), "visibleAuthorName", name, "comment", comment, "detail", detail));
                require(comment.id().equals(receipt.commentId()) && comment.author().equals(scene.author())
                                && comment.text().equals(COMMENT_TEXT) && MAID_NAME.equals(name),
                        "Bob's normal discussion did not identify the comment's maid: " + name + " / " + comment);
                var row = list(page(), "commentRows").getFirst();
                require(comment.equals(invoke(row, "comment")), "Comment renderer does not have the persisted row");
                reveal(number(page(), "discussionTop") + number(page(), "controlHeight") + 2, "show maid comment");
                if (step == Step.FIRST_READ) {
                    firstComment = comment;
                    capture("maid-comment-first-read.png", Step.WAIT_FINAL);
                } else {
                    require(comment.equals(firstComment), "Reopened detail changed the original comment");
                    capture("maid-comment-readback.png", Step.DONE);
                }
            }
            case WAIT_FINAL -> {
                run.signal("comment-first-read");
                if (receipt(Turn.PRIVATE) == null) return false;
                PhoneOverlay.switchTab(PhoneOverlay.Tab.FEED);
                step = Step.REOPEN;
            }
            case SELECT_SEND -> {
                var file = run.sceneDir.resolve("d02-targets.json");
                if (!run.peerSignal("bob", "comment-final-read") || !ready(file)) return false;
                Selector selector = Selector.values()[selectorIndex];
                String text = selector == Selector.IMAGE_ONLY
                        ? "Please comment on space post " + read(file, JsonObject.class).get("imageOnlyId").getAsString()
                        : selector.prompt;
                require(page() instanceof ChatPage && scene.stableId().equals(field(page(), "stableId")),
                        "Expected the fixture maid's normal phone chat for D02");
                messagesBeforeSend = list(page(), "messages").size();
                send(mc, ChatPage.class.cast(page()), text);
                if (selector == Selector.EXACT) {
                    var messages = list(page(), "messages");
                    exactSendIndex = messages.size() - 1;
                    require(exactSendIndex >= messagesBeforeSend, "EXACT send did not append a chat bubble");
                    exactSentMessage = messages.get(exactSendIndex);
                    require(Boolean.TRUE.equals(invoke(exactSentMessage, "isPlayer"))
                                    && text.equals(invoke(exactSentMessage, "text")),
                            "EXACT send did not append the expected player bubble");
                }
                run.observations.put(selector.id() + "-sent", Map.of("text", text, "sender", scene.owner(),
                        "stableId", scene.stableId()));
                step = Step.SELECT_REPLY;
            }
            case SELECT_REPLY -> {
                Selector selector = Selector.values()[selectorIndex];
                var file = run.sceneDir.resolve(selector.id() + ".json");
                List<String> segments = selector == Selector.EXACT ? MessageSplitter.split(selector.reply()) : List.of();
                Map<String, Object> displayed = Map.of();
                if (segments.size() > 1) {
                    displayed = exactReply(selector.reply(), segments);
                    if (displayed.isEmpty()) return false;
                } else if (!hasReply(selector.reply())) {
                    return false;
                }
                if (!ready(file)) return false;
                SelectionReceipt receipt = read(file, SelectionReceipt.class);
                require(receipt.selector() == selector && !receipt.imageDataReceived()
                                && receipt.generationInputs().size() == (selector.publishes() ? 1 : 0)
                                && (receipt.persistedComment() == null) == (selector == Selector.IMAGE_ONLY),
                        "Unexpected D02 receipt for " + selector);
                run.observations.put(selector.id() + "-phone", Map.of("receipt", receipt,
                        "displayedReply", selector.reply(), "serverEvidence", "scene/d02-server.json"));
                if (!displayed.isEmpty()) run.observations.put(selector.id() + "-display", displayed);
                selectorIndex++;
                if (selector == Selector.EXACT) {
                    run.capture("d02-attachment-scope.png");
                }
                step = selectorIndex == Selector.values().length ? Step.DONE : Step.SELECT_SEND;
            }
            case DONE -> {
                if (run.alice) return run.peerSignal("bob", "comment-final-read");
                run.signal("comment-final-read");
                return true;
            }
        }
        return false;
    }

    private boolean hasReply(String expected) throws ReflectiveOperationException {
        boolean replied = false;
        var messages = list(page(), "messages");
        for (Object message : messages.subList(messagesBeforeSend, messages.size())) {
            String text = String.class.cast(invoke(message, "text"));
            require(!Boolean.TRUE.equals(invoke(message, "isError")), "Maid chat returned an error: " + text);
            replied |= !Boolean.TRUE.equals(invoke(message, "isPlayer")) && expected.equals(text);
        }
        return replied;
    }

    private Map<String, Object> exactReply(String expected, List<String> segments)
            throws ReflectiveOperationException {
        var chat = page();
        if (!(chat instanceof ChatPage) || !scene.stableId().equals(field(chat, "stableId"))) return Map.of();
        var messages = list(chat, "messages");
        if (exactSendIndex >= messages.size() || messages.get(exactSendIndex) != exactSentMessage) return Map.of();
        for (Object message : messages.subList(messagesBeforeSend, messages.size())) {
            require(!Boolean.TRUE.equals(invoke(message, "isError")),
                    "Maid chat returned an error: " + invoke(message, "text"));
        }
        if (Boolean.TRUE.equals(field(chat, "splitting"))) return Map.of();

        Map<?, ?> originals = Map.class.cast(field(chat, "originals"));
        if (!(originals.get(exactSentMessage) instanceof Quote sentOriginal)) return Map.of();
        for (int start = exactSendIndex + 1; start < messages.size(); start++) {
            Object first = messages.get(start);
            if (!(originals.get(first) instanceof Quote original) || !MAID_NAME.equals(original.author())
                    || original.sequence() <= sentOriginal.sequence()) continue;
            long gameTime = Long.class.cast(invoke(first, "gameTime"));
            boolean full = expected.equals(invoke(first, "text"));
            List<String> wanted = full ? List.of(expected) : segments;
            var visible = new ArrayList<String>();
            int next = start;
            boolean matches = true;
            for (int index = 0; index < messages.size(); index++) {
                Object bubble = messages.get(index);
                if (!(originals.get(bubble) instanceof Quote source) || !original.id().equals(source.id())) continue;
                String text = String.class.cast(invoke(bubble, "text"));
                if (text.isEmpty() && invoke(bubble, "emote") != null && index == next
                        && visible.size() == wanted.size() && !Boolean.TRUE.equals(invoke(bubble, "isPlayer"))
                        && original.equals(source) && Long.valueOf(gameTime).equals(invoke(bubble, "gameTime"))) {
                    next++;
                    continue;
                }
                if (index != next || visible.size() >= wanted.size()
                        || Boolean.TRUE.equals(invoke(bubble, "isPlayer"))
                        || Boolean.TRUE.equals(invoke(bubble, "pending"))
                        || !original.equals(source) || !Long.valueOf(gameTime).equals(invoke(bubble, "gameTime"))
                        || !wanted.get(visible.size()).equals(text)) {
                    matches = false;
                    break;
                }
                visible.add(text);
                next++;
            }
            if (matches && visible.size() == wanted.size()) {
                return Map.of("originalId", original.id(), "sequence", original.sequence(), "author", original.author(),
                        "gameTime", gameTime, "mode", full ? "full" : "split", "visibleTexts", visible,
                        "firstReplyIndex", start, "send", Map.of("index", exactSendIndex,
                                "originalId", sentOriginal.id(), "sequence", sentOriginal.sequence(),
                                "text", invoke(exactSentMessage, "text"), "gameTime", invoke(exactSentMessage, "gameTime")));
            }
        }
        return Map.of();
    }

    private Receipt receipt(Turn expected) throws IOException {
        var file = run.sceneDir.resolve(expected.callId() + ".json");
        if (!ready(file)) return null;
        Receipt result = read(file, Receipt.class);
        boolean privateTurn = expected == Turn.PRIVATE;
        require(result.turn() == expected && result.stableId().equals(scene.stableId())
                        && result.reader().equals(scene.visitor()) && result.generationRequests() == 1
                        && result.postId().equals(privateTurn ? targets.privatePostId() : targets.publicPost().id())
                        && result.count() == (privateTurn ? 0 : 1) && (result.commentId() == null) == privateTurn
                        && expected.toolResult.equals(result.toolResult()),
                "Incorrect server comment receipt: " + result);
        return result;
    }

    private void capture(String file, Step next) {
        screenshots.add(file);
        run.capture(file);
        step = next;
    }

    private static String prompt(java.util.UUID postId) {
        return PhoneText.tr("gui.huhutalk.space.maid_comment_prompt", postId);
    }

    private static String displayName(SpaceSubject author) throws ReflectiveOperationException {
        var method = Class.forName("com.huhutalk.phone.pages.SpaceDisplay").getDeclaredMethod("name", SpaceSubject.class);
        method.setAccessible(true);
        return String.class.cast(method.invoke(null, author));
    }

    private static void send(Minecraft mc, ChatPage chat, String text) throws ReflectiveOperationException {
        click(inputPosition(chat, "inputLeft") + 2, PhoneOverlay.getStatusBarHeight()
                + inputPosition(chat, "inputTop") + 2, "focus maid chat input");
        require(mc.screen instanceof PhoneInputScreen && chat.getCurrentInputText().isEmpty(),
                "Maid text input screen is missing or has a pre-existing draft");
        for (char character : text.toCharArray()) {
            require(mc.screen.charTyped(character, 0), "Maid text input rejected a character");
        }
        require(text.equals(chat.getCurrentInputText()), "Maid input draft differs from invitation");
        require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null
                        && chat.getCurrentInputText().isEmpty(), "Normal phone text send did not clear the draft");
    }

    private static int inputPosition(ChatPage chat, String name) throws ReflectiveOperationException {
        var method = ChatPage.class.getDeclaredMethod(name, int.class);
        method.setAccessible(true);
        return Integer.class.cast(method.invoke(chat, 0));
    }
}
