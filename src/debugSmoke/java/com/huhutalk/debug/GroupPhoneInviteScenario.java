package com.huhutalk.debug;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.S2CPlayerTextPacket;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import com.huhutalk.network.GroupItemPayloads.TransferRequest;
import com.huhutalk.network.GroupItemPayloads.TransferResult;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneInviteScenario implements AutoCloseable {
    private enum Stage { LOGIN, OPEN_CHAT, SETTINGS, CANDIDATES, SELECT, SUBMIT, DELIVERY }

    private static final class Candidate implements AutoCloseable {
        private DiamondCoopLocalPlayer connection;
        private final String name;
        private final List<Map<String, ?>> attempts = new ArrayList<>();
        private volatile String registration = "";
        private volatile String compatibleChannels = "";
        private long started;
        private boolean observedReady;
        private CompletableFuture<ServerPlayer> readiness;
        private final ConcurrentLinkedQueue<Response> pushes = new ConcurrentLinkedQueue<>();

        private final ConcurrentLinkedQueue<Response> forwardHistory = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<S2CSpacePacket> space = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<S2CPlayerTextPacket> texts = new ConcurrentLinkedQueue<>();
        private volatile boolean observeForward;

        private final ConcurrentLinkedQueue<TransferResult> files = new ConcurrentLinkedQueue<>();

        private final ConcurrentLinkedQueue<S2CPlayerItemTransferPacket> privateFiles = new ConcurrentLinkedQueue<>();

        Candidate(MinecraftServer server, String name) {
            this.name = name;
            connect(server);
        }

        private void connect(MinecraftServer server) {
            started = System.nanoTime();
            connection = new DiamondCoopLocalPlayer(server, name, payload -> {
                if (payload instanceof Response response && response.request() == null) pushes.add(response);
                if (payload instanceof TransferResult result) files.add(result);
                if (payload instanceof S2CPlayerItemTransferPacket result) privateFiles.add(result);
                if (observeForward && payload instanceof Response response && response.request() != null) {
                    forwardHistory.add(response);
                }
                if (observeForward && payload instanceof S2CSpacePacket result) space.add(result);
                if (payload instanceof S2CPlayerTextPacket result) texts.add(result);
            });
        }

        Map<String, ?> snapshot() {
            return Map.of("stages", connection.transportStages(), "registered", registration,
                    "compatibleChannels", compatibleChannels, "loss", connection.transportLoss());
        }

        Map<String, ?> evidence() {
            var history = new ArrayList<>(attempts);
            history.add(snapshot());
            return Map.of("name", name, "attempts", history);
        }

        ServerPlayer ready() {
            var player = connection.joinedPlayer();
            registration = player == null ? "" : player.getUUID() + ":" + player.getId();
            if (player == null) return null;
            require(connection.hasPlayChannel(Response.TYPE.id())
                            && connection.hasPlayChannel(TransferResult.TYPE.id())
                            && connection.hasPlayChannel(TransferRequest.TYPE.id()),
                    name + " registered without compatible invite/file channels");
            compatibleChannels = "group_chat_response,group_item_result,group_item_request";
            return player;
        }

        void observe(MinecraftServer server) {
            if (readiness == null || (readiness.isDone() && !readiness.isCompletedExceptionally()
                    && readiness.join() == null)) readiness = server.submit(this::ready);
        }

        boolean poll(MinecraftServer server) {
            if (observedReady) return true;
            if (readiness == null) readiness = server.submit(this::ready);
            if (readiness.isDone()) {
                var player = readiness.join();
                readiness = null;
                if (player != null) {
                    observedReady = true;
                    return true;
                }
            }
            if (System.nanoTime() - started < Duration.ofSeconds(12).toNanos()) return false;
            require(connection.transportLoss().isEmpty(), name + " disconnected: " + connection.transportLoss());
            // A pending server observation must finish before replacing its connection.
            if (readiness != null) return false;
            require(attempts.isEmpty(), name + " registration timed out after recovery");
            require(connection.transportStages().stream().noneMatch(stage -> stage.startsWith("game_login:")),
                    name + " received GameLogin without current registration");
            attempts.add(Map.of("outcome", "registration_timeout", "transport", snapshot()));
            connection.close();
            connect(server);
            return false;
        }

        List<Response> pushesFor(UUID group) {
            return pushes.stream().filter(response -> response.groups().stream().anyMatch(g -> g.id().equals(group))).toList();
        }

        @Override
        public void close() {
            connection.close();
        }
    }

    private record Seed(Group group, Member cancelled, Member target) {}

    private final MinecraftServer server;
    private final UUID owner;
    private final Actor maid;
    private final Candidate cancelled;
    private final Candidate target;
    private Stage stage = Stage.LOGIN;
    private CompletableFuture<Seed> setup;
    private CompletableFuture<Response> history;
    private Seed seed;
    private GroupChatPage settings;
    private GroupChatPage picker;
    private UUID candidateRequest;
    private UUID inviteRequest;
    private GroupPhoneIncomingFileScenario incomingFile;
    private GroupPhoneFileUnavailableScenario unavailableFile;

    GroupPhoneInviteScenario(MinecraftServer server, UUID owner, Actor maid) {
        this.server = server;
        this.owner = owner;
        this.maid = maid;
        cancelled = new Candidate(server, "InviteCedar");
        try {
            target = new Candidate(server, "InviteMaple");
        } catch (RuntimeException failure) {
            cancelled.close();
            throw failure;
        }
    }

    void observeReadiness() {
        cancelled.observe(server);
        target.observe(server);
    }

    boolean tick() throws IOException, ReflectiveOperationException {
        switch (stage) {
            case LOGIN -> {
                if (setup == null) {
                    boolean firstReady = cancelled.poll(server);
                    boolean secondReady = target.poll(server);
                    if (!firstReady || !secondReady) return false;
                    setup = server.submit(this::prepareGroup);
                    return false;
                }
                if (!setup.isDone()) return false;
                seed = setup.join();
                setup = null;
                require(seed != null, "Invite peer lost registration before group creation");
                PhoneOverlay.pushPage(GroupChatPage.class.cast(method(GroupChatPage.class, "chat", Group.class)
                        .invoke(null, seed.group())));
                stage = Stage.OPEN_CHAT;
            }
            case OPEN_CHAT -> {
                var chat = GroupChatPage.class.cast(PhoneOverlay.getCurrentPage());
                if (field(chat, "pending", Request.class) != null) return false;
                click(width() - layout(chat, "rowHeight") / 2, layout(chat, "topBarHeight") / 2);
                settings = GroupChatPage.class.cast(PhoneOverlay.getCurrentPage());
                require(settings != chat, "Invite fixture did not open group settings");
                stage = Stage.SETTINGS;
            }
            case SETTINGS -> {
                if (!field(settings, "optionsLoaded", Boolean.class) || field(settings, "pending", Request.class) != null) return false;
                int index = layout(settings, "previewCount");
                int columns = layout(settings, "gridColumns");
                int cell = layout(settings, "settingsWidth") / columns;
                int height = layout(settings, "gridCellHeight");
                clickContent(settings, layout(settings, "settingsInset") + index % columns * cell + cell / 2,
                        layout(settings, "memberGridY") - layout(settings, "scrollOffset")
                                + index / columns * height + height / 3);
                picker = GroupChatPage.class.cast(PhoneOverlay.getCurrentPage());
                var request = field(picker, "pending", Request.class);
                require(picker != settings && request != null && request.action() == Action.INVITE_CANDIDATES
                        && seed.group().id().equals(request.group()), "Settings plus did not request invite candidates");
                candidateRequest = request.id();
                stage = Stage.CANDIDATES;
            }
            case CANDIDATES -> {
                if (field(picker, "pending", Request.class) != null) return false;
                var rows = members(picker, "visibleCandidates");
                require(rows.containsAll(List.of(seed.cancelled(), seed.target())), "Missing named online invite candidates");
                checkSelected(Set.of());
                capture(picker, "invite-players-unselected", rowState(false));
                stage = Stage.SELECT;
            }
            case SELECT -> {
                clickCandidate(seed.cancelled());
                checkSelected(Set.of(seed.cancelled().actor()));
                clickCandidate(seed.cancelled());
                checkSelected(Set.of());
                clickCandidate(seed.target());
                checkSelected(Set.of(seed.target().actor()));
                capture(picker, "invite-players-selected", rowState(true));
                stage = Stage.SUBMIT;
            }
            case SUBMIT -> {
                checkSelected(Set.of(seed.target().actor()));
                clickContent(picker, width() / 2, layout(picker, "pad") + layout(picker, "rowHeight") / 2);
                var request = field(picker, "pending", Request.class);
                require(request != null && request.action() == Action.INVITE && seed.group().id().equals(request.group())
                        && request.selected().equals(List.of(seed.target().actor())), "Unexpected invitation request");
                inviteRequest = request.id();
                stage = Stage.DELIVERY;
            }
            case DELIVERY -> {
                if (PhoneOverlay.getCurrentPage() != settings) return false;
                List<Response> delivered = target.pushesFor(seed.group().id());
                if (delivered.isEmpty()) return false;
                if (history == null) {
                    history = CompletableFuture.supplyAsync(() -> serverRequest(new Request(UUID.randomUUID(),
                            Action.HISTORY, seed.group().id(), 0, "", List.of())),
                            CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS, server));
                    return false;
                }
                if (!history.isDone()) return false;
                cancelled.connection.requireConnected();
                target.connection.requireConnected();
                var snapshot = history.join();
                require(snapshot.status() == Status.OK && snapshot.groups().size() == 1, "Could not read persisted group");
                var latest = snapshot.groups().getFirst();
                require(latest.id().equals(seed.group().id()) && latest.members().size() == seed.group().members().size() + 1
                        && latest.members().containsAll(seed.group().members()) && latest.members().contains(seed.target())
                        && latest.member(seed.cancelled().actor()) == null, "Unexpected persisted invitation membership");
                require(latest.equals(field(settings, "group", Group.class)), "Settings did not receive the invite result");
                require(delivered.size() == 1, "Expected exactly one target invite push");
                require(delivered.stream().anyMatch(response -> response.status() == Status.OK
                        && response.groups().equals(List.of(latest))), "Target push did not contain the latest group");
                var excludedPushes = cancelled.pushesFor(latest.id());
                require(excludedPushes.isEmpty(), "Cancelled peer received the group push");
                write("invite-player-delivery.json", Map.of("uiHost", owner, "protocolOnlyPeers",
                        List.of(seed.cancelled(), seed.target()), "candidateRequest", candidateRequest,
                        "inviteRequest", inviteRequest, "group", latest, "targetPushes", delivered,
                        "cancelledPushes", excludedPushes, "cancelledToggleVerified", true));
                return true;
            }
        }
        return false;
    }

    Map<String, ?> transportEvidence() {
        return Map.of("inviteStage", stage.name(), "peers", List.of(cancelled.evidence(), target.evidence()));
    }

    boolean tickIncomingFile() throws IOException, ReflectiveOperationException {
        if (incomingFile == null) {
            incomingFile = new GroupPhoneIncomingFileScenario(server, owner, field(settings, "group", Group.class),
                    seed.target().actor(), target.connection, target.files, cancelled.connection, cancelled.files);
        }
        return incomingFile.tick();
    }

    GroupPhonePrivateAttachmentsScenario privateAttachments() {
        return new GroupPhonePrivateAttachmentsScenario(server, owner, seed.target().actor().id(),
                seed.target().name(), target.connection, target.privateFiles);
    }

    boolean tickUnavailableFile() throws IOException, ReflectiveOperationException {
        if (unavailableFile == null) {
            unavailableFile = new GroupPhoneFileUnavailableScenario(server, Actor.player(owner),
                    seed.target().actor(), seed.cancelled().actor(), target.connection, target.files,
                    this::serverRequest);
        }
        return unavailableFile.tick();
    }

    GroupPhoneSpaceForwardScenario spaceForward() throws ReflectiveOperationException {
        var group = field(settings, "group", Group.class);
        target.observeForward = true;
        return new GroupPhoneSpaceForwardScenario(group, owner, seed.target().actor(), target.connection,
                target.forwardHistory, target.space);
    }

    GroupPhonePrivateSpaceForwardScenario privateSpaceForward() {
        cancelled.observeForward = true;
        return new GroupPhonePrivateSpaceForwardScenario(owner, seed.cancelled().actor().id(),
                seed.cancelled().name(), cancelled.connection, cancelled.space, cancelled.texts);
    }

    private Seed prepareGroup() {
        var first = cancelled.ready();
        var second = target.ready();
        if (first == null || second == null) return null;
        require(!first.getUUID().equals(second.getUUID()) && !owner.equals(first.getUUID()) && !owner.equals(second.getUUID()),
                "Invite fixture requires three distinct registered players");
        var response = serverRequest(new Request(UUID.randomUUID(), Action.CREATE, null, 0,
                "Invite Fixture", List.of(maid)));
        require(response.status() == Status.OK && response.groups().size() == 1, "Could not create independent invite group");
        return new Seed(response.groups().getFirst(), member(first), member(second));
    }

    private Response serverRequest(Request request) {
        try {
            return Response.class.cast(method(GroupChatService.class, "handleRequest", ServerPlayer.class, Request.class)
                    .invoke(null, server.getPlayerList().getPlayer(owner), request));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Invite fixture server " + request.action() + " failed", failure);
        }
    }

    private static Member member(ServerPlayer player) {
        return new Member(Actor.player(player.getUUID()), player.getGameProfile().getName(), null);
    }

    private void clickCandidate(Member candidate) throws ReflectiveOperationException {
        int row = indexOf(members(picker, "visibleCandidates"), candidate.actor());
        require(row >= 0, "Candidate disappeared: " + candidate.name());
        clickRow(picker, "rowsTop", row);
    }

    private void checkSelected(Set<Actor> expected) throws ReflectiveOperationException {
        require(expected.equals(field(picker, "selected", Set.class)), "Wrong invite row selection: " + expected);
    }

    private Map<String, ?> rowState(boolean targetSelected) {
        return Map.of("candidateRequest", candidateRequest, "group", seed.group().id(),
                "rows", List.of(Map.of("player", seed.cancelled(), "selected", false),
                        Map.of("player", seed.target(), "selected", targetSelected)));
    }

    @Override
    public void close() {
        if (unavailableFile != null) unavailableFile.close();
        try {
            cancelled.close();
        } finally {
            target.close();
        }
    }
}
