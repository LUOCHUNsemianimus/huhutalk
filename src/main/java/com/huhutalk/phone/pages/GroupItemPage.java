package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.GroupItemPayloads.Operation;
import com.huhutalk.network.GroupItemPayloads.Result;
import com.huhutalk.network.GroupItemPayloads.TransferRequest;
import com.huhutalk.network.GroupItemPayloads.TransferResult;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import org.lwjgl.glfw.GLFW;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

public final class GroupItemPage extends FileTransferPage {

    private static final int CARD_RADIUS = 8;

    private final Group group;
    private final UUID attachment;
    private final String caption;
    private final Runnable sent;
    private final ChatPage composer;
    private final Set<Actor> targets = new LinkedHashSet<>();
    private final PhoneTextArea search = new PhoneTextArea().visibleLines(1).maxLength(80)
            .placeholder(tr("search")).onCommit(ignored -> {
                setScrollOffset(0);
                dirty();
            });
    private final ClientPacketListener session = Minecraft.getInstance().getConnection();
    private static ClientPacketListener lastRequestSession;
    private static long lastRequestTime;
    private boolean initialInspect;
    private boolean selectingTargets;

    static boolean reserveRequest(long now) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection == lastRequestSession && now - lastRequestTime < TimeUnit.MILLISECONDS.toNanos(150)) {
            return false;
        }
        lastRequestSession = connection;
        lastRequestTime = now;
        return true;
    }
    private TransferRequest pending;
    private TransferRequest retry;
    private TransferResult details;
    private long deadline;
    private String feedback = "";

    static GroupItemPage send(ChatPage composer, Group group, String caption, Runnable sent) {
        composer.transferClearAll();
        return new GroupItemPage(composer, group, null, caption, sent);
    }

    static GroupItemPage inspect(Group group, UUID attachment) {
        return new GroupItemPage(null, group, attachment, "", null);
    }

    private GroupItemPage(ChatPage composer, Group group, UUID attachment, String caption, Runnable sent) {
        super(composer);
        this.composer = composer;
        this.group = group;
        this.attachment = attachment;
        this.caption = caption;
        this.sent = sent;
    }

    static boolean available() {
        var session = Minecraft.getInstance().getConnection();
        return session != null && session.getConnection().isConnected()
                && PacketTransport.supports(session.getConnection());
    }

    public static void tick() {
        if (!PhoneOverlay.isVisible()) return;
        if (PhoneOverlay.getCurrentPage() instanceof GroupChatPage chat) {
            chat.tickItemPreviews();
            return;
        }
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupItemPage page)) return;
        if (!page.sameSession()) {
            PhoneOverlay.popPage();
            return;
        }
        page.expirePending(System.nanoTime());
        if (page.initialInspect && page.idle() && reserveRequest(System.nanoTime())) {
            page.initialInspect = false;
            page.request(Operation.INSPECT, null);
        }
        if (page.search.focused()) dirty();
    }

    public static void receive(TransferResult response, Player player) {
        if (player != Minecraft.getInstance().player) return;
        if (PhoneOverlay.getCurrentPage() instanceof GroupChatPage chat) {
            if (PhoneOverlay.isVisible()) chat.receiveItemPreview(response);
            return;
        }
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupItemPage page)
                || !page.sameSession() || page.pending == null || !page.pending.request().equals(response.request())
                || !page.group.id().equals(response.group())) return;
        if (page.expirePending(System.nanoTime())) return;
        Operation operation = page.pending.operation();
        page.pending = null;
        if (response.state() != null || response.result() == Result.DENIED
                || operation == Operation.INSPECT) page.details = response.state() == null ? null : response;
        if (response.result() == Result.OK && operation == Operation.SEND) {
            page.composer.transferClearAll();
            page.sent.run();
            PhoneOverlay.popPage();
        } else {
            if (response.result() != Result.ERROR && response.result() != Result.BUSY) page.retry = null;
            page.feedback = response.result() == Result.OK ? "" : tr("result_" + response.result().name().toLowerCase(Locale.ROOT));
            dirty();
        }
    }

    private boolean expirePending(long now) {
        if (pending == null || !deadlineReached(now, deadline)) return false;
        pending = null;
        feedback = GroupChatPage.tr("timeout");
        dirty();
        return true;
    }

    static boolean deadlineReached(long now, long deadline) {
        return now - deadline >= 0;
    }

    private boolean sameSession() { return session != null && session == Minecraft.getInstance().getConnection(); }
    private boolean composing() { return attachment == null; }
    private boolean idle() { return pending == null && sameSession() && available(); }

    @Override public void onOpen() {
        if (!composing() && idle()) initialInspect = true;
    }

    private void request(Operation operation, Actor claimant) {
        if (!idle()) return;
        var selection = operation == Operation.SEND
                ? IntStream.range(0, ChatPage.TRANSFER_CELLS).map(composer::transferSlot)
                        .filter(slot -> slot >= 0).boxed().toList()
                : List.<Integer>of();
        var recipients = List.copyOf(targets);
        if (operation == Operation.SEND && retry != null && retry.slots().equals(selection)
                && retry.targets().equals(recipients)) {
            pending = retry;
        } else {
            pending = new TransferRequest(UUID.randomUUID(), group.id(), operation, attachment,
                    caption, selection, recipients, claimant);
            if (operation == Operation.SEND) retry = pending;
        }
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        feedback = "";
        lastRequestSession = session;
        lastRequestTime = System.nanoTime();
        PacketDistributor.sendToServer(pending);
        dirty();
    }

    private static String tr(String key, Object... args) { return GroupChatPage.tr("items." + key, args); }
    private static void dirty() { PhoneScreenTarget.markDirty(); }

    @Override protected String title() {
        return selectingTargets ? tr("choose_targets") : composing() ? super.title() : tr("title");
    }

    @Override int sectionBarTop() { return composeLayout().reservedHeight(); }
    @Override int transferFooterHeight() { return composeLayout().reservedHeight(); }
    @Override String queueTitle() { return tr("to_group"); }

    @Override protected void onBack() {
        if (!onBackPressed()) super.onBack();
    }

    @Override public boolean onBackPressed() {
        if (!selectingTargets) return false;
        showTargets(false);
        return true;
    }

    private void showTargets(boolean show) {
        selectingTargets = show;
        search.value("");
        setScrollOffset(0);
        dirty();
    }

    private GroupItemLayout composeLayout() {
        int pad = PhoneText.px(5);
        return GroupItemLayout.fit(width(), contentViewHeight(), font().lineHeight,
                pad, Math.max(22, topBarLineHeight() + 2 * pad));
    }

    private int pad() { return composing() ? composeLayout().pad() : PhoneText.px(5); }
    private int rowHeight() {
        return composing() ? composeLayout().rowHeight() : Math.max(22, topBarLineHeight() + 2 * pad());
    }
    private int innerWidth() { return Math.max(1, width() - 2 * pad()); }
    private int header() { return pad() + rowHeight() + (selectingTargets ? search.preferredHeight(font()) + pad() : 0); }
    private int footer() { return topBarLineHeight() + pad(); }

    private List<Member> matchingMembers() {
        String query = search.value().strip().toLowerCase(Locale.ROOT);
        return group.members().stream()
                .filter(member -> member.name().toLowerCase(Locale.ROOT).contains(query)).toList();
    }

    private int rows() {
        if (selectingTargets) return 1 + matchingMembers().size();
        return details == null ? 0 : details.previews().size() + details.claimants().size();
    }

    @Override protected int contentHeight() {
        return composing() && !selectingTargets ? 0 : header() + rows() * rowHeight() + footer();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tickDelta) {
        if (composing() && !selectingTargets) {
            super.renderContent(g, x, y, w, h, tickDelta);
            drawChoice(g, x, y + pad(), tr("choose_targets"), audience() + " \u203a");
            int sendY = h - rowHeight() - pad();
            int sendWidth = sendWidth();
            PhoneText.drawLeftIn(g, font(), footerText(), x + pad(), y + sendY,
                    innerWidth() - sendWidth - pad(), rowHeight(), 0, colors().textSecondary(), Math.min(PhoneText.scale(0.8f), (rowHeight() - 2f) / font().lineHeight));
            ChatPage.drawGroupSendButton(g, font(), x + sendX(), y + sendY, sendWidth, rowHeight(),
                    idle() && composer.hasPendingTransfers());
            return;
        }
        if (selectingTargets) {
            drawChoice(g, x, y + pad(), audience(), tr("done"));
            search.bounds(pad(), pad() + rowHeight(), innerWidth(), search.preferredHeight(font()));
            search.render(g, x, y);
        } else {
            String state = details == null ? tr("refresh") : tr("state_" + details.state().name().toLowerCase(Locale.ROOT));
            drawRow(g, state, x, y + pad(), idle(), true);
        }
        int listTop = header();
        int listBottom = h - footer();
        if (listBottom > listTop) {
            g.enableScissor(x, y + listTop, x + w, y + listBottom);
            try {
                renderRows(g, x, y + listTop - scrollOffset());
            } finally {
                g.disableScissor();
            }
        }
        String info = feedback();
        if (selectingTargets && rows() == 1) info = tr("no_members");
        PhoneText.drawCenteredIn(g, font(), info, x + pad(), y + listBottom, innerWidth(), topBarLineHeight(),
                colors().textSecondary(), PhoneText.scale(1.0f));
    }

    private int sendWidth() {
        return Math.min(Math.max(1, innerWidth() / 2), Math.max(PhoneText.px(46), innerWidth() / 3));
    }

    private int sendX() { return width() - pad() - sendWidth(); }

    private String footerText() {
        String status = feedback();
        return status.isEmpty() ? caption : status;
    }

    private String feedback() { return pending == null ? feedback : GroupChatPage.tr("loading"); }

    private String audience() {
        return targets.isEmpty() ? tr("audience_all") : tr("audience_selected", targets.size());
    }

    private void drawChoice(GuiGraphics g, int x, int y, String label, String status) {
        PhoneShapes.fillRoundedRect(g, x + pad(), y, innerWidth(), rowHeight() - 1,
                PhoneText.px(CARD_RADIUS), colors().cardBg());
        float scale = Math.min(PhoneText.scale(0.85f), (rowHeight() - 2f) / font().lineHeight);
        int inset = 2 * pad();
        int available = Math.max(1, width() - 2 * inset);
        String right = PhoneText.truncate(font(), status, available / 2, scale);
        int rightWidth = PhoneText.width(font(), right, scale);
        int leftWidth = Math.max(1, available - rightWidth - pad());
        PhoneText.drawLeftIn(g, font(), PhoneText.truncate(font(), label, leftWidth, scale),
                x + inset, y, leftWidth, rowHeight(), 0, colors().textPrimary(), scale);
        PhoneText.drawCenteredIn(g, font(), right, x + width() - inset - rightWidth, y,
                rightWidth, rowHeight(), colors().textSecondary(), scale);
    }

    private void renderRows(GuiGraphics g, int x, int y) {
        if (selectingTargets) {
            drawChoice(g, x, y, tr("audience_all"), picked(targets.isEmpty()));
            y += rowHeight();
            for (Member member : matchingMembers()) {
                drawMember(g, x, y, member);
                y += rowHeight();
            }
        } else if (details != null) {
            for (var preview : details.previews()) {
                var item = BuiltInRegistries.ITEM.get(new ResourceLocation(preview.item()));
                drawChoice(g, x, y, item.getDescription().getString(), tr("stack", "", preview.count()).strip());
                y += rowHeight();
            }
            for (Member claimant : details.claimants()) {
                drawRow(g, tr("claim", name(claimant)), x, y, idle(), true);
                y += rowHeight();
            }
        }
    }

    private void drawMember(GuiGraphics g, int x, int y, Member member) {
        PhoneShapes.fillRoundedRect(g, x + pad(), y, innerWidth(), rowHeight() - 1,
                PhoneText.px(CARD_RADIUS), colors().cardBg());
        int inset = 2 * pad();
        int size = Math.max(1, Math.min(rowHeight() - 2, (width() - 2 * inset) / 5));
        int avatarX = x + inset;
        int iconY = y + (rowHeight() - size) / 2;
        var subject = new SpaceSubject(member.actor().kind() == Kind.PLAYER
                ? SpaceSubject.Kind.PLAYER : SpaceSubject.Kind.MAID, member.actor().id().toString());
        PhoneImages.withAvatarState(g, () -> SpaceDisplay.avatar(g, subject, avatarX, iconY, size, 0xFF655477));
        int checkX = x + width() - inset - size;
        boolean selected = targets.contains(member.actor());
        PhoneShapes.fillRoundedRect(g, checkX, iconY, size, size, 3,
                selected ? colors().textPrimary() : colors().textSecondary());
        float scale = Math.min(PhoneText.scale(0.85f), (rowHeight() - 2f) / font().lineHeight);
        PhoneText.drawCenteredIn(g, font(), picked(selected), checkX, y, size, rowHeight(), colors().cardBg(), scale);
        int nameX = avatarX + size + pad();
        PhoneText.drawLeftIn(g, font(), name(member), nameX, y, Math.max(1, checkX - pad() - nameX),
                rowHeight(), 0, colors().textPrimary(), scale);
    }

    private static String picked(boolean selected) { return selected ? "\u2713" : ""; }

    private static String name(Member member) {
        return tr(member.owner() == null ? "player_name" : "maid_name", member.name());
    }

    private void drawRow(GuiGraphics g, String text, int x, int y, boolean enabled, boolean control) {
        if (control) PhoneShapes.fillRoundedRect(g, x + pad(), y, innerWidth(), rowHeight() - 1, 3,
                enabled ? 0xFFDBEAFE : 0xFFE5E7EB);
        int color = control ? enabled ? 0xFF17365D : 0xFF545A63 : colors().textPrimary();
        int available = Math.max(1, innerWidth() - 2 * pad());
        float scale = Math.min(PhoneText.scale(1.0f), available / (float) Math.max(1, font().width(text)));
        PhoneText.drawLeftIn(g, font(), text, x + 2 * pad(), y, available, rowHeight(), 0, color, scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !idle()) return false;
        int h = contentViewHeight();
        if (x >= pad() && x < width() - pad() && y >= pad() && y < pad() + rowHeight()) {
            if (composing()) showTargets(!selectingTargets);
            else request(Operation.INSPECT, null);
            return true;
        }
        if (composing() && !selectingTargets) {
            if (y >= h - transferFooterHeight()) {
                if (x >= sendX() && x < width() - pad() && y >= h - rowHeight() - pad() && y < h - pad()
                        && composer.hasPendingTransfers()) request(Operation.SEND, null);
                return true;
            }
            boolean handled = super.onContentClick(x, y, button, action);
            dirty();
            return handled;
        }
        if (x < pad() || x >= width() - pad()) return false;
        if (selectingTargets && search.mousePressed(x, y, button)) return true;
        int index = GroupItemLayout.listIndex(x, y, width(), pad(), header(), h - footer(),
                scrollOffset(), rowHeight(), rows());
        if (index < 0) return false;
        if (selectingTargets) {
            if (index == 0) targets.clear();
            else {
                Actor target = matchingMembers().get(index - 1).actor();
                if (!targets.remove(target)) targets.add(target);
            }
        } else if (index >= details.previews().size()) {
            request(Operation.CLAIM, details.claimants().get(index - details.previews().size()).actor());
        }
        dirty();
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        if (composing() && !selectingTargets) return super.mouseScrolled(x, y, delta);
        if (y - contentTop() < header() || y - contentTop() >= contentViewHeight() - footer()) return false;
        if (maxScroll() <= 0) return false;
        setScrollOffset(scrollOffset() - (int) (delta * scrollSpeed()));
        dirty();
        return true;
    }
}
