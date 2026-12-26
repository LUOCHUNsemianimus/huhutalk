package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.space.SpaceImagePicker;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.PlayerVoiceRecorder;
import com.huhutalk.client.voice.VoiceAudioFocus;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession.State;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.network.C2SSpacePacket.Publish;
import com.huhutalk.network.S2CSpacePacket.Published;
import com.huhutalk.network.S2CSpacePacket.ReminderOutcome;
import com.huhutalk.network.S2CSpacePacket.ReminderRow;
import com.huhutalk.network.S2CSpacePacket.ReminderRows;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class ComposePostPage extends SpacePhonePage {
    private final FeedPage feed;
    private final PhoneTextArea body = new PhoneTextArea().maxLength(SpaceModels.MAX_TEXT_LENGTH)
            .visibleLines(4).placeholder(tr("body")).onCommit(this::bodyEdited);
    private PlayerVisibility visibility = PlayerVisibility.PUBLIC;
    private List<String> gallery;
    private CustomStickerPage stickers;
    private int editorScroll;
    // A draft may supply a path selector; the default opens the native dialog.
    private Function<String, Path> localImagePath;
    private Attachment attachment;
    private SpaceDisplay.Texture preview;
    private final List<DraftPhoto> photos = new ArrayList<>();
    private final PlayerVoiceRecorder recorder = new PlayerVoiceRecorder();
    private final PhoneVoicePlayer player = new PhoneVoicePlayer(this, ref ->
            CompletableFuture.failedFuture(new IllegalStateException("Space draft has no remote audio")));
    private State previewState = State.IDLE;
    private Capture capture = Capture.IDLE;
    private Attempt attempt;
    private boolean publishing;
    private String status = "";
    private final Set<String> remindedMaids = new LinkedHashSet<>();
    private boolean choosingReminders;
    private Post publishedPost;
    private List<ReminderRow> reminderRows = List.of();
    private boolean loadingReminders;
    private String reminderError = "";
    private long nextReminderQuery;

    ComposePostPage(FeedPage feed) { this.feed = feed; }

    private enum Capture { IDLE, RECORDING, FINALIZING }
    private record Attachment(MediaKind kind, byte[] bytes, VoiceMessageRef voice) {}
    private record DraftPhoto(String albumKey, byte[] bytes, SpaceDisplay.Texture texture) {}
    private record Attempt(SpaceClient.Draft draft, String body, PlayerVisibility visibility, Attachment attachment,
                           List<byte[]> photos, List<String> reminders) {}

    private record EditorLayout(SpaceImageGrid.Tile card, SpaceImageGrid.Tile body, SpaceImageGrid.Tile reminderCount,
                                SpaceImageGrid.Tile preview, SpaceImageGrid.Tile addImage,
                                List<SpaceImageGrid.Tile> photos, List<SpaceImageGrid.Tile> removePhotos,
                                SpaceImageGrid.Tile local, SpaceImageGrid.Tile sticker,
                                SpaceImageGrid.Tile record, SpaceImageGrid.Tile cancelRecording,
                                SpaceImageGrid.Tile play, SpaceImageGrid.Tile removeAttachment,
                                SpaceImageGrid.Tile visibility, SpaceImageGrid.Tile reminders,
                                SpaceImageGrid.Tile status, int height) {}

    private EditorLayout editorLayout() {
        int gap = pad();
        int inset = 2 * gap;
        int innerWidth = Math.max(1, width() - 2 * inset);
        int control = controlHeight();
        var text = new SpaceImageGrid.Tile(inset, inset, innerWidth, body.preferredHeight(font()));
        int countHeight = PhoneText.height(font(), PhoneText.scale(0.9f));
        var reminderCount = new SpaceImageGrid.Tile(inset, text.y() + text.height() + gap, innerWidth, countHeight);
        int top = reminderCount.y() + reminderCount.height() + gap;

        SpaceImageGrid.Tile attachmentPreview = null;
        if (preview != null) {
            int height = Math.min(innerWidth, layoutPx(68));
            attachmentPreview = new SpaceImageGrid.Tile(inset, top, innerWidth, height);
            top += height + gap;
        }
        int gridGap = Math.max(1, gap / 2);
        int singleSide = Math.max(1, (innerWidth - 2 * gridGap) / 3);
        var grid = photos.isEmpty() ? SpaceImageGrid.layout(1, singleSide, gridGap, singleSide)
                : SpaceImageGrid.layout(photos.size() + 1, innerWidth, gridGap, singleSide);
        var thumbnails = new ArrayList<SpaceImageGrid.Tile>(photos.size());
        var removals = new ArrayList<SpaceImageGrid.Tile>(photos.size());
        for (int i = 0; i < photos.size(); i++) {
            var tile = grid.tiles().get(i);
            var thumbnail = new SpaceImageGrid.Tile(inset + tile.x(), top + tile.y(), tile.width(), tile.height());
            thumbnails.add(thumbnail);
            int size = Math.min(control, Math.min(tile.width(), tile.height()));
            if (ChatPage.modern()) size = Math.min(size, Math.max(1, tile.width() / 2));
            removals.add(new SpaceImageGrid.Tile(thumbnail.x() + tile.width() - size, thumbnail.y(), size, size));
        }
        var last = grid.tiles().get(grid.tiles().size() - 1);
        var add = new SpaceImageGrid.Tile(inset + last.x(), top + last.y(), last.width(), last.height());
        top += grid.height() + gap;

        var labels = new ArrayList<>(List.of(tr("choose_local"), tr("choose_sticker"), recordLabel()));
        boolean canCancel = capture != Capture.IDLE;
        boolean hasVoice = attachment != null && attachment.voice() != null;
        if (canCancel) labels.add(tr("cancel_recording"));
        if (hasVoice) labels.add(SpacePostCards.voiceLabel(attachment.voice(), previewState));
        if (attachment != null) labels.add(tr("remove_media"));
        var actions = new ArrayList<SpaceImageGrid.Tile>(labels.size());
        int actionGap = gridGap;
        int left = inset;
        for (String label : labels) {
            int actionWidth = Math.min(innerWidth, PhoneText.width(font(), label, PhoneText.scale(0.9f)) + (ChatPage.modern() ? 2 * gap : gap));
            if (left + actionWidth > inset + innerWidth) {
                left = inset;
                top += control + actionGap;
            }
            actions.add(new SpaceImageGrid.Tile(left, top, actionWidth, control));
            left += actionWidth + actionGap;
        }
        int next = 3;
        var cancel = canCancel ? actions.get(next++) : null;
        var play = hasVoice ? actions.get(next++) : null;
        var remove = attachment == null ? null : actions.get(next);
        top += control + gap;

        var card = new SpaceImageGrid.Tile(gap, gap, width() - 2 * gap, top - gap);
        int permissionHeight = control;
        var permission = new SpaceImageGrid.Tile(gap, top + gap, card.width(), permissionHeight);
        top = permission.y() + permissionHeight + gap;
        var reminders = new SpaceImageGrid.Tile(gap, top, card.width(), control);
        top += control + gap;
        if (privateReminderHint()) top += lineHeight() + gap;
        var statusRow = new SpaceImageGrid.Tile(0, top, width(), control);
        return new EditorLayout(card, text, reminderCount, attachmentPreview, add, thumbnails, removals, actions.get(0), actions.get(1),
                actions.get(2), cancel, play, remove, permission, reminders, statusRow,
                top + (status.isEmpty() ? 0 : control + gap));
    }

    private void placeBody(SpaceImageGrid.Tile box) {
        body.bounds(box.x(), scrollY(box.y()), box.width(), box.height());
    }

    private void editorButton(GuiGraphics g, int x, int y, SpaceImageGrid.Tile box, String label, boolean enabled) {
        if (ChatPage.modern()) {
            modernButton(g, label, box, x, y + scrollY(0), enabled, false);
        } else {
            pill(g, label, x + box.x(), y + scrollY(box.y()), box.width(), box.height(), enabled);
        }
    }

    private void modernButton(GuiGraphics g, String label, SpaceImageGrid.Tile box,
                              int x, int y, boolean enabled, boolean emphasized) {
        int left = x + box.x();
        int top = y + box.y();
        int fill = enabled && emphasized ? (com.huhutalk.client.settings.HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFFA53664 : com.huhutalk.client.theme.ThemeManager.getActive().accent()) : enabled ? spacePreviewColor() : spaceCardColor();
        PhoneShapes.fillRoundedRect(g, left, top, box.width(), box.height(), pad(), fill);
        float scale = PhoneText.scale(0.9f);
        String shown = PhoneText.truncate(font(), label, Math.max(0, box.width() - pad() / 2), scale);
        int ink = enabled && emphasized ? 0xFFFFFFFF : enabled ? colors().textPrimary()
                : emphasized ? colors().textMuted() : colors().textSecondary();
        PhoneText.drawCenteredIn(g, font(), shown, left, top, box.width(), box.height(), ink, scale);
    }

    private SpaceImageGrid.Tile photoOrderButton(SpaceImageGrid.Tile photo, int direction) {
        int half = photo.width() / 2;
        int height = Math.min(controlHeight(), photo.height() / 2);
        return new SpaceImageGrid.Tile(photo.x() + (direction < 0 ? 0 : half),
                photo.y() + photo.height() - height, direction < 0 ? half : photo.width() - half, height);
    }

    private String recordLabel() {
        return tr(switch (capture) {
            case IDLE -> "record_voice";
            case RECORDING -> "finish_voice";
            case FINALIZING -> "finishing_voice";
        });
    }

    private void drawAddImage(GuiGraphics g, int x, int y, SpaceImageGrid.Tile box, boolean enabled) {
        editorButton(g, x, y, box, "", enabled);
        float scale = PhoneText.scale(0.8f);
        int line = PhoneText.height(font(), scale);
        int left = x + box.x();
        int top = y + scrollY(box.y());
        int color = enabled ? colors().textPrimary() : colors().textSecondary();
        if (box.height() < 2 * line + 2) {
            PhoneText.drawCenteredIn(g, font(), "+", left, top, box.width(), box.height(), color, scale);
            return;
        }
        int firstLine = top + (box.height() - 2 * line) / 2;
        String label = PhoneText.truncate(font(), PhoneText.tr("gui.huhutalk.app.gallery"), box.width() - 2, scale);
        PhoneText.drawCenteredIn(g, font(), "+", left, firstLine, box.width(), line, color, scale);
        PhoneText.drawCenteredIn(g, font(), label, left, firstLine + line, box.width(), line, color, scale);
    }

    private void drawPermission(GuiGraphics g, int x, int y, SpaceImageGrid.Tile box) {
        float scale = PhoneText.scale(0.9f);
        if (ChatPage.modern()) {
            var toggle = visibilityToggle(box);
            int top = y + scrollY(box.y());
            PhoneShapes.fillRoundedRect(g, x + box.x(), top, box.width(), box.height(), pad(), spaceCardColor());
            int nameWidth = Math.max(0, toggle.x() - box.x() - 2 * pad());
            String name = tr("visibility_label");
            float nameScale = Math.min(scale, nameWidth / (font().width(name) + 2f));
            PhoneText.drawLeftIn(g, font(), name, x + box.x() + pad(), top,
                    nameWidth, box.height(), 0, colors().textSecondary(), nameScale);

            String value = tr(visibility == PlayerVisibility.PUBLIC ? "visibility_public" : "visibility_private");
            int valueRoom = Math.max(1, toggle.width() - 2 * pad());
            float valueScale = Math.min(scale, valueRoom / (font().width(value) + 2f));
            PhoneShapes.fillRoundedRect(g, x + toggle.x(), top, toggle.width(), toggle.height(), pad(),
                    publishing ? spacePreviewColor() : (com.huhutalk.client.settings.HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFFA53664 : com.huhutalk.client.theme.ThemeManager.getActive().accent()));
            PhoneText.drawCenteredIn(g, font(), value, x + toggle.x(), top, toggle.width(), toggle.height(),
                    publishing ? colors().textMuted() : 0xFFFFFFFF, valueScale);
            return;
        }
        editorButton(g, x, y, box, "", !publishing);
        int available = Math.max(0, box.width() - 3 * pad());
        String value = tr(visibility == PlayerVisibility.PUBLIC ? "visibility_public" : "visibility_private");
        int valueWidth = Math.min(PhoneText.width(font(), value, scale), available / 2);
        String left = PhoneText.truncate(font(), tr("visibility_label"), available - valueWidth, scale);
        String right = PhoneText.truncate(font(), value, valueWidth, scale);
        int color = publishing ? colors().textSecondary() : colors().textPrimary();
        float top = y + scrollY(box.y()) + (box.height() - PhoneText.height(font(), scale)) / 2f;
        PhoneText.draw(g, font(), left, x + box.x() + pad(), top, color, scale);
        PhoneText.draw(g, font(), right,
                x + box.x() + box.width() - pad() - PhoneText.width(font(), right, scale), top, color, scale);
    }

    private SpaceImageGrid.Tile visibilityToggle(SpaceImageGrid.Tile box) {
        float scale = PhoneText.scale(0.9f);
        int valueWidth = Math.max(PhoneText.width(font(), tr("visibility_public"), scale),
                PhoneText.width(font(), tr("visibility_private"), scale));
        int size = Math.min(box.width() / 2, Math.max(box.height(), valueWidth + 2 * pad() + 3));
        return new SpaceImageGrid.Tile(box.x() + box.width() - size, box.y(), size, box.height());
    }

    private boolean privateReminderHint() {
        return ChatPage.modern() && visibility == PlayerVisibility.PRIVATE;
    }

    private boolean selecting() { return gallery != null || stickers != null; }
    private boolean viewingReminders() { return choosingReminders || publishedPost != null; }
    private int selectionSize() { return gallery.size(); }
    private int tile() { return Math.max(1, (width() - 4 * pad()) / 3); }

    @Override protected String title() {
        if (selecting()) {
            return ChatPage.modern() && gallery != null
                    ? PhoneText.truncate(font(), PhoneText.tr("gui.huhutalk.app.gallery"), width() / 3, topBarTextScale()) : "";
        }
        String key = publishedPost != null ? "reminder_results" : choosingReminders ? "remind_who" : "new_post";
        return PhoneText.truncate(font(), tr(key), width() / (viewingReminders() && !ChatPage.modern() ? 2 : 3), topBarTextScale());
    }

    @Override protected boolean showBackButton() { return false; }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (!ChatPage.modern()) {
            super.renderTopBar(g, x, y, w);
            return;
        }
        int h = topBarHeight();
        g.fill(x, y, x + w, y + h, spaceCardColor());
        ModernProfile.center(g, title(), x + w / 3, y + h / 2, w / 3, 1.0f, colors().textPrimary());
        renderTopBarExtras(g, x, y, w, h, y + (h - topBarLineHeight()) / 2);
    }

    private SpaceImageGrid.Tile navigationButton(int width, int height, boolean right) {
        int margin = Math.max(1, pad() / 2);
        int third = width / 3;
        return new SpaceImageGrid.Tile(right ? width - third : margin, margin,
                Math.max(1, third - margin), Math.max(1, height - 2 * margin));
    }

    @Override protected void renderTopBarExtras(GuiGraphics g, int x, int y, int w, int h, int textY) {
        if (ChatPage.modern()) {
            String back = tr(publishedPost == null ? "reminder_back" : "reminder_done");
            modernButton(g, back, navigationButton(w, h, false), x, y, !publishing, false);
            if (gallery != null) {
                var box = navigationButton(w, h, true);
                float scale = PhoneText.scale(0.8f);
                String count = PhoneText.truncate(font(), tr("image_position", photos.size(), SpaceModels.MAX_POST_IMAGES),
                        box.width(), scale);
                PhoneText.drawCenteredIn(g, font(), count, x + box.x(), y + box.y(),
                        box.width(), box.height(), colors().textPrimary(), scale);
            } else if (!selecting() && !viewingReminders()) {
                modernButton(g, tr(publishing ? "publishing" : "publish"), navigationButton(w, h, true),
                        x, y, canPublish(), true);
            }
            return;
        }
        if (viewingReminders()) {
            topAction(g, tr(publishedPost == null ? "reminder_back" : "reminder_done"), x, textY, w / 2, false, true);
            return;
        }
        int actionWidth = selecting() ? w : 2 * (w / 3);
        topAction(g, tr(selecting() ? "back_editor" : "cancel"), x, textY, actionWidth, false, !publishing);
        if (gallery != null) {
            topAction(g, tr("image_position", photos.size(), SpaceModels.MAX_POST_IMAGES), x, textY, w, true, true);
        } else if (!selecting()) {
            topAction(g, tr(publishing ? "publishing" : "publish"), x + w - actionWidth, textY, actionWidth, true, canPublish());
        }
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (!primary(button, action) || y < 0) return false;
        if (ChatPage.modern()) {
            if (navigationButton(width(), topBarHeight(), false).contains(x, y)) onBack();
            else if (!selecting() && !viewingReminders() && canPublish()
                    && navigationButton(width(), topBarHeight(), true).contains(x, y)) publish();
            return true;
        }
        if (viewingReminders()) {
            if (x < width() / 3) onBack();
        } else if (selecting()) {
            if (x < width() / 2.0 || gallery != null) onBack();
        } else if (x < width() / 3) onBack();
        else if (x >= width() - width() / 3 && canPublish()) publish();
        return true;
    }

    @Override protected void onBack() {
        if (publishing) return;
        if (publishedPost != null) {
            showPublished(publishedPost);
            return;
        }
        if (choosingReminders) {
            choosingReminders = false;
            resetReminderView();
            setScrollOffset(editorScroll);
            dirty();
            return;
        }
        if (!selecting()) PhoneOverlay.popPage();
        else {
            gallery = null;
            closeStickers();
            setScrollOffset(editorScroll);
            dirty();
        }
    }

    @Override public boolean onBackPressed() {
        onBack();
        return true;
    }

    @Override protected int contentHeight() {
        if (viewingReminders()) return pad() + Math.max(1, reminderRows.size()) * reminderRowHeight();
        if (stickers != null) return stickers.contentHeight();
        if (selecting()) return pad() + Math.max(controlHeight(), ((selectionSize() + 2) / 3) * (tile() + pad()));
        return editorLayout().height();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        if (!current()) {
            message(g, tr("unavailable"), x, y, w, h);
            return;
        }
        if (viewingReminders()) {
            drawReminders(g, x, y, w, h);
            return;
        }
        if (selecting()) {
            if (stickers != null) stickers.drawLibrary(g, x, y, w, h, scrollOffset());
            else drawGallery(g, x, y, w, h);
            return;
        }
        var layout = editorLayout();
        var card = layout.card();
        int surface = ChatPage.modern() ? spaceCardColor() : spaceComposerColor();
        PhoneShapes.fillRoundedRect(g, x + card.x(), y + scrollY(card.y()),
                card.width(), card.height(), pad(), surface);
        body.setEnabled(!publishing);
        placeBody(layout.body());
        if (ChatPage.modern()) {
            var field = layout.body();
            PhoneShapes.fillRoundedRect(g, x + field.x(), y + scrollY(field.y()),
                    field.width(), field.height(), pad(), spacePreviewColor());
        }
        body.render(g, x, y, ChatPage.modern() ? spacePreviewColor() : surface, 0);
        var count = layout.reminderCount();
        float countScale = PhoneText.scale(0.9f);
        String countLabel = PhoneText.truncate(font(), tr("reminder_composer_count", remindedMaids.size()), count.width(), countScale);
        PhoneText.draw(g, font(), countLabel, x + count.x(), y + scrollY(count.y()), colors().textSecondary(), countScale);

        boolean choose = !publishing && capture == Capture.IDLE;
        var image = layout.preview();
        if (image != null) preview.draw(g, x + image.x(), y + scrollY(image.y()), image.width(), image.height());
        for (int i = 0; i < layout.photos().size(); i++) {
            var tile = layout.photos().get(i);
            var texture = photos.get(i).texture();
            int left = x + tile.x();
            int top = y + scrollY(tile.y());
            if (photos.size() == 1) texture.draw(g, left, top, tile.width(), tile.height());
            else texture.drawCover(g, left, top, tile.width(), tile.height());
            var removePhoto = layout.removePhotos().get(i);
            editorButton(g, x, y, removePhoto, "×", choose);
            if (ChatPage.modern() && layout.photos().size() > 1) {
                var badge = new SpaceImageGrid.Tile(tile.x(), tile.y(), removePhoto.width(),
                        Math.min(removePhoto.height(), tile.height() - photoOrderButton(tile, 1).height()));
                modernButton(g, Integer.toString(i + 1), badge, x, y + scrollY(0), true, true);
                modernButton(g, "←", photoOrderButton(tile, -1), x, y + scrollY(0), choose && i > 0, true);
                modernButton(g, "→", photoOrderButton(tile, 1), x, y + scrollY(0),
                        choose && i + 1 < photos.size(), true);
            }
        }
        drawAddImage(g, x, y, layout.addImage(), choose);
        editorButton(g, x, y, layout.local(), tr("choose_local"), choose);
        editorButton(g, x, y, layout.sticker(), tr("choose_sticker"), choose);
        editorButton(g, x, y, layout.record(), recordLabel(), !publishing && capture != Capture.FINALIZING);
        if (layout.cancelRecording() != null) {
            editorButton(g, x, y, layout.cancelRecording(), tr("cancel_recording"), true);
        }
        if (layout.play() != null) {
            editorButton(g, x, y, layout.play(), SpacePostCards.voiceLabel(attachment.voice(), previewState), choose);
        }
        if (layout.removeAttachment() != null) {
            editorButton(g, x, y, layout.removeAttachment(), tr("remove_media"), choose);
        }
        drawPermission(g, x, y, layout.visibility());
        editorButton(g, x, y, layout.reminders(), tr("remind_who") + (ChatPage.modern() ? " ›" : ""),
                choose && visibility == PlayerVisibility.PUBLIC);
        if (privateReminderHint()) {
            var row = layout.reminders();
            float scale = PhoneText.scale(0.8f);
            String hint = PhoneText.truncate(font(), tr("reminder_private_hint"), row.width(), scale);
            PhoneText.drawLeftIn(g, font(), hint, x + row.x(), y + scrollY(row.y() + row.height()),
                    row.width(), lineHeight() + pad(), pad(), colors().textSecondary(), scale);
        }
        if (!status.isEmpty()) {
            var row = layout.status();
            message(g, status, x + row.x(), y + scrollY(row.y()), row.width(), row.height());
        }
    }

    private int reminderRowHeight() { return 2 * lineHeight() + 2 * pad(); }

    private void drawReminders(GuiGraphics g, int x, int y, int w, int h) {
        if (reminderRows.isEmpty()) {
            String label = !reminderError.isEmpty() ? tr("retry", reminderError)
                    : tr(loadingReminders ? "loading" : "reminder_empty");
            message(g, label, x, y + pad(), w, controlHeight());
            return;
        }
        for (int i = 0; i < reminderRows.size(); i++) {
            int top = scrollY(pad() + i * reminderRowHeight());
            if (top + reminderRowHeight() <= 0 || top >= h) continue;
            var row = reminderRows.get(i);
            String key;
            if (choosingReminders) {
                key = remindedMaids.contains(row.maid()) ? "reminder_selected"
                        : remindedMaids.size() >= Publish.MAX_REMINDERS ? "reminder_limit" : "reminder_selectable";
            } else {
                key = "reminder_" + row.outcome().name().toLowerCase(Locale.ROOT);
            }
            int inset = ChatPage.modern() ? pad() : 0;
            int rowWidth = w - 2 * inset;
            int indicatorWidth = ChatPage.modern() && choosingReminders ? controlHeight() : 0;
            if (ChatPage.modern()) {
                PhoneShapes.fillRoundedRect(g, x + inset, y + top, rowWidth,
                        reminderRowHeight() - Math.max(1, pad() / 2), pad(), spaceCardColor());
            }
            if (indicatorWidth > 0) {
                boolean selected = remindedMaids.contains(row.maid());
                var indicator = new SpaceImageGrid.Tile(inset + rowWidth - indicatorWidth,
                        top + (reminderRowHeight() - indicatorWidth) / 2, indicatorWidth - inset / 2, indicatorWidth);
                modernButton(g, selected ? "✓" : "+", indicator, x, y,
                        selected || remindedMaids.size() < Publish.MAX_REMINDERS, selected);
            }
            SpaceMaidListPage.drawMaid(this, g, row.maid(), row.name().isEmpty() ? tr("reminder_maid", i + 1)
                    : row.name(), tr(key), x + inset, y + top, rowWidth - indicatorWidth,
                    reminderRowHeight(), topBarTextScale());
        }
    }

    private boolean clickReminders(int y) {
        if (!reminderError.isEmpty()) {
            loadReminders();
            return true;
        }
        if (!choosingReminders || y < pad()) return false;
        int index = (y - pad()) / reminderRowHeight();
        if (index >= reminderRows.size()) return false;
        String id = reminderRows.get(index).maid();
        if (!remindedMaids.remove(id) && remindedMaids.size() < Publish.MAX_REMINDERS) remindedMaids.add(id);
        edited();
        dirty();
        return true;
    }

    private void loadReminders() {
        loadingReminders = true;
        reminderError = "";
        request(SpaceClient.reminders(publishedPost == null ? null : publishedPost.id()), result -> {
            loadingReminders = false;
            nextReminderQuery = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            if (result instanceof ReminderRows response) {
                reminderRows = response.rows();
                if (choosingReminders && remindedMaids.retainAll(reminderRows.stream().map(ReminderRow::maid).toList())) {
                    edited();
                }
            } else if (publishedPost == null || !retryable(result)) {
                reminderError = error(result);
                reminderRows = List.of();
            }
        });
        dirty();
    }

    private void resetReminderView() {
        if (loadingReminders) cancelRequests();
        loadingReminders = false;
        reminderRows = List.of();
        reminderError = "";
        nextReminderQuery = 0;
    }

    private void drawGallery(GuiGraphics g, int x, int y, int w, int h) {
        if (selectionSize() == 0) {
            message(g, tr("empty_gallery"), x, y, w, h);
            return;
        }
        int tile = tile();
        int step = tile + pad();
        int first = Math.max(0, scrollOffset() / step * 3);
        for (int i = first; i < selectionSize(); i++) {
            int left = pad() + i % 3 * step;
            int top = scrollY(pad() + i / 3 * step);
            if (top >= h) break;
            if (top + tile <= 0) continue;
            String key = gallery.get(i);
            var texture = PhotoLibrary.getOrLoadTexture(key);
            if (texture == null) {
                pill(g, "×", x + left, y + top, tile, tile, false);
                continue;
            }
            int[] dim = PhotoLibrary.getTextureSize(key);
            PhoneImages.drawCover(g, texture, x + left, y + top, tile, tile, dim[0], dim[1]);
            int selected = albumIndex(key);
            if (selected >= 0) {
                int badge = Math.min(tile, controlHeight());
                if (ChatPage.modern()) {
                    modernButton(g, Integer.toString(selected + 1),
                            new SpaceImageGrid.Tile(left + tile - badge, top, badge, badge), x, y, true, true);
                } else {
                    pill(g, Integer.toString(selected + 1), x + left + tile - badge, y + top, badge, badge, true);
                }
            }
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || publishing || !primary(button, action) || y < 0 || y >= contentViewHeight()) return false;
        if (viewingReminders()) return clickReminders(logicalY(y));
        if (stickers != null) return stickers.clickLibrary(x, logicalY(y), width());
        if (selecting()) return clickGallery(x, logicalY(y));
        var layout = editorLayout();
        placeBody(layout.body());
        if (edit(body, x, y, button)) return true;
        int logical = logicalY(y);
        var visibilityControl = ChatPage.modern() ? visibilityToggle(layout.visibility()) : layout.visibility();
        if (visibilityControl.contains(x, logical)) {
            visibility = visibility == PlayerVisibility.PUBLIC ? PlayerVisibility.PRIVATE : PlayerVisibility.PUBLIC;
            if (visibility == PlayerVisibility.PRIVATE) remindedMaids.clear();
            edited();
            return true;
        }
        if (capture != Capture.IDLE && layout.cancelRecording().contains(x, logical)) {
            cancelRecording();
            dirty();
            return true;
        }
        if (layout.record().contains(x, logical)) {
            if (capture == Capture.IDLE) startRecording();
            else if (capture == Capture.RECORDING) {
                capture = Capture.FINALIZING;
                recorder.finish();
            }
            dirty();
            return true;
        }
        if (capture != Capture.IDLE) return false;
        if (visibility == PlayerVisibility.PUBLIC && layout.reminders().contains(x, logical)) {
            closeEditor(true);
            editorScroll = scrollOffset();
            choosingReminders = true;
            setScrollOffset(0);
            loadReminders();
            return true;
        }
        for (int i = 0; i < layout.removePhotos().size(); i++) {
            if (layout.removePhotos().get(i).contains(x, logical)) {
                removePhoto(i);
                return true;
            }
        }
        if (ChatPage.modern() && photos.size() > 1) {
            for (int i = 0; i < photos.size(); i++) {
                var photo = layout.photos().get(i);
                for (int direction : new int[]{-1, 1}) {
                    if (!photoOrderButton(photo, direction).contains(x, logical)) continue;
                    int next = i + direction;
                    if (next >= 0 && next < photos.size()) {
                        Collections.swap(photos, i, next);
                        edited();
                        dirty();
                    }
                    return true;
                }
            }
        }
        if (layout.local().contains(x, logical)) {
            chooseLocal();
            return true;
        }
        if (layout.addImage().contains(x, logical)) {
            player.reset();
            editorScroll = scrollOffset();
            gallery = PhotoLibrary.listGallery();
            setScrollOffset(0);
            return true;
        }
        if (layout.sticker().contains(x, logical)) {
            player.reset();
            editorScroll = scrollOffset();
            closeEditor(true);
            stickers = new CustomStickerPage(true, this::attachSticker, localImagePath);
            stickers.onOpen();
            setScrollOffset(0);
            return true;
        }
        if (layout.play() != null && layout.play().contains(x, logical)) {
            closeEditor(true);
            if (VoiceAudioFocus.isCallActive()) status = tr("voice_busy");
            else player.togglePreview(attachment.voice(), attachment.bytes());
            dirty();
            return true;
        }
        if (layout.removeAttachment() != null && layout.removeAttachment().contains(x, logical)) {
            replaceAttachment(null, null);
            dirty();
            return true;
        }
        return false;
    }

    private boolean clickGallery(double x, double y) {
        int tile = tile();
        int step = tile + pad();
        if (x < pad() || y < pad()) return false;
        int col = (int) (x - pad()) / step;
        int row = (int) (y - pad()) / step;
        int index = row * 3 + col;
        if (col >= 3 || index >= selectionSize()
                || !hit(pad() + col * step, pad() + row * step, tile, tile, x, y)) return false;
        try {
            String key = gallery.get(index);
            int selected = albumIndex(key);
            if (selected >= 0) removePhoto(selected);
            else if (photos.size() < SpaceModels.MAX_POST_IMAGES) {
                byte[] png = PhotoLibrary.downscalePng(PhotoLibrary.readBytes(key), 512);
                if (!addPhoto(key, png)) onBack();
            }
        } catch (IOException | ArchiveException error) {
            imageSelectionFailed(error);
            onBack();
        }
        return true;
    }

    private void attachSticker(byte[] png) throws IOException {
        if (validateImage(png)) {
            replaceAttachment(new Attachment(MediaKind.STICKER, png, null), SpaceDisplay.Texture.load(png));
        }
        onBack();
    }

    private void closeStickers() {
        if (stickers != null) {
            stickers.onClose();
            stickers = null;
        }
    }

    private int albumIndex(String key) {
        for (int i = 0; i < photos.size(); i++) {
            if (key.equals(photos.get(i).albumKey())) return i;
        }
        return -1;
    }

    private void removePhoto(int index) {
        photos.remove(index).texture().release();
        edited();
        dirty();
    }

    private boolean addPhoto(String albumKey, byte[] png) throws IOException {
        if (!validateImage(png)) return false;
        var texture = SpaceDisplay.Texture.load(png);
        if (attachment != null) replaceAttachment(null, null);
        photos.add(new DraftPhoto(albumKey, png, texture));
        edited();
        dirty();
        return true;
    }

    private void chooseLocal() {
        closeEditor(true);
        player.reset();
        if (photos.size() >= SpaceModels.MAX_POST_IMAGES) {
            status = tr("image_limit", SpaceModels.MAX_POST_IMAGES);
            dirty();
            return;
        }
        try {
            String title = tr("choose_local");
            byte[] selected = localImagePath == null
                    ? SpaceImagePicker.choose(title) : SpaceImagePicker.choose(title, localImagePath);
            if (selected != null && current() && SpaceClient.available()) addPhoto(null, selected);
        } catch (IOException | RuntimeException | LinkageError error) {
            imageSelectionFailed(error);
        }
        dirty();
    }

    private boolean validateImage(byte[] selected) throws IOException {
        if (selected == null || selected.length == 0) throw new IOException("Selected space image is empty");
        if (selected.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) {
            status = tr("image_large");
            return false;
        }
        ArchiveAssetStore.validatePngBytes(selected);
        return true;
    }

    private void imageSelectionFailed(Throwable error) {
        HuhuTalk.LOGGER.warn("Could not read selected space image", error);
        status = tr("image_invalid");
    }

    private void replaceAttachment(Attachment next, SpaceDisplay.Texture texture) {
        player.reset();
        previewState = State.IDLE;
        if (preview != null) preview.release();
        photos.forEach(photo -> photo.texture().release());
        photos.clear();
        attachment = next;
        preview = texture;
        edited();
    }

    private void startRecording() {
        closeEditor(true);
        player.reset();
        status = "";
        if (recorder.start(new PlayerVoiceRecorder.Listener() {
            @Override public void onAudio(byte[] wav) {
                recorded(wav);
            }

            @Override public void onFailure(PlayerVoiceRecorder.Failure failure) {
                capture = Capture.IDLE;
                if (!current()) return;
                status = tr(switch (failure) {
                    case BUSY, CALL_ACTIVE -> "voice_busy";
                    case NO_DEVICE, DEVICE_ERROR -> "voice_device";
                    case NO_SAMPLES -> "voice_empty";
                });
                dirty();
            }
        })) capture = Capture.RECORDING;
        else status = tr("voice_busy");
    }

    private void recorded(byte[] wav) {
        capture = Capture.IDLE;
        if (!current()) return;
        long duration = VoiceAudioInfo.parseWav(wav).durationMillis();
        var ref = new VoiceMessageRef("space-draft", VoiceUploadProtocol.sha256Hex(wav),
                wav.length, duration, "space");
        replaceAttachment(new Attachment(MediaKind.VOICE, wav, ref), null);
        dirty();
    }

    private void cancelRecording() {
        recorder.cancel();
        capture = Capture.IDLE;
    }

    @Override void update(long now) {
        if (viewingReminders() && !loadingReminders && reminderError.isEmpty() && now >= nextReminderQuery
                && (nextReminderQuery == 0 || publishedPost != null && (reminderRows.isEmpty()
                || reminderRows.stream().anyMatch(row -> row.outcome() == ReminderOutcome.PENDING)))) {
            loadReminders();
        }
        if (capture != Capture.IDLE && (VoiceAudioFocus.isCallActive()
                || GLFW.glfwGetWindowAttrib(Minecraft.getInstance().getWindow().getWindow(), GLFW.GLFW_FOCUSED) == 0)) {
            cancelRecording();
            dirty();
        }
        State next = attachment == null ? State.IDLE : player.stateFor(attachment.voice());
        if (next != previewState) {
            previewState = next;
            dirty();
        }
    }

    private void bodyEdited(String text) {
        if (attempt == null || !attempt.body().equals(text)) edited();
        dirty();
    }

    private void edited() {
        attempt = null;
        status = "";
    }

    private boolean canPublish() {
        return current() && !publishing && capture == Capture.IDLE && (!body.value().isBlank() || attachment != null || !photos.isEmpty());
    }

    private void publish() {
        closeEditor(true);
        String text = body.value();
        if (attempt == null) {
            attempt = new Attempt(SpaceClient.newDraft(), text, visibility, attachment,
                    photos.stream().map(DraftPhoto::bytes).toList(), List.copyOf(remindedMaids));
        }
        player.reset();
        publishing = true;
        status = "";
        var media = attempt.attachment();
        var publication = SpaceClient.publishMedia(attempt.draft(), attempt.visibility(), attempt.body(),
                media == null ? MediaKind.IMAGE : media.kind(),
                media == null ? attempt.photos() : List.of(media.bytes()), attempt.reminders());
        request(publication, result -> {
            publishing = false;
            if (result instanceof Published published) {
                if (attempt.reminders().isEmpty()) {
                    showPublished(published.post());
                } else {
                    publishedPost = published.post();
                    setScrollOffset(0);
                    loadReminders();
                }
            } else {
                status = error(result);
            }
        });
    }

    private void showPublished(Post post) {
        PhoneOverlay.popPage();
        if (feed.current()) feed.showPublished(post);
    }

    @Override void invalidate() {
        resetReminderView();
        cancelRecording();
        player.reset();
        publishing = false;
        status = tr("retry_publish");
    }

    @Override void clear() {
        closeEditor();
        body.value("");
        attempt = null;
        choosingReminders = false;
        publishedPost = null;
        remindedMaids.clear();
        resetReminderView();
        gallery = null;
        closeStickers();
        visibility = PlayerVisibility.PUBLIC;
        cancelRecording();
        replaceAttachment(null, null);
        publishing = false;
        status = "";
        setScrollOffset(0);
    }
}
