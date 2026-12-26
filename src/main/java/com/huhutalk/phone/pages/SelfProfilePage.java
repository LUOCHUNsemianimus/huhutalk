package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.PlayerModelPart;
import org.joml.Quaternionf;

final class SelfProfilePage extends ProfileOverviewPage {
    private final PhoneTextArea name = new PhoneTextArea().visibleLines(1).maxLength(ProfileAlbum.MAX_NAME)
            .placeholder(tr("profile.name"));
    private final PhoneTextArea signature = new PhoneTextArea().visibleLines(2).maxLength(ProfileAlbum.MAX_SIGNATURE)
            .placeholder(tr("profile.signature"));
    private final ImageActionDrawer coverDrawer = new ImageActionDrawer("cover");
    private PreviewPlayer model;
    private boolean editing;
    private float yaw = 195;
    private float pitch;
    private boolean rotatingByMouse;
    private long rotationAt;
    private float spin;
    private double dragX;
    private double dragY;

    private SelfProfilePage(SpaceSubject subject) { super(subject); }

    static void open() {
        var player = Minecraft.getInstance().player;
        if (player != null) PhoneOverlay.pushPage(new SelfProfilePage(SpaceSubject.player(player.getUUID())));
    }

    @Override protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : super.pageBackground();
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (!ChatPage.modern()) {
            super.renderTopBar(g, x, y, w);
            return;
        }
        int h = topBarHeight();
        g.fill(x,y,x+w,y+h,ModernInbox.paper());
        int close = closeWidth();
        ModernProfile.center(g, title(), x + close, y + h / 2, w - 2 * close, 1f, ModernInbox.ink());
        ModernInbox.icon(g, 8, x + w - close / 2, y + h / 2,
                Math.min(close, PhoneText.px(13)), ModernInbox.rose(), "×");
    }

    @Override protected String title() { return tr("profile.title"); }
    @Override protected boolean showBackButton() { return false; }

    @Override protected void renderTopBarExtras(GuiGraphics g, int x, int y, int w, int h, int textY) {
        topAction(g, "×", x, textY, w, true, true);
    }

    private int closeWidth() { return Math.min(width() / 3, PhoneText.px(26)); }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (!primary(button, action) || x < (ChatPage.modern() ? width() - closeWidth() : width() * 0.75)) return false;
        onBack();
        return true;
    }

    @Override public boolean onBackPressed() {
        if (coverDrawer.back()) { dirty(); return true; }
        if (!editing) return false;
        onBack();
        return true;
    }

    @Override protected void onBack() {
        if (coverDrawer.back()) { dirty(); return; }
        if (editing) {
            closeEditor();
            editing = false;
            setScrollOffset(0);
        } else {
            PhoneOverlay.popPage();
        }
    }

    private int coverHeight() { return Math.max(controlHeight(), contentViewHeight() / 4); }
    private int cardTop() { return coverHeight() - pad(); }
    private int cardHeight() { return Math.max(4 * controlHeight(), contentViewHeight() / 3); }
    private ProfileLayout.SettingsButton settingsButton() {
        int icon = ChatPage.modern() ? PhoneText.px(11) : 11 * Math.max(1, PhoneText.px(1));
        int label = PhoneText.width(font(), tr("profile.settings"), PhoneText.scale(.9f));
        return ProfileLayout.settingsButton(width(), contentViewHeight(), pad(), controlHeight(),
                icon + PhoneText.px(3) + label);
    }
    private int modelWidth() { return (width() - 2 * pad()) / 4; }
    private int modelSize() { return Math.max(1, Math.min(modelWidth() * 3 / 4, (cardHeight() - 2 * pad()) / 2)); }
    private int half() { return (width() - 3 * pad()) / 2; }

    @Override int spaceTop() { return cardTop() + cardHeight() + pad(); }

    private int signatureTop() { return 2 * pad() + name.preferredHeight(font()); }
    private int editActions() { return signatureTop() + signature.preferredHeight(font()) + pad(); }

    @Override protected int contentHeight() {
        return editing ? editActions() + 3 * (controlHeight() + pad()) : previewsBottom() + controlHeight() + 2 * pad();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        beginPictures();
        if (editing) {
            drawEditor(g, x, y);
            return;
        }
        int top = y + scrollY(0);
        var settings = settingsButton();
        int footer = y + settings.top() - pad();
        var cover = cover();
        g.enableScissor(x, y, x + w, footer);
        try {
            if (ChatPage.modern()) ModernProfile.cover(g, x, top, w, coverHeight());
            else g.fillGradient(x, top, x + w, top + coverHeight(), colors().accent(), colors().cardBg());
            if (cover != null) albumPicture(g, cover, x, top, w, coverHeight(), false);
            if (ChatPage.modern()) ModernProfile.card(g,x+pad(),top+cardTop(),w-2*pad(),cardHeight());
            else PhoneShapes.fillRoundedRect(g, x + pad(), top + cardTop(), w - 2 * pad(), cardHeight(),
                    2 * pad(), colors().cardBg());
            if (!coverDrawer.viewing()) drawModel(g, x, top);
            drawProfileDetails(g, x, top, w);
            drawPreviews(g, x, y, footer - y);
        } finally {
            g.disableScissor();
        }
        g.fill(x, footer, x + w, y + h, ChatPage.modern() ? ModernProfile.background() : colors().pageBg());
        drawSettingsButton(g, x + settings.left(), y + settings.top(), settings.width());
        coverDrawer.render(g, font(), colors(), x, y, w, h, controlHeight(), manageable() && !writing,
                cover != null, cover != null, (left, imageTop, imageW, imageH) -> {
                    if (cover != null) albumPicture(g, cover, left, imageTop, imageW, imageH, true);
                });
    }

    private void drawSettingsButton(GuiGraphics g, int x, int y, int w) {
        int h = controlHeight();
        if (ChatPage.modern()) {
            PhoneShapes.fillRoundedRect(g,x,y,w,h,h/2,ModernInbox.rose());
            int gear = PhoneText.px(11);
            ModernInbox.icon(g,6,x+pad()+gear/2,y+h/2,gear,-1,"⚙");
            int left = pad() + gear + PhoneText.px(3);
            ModernInbox.line(g,tr("profile.settings"),x+left,y+h/2,w-left-pad(),.88f,-1);
            return;
        }
        int background = colors().cardBg();
        int foreground = colors().textPrimary();
        PhoneShapes.fillRoundedRect(g, x, y, w, h, pad(), background);
        int unit = Math.max(1, PhoneText.px(1));
        int gear = 11 * unit;
        int gap = PhoneText.px(3);
        float scale = PhoneText.scale(0.9f);
        String label = PhoneText.truncate(font(), tr("profile.settings"), Math.max(1, w - gear - gap - pad()), scale);
        int textWidth = Math.round(font().width(label) * scale);
        int left = x + (w - gear - gap - textWidth) / 2;
        int top = y + (h - gear) / 2;
        PhoneShapes.fillRoundedRect(g, left + unit, top + unit, gear - 2 * unit, gear - 2 * unit,
                3 * unit, foreground);
        g.fill(left + 4 * unit, top, left + 7 * unit, top + gear, foreground);
        g.fill(left, top + 4 * unit, left + gear, top + 7 * unit, foreground);
        for (int dx : new int[]{1, 8}) {
            for (int dy : new int[]{1, 8}) {
                g.fill(left + dx * unit, top + dy * unit, left + (dx + 2) * unit,
                        top + (dy + 2) * unit, foreground);
            }
        }
        PhoneShapes.fillRoundedRect(g, left + 4 * unit, top + 4 * unit, 3 * unit, 3 * unit, unit, background);
        PhoneText.drawCenteredIn(g, font(), label, left + gear + gap, y, textWidth, h, foreground, scale);
    }

    private void drawProfileDetails(GuiGraphics g, int x, int top, int w) {
        int left = x + modelWidth() + 2 * pad();
        int available = w - modelWidth() - 4 * pad();
        int avatar = Math.min(controlHeight() + (ChatPage.modern() ? pad() : 0), available / 3);
        int info = top + cardTop() + pad();
        if (!ChatPage.modern()) GroupAvatar.drawMemberPortrait(g, subject, left, info, avatar, colors().textMuted());
        String title = profile == null || profile.details().name().isBlank()
                ? SpaceDisplay.name(subject) : profile.details().name();
        if (ChatPage.modern()) {
            ModernProfile.avatar(g, subject, title, left, info, avatar);
            ModernInbox.line(g,title,left+avatar+pad(),info+avatar/2,available-avatar-pad(),1.06f,ModernInbox.ink());
        } else drawText(g, title, left + avatar + pad(), info + (avatar - lineHeight()) / 2,
                available - avatar - pad(), colors().textPrimary());
        String bio = profile == null ? profileMessage() : profile.details().signature();
        var lines = font().split(net.minecraft.network.chat.Component.literal(bio),
                Math.max(1, (int) (available / topBarTextScale())));
        int lineY = info + avatar + pad();
        int bottom = top + cardTop() + cardHeight() - pad();
        for (var line : lines) {
            if (lineY + lineHeight() > bottom - (manageable() ? (ChatPage.modern() ? controlHeight() : lineHeight()) : 0)) break;
            if (ChatPage.modern()) ModernInk.draw(g, font(), line, left, lineY, ModernInbox.muted(), topBarTextScale());
            else PhoneText.draw(g, font(), line, left, lineY, colors().textSecondary(), topBarTextScale());
            lineY += lineHeight();
        }
        if (manageable()) {
            if (ChatPage.modern()) {
                int h = controlHeight();
                PhoneShapes.fillRoundedRect(g,left,bottom-h,available,h,h/2,0xFFF8E3EC);
                ModernProfile.center(g,tr("profile.edit"),left+pad(),bottom-h/2,available-2*pad(),.9f,ModernInbox.rose());
            } else drawText(g, tr("profile.edit") + " \u203a", left, bottom - lineHeight(), available, colors().accent());
        }
    }

    private void drawText(GuiGraphics g, String text, int x, int y, int w, int color) {
        PhoneText.draw(g, font(), PhoneText.truncate(font(), text, w, topBarTextScale()), x, y, color, topBarTextScale());
    }

    private void drawModel(GuiGraphics g, int x, int y) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        if (model == null || model.source != mc.player) model = new PreviewPlayer(mc.level, mc.player);
        long now = System.nanoTime();
        float elapsed = rotationAt == 0 ? 0 : Math.min(0.1f, (now - rotationAt) / 1_000_000_000f);
        rotationAt = now;
        if (!rotatingByMouse) {
            spin += (14 - spin) * Math.min(1, elapsed * 4);
            yaw = (yaw + spin * elapsed) % 360;
            pitch *= Math.max(0, 1 - elapsed * 4);
        }
        int size = modelSize();
        int bottom = y + cardTop() + (cardHeight() + 2 * size) / 2;
        g.flush();
        g.enableScissor(x + pad(), y + cardTop(), x + pad() + modelWidth(), y + cardTop() + cardHeight());
        try {
            InventoryScreen.renderEntityInInventory(g, x + pad() + modelWidth() / 2, bottom, size,
                    new Quaternionf().rotateZ((float) Math.PI)
                            .rotateX((float) Math.toRadians(pitch)).rotateY((float) Math.toRadians(yaw)), null, model);
        } finally {
            g.disableScissor();
        }
    }

    private static final class PreviewPlayer extends RemotePlayer {
        private final LocalPlayer source;

        private PreviewPlayer(ClientLevel level, LocalPlayer source) {
            super(level, source.getGameProfile());
            this.source = source;
        }

        @Override public ResourceLocation getSkinTextureLocation() {
            return source.getSkinTextureLocation();
        }

        @Override public String getModelName() {
            return source.getModelName();
        }

        @Override public boolean isModelPartShown(PlayerModelPart part) {
            return source.isModelPartShown(part);
        }
    }

    @Override protected boolean onDragReorderStart(double x, double y) {
        if (editing || coverDrawer.active() || y >= settingsButton().top() - pad()
                || !hit(pad(), scrollY(cardTop()), modelWidth(), cardHeight(), x, y)) return false;
        rotatingByMouse = true;
        spin = 0;
        dragX = x;
        dragY = y;
        return true;
    }

    @Override protected void onDragReorderMove(double x, double y) {
        yaw = (yaw + (float) (x - dragX) * 4) % 360;
        pitch = Mth.clamp(pitch + (float) (y - dragY) * 2, -30f, 30f);
        dragX = x;
        dragY = y;
        dirty();
    }

    @Override protected void onDragReorderEnd(double x, double y) { rotatingByMouse = false; }
    @Override protected void onDragReorderCancel() { rotatingByMouse = false; }

    @Override void update(long now) {
        super.update(now);
        if (!editing) dirty();
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        return coverDrawer.active() || super.mouseScrolled(x, y, delta);
    }

    private void layoutEditor() {
        int w = width() - 2 * pad();
        name.bounds(pad(), scrollY(pad()), w, name.preferredHeight(font()));
        signature.bounds(pad(), scrollY(signatureTop()), w, signature.preferredHeight(font()));
    }

    private void drawEditor(GuiGraphics g, int x, int y) {
        layoutEditor();
        int w = width() - 2 * pad();
        name.render(g, x, y);
        signature.render(g, x, y);
        pill(g, tr("profile.save"), x + pad(), y + scrollY(editActions()), w, controlHeight(), !writing);
        if (!profileStatus.isEmpty()) message(g, profileStatus, x, y + scrollY(editActions() + controlHeight()), width(), controlHeight());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || y < 0 || y >= contentViewHeight()) return false;
        if (editing) {
            if (writing || !manageable()) return false;
            layoutEditor();
            if (edit(name, x, y, button) || edit(signature, x, y, button)) return true;
            if (!hit(pad(), scrollY(editActions()), width() - 2 * pad(), controlHeight(), x, y)) return false;
            closeEditor(true);
            var details = profile.details();
            try {
                var change = new ProfileAlbum.Details(name.value(), signature.value(), details.cover(), details.featured());
                writing = true;
                request(SpaceClient.saveProfile(subject, change), result -> {
                    writing = false;
                    acceptProfile(result);
                    if (result instanceof S2CSpacePacket.Profile) onBack();
                });
            } catch (IllegalArgumentException ex) {
                profileStatus = tr("profile.invalid_text");
            }
            return true;
        }
        boolean onCover = hit(0, scrollY(0), width(), coverHeight(), x, y) && y < scrollY(cardTop());
        if (coverDrawer.active()) {
            if (x < 0 || x >= width()) return true;
            var cover = cover();
            coverDrawer.click(y, contentViewHeight(), controlHeight(), onCover, manageable() && !writing,
                    cover != null, cover != null,
                    () -> PhoneOverlay.pushPage(new ProfileAlbumPage(subject, ProfileAlbumPage.Mode.COVER)),
                    () -> request(SpaceClient.albumPhoto(subject, cover), result ->
                            ImageActionDrawer.download(result instanceof S2CSpacePacket.ImageData data ? data.png() : null)));
            dirty();
            return true;
        }
        var settings = settingsButton();
        if (y >= settings.top() - pad()) {
            if (settings.contains(x, y)) PhoneOverlay.openSettingsDrawer();
            return true;
        }
        if (clickPreviews(x, y)) return true;
        if (onCover) {
            coverDrawer.open();
            dirty();
            return true;
        }
        if (manageable() && hit(modelWidth() + pad(), scrollY(cardTop()), width() - modelWidth() - pad(),
                cardHeight(), x, y)) {
            name.value(profile.details().name());
            signature.value(profile.details().signature());
            editing = true;
            setScrollOffset(0);
            dirty();
            return true;
        }
        return false;
    }

    @Override void clear() {
        super.clear();
        closeEditor();
        editing = false;
        model = null;
        rotatingByMouse = false;
        rotationAt = 0;
        coverDrawer.reset();
    }
}

