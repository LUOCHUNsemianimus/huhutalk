package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.network.GroupVideoPayloads.Snapshot;
import com.huhutalk.network.GroupVideoPayloads.Transcript;
import java.util.ArrayList;
import java.util.List;
import com.huhutalk.network.GroupVideoPayloads.Status;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

final class GroupVideoRosterPage extends PhonePage {
    private final UUID group;
    private final UUID call;
    private final PhoneTextInput text;
    private long quote;

    GroupVideoRosterPage(UUID group) {
        this.group = group;
        var state = GroupVideoClient.state(group);
        call = state == null ? null : state.call();
        text = new PhoneTextInput().maxLength(Transcript.MAX_TEXT)
                .placeholder(PhoneText.tr("gui.huhutalk.group_video.text_input"))
                .onCommit(value -> {
                    if (currentCall(GroupVideoClient.state(group))) GroupVideoClient.submitText(group, value, quote);
                    quote = 0;
                    textValueClear();
                });
    }

    private void textValueClear() {
        text.value("");
    }

    @Override protected String title() {
        var state = GroupVideoClient.state(group);
        return PhoneText.tr("gui.huhutalk.group_video.participants", state == null ? 0 : state.members().size());
    }

    private List<Member> rows(Snapshot state) {
        var roster = new ArrayList<>(state.members());
        for (var maid : state.ownedMaids()) {
            if (roster.stream().noneMatch(member -> member.actor().equals(maid.actor()))) roster.add(maid);
        }
        return roster;
    }

    @Override protected int contentHeight() {
        var state = GroupVideoClient.state(group);
        return state == null ? 0 : (1 + rows(state).size() + GroupVideoClient.visibleLines(group).size()) * rowHeight();
    }

    private boolean currentCall(Snapshot state) {
        return call != null && state != null && call.equals(state.call()) && state.status() == Status.JOINED;
    }

    private int rowHeight() { return PhoneText.px(32); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
        var state = GroupVideoClient.state(group);
        if (!currentCall(state)) return;
        int row = rowHeight(), pad = PhoneText.px(6);
        int button = Math.max(pad, width / 3);
        float scale = PhoneText.scale(0.9F);
        text.bounds(pad, -scrollOffset(), width - 2 * pad, row);
        text.render(graphics, x, y);
        var entries = rows(state);
        for (int i = 0; i < entries.size(); i++) {
            var maid = entries.get(i);
            boolean owned = state.ownedMaids().stream().anyMatch(member -> member.actor().equals(maid.actor()));
            int labelWidth = width - (owned ? button + 3 * pad : 2 * pad);
            int top = y + (i + 1) * row - scrollOffset();
            var label = PhoneText.truncate(font(), maid.name(), Math.max(1, labelWidth), scale);
            PhoneText.drawCenteredIn(graphics, font(), label, x + pad, top, labelWidth, row,
                    0xFFFFFFFF, scale);
            if (!owned) continue;
            int bx = x + width - button - pad;
            PhoneShapes.fillRoundedRect(graphics, bx, top + pad, button, row - 2 * pad, pad, 0xFF34343F);
            boolean joined = state.members().stream().anyMatch(member -> member.actor().equals(maid.actor()));
            var player = net.minecraft.client.Minecraft.getInstance().player;
            boolean host = player != null && player.getUUID().equals(state.host());
            String key = joined ? "leave" : host ? "invite_member" : "join";
            String action = PhoneText.truncate(font(), PhoneText.tr("gui.huhutalk.group_video." + key),
                    Math.max(1, button - pad), scale);
            PhoneText.drawCenteredIn(graphics, font(), action, bx, top, button, row, 0xFFFFFFFF, scale);
        }
        var lines = GroupVideoClient.visibleLines(group);
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            int top = y + (entries.size() + i + 1) * row - scrollOffset();
            String label = PhoneText.tr("gui.huhutalk.group_video.quote_line", line.sequence(), line.text());
            PhoneText.drawCenteredIn(graphics, font(), PhoneText.truncate(font(), label, width - 2 * pad, scale),
                    x + pad, top, width - 2 * pad, row, quote == line.sequence() ? 0xFF8AD7FF : 0xFFFFFFFF, scale);
        }
    }

    @Override protected int pageBackground() { return 0xFF111116; }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        var state = GroupVideoClient.state(group);
        if (!currentCall(state)) return false;
        int pad = PhoneText.px(6);
        int row = rowHeight(), index = (int) (y + scrollOffset()) / row - 1;
        if (index == -1 && x >= pad && x < width() - pad) {
            text.startEditing();
            return true;
        }
        int rowY = (int) (y + scrollOffset()) % row;
        var entries = rows(state);
        if (index >= entries.size()) {
            var lines = GroupVideoClient.visibleLines(group);
            int line = index - entries.size();
            if (line >= lines.size()) return false;
            long sequence = lines.get(line).sequence();
            quote = quote == sequence ? 0 : sequence;
            return true;
        }
        if (x < width() - width() / 3 - pad || x >= width() - pad || rowY < pad || rowY >= row - pad
                || index < 0 || index >= entries.size()) return false;
        var maid = entries.get(index);
        if (state.ownedMaids().stream().noneMatch(member -> member.actor().equals(maid.actor()))) return false;
        boolean joined = state.members().stream().anyMatch(member -> member.actor().equals(maid.actor()));
        GroupVideoClient.manageMaid(group, maid.actor().id(), !joined);
        return true;
    }
}
