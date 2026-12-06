package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.Image;
import java.util.List;
import java.util.UUID;
import com.huhutalk.network.S2CSpacePacket.ImageData;
import net.minecraft.client.gui.GuiGraphics;

import java.io.IOException;

/** Each selected image is read through the original post's access check. */
final class SpaceImageViewerPage extends SpacePhonePage {
    private final Post post;
    private final UUID postId;
    private final List<Image> images;
    private int index;
    private SpaceDisplay.Texture texture;
    private boolean loading;
    private long readAt;
    private String status = "";

    SpaceImageViewerPage(Post post, int index) {
        this.post = post;
        this.postId = post.id();
        this.images = post.images();
        this.index = index;
    }

    SpaceImageViewerPage(DemoSpacePages demo, UUID postId, List<Image> images, int index) {
        super(demo);
        this.post = null;
        this.postId = postId;
        this.images = List.copyOf(images);
        this.index = index;
        refreshDemo();
    }

    @Override void refreshDemo() {
        texture = demo.image(postId, images.get(index).sha256());
        status = texture == null ? tr("image_invalid") : "";
    }

    @Override protected String title() {
        return tr("image_position", index + 1, images.size());
    }

    @Override void update(long now) {
        if (texture != null || loading || !status.isEmpty() || now < readAt) return;
        loading = true;
        readAt = now + REQUEST_GAP;
        request(SpaceClient.image(post.id(), images.get(index)), result -> {
            loading = false;
            if (retryable(result)) return;
            if (result instanceof ImageData data) {
                try {
                    texture = SpaceDisplay.Texture.load(data.png());
                } catch (IOException error) {
                    HuhuTalk.LOGGER.warn("Could not decode space gallery image", error);
                    status = tr("image_invalid");
                }
            } else {
                status = error(result);
            }
        });
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        int pad = pad();
        boolean navigation = images.size() > 1;
        int imageHeight = h - 2 * pad - (navigation ? controlHeight() + pad : 0);
        if (texture != null) texture.draw(g, x + pad, y + pad, w - 2 * pad, imageHeight);
        else message(g, !current() ? tr("unavailable") : status.isEmpty() ? tr("image_loading") : status,
                x + pad, y + pad, w - 2 * pad, imageHeight);
        if (navigation) {
            int half = (w - 3 * pad) / 2;
            int top = y + h - pad - controlHeight();
            pill(g, "‹", x + pad, top, half, controlHeight(), index > 0);
            pill(g, "›", x + w - pad - half, top, half, controlHeight(), index + 1 < images.size());
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || !primary(button, action) || images.size() < 2) return false;
        int half = (width() - 3 * pad()) / 2;
        int right = width() - pad() - half;
        int top = contentViewHeight() - pad() - controlHeight();
        int next = index;
        if (hit(pad(), top, half, controlHeight(), x, y) && index > 0) next--;
        if (hit(right, top, half, controlHeight(), x, y) && index + 1 < images.size()) next++;
        if (next == index) return false;
        cancelRequests();
        clear();
        index = next;
        if (demo != null) refreshDemo();
        dirty();
        return true;
    }

    @Override void clear() {
        if (texture != null && demo == null) texture.release();
        texture = null;
        loading = false;
        status = "";
    }
}
