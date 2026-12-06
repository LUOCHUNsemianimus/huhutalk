package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.VoiceAudioFocus;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.Image;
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

    private long imageAt;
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
                            var oldest = textures.pollFirstEntry();
                            oldest.getValue().release();
                        }
                        textures.put(id, SpaceDisplay.Texture.load(data.png()));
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

    record CommentRow(Comment comment, List<FormattedCharSequence> lines, int top, int height, Image media, int mediaTop, int mediaSize) {
        CommentRow(Comment comment, List<FormattedCharSequence> lines, int top, int height) {
            this(comment, lines, top, height, null, height, 0);
        }
    }

    record Card(PostView view, List<FormattedCharSequence> body, int height, int actionTop,
                int imageTop, SpaceImageGrid grid, VoiceMessageRef voice, Actions actions,
                List<FormattedCharSequence> likerLines, List<CommentRow> commentRows, int composerTop) {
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
        var grid = SpaceImageGrid.layout(view.post().images().size(), imageWidth, Math.max(1, pad / 2),
                Math.min(imageWidth, PhoneText.px(78)));
        var voice = view.post().voice() == null ? null : SpaceClient.voiceRef(view.post().id(), view.post().voice());
        int mediaHeight = voice == null ? grid.height() : page.controlHeight();
        int actions = imageTop + mediaHeight + (mediaHeight == 0 ? 0 : pad);
        var bounds = new Actions(actionBounds(Action.LIKE, w, pad), actionBounds(Action.COMMENTS, w, pad),
                actionBounds(Action.FORWARD, w, pad));
        var likerLines = likerLines(view, imageWidth);
        int commentsTop = actions + page.controlHeight() + likerLines.size() * page.lineHeight();
        var rows = previewDiscussion ? commentRows(view.recentComments(), imageWidth, commentsTop)
                : List.<CommentRow>of();
        int end = rows.isEmpty() ? commentsTop : rows.getLast().top() + rows.getLast().height();
        int composerTop = previewDiscussion && page.demo == null ? end + pad : -1;
        int height = composerTop >= 0 ? composerTop + page.controlHeight() + pad : end + pad;
        return new Card(view, body, height, actions, imageTop, grid, voice, bounds, likerLines, rows, composerTop);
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

    List<CommentRow> commentRows(List<Comment> comments, int innerWidth, int top) {
        var rows = new ArrayList<CommentRow>();
        for (Comment comment : comments) {
            var author = commentName(comment.author());
            var body = Component.literal(page.demo == null ? comment.text() : page.demo.source.commentText(comment.id()));
            var combined = comment.replyTo() == null
                    ? Component.translatable("gui.huhutalk.space.comment_inline", author, body)
                    : Component.translatable("gui.huhutalk.space.reply_inline", author,
                            commentName(comment.replyTo().author()), body);
            var lines = split(page, combined, innerWidth);
            Image media = page.demo == null ? null : page.demo.source.commentMedia(comment.id());
            int mediaTop = lines.size() * page.lineHeight() + page.pad();
            int mediaSize = media == null ? 0 : Math.min(innerWidth, PhoneText.px(78));
            int height = mediaTop + mediaSize + (media == null ? 0 : page.pad());
            rows.add(new CommentRow(comment, lines, top, height, media, mediaTop, mediaSize));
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
        for (var line : row.lines()) {
            if (top < clipBottom && top + page.lineHeight() > clipTop) {
                PhoneText.draw(g, page.uiFont(), line, x, top, colors.textPrimary(), scale);
            }
            top += page.lineHeight();
        }
        int imageTop = y + row.top() + row.mediaTop();
        if (row.media() != null && imageTop < clipBottom && imageTop + row.mediaSize() > clipTop) {
            var texture = page.demo.image(postId, row.media().sha256());
            if (texture != null) texture.draw(g, x, imageTop, row.mediaSize(), row.mediaSize());
        }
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

    int headerHeight() { return 2 * page.lineHeight(); }

    boolean clickImage(Card card, int x, int y, double mouseX, double mouseY) {
        int index = card.grid().indexAt(mouseX - x, mouseY - y - card.imageTop());
        if (index < 0) return false;
        page.closeEditor(true);
        PhoneOverlay.pushPage(page.demo == null ? new SpaceImageViewerPage(card.view().post(), index)
                : new SpaceImageViewerPage(page.demo, card.view().post().id(), card.view().post().images(), index));
        return true;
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

        if (page.demo == null) {
            SpaceDisplay.avatar(g, post.author(), x + pad, y + pad, headerHeight(), colors.textMuted());
        } else {
            page.demo.avatar(g, post.author(), x + pad, y + pad, headerHeight(), colors.textMuted());
        }
        int labelX = x + 2 * pad + headerHeight();
        int labelW = Math.max(0, x + w - pad - labelX);
        var name = page.displayName(post.author());
        boolean privatePost = post.playerVisibility() == PlayerVisibility.PRIVATE;
        PhoneText.draw(g, page.uiFont(), PhoneText.truncate(page.uiFont(), name, labelW, PhoneText.scale(1.0f)),
                labelX, y + pad + (privatePost ? 0 : (headerHeight() - line) / 2),
                colors.textPrimary(), PhoneText.scale(1.0f));
        if (privatePost) {
            float scale = PhoneText.scale(0.8f);
            String visibility = PhoneText.truncate(page.uiFont(), SpacePhonePage.tr("post_private"), labelW, scale);
            PhoneText.draw(g, page.uiFont(), visibility, labelX, y + pad + line, colors.textSecondary(), scale);
        }

        int bodyY = y + 2 * pad + headerHeight();
        for (var text : card.body()) {
            if (bodyY + line > clipTop && bodyY < clipBottom) {
                PhoneText.draw(g, page.uiFont(), text, x + pad, bodyY, colors.textPrimary(), PhoneText.scale(1.0f));
            }
            bodyY += line;
        }
        var tiles = card.grid().tiles();
        for (int i = 0; i < tiles.size(); i++) {
            var tile = tiles.get(i);
            int left = x + pad + tile.x();
            int top = y + card.imageTop() + tile.y();
            if (top >= clipBottom || top + tile.height() <= clipTop) continue;
            Image image = post.images().get(i);
            var key = new ImageKey(post.id(), image.sha256());
            var texture = page.demo == null ? textures.get(key) : page.demo.image(post.id(), image.sha256());
            if (texture != null) {
                if (tiles.size() == 1) texture.draw(g, left, top, tile.width(), tile.height());
                else texture.drawCover(g, left, top, tile.width(), tile.height());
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
            page.pill(g, available ? voiceLabel(card.voice(), player.stateFor(card.voice())) : SpacePhonePage.tr("voice_busy"),
                    x + pad, y + card.imageTop(), w - 2 * pad, page.controlHeight(), available);
        }

        int actionY = y + card.actionTop();
        int timeWidth = card.actions().like().left() - 2 * pad;
        String time = SpaceDisplay.time(post.createdAtMillis());
        float timeScale = PhoneText.scale(0.8f);
        var timeLines = page.uiFont().split(Component.literal(time), Math.max(1, (int) (timeWidth / timeScale)));
        int timeLine = PhoneText.height(page.uiFont(), timeScale);
        int timeY = actionY + (page.controlHeight() - Math.min(2, timeLines.size()) * timeLine) / 2;
        for (int i = 0; i < Math.min(2, timeLines.size()); i++) {
            PhoneText.draw(g, page.uiFont(), timeLines.get(i), x + pad, timeY + i * timeLine,
                    colors.textSecondary(), timeScale);
        }
        drawAction(g, Action.LIKE, card.actions().like(), x, actionY, view.likeCount(),
                view.likedByViewer() ? colors.accent() : colors.textSecondary());
        drawAction(g, Action.COMMENTS, card.actions().comments(), x, actionY, view.commentCount(), colors.textSecondary());
        if (page.demo == null) drawAction(g, Action.FORWARD, card.actions().forward(), x, actionY, 0, colors.textSecondary());

        int namesY = actionY + page.controlHeight();
        for (var names : card.likerLines()) {
            PhoneText.draw(g, page.uiFont(), names, x + pad, namesY, colors.textPrimary(), PhoneText.scale(1.0f));
            namesY += line;
        }
        for (var row : card.commentRows()) drawComment(g, post.id(), row, x + pad, y, clipTop, clipBottom);
        if (card.composerTop() >= 0) {
            int top = y + card.composerTop();
            PhoneShapes.fillRoundedRect(g, x + pad, top, w - 2 * pad, page.controlHeight(), pad, page.spaceComposerColor());
            int avatar = Math.min(line + pad, page.controlHeight() - 2);
            drawViewerAvatar(g, x + 2 * pad, top + (page.controlHeight() - avatar) / 2, avatar);
            String prompt = PhoneText.truncate(page.uiFont(), SpacePhonePage.tr("comment_body"),
                    w - 5 * pad - avatar, PhoneText.scale(0.9f));
            PhoneText.draw(g, page.uiFont(), prompt, x + 3 * pad + avatar, top + (page.controlHeight() - line) / 2,
                    colors.textSecondary(), PhoneText.scale(0.9f));
        }
    }

    private void drawAction(GuiGraphics g, Action action, ActionBounds bounds, int x, int y, int count, int color) {
        String[] icon = action.icon;
        int pixel = Math.max(1, Math.min(PhoneText.px(1), bounds.width() / 7));
        int iconWidth = 7 * pixel;
        float scale = PhoneText.scale(0.7f);
        String label = count == 0 && !(page.demo != null && action == Action.LIKE) ? "" : Integer.toString(count);
        int labelWidth = PhoneText.width(page.uiFont(), label, scale);
        boolean showCount = !label.isEmpty() && iconWidth + 1 + labelWidth <= bounds.width();
        int left = x + bounds.center() - (iconWidth + (showCount ? 1 + labelWidth : 0)) / 2;
        int top = y + (page.controlHeight() - icon.length * pixel) / 2;
        for (int i = 0; i < icon.length; i++) {
            for (int j = 0; j < icon[i].length(); j++) {
                if (icon[i].charAt(j) == '#') {
                    g.fill(left + j * pixel, top + i * pixel, left + (j + 1) * pixel, top + (i + 1) * pixel, color);
                }
            }
        }
        if (showCount) PhoneText.draw(g, page.uiFont(), label, left + iconWidth + 1,
                y + (page.controlHeight() - PhoneText.height(page.uiFont(), scale)) / 2, color, scale);
    }
}
