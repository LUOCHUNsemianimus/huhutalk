package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.FormattedCharSequence;

/** Render-thread scope. Preserve Minecraft advances, wrapping and widget hit boxes. */
public final class ModernSettingsText {
    private ModernSettingsText() {}
    private static boolean active;
    public static boolean enter(PhonePage page) {
        boolean previous = active;
        active = ChatPage.modern() && (page instanceof SettingsAppPage
                || page instanceof SettingsGuidePage
                || page instanceof SettingsPage
                || page instanceof GroupDialoguePaymentPage
                || page instanceof GroupMediaOutletPage
                || page instanceof GroupOutingPage
                || page instanceof GroupSchedulingPage
                || page instanceof GroupDiagnosticPage
                || page instanceof GroupSchedulingHomePage
                || page instanceof GroupPlanPage
                || page instanceof GroupBudgetPage
                || page instanceof GroupRepairPage
                || page instanceof GroupTracePage
                || page instanceof GroupChatPage group && group.settingsText()
                || page instanceof MaidInfoPage
                || page instanceof ContactSettingsPage
                || page instanceof AskAiPage
                || page instanceof AskAiUpdates
                || page instanceof DisplayRenderSettingsPage
                || page instanceof SpaceTimelinePage
                || page instanceof SpacePostPage
                || page instanceof ComposePostPage
                || page instanceof FeedPage
                || page instanceof DemoRoleFeedPage
                || page instanceof SpaceInteractionTimingPage
                || page instanceof VoiceSettingsPageBase
                || page instanceof VisionModelSettingsPage
                || page instanceof SocialSettingsPage
                || page instanceof MaidSocialSettingsPickerPage
                || page instanceof PhoneCasePickerPage
                || page instanceof DesktopIconPage
                || page instanceof SpaceLikeSettingsPage
                || page instanceof SpaceParticipationSettingsPage
                || page instanceof SpacePrivacySettingsPage);
        return previous;
    }
    public static void restore(boolean previous) { active = previous; }
    static boolean active() { return active; }
    public static boolean draw(GuiGraphics g, Font font, String text, float x, float y, int color, float scale) {
        return active && ModernInk.trySettings(g, font, text, x, y, color, scale);
    }
    public static boolean draw(GuiGraphics g, Font font, FormattedCharSequence line, float x, float y, int color, float scale) {
        if (!active) return false;
        var text = new StringBuilder();
        return line.accept((index, style, cp) -> {
            if (!style.isEmpty()) return false;
            text.appendCodePoint(cp);
            return true;
        }) && draw(g, font, text.toString(), x, y, color, scale);
    }
}
