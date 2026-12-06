package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.MaidVisibility;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket.Policy;
import com.huhutalk.network.S2CSpacePacket.PolicyState;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

final class AuthorSpacePage extends SpaceTimelinePage {
    private final SpaceSubject author;
    private MaidVisibility visibility;
    private boolean sourceAware;
    private boolean readPolicy = true;
    private boolean policyPending;
    private boolean choosing;
    private long policyAt;
    private String policyStatus = "";

    AuthorSpacePage(SpaceSubject author) {
        this(author, null);
    }

    AuthorSpacePage(SpaceSubject author, DemoSpacePages demo) {
        super(author, demo);
        this.author = author;
    }

    @Override protected String title() { return displayName(author); }

    @Override void update(long now) {
        super.update(now);
        if (author.kind() != SpaceSubject.Kind.MAID || !readPolicy || policyPending || now < policyAt) return;
        policyAt = now + REQUEST_GAP;
        readPolicy = false;
        policyPending = true;
        request(SpaceClient.maidPolicyState(author), result -> {
            policyPending = false;
            if (retryable(result)) readPolicy = true;
            else if (result instanceof PolicyState policy) {
                sourceAware = true;
                visibility = policy.explicit().orElse(null);
            } else {
                sourceAware = false;
                visibility = result instanceof Policy policy ? policy.visibility() : null;
            }
        });
    }

    @Override void clear() {
        super.clear();
        visibility = null;
        sourceAware = false;
        readPolicy = true;
        policyPending = choosing = false;
        policyStatus = "";
    }

    @Override int listHeaderHeight() {
        if (demo != null) return 2 * pad() + 2 * lineHeight();
        if (!hasPolicy()) return 0;
        int rows = (canComposeMaidPhoto() ? 2 : 1) + (choosing ? choices().size() : 0) + (policyStatus.isEmpty() ? 0 : 1);
        return pad() + rows * (controlHeight() + pad()) + explanationHeight();
    }

    @Override void drawListHeader(GuiGraphics g, int x, int y, int w) {
        if (demo != null) {
            demo.avatar(g, author, x + pad(), y + pad(), 2 * lineHeight(), colors().textMuted());
            return;
        }
        if (!hasPolicy()) return;
        int top = y + pad();
        int step = controlHeight() + pad();
        pill(g, tr(policyLabel()), x + pad(), top, w - 2 * pad(), controlHeight(), !policyPending);
        top += step;
        var explanation = explanation();
        for (var line : explanation) {
            PhoneText.draw(g, font(), line, x + pad(), top, colors().textSecondary(), topBarTextScale());
            top += lineHeight();
        }
        if (!explanation.isEmpty()) top += pad();
        if (choosing) {
            for (var choice : choices()) {
                String key = switch (choice) {
                    case OWNER_ONLY -> "maid_restrict";
                    case PUBLIC_NEW_POSTS -> "maid_new";
                    case PUBLIC_INCLUDE_HISTORY -> "maid_history";
                };
                pill(g, tr(key), x + pad(), top, w - 2 * pad(), controlHeight(), !policyPending);
                top += step;
            }
        }
        if (!policyStatus.isEmpty()) {
            message(g, policyStatus, x, top, w, controlHeight());
            top += step;
        }
        if (canComposeMaidPhoto()) {
            pill(g, tr("profile.maid_post"), x + pad(), top, w - 2 * pad(), controlHeight(), true);
        }
    }

    @Override boolean clickListHeader(double x, double y) {
        if (!hasPolicy() || policyPending) return false;
        int step = controlHeight() + pad();
        if (hit(pad(), pad(), width() - 2 * pad(), controlHeight(), x, y)) {
            choosing = !choosing;
            return true;
        }
        int top = pad() + step + explanationHeight();
        for (var choice : choosing ? choices() : List.<MaidVisibilityChange>of()) {
            if (hit(pad(), top, width() - 2 * pad(), controlHeight(), x, y)) {
                apply(choice);
                return true;
            }
            top += step;
        }
        if (!policyStatus.isEmpty()) top += step;
        if (canComposeMaidPhoto() && hit(pad(), top, width() - 2 * pad(), controlHeight(), x, y)) {
            PhoneOverlay.pushPage(new ProfileAlbumPage(author, ProfileAlbumPage.Mode.MAID_POST));
            return true;
        }
        return false;
    }

    private boolean canComposeMaidPhoto() { return hasPolicy() && SpaceClient.profileAlbumAvailable(); }

    private boolean hasPolicy() { return sourceAware || visibility != null; }

    private String policyLabel() {
        if (!sourceAware) return visibility == MaidVisibility.OWNER_ONLY ? "maid_owner" : "maid_public";
        if (visibility == null) return "maid_source_default";
        return visibility == MaidVisibility.OWNER_ONLY ? "maid_explicit_owner" : "maid_explicit_public";
    }

    private List<FormattedCharSequence> explanation() {
        if (!sourceAware || visibility == MaidVisibility.OWNER_ONLY) return List.of();
        String key = visibility == null ? "maid_source_default_detail" : "maid_explicit_public_detail";
        int wrapWidth = Math.max(1, (int) ((width() - 2 * pad()) / topBarTextScale()));
        return font().split(Component.literal(tr(key)), wrapWidth);
    }

    private int explanationHeight() {
        int count = explanation().size();
        return count == 0 ? 0 : count * lineHeight() + pad();
    }

    private List<MaidVisibilityChange> choices() {
        if (visibility == null) {
            return List.of(MaidVisibilityChange.OWNER_ONLY, MaidVisibilityChange.PUBLIC_NEW_POSTS,
                    MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        }
        return List.of(visibility == MaidVisibility.OWNER_ONLY
                ? MaidVisibilityChange.PUBLIC_NEW_POSTS : MaidVisibilityChange.OWNER_ONLY,
                MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
    }

    private void apply(MaidVisibilityChange change) {
        policyPending = true;
        policyStatus = "";
        request(SpaceClient.setMaidVisibility(author, change), result -> {
            policyPending = false;
            if (result instanceof Policy policy) {
                visibility = policy.visibility();
                choosing = false;
                changed();
            } else {
                policyStatus = error(result);
            }
        });
    }
}
