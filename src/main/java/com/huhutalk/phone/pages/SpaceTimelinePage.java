package com.huhutalk.phone.pages;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.network.S2CSpacePacket.Failure;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket.Details;
import com.huhutalk.network.S2CSpacePacket.Posts;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.integration.maid.MaidModPresence;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

abstract class SpaceTimelinePage extends SpacePhonePage {
    private static final int PAGE_SIZE = 12;
    private final SpaceSubject author;
    private long cardsRevision = -1;
    private final SpacePostCards cards = new SpacePostCards(this);
    private final List<PostView> posts = new ArrayList<>();
    private final List<PostView> incoming = new ArrayList<>();
    private List<SpacePostCards.Card> rows = List.of();
    private int rowWidth;
    private float rowScale;
    private boolean modernRows;
    private long nextCursor;
    private long refreshCursor;
    private long readAt;
    private boolean loading;
    private boolean refresh = true;
    private boolean refreshing;
    private boolean many;
    private int loadedPages;
    private int incomingPages;
    private int wantedPages = 1;
    private int savedOffset;
    private UUID savedAnchor;
    private int savedAnchorDelta;
    private UUID likePending;
    private String status = "";

    SpaceTimelinePage(SpaceSubject author) { this(author, null); }

    SpaceTimelinePage(SpaceSubject author, DemoSpacePages demo) {
        super(demo);
        this.author = author;
    }

    @Override void refreshDemo() {
        likers.clear();
        if (!posts.isEmpty()) saveScroll();
        posts.clear();
        posts.addAll(demo.source.posts(author));
        rows = List.of();
        refresh = false;
        restoreScroll();
    }

    @Override void update(long now) {
        if (!loading && now >= readAt && (refresh || refreshing || many)) {
            if (!refreshing && refresh) {
                refresh = false;
                refreshing = true;
                refreshCursor = 0;
                incomingPages = 0;
                incoming.clear();
            }
            readPage(now);
        }
        cards.loadVisibleImage(now);
    }

    private void readPage(long now) {
        boolean replacing = refreshing;
        long cursor = replacing ? refreshCursor : nextCursor;
        readAt = now + REQUEST_GAP;
        loading = true;
        request(author == null ? SpaceClient.feed(cursor, PAGE_SIZE) : SpaceClient.author(author, cursor, PAGE_SIZE),
                result -> {
                    loading = false;
                    if (retryable(result)) return;
                    if (!(result instanceof Posts received)) {
                        refreshing = false;
                        many = false;
                        status = error(result);
                        return;
                    }
                    status = "";
                    var data = received.page();
                    if (replacing) {
                        incomingPages++;
                        data.entries().forEach(view -> put(incoming, view));
                        refreshCursor = data.nextCursor();
                        if (refreshCursor != 0 && incomingPages < wantedPages) return;
                        if (!posts.isEmpty() && loadedPages > 0) saveScroll();
                        posts.clear();
                        posts.addAll(incoming);
                        incoming.clear();
                        loadedPages = incomingPages;
                        refreshing = false;
                    } else {
                        data.entries().forEach(view -> put(posts, view));
                        loadedPages++;
                    }
                    nextCursor = data.nextCursor();
                    many = false;
                    rows = List.of();
                    restoreScroll();
                });
    }

    private static void put(List<PostView> into, PostView view) {
        for (int i = 0; i < into.size(); i++) {
            if (into.get(i).post().id().equals(view.post().id())) {
                into.set(i, view);
                return;
            }
        }
        into.add(view);
    }

    final void showPublished(Post post) {
        posts.removeIf(view -> view.post().id().equals(post.id()));
        posts.add(0, new PostView(post, 0, false, 0));
        rows = List.of();
        savedAnchor = null;
        savedOffset = 0;
        setScrollOffset(0);
        refresh = true;
        likers.collapse();
        dirty();
    }

    @Override void changed() {
        likers.collapse();
        refresh = true;
        wantedPages = Math.max(wantedPages, loadedPages);
    }

    @Override void clear() {
        likers.clear();
        if (!posts.isEmpty()) saveScroll();
        wantedPages = Math.max(wantedPages, loadedPages);
        posts.clear();
        incoming.clear();
        rows = List.of();
        cards.clear();
        nextCursor = 0;
        likePending = null;
        loading = refreshing = many = false;
        loadedPages = 0;
        refresh = true;
        status = "";
    }

