package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.*;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Player identity is explicit and never used as a maid cache key. */
public final class PlayerChatPage extends PhonePage {
    private final UUID peer;
    private final String name;
    private boolean edited;
    private final PhoneTextArea input = new PhoneTextArea().maxLength(2048).visibleLines(2)
            .onCommit(this::commitDraft);
    private final PhoneTextEditable editor = new PhoneTextEditable() {
        public String value() { return input.value(); }
        public int maxLengthValue() { return input.maxLengthValue(); }
        public boolean focused() { return input.focused(); }
        public void beginEdit() { edited = false; input.beginEdit(); }
        public void updateEditingText(String value, int cursor) {
            if (!input.value().equals(value)) edited = true;
            input.updateEditingText(value, cursor);
        }
        public void endEdit(boolean commit) { input.endEdit(commit); }
    };
    private List<PlayerTextMessage> rows = List.of();
    private int lastCount = -1, inputTop, sendX, sendY, sendWidth, sendHeight;
    private final PhoneList<PlayerTextMessage> list = new PhoneList<>() {
        protected List<PlayerTextMessage> items() { return rows; }
        protected int itemHeight() { return 20; }
        protected int itemHeight(int i) { return Math.max(20, font().split(Component.literal(rows.get(i).text()), Math.max(1, width() - 20)).size() * font().lineHeight + 8); }
        protected void renderItem(GuiGraphics g, int i, PlayerTextMessage m, int x, int y, int w, int h, boolean hovered) {
            boolean mine = Minecraft.getInstance().player != null && m.sender().equals(Minecraft.getInstance().player.getUUID());
            int color = mine ? colors().accent() : colors().cardBg();
            g.fill(x + (mine ? 12 : 2), y + 2, x + w - (mine ? 2 : 12), y + h - 2, color);
            int line = 0;
            for (var text : font().split(Component.literal(m.text()), Math.max(1, w - 20))) g.drawString(font(), text, x + (mine ? 16 : 6), y + 4 + line++ * font().lineHeight, colors().textPrimary(), false);
        }
        protected int separatorColor() { return 0; }
    };
    private void commitDraft(String value) { if (edited) PlayerConversationClient.draft(peer, value); }
    public PlayerChatPage(UUID peer, String displayName) { this.peer = java.util.Objects.requireNonNull(peer); this.name = java.util.Objects.requireNonNull(displayName); }
    protected String title() { return name; }
    public void onOpen() { PlayerConversationClient.open(peer, name); input.value(PlayerConversationClient.draft(peer)); }
    public void onClose() { input.endEdit(false); PlayerConversationClient.close(peer); }
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        if (!input.focused() && !input.value().equals(PlayerConversationClient.draft(peer))) input.value(PlayerConversationClient.draft(peer));
        rows = PlayerConversationClient.messages(peer);
        list.invalidateLayout();
        int ih = input.preferredHeight(font()); inputTop = Math.max(0, h - ih - 22);
        list.setViewport(0, 0, w, inputTop);
        if (rows.size() != lastCount) { list.setScrollOffset(list.maxScroll()); lastCount = rows.size(); }
        list.render(g, x, y);
        input.placeholder(Component.translatable("gui.huhutalk.player_chat.placeholder").getString());
        input.bounds(2, inputTop, w - 4, ih); input.render(g, x, y);
        String key = PlayerConversationClient.error(peer);
        if (key.isEmpty() && PlayerConversationClient.sendState(peer) == PlayerConversationClient.SendState.SENDING) key = "gui.huhutalk.player_chat.sending";
        if (!key.isEmpty()) g.drawString(font(), Component.translatable(key), x + 3, y + h - 18, colors().textPrimary(), false);
        Component sendLabel = Component.translatable("gui.huhutalk.player_chat.send");
        sendWidth = font().width(sendLabel); sendHeight = font().lineHeight;
        sendX = w - 35; sendY = h - 10;
        g.drawString(font(), sendLabel, x + sendX, y + sendY, colors().textPrimary(), false);
    }
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (input.hit(x, y)) {
            input.value(PlayerConversationClient.draft(peer));
            Minecraft.getInstance().setScreen(new PhoneTextCaptureScreen(editor)); return true;
        }
        if (x >= sendX && x < sendX + sendWidth && y >= sendY && y < sendY + sendHeight) { PlayerConversationClient.send(peer); return true; }
        return list.mouseClicked(x, y, button, action);
    }
    public boolean mouseScrolled(double x, double y, double delta) { return list.mouseScrolled(delta); }
}
