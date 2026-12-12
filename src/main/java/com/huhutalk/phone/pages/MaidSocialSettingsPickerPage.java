package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneRow;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.assist.AskAiMaidDirectory;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Contact;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;

final class MaidSocialSettingsPickerPage extends PhonePage {
    static final String TITLE_KEY = "gui.huhutalk.social.maid_picker_title";

    private final SocialSettingsPage.Session session = SocialSettingsPage.Session.current();
    private CompletableFuture<AskAiMaidDirectory.Result> pending;
    private boolean reloadOnReveal;
    private List<Contact> contacts = List.of();
    private String status = "unavailable";

    @Override protected String title() { return PhoneText.tr(TITLE_KEY); }
    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override public void onOpen() {
        if (!session.active(this)) return;
        reloadOnReveal = false;
        status = "loading";
        var read = AskAiMaidDirectory.read();
        pending = read;
        read.whenComplete((result, error) -> {
            if (pending != read || !session.active(this)) return;
            pending = null;
            status = error != null ? "no_receipt" : switch (result.outcome()) {
                case OK -> "maid_picker_empty";
                case EXPIRED -> "no_receipt";
                case THROTTLED, BUSY -> "maid_picker_busy";
                case INCOMPLETE -> "maid_picker_incomplete";
                default -> "unavailable";
            };
            if (error == null && result.outcome() == AskAiMaidDirectory.Outcome.OK) {
                contacts = result.contacts().stream().filter(maid -> !maid.stableId().isBlank())
                        .sorted(Comparator.comparing(Contact::name).thenComparing(Contact::stableId)).toList();
            }
            PhoneScreenTarget.markDirty();
        });
    }

    @Override public void onPhoneHidden() {
        onClose();
        reloadOnReveal = true;
    }

    @Override public void onClose() {
        reloadOnReveal = false;
        var read = pending;
        pending = null;
        if (read != null) read.cancel(false);
        contacts = List.of();
        status = "unavailable";
    }

    private boolean canRetry() {
        return pending == null && contacts.isEmpty() && !status.equals("maid_picker_empty");
    }

    private int rowHeight() { return PhoneText.px(24); }

    @Override protected int contentHeight() {
        return Math.max(PhoneText.px(72), contacts.size() * rowHeight());
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        int pad = PhoneText.px(6);
        boolean active = session.active(this);
        if (active && reloadOnReveal) onOpen();
        if (!active || contacts.isEmpty()) {
            var message = Component.literal(SocialSettingsPage.tr(active ? status : "unavailable"));
            int lineY = y + pad;
            for (var line : font().split(message, Math.max(1, (int) ((w - 2 * pad) / PhoneText.scale(1.0f))))) {
                PhoneText.draw(g, font(), line, x + pad, lineY, colors().textSecondary(), PhoneText.scale(1.0f));
                lineY += topBarLineHeight();
            }
            if (active && canRetry()) {
                PhoneRow.of(SocialSettingsPage.tr("refresh")).rowHeight(22).pad(6)
                        .background(colors().cardBg()).layout(font(), pad, h - rowHeight(), w - 2 * pad)
                        .render(g, x, y);
            }
            return;
        }
        for (int index = 0; index < contacts.size(); index++) {
            int top = scrollY(index * rowHeight());
            if (top + rowHeight() <= 0 || top >= h) continue;
            PhoneRow.of(contacts.get(index).name() + "  ›").rowHeight(22).pad(6)
                    .background(colors().cardBg())
                    .layout(font(), pad, top, w - 2 * pad).render(g, x, y);
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!session.active(this) || button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS
                || y < 0 || y >= contentViewHeight()) return false;
        int pad = PhoneText.px(6);
        if (canRetry() && hit(pad, contentViewHeight() - rowHeight(), width() - 2 * pad,
                PhoneText.px(22), x, y)) {
            onOpen();
            PhoneScreenTarget.markDirty();
            return true;
        }
        for (int index = 0; index < contacts.size(); index++) {
            if (hit(pad, scrollY(index * rowHeight()), width() - 2 * pad, PhoneText.px(22), x, y)) {
                var maid = contacts.get(index);
                PhoneOverlay.pushPage(new SocialSettingsPage(maid.stableId(), maid.name()));
                return true;
            }
        }
        return false;
    }
}