    @Override void sessionChanged() {
        clear();
        savedAnchor = null;
        savedOffset = 0;
        wantedPages = 1;
        setScrollOffset(0);
    }

    record ScrollPosition(int offset, UUID anchor, int delta, int pages) {}

    final ScrollPosition scrollPosition() {
        return new ScrollPosition(savedOffset, savedAnchor, savedAnchorDelta, wantedPages);
    }

    final void loadScrollPosition(ScrollPosition position) {
        savedOffset = position.offset();
        savedAnchor = position.anchor();
        savedAnchorDelta = position.delta();
        wantedPages = position.pages();
    }

    private void saveScroll() {
        savedOffset = scrollOffset();
        savedAnchor = null;
        int top = timelineHeaderHeight() + pad();
        if (savedOffset < top) return;
        for (var row : rows()) {
            if (top + row.height() > savedOffset) {
                savedAnchor = row.view().post().id();
                savedAnchorDelta = savedOffset - top;
                break;
            }
            top += row.height() + pad();
        }
    }

    private void restoreScroll() {
        int offset = savedOffset;
        if (savedAnchor != null) {
            int top = timelineHeaderHeight() + pad();
            for (var row : rows()) {
                if (row.view().post().id().equals(savedAnchor)) {
                    offset = top + savedAnchorDelta;
                    break;
                }
                top += row.height() + pad();
            }
        }
        setScrollOffset(offset);
    }

    private List<SpacePostCards.Card> rows() {
        int w = width() - 2 * pad();
        float scale = topBarTextScale();
        long revision = cards.revision();
        if (cardsRevision != revision || rows.size() != posts.size() || w != rowWidth || scale != rowScale || modernRows != ChatPage.modern()) {
            rows = posts.stream().map(view -> cards.layout(view, w)).toList();
            rowWidth = w;
            cardsRevision = revision;
            rowScale = scale;
            modernRows = ChatPage.modern();
        }
        return rows;
    }

    int listHeaderHeight() { return 0; }
    void drawListHeader(GuiGraphics g, int x, int y, int w) {}
    boolean clickListHeader(double x, double y) { return false; }

    private int settingsHeight() {
        return this instanceof FeedPage && demo == null && MaidModPresence.isLoaded()
                ? controlHeight() + pad() : 0;
    }

    private int timelineHeaderHeight() { return listHeaderHeight() + settingsHeight(); }

    private int rowEnd() {
        int end = timelineHeaderHeight() + pad();
        for (var row : rows()) end += row.height() + pad();
        return end;
    }

    private boolean footer() { return nextCursor != 0 || !status.isEmpty(); }

    @Override protected int contentHeight() {
        return rowEnd() + (footer() ? controlHeight() + pad() : 0);
    }

