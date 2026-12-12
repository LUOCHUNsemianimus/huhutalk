package com.huhutalk.phone.pages;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.SpaceInteractionTimingPayloads;

final class SpaceInteractionTimingPage extends SpaceSettingsLayout {
    private boolean ready;
    private int first;
    private int interval;

    @Override protected String title() { return tr("activity.timing"); }
    @Override void reset() { ready = false; }
    @Override void read() { exchange(false); }

    private void exchange(boolean save) {
        submit(SpaceClient.interactionTiming(save, first, interval), () -> exchange(save), result -> {
            if (result.status() != SpaceInteractionTimingPayloads.Status.OK) return;
            ready = true;
            first = result.firstSeconds();
            interval = result.intervalSeconds();
            success();
        });
    }

    @Override void controls() {
        if (!ready) return;
        number(tr("activity.first"), first, 60, value -> first = value);
        number(tr("activity.interval"), interval, 60, value -> interval = value);
        button("", tr("activity.save"), () -> exchange(true));
    }
}
