package com.huhutalk.phone.pages;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.phone.PhoneOverlay;

final class SpaceLikeSettingsPage extends SpaceSettingsLayout {
    private boolean ready;
    private boolean enabled;
    private int probability;
    private int delay;
    private int scope;

    @Override protected String title() { return tr("activity.title"); }
    @Override void reset() { ready = false; }
    @Override void read() { exchange(false); }

    private void exchange(boolean save) {
        submit(SpaceClient.likeSettings(save, enabled, probability, delay, scope), () -> exchange(save), result -> {
            if (result.status() != SpaceLikeSettingsPayloads.Status.OK) return;
            ready = true;
            enabled = result.enabled();
            probability = result.probability();
            delay = result.delaySeconds();
            scope = result.scope();
            success();
        });
    }

    @Override void controls() {
        if (ready) {
            button(tr("activity.likes"), tr(enabled ? "activity.on" : "activity.off"), () -> enabled = !enabled);
            number(tr("activity.probability"), probability, 100, value -> probability = value);
            number(tr("activity.delay"), delay, 60, value -> delay = value);
            button(tr("activity.scope"), tr(scope == 0 ? "activity.all" : "activity.selected"), () -> scope = 1 - scope);
            button("", tr("activity.save"), () -> exchange(true));
        }
        button(tr("activity.roster"), tr("activity.open"), () -> PhoneOverlay.pushPage(new SpaceParticipationSettingsPage()));
        button(tr("activity.timing"), tr("activity.open"), () -> PhoneOverlay.pushPage(new SpaceInteractionTimingPage()));
    }
}
