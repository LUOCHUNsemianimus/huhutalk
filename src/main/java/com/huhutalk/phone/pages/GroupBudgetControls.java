package com.huhutalk.phone.pages;

import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.network.GroupPlanPayloads.Plan;
import com.huhutalk.network.GroupBudgetPayloads.Field;
import net.minecraft.client.gui.GuiGraphics;
import static com.huhutalk.api.phone.ui.PhoneText.px;

/** Shared world quota selection, with the server value always highlighted. */
final class GroupBudgetControls {
    static BudgetPreset hit(int x, int width) { return BudgetPreset.values()[PlanBar.index(x, width)]; }
    static void draw(GuiGraphics g, int x, int y, int width, ColorScheme colors,
                     int events, int calls, BudgetPreset preview, boolean enabled, boolean recommended) {
        draw(g, x, y, width, colors, match(events, calls, recommended), preview, enabled);
    }
    static BudgetPreset match(int events, int calls, boolean recommended) {
        if (recommended) return BudgetPreset.valueOf(WorldQuotaRecommendation.match(events, calls).name());
        var match = PaceProfile.match(events, calls);
        return match == null ? BudgetPreset.CUSTOM : BudgetPreset.valueOf(match.name());
    }
    static BudgetPreset groupMatch(int limit, boolean readable) {
        if (!readable || limit < -1) return null;
        for (var option : BudgetPreset.values())
            if (option != BudgetPreset.CUSTOM && option.limit(Field.GROUP, limit) == limit) return option;
        return BudgetPreset.CUSTOM;
    }
    static void draw(GuiGraphics g, int x, int y, int width, ColorScheme colors,
                     BudgetPreset current, BudgetPreset preview, boolean enabled) {
        if (enabled && current != null) {
            PlanBar.draw(g, x, y, width, colors, Plan.valueOf(current.name()),
                    preview == null ? null : Plan.valueOf(preview.name()), -1, 0);
            return;
        }
        PlanBar.box(g, x, y, width, px(26), 0xFFBBBBBB);
        for (var option : Plan.values()) {
            int i = option.ordinal(), left = x + width * i / 4, right = x + width * (i + 1) / 4;
            boolean selected = current != null && option.name().equals(current.name());
            if (selected) PlanBar.box(g, left + 1, y + 1, Math.max(1, right-left-2), px(24), 0xFF777777);
            PlanBar.text(g, GroupBudgetPage.tr(option.name()), left, y, right-left, px(26),
                    selected ? -1 : 0xFF444444, .85f, true);
        }
    }
}
