package com.huhutalk.phone.pages;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationContact;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.network.SpaceParticipationPayloads;

import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

final class SpaceParticipationSettingsPage extends SpaceSettingsLayout {
    private final TreeSet<String> selected = new TreeSet<>();
    private List<ParticipationContact> contacts = List.of();
    private ParticipationMode mode = ParticipationMode.SMART;
    private boolean ready;

    @Override protected String title() { return tr("activity.roster"); }

    @Override void reset() {
        ready = false;
        selected.clear();
        contacts = List.of();
        mode = ParticipationMode.SMART;
    }

    @Override void read() { exchange(false); }

    private void exchange(boolean save) {
        var value = new Participation(mode, mode == ParticipationMode.SELECTED ? List.copyOf(selected) : List.of());
        submit(SpaceClient.participation(save, value), () -> exchange(save), result -> {
            if (result.status() != SpaceParticipationPayloads.Status.OK) return;
            ready = true;
            mode = result.settings().mode();
            contacts = result.contacts();
            selected.clear();
            selected.addAll(result.settings().selected());
            success();
        });
    }

    @Override void controls() {
        if (!ready) return;
        button(tr("activity.scope"), tr("activity." + mode.name().toLowerCase(Locale.ROOT)), this::nextMode);
        button("", tr("activity.save"), () -> exchange(true));
        if (mode != ParticipationMode.SELECTED) return;
        if (contacts.isEmpty()) button(tr("activity.no_contacts"), "", null);
        for (var contact : contacts) {
            button(contact.name(), selected.contains(contact.id()) ? tr("activity.on") : tr("activity.off"), () -> {
                if (!selected.remove(contact.id())) selected.add(contact.id());
            });
        }
    }

    private void nextMode() {
        var modes = ParticipationMode.values();
        mode = modes[(mode.ordinal() + 1) % modes.length];
    }
}
