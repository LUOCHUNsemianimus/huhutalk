package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.phone.pages.VideoCallControls.Button;
import com.huhutalk.phone.pages.VideoCallControls.Icon;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.voice.GroupVideoLayout;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.network.GroupVideoPayloads.Action;
import com.huhutalk.network.GroupVideoPayloads.Status;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.network.C2SPlayerCallPacket;
import com.huhutalk.network.GroupVideoPayloads.Snapshot;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.anim.AnimTween;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Camera-style viewfinder for the existing call session. */
public final class VideoCallPage extends PhonePage {
    private final DemoSpacePages demoOwner;
    private final List<String> demoMembers;
    private final Runnable demoEnd;
    private final String stableId;
    private final String maidName;
    private final UUID playerId;
    private final UUID groupId;
    private final boolean voice;
    private UUID invitationCall;
    private boolean invitationButtonsDrawn;
    private int groupPage;
    private AnimTween groupSlide;
    private Snapshot groupSlideState;
    private float slideStart;
    private float drawnPage;
    private boolean playerRearCamera;
    private static final Icon[] PLAYER_CONTROLS = {Icon.MIC, Icon.SPEAKER, Icon.HANGUP};
    private static final Icon[] MAID_CONTROLS = {Icon.INTERRUPT, Icon.MIC, Icon.SPEAKER, Icon.HANGUP};

    public boolean playerRearCamera() { return playerRearCamera; }

    public VideoCallPage(String stableId, String maidName) {
        this(stableId, maidName, false);
    }

    public VideoCallPage(String stableId, String maidName, boolean voice) {
        this(null, null, stableId, maidName, null, List.of(), null, voice);
    }

    public VideoCallPage(UUID playerId, String displayName) {
        this(playerId, displayName, false);
    }

    public VideoCallPage(UUID playerId, String displayName, boolean voice) {
        this(Objects.requireNonNull(playerId), null, "", displayName, null, List.of(), null, voice);
    }

    private VideoCallPage(UUID playerId, UUID groupId, String stableId, String name,
                          DemoSpacePages owner, List<String> members, Runnable end, boolean voice) {
        this.voice = voice;
        this.playerId = playerId;
        this.groupId = groupId;
        this.stableId = stableId;
        this.maidName = name;
        this.demoOwner = owner;
        this.demoMembers = members;
        this.demoEnd = end;
    }

    VideoCallPage(DemoSpacePages owner, List<String> members, Runnable end) {
        this(null, null, "", "", owner, members, end, false);
    }

    public boolean isDemoCall() { return demoOwner != null; }

    public boolean belongsTo(DemoSpacePages owner) { return isDemoCall() && demoOwner == owner; }

    public void endDemoCall() {
        if (demoEnd != null) demoEnd.run();
    }

    public static VideoCallPage forGroup(UUID groupId, String name) {
        return forGroup(groupId, name, GroupVideoClient.isVoice(GroupVideoClient.state(groupId)));
    }

    public static VideoCallPage forGroup(UUID groupId, String name, boolean voice) {
        var page = new VideoCallPage(null, Objects.requireNonNull(groupId), "", name, null, List.of(), null, voice);
        var state = GroupVideoClient.state(groupId);
        if (GroupVideoClient.matchesInvitation(state, groupId, null, voice)) {
            page.invitationCall = state.call();
        }
        return page;
    }

    public boolean matchesGroup(UUID id) { return groupId != null && groupId.equals(id); }
    public boolean isGroupCall() { return groupId != null; }

    public int groupPage() {
        var state = GroupVideoClient.state(groupId);
        groupPage = GroupVideoLayout.clampPage(state == null ? 0 : state.members().size(), groupPage);
        return groupPage;
    }

    @Override
    public void onClose() {
        invitationButtonsDrawn = false;
        clearGroupSlide();
    }

    private void clearGroupSlide() {
        groupSlide = null;
        groupSlideState = null;
    }

    private boolean hasGroupSlide(Snapshot state) {
        return groupSlide != null && HuhuTalkClientSettings.isUiAnimationEnabled()
                && state.status() == Status.JOINED && Objects.equals(state.call(), groupSlideState.call())
                && state.members().equals(groupSlideState.members());
    }

    public boolean isPlayerCall() { return playerId != null; }
    public boolean matchesPlayer(UUID peer) { return playerId != null && playerId.equals(peer); }

    public String callMaidId() {
        return stableId;
    }

    public boolean isVoiceCall() { return voice; }

    public boolean hasActiveVideo() {
        return !isVoiceCall() && hasActiveCall();
    }

    public boolean hasActiveCall() {
        if (isDemoCall()) return false;
        if (isGroupCall()) {
            var group = GroupVideoClient.state(groupId);
            boolean joined = group != null && group.status() == Status.JOINED && GroupVideoClient.isVoice(group) == voice;
            if (!joined) clearGroupSlide();
            return joined;
        }
        if (isPlayerCall()) {
            PlayerCallState state = playerState();
            return state != null && state.phase() == PlayerCallState.Phase.CONNECTED
                    && (state.kind() == PlayerCallState.Kind.VOICE) == voice;
        }
        return stableId.equals(VoiceCallClient.maidId()) && VoiceCallClient.phase() != null;
    }

    /**
     * 真实布局：女仆主画面 + 玩家小窗；性能/极高性能布局：只有女仆主画面。
     * <p>绘制与离屏渲染都只读这一处判定，避免出现两套分歧配置。
     */
    public boolean usesRealisticVideoLayout() {
        return !isDemoCall() && HuhuTalkClientSettings.isRealisticVideoCall();
    }

