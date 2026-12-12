package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceModels.ReplyTarget;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.pages.SpacePostCards.CommentRow;
import com.huhutalk.network.S2CSpacePacket.Commented;
import com.huhutalk.network.S2CSpacePacket.Comments;
import com.huhutalk.network.S2CSpacePacket.Details;
import com.huhutalk.network.S2CSpacePacket.Failure;
import com.huhutalk.network.S2CSpacePacket.Result;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class SpacePostPage extends SpacePhonePage {
    private static final int PAGE_SIZE = 16;
    private final UUID postId;
    private final SpacePostCards cards = new SpacePostCards(this);
    private final PhoneTextArea input = new PhoneTextArea().maxLength(SpaceModels.MAX_TEXT_LENGTH)
            .visibleLines(2).placeholder(tr("comment_body")).onCommit(this::edited);
    private PostView post;
    private final List<Comment> comments = new ArrayList<>();
    private long nextCursor;
    private long detailAt;
    private long commentsAt;
    private boolean readDetail = true;
    private boolean readComments = true;
    private boolean loadingDetail;
    private boolean loadingComments;
    private boolean liking;
    private boolean sending;
    private SpaceClient.Draft draft;
    private String submitted = "";
    private String status = "";
    private String readError = "";
    private boolean scrollToLatest;
    private ReplyTarget replyTo;
    private boolean focusComposer;
    private SpacePostCards.Card card;
    private List<CommentRow> commentRows = List.of();
    private int layoutWidth;
    private float layoutScale;

    SpacePostPage(UUID postId, Comment target) {
        this(null, postId);
        selectReply(target);
        focusComposer = true;
    }

    SpacePostPage(DemoSpacePages demo, UUID postId) {
        super(demo);
        this.postId = postId;
    }

    @Override void refreshDemo() {
        post = demo.source.detail(postId);
        card = null;
        comments.clear();
        comments.addAll(demo.source.comments(postId));
        commentRows = List.of();
        readComments = false;
    }

    @Override protected String title() { return tr("post"); }

    @Override protected int pageBackground() { return spaceContentColor(); }

    @Override void update(long now) {
        if (!loadingDetail && readDetail && now >= detailAt) {
            detailAt = now + REQUEST_GAP;
            readDetail = false;
            loadingDetail = true;
            request(SpaceClient.detail(postId), result -> {
                loadingDetail = false;
                if (result instanceof Details details && details.view().post().id().equals(postId)) {
                    post = details.view();
                    card = null;
                    readError = "";
                } else if (retryable(result)) {
                    readDetail = true;
                } else if (inaccessible(result)) {
                    dropPost(result);
                } else {
                    readError = error(result);
                }
            });
        }
        if (post != null && !loadingComments && readComments && now >= commentsAt) {
            commentsAt = now + REQUEST_GAP;
            long cursor = nextCursor != 0 ? nextCursor : comments.isEmpty() ? 0 : comments.get(comments.size() - 1).sequence();
            readComments = false;
            loadingComments = true;
            request(SpaceClient.comments(postId, cursor, PAGE_SIZE), result -> {
                loadingComments = false;
                if (result instanceof Comments received) {
                    for (var comment : received.page().entries()) append(comment);
                    nextCursor = received.page().nextCursor();
                    if (scrollToLatest) {
                        if (nextCursor == 0) {
                            setScrollOffset(maxScroll());
                            scrollToLatest = false;
                        } else {
                            readComments = true;
                        }
                    }
                } else if (retryable(result)) {
                    readComments = true;
                } else if (inaccessible(result)) {
                    dropPost(result);
                } else {
                    status = error(result);
                }
            });
        }
        cards.loadVisibleImage(now);
        if (post != null && focusComposer && Minecraft.getInstance().screen == null) {
            focusComposer = false;
            openComposer();
        }
    }

    private static boolean inaccessible(Result result) {
        return result instanceof Failure failure
                && (failure.code() == ErrorCode.NOT_FOUND || failure.code() == ErrorCode.NO_PERMISSION);
    }

    private void dropPost(Result result) {
        cancelRequests();
        clear();
        readDetail = false;
        readError = error(result);
    }

    private void append(Comment comment) {
        if (comments.isEmpty() || comments.get(comments.size() - 1).sequence() < comment.sequence()) {
            comments.add(comment);
            commentRows = List.of();
        }
    }

    @Override void changed() {
        readDetail = true;
        if (nextCursor == 0) readComments = true;
    }

    @Override void clear() {
        closeEditor();
        cards.clear();
        post = null;
        card = null;
        comments.clear();
        commentRows = List.of();
        input.value("");
        selectReply(null);
        focusComposer = false;
        draft = null;
        submitted = status = readError = "";
        nextCursor = 0;
        liking = sending = loadingDetail = loadingComments = scrollToLatest = false;
        readDetail = readComments = true;
        setScrollOffset(0);
    }

    private void layout() {
        int w = width() - 2 * pad();
        float scale = topBarTextScale();
        if (layoutWidth != w || layoutScale != scale) {
            card = null;
            commentRows = List.of();
            layoutWidth = w;
            layoutScale = scale;
        }
        if (card == null && post != null) {
            card = cards.layout(post, w, false);
            commentRows = List.of();
        }
        if (commentRows.size() != comments.size()) {
            commentRows = cards.commentRows(comments, w - 2 * pad(), discussionTop() + controlHeight());
        }
    }

    private int fixedHeight() { return input.preferredHeight(font()) + 2 * pad() + topBarLineHeight(); }

    @Override protected int bottomInset() { return demo != null || post == null ? 0 : fixedHeight(); }

    private boolean showMaidCommentRequest() {
        return demo == null && MaidModPresence.isLoaded() && post != null && !post.post().text().isBlank()
                && post.post().playerVisibility() != PlayerVisibility.PRIVATE;
    }

    private int shareTop() { return card.height() + 2 * pad(); }

    private int maidCommentTop() { return shareTop() + (demo == null ? controlHeight() + pad() : 0); }

    private boolean showParticipationResults() {
        var player = Minecraft.getInstance().player;
        return demo == null && player != null && post != null && post.post().author().equals(
                com.huhutalk.common.space.SpaceSubject.player(player.getUUID()));
    }

    private int participationTop() {
        return maidCommentTop() + (showMaidCommentRequest() ? controlHeight() + pad() : 0);
    }

    private int discussionTop() {
        return participationTop() + (showParticipationResults() ? controlHeight() + pad() : 0);
    }

    private int listEnd() {
        if (card == null) return 0;
        if (commentRows.isEmpty()) return discussionTop() + controlHeight();
        var last = commentRows.get(commentRows.size() - 1);
        return last.top() + last.height();
    }

    @Override protected int contentHeight() {
        layout();
        return listEnd() + (nextCursor == 0 ? pad() : controlHeight() + pad());
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        cards.beginFrame();
        if (post == null) {
            if (!readError.isEmpty()) {
                pill(g, tr("retry", readError), x + pad(), y + pad(), w - 2 * pad(), controlHeight(), current());
            } else {
                message(g, tr(current() ? "loading" : "unavailable"), x, y, w, h);
            }
            return;
        }
        layout();
        int view = contentViewHeight();
        int bottom = y + view;
        int pad = pad();
        g.enableScissor(x, y, x + w, bottom);
        try {
            int top = y + scrollY(pad);
            if (top + card.height() > y) cards.draw(g, card, x + pad, top, w - pad * 2, y, bottom);
            if (demo == null) {
                boolean canShare = com.huhutalk.client.space.GroupSpaceForwardClient.available();
                pill(g, tr("forward_group"), x + pad, y + scrollY(shareTop()),
                        w - 2 * pad, controlHeight(), canShare);
            }
            if (showMaidCommentRequest()) {
                pill(g, tr("maid_comment_request"), x + pad, y + scrollY(maidCommentTop()),
                        w - 2 * pad, controlHeight(), true);
            }
            if (showParticipationResults()) {
                pill(g, tr("reminder_results"), x + pad, y + scrollY(participationTop()),
                        w - 2 * pad, controlHeight(), true);
            }
            top = y + scrollY(discussionTop());
            message(g, tr(comments.isEmpty() && !loadingComments && !readComments ? "empty_comments" : "discussion"),
                    x, top, w, controlHeight());
            for (var row : commentRows) {
                if (y + scrollY(row.top()) >= bottom) break;
                cards.drawComment(g, postId, row, x + 2 * pad, y + scrollY(0), y, bottom);
            }
            if (nextCursor != 0) {
                pill(g, tr(loadingComments ? "loading" : "more"), x + pad, y + scrollY(listEnd()),
                        w - 2 * pad, controlHeight(), !loadingComments);
            }
        } finally {
            g.disableScissor();
        }

        if (demo != null) return;
        String feedback = status.isEmpty() ? readError : status;
        int clearWidth = replyTo == null ? 0 : controlHeight();
        if (feedback.isEmpty() && replyTo != null) feedback = tr("replying_to", SpaceDisplay.name(replyTo.author()));
        if (!feedback.isEmpty()) message(g, feedback, x, bottom, w - clearWidth, topBarLineHeight() + pad);
        if (replyTo != null) message(g, "×", x + w - clearWidth, bottom, clearWidth, topBarLineHeight() + pad);
        int inputTop = layoutComposer();
        int avatar = avatarSize();
        input.render(g, x, y);
        cards.drawViewerAvatar(g, x + 2 * pad, y + inputTop + (input.height() - avatar) / 2, avatar);
        pill(g, tr("send"), x + w - sendWidth() - pad, y + inputTop, sendWidth(),
                input.preferredHeight(font()), !sending && !input.value().isBlank());
    }

    private int avatarSize() { return lineHeight() + pad(); }

    private int layoutComposer() {
        int top = contentViewHeight() + topBarLineHeight() + pad();
        input.setEnabled(!sending);
        input.bounds(3 * pad() + avatarSize(), top, width() - sendWidth() - 5 * pad() - avatarSize(), input.preferredHeight(font()));
        return top;
    }

    private void openComposer() {
        int top = layoutComposer();
        edit(input, input.x(), top, 0);
    }

    private void selectReply(Comment target) {
        ReplyTarget next = target == null ? null : new ReplyTarget(target.id(), target.author());
        if (!java.util.Objects.equals(replyTo, next)) {
            replyTo = next;
            draft = null;
        }
        input.placeholder(replyTo == null ? tr("comment_body") : tr("replying_to", SpaceDisplay.name(replyTo.author())));
    }

    private int sendWidth() {
        return Math.min(width() / 3, PhoneText.width(font(), tr("send"), PhoneText.scale(0.9f)) + 2 * pad());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0) return false;
        int pad = pad();
        int w = width() - 2 * pad;
        if (post == null) {
            if (readError.isEmpty() || !hit(pad, pad, w, controlHeight(), x, y)) return false;
            readError = "";
            changed();
            return true;
        }
        if (y >= contentViewHeight()) {
            if (demo != null) return false;
            if (sending) return true;
            if (replyTo != null && x >= width() - controlHeight()
                    && y < contentViewHeight() + topBarLineHeight() + pad) {
                selectReply(null);
                status = "";
                dirty();
                return true;
            }
            int sendWidth = sendWidth();
            int top = layoutComposer();
            int inputHeight = input.preferredHeight(font());
            if (edit(input, x, y, button)) return true;
            if (hit(width() - pad - sendWidth, top, sendWidth, inputHeight, x, y) && !input.value().isBlank()) {
                comment();
                return true;
            }
            return false;
        }
        layout();
        int logical = logicalY(y);
        if (showParticipationResults() && hit(pad, participationTop(), w, controlHeight(), x, logical)) {
            PhoneOverlay.pushPage(new SpaceParticipationOutcomePage(postId));
            return true;
        }
        if (hit(2 * pad, 2 * pad, w - 2 * pad, cards.headerHeight(), x, logical)) {
            closeEditor(true);
            PhoneOverlay.pushPage(new AuthorSpacePage(post.post().author(), demo));
            return true;
        }
        if (cards.clickImage(card, 2 * pad, pad, x, logical)) return true;
        if (cards.clickVoice(card, 2 * pad, pad, w - 2 * pad, x, logical)) return true;
        var selected = cards.actionAt(card, pad, pad, x, logical);
        if (selected != null) {
            switch (selected) {
                case LIKE -> {
                    if (demo != null) PhoneOverlay.openDemoPage(new DemoLikePage(demo, postId));
                    else if (!liking) like();
                }
                case COMMENTS -> setScrollOffset(discussionTop() - pad);
            }
            return true;
        }
        if (demo == null && hit(pad, shareTop(), w, controlHeight(), x, logical)
                && com.huhutalk.client.space.GroupSpaceForwardClient.available()) {
            closeEditor(true);
            PhoneOverlay.pushPage(new SpaceForwardPage(postId));
            return true;
        }
        if (showMaidCommentRequest() && hit(pad, maidCommentTop(), w, controlHeight(), x, logical)) {
            Minecraft.getInstance().keyboardHandler.setClipboard(tr("maid_comment_prompt", postId));
            status = tr("maid_comment_copied");
            dirty();
            return true;
        }
        if (nextCursor != 0 && hit(pad, listEnd(), w, controlHeight(), x, logical)) {
            readComments = true;
            return true;
        }
        if (cards.clickCommentImage(postId, commentRows, 2 * pad, 0, x, logical)) return true;
        var target = SpacePostCards.commentAt(commentRows, 2 * pad, 0, w - 2 * pad, x, logical);
        if (demo == null && target != null && !sending) {
            closeEditor(true);
            selectReply(target);
            openComposer();
            return true;
        }
        if (!readError.isEmpty()) {
            readDetail = true;
            return true;
        }
        return false;
    }

    private void like() {
        liking = true;
        request(SpaceClient.like(postId, !post.likedByViewer()), result -> {
            liking = false;
            if (result instanceof Details details && details.view().post().id().equals(postId)) {
                post = details.view();
                card = null;
                status = "";
            } else if (inaccessible(result)) {
                dropPost(result);
            } else {
                status = error(result);
            }
        });
    }

    private void edited(String text) {
        if (!submitted.equals(text)) draft = null;
        dirty();
    }

    private void comment() {
        if (!submitted.equals(input.value())) draft = null;
        if (draft == null) {
            draft = SpaceClient.newDraft();
            submitted = input.value();
        }
        sending = true;
        status = "";
        UUID targetId = replyTo == null ? null : replyTo.id();
        request(SpaceClient.comment(postId, draft, submitted, targetId), result -> {
            sending = false;
            if (result instanceof Commented received) {
                long last = comments.isEmpty() ? 0 : comments.get(comments.size() - 1).sequence();
                var comment = received.comment();
                if (comment.sequence() == last + 1) append(comment);
                input.value("");
                draft = null;
                selectReply(null);
                submitted = "";
                scrollToLatest = true;
                readComments = true;
                readDetail = true;
            } else if (inaccessible(result) && targetId == null) {
                dropPost(result);
            } else {
                status = error(result);
                if (inaccessible(result)) readDetail = true;
            }
        });
    }
}
