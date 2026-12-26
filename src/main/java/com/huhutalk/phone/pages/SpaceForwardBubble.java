package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.network.S2CSpacePacket.Details;
import com.huhutalk.network.S2CSpacePacket.Profile;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class SpaceForwardBubble {
    private static final int CACHE_LIMIT = 64;
    private static final int REQUEST_LIMIT = 2;

    private static final class Preview {
        Post post;
        String authorName = "";
        CompletableFuture<?> pending;
        boolean unavailable;
    }

    private final LinkedHashMap<UUID, Preview> previews = new LinkedHashMap<>(16, .75f, true);
    private SpaceClient.Subscription subscription;

    void open() {
        if (subscription != null) return;
        subscription = SpaceClient.observe(change -> {
            switch (change) {
                case CHANGED, INVALIDATED, SESSION_CHANGED -> invalidate();
                default -> { }
            }
        });
    }

    void close() {
        if (subscription != null) subscription.close();
        subscription = null;
        invalidate();
    }

    private void invalidate() {
        var stale = java.util.List.copyOf(previews.values());
        previews.clear();
        for (Preview preview : stale) {
            if (preview.pending != null) preview.pending.cancel(false);
        }
        PhoneOverlay.requestRedraw();
    }

    static boolean availableId(UUID id) {
        return id != null && !GroupChat.UNAVAILABLE_SPACE_POST_ID.equals(id);
    }

    private Preview load(UUID id) {
        Preview existing = previews.get(id);
        if (existing != null) return existing;
        long pending = previews.values().stream().filter(preview -> preview.pending != null).count();
        if (pending >= REQUEST_LIMIT) return null;
        if (previews.size() >= CACHE_LIMIT) {
            var iterator = previews.values().iterator();
            while (iterator.hasNext()) {
                if (iterator.next().pending == null) {
                    iterator.remove();
                    break;
                }
            }
        }
        Preview preview = new Preview();
        previews.put(id, preview);
        var detail = SpaceClient.detail(id);
        preview.pending = detail;
        detail.whenComplete((result, error) -> {
            if (previews.get(id) != preview) return;
            preview.pending = null;
            if (error == null && result instanceof Details details && id.equals(details.view().post().id())) {
                preview.post = details.view().post();
                loadAuthor(id, preview);
            } else {
                preview.unavailable = true;
            }
            PhoneOverlay.requestRedraw();
        });
        return preview;
    }

    private void loadAuthor(UUID id, Preview preview) {
        var author = preview.post.author();
        if (!SpaceClient.profileAlbumAvailable() || !SpaceDisplay.knownName(author).isEmpty()) return;
        var profile = SpaceClient.profile(author);
        preview.pending = profile;
        profile.whenComplete((result, error) -> {
            if (previews.get(id) != preview) return;
            preview.pending = null;
            if (error == null && result instanceof Profile found && author.equals(found.view().subject())) {
                preview.authorName = found.view().details().name();
            }
            PhoneOverlay.requestRedraw();
        });
    }

    record Bounds(int left, int top, int width, int height) {
        boolean contains(double x, double y) {
            return GroupChatMediaLayout.contains(left, top, width, height, x, y);
        }
    }

    private static int line(Font font) {
        return PhoneText.height(font, PhoneText.scale(1f)) + 1;
    }

    static int height(Font font) {
        return 3 * line(font) + 2 * PhoneText.px(4);
    }

    static int width(int room, int inset, int limit) {
        return Math.max(1, Math.min(room - 2 * inset, limit));
    }

    static Bounds bounds(int x, int top, int room, int inset, int height, boolean own) {
        int safeInset = Math.min(inset, Math.max(0, (room - 1) / 2));
        int width = width(room, safeInset, PhoneText.px(110));
        return new Bounds(ChatPage.textBubbleLeft(x, room, width, own, safeInset), top, width, height);
    }

    boolean click(Bounds card, UUID id, double x, double y) {
        if (!card.contains(x, y)) return false;
        if (subscription != null && availableId(id) && SpaceClient.available()) {
            Preview preview = previews.get(id);
            if (preview != null && preview.post != null) PhoneOverlay.pushPage(new SpacePostPage(id, null));
        }
        return true;
    }

    void draw(GuiGraphics g, Font font, Bounds card, UUID id, boolean own, boolean live,
              int clipTop, int clipBottom) {
        if (card.top() >= clipBottom || card.top() + card.height() <= clipTop) return;
        boolean online = live && availableId(id) && SpaceClient.available();
        Preview preview = null;
        if (online) {
            open();
            preview = load(id);
        }
        int left = card.left(), top = card.top(), width = card.width();
        int pad = Math.min(PhoneText.px(4), (width - 1) / 2);
        int ink = ChatPage.bubbleInk(own);
        float scale = PhoneText.scale(1f);
        PhoneShapes.fillRoundedRect(g, left, top, width, card.height(), pad, ChatPage.chatTextFill(own));
        if (preview == null || preview.post == null) {
            String status = SpacePhonePage.tr(!online || preview != null && preview.unavailable
                    ? "forward_post_unavailable" : "loading");
            PhoneText.drawCenteredIn(g, font, PhoneText.truncate(font, status, width, scale),
                    left, top, width, card.height(), ink, scale);
            return;
        }
        int innerWidth = width - 2 * pad;
        int line = line(font);
        var author = preview.post.author();
        int avatar = Math.min(line, innerWidth);
        ModernInbox.round(g, left + pad, top + pad, avatar,
                () -> SpaceDisplay.avatar(g, author, left + pad, top + pad, avatar, 0xFF9A8A90));
        int nameWidth = innerWidth - avatar - pad;
        if (nameWidth > 0) {
            String name = SpaceDisplay.name(author, preview.authorName);
            PhoneText.draw(g, font, PhoneText.truncate(font, name, nameWidth, scale),
                    left + 2 * pad + avatar, top + pad, ink, scale);
        }
        String excerpt = excerpt(preview.post.text());
        if (excerpt.isEmpty()) {
            boolean photo = !preview.post.images().isEmpty();
            if (preview.post.voice() != null) {
                excerpt = SpacePhonePage.tr(photo ? "forward_photo_audio" : "forward_audio");
            } else if (photo) {
                excerpt = SpacePhonePage.tr("forward_photo");
            }
        }
        if (innerWidth < PhoneText.width(font, "…", scale)) return;
        var lines = font.split(Component.literal(excerpt), Math.max(1, (int) (innerWidth / scale)));
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            PhoneText.draw(g, font, lines.get(i), left + pad, top + pad + (i + 1) * line, ink, scale);
        }
    }

    static String excerpt(String text) {
        return text.replaceAll("(?U)\\s+", " ").strip();
    }
}
