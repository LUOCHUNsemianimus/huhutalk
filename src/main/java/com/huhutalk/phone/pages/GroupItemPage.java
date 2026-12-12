package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupItemPayloads;
import com.huhutalk.network.GroupItemPayloads.Operation;
import com.huhutalk.network.GroupItemPayloads.Result;
import com.huhutalk.network.GroupItemPayloads.TransferRequest;
import com.huhutalk.network.GroupItemPayloads.TransferResult;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

public final class GroupItemPage extends PhonePage {
    private record Row(String text, ItemStack icon, Runnable action) {}

    private final Group group;
    private final UUID attachment;
    private final String caption;
    private final Runnable onSent;
    private final net.minecraft.client.multiplayer.ClientPacketListener connection = Minecraft.getInstance().getConnection();
    private final LinkedHashSet<Integer> slots = new LinkedHashSet<>();
    private final LinkedHashSet<Actor> targets = new LinkedHashSet<>();
    private List<Row> rows = List.of();
    private boolean choosingTargets;
    private TransferRequest pending;
    private TransferRequest retry;
    private TransferResult details;
    private String feedback = "";
    private long deadline;

    static GroupItemPage send(Group group, String caption, Runnable onSent) {
        return new GroupItemPage(group, null, caption, onSent);
    }

    static GroupItemPage inspect(Group group, UUID attachment) {
        return new GroupItemPage(group, attachment, "", null);
    }

    private GroupItemPage(Group group, UUID attachment, String caption, Runnable onSent) {
        this.group = group;
        this.attachment = attachment;
        this.caption = caption;
        this.onSent = onSent;
    }

