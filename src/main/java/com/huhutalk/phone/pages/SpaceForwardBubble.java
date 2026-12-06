package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.network.S2CSpacePacket.Details;
import com.huhutalk.network.S2CSpacePacket.Profile;
import com.huhutalk.network.S2CSpacePacket.Result;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class SpaceForwardBubble {
    private static final int MAX_CACHED = 64;
    private static final int MAX_PENDING = 2;
    private final LinkedHashMap<UUID, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private SpaceClient.Subscription subscription;

    private static final class Entry {
        CompletableFuture<Result> request;
        Post post;
        String name = "";
        String status = "loading";
        Result failure;
    }

    void open() {
        if (subscription == null) subscription = SpaceClient.observe(update -> {
            switch (update) {
                case CHANGED, INVALIDATED, SESSION_CHANGED -> clear();
                default -> { }
            }
        });
    }

    void close() {
        if (subscription != null) subscription.close();
        subscription = null;
        clear();
    }

    private void clear() {
        var stale = java.util.List.copyOf(entries.values());
        entries.clear();
        for (var entry : stale) {
            if (entry.request != null) entry.request.cancel(false);
        }
        PhoneOverlay.requestRedraw();
    }

    private Entry visible(UUID id) {
        if (subscription == null || !SpaceClient.available()) return null;
        Entry cached = entries.get(id);
        if (cached != null) return cached;
        if (entries.values().stream().filter(value -> value.request != null).count() >= MAX_PENDING) return null;
        if (entries.size() == MAX_CACHED) {
            var oldest = entries.entrySet().iterator();
            while (oldest.hasNext()) {
                if (oldest.next().getValue().request == null) {
                    oldest.remove();
                    break;
                }
            }
        }
        Entry entry = new Entry();
        entries.put(id, entry);
        request(id, entry, SpaceClient.detail(id), result -> {
            if (result instanceof Details detail && id.equals(detail.view().post().id())) {
                entry.post = detail.view().post();
                if (SpaceDisplay.knownName(entry.post.author()).isEmpty() && SpaceClient.profileAlbumAvailable()) {
                    request(id, entry, SpaceClient.profile(entry.post.author()), profile -> {
                        if (profile instanceof Profile found && found.view().subject().equals(entry.post.author())) {
                            entry.name = found.view().details().name();
                        }
                    });
                }
            } else {
                entry.failure = result;
                entry.status = "failed";
            }
        });
        return entry;
    }

    private void request(UUID id, Entry entry, CompletableFuture<Result> future,
                         java.util.function.Consumer<Result> receive) {
        entry.request = future;
        future.whenComplete((result, error) -> {
            if (entries.get(id) != entry) return;
            entry.request = null;
            if (error == null) receive.accept(result);
            else if (entry.post == null) entry.status = "failed";
            PhoneOverlay.requestRedraw();
        });
    }

    record Bounds(int left, int top, int width, int height) {
        boolean contains(double x, double y) {
            return x >= left && x < left + width && y >= top && y < top + height;
        }
    }

    static int height() {
        return 3 * (ChatPage.lh() + 1) + 2 * PhoneText.px(4);
    }

    static Bounds bounds(int x, int bottom, int width, boolean own) {
        int room = ChatPage.textBubbleLeft(0, width, 0, true) - ChatPage.textBubbleLeft(0, width, 0, false);
        int cardWidth = Math.max(1, Math.min(room, PhoneText.px(110)));
        return new Bounds(ChatPage.textBubbleLeft(x, width, cardWidth, own), bottom - height(), cardWidth, height());
    }

    boolean openPost(Bounds box, UUID id, double x, double y) {
        if (!box.contains(x, y) || GroupChat.UNAVAILABLE_SPACE_POST_ID.equals(id)) return false;
        Entry entry = entries.get(id);
        if (entry == null || entry.post == null || !SpaceClient.available()) return false;
        PhoneOverlay.pushPage(new SpacePostPage(id));
        return true;
    }

    void draw(GuiGraphics g, Font font, Bounds box, UUID id, boolean own, boolean visible) {
        if (!visible) return;
        boolean unavailable = GroupChat.UNAVAILABLE_SPACE_POST_ID.equals(id);
        var entry = unavailable ? null : visible(id);
        int x = box.left(), y = box.top(), w = box.width();
        int color = 0xFFFFFFFF;
        float scale = PhoneText.scale(1.0f);
        if (entry == null || entry.post == null) {
            String status = unavailable ? SpacePhonePage.tr("forward_post_unavailable") : entry == null
                    ? SpacePhonePage.tr(subscription != null && SpaceClient.available() ? "loading" : "unavailable")
                    : entry.failure == null ? SpacePhonePage.tr(entry.status) : SpacePhonePage.error(entry.failure);
            PhoneText.drawCenteredIn(g, font, PhoneText.truncate(font, status, w, scale),
                    x, y, w, box.height(), 0xFF9A8A90, scale);
            return;
        }
        int pad = PhoneText.px(4);
        int line = ChatPage.lh() + 1;
        int textWidth = Math.max(1, w - 2 * pad);
        int background = ChatPage.textBubbleColor(own);
        PhoneShapes.fillRoundedRect(g, x, y, w, box.height(), pad, background);
        var author = entry.post.author();
        GroupAvatar.drawRound(g, x + pad, y + pad, line,
                () -> SpaceDisplay.avatar(g, author, x + pad, y + pad, line, 0xFF9A8A90));
        String name = SpaceDisplay.name(author, entry.name);
        PhoneText.draw(g, font, PhoneText.truncate(font, name, Math.max(0, textWidth - line - pad), scale),
                x + 2 * pad + line, y + pad, color, scale);
        String body = excerpt(entry.post.text());
        if (body.isEmpty()) {
            if (!entry.post.images().isEmpty()) body = SpacePhonePage.tr("forward_photo");
            if (entry.post.voice() != null) body = SpacePhonePage.tr(body.isEmpty() ? "forward_audio" : "forward_photo_audio");
        }
        var lines = font.split(Component.literal(body), Math.max(1, (int) (textWidth / scale)));
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            PhoneText.draw(g, font, lines.get(i), x + pad, y + pad + (i + 1) * line, color, scale);
        }
    }

    static String excerpt(String text) {
        return text.replaceAll("(?U)\\s+", " ").strip();
    }
}