    /** 极高性能档：女仆前摄只画人物与固定背景，不重渲染世界。 */
    public boolean usesUltraPerformanceVideoLayout() {
        return !isDemoCall() && HuhuTalkClientSettings.getVideoCallQuality()
                == HuhuTalkClientSettings.VideoCallQuality.ULTRA_PERFORMANCE;
    }

    /**
     * Realistic mode keeps the self-view open. Performance mode shows it while the rear
     * camera is selected. Ultra performance always hides the local self-view so it never
     * opens an extra world-rendering player path.
     */
    public boolean showsPlayerVideo() {
        return usesRealisticVideoLayout()
                || (!isPlayerCall() && !usesUltraPerformanceVideoLayout() && playerRearCamera);
    }

    /**
     * 悬浮视频页在 GUI 缩放大于 2 时，用 GUI 2 的固定像素密度绘制/命中。
     * <p>
     * 手机整体尺寸本身按屏幕高度比例计算，GUI 2 与 4 的物理机身相同；但顶栏、按钮和边距
     * 是固定 GUI 像素，GUI 4 下会相对机身翻倍，主画面被挤窄。这里只对本页、且只在悬浮窗
     * （模型屏是离屏像素布局，必须保持原尺寸）按 {@code 2 / 当前GUI缩放} 缩小页面固定量。
     * 布局、绘制、点击都读这一个比例，GUI 1/2 恒为 1，其他页面仍走 {@link PhonePage} 默认值。
     */
    @Override
    protected float layoutDensity() {
        if (!PhoneOverlay.isFloatingScreen()) {
            return 1.0f;
        }
        // 用 double 保留真实 GUI 比例，避免整数截断后 2 / 4 之类的比例失真。
        double guiScale = Math.max(1.0D, Minecraft.getInstance().getWindow().getGuiScale());
        return guiScale > 2.0D ? (float) (2.0D / guiScale) : 1.0f;
    }

    /** 页面固定像素量：按布局密度换算，绘制与命中共用。 */
    private int px(int pixels) {
        return layoutPx(pixels);
    }

    /** 页面文字倍率：与固定像素量共用同一布局密度。 */
    private float textScale(float relative) {
        return PhoneText.scale(relative) * layoutDensity();
    }

    @Override
    protected String title() {
        return PhoneText.tr("gui.huhutalk.call.video.title", displayNameFor());
    }