    private static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.group_chat.items." + key, args);
    }

    private boolean composing() { return attachment == null; }

    private boolean connected() {
        return connection != null && Minecraft.getInstance().getConnection() == connection
                && connection.getConnection().isConnected();
    }

    @Override public void onOpen() {
        if (!composing()) request(Operation.INSPECT, null);
        refreshRows();
    }

    @Override protected String title() {
        return tr(choosingTargets ? "choose_targets" : composing() ? "send_title" : "title");
    }

    private final PhoneList<Row> list = new PhoneList<>() {
        @Override protected List<Row> items() { return rows; }
        @Override protected int itemHeight() { return rowHeight(); }

        @Override protected void renderItem(GuiGraphics graphics, int index, Row row, int x, int y,
                                            int w, int h, boolean hovered) {
            if (row.action() != null) graphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, colors().cardBg());
            int inset = PhoneText.px(5);
            if (!row.icon().isEmpty()) {
                graphics.renderItem(row.icon(), x + inset, y + (h - 16) / 2);
                inset += 19;
            }
            float scale = PhoneText.scale(0.8f);
            String text = PhoneText.truncate(font(), row.text(), w - inset - 2, scale);
            PhoneText.drawLeftIn(graphics, font(), text, x, y, w, h, inset, colors().textPrimary(), scale);
        }

        @Override protected void onItemClick(int index, Row row) {
            if (pending != null || row.action() == null) return;
            row.action().run();
            refreshRows();
            PhoneOverlay.requestRedraw();
        }
    };

    private int rowHeight() { return Math.max(20, PhoneText.px(24)); }

    private void refreshRows() {
        var next = new ArrayList<Row>();
        if (choosingTargets) {
            next.add(new Row((targets.isEmpty() ? "✓ " : "") + tr("audience_all"), ItemStack.EMPTY, targets::clear));
            for (MemberView member : recipients()) {
                String text = (targets.contains(member.actor()) ? "✓ " : "") + member.label();
                next.add(new Row(text, ItemStack.EMPTY, () -> {
                    if (!targets.remove(member.actor())) targets.add(member.actor());
                }));
            }
        } else if (composing()) {
            var player = Minecraft.getInstance().player;
            if (player != null) {
                for (int i = 0; i < player.getInventory().items.size(); i++) {
                    ItemStack stack = player.getInventory().getItem(i).copy();
                    if (stack.isEmpty()) continue;
                    int slot = i;
                    String text = tr("stack", stack.getHoverName().getString(), stack.getCount());
                    next.add(new Row((slots.contains(slot) ? "✓ " : "") + text, stack, () -> {
                        if (!slots.remove(slot) && slots.size() < GroupItemPayloads.MAX_STACKS) slots.add(slot);
                    }));
                }
            }
            if (next.isEmpty()) next.add(new Row(tr("empty_inventory"), ItemStack.EMPTY, null));
        } else if (details != null) {
            for (var preview : details.previews()) {
                var item = BuiltInRegistries.ITEM.get(new ResourceLocation(preview.item()));
                next.add(new Row(tr("stack", item.getDescription().getString(), preview.count()),
                        new ItemStack(item), null));
            }
            for (var claimant : details.claimants()) {
                next.add(new Row(tr("claim", claimant.name()), ItemStack.EMPTY,
                        () -> request(Operation.CLAIM, claimant.actor())));
            }
        }
        rows = next;
        list.invalidateLayout();
    }

    private record MemberView(Actor actor, String label) {}

    private List<MemberView> recipients() {
        return group.members().stream().map(member -> new MemberView(member.actor(),
                tr(member.owner() == null ? "player_name" : "maid_name", member.name()))).toList();
    }

    private void request(Operation op, Actor claimant) {
        if (pending != null || !connected()) return;
        var slotList = List.copyOf(slots);
        var targetList = List.copyOf(targets);
        if (op == Operation.SEND && slotList.isEmpty()) return;
        if (op == Operation.SEND && retry != null && retry.slots().equals(slotList)
                && retry.targets().equals(targetList)) {
            pending = retry;
        } else {
            pending = new TransferRequest(UUID.randomUUID(), group.id(), op, attachment, caption,
                    slotList, targetList, claimant);
            if (op == Operation.SEND) retry = pending;
        }
        deadline = System.nanoTime() + 8_000_000_000L;
        feedback = "";
        PacketDistributor.sendToServer(pending);
    }

    public static void receive(TransferResult result, Player player) {
        if (player != Minecraft.getInstance().player
                || !(PhoneOverlay.getCurrentPage() instanceof GroupItemPage page)
                || !page.connected() || page.pending == null || !page.pending.request().equals(result.request())
                || !page.group.id().equals(result.group())) return;
        var operation = page.pending.operation();
        page.pending = null;
        if (operation == Operation.SEND && result.result() == Result.OK) {
            page.onSent.run();
            PhoneOverlay.popPage();
            return;
        }
        if (result.result() != Result.ERROR && result.result() != Result.BUSY) page.retry = null;
        if (result.state() != null) page.details = result;
        else if (operation == Operation.INSPECT || result.result() == Result.DENIED) page.details = null;
        page.feedback = result.result() == Result.OK ? ""
                : tr("result_" + result.result().name().toLowerCase(Locale.ROOT));
        page.refreshRows();
        PhoneOverlay.requestRedraw();
    }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        if (pending != null && System.nanoTime() - deadline >= 0) {
            pending = null;
            feedback = GroupChatPage.label("timeout");
        }
        int row = rowHeight();
        int footer = h - row;
        list.setViewport(0, row, w, Math.max(0, footer - row));
        list.render(graphics, x, y);
        String header = composing() ? targets.isEmpty() ? tr("audience_all") : tr(targets.stream().allMatch(actor -> actor.kind() == com.huhutalk.common.chat.GroupChat.Kind.MAID)
                        ? "audience_split" : "audience_selected", targets.size())
                : details == null ? tr("refresh") : tr("state_" + details.state().name().toLowerCase(Locale.ROOT));
        button(graphics, header, x, y, w);
        if (pending != null || !feedback.isEmpty()) {
            String status = pending != null ? GroupChatPage.label("loading") : feedback;
            PhoneText.drawCenteredIn(graphics, font(), PhoneText.truncate(font(), status, w - 4, PhoneText.scale(0.75f)),
                    x, y + footer - row, w, row, colors().textPrimary(), PhoneText.scale(0.75f));
        }
        if (composing()) button(graphics, choosingTargets ? tr("done") : tr("send", slots.size()), x, y + footer, w);
    }

    private void button(GuiGraphics graphics, String text, int x, int y, int w) {
        graphics.fill(x + 1, y + 1, x + w - 1, y + rowHeight() - 1, colors().cardBg());
        float scale = PhoneText.scale(0.84f);
        PhoneText.drawCenteredIn(graphics, font(), PhoneText.truncate(font(), text, w - 4, scale),
                x, y, w, rowHeight(), colors().accent(), scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || pending != null) return false;
        if (y < rowHeight() || composing() && choosingTargets && y >= contentViewHeight() - rowHeight()) {
            if (composing()) {
                choosingTargets = !choosingTargets;
                list.setScrollOffset(0);
                refreshRows();
            } else {
                request(Operation.INSPECT, null);
            }
            return true;
        }
        if (composing() && y >= contentViewHeight() - rowHeight()) {
            request(Operation.SEND, null);
            return true;
        }
        return list.mouseClicked(x, y, button, action);
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        return y >= contentTop() && list.mouseScrolled(delta);
    }
}
