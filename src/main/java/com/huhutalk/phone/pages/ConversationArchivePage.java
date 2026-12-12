package com.huhutalk.phone.pages;

import com.huhutalk.client.ConversationTimelineClient;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Page;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.ConversationArchive.Row;
import com.huhutalk.common.chat.ConversationArchive.Scope;
import com.huhutalk.network.ConversationArchivePayloads.Read;
import com.huhutalk.network.ConversationArchivePayloads.Result;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

// Adapted from HuhuTalk NeoForge 57cad05a3006612f51f9fc778e9b88cb1482deef (Apache-2.0).
@Mod.EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class ConversationArchivePage extends PhonePage {
    private final Scope scope;
    private final Consumer<Quote> onQuote;
    private final String conversationName;
    private final ConversationTimeline timeline = new ConversationTimeline();
    private boolean opened;
    private final PhoneTextArea input = new PhoneTextArea().visibleLines(1)
            .maxLength(ConversationArchive.QUERY_LIMIT);
    private Page search = new Page(List.of(), 0);
    private Page history;
    private Read pending;
    private long timeout;
    private String focus;
    private Object connection;
    private Status status = Status.OK;
    private int searchScroll;
    private String queried = "";
    private Layout layout;

    ConversationArchivePage(Scope scope, String conversationName, Consumer<Quote> onQuote) {
        this.scope = scope;
        this.conversationName = conversationName;
        this.onQuote = onQuote;
    }

    static boolean available() {
        return ConversationTimeline.available();
    }

    @Override public void onOpen() {
        input.placeholder(tr("query")).onCommit(value -> request(0, null));
        if (connection != Minecraft.getInstance().getConnection()) {
            connection = Minecraft.getInstance().getConnection();
            search = new Page(List.of(), 0);
            history = null;
            focus = null;
            opened = false;
        }
        if (!opened) request(0, null);
        opened = true;
    }

    @Override public void onClose() {
        pending = null;
        timeline.clear();

    }

    @Override protected void onBack() {
        if (history == null) {
            super.onBack();
            return;
        }
        history = null;
        focus = null;
        setScrollOffset(searchScroll);
        dirty();
    }

    @Override protected String title() { return tr(history == null ? "title" : "position"); }
    @Override protected int contentHeight() { return layout().bottom() + controlHeight(); }

    private int pad() { return PhoneText.px(5); }
    private int controlHeight() { return input.preferredHeight(font()); }
    private float textScale() { return PhoneText.scale(0.85f); }
    private int lineHeight() { return PhoneText.height(font(), textScale()) + 1; }

    private Layout layout() {
        Page shown = history == null ? search : history;
        int top = pad() + controlHeight() + pad();
        if (layout != null && layout.page() == shown && layout.width() == width()
                && layout.scale() == textScale() && layout.top() == top) return layout;
        var bubbles = new ArrayList<Bubble>();
        int wrap = Math.max(1, (int) ((width() - pad() * 4) / textScale()));
        int start = top;
        for (Row row : shown.rows()) {
            String body = history == null ? ConversationArchive.excerpt(row.text(), 160) : row.text();
            var lines = font().split(Component.literal(body), wrap);
            int height = (lines.size() + 1) * lineHeight() + 3 * pad() + controlHeight();
            bubbles.add(new Bubble(row, lines, top, height));
            top += height + pad();
        }
        if (scope.kind() == ConversationArchive.Kind.MAID) top += controlHeight() + pad();
        layout = new Layout(shown, width(), textScale(), start, top, bubbles);
        return layout;
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int width, int height, float tick) {
        tick();
        if (!active()) {
            if (PhoneOverlay.getCurrentPage() == this) button(g, tr("unavailable"), x + pad(), y + pad(), width - 2 * pad());
            return;
        }
        int buttonWidth = Math.max(1, width / 3);
        if (history == null) {
            input.bounds(pad(), scrollY(pad()), width - buttonWidth - 3 * pad(), controlHeight());
            input.render(g, x, y);
            button(g, tr("search"), x + width - buttonWidth - pad(), y + scrollY(pad()), buttonWidth);
        } else {
            button(g, tr("results"), x + pad(), y + scrollY(pad()), width - 2 * pad());
        }
        for (Bubble bubble : layout().bubbles()) {
            int top = scrollY(bubble.top());
            if (top + bubble.height() <= 0 || top >= height) continue;
            boolean focused = bubble.row().id().equals(focus);
            PhoneShapes.fillRoundedRect(g, x + pad(), y + top, width - 2 * pad(), bubble.height(), pad(),
                    focused ? 0xFFFFD98C : colors().pageBgList());
            int lineY = y + top + pad();
            int left = x + 2 * pad();
            int primary = focused ? 0xFF402C16 : colors().textPrimary();
            String author = PhoneText.truncate(font(), bubble.row().author(), width - 4 * pad(), textScale());
            PhoneText.draw(g, font(), author, left, lineY, primary, textScale());
            for (var line : bubble.lines()) {
                lineY += lineHeight();
                PhoneText.draw(g, font(), line, left, lineY, primary, textScale());
            }
            int actionY = y + top + bubble.height() - controlHeight() - pad();
            int actionWidth = (width - 4 * pad()) / 2;
            button(g, tr(history == null ? "original" : "live"), left, actionY, actionWidth);
            if (onQuote != null) button(g, tr("quote"), left + actionWidth, actionY, actionWidth);
        }
        if (scope.kind() == ConversationArchive.Kind.MAID) {
            button(g, PhoneText.tr("gui.huhutalk.maid_info.action.archive"), x + pad(),
                    y + scrollY(layout().bottom() - controlHeight() - pad()), width - 2 * pad());
        }
        String footer = pending != null || timeline.pending() ? tr("loading") : status != Status.OK ? tr(status.name().toLowerCase(java.util.Locale.ROOT))
                : history != null ? tr("archived_text")
                : search.nextCursor() > 0 ? tr("older") : search.rows().isEmpty() ? tr("empty") : "";
        if (!footer.isEmpty()) button(g, footer, x + pad(), y + scrollY(layout().bottom()), width - 2 * pad());
    }

    private void button(GuiGraphics g, String label, int x, int y, int width) {
        PhoneShapes.fillRoundedRect(g, x, y, width, controlHeight(), pad(), colors().pageBgList());
        PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), label, width - 2 * pad(), textScale()),
                x, y, width, controlHeight(), colors().textPrimary(), textScale());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (!active()) return true;
        if (y >= scrollY(pad()) && y < scrollY(pad()) + controlHeight()) {
            if (history != null) onBack();
            else if (!input.mousePressed(x, y, button)) request(0, null);
            return true;
        }
        if (!active() || pending != null || timeline.pending()) return true;
        Row row = rowAt(x, y);
        if (row != null) {
            if (x >= width() / 2.0 && onQuote != null) request(0, row.id(), true);
            else if (x < width() / 2.0) {
                if (history == null) request(0, row.id());
                else openLive(row);
            }
            return true;
        }
        int bottom = scrollY(layout().bottom());
        if (scope.kind() == ConversationArchive.Kind.MAID && y >= bottom - controlHeight() - pad()
                && y < bottom - pad()) {
            PhoneOverlay.pushPage(new ArchiveHistoryPage(scope.id(), conversationName));
            return true;
        }
        if (history == null && search.nextCursor() > 0 && y >= bottom && y < bottom + controlHeight()) {
            request(search.nextCursor(), null);
            return true;
        }
        return false;
    }

    private void openLive(Row row) {
        timeline.request(scope, ConversationArchive.Direction.AROUND, row.sequence(), row.id(), result -> {
            if (!active()) return;
            status = result.status();
            if (status != Status.OK) {
                if (status == Status.UNAVAILABLE) clearRows();
                return;
            }
            if (result.data() instanceof com.huhutalk.network.ConversationTimelinePayloads.GroupWindow window
                    && scope.id().equals(window.group().id().toString())) {
                PhoneOverlay.pushPage(GroupChatPage.openAt(window.group(), row));
            } else if (scope.kind() == ConversationArchive.Kind.PLAYER
                    && result.data() instanceof com.huhutalk.network.ConversationTimelinePayloads.PlayerWindow) {
                var page = new ChatPage(UUID.fromString(scope.id()), conversationName);
                page.openAt(row.id(), row.sequence());
                PhoneOverlay.pushPage(page);
            } else if (scope.kind() == ConversationArchive.Kind.MAID
                    && result.data() instanceof com.huhutalk.network.ConversationTimelinePayloads.MaidWindow) {
                var page = new ChatPage(scope.id(), conversationName);
                page.openAt(row.id(), row.sequence());
                PhoneOverlay.pushPage(page);
            } else {
                status = Status.UNAVAILABLE;
            }
        });
    }

    private Row rowAt(double x, double y) {
        if (x < pad() || x >= width() - pad() || y < 0 || y >= contentViewHeight()) return null;
        double logical = y + scrollOffset();
        for (Bubble bubble : layout().bubbles()) {
            if (logical >= bubble.top() + bubble.height() - controlHeight() - pad()
                    && logical < bubble.top() + bubble.height() - pad()) return bubble.row();
        }
        return null;
    }

    private boolean active() {
        return PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this
                && connection == Minecraft.getInstance().getConnection() && available();
    }

    private void request(long before, String destination) {
        request(before, destination, false);
    }

    private void request(long before, String destination, boolean quote) {
        if (pending != null || timeline.pending()) return;
        if (!active()) {
            status = Status.UNAVAILABLE;
            dirty();
            return;
        }
        if (before == 0 && destination == null) queried = input.value();
        Read request = new Read(UUID.randomUUID(), scope, queried, before, destination);
        pending = request;
        timeout = System.nanoTime() + 8_000_000_000L;
        status = Status.OK;
        if (!ConversationTimelineClient.read(request, result -> receive(request, result, quote))) {
            pending = null;
            status = Status.UNAVAILABLE;
        }
        dirty();
    }

    static Row approvedTarget(Read request, Result result) {
        if (result.status() != Status.OK || !request.id().equals(result.id()) || request.target() == null) return null;
        return result.page().rows().stream().filter(row -> request.target().equals(row.id())).findFirst().orElse(null);
    }

    private void receive(Read request, Result result, boolean quote) {
        if (!active() || pending != request || !request.id().equals(result.id())) return;
        pending = null;
        status = result.status();
        if (status == Status.OK && request.target() != null) {
            Row target = approvedTarget(request, result);
            if (target == null) {
                status = Status.UNAVAILABLE;
                clearRows();
            } else if (quote) {
                onQuote.accept(Quote.from(target));
            } else {
                searchScroll = scrollOffset();
                focus = target.id();
                history = result.page();
                for (Bubble bubble : layout().bubbles()) {
                    if (bubble.row().id().equals(focus)) {
                        setScrollOffset(bubble.top() - Math.max(0, (contentViewHeight() - bubble.height()) / 2));
                        break;
                    }
                }
            }
        } else if (status == Status.OK) {
            search = result.page();
            setScrollOffset(0);
        } else if (status == Status.UNAVAILABLE) {
            clearRows();
        }
        dirty();
    }

    private void clearRows() {
        history = null;
        focus = null;
        search = new Page(List.of(), 0);
        setScrollOffset(0);
    }

    private void tick() {
        if (PhoneOverlay.getCurrentPage() != this) return;
        timeline.tick();
        if (pending != null && System.nanoTime() - timeout >= 0) {
            pending = null;
            status = Status.ERROR;
            dirty();
        }
    }

    static String tr(String key) { return PhoneText.tr("gui.huhutalk.conversation_archive." + key); }
    private static void dirty() { PhoneOverlay.requestRedraw(); }

    private record Bubble(Row row, List<FormattedCharSequence> lines, int top, int height) {}
    private record Layout(Page page, int width, float scale, int top, int bottom, List<Bubble> bubbles) {}
}