    /** 本页拨出的通话以快照姓名为准；缺名或等于 stableId 时用本地化通用名。 */
    private String displayNameFor() {
        if (isDemoCall()) return demoMembers.getFirst();
        if (isGroupCall()) {
            var state = GroupVideoClient.state(groupId);
            return state == null || state.name().isBlank() ? maidName : state.name();
        }
        String name = !isPlayerCall() && ownsActiveCall() ? VoiceCallClient.displayName() : maidName;
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty() || trimmed.equals(isPlayerCall() ? playerId.toString() : stableId)) {
            return PhoneText.tr("gui.huhutalk.call.unknown_name");
        }
        return trimmed;
    }

    @Override
    protected int pageBackground() {
        return 0xFF111116;
    }

    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    @Override
    protected boolean showTopBar() {
        return !isDemoCall() && !hasActiveCall();
    }

    @Override
    protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
        invitationButtonsDrawn = false;
        if (isDemoCall() || hasActiveCall()) {
            renderFullscreen(graphics, x, y, width, height, -1, -1);
        } else if (isGroupCall()) {
            renderGroupWaiting(graphics, x, y, width, height);
        } else {
            playerRearCamera = false;
            centerText(graphics, status(), x, y, width, height, 1.0F);
        }
    }

    public void renderFullscreen(GuiGraphics graphics, int x, int y, int width, int height,
                                 double mouseX, double mouseY) {
        graphics.enableScissor(x, y, x + width, y + height);
        try {
            if (ChatPage.modern() && (isVoiceCall() || isGroupCall())) {
                VideoCallControls.backdrop(graphics, x, y, width, height);
            } else {
                graphics.fill(x, y, x + width, y + height, 0xFF050506);
            }
            if (isDemoCall()) {
                drawDemoCall(graphics, x, y, width, height);
                return;
            }
            if (isGroupCall()) {
                drawGroup(graphics, x, y, width, height);
            } else {
                drawPrivateCall(graphics, x, y, width, height);
            }
            drawControls(graphics, x, y, width, height, mouseX, mouseY);
        } finally {
            graphics.disableScissor();
        }
    }

    private Button demoHangup(int width, int height) {
        int size = Math.max(1, Math.min(Math.min(width, height), Math.min(px(38), width / 3)));
        return VideoCallControls.bottomButton(width, height, size, 0, Math.min(px(8), height - size), 1, 0);
    }

    private void drawDemoCall(GuiGraphics g, int x, int y, int width, int height) {
        Button hangup = demoHangup(width, height);
        int count = demoMembers.size();
        int gap = Math.min(px(4), Math.max(0, (width - 4) / 5));
        int gridW = Math.max(1, width - 2 * gap);
        int gridH = Math.max(1, hangup.y() - 2 * gap);
        int columns = count > 9 ? 4 : GroupVideoLayout.columns(count);
        int rows = count > 9 ? 4 : GroupVideoLayout.rows(count);
        int tileW = Math.max(1, (gridW - (columns - 1) * gap) / columns);
        int tileH = Math.max(1, (gridH - (rows - 1) * gap) / rows);
        int[] palette = {0xFF345975, 0xFF644777, 0xFF366653, 0xFF81573C};
        for (int i = 0; i < count; i++) {
            var tile = count <= GroupVideoLayout.PAGE_SIZE
                    ? GroupVideoLayout.tile(i, count, gridW, gridH, gap)
                    : new GroupVideoLayout.Tile(i % columns * (tileW + gap), i / columns * (tileH + gap), tileW, tileH);
            int left = x + gap + tile.x();
            int top = y + gap + tile.y();
            g.fill(left, top, left + tile.width(), top + tile.height(), palette[(i + i / columns) % palette.length]);
            var font = Minecraft.getInstance().font;
            String name = PhoneText.truncate(font, demoMembers.get(i), tile.width(), textScale(0.8f));
            centerText(g, name, left, top, tile.width(), tile.height(), 0.8f);
        }
        hangup.draw(g, x, y, Icon.HANGUP, VideoCallControls.HANGUP, false);
    }

    private void drawPrivateCall(GuiGraphics graphics, int x, int y, int width, int height) {
        boolean mainDrawn = isVoiceCall() ? drawPrivateAvatar(graphics, x, y, width, height)
                : isPlayerCall() ? drawRemotePlayer(graphics, x, y, width, height)
                : VideoCallView.drawMaid(this, graphics, x, y, width, height);
        if (!mainDrawn) {
            centerText(graphics, PhoneText.tr(isPlayerCall() ? "gui.huhutalk.player_call.waiting_video"
                    : "gui.huhutalk.call.video.unavailable"), x, y, width, height, 1.0F);
        }

        int margin = px(8);
        Button flip = controlButton(Icon.FLIP, width, height);
        if (isVoiceCall() || showsPlayerVideo()) {
            int pipW = Math.max(1, Math.min(width / 4, height / 5));
            int pipH = Math.max(1, pipW * 3 / 2);
            int pipX = x + width - margin - pipW;
            int pipY = y + flip.y() + flip.size() + margin;
            boolean portrait = isVoiceCall() && ChatPage.modern();
            if (!portrait) {
                graphics.fill(pipX - 1, pipY - 1, pipX + pipW + 1, pipY + pipH + 1, 0xA0FFFFFF);
                graphics.fill(pipX, pipY, pipX + pipW, pipY + pipH, 0xFF050506);
            }
            if (portrait) {
                var self = Minecraft.getInstance().player;
                int side = Math.min(pipW, px(36));
                int left = pipX + (pipW - side) / 2;
                if (self != null) VideoCallControls.portrait(graphics, left, pipY, side,
                        () -> com.huhutalk.api.phone.ui.PhoneImages.drawPlayerHead(graphics, self.getUUID(), left, pipY, side));
            } else if (isVoiceCall()) {
                var self = Minecraft.getInstance().player;
                if (self != null) drawPlayerAvatar(graphics, self.getUUID(), pipX, pipY, pipW, pipH);
            } else if (isPlayerCall()) PlayerCallVideoCapture.drawLocalPreview(graphics, pipX, pipY, pipW, pipH);
            else VideoCallView.drawPlayer(this, graphics, pipX, pipY, pipW, pipH);
        }

        String elapsed = VoiceCallPage.formatElapsed(isPlayerCall()
                ? PlayerCallClient.elapsedMillis() : VoiceCallClient.elapsedMillis());
        int statusInset = flip.size() + 2 * margin;
        int statusWidth = Math.max(1, width - 2 * statusInset);
        int lineHeight = Math.max(1, flip.size() / 2);
        String state = status();
        if (ChatPage.modern()) {
            int pad = px(3);
            int textWidth = Math.max(PhoneText.width(font(), elapsed, textScale(.85f)),
                    PhoneText.width(font(), state, textScale(.75f)));
            int plate = Math.min(statusWidth, textWidth + px(16));
            PhoneShapes.fillRoundedRect(graphics, x + (width - plate) / 2, y + margin - pad,
                    plate, lineHeight * 2 + 2 * pad, px(7), 0xCC241E30);
        }
        centerText(graphics, elapsed, x + statusInset, y + margin, statusWidth, lineHeight, 0.85F);
        centerText(graphics, state, x + statusInset, y + margin + lineHeight, statusWidth, lineHeight, 0.75F);
    }

    private void drawVoicePortrait(GuiGraphics g, int x, int y, int w, int h) {
        int top = controlButton(Icon.MINIMIZE, w, h).size() + px(20);
        int bottom = controlButton(Icon.HANGUP, w, h).y() - px(24);
        int line = PhoneText.height(font(), textScale(1.12f));
        int size = Math.max(1, Math.min(w * 2 / 5, bottom - top - 3 * line));
        int left = x + (w - size) / 2;
        int ay = y + Math.max(top, (top + bottom - size - 2 * line) / 2);
        String name = displayNameFor();
        if (isPlayerCall()) {
            VideoCallControls.portrait(g, left, ay, size,
                    () -> com.huhutalk.api.phone.ui.PhoneImages.drawPlayerHead(g, playerId, left, ay, size));
        } else {
            var texture = com.huhutalk.client.MaidAvatarManager.getOrLoadTexture(stableId);
            var dims = texture == null ? null : com.huhutalk.client.MaidAvatarManager.getTextureSize(stableId);
            if (dims == null) {
                String letter = name.isBlank() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1));
                VideoCallControls.portrait(g, left, ay, size, null);
                VideoCallControls.caption(g, letter, left, ay + size / 2, size,
                        size * .27f / Math.max(1, font().lineHeight), ModernInbox.rose());
            } else VideoCallControls.portrait(g, left, ay, size,
                    () -> com.huhutalk.api.phone.ui.PhoneImages.draw(g, texture, left, ay, size, size, dims[0], dims[1]));
        }
        VideoCallControls.caption(g, name, x + px(6), ay + size + size / 9 + line,
                w - px(12), textScale(1.12f), -1);
    }

    private boolean drawPrivateAvatar(GuiGraphics graphics, int x, int y, int width, int height) {
        if (ChatPage.modern()) {
            drawVoicePortrait(graphics, x, y, width, height);
            return true;
        }
        if (isPlayerCall()) {
            drawPlayerAvatar(graphics, playerId, x, y, width, height);
        } else {
            int size = Math.max(1, Math.min(width, height) / 2);
            var texture = com.huhutalk.client.MaidAvatarManager.getOrLoadTexture(stableId);
            var dimensions = texture == null ? null : com.huhutalk.client.MaidAvatarManager.getTextureSize(stableId);
            if (dimensions == null) centerText(graphics, displayNameFor(), x, y, width, height, 1.0F);
            else com.huhutalk.api.phone.ui.PhoneImages.draw(graphics, texture,
                    x + (width - size) / 2, y + (height - size) / 2, size, size, dimensions[0], dimensions[1]);
        }
        return true;
    }

    private static void drawPlayerAvatar(GuiGraphics graphics, UUID id, int x, int y, int width, int height) {
        int size = Math.max(1, Math.min(width, height) / 2);
        com.huhutalk.api.phone.ui.PhoneImages.drawPlayerHead(graphics, id,
                x + (width - size) / 2, y + (height - size) / 2, size);
    }

    private void drawControls(GuiGraphics graphics, int x, int y, int width, int height,
                              double mouseX, double mouseY) {
        int margin = px(8);
        Icon hovered = null;
        boolean modern = ChatPage.modern();
        if (modern) {
            Button first = controlButton(isGroupCall() || isPlayerCall() ? Icon.MIC : Icon.INTERRUPT, width, height);
            Button last = controlButton(Icon.HANGUP, width, height);
            int pad = Math.min(margin / 2, px(4));
            int barH = first.size() + 2 * pad;
            PhoneShapes.fillRoundedRect(graphics, x + first.x() - pad, y + first.y() - pad,
                    last.x() + last.size() - first.x() + 2 * pad, barH, barH / 2, 0xC1261C30);
        }
        for (Icon icon : Icon.values()) {
            if (!hasControl(icon)) continue;
            Button button = controlButton(icon, width, height);
            boolean muted = muted(icon);
            int color = icon == Icon.HANGUP ? VideoCallControls.HANGUP
                    : muted ? VideoCallControls.MUTED : VideoCallControls.NEUTRAL;
            if (icon == Icon.FLIP && (isPlayerCall() || isGroupCall() ? PlayerCallVideoCapture.isRear() : playerRearCamera)) {
                color = VideoCallControls.MUTED;
            }
            if (isPlayerCall() && icon == Icon.HANGUP && PlayerCallClient.pending() != null) {
                color = VideoCallControls.DISABLED;
            }
            boolean hot = button.hit(mouseX, mouseY);
            button.draw(graphics, x, y, icon, color, muted, hot);
            if (hot) hovered = icon;
        }
        if (hovered != null) {
            Button button = controlButton(hovered, width, height);
            int labelY = hovered == Icon.MINIMIZE || hovered == Icon.FLIP
                    ? button.y() + button.size() + px(2) : button.y() - px(17);
            int labelWidth = width - 2 * margin;
            int labelHeight = px(15);
            if (modern) {
                String text = controlLabel(hovered);
                float scale = textScale(.8f);
                int w = Math.min(labelWidth, PhoneText.width(font(), text, scale) + px(12));
                int left = x + Math.clamp(button.x() + (button.size() - w) / 2, margin, Math.max(margin, width - margin - w));
                PhoneShapes.fillRoundedRect(graphics, left, y + labelY, w, labelHeight, px(5), 0xF22B2031);
                VideoCallControls.caption(graphics, text, left + 2, y + labelY + labelHeight / 2, w - 4, scale, -1);
                return;
            }
            CallIcon.drawBackground(graphics, x + margin, y + labelY, labelWidth,
                    labelHeight, VideoCallControls.NEUTRAL);
            float scale = textScale(0.8F);
            String label = PhoneText.truncate(font(), controlLabel(hovered), Math.max(1, labelWidth - 4), scale);
            PhoneText.drawCenteredIn(graphics, font(), label, x + margin, y + labelY,
                    labelWidth, labelHeight, 0xFF282127, scale);
        }
    }

    private void drawGroup(GuiGraphics graphics, int x, int y, int width, int height) {
        var state = GroupVideoClient.state(groupId);
        var player = Minecraft.getInstance().player;
        if (state == null || player == null) {
            clearGroupSlide();
            return;
        }
        int page = groupPage();
        int margin = px(8);
        int flipSize = controlButton(Icon.FLIP, width, height).size();
        int titleInset = margin * 2 + flipSize;
        int titleWidth = Math.max(1, width - 2 * titleInset);
        centerText(graphics, state.name(), x + titleInset, y + margin, titleWidth, flipSize / 2, 0.85F);
        String elapsed = VoiceCallPage.formatElapsed(GroupVideoClient.elapsedMillis());
        String subtitle = voice ? elapsed
                : PhoneText.tr("gui.huhutalk.group_video.participants", state.members().size()) + " · " + elapsed;
        int rosterY = y + margin + flipSize / 2;
        int rosterHeight = flipSize - flipSize / 2;
        if (ChatPage.modern() && !voice && PhoneText.width(font(), subtitle, textScale(.8f))
                + rosterHeight * 2 / 3 + 3 * px(3) > titleWidth) {
            subtitle = state.members().size() + " · " + elapsed;
        }
        drawLabeledControl(graphics, CallIcon.MEMBERS, subtitle, x + titleInset, rosterY,
                titleWidth, rosterHeight, VideoCallControls.NEUTRAL, 0.8F);

        int pageCount = GroupVideoLayout.pageCount(state.members().size());
        int controlsY = controlButton(Icon.HANGUP, width, height).y();
        int gridTop = margin * 2 + flipSize;
        var floor = GroupVideoClient.floorState();
        if (floor != null) {
            int buttonWidth = (width - 2 * margin) / 3;
            drawLabeledControl(graphics, CallIcon.INTERRUPT,
                    PhoneText.tr("gui.huhutalk.group_video.interrupt"), x + margin, y + gridTop,
                    buttonWidth, px(18), VideoCallControls.NEUTRAL, 0.85F);
            if (floor.manage()) {
                drawGroupButton(graphics, PhoneText.tr(floor.enabled() ? "gui.huhutalk.group_video.idle_on"
                        : "gui.huhutalk.group_video.idle_off"), x + margin + buttonWidth, y + gridTop,
                        buttonWidth, px(18), true);
                drawGroupButton(graphics, PhoneText.tr("gui.huhutalk.group_video.idle_rate", floor.frequency()),
                        x + margin + 2 * buttonWidth, y + gridTop, buttonWidth, px(18), true);
            }
            gridTop += px(22);
        }
        int gridBottom = controlsY - (pageCount > 1 ? px(30) : margin);
        int gridWidth = width - 2 * margin;
        if ((!voice || state.members().stream().anyMatch(member -> member.actor().kind() == Kind.MAID))
                && gridWidth > 0 && gridBottom - gridTop >= px(48)) {
            int lineHeight = px(12);
            centerText(graphics, GroupVideoClient.speechStatus().getString(), x + margin, y + gridTop,
                    gridWidth, lineHeight, 0.8F);
            gridTop += lineHeight;
            String recognized = GroupVideoClient.recognizedSpeech();
            if (!recognized.isEmpty()) {
                centerText(graphics, recognized, x + margin, y + gridTop, gridWidth, lineHeight, 0.85F);
                gridTop += lineHeight;
            }
        }
        if (gridWidth > 0 && gridBottom > gridTop) {
            drawGroupGrid(graphics, state, Actor.player(player.getUUID()), page, pageCount,
                    x + margin, y + gridTop, gridWidth, gridBottom - gridTop);
        } else {
            clearGroupSlide();
        }
        if (pageCount > 1) {
            int pagerY = controlsY - px(26);
            drawGroupButton(graphics, "‹", x + margin, y + pagerY, px(24), px(18), page > 0);
            drawGroupButton(graphics, "›", x + width - margin - px(24), y + pagerY, px(24), px(18), page + 1 < pageCount);
            centerText(graphics, (page + 1) + " / " + pageCount, x, y + pagerY, width, px(18), 0.8F);
        }
    }

    private void drawGroupGrid(GuiGraphics graphics, Snapshot state, Actor local, int page, int pageCount,
                               int x, int y, int width, int height) {
        float raw = hasGroupSlide(state) ? groupSlide.raw() : 1f;
        if (raw >= 1f) {
            clearGroupSlide();
            drawnPage = page;
            drawGroupTiles(graphics, state, local, page, pageCount, x, y, width, height, 0, false);
            return;
        }

        // The continuous coordinate lets a new click resume from the last drawn frame.
        drawnPage = slideStart + (page - slideStart) * AnimEasing.easeOut(raw);
        int leftPage = (int) Math.floor(drawnPage);
        int offset = -Math.round((drawnPage - leftPage) * width);
        graphics.enableScissor(x, y, x + width, y + height);
        try {
            if (offset > -width) {
                drawGroupTiles(graphics, state, local, leftPage, pageCount, x, y, width, height, offset, true);
            }
            if (offset < 0 && leftPage + 1 < pageCount) {
                drawGroupTiles(graphics, state, local, leftPage + 1, pageCount, x, y, width, height, offset + width, true);
            }
        } finally {
            graphics.disableScissor();
        }
        PhoneOverlay.requestRedraw();
    }

    private void drawGroupTiles(GuiGraphics graphics, Snapshot state, Actor local, int page, int pageCount,
                                int x, int y, int width, int height, int offset, boolean clipped) {
        var members = GroupVideoLayout.page(state.members(), page);
        int gap = px(4);
        int count = pageCount > 1 ? GroupVideoLayout.PAGE_SIZE : members.size();
        for (int i = 0; i < members.size(); i++) {
            var member = members.get(i);
            var tile = GroupVideoLayout.tile(i, count, width, height, gap);
            int tileX = x + offset + tile.x(), tileY = y + tile.y();
            int tileW = tile.width(), tileH = tile.height();
            if (clipped && (tileX >= x + width || tileX + tileW <= x
                    || tileY >= y + height || tileY + tileH <= y)) continue;
            graphics.fill(tileX, tileY, tileX + tileW, tileY + tileH, 0xFF21212A);
            Actor source = member.actor();
            boolean ready = voice || (source.equals(local)
                    ? PlayerCallVideoCapture.drawLocalPreview(graphics, tileX, tileY, tileW, tileH, true)
                    : PlayerCallRemoteVideoTexture.drawGroup(state.call(), source, graphics, tileX, tileY, tileW, tileH));
            if (voice) {
                int size = Math.max(1, Math.min(tileW, tileH) / 2);
                GroupAvatar.drawMember(graphics, member, tileX + (tileW - size) / 2, tileY + (tileH - size) / 2, size);
            }
            int labelHeight = Math.min(tileH, px(13));
            if (!ready && tileH > labelHeight) {
                centerText(graphics, PhoneText.tr("gui.huhutalk.player_call.waiting_video"),
                        tileX, tileY, tileW, tileH - labelHeight, 0.65F);
            }
            int labelY = tileY + tileH - labelHeight;
            graphics.fill(tileX, labelY, tileX + tileW, tileY + tileH, 0xC0000000);
            centerText(graphics, member.name(), tileX, labelY, tileW, labelHeight, 0.78F);
        }
    }

    private void renderGroupWaiting(GuiGraphics graphics, int x, int y, int width, int height) {
        var state = GroupVideoClient.state(groupId);
        boolean matching = GroupVideoClient.matchesInvitation(state, groupId, invitationCall, voice);
        String key = state == null ? "opening" : switch (state.status()) {
            case INVITED -> matching ? "invited" : "unavailable";
            case BUSY -> "busy";
            case ENDED -> "ended";
            default -> "unavailable";
        };
        centerText(graphics, PhoneText.tr("gui.huhutalk.group_video." + key), x, y, width, height / 2, 0.9F);
        if (matching) {
            invitationCall = state.call();
            invitationButtonsDrawn = true;
            int margin = px(8), half = width / 2;
            drawLabeledControl(graphics, CallIcon.ANSWER, PhoneText.tr("gui.huhutalk.group_video.join"),
                    x + margin, y + height / 2, half - 2 * margin, px(22), VideoCallControls.ANSWER, 0.85F);
            drawLabeledControl(graphics, CallIcon.HANGUP, PhoneText.tr("gui.huhutalk.group_video.decline"),
                    x + half + margin, y + height / 2, width - half - 2 * margin, px(22),
                    VideoCallControls.HANGUP, 0.85F);
        }
    }

    private void drawLabeledControl(GuiGraphics graphics, CallIcon icon, String label, int x, int y,
                                    int w, int h, int background, float scale) {
        if (w <= 0 || h <= 0) return;
        if (ChatPage.modern()) {
            int size = Math.min(h * 2 / 3, px(12));
            float factor = textScale(scale);
            int gap = px(3);
            PhoneShapes.fillRoundedRect(graphics, x + 1, y, Math.max(1, w - 2), h,
                    Math.min(h / 3, px(6)), VideoCallControls.modernColor(background));
            if (w < size + 3 * gap + px(12)) {
                VideoCallControls.drawGlyph(graphics, icon, x + w / 2f, y + h / 2f, Math.min(w, size), background);
            } else {
                int room = w - size - 3 * gap;
                String text = PhoneText.truncate(font(), label, room, factor);
                int tw = PhoneText.width(font(), text, factor);
                int left = x + (w - tw - size - gap) / 2;
                VideoCallControls.drawGlyph(graphics, icon, left + size / 2f, y + h / 2f, size, background);
                VideoCallControls.caption(graphics, text, left + size + gap, y + h / 2, tw, factor,
                        VideoCallControls.foreground(background));
            }
            return;
        }
        CallIcon.drawBackground(graphics, x, y, w, h, background);
        icon.drawWithLabel(graphics, Minecraft.getInstance().font, label, x, y, w, h,
                0xFF282127, PhoneText.scale(scale));
    }

    private void drawGroupButton(GuiGraphics graphics, String label, int x, int y, int w, int h, boolean enabled) {
        if (w <= 0) return;
        if (ChatPage.modern()) {
            PhoneShapes.fillRoundedRect(graphics, x + 1, y, Math.max(1, w - 2), h, px(5),
                    enabled ? VideoCallControls.modernColor(VideoCallControls.NEUTRAL) : 0xFF332939);
            if ("‹".equals(label) || "›".equals(label)) {
                int arrow = "‹".equals(label) ? 5 : 7;
                if (ModernInk.icon(graphics, arrow, x + w / 2f, y + h / 2f, Math.min(h - 2, px(13)),
                        enabled ? 0xFFFFFAFD : 0xFF998999)) return;
            }
            VideoCallControls.caption(graphics, label, x + 2, y + h / 2, w - 4,
                    textScale(.85f), enabled ? -1 : 0xFFB2A3B1);
            return;
        }
        PhoneShapes.fillRoundedRect(graphics, x, y, w, h, px(4), enabled ? 0xFF34343F : 0xFF19191C);
        centerText(graphics, label, x, y, w, h, 0.85F);
    }

    @Override
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (!isGroupCall() || button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        var state = GroupVideoClient.state(groupId);
        if (!invitationButtonsDrawn
                || !GroupVideoClient.matchesInvitation(state, groupId, invitationCall, voice)) return false;
        int top = contentViewHeight() / 2;
        int margin = px(8), half = width() / 2;
        if (y < top || y >= top + px(22)) return false;
        if (x >= margin && x < half - margin) GroupVideoClient.action(groupId, Action.JOIN);
        else if (x >= half + margin && x < width() - margin) GroupVideoClient.action(groupId, Action.DECLINE);
        else return false;
        return true;
    }

    public void clickFullscreen(int width, int height, double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return;
        if (isDemoCall()) {
            if (demoHangup(width, height).hit(x, y)) PhoneOverlay.endDemoVideo(this);
            return;
        }
        if (!hasActiveCall()) return;
        if (isGroupCall() && (clickGroupFloor(width, height, x, y) || clickGroupRoster(width, height, x, y) || clickGroupPager(width, height, x, y))) return;
        for (Icon icon : Icon.values()) {
            if (!hasControl(icon) || !controlButton(icon, width, height).hit(x, y)) continue;
            switch (icon) {
                case MINIMIZE -> PhoneOverlay.popPage();
                case FLIP -> {
                    if (isPlayerCall() || isGroupCall()) PlayerCallVideoCapture.toggleFacing();
                    else playerRearCamera = !playerRearCamera;
                }
                case INTERRUPT -> VoiceCallClient.interrupt();
                case MIC -> {
                    if (isGroupCall()) GroupVideoClient.toggleMute();
                    else if (isPlayerCall()) PlayerCallMediaClient.setMuted(!PlayerCallMediaClient.isMuted());
                    else VoiceCallClient.toggleMute();
                }
                case SPEAKER -> {
                    if (isGroupCall()) GroupVideoClient.togglePlaybackMute();
                    else if (isPlayerCall()) PlayerCallMediaClient.togglePlaybackMute();
                    else VoiceCallClient.togglePlaybackMute();
                }
                case HANGUP -> {
                    if (isGroupCall()) {
                        clearGroupSlide();
                        GroupVideoClient.action(groupId, isGroupHost() ? Action.HANGUP : Action.LEAVE);
                    } else if (isPlayerCall()) PlayerCallClient.hangup();
                    else VoiceCallClient.hangup();
                }
                case ANSWER -> throw new IllegalStateException("Answer is an incoming-call control");
            }
            PhoneOverlay.requestRedraw();
            return;
        }
    }

    private boolean clickGroupFloor(int width, int height, double x, double y) {
        var floor = GroupVideoClient.floorState();
        var state = GroupVideoClient.state(groupId);
        if (floor == null || state == null || state.status() != Status.JOINED || !floor.call().equals(state.call())) return false;
        int margin = px(8);
        int top = margin * 2 + controlButton(Icon.FLIP, width, height).size();
        int buttonWidth = (width - 2 * margin) / 3;
        if (buttonWidth <= 0 || y < top || y >= top + px(18) || x < margin || x >= margin + 3 * buttonWidth) {
            return false;
        }
        int button = (int) (x - margin) / buttonWidth;
        if (button == 0) GroupVideoClient.interruptMaids();
        else if (!floor.manage()) return false;
        else if (button == 1) GroupVideoClient.idleSettings(!floor.enabled(), floor.frequency());
        else GroupVideoClient.idleSettings(floor.enabled(), 3 - floor.frequency());
        return true;
    }

    private boolean clickGroupRoster(int width, int height, double x, double y) {
        var state = GroupVideoClient.state(groupId);
        int margin = px(8);
        int size = controlButton(Icon.FLIP, width, height).size();
        int inset = margin * 2 + size;
        if (state == null || x < inset || x >= width - inset || y < margin + size / 2.0 || y >= margin + size) return false;
        PhoneOverlay.pushPage(new GroupVideoRosterPage(groupId));
        return true;
    }

    private boolean clickGroupPager(int width, int height, double x, double y) {
        var state = GroupVideoClient.state(groupId);
        int pages = GroupVideoLayout.pageCount(state.members().size());
        int pagerY = controlButton(Icon.HANGUP, width, height).y() - px(26);
        int margin = px(8);
        if (pages <= 1 || y < pagerY || y >= pagerY + px(18)) return false;
        int current = groupPage();
        int target;
        if (x >= margin && x < margin + px(24)) target = Math.max(0, current - 1);
        else if (x >= width - margin - px(24) && x < width - margin) target = Math.min(pages - 1, current + 1);
        else return false;
        if (target == current) return true;

        boolean continuing = hasGroupSlide(state);
        groupPage = target;
        if (HuhuTalkClientSettings.isUiAnimationEnabled()) {
            if (!continuing) drawnPage = current;
            slideStart = drawnPage;
            groupSlideState = state;
            groupSlide = new AnimTween();
        } else {
            clearGroupSlide();
        }
        GroupVideoClient.refreshSubscription();
        PhoneOverlay.requestRedraw();
        return true;
    }

    private boolean isGroupHost() {
        var state = GroupVideoClient.state(groupId);
        var player = Minecraft.getInstance().player;
        return state != null && player != null && player.getUUID().equals(state.host());
    }

    private boolean hasControl(Icon icon) {
        return switch (icon) {
            case ANSWER -> false;
            case FLIP -> !isVoiceCall() && (!isPlayerCall() || PlayerCallMediaClient.available());
            case INTERRUPT -> !isGroupCall() && !isPlayerCall();
            default -> true;
        };
    }

    private Button controlButton(Icon icon, int width, int height) {
        int margin = px(8);
        if (icon == Icon.MINIMIZE || icon == Icon.FLIP) {
            int size = Math.max(1, Math.min(px(26), width / 5));
            return new Button(icon == Icon.MINIMIZE ? margin : width - margin - size, margin, size);
        }
        Icon[] controls = isPlayerCall() || isGroupCall() ? PLAYER_CONTROLS : MAID_CONTROLS;
        int gap = Math.max(1, Math.min(px(7), width / 16));
        int size = Math.max(1, Math.min(px(38), (width - 2 * margin - (controls.length - 1) * gap) / controls.length));
        for (int i = 0; i < controls.length; i++) {
            if (controls[i] == icon) {
                return VideoCallControls.bottomButton(width, height, size, gap, margin, controls.length, i);
            }
        }
        throw new IllegalArgumentException("Control is unavailable: " + icon);
    }

    private boolean muted(Icon icon) {
        return switch (icon) {
            case MIC -> isGroupCall() ? GroupVideoClient.isMuted() : isPlayerCall() ? PlayerCallMediaClient.isMuted() : VoiceCallClient.muted();
            case SPEAKER -> isGroupCall() ? GroupVideoClient.isPlaybackMuted() : isPlayerCall() ? PlayerCallMediaClient.isPlaybackMuted() : VoiceCallClient.isPlaybackMuted();
            default -> false;
        };
    }

    private String controlLabel(Icon icon) {
        return PhoneText.tr(switch (icon) {
            case MINIMIZE -> "gui.huhutalk.call.video.minimize";
            case FLIP -> "gui.huhutalk.call.video.switch_camera";
            case INTERRUPT -> "gui.huhutalk.call.video.interrupt";
            case MIC -> muted(icon) ? "gui.huhutalk.call.video.mic_on" : "gui.huhutalk.call.video.mic_off";
            case SPEAKER -> muted(icon) ? "gui.huhutalk.call.video.sound_on" : "gui.huhutalk.call.video.sound_off";
            case HANGUP -> isGroupCall()
                    ? isGroupHost() ? "gui.huhutalk.group_video.end_call" : "gui.huhutalk.group_video.leave"
                    : "gui.huhutalk.call.hangup";
            case ANSWER -> "gui.huhutalk.player_call.incoming.accept";
        });
    }

    private String status() {
        if (isPlayerCall()) return playerStatus();
        String error = VoiceCallClient.localizedErrorKey();
        return PhoneText.tr(!VoiceCallClient.isActive() && error != null ? error : VoiceCallClient.statusKey());
    }

    private boolean ownsActiveCall() {
        if (isPlayerCall()) {
            var pending = PlayerCallClient.pending();
            if (pending != null) return pending.operation() == C2SPlayerCallPacket.Operation.DIAL && playerId.equals(pending.subject());
            PlayerCallState state = playerState();
            if (state == null || state.phase() == PlayerCallState.Phase.ENDED) return false;
            var self = Minecraft.getInstance().player;
            return state.phase() == PlayerCallState.Phase.CONNECTED || self != null && state.caller().uuid().equals(self.getUUID());
        }
        return VoiceCallClient.isActive() && stableId.equals(VoiceCallClient.maidId());
    }

    private PlayerCallState playerState() {
        PlayerCallState state = PlayerCallClient.snapshot();
        return state != null && state.kind() == (voice ? PlayerCallState.Kind.VOICE : PlayerCallState.Kind.VIDEO)
                && (state.caller().uuid().equals(playerId) || state.recipient().uuid().equals(playerId)) ? state : null;
    }

    private String playerStatus() {
        var pending = PlayerCallClient.pending();
        PlayerCallState state = playerState();
        String key;
        if (pending != null) key = pending.operation() == C2SPlayerCallPacket.Operation.DIAL ? "dialing" : "pending";
        else if (PlayerCallClient.timedOut()) key = "timeout";
        else if (PlayerCallClient.lastCode() != null && PlayerCallClient.lastCode() != com.huhutalk.core.voice.PlayerCallSessions.Code.OK)
            key = "error." + PlayerCallClient.lastCode().name().toLowerCase(Locale.ROOT);
        else if (state == null) key = PlayerCallClient.available() ? "unavailable" : "unsupported";
        else if (state.phase() == PlayerCallState.Phase.RINGING) key = "ringing";
        else if (state.phase() == PlayerCallState.Phase.CONNECTED) key = "connected";
        else key = state.endReason().name().toLowerCase(Locale.ROOT);
        return PhoneText.tr("gui.huhutalk.player_call." + key);
    }

    private boolean drawRemotePlayer(GuiGraphics graphics, int x, int y, int w, int h) {
        PlayerCallState state = playerState();
        return state != null && PlayerCallRemoteVideoTexture.drawPrivate(state.callId(), graphics, x, y, w, h);
    }

    private void centerText(GuiGraphics graphics, String text, int x, int y, int w, int h, float size) {
        if (ChatPage.modern()) {
            VideoCallControls.caption(graphics, text, x + 2, y + h / 2, w - 4, textScale(size), -1);
            return;
        }
        float scale = textScale(size);
        String fit = PhoneText.truncate(font(), text, Math.max(1, w - 4), scale);
        PhoneText.drawCenteredIn(graphics, font(), fit, x, y, w, h, 0xFFFFFFFF, scale);
    }

}
