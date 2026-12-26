package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.AutonomySnapshot;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.network.GroupAutonomyPayloads.IdleSnapshot;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.network.transport.PacketTransport;
import java.util.function.IntConsumer;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode;
import com.huhutalk.network.GroupAutonomyPayloads.CadenceResult;
import com.huhutalk.network.GroupAutonomyPayloads.CadenceSource;
import com.huhutalk.network.GroupAutonomyPayloads.HighResult;
import com.huhutalk.network.GroupAutonomyPayloads.HistoryProfile;
import com.huhutalk.network.GroupAutonomyPayloads.HistoryResult;
import com.huhutalk.network.GroupAutonomyPayloads.WaitPolicy;
import com.huhutalk.network.GroupAutonomyPayloads.WaitPolicyResult;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.lwjgl.glfw.GLFW;

public final class GroupSchedulingPage extends PhonePage {
    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }

    private record Row(String text, String button, Runnable action) {
        Row(String text, Runnable action) { this(text, null, action); }
    }

    private final PhoneTextInput profileNumber = new PhoneTextInput().maxLength(10);
    private final ProfileEditor<Scheduling, Scheduling> opening;
    private final ProfileEditor<TextProfileSnapshot, TextProfile> textProfile;
    private final ProfileEditor<AutonomySnapshot, AutonomyProfile> autonomy;
    private final ProfileEditor<IdleSnapshot, TextProfile> idleQuota;

    private final GroupChat.Group roster;
    enum Form { ORDINARY, OPENING, CONTINUATION, HISTORY }

    private final Form form;
    private final UUID group;
    private final List<GroupChat.Member> maids;
    private final List<UUID> selected = new ArrayList<>();
    private GroupOrdinaryParticipationPayloads.Snapshot ordinary;
    private OrdinaryMode mode;
    private UUID ordinaryId;
    private GroupOrdinaryParticipationPayloads.Snapshot idleRoster;
    private final List<UUID> idleSelected = new ArrayList<>();
    private OrdinaryMode idleMode;
    private UUID idleRosterId;
    private long idleRosterDeadline;
    private String idleRosterNotice = "";
    private final PhoneTextInput seconds = new PhoneTextInput().maxLength(10);
    private final PhoneTextInput historyTokens = new PhoneTextInput().maxLength(5)
            .onCommit(value -> editHistory(value, true));
    private final PhoneTextInput historyRecent = new PhoneTextInput().maxLength(3)
            .onCommit(value -> editHistory(value, false));
    private ClientPacketListener connection;
    private UUID highId;
    private UUID waitId;
    private UUID cadenceId;
    private HighResult high;
    private WaitPolicyResult wait;
    private CadenceResult cadence;
    private HistoryResult history;
    private HistoryProfile historyDraft;
    private UUID historyId;
    private long historyDeadline;
    private String historyNotice = "";
    private String notice = "";
    GroupSchedulingPage(GroupChat.Group group, Form form) {
        this.roster = group;
        this.form = form;
        this.group = group.id();
        opening = new ProfileEditor<>((id, expected, next) -> PacketDistributor.sendToServer(
                new Request(id, expected == null ? Action.SCHEDULING : Action.UPDATE_SCHEDULING,
                        this.group, 0, "", List.of(), expected, next).payload()));
        textProfile = new ProfileEditor<>((id, expected, next) -> PacketDistributor.sendToServer(
                new GroupTextSchedulingPayloads.Request(id, this.group, expected, next)));
        autonomy = new ProfileEditor<>((id, expected, next) -> PacketDistributor.sendToServer(
                new GroupAutonomyPayloads.Request(id, this.group, expected, next)));
        idleQuota = new ProfileEditor<>((id, expected, next) -> PacketDistributor.sendToServer(
                new GroupAutonomyPayloads.IdleRequest(id, this.group, expected, next)));
        this.maids = group.members().stream().filter(member -> member.actor().kind() == GroupChat.Kind.MAID).toList();
        seconds.onCommit(value -> {
            try {
                int next = Integer.parseInt(value.trim());
                if (next <= 0) throw new NumberFormatException();
                if (current() && cadence != null && cadence.canEdit() && cadenceId == null) editCadence(next);
            } catch (NumberFormatException invalid) {
                notice = tr("cadence_invalid");
            }
        });
    }

    @Override protected String title() { return tr("directory." + form.name().toLowerCase(Locale.ROOT)); }
    @Override protected boolean showBackButton() { return true; }

    @Override protected void renderTopBar(GuiGraphics graphics, int x, int y, int width) {
        if (ChatPage.modern()) ChatPage.drawModernNav(graphics, font(), x, y, width, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(graphics, x, y, width);
    }

    @Override public void onOpen() {
        connection = Minecraft.getInstance().getConnection();
        refresh();
    }

    @Override public void onClose() {
        connection = null;
        highId = waitId = cadenceId = ordinaryId = historyId = null;
        history = null;
        historyDraft = null;
        historyNotice = "";
        idleRosterId = null;
        idleRoster = null;
        idleRosterNotice = "";
        idleSelected.clear();
        opening.clear();
        textProfile.clear();
        autonomy.clear();
        idleQuota.clear();
    }

    private boolean current() {
        return connection != null && connection == Minecraft.getInstance().getConnection()
                && PhoneOverlay.getCurrentPage() == this;
    }

    private void refresh() {
        if (!connected()) return;
        switch (form) {
            case ORDINARY -> {
                requestOrdinary(null);
                textProfile.read();
            }
            case OPENING -> {
                requestOrdinary(null);
                requestIdleRoster(null);
                opening.read();
                autonomy.read();
                idleQuota.read();
            }
            case CONTINUATION -> {
                requestOrdinary(null);
                highId = UUID.randomUUID();
                waitId = UUID.randomUUID();
                cadenceId = UUID.randomUUID();
                PacketDistributor.sendToServer(new GroupAutonomyPayloads.HighRequest(highId, group, null, null));
                PacketDistributor.sendToServer(new GroupAutonomyPayloads.WaitPolicyRequest(waitId, group, null, null));
                PacketDistributor.sendToServer(new GroupAutonomyPayloads.CadenceRequest(cadenceId, group, null, null));
            }
            case HISTORY -> requestHistory(null, null);
        }
    }

    @FunctionalInterface
    private interface ProfileRequest<S, P> {
        void send(UUID id, S expected, P next);
    }

    private final class ProfileEditor<S, P> {
        private final ProfileRequest<S, P> request;
        private UUID id;
        private long deadline;
        private S snapshot;
        private P saved;
        private P draft;
        private boolean canEdit;
        private String status = "";

        private ProfileEditor(ProfileRequest<S, P> request) {
            this.request = request;
        }

        private void clear() {
            id = null;
            snapshot = null;
            saved = null;
            draft = null;
            canEdit = false;
            status = "";
        }

        private boolean pending() {
            return id != null && System.nanoTime() - deadline < 0;
        }

        private boolean editable() {
            return canEdit && id == null && connected();
        }

        private void read() {
            if (pending()) return;
            clear();
            send(null, null);
        }

        private void send(S expected, P next) {
            if (!connected()) return;
            id = UUID.randomUUID();
            deadline = System.nanoTime() + 8_000_000_000L;
            status = "";
            request.send(id, expected, next);
        }

        private boolean receive(UUID reply, Status result, S next, P profile, boolean allowed) {
            if (!connected() || !reply.equals(id) || !pending()) return false;
            clear();
            if (result == Status.OK && next != null) {
                snapshot = next;
                saved = draft = profile;
                canEdit = allowed;
            } else {
                if (result == Status.CONFLICT) read();
                status = tr("scheduling_" + result.name().toLowerCase(Locale.ROOT));
            }
            PhoneOverlay.requestRedraw();
            return snapshot != null;
        }

        private boolean rows(List<Row> rows, String title) {
            rows.add(new Row(tr(title), null));
            if (pending()) rows.add(new Row(tr("history_loading"), null));
            else if (snapshot == null || id != null) {
                rows.add(new Row(tr("history_unavailable"), tr("history_refresh"), connected() ? this::read : null));
            }
            if (!status.isEmpty()) rows.add(new Row(status, null));
            return snapshot != null;
        }

        private void actions(List<Row> rows, boolean overridden, boolean valid) {
            if (!canEdit) {
                rows.add(new Row(tr("ordinary_read_only"), null));
                return;
            }
            boolean changed = !saved.equals(draft);
            rows.add(new Row(tr("ordinary_save"), editable() && changed && valid ? () -> send(snapshot, draft) : null));
            if (changed) rows.add(new Row(tr("profile_cancel"), editable() ? () -> draft = saved : null));
            if (overridden) rows.add(new Row(tr("profile_restore"), editable() ? () -> send(snapshot, null) : null));
        }
    }

    private boolean connected() {
        return current() && connection.getConnection().isConnected()
                && PacketTransport.supports(connection.getConnection());
    }

    static void receiveScheduling(Response result, net.minecraft.world.entity.player.Player player) {
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupSchedulingPage page)
                || result.request() == null) return;
        if (!result.groups().isEmpty() && (result.groups().size() != 1
                || !page.group.equals(result.groups().get(0).id()))) return;
        if (result.status() == Status.OK && result.groups().size() != 1) return;
        boolean creator = !result.groups().isEmpty() && !result.groups().get(0).members().isEmpty()
                && result.groups().get(0).members().get(0).actor().equals(GroupChat.Actor.player(player.getUUID()));
        page.opening.receive(result.request(), result.status(), result.scheduling(), result.scheduling(), creator);
    }

    private void openingRows(List<Row> rows) {
        if (!opening.rows(rows, "opening_controls")) return;
        var draft = opening.draft;
        rows.add(new Row(tr("opening_enabled", tr(opening.saved.opening() ? "profile_on" : "profile_off")),
                opening.canEdit ? tr(draft.opening() ? "profile_on" : "profile_off") : null,
                opening.editable() ? () -> opening.draft = new Scheduling(!draft.opening(),
                        draft.playerRounds(), draft.autonomousRounds()) : null));
        if (ordinary != null && ordinary.mode() != OrdinaryMode.SMART) {
            numberRow(rows, "opening_rounds", draft.autonomousRounds(), 0, GroupChat.MAX_ROUNDS, opening,
                    value -> opening.draft = new Scheduling(draft.opening(), draft.playerRounds(), value));
            if (draft.autonomousRounds() != opening.saved.autonomousRounds()) {
                rows.add(new Row(tr("opening_saved_rounds", opening.saved.autonomousRounds()), null));
            }
            rows.add(new Row(tr("opening_rounds_help"), null));
        }
        boolean manual = ordinary != null && ordinary.mode() != OrdinaryMode.SMART && ordinaryId == null;
        opening.actions(rows, false, manual || draft.autonomousRounds() == opening.saved.autonomousRounds());
    }

    public static void receive(GroupTextSchedulingPayloads.Result result) {
        var page = current(result.group());
        if (page == null) return;
        var snapshot = result.snapshot();
        boolean writing = page.textProfile.snapshot != null;
        if (page.textProfile.receive(result.id(), result.status(), snapshot,
                snapshot == null ? null : snapshot.profile(), result.canEdit()) && writing) {
            page.idleQuota.read();
            if (page.ordinaryId == null && page.ordinary != null
                    && page.mode == page.ordinary.mode() && page.selected.equals(page.ordinary.selected())) {
                page.requestOrdinary(null);
            }
        }
    }

    public static void receive(GroupAutonomyPayloads.Result result) {
        var page = current(result.group());
        if (page == null) return;
        var snapshot = result.snapshot();
        page.autonomy.receive(result.id(), result.status(), snapshot,
                snapshot == null ? null : snapshot.profile(), result.canEdit());
    }

    public static void receive(GroupAutonomyPayloads.IdleResult result) {
        var page = current(result.group());
        if (page == null) return;
        var snapshot = result.snapshot();
        var profile = snapshot == null ? null : snapshot.profile();
        page.idleQuota.receive(result.id(), result.status(), snapshot,
                profile == null ? new TextProfile(1, 1) : profile, result.canEdit());
    }

    private void profileRows(List<Row> rows) {
        boolean smart = ordinary != null && ordinary.mode() == OrdinaryMode.SMART;
        boolean manual = ordinary != null && !smart;
        if (form == Form.ORDINARY && manual && textProfile.rows(rows, "profile_text")) {
            quotaRows(rows, textProfile);
            sourceRow(rows, textProfile.snapshot.source());
            textProfile.actions(rows, textProfile.snapshot.source() == GroupChat.TextProfileSource.GROUP_OVERRIDE,
                    textProfile.draft.participants() > 0);
        }
        if (form == Form.OPENING && autonomy.rows(rows, "profile_autonomy")) {
            var editor = autonomy;
            var draft = editor.draft;
            numberRow(rows, "profile_opening_wait", draft.openingIdleSeconds(), 1, Integer.MAX_VALUE, editor,
                    value -> editor.draft = new AutonomyProfile(value, draft.greeting(), draft.existingMembers()));
            rows.add(new Row(tr("profile_greeting", tr(draft.greeting() ? "profile_on" : "profile_off")),
                    editor.canEdit ? tr("history_edit") : null,
                    editor.editable() ? () -> editor.draft = new AutonomyProfile(
                            draft.openingIdleSeconds(), !draft.greeting(), draft.existingMembers()) : null));
            numberRow(rows, "profile_greeting_count", draft.existingMembers(), 0, GroupChat.MAX_MEMBERS, editor,
                    value -> editor.draft = new AutonomyProfile(draft.openingIdleSeconds(), draft.greeting(), value));
            sourceRow(rows, editor.snapshot.source());
            editor.actions(rows, editor.snapshot.source() == GroupChat.AutonomySource.GROUP_OVERRIDE, true);
        }
        if (form == Form.OPENING && smart) rows.add(new Row(tr("profile_smart_opening"), null));
        if (form == Form.OPENING && manual && idleQuota.rows(rows, "profile_idle")) {
            quotaRows(rows, idleQuota);
            sourceRow(rows, idleQuota.snapshot.source());
            rows.add(new Row(tr(idleQuota.snapshot.enabled() ? "profile_idle_active" : "profile_idle_inactive"), null));
            idleQuota.actions(rows, idleQuota.snapshot.source() == GroupAutonomyPayloads.IdleSource.IDLE_OVERRIDE,
                    idleQuota.draft.participants() > 0);
        }
    }

    private void quotaRows(List<Row> rows, ProfileEditor<?, TextProfile> editor) {
        var draft = editor.draft;
        numberRow(rows, "profile_participants", draft.participants(), 1, GroupChat.MAX_MEMBERS, editor,
                value -> editor.draft = new TextProfile(value, draft.repliesPerParticipant()));
        numberRow(rows, "profile_replies", draft.repliesPerParticipant(), 1, Integer.MAX_VALUE, editor,
                value -> editor.draft = new TextProfile(draft.participants(), value));
    }

    private void sourceRow(List<Row> rows, Enum<?> source) {
        rows.add(new Row(tr("profile_source", tr("profile_source_" + source.name().toLowerCase(Locale.ROOT))), null));
    }

    private void numberRow(List<Row> rows, String label, int value, int min, int max,
                           ProfileEditor<?, ?> editor, IntConsumer apply) {
        rows.add(new Row(tr(label, value), editor.canEdit ? tr("history_edit") : null, editor.editable() ? () -> {
            var expected = editor.snapshot;
            var draft = editor.draft;
            var modeAtOpen = ordinary;
            profileNumber.value(Integer.toString(value)).onCommit(input -> {
                if (!editor.editable() || editor.snapshot != expected || editor.draft != draft
                        || ordinary != modeAtOpen) return;
                try {
                    int parsed = Integer.parseInt(input.strip());
                    if (parsed < min || parsed > max) throw new NumberFormatException();
                    apply.accept(parsed);
                    editor.status = "";
                } catch (NumberFormatException invalid) {
                    editor.status = tr("profile_range", min, max);
                }
                PhoneOverlay.requestRedraw();
            }).startEditing();
        } : null));
    }

    private void requestHistory(Long expectedVersion, HistoryProfile next) {
        if (!current()) return;
        historyNotice = "";
        historyId = UUID.randomUUID();
        historyDeadline = System.nanoTime() + 8_000_000_000L;
        PacketDistributor.sendToServer(new GroupAutonomyPayloads.HistoryRequest(historyId, group, expectedVersion, next));
    }

    private boolean historyPending() {
        return historyId != null && System.nanoTime() - historyDeadline < 0;
    }

    public static void receive(HistoryResult result) {
        var page = current(result.group());
        if (page == null || !result.id().equals(page.historyId) || !page.historyPending()) return;
        page.historyId = null;
        if (result.status() == Status.OK && result.snapshot() != null) {
            page.history = result;
            page.historyDraft = result.snapshot().profile();
        } else {
            if (result.status() == Status.CONFLICT) page.requestHistory(null, null);
            page.historyNotice = tr("scheduling_" + result.status().name().toLowerCase(Locale.ROOT));
        }
        PhoneOverlay.requestRedraw();
    }

    private void editHistory(String value, boolean tokens) {
        if (!current() || history == null || !history.canEdit() || historyPending()) return;
        try {
            int parsed = Integer.parseInt(value.strip());
            var next = tokens ? new HistoryProfile(parsed, historyDraft.recentMessages())
                    : new HistoryProfile(historyDraft.compressionTokens(), parsed);
            if (!next.valid()) throw new NumberFormatException();
            historyDraft = next;
            historyNotice = "";
        } catch (NumberFormatException invalid) {
            historyNotice = tr("history_range", HistoryProfile.MIN_TOKENS, HistoryProfile.MAX_TOKENS,
                    HistoryProfile.MIN_RECENT, HistoryProfile.MAX_RECENT);
        }
        PhoneOverlay.requestRedraw();
    }

    private void historyRows(List<Row> rows) {
        if (history == null) {
            rows.add(new Row(tr(historyPending() ? "history_loading" : "history_unavailable"),
                    tr("history_refresh"), historyPending() ? null : () -> requestHistory(null, null)));
        } else {
            boolean editable = history.canEdit() && !historyPending();
            int tokens = historyDraft.compressionTokens();
            int recent = historyDraft.recentMessages();
            rows.add(new Row(tr("history_threshold", tokens == 0 ? tr("history_auto") : tr("history_tokens", tokens)),
                    history.canEdit() ? tr("history_edit") : null,
                    editable ? () -> historyTokens.value(Integer.toString(tokens)).startEditing() : null));
            rows.add(new Row(tr("history_recent", recent), history.canEdit() ? tr("history_edit") : null,
                    editable ? () -> historyRecent.value(Integer.toString(recent)).startEditing() : null));
            boolean changed = !historyDraft.equals(history.snapshot().profile());
            if (history.canEdit()) {
                rows.add(new Row(tr("history_help"), tr("ordinary_save"), editable && changed
                        ? () -> requestHistory(history.snapshot().version(), historyDraft) : null));
            } else {
                rows.add(new Row(tr("ordinary_read_only"), null));
            }
        }
        if (history == null) {
            if (!historyNotice.isEmpty()) rows.add(new Row(historyNotice, null));
        } else if (!historyNotice.isEmpty() || historyId != null && !historyPending()) {
            String status = historyNotice.isEmpty() ? tr("history_unavailable") : historyNotice;
            rows.add(new Row(status, tr("history_refresh"),
                    historyPending() ? null : () -> requestHistory(null, null)));
        }
    }

    private boolean idleRosterPending() {
        return idleRosterId != null && System.nanoTime() - idleRosterDeadline < 0;
    }

    private void requestIdleRoster(GroupOrdinaryParticipationPayloads.Change change) {
        if (!current() || !com.huhutalk.client.network.ClientPayloadSetup.hasIdleRoster()
                || idleRosterPending()) return;
        idleRosterId = UUID.randomUUID();
        idleRosterDeadline = System.nanoTime() + 8_000_000_000L;
        idleRosterNotice = "";
        PacketDistributor.sendToServer(new GroupAutonomyPayloads.IdleRosterRequest(
                new GroupOrdinaryParticipationPayloads.Request(idleRosterId, group, change)));
        PhoneOverlay.requestRedraw();
    }

    public static void receiveIdleRoster(GroupOrdinaryParticipationPayloads.Result result) {
        var page = current(result.group());
        if (page == null || !com.huhutalk.client.network.ClientPayloadSetup.hasIdleRoster()
                || !result.id().equals(page.idleRosterId) || !page.idleRosterPending()) return;
        page.idleRosterId = null;
        if (result.snapshot() != null) {
            page.idleRoster = result.snapshot();
            page.idleMode = page.idleRoster.mode();
            page.idleSelected.clear();
            page.idleSelected.addAll(page.idleRoster.selected());
        }
        page.idleRosterNotice = result.status() == Status.OK ? "" :
                tr("scheduling_" + result.status().name().toLowerCase(Locale.ROOT));
        PhoneOverlay.requestRedraw();
    }

    private void idleRosterRows(List<Row> rows) {
        if (!com.huhutalk.client.network.ClientPayloadSetup.hasIdleRoster()) return;
        boolean pending = idleRosterPending();
        rows.add(new Row(tr("idle_roster_title"), tr("scheduling_refresh"),
                pending ? null : () -> requestIdleRoster(null)));
        if (pending) rows.add(new Row(tr("ordinary_loading"), null));
        else if (idleRosterId != null) rows.add(new Row(tr("idle_roster_timeout"), null));
        if (!idleRosterNotice.isEmpty()) rows.add(new Row(idleRosterNotice, null));
        if (idleRoster == null) return;

        boolean editable = idleRoster.canEdit() && !pending;
        rows.add(new Row(tr("idle_roster_applied", modeLabel(idleRoster.mode())), null));
        if (!idleRoster.canEdit()) rows.add(new Row(tr("ordinary_read_only"), null));
        if (idleRoster.canEdit()) {
            rows.add(new Row(tr("ordinary_draft", modeLabel(idleMode)), tr("ordinary_change", modeLabel(idleMode)),
                    editable ? () -> idleMode = idleMode == OrdinaryMode.ALL ? OrdinaryMode.SELECTED : OrdinaryMode.ALL : null));
        }
        for (var maid : maids) {
            var id = maid.actor().id();
            boolean included = idleMode == OrdinaryMode.ALL || idleSelected.contains(id);
            boolean eligible = idleRoster.eligible().contains(id);
            rows.add(new Row(tr("ordinary_maid", maid.name(), tr(included ? "ordinary_included" : "ordinary_excluded"),
                    tr(eligible ? "ordinary_eligible" : "ordinary_ineligible")),
                    idleRoster.canEdit() && idleMode == OrdinaryMode.SELECTED
                            ? tr(included ? "ordinary_remove" : "ordinary_add") : null,
                    editable && idleMode == OrdinaryMode.SELECTED ? () -> {
                        if (included) idleSelected.remove(id);
                        else idleSelected.add(id);
                    } : null));
        }
        if (idleRoster.canEdit()) {
            var selection = idleMode == OrdinaryMode.SELECTED
                    ? maids.stream().map(maid -> maid.actor().id()).filter(idleSelected::contains).toList()
                    : List.<UUID>of();
            boolean changed = idleMode != idleRoster.mode() || !selection.equals(idleRoster.selected());
            rows.add(new Row(tr("ordinary_draft", modeLabel(idleMode)), tr("ordinary_save"), editable && changed
                    ? () -> requestIdleRoster(new GroupOrdinaryParticipationPayloads.Change(
                            idleRoster.version(), idleMode, selection)) : null));
            rows.add(new Row(tr("idle_roster_default"), tr("idle_roster_restore"),
                    editable && idleRoster.mode() != OrdinaryMode.ALL
                            ? () -> requestIdleRoster(new GroupOrdinaryParticipationPayloads.Change(
                                    idleRoster.version(), OrdinaryMode.ALL, List.of())) : null));
        }
    }

    private void requestOrdinary(GroupOrdinaryParticipationPayloads.Change change) {
        ordinaryId = UUID.randomUUID();
        PacketDistributor.sendToServer(new GroupOrdinaryParticipationPayloads.Request(ordinaryId, group, change));
    }

    public static void receive(GroupOrdinaryParticipationPayloads.Result result) {
        var page = current(result.group());
        if (page == null || !result.id().equals(page.ordinaryId)) return;
        page.ordinaryId = null;
        page.ordinary = result.snapshot();
        if (page.ordinary != null) {
            page.mode = page.ordinary.mode();
            page.selected.clear();
            page.selected.addAll(page.ordinary.selected());
        }
        page.updateStatus(result.status());
        if (result.status() == Status.CONFLICT) page.requestOrdinary(null);
    }

    private void ordinaryRows(List<Row> rows) {
        if (ordinary == null) {
            rows.add(new Row(tr(ordinaryId == null ? "ordinary_unavailable" : "ordinary_loading"), null));
            return;
        }
        boolean editable = ordinary.canEdit() && ordinaryId == null;
        rows.add(new Row(tr("ordinary_value", modeLabel(ordinary.mode())), tr("ordinary_change", modeLabel(mode)),
                editable ? () -> mode = OrdinaryMode.values()[(mode.ordinal() + 1) % OrdinaryMode.values().length] : null));
        if (mode == OrdinaryMode.SELECTED || ordinary.mode() == OrdinaryMode.SELECTED) {
            for (var maid : maids) {
                var id = maid.actor().id();
                boolean included = selected.contains(id);
                boolean saved = ordinary.selected().contains(id);
                if (mode != OrdinaryMode.SELECTED && !saved) continue;
                rows.add(new Row(tr("ordinary_maid", maid.name(), tr(saved ? "ordinary_included" : "ordinary_excluded"),
                        tr(ordinary.eligible().contains(id) ? "ordinary_eligible" : "ordinary_ineligible")),
                        mode == OrdinaryMode.SELECTED ? tr(included ? "ordinary_remove" : "ordinary_add") : null,
                        editable && mode == OrdinaryMode.SELECTED ? () -> {
                            if (included) selected.remove(id);
                            else selected.add(id);
                        } : null));
            }
        }
        if (ordinary.canEdit()) {
            var ids = mode == OrdinaryMode.SELECTED ? List.copyOf(selected) : List.<UUID>of();
            rows.add(new Row(tr("ordinary_draft", modeLabel(mode)), tr("ordinary_save"), editable
                    ? () -> requestOrdinary(new GroupOrdinaryParticipationPayloads.Change(ordinary.version(), mode, ids)) : null));
        } else {
            rows.add(new Row(tr("ordinary_read_only"), null));
        }
        rows.add(new Row(tr("ordinary_capacity", ordinary.capacity()), null));
        if (ordinary.reason() != null) {
            String key = ordinary.reason().name().toLowerCase(Locale.ROOT);
            String reason = switch (ordinary.reason()) {
                case MISSING_CREDENTIAL, SPONSOR_DISABLED, SPONSOR_REVOKED, DAILY_LIMIT ->
                        PhoneText.tr("huhutalk.group.dialogue.source." + key);
                default -> tr("ordinary_reason_" + key);
            };
            rows.add(new Row(reason, null));
        }
        rows.add(new Row(tr("ordinary_sponsor"), tr("ordinary_open"), () -> GroupPlanPage.openPayment(roster, null)));
    }

    private static String modeLabel(OrdinaryMode mode) {
        return tr("ordinary_mode_" + mode.name().toLowerCase(Locale.ROOT));
    }

    private void editHigh() {
        highId = UUID.randomUUID();
        PacketDistributor.sendToServer(new GroupAutonomyPayloads.HighRequest(highId, group,
                high.snapshot(), !high.snapshot().enabled()));
    }

    private void editWait() {
        WaitPolicy[] choices = WaitPolicy.values();
        var snapshot = wait.snapshot();
        WaitPolicy choice = choices[(snapshot.policy().ordinal() + 1) % choices.length];
        waitId = UUID.randomUUID();
        PacketDistributor.sendToServer(new GroupAutonomyPayloads.WaitPolicyRequest(waitId, group, snapshot.version(), choice));
    }

    private void editCadence(Integer next) {
        cadenceId = UUID.randomUUID();
        PacketDistributor.sendToServer(new GroupAutonomyPayloads.CadenceRequest(cadenceId, group, cadence.snapshot(), next));
    }

    private static GroupSchedulingPage current(UUID group) {
        if (PhoneOverlay.getCurrentPage() instanceof GroupSchedulingPage page
                && page.current() && page.group.equals(group)) return page;
        return null;
    }

    public static void receive(HighResult result) {
        var page = current(result.group());
        if (page == null || !result.id().equals(page.highId)) return;
        page.highId = null;
        page.high = result;
        page.updateStatus(result.status());
    }

    public static void receive(WaitPolicyResult result) {
        var page = current(result.group());
        if (page == null || !result.id().equals(page.waitId)) return;
        page.waitId = null;
        page.wait = result;
        page.updateStatus(result.status());
    }

    public static void receive(CadenceResult result) {
        var page = current(result.group());
        if (page == null || !result.id().equals(page.cadenceId)) return;
        page.cadenceId = null;
        page.cadence = result;
        page.updateStatus(result.status());
    }

    private void updateStatus(Status status) {
        if (status != Status.OK) notice = tr("scheduling_" + status.name().toLowerCase(Locale.ROOT));
        PhoneOverlay.requestRedraw();
    }

    private SpaceSettingsLayout.Row entry(String label, String value, Runnable action) {
        if (action == null) return SpaceSettingsLayout.control(label, value, null).enabled(false);
        return SpaceSettingsLayout.nav(label, () -> value, action);
    }

    private SpaceSettingsLayout.Layout layout() {
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        var controls = new ArrayList<SpaceSettingsLayout.Row>();
        if (connected()) {
            controls.add(SpaceSettingsLayout.formButton(tr("scheduling_refresh"), () -> {
                notice = "";
                refresh();
            }, false));
            if (!notice.isEmpty()) controls.add(SpaceSettingsLayout.note(notice));
        } else {
            boolean live = current() && connection.getConnection().isConnected();
            controls.add(SpaceSettingsLayout.note(tr(live ? "directory.unsupported" : "directory.disconnected")));
        }
        groups.add(SpaceSettingsLayout.group("", controls, List.of()));
        if (connected()) {
            var rows = new ArrayList<Row>();
            switch (form) {
                case ORDINARY -> {
                    ordinaryRows(rows);
                    profileRows(rows);
                }
                case OPENING -> {
                    openingRows(rows);
                    idleRosterRows(rows);
                    profileRows(rows);
                }
                case CONTINUATION -> {
                    if (ordinary != null && ordinary.mode() == OrdinaryMode.SMART)
                        rows.add(new Row(tr("profile_smart_continuation"), null));
                    continuationRows(rows);
                }
                case HISTORY -> historyRows(rows);
            }
            addSettings(groups, "directory." + form.name().toLowerCase(Locale.ROOT), rows);
        }
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups);
    }

    private void addSettings(List<SpaceSettingsLayout.Group> groups, String heading, List<Row> values) {
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        for (var row : values) {
            if (row.button() != null) rows.add(entry(row.text(), row.button(), row.action()));
            else if (row.action() != null) rows.add(SpaceSettingsLayout.formButton(row.text(), row.action(), false));
            else rows.add(SpaceSettingsLayout.note(row.text()));
        }
        if (!rows.isEmpty()) groups.add(SpaceSettingsLayout.group(tr(heading), rows, List.of()));
    }

    private void continuationRows(List<Row> rows) {
        if (high != null && high.snapshot() != null) {
            var snapshot = high.snapshot();
            rows.add(new Row(tr(snapshot.disabled() ? "high_disabled" : snapshot.effective() ? "high_effective"
                    : snapshot.enabled() ? "high_limited" : "high_off"), null));
            if (high.canEdit()) rows.add(new Row(tr(snapshot.enabled() ? "high_turn_off" : "high_turn_on"),
                    highId == null ? this::editHigh : null));
        }
        if (wait != null && wait.snapshot() != null) {
            var snapshot = wait.snapshot();
            rows.add(new Row(tr("wait_policy_value", tr("wait_policy_" + snapshot.policy().name().toLowerCase(Locale.ROOT)),
                    snapshot.version()), tr("history_edit"), wait.canEdit() && waitId == null ? this::editWait : null));
        }
        if (cadence != null && cadence.snapshot() != null) {
            var snapshot = cadence.snapshot();
            rows.add(new Row(tr(ordinary != null && ordinary.mode() == OrdinaryMode.SMART
                    ? "profile_smart_cadence" : "cadence_value", snapshot.seconds(),
                    tr("cadence_" + snapshot.source().name().toLowerCase(Locale.ROOT))), null));
            if (cadence.canEdit()) {
                rows.add(new Row(tr("cadence_edit"), cadenceId == null ? () -> {
                    seconds.value(Integer.toString(snapshot.seconds()));
                    seconds.startEditing();
                } : null));
                if (snapshot.source() == CadenceSource.GROUP) {
                    rows.add(new Row(tr("cadence_restore"), cadenceId == null ? () -> editCadence(null) : null));
                }
            }
        }
    }

    private static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.group_chat." + key, args);
    }

    @Override protected int contentHeight() { return layout().totalHeight(); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        SpaceSettingsLayout.render(graphics, font(), layout(), x, y, colors());
        int padding = PhoneText.px(6);
        for (var field : List.of(seconds, historyTokens, historyRecent, profileNumber)) {
            if (!field.focused()) continue;
            int fieldHeight = field.preferredHeight(font());
            field.bounds(padding, h - fieldHeight, w - 2 * padding, fieldHeight);
            field.render(graphics, x, y);
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || y < 0 || y >= contentViewHeight()
                || button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        for (var row : layout().rows()) {
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                PhoneOverlay.requestRedraw();
                return true;
            }
        }
        return false;
    }
}
