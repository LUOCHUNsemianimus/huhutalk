package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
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
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class ConversationArchivePage extends PhonePage {
    private final Scope scope;
    private final Consumer<Quote> onQuote;
    private final String conversationName;
    private final boolean selectOriginal;
    private final ConversationTimeline timeline = new ConversationTimeline();
    private boolean opened;
    private final PhoneTextArea input = new PhoneTextArea().visibleLines(1)
            .maxLength(ConversationArchive.QUERY_LIMIT);
    private Page search = new Page(List.of(), 0);
    private Page history;
    private Read pending;
    private long timeout;
    private String focus;
    private Row held;
    private Status status = Status.OK;
    private int searchScroll;
    private String queried = "";
    private Layout layout;

    ConversationArchivePage(Scope scope, String conversationName, Consumer<Quote> onQuote) {
        this(scope, conversationName, onQuote, false);
    }

    static ConversationArchivePage findOriginal(Scope scope, String conversationName, Consumer<Quote> onQuote) {
        return new ConversationArchivePage(scope, conversationName, onQuote, true);
    }

    private ConversationArchivePage(Scope scope, String conversationName, Consumer<Quote> onQuote, boolean selectOriginal) {
        this.scope = scope;
        this.conversationName = conversationName;
        this.onQuote = onQuote;
        this.selectOriginal = selectOriginal;
    }

    static boolean available() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection, Read.TYPE.id())
                && NetworkRegistry.hasChannel(connection, Result.TYPE.id());
    }

    @Override public void onOpen() {
        input.placeholder(tr("query")).onCommit(value -> request(0, null));
        if (!opened) request(0, null);
        opened = true;
    }

    @Override public void onClose() {
        pending = null;
        timeline.clear();
        held = null;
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

    @Override protected String title() { return tr(selectOriginal ? "find_original" : history == null ? "title" : "position"); }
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
            int height = (lines.size() + 1) * lineHeight() + 2 * pad();
            bubbles.add(new Bubble(row, lines, top, height));
            top += height + pad();
        }
        layout = new Layout(shown, width(), textScale(), start, top, bubbles);
        return layout;
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int width, int height, float tick) {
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
        }
        String footer = pending != null || timeline.pending() ? tr("loading") : status != Status.OK ? tr(status.name().toLowerCase(java.util.Locale.ROOT))
                : history != null ? onQuote == null ? "" : tr("hold")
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
        if (y >= scrollY(pad()) && y < scrollY(pad()) + controlHeight()) {
            if (history != null) onBack();
            else if (!input.mousePressed(x, y, button)) request(0, null);
            return true;
        }
        if (history != null) return false;
        Row row = rowAt(x, y);
        if (row != null) {
            if (selectOriginal || !ConversationTimeline.available()) {
                request(0, row.id());
            } else if (timeline.request(scope, ConversationArchive.Direction.AROUND, row.sequence(), row.id(),
                    result -> openOriginal(row, result))) {
                status = Status.OK;
            }
            return true;
        }
        if (search.nextCursor() > 0 && y >= scrollY(layout().bottom())) {
            request(search.nextCursor(), null);
            return true;
        }
        return false;
    }

    @Override public boolean beginPrimaryHold(double x, double y) {
        held = history == null || onQuote == null ? null : rowAt(x, y - contentTop());
        return held != null;
    }

    @Override public boolean updatePrimaryHold(double x, double y, boolean threshold) {
        return held != null && held.equals(rowAt(x, y - contentTop()));
    }

    @Override public void endPrimaryHold(boolean cancelled, boolean longPress) {
        Row row = held;
        held = null;
        if (!cancelled && longPress && row != null) {
            PhoneOverlay.popPage();
            onQuote.accept(Quote.from(row));
        }
    }

    private void openOriginal(Row row, com.huhutalk.network.ConversationTimelinePayloads.Result result) {
        status = result.status();
        if (status != Status.OK) return;
        switch (result.data()) {
            case com.huhutalk.network.ConversationTimelinePayloads.GroupWindow window ->
                    PhoneOverlay.pushPage(GroupChatPage.openAt(window, row.id(), row.sequence()));
            case com.huhutalk.network.ConversationTimelinePayloads.PlayerWindow window -> {
                var page = new ChatPage(UUID.fromString(scope.id()), conversationName);
                page.openAt(row.id(), window);
                PhoneOverlay.pushPage(page);
            }
            case com.huhutalk.network.ConversationTimelinePayloads.MaidWindow window -> {
                var page = new ChatPage(scope.id(), conversationName);
                page.openAt(row.id(), window);
                PhoneOverlay.pushPage(page);
            }
            case null -> status = Status.ERROR;
        }
    }

    public static void receiveTimeline(com.huhutalk.network.ConversationTimelinePayloads.Result result) {
        switch (PhoneOverlay.getCurrentPage()) {
            case ConversationArchivePage page -> page.timeline.receive(result);
            case GroupTracePage page -> page.receiveTimeline(result);
            case GroupChatPage page -> page.receiveTimeline(result);
            case ChatPage page -> page.receiveTimeline(result);
            case null, default -> {}
        }
    }

    private Row rowAt(double x, double y) {
        if (x < pad() || x >= width() - pad() || y < 0 || y >= contentViewHeight()) return null;
        double logical = y + scrollOffset();
        for (Bubble bubble : layout().bubbles()) {
            if (logical >= bubble.top() && logical < bubble.top() + bubble.height()) return bubble.row();
        }
        return null;
    }

    private void request(long before, String destination) {
        if (pending != null || timeline.pending()) return;
        if (!available()) {
            status = Status.UNAVAILABLE;
            dirty();
            return;
        }
        if (before == 0 && destination == null) queried = input.value();
        pending = new Read(UUID.randomUUID(), scope, queried, before, destination);
        timeout = System.nanoTime() + 8_000_000_000L;
        status = Status.OK;
        PacketDistributor.sendToServer(pending);
        dirty();
    }

    public static void receive(Result result) {
        if (!(PhoneOverlay.getCurrentPage() instanceof ConversationArchivePage page) || page.pending == null
                || !page.pending.id().equals(result.id())) return;
        Read request = page.pending;
        page.pending = null;
        page.status = result.status();
        if (result.status() == Status.OK && request.target() != null) {
            page.searchScroll = page.scrollOffset();
            page.focus = request.target();
            page.history = result.page();
            for (Bubble bubble : page.layout().bubbles()) {
                if (bubble.row().id().equals(page.focus)) {
                    int offset = bubble.top() - Math.max(0, (page.contentViewHeight() - bubble.height()) / 2);
                    page.setScrollOffset(offset);
                    break;
                }
            }
        } else if (result.status() == Status.OK) {
            page.search = result.page();
            page.setScrollOffset(0);
        }
        dirty();
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (PhoneOverlay.getCurrentPage() instanceof ConversationArchivePage page) {
            page.timeline.pending();
            if (page.pending != null && System.nanoTime() >= page.timeout) {
                page.pending = null;
                page.status = Status.ERROR;
                dirty();
            }
        }
    }

    static String tr(String key) { return PhoneText.tr("gui.huhutalk.conversation_archive." + key); }
    private static void dirty() { PhoneOverlay.requestRedraw(); }

    private record Bubble(Row row, List<FormattedCharSequence> lines, int top, int height) {}
    private record Layout(Page page, int width, float scale, int top, int bottom, List<Bubble> bubbles) {}
}
