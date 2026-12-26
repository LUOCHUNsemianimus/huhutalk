package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupDiagnosticPayloads.Result;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;
import org.lwjgl.glfw.GLFW;

import static com.huhutalk.phone.pages.GroupDiagnostics.tr;
import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

final class GroupDiagnosticPage extends PhonePage {
    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }

    private final Group selected;
    private final Session session = Session.current();
    private GroupDiagnostics diagnosis;

    GroupDiagnosticPage(Group selected) {
        this.selected = selected;
    }

    @Override public void onOpen() { refresh(); }
    @Override public void onClose() { diagnosis = null; }
    @Override protected String title() { return tr("title"); }
    @Override protected int contentHeight() { return layout().totalHeight(); }

    private void refresh() {
        if (session == null || !session.equals(Session.current())) return;
        diagnosis = new GroupDiagnostics(selected.id());
        diagnosis.read();
        PhoneOverlay.requestRedraw();
    }

    void accept(Result result, Player player) {
        if (diagnosis != null) diagnosis.accept(result, player);
    }

    private Layout layout() {
        var rows = new ArrayList<Row>();
        boolean live = session != null && session.equals(Session.current());
        var snapshot = live && diagnosis != null ? diagnosis.data() : null;
        if (snapshot != null) {
            rows.add(text(tr("count", snapshot.players())));
            for (String fact : GroupDiagnostics.facts(snapshot)) rows.add(note(tr(fact)));
            if (com.huhutalk.client.chat.GroupDialoguePaymentClient.available(session.connection())
                    && com.huhutalk.client.chat.GroupDialoguePaymentClient.secure(session.connection())) {
                rows.add(nav(GroupDialoguePaymentPage.tr(snapshot.players() == 1 ? "personal" : "sponsor"),
                        () -> GroupPlanPage.openPayment(selected, snapshot.funding())));
            }
            if (!snapshot.worldBudget() || !snapshot.events()) {
                rows.add(nav(tr("world_settings"), () -> PhoneOverlay.pushPage(
                        new SocialSettingsPage(SocialSettingsPage.Scope.WORLD))));
            }
            rows.add(formButton(tr("explain"),
                    () -> PhoneOverlay.pushPage(AskAiPage.forGroup(selected, tr("question"))), false));
            if (GroupDiagnostics.opening(snapshot).equals("waiting")) {
                rows.add(note(tr("seconds", snapshot.seconds())));
            }
        } else {
            rows.add(note(live && diagnosis != null ? diagnosis.summary() : tr("unavailable")));
        }
        if (live) {
            if (GroupDiagnostics.supported(session) && (diagnosis == null || !diagnosis.waiting())) {
                rows.add(formButton(tr("refresh"), this::refresh, false));
            }
            rows.add(nav(GroupTracePage.tr("title"), () -> PhoneOverlay.pushPage(new GroupTracePage(selected.id(), selected))));
            rows.add(nav(GroupRepairPage.tr("title"), () -> PhoneOverlay.pushPage(new GroupRepairPage(selected.id(), selected, null))));
        }
        return groupLayout(font(), width(), scrollOffset(), List.of(group(selected.name(), rows, List.of())));
    }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float tick) {
        if (diagnosis != null && diagnosis.waiting() && diagnosis.expired()) diagnosis.timeout();
        SpaceSettingsLayout.render(graphics, font(), layout(), x, y, colors());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        for (var row : layout().rows()) {
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                return true;
            }
        }
        return false;
    }
}