    @Override protected int pageBackground() { return spaceContentColor(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        cards.beginFrame();
        int bottom = y + contentViewHeight();
        int pad = pad();
        g.enableScissor(x, y, x + w, bottom);
        try {
            if (!ChatPage.modern() || y + scrollY(listHeaderHeight()) > y) {
                drawListHeader(g, x, y + scrollY(0), w);
            }
            if (settingsHeight() > 0) {
                pill(g, tr("activity.title"), x + pad, y + scrollY(listHeaderHeight() + pad),
                        w - 2 * pad, controlHeight(), true);
            }
            if (posts.isEmpty() && !footer()) {
                String label = !current() || !available() ? tr("unavailable")
                        : refresh || refreshing || loading ? tr("loading") : emptyLabel();
                int header = timelineHeaderHeight();
                message(g, label, x, y + header, w, Math.max(0, bottom - y - header));
            }
            int rowY = y + scrollY(timelineHeaderHeight() + pad);
            boolean firstRow = true;
            for (var row : rows()) {
                int dividerY = rowY - Math.max(1, pad / 2);
                if (!ChatPage.modern() && !firstRow && dividerY >= y && dividerY < bottom) {
                    g.fill(x, dividerY, x + w, dividerY + 1, spaceDividerColor());
                }
                if (rowY >= bottom) break;
                firstRow = false;
                if (rowY + row.height() > y) cards.draw(g, row, x + pad, rowY, w - 2 * pad, y, bottom);
                rowY += row.height() + pad;
            }
            if (footer()) {
                String label = loading || refreshing || many ? tr("loading")
                        : status.isEmpty() ? tr("more") : tr("retry", status);
                pill(g, label, x + pad, y + scrollY(rowEnd()), w - 2 * pad, controlHeight(), !loading);
            }
        } finally {
            g.disableScissor();
        }
    }

    String emptyLabel() { return tr("empty_author"); }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0 || y >= contentViewHeight()) return false;
        int logical = logicalY(y);
        if (logical < listHeaderHeight()) return clickListHeader(x, logical);
        if (settingsHeight() > 0
                && hit(pad(), listHeaderHeight() + pad(), width() - 2 * pad(), controlHeight(), x, logical)) {
            SpaceParticipationSettingsPage.open();
            return true;
        }
        int pad = pad();
        int w = width() - 2 * pad;
        int top = timelineHeaderHeight() + pad;
        for (var row : rows()) {
            var view = row.view();
            if (cards.headerAt(pad, top, ChatPage.modern() ? w : w - 2 * pad, x, logical)) {
                if (!view.post().author().equals(author)) {
                    PhoneOverlay.pushPage(new AuthorSpacePage(view.post().author(), demo));
                }
                return true;
            }
            if (cards.clickLikers(row, 2 * pad, top, w - 2 * pad, x, logical)) return true;
            if (cards.clickImage(row, 2 * pad, top, x, logical)) return true;
            if (cards.clickVoice(row, 2 * pad, top, w - 2 * pad, x, logical)) return true;
            var selected = cards.actionAt(row, pad, top, x, logical);
            if (selected != null) {
                switch (selected) {
                    case LIKE -> {
                        if (demo == null) toggleLike(view);
                        else PhoneOverlay.pushPage(new DemoLikePage(demo, view.post().id()));
                    }
                    case COMMENTS -> PhoneOverlay.pushPage(new SpacePostPage(demo, view.post().id()));
                    case FORWARD -> cards.openForward(row);
                }
                return true;
            }
            int innerWidth = w - 2 * pad;
            if (row.moreCommentsTop() >= 0
                    && hit(2 * pad, top + row.moreCommentsTop(), innerWidth, controlHeight(), x, logical)) {
                PhoneOverlay.pushPage(new SpacePostPage(demo, view.post().id()));
                return true;
            }
            int previewLeft = 2 * pad;
            if (cards.clickCommentImage(view.post().id(), row.commentRows(), previewLeft, top, x, logical)) return true;
            var target = SpacePostCards.commentAt(row.commentRows(), 2 * pad, top, innerWidth, x, logical);
            if (target != null || (row.composerTop() >= 0
                    && hit(2 * pad, top + row.composerTop(), innerWidth, controlHeight(), x, logical))) {
                PhoneOverlay.pushPage(demo == null ? new SpacePostPage(view.post().id(), target)
                        : new SpacePostPage(demo, view.post().id()));
                return true;
            }
            top += row.height() + pad;
        }
        if (footer() && hit(pad, rowEnd(), w, controlHeight(), x, logical)) {
            if (!status.isEmpty() && !loading) {
                status = "";
                changed();
            } else if (!refreshing && nextCursor != 0) {
                many = true;
            }
            return true;
        }
        return false;
    }

    private void toggleLike(PostView view) {
        if (likePending != null) return;
        UUID id = view.post().id();
        likePending = id;
        request(SpaceClient.like(id, !view.likedByViewer()), result -> {
            likePending = null;
            if (result instanceof Details details && details.view().post().id().equals(id)) {
                if (posts.stream().anyMatch(post -> post.post().id().equals(id))) {
                    saveScroll();
                    put(posts, details.view());
                    rows = List.of();
                    restoreScroll();
                }
            } else {
                if (result instanceof Failure failure
                        && (failure.code() == ErrorCode.NOT_FOUND || failure.code() == ErrorCode.NO_PERMISSION)) {
                    cancelRequests();
                    invalidate();
                }
                status = error(result);
            }
        });
    }
}
