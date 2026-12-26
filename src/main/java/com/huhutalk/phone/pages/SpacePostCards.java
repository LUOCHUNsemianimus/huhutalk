package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.VoiceAudioFocus;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.Image;
import com.huhutalk.common.space.SpaceModels.Liker;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession.State;
import com.huhutalk.network.S2CSpacePacket.ImageData;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class SpacePostCards {
    enum Action {
        LIKE(".##.##.", "#######", "#######", ".#####.", "..###..", "...#..."),
        COMMENTS("#######", "#.....#", "#.....#", "#######", ".##....", ".#....."),
        FORWARD("....#..", "....##.", "..#####", ".######", "##..##.", "#...#..");

        private final String[] icon;

        Action(String... icon) { this.icon = icon; }
    }

    record ActionBounds(int left, int width) {
        boolean contains(double x) { return x >= left && x < left + width; }
        int center() { return left + width / 2; }
    }

    static ActionBounds actionBounds(Action action, int cardWidth, int padding) {
        int width = Math.min(3 * padding, Math.max(0, cardWidth - 2 * padding) / 5);
        return new ActionBounds(cardWidth - padding - width * (3 - action.ordinal()), width);
    }

    record Actions(ActionBounds like, ActionBounds comments, ActionBounds forward) {}

    private final SpacePhonePage page;
    private final PhoneVoicePlayer player;
    private VoiceMessageRef playing;
    private State voiceState = State.IDLE;
    private final LinkedHashMap<ImageKey, SpaceDisplay.Texture> textures = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<ImageKey, Image> visibleImages = new LinkedHashMap<>();
    private final Set<ImageKey> failedImages = new HashSet<>();
    record ImageKey(UUID postId, String hash) {}

    private long imageRevision;
    private long imageAt;
    private boolean likerCapability;

    long revision() {
        boolean available = ChatPage.modern() && page.likers.available();
        if (!available) page.likers.collapse();
        if (likerCapability != available) {
            likerCapability = available;
            imageRevision++;
        }
        return imageRevision + page.likers.revision;
    }
    private boolean loadingImage;

    SpacePostCards(SpacePhonePage page) {
        this.page = page;
        player = page.demo == null ? new PhoneVoicePlayer(page, SpaceClient::voice) : null;
    }

    void beginFrame() { visibleImages.clear(); }

    void loadVisibleImage(long now) {
        if (page.demo != null) return;
        State next = player.stateFor(playing);
        if (next != voiceState) {
            voiceState = next;
            SpacePhonePage.dirty();
        }
        if (loadingImage || now < imageAt) return;
        for (var entry : visibleImages.entrySet()) {
            ImageKey id = entry.getKey();
            if (textures.containsKey(id) || failedImages.contains(id)) continue;
            var image = entry.getValue();
            loadingImage = true;
            imageAt = now + SpacePhonePage.REQUEST_GAP;
            page.request(SpaceClient.image(id.postId(), image), result -> {
                loadingImage = false;
                if (SpacePhonePage.retryable(result)) return;
                if (result instanceof ImageData data) {
                    try {
                        if (textures.size() >= 24) {
                            var entries = textures.values().iterator();
                            var oldest = entries.next();
                            entries.remove();
                            oldest.release();
                        }
                        textures.put(id, SpaceDisplay.Texture.load(data.png()));
                        imageRevision++;
                        return;
                    } catch (IOException error) {
                        HuhuTalk.LOGGER.warn("Could not decode space image", error);
                    }
                }
                failedImages.add(id);
            });
            return;
        }
    }

    void clear() {
        if (player != null) player.reset();
        playing = null;
        voiceState = State.IDLE;
        visibleImages.clear();
        textures.values().forEach(SpaceDisplay.Texture::release);
        textures.clear();
        failedImages.clear();
        loadingImage = false;
    }

    static List<FormattedCharSequence> lines(SpacePhonePage page, String text, int w) {
        if (text.isEmpty()) return List.of();
        return split(page, Component.literal(text), w);
    }

    private static List<FormattedCharSequence> split(SpacePhonePage page, Component text, int w) {
        return page.uiFont().split(text, Math.max(1, (int) (w / PhoneText.scale(1.0f))));
    }

    record CommentRow(Comment comment, List<FormattedCharSequence> lines, int top, int height, Image media, int mediaTop, int mediaSize, int replyLeft, int replyWidth) {
        CommentRow(Comment comment, List<FormattedCharSequence> lines, int top, int height) {
            this(comment, lines, top, height, null, height, 0, 0, 0);
        }
    }

    record Card(PostView view, List<FormattedCharSequence> body, int height, int actionTop,
                int imageTop, SpaceImageGrid grid, VoiceMessageRef voice, Actions actions,
                LikerLayout likers, List<CommentRow> commentRows, int composerTop, int moreCommentsTop) {
        int imageHeight() { return grid.height(); }
    }

    Card layout(PostView view, int w) {
        return layout(view, w, true);
    }

    Card layout(PostView view, int w, boolean previewDiscussion) {
        int pad = page.pad();
        var post = view.post();
        String text = post.author().kind() == SpaceSubject.Kind.MAID ? PhoneText.system(post.text()) : post.text();
        var body = lines(page, text, w - 2 * pad);
        int imageTop = pad + headerHeight() + pad + body.size() * page.lineHeight();
        int imageWidth = w - 2 * pad;
        int count = post.images().size();
        int gap = Math.max(1, ChatPage.modern() ? pad / 4 : pad / 2);
        int singleHeight = Math.min(imageWidth, PhoneText.px(78));
        if (ChatPage.modern() && count == 1) {
            if (post.images().get(0).sticker()) imageWidth = singleHeight;
            else {
                // Match the outer edge of the three-column grid, including integer rounding.
                imageWidth = 3 * Math.max(1, (imageWidth - 2 * gap) / 3) + 2 * gap;
                singleHeight = Math.min(imageWidth, PhoneText.px(240));
            }
        }
        var grid = SpaceImageGrid.layout(count, imageWidth, gap, singleHeight);
        if (ChatPage.modern() && count == 1) {
            var image = post.images().get(0);
            var tile = visibleTile(imageTexture(post.id(), image), image, grid.tiles().get(0), count);
            grid = new SpaceImageGrid(List.of(tile), tile.height());
        }
        int discussionWidth = w - 2 * pad;
        var voice = view.post().voice() == null ? null : SpaceClient.voiceRef(view.post().id(), view.post().voice());
        int mediaHeight = voice == null ? grid.height() : page.controlHeight();
        int actions = imageTop + mediaHeight + (mediaHeight == 0 ? 0 : pad);
        var bounds = new Actions(bounds(Action.LIKE, w), bounds(Action.COMMENTS, w), bounds(Action.FORWARD, w));
        var liker = likerLayout(view, discussionWidth);
        int commentsTop = actions + page.controlHeight() + liker.lines().size() * page.lineHeight();
        if (liker.nextWidth() > 0) commentsTop += page.controlHeight();
        var rows = previewDiscussion ? commentRows(view.recentComments(), discussionWidth, commentsTop)
                : List.<CommentRow>of();
        int end = rows.isEmpty() ? commentsTop : rows.get(rows.size() - 1).top() + rows.get(rows.size() - 1).height();
        int moreCommentsTop = ChatPage.modern() && previewDiscussion && view.commentCount() > rows.size()
                ? end + pad : -1;
        if (moreCommentsTop >= 0) end = moreCommentsTop + page.controlHeight();
        int composerTop = previewDiscussion && page.demo == null ? end + pad : -1;
        int height = composerTop >= 0 ? composerTop + page.controlHeight() + pad : end + pad;
        return new Card(view, body, height, actions, imageTop, grid, voice, bounds, liker, rows, composerTop, moreCommentsTop);
    }

    private ActionBounds bounds(Action action, int w) {
        int pad = page.pad();
        if (!ChatPage.modern()) return actionBounds(action, w, pad);
        int columns = page.demo == null ? 3 : 2;
        int width = Math.max(0, w - 2 * pad);
        int buttonWidth = Math.min(width / (columns + 1), Math.max(3 * pad, page.controlHeight()));
        return new ActionBounds(w - pad - (columns - action.ordinal()) * buttonWidth, buttonWidth);
    }

    private List<FormattedCharSequence> likerLines(PostView view, int width) {
        if (view.likeCount() == 0) return List.of();
        var names = view.likers().stream()
                .map(liker -> liker.name().isBlank() ? SpaceDisplay.name(liker.subject()) : liker.name()).toList();
        String shown = String.join(SpacePhonePage.tr("liker_separator"), names);
        if (view.likeCount() > names.size()) shown += "…";
        var list = Component.literal("♥ " + shown).withStyle(style -> style.withColor(page.spaceNameColor()));
        return split(page, Component.empty().append(list)
                .append(SpacePhonePage.tr("liker_total", view.likeCount())), width);
    }

    record LikerLayout(List<FormattedCharSequence> lines, int toggleWidth, boolean open,
                       int iconWidth, int nextWidth, float textScale) {
        LikerLayout(List<FormattedCharSequence> lines, int toggleWidth, boolean open, int iconWidth, int nextWidth) {
            this(lines, toggleWidth, open, iconWidth, nextWidth, PhoneText.scale(1.0f));
        }
        int toggleTop(int lineHeight) { return (lines.size() - 1) * lineHeight; }
    }

    private LikerLayout likerLayout(PostView view, int width) {
        if (!ChatPage.modern()) return new LikerLayout(likerLines(view, width), 0, false, 0, 0);
        if (view.likeCount() == 0) return new LikerLayout(List.of(), 0, false, 0, 0);
        var state = page.likers;
        var id = view.post().id();
        int gap = Math.max(1, page.pad() / 2);
        int toggle = state.available() ? page.lineHeight() + gap : 0;
        String separator = SpacePhonePage.tr("liker_separator");
        if (state.open(id)) {
            String status = state.status();
            int available = width - toggle - gap;
            var lines = status == null ? wrapLikerNames(state.entries(), separator, available - 1)
                    : split(page, Component.literal(SpacePhonePage.tr(status)), available);
            int next = state.hasNext() ? labelWidth("liker_next", width) : 0;
            return new LikerLayout(lines, toggle, true, 0, next);
        }
        if (state.denied(id)) {
            return new LikerLayout(split(page, Component.literal(SpacePhonePage.tr("liker_failed")),
                    width - toggle - gap), toggle, false, 0, 0);
        }
        var seen = new HashSet<SpaceSubject>();
        var preview = view.likers().stream().filter(liker -> seen.add(liker.subject())).toList();
        int icon = page.lineHeight();
        int textWidth = width - icon;
        String total = SpacePhonePage.tr("liker_compact_total", view.likeCount());
        var full = Component.empty();
        appendLikerNames(full, preview, separator);
        if (!preview.isEmpty()) full.append(" ");
        full.append(total);
        if (preview.size() >= view.likeCount() && fits(full, textWidth)) {
            return new LikerLayout(split(page, full, textWidth), 0, false, icon, 0);
        }

        int available = textWidth - toggle - (toggle == 0 ? 0 : gap);
        var names = Component.empty();
        int shown = 0;
        for (var liker : preview) {
            var candidate = names.copy();
            if (shown > 0) candidate.append(separator);
            candidate.append(likerName(liker));
            if (!fits(candidate, textWidth)) break;
            names = candidate;
            shown++;
        }
        if (shown > 0) {
            if (shown < view.likeCount()) {
                total = SpacePhonePage.tr("liker_compact_named_total", view.likeCount());
            }
            var inline = names.copy().append(" ").append(total);
            if (fits(inline, available)) {
                return new LikerLayout(split(page, inline, available), toggle, false, icon, 0);
            }
            var count = Component.literal(total);
            if (fits(count, available)) {
                return new LikerLayout(List.of(names.getVisualOrderText(), count.getVisualOrderText()),
                        toggle, false, icon, 0);
            }
        }
        var count = Component.literal(SpacePhonePage.tr("liker_compact_total", view.likeCount()));
        var countLines = split(page, count, available);
        if (countLines.size() <= 2) return new LikerLayout(countLines, toggle, false, icon, 0);
        var countText = count.getVisualOrderText();
        float scale = (float) Math.max(1, available) / Math.max(1, page.uiFont().width(countText));
        return new LikerLayout(List.of(countText), toggle, false, icon, 0, scale);
    }

    private boolean fits(Component text, int width) {
        return page.uiFont().width(text.getVisualOrderText()) * PhoneText.scale(1.0f) <= width;
    }

    private List<FormattedCharSequence> wrapLikerNames(List<Liker> names, String separator, int width) {
        var lines = new ArrayList<FormattedCharSequence>();
        var row = Component.empty();
        boolean hasName = false;
        String punctuation = separator.stripTrailing();
        String spacing = separator.substring(punctuation.length());
        for (int i = 0; i < names.size(); i++) {
            var name = likerName(names.get(i));
            String suffix = i + 1 < names.size() ? punctuation : "";
            var entry = name.copy().append(Component.literal(suffix));
            if (hasName) {
                var candidate = row.copy().append(spacing).append(entry);
                if (fits(candidate, width)) {
                    row = candidate;
                    continue;
                }
                lines.add(row.getVisualOrderText());
            }
            if (fits(entry, width)) {
                row = entry;
                hasName = true;
            } else {
                // Reserve punctuation space on the final fragment so it stays with the name.
                int suffixWidth = PhoneText.width(page.uiFont(), suffix, PhoneText.scale(1.0f));
                var fragments = split(page, name, width - suffixWidth);
                if (!fragments.isEmpty()) {
                    int last = fragments.size() - 1;
                    lines.addAll(fragments.subList(0, last));
                    lines.add(FormattedCharSequence.composite(fragments.get(last),
                            Component.literal(suffix).getVisualOrderText()));
                }
                hasName = false;
            }
        }
        if (hasName) lines.add(row.getVisualOrderText());
        return lines;
    }

    private void appendLikerNames(MutableComponent text, List<Liker> names, String separator) {
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) text.append(separator);
            text.append(likerName(names.get(i)));
        }
    }

    private int labelWidth(String key, int width) {
        return Math.min(width, PhoneText.width(page.uiFont(), SpacePhonePage.tr(key), PhoneText.scale(1.0f))
                + 2 * page.pad());
    }

    private Component likerName(Liker liker) {
        String name = liker.name().isBlank() ? page.displayName(liker.subject()) : liker.name();
        return Component.literal(name).withStyle(style -> style.withColor(page.spaceNameColor()));
    }

    boolean clickLikers(Card card, int left, int top, int width, double x, double y) {
        var layout = card.likers();
        if (layout.toggleWidth() == 0 || !page.likers.available()) return false;
        int right = left + width;
        int start = top + card.actionTop() + page.controlHeight();
        int line = page.lineHeight();
        int button = start + layout.toggleTop(line);
        var id = card.view().post().id();
        if (x >= right - layout.toggleWidth() && x < right && y >= button && y < button + line) {
            page.likers.toggle(id);
        } else if (layout.nextWidth() > 0 && x >= right - layout.nextWidth() && x < right
                && y >= button + line && y < button + line + page.controlHeight()) {
            page.likers.more(id);
        } else return false;
        SpacePhonePage.dirty();
        return true;
    }

    List<CommentRow> commentRows(List<Comment> comments, int innerWidth, int top) {
        var rows = new ArrayList<CommentRow>();
        for (Comment comment : comments) {
            var author = commentName(comment.author());
            var body = Component.literal(page.demo == null ? comment.text() : page.demo.source.commentText(comment.id()));
            var combined = comment.replyTo() == null
                    ? Component.translatable("gui.huhutalk.space.comment_inline", author, body)
                    : Component.translatable("gui.huhutalk.space.reply_inline", author,
                            commentName(comment.replyTo().author()), body);
            boolean modern = ChatPage.modern();
            int replyWidth = modern && page.demo == null ? labelWidth("reply", innerWidth / 2) : 0;
            int replyLeft = innerWidth - replyWidth;
            var lines = split(page, combined, replyLeft - (replyWidth > 0 ? page.pad() : 0));
            Image media = page.demo == null ? null : page.demo.source.commentMedia(comment.id());
            int spacing = modern ? Math.max(1, page.pad() / 2) : page.pad();
            int mediaTop = lines.size() * page.lineHeight() + spacing;
            int mediaSize = media == null ? 0 : Math.min(innerWidth, PhoneText.px(78));
            int height = Math.max(mediaTop + mediaSize + (media == null ? 0 : spacing),
                    replyWidth > 0 ? page.lineHeight() : 0);
            rows.add(new CommentRow(comment, lines, top, height, media, mediaTop, mediaSize, replyLeft, replyWidth));
            top += height;
        }
        return List.copyOf(rows);
    }

    private Component commentName(SpaceSubject author) {
        return Component.literal(page.displayName(author)).withStyle(style -> style.withColor(page.spaceNameColor()));
    }

    static Comment commentAt(List<CommentRow> rows, int x, int y, int w, double mouseX, double mouseY) {
        if (mouseX < x || mouseX >= x + w) return null;
        for (var row : rows) {
            if (mouseY >= y + row.top() && mouseY < y + row.top() + row.height()) return row.comment();
        }
        return null;
    }

    void drawComment(GuiGraphics g, UUID postId, CommentRow row, int x, int y, int clipTop, int clipBottom) {
        int top = y + row.top();
        if (top >= clipBottom || top + row.height() <= clipTop) return;
        var colors = page.uiColors();
        float scale = PhoneText.scale(1.0f);
        for (int i = 0; i < row.lines().size(); i++) {
            var line = row.lines().get(i);
            if (top < clipBottom && top + page.lineHeight() > clipTop) {
                if (ChatPage.modern()) drawInlineComment(g, line, x, top, colors.textPrimary(), scale);
                else PhoneText.draw(g, page.uiFont(), line, x, top, colors.textPrimary(), scale);
            }
            top += page.lineHeight();
        }
        if (row.replyWidth() > 0) {
            page.pill(g, SpacePhonePage.tr("reply"), x + row.replyLeft(), y + row.top(),
                    row.replyWidth(), page.lineHeight(), true);
        }
        int imageTop = y + row.top() + row.mediaTop();
        if (row.media() != null && imageTop < clipBottom && imageTop + row.mediaSize() > clipTop) {
            var texture = page.demo.image(postId, row.media().sha256());
            if (texture != null) texture.draw(g, x, imageTop, row.mediaSize(), row.mediaSize());
        }
    }

    private void drawInlineComment(GuiGraphics g, FormattedCharSequence line, int x, int y, int bodyColor, float scale) {
        var run = new StringBuilder();
        float[] left = {x};
        int[] color = {bodyColor};
        line.accept((index, style, codePoint) -> {
            int next = style.getColor() == null ? bodyColor : 0xff000000 | style.getColor().getValue();
            if (next != color[0] && !run.isEmpty()) {
                String text = run.toString();
                ModernInk.draw(g, page.uiFont(), text, left[0], y, color[0], scale);
                left[0] += page.uiFont().width(text) * scale;
                run.setLength(0);
            }
            color[0] = next;
            run.appendCodePoint(codePoint);
            return true;
        });
        ModernInk.draw(g, page.uiFont(), run.toString(), left[0], y, color[0], scale);
    }

    boolean clickCommentImage(UUID postId, List<CommentRow> rows, int x, int y, double mouseX, double mouseY) {
        if (page.demo == null) return false;
        for (var row : rows) {
            int top = y + row.top() + row.mediaTop();
            if (row.media() != null && mouseX >= x && mouseX < x + row.mediaSize()
                    && mouseY >= top && mouseY < top + row.mediaSize()) {
                PhoneOverlay.pushPage(new SpaceImageViewerPage(page.demo, postId, List.of(row.media()), 0));
                return true;
            }
        }
        return false;
    }

    void drawViewerAvatar(GuiGraphics g, int x, int y, int size) {
        var viewer = Minecraft.getInstance().player;
        if (viewer != null) SpaceDisplay.avatar(g, SpaceSubject.player(viewer.getUUID()), x, y, size,
                page.uiColors().textMuted());
    }

    int headerHeight() { return (ChatPage.modern() ? 3 : 2) * page.lineHeight(); }

    private int avatarSize() {
        return ChatPage.modern() ? Math.min(headerHeight(), 2 * page.lineHeight() + page.pad()) : headerHeight();
    }

    boolean headerAt(int x, int y, int w, double mouseX, double mouseY) {
        int inset = ChatPage.modern() ? page.pad() : 0;
        return mouseX >= x + inset && mouseX < x + w - inset
                && mouseY >= y + page.pad() && mouseY < y + page.pad() + headerHeight();
    }

    private void drawText(GuiGraphics g, String text, int x, int y, int color, float scale) {
        if (ChatPage.modern()) ModernInk.draw(g, page.uiFont(), text, x, y, color, scale);
        else PhoneText.draw(g, page.uiFont(), text, x, y, color, scale);
    }

    boolean clickImage(Card card, int x, int y, double mouseX, double mouseY) {
        int index = card.grid().indexAt(mouseX - x, mouseY - y - card.imageTop());
        if (index < 0) return false;
        var post = card.view().post();
        Image image = post.images().get(index);
        var tile = card.grid().tiles().get(index);
        if (ChatPage.modern() && card.grid().tiles().size() == 1
                && !visibleTile(imageTexture(post.id(), image), image, tile, 1)
                        .contains(mouseX - x, mouseY - y - card.imageTop())) return false;
        page.closeEditor(true);
        PhoneOverlay.pushPage(page.demo == null ? new SpaceImageViewerPage(card.view().post(), index)
                : new SpaceImageViewerPage(page.demo, card.view().post().id(), card.view().post().images(), index));
        return true;
    }

    private SpaceDisplay.Texture imageTexture(UUID postId, Image image) {
        return page.demo == null ? textures.get(new ImageKey(postId, image.sha256()))
                : page.demo.image(postId, image.sha256());
    }

    private SpaceImageGrid.Tile visibleTile(SpaceDisplay.Texture texture, Image image, SpaceImageGrid.Tile tile, int count) {
        if (!ChatPage.modern() || count != 1) return tile;
        if (texture == null) return tile;
        double scale = (double) tile.width() / texture.width();
        if (image.sticker()) scale = Math.min(scale, (double) tile.height() / texture.height());
        int width = Math.min(tile.width(), Math.max(1, (int) Math.round(texture.width() * scale)));
        int height = Math.min(tile.height(), Math.max(1, (int) Math.round(texture.height() * scale)));
        return new SpaceImageGrid.Tile(tile.x(), tile.y(), width, height);
    }

    boolean clickVoice(Card card, int x, int y, int w, double mouseX, double mouseY) {
        if (card.voice() == null || mouseX < x || mouseX >= x + w
                || mouseY < y + card.imageTop() || mouseY >= y + card.imageTop() + page.controlHeight()) return false;
        if (!VoiceAudioFocus.isCallActive()) {
            page.closeEditor(true);
            playing = card.voice();
            player.toggle(playing);
            SpacePhonePage.dirty();
        }
        return true;
    }

    Action actionAt(Card card, int x, int y, double mouseX, double mouseY) {
        int top = y + card.actionTop();
        if (mouseY < top || mouseY >= top + page.controlHeight()) return null;
        if (card.actions().like().contains(mouseX - x)) return Action.LIKE;
        if (card.actions().comments().contains(mouseX - x)) return Action.COMMENTS;
        if (page.demo == null && card.actions().forward().contains(mouseX - x)) return Action.FORWARD;
        return null;
    }

    void openForward(Card card) {
        page.closeEditor(true);
        PhoneOverlay.pushPage(new SpaceForwardPage(card.view().post().id()));
    }

    static String voiceLabel(VoiceMessageRef voice, State state) {
        return SpacePhonePage.tr(switch (state) {
            case IDLE, PAUSED -> "play_voice";
            case LOADING -> "loading_voice";
            case PLAYING -> "pause_voice";
            case FAILED -> "retry_voice";
        }, java.math.BigDecimal.valueOf(voice.durationMillis(), 3).stripTrailingZeros().toPlainString());
    }

    void draw(GuiGraphics g, Card card, int x, int y, int w, int clipTop, int clipBottom) {
        var view = card.view();
        var post = view.post();
        int pad = page.pad();
        int line = page.lineHeight();
        var colors = page.uiColors();

        boolean modern = ChatPage.modern();
        int avatar = avatarSize();
        if (modern) PhoneShapes.fillRoundedRect(g, x, y, w, card.height(), 2 * pad, page.spaceCardColor());
        if (modern) {
            ModernInbox.round(g, x + pad, y + pad, avatar,
                    () -> drawAuthorAvatar(g, post.author(), x + pad, y + pad, avatar));
        } else {
            drawAuthorAvatar(g, post.author(), x + pad, y + pad, avatar);
        }
        int labelX = x + 2 * pad + avatar;
        int labelW = Math.max(0, x + w - pad - labelX);
        var name = page.displayName(post.author());
        boolean privatePost = post.playerVisibility() == PlayerVisibility.PRIVATE;
        drawText(g, PhoneText.truncate(page.uiFont(), name, labelW, PhoneText.scale(1.0f)),
                labelX, y + pad + (modern || privatePost ? 0 : (headerHeight() - line) / 2),
                colors.textPrimary(), PhoneText.scale(1.0f));
        if (modern) {
            float scale = PhoneText.scale(0.8f);
            if (privatePost) {
                String visibility = PhoneText.truncate(page.uiFont(), SpacePhonePage.tr("visibility_private"), labelW, scale);
                drawText(g, visibility, labelX, y + pad + line, page.spaceNameColor(), scale);
            }
        } else if (privatePost) {
            float scale = PhoneText.scale(0.8f);
            String visibility = PhoneText.truncate(page.uiFont(), SpacePhonePage.tr("post_private"), labelW, scale);
            PhoneText.draw(g, page.uiFont(), visibility, labelX, y + pad + line, colors.textSecondary(), scale);
        }

        int bodyY = y + 2 * pad + headerHeight();
        for (var text : card.body()) {
            if (bodyY + line > clipTop && bodyY < clipBottom) {
                if (modern) ModernInk.draw(g, page.uiFont(), text, x + pad, bodyY, colors.textPrimary(), PhoneText.scale(1.0f));
                else PhoneText.draw(g, page.uiFont(), text, x + pad, bodyY, colors.textPrimary(), PhoneText.scale(1.0f));
            }
            bodyY += line;
        }
        var tiles = card.grid().tiles();
        for (int i = 0; i < tiles.size(); i++) {
            var slot = tiles.get(i);
            int top = y + card.imageTop() + slot.y();
            if (top >= clipBottom || top + slot.height() <= clipTop) continue;
            Image image = post.images().get(i);
            var key = new ImageKey(post.id(), image.sha256());
            var texture = imageTexture(post.id(), image);
            var tile = visibleTile(texture, image, slot, tiles.size());
            if (top + tile.height() <= clipTop) continue;
            int left = x + pad + tile.x();
            if (texture != null) {
                if (tiles.size() == 1 && (!modern || image.sticker())) texture.draw(g, left, top, tile.width(), tile.height());
                else texture.drawCover(g, left, top, tile.width(), tile.height());
                if (modern) SpaceDisplay.maskCorners(g, left, top, tile.width(), tile.height(),
                        PhoneText.px(7), page.spaceCardColor());
            } else {
                g.fill(left, top, left + tile.width(), top + tile.height(), colors.pageBgList());
                boolean failed = failedImages.contains(key);
                if (!failed) visibleImages.put(key, image);
                page.message(g, SpacePhonePage.tr(failed ? "image_invalid" : "image_loading"),
                        left, top, tile.width(), tile.height());
            }
        }
        if (card.voice() != null && y + card.imageTop() < clipBottom
                && y + card.imageTop() + page.controlHeight() > clipTop) {
            boolean available = !VoiceAudioFocus.isCallActive();
            State state = player.stateFor(card.voice());
            String label = available ? voiceLabel(card.voice(), state) : SpacePhonePage.tr("voice_busy");
            if (modern) label = (available ? switch (state) {
                case PLAYING -> "Ⅱ ";
                case LOADING -> "… ";
                default -> "▶ ";
            } : "× ") + label;
            page.pill(g, label,
                    x + pad, y + card.imageTop(), w - 2 * pad, page.controlHeight(), available);
        }

        int actionY = y + card.actionTop();
        drawTime(g, card, x, actionY);
        drawAction(g, Action.LIKE, card.actions().like(), x, actionY, modern ? 0 : view.likeCount(),
                view.likedByViewer() ? colors.accent() : colors.textSecondary());
        drawAction(g, Action.COMMENTS, card.actions().comments(), x, actionY, view.commentCount(), colors.textSecondary());
        if (page.demo == null) drawAction(g, Action.FORWARD, card.actions().forward(), x, actionY, 0, colors.textSecondary());

        int namesY = actionY + page.controlHeight();
        var likers = card.likers();
        int innerRight = x + w - pad;
        if (likers.iconWidth() > 0) {
            int size = Math.max(1, likers.iconWidth() * 2 / 3);
            int iconX = x + pad + size / 2;
            if (!ModernInk.icon(g, 19, iconX, namesY + line / 2f, size, page.spaceNameColor())) {
                int pixel = Math.max(1, size / 7);
                drawPixels(g, Action.LIKE.icon, x + pad, namesY + (line - Action.LIKE.icon.length * pixel) / 2,
                        pixel, page.spaceNameColor());
            }
        }
        for (var names : likers.lines()) {
            if (modern) drawInlineComment(g, names, x + pad + likers.iconWidth(), namesY,
                    colors.textPrimary(), likers.textScale());
            else PhoneText.draw(g, page.uiFont(), names, x + pad, namesY, colors.textPrimary(), PhoneText.scale(1.0f));
            namesY += line;
        }
        if (likers.toggleWidth() > 0) {
            drawLikerToggle(g, innerRight - likers.toggleWidth(), namesY - line, likers.toggleWidth(), line, likers.open());
        }
        if (likers.nextWidth() > 0) {
            page.pill(g, SpacePhonePage.tr("liker_next"), innerRight - likers.nextWidth(), namesY,
                    likers.nextWidth(), page.controlHeight(), true);
        }
        for (var row : card.commentRows()) drawComment(g, post.id(), row, x + pad, y, clipTop, clipBottom);
        if (card.moreCommentsTop() >= 0) {
            page.pill(g, SpacePhonePage.tr("all_comments"), x + pad, y + card.moreCommentsTop(),
                    w - 2 * pad, page.controlHeight(), true);
        }
        if (card.composerTop() >= 0) {
            int top = y + card.composerTop();
            if (modern) {
                page.pill(g, SpacePhonePage.tr("comment_body"), x + pad, top, w - 2 * pad, page.controlHeight(), true);
                return;
            }
            PhoneShapes.fillRoundedRect(g, x + pad, top, w - 2 * pad, page.controlHeight(), pad, page.spaceComposerColor());
            int viewerSize = Math.min(line + pad, page.controlHeight() - 2);
            drawViewerAvatar(g, x + 2 * pad, top + (page.controlHeight() - viewerSize) / 2, viewerSize);
            String prompt = PhoneText.truncate(page.uiFont(), SpacePhonePage.tr("comment_body"),
                    w - 5 * pad - viewerSize, PhoneText.scale(0.9f));
            drawText(g, prompt, x + 3 * pad + viewerSize, top + (page.controlHeight() - line) / 2,
                    colors.textSecondary(), PhoneText.scale(0.9f));
        }
    }

    private void drawLikerToggle(GuiGraphics g, int x, int y, int width, int height, boolean open) {
        PhoneShapes.fillRoundedRect(g, x, y, width, height, height / 3, page.spaceComposerColor());
        int pixel = Math.max(1, height / 7);
        int left = x + (width - 5 * pixel) / 2;
        int top = y + (height - 3 * pixel) / 2;
        int color = page.uiColors().textPrimary();
        drawPixels(g, open ? new String[]{"..#..", ".#.#.", "#...#"}
                : new String[]{"#...#", ".#.#.", "..#.."}, left, top, pixel, color);
    }

    private void drawAuthorAvatar(GuiGraphics g, SpaceSubject author, int x, int y, int size) {
        int fallback = page.uiColors().textMuted();
        if (page.demo == null) SpaceDisplay.avatar(g, author, x, y, size, fallback);
        else page.demo.avatar(g, author, x, y, size, fallback);
    }

    private void drawTime(GuiGraphics g, Card card, int x, int actionY) {
        int pad = page.pad();
        int timeWidth = card.actions().like().left() - 2 * pad;
        String time = SpaceDisplay.time(card.view().post().createdAtMillis());
        float scale = PhoneText.scale(0.8f);
        var lines = page.uiFont().split(Component.literal(time), Math.max(1, (int) (timeWidth / scale)));
        int line = PhoneText.height(page.uiFont(), scale);
        int count = Math.min(2, lines.size());
        int top = actionY + (page.controlHeight() - count * line) / 2;
        for (int i = 0; i < count; i++) {
            if (ChatPage.modern()) ModernInk.draw(g, page.uiFont(), lines.get(i), x + pad,
                    top + i * line, page.uiColors().textSecondary(), scale);
            else PhoneText.draw(g, page.uiFont(), lines.get(i), x + pad,
                    top + i * line, page.uiColors().textSecondary(), scale);
        }
    }

    private void drawAction(GuiGraphics g, Action action, ActionBounds bounds, int x, int y, int count, int color) {
        if (ChatPage.modern()) {
            float scale = PhoneText.scale(0.85f);
            String label = action == Action.FORWARD || count == 0 ? "" : Integer.toString(count);
            int size = Math.min(PhoneText.px(14), Math.min(bounds.width() / 2, page.controlHeight()));
            label = PhoneText.truncate(page.uiFont(), label, Math.max(0, bounds.width() - size - 2), scale);
            int left = x + bounds.center() - (size + (label.isEmpty() ? 0 : 2 + PhoneText.width(page.uiFont(), label, scale))) / 2;
            int icon = switch (action) {
                case LIKE -> 19;
                case COMMENTS -> 10;
                case FORWARD -> 7;
            };
            int centerY = y + page.controlHeight() / 2;
            if (size > 0 && ModernInk.icon(g, icon, left + size / 2f, centerY, size, color)) {
                drawText(g, label, left + size + 2, centerY - PhoneText.height(page.uiFont(), scale) / 2, color, scale);
                return;
            }
        }
        String[] icon = action.icon;
        int pixel = Math.max(1, Math.min(PhoneText.px(1), bounds.width() / 7));
        int iconWidth = 7 * pixel;
        float scale = PhoneText.scale(0.7f);
        String label = count == 0 && !(page.demo != null && action == Action.LIKE) ? "" : Integer.toString(count);
        int labelWidth = PhoneText.width(page.uiFont(), label, scale);
        boolean showCount = !label.isEmpty() && iconWidth + 1 + labelWidth <= bounds.width();
        int left = x + bounds.center() - (iconWidth + (showCount ? 1 + labelWidth : 0)) / 2;
        int top = y + (page.controlHeight() - icon.length * pixel) / 2;
        drawPixels(g, icon, left, top, pixel, color);
        if (showCount) PhoneText.draw(g, page.uiFont(), label, left + iconWidth + 1,
                y + (page.controlHeight() - PhoneText.height(page.uiFont(), scale)) / 2, color, scale);
    }

    private static void drawPixels(GuiGraphics g, String[] icon, int left, int top, int pixel, int color) {
        for (int i = 0; i < icon.length; i++) {
            for (int j = 0; j < icon[i].length(); j++) {
                if (icon[i].charAt(j) == '#') {
                    g.fill(left + j * pixel, top + i * pixel, left + (j + 1) * pixel, top + (i + 1) * pixel, color);
                }
            }
        }
    }
}
