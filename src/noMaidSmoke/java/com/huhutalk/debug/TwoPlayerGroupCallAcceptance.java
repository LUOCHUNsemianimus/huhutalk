package com.huhutalk.debug;

import static com.huhutalk.debug.NoMaidPlayerCallAcceptanceDriver.*;

import com.google.gson.Gson;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.voice.CallEndSnapshot;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupVideoPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.neoforged.neoforge.network.PacketDistributor;

final class TwoPlayerGroupCallAcceptance {
    private static final String GROUP_NAME = "HuhuAlice and HuhuBob";
    private static final String OBSERVER = "huhutalk_group_call_acceptance";
    private final boolean host;
    private final String role;
    private final UUID self, peer, alice, bob;
    private final long started = System.nanoTime();
    private final Map<UUID, GroupChatPayloads.Response> responses = new ConcurrentHashMap<>();
    private final List<Outgoing> outgoing = new CopyOnWriteArrayList<>();
    private final UUID metadataRequest = UUID.randomUUID();
    private final Run voice = new Run(true);
    private final Run video = new Run(false);
    private Run run = voice;
    private Group group;
    private GroupChatPage conversation;
    private String setup = "waiting to request group metadata";

    private enum Step { TOOL, PICKER, DIAL, INVITATION, CONNECTED, MINIMIZED, RESUMED, END, RETURN, DONE }
    private record Outgoing(String operation, UUID group, UUID call, Boolean voice, List<UUID> selected,
                            long atNanos) {}
    private record View(String state, long atNanos, long timerMillis, String page, int pageIdentity) {}

    private static final class Run {
        final boolean voice;
        final List<String> pictures = new ArrayList<>();
        final List<View> views = new ArrayList<>();
        final Map<String, Object> data = new LinkedHashMap<>();
        Step step = Step.TOOL;
        long since;
        long dialAt, timerBefore, endedAt;
        int packetStart, beforeMinimize;
        UUID call;
        VideoCallPage page;
        List<Member> roster;
        boolean drawn;

        Run(boolean voice) { this.voice = voice; }
        String mode() { return voice ? "voice" : "video"; }
    }

    TwoPlayerGroupCallAcceptance(Minecraft mc, String role, UUID peer) {
        this.role = role;
        this.host = role.equals("Alice");
        this.self = mc.player.getUUID();
        this.peer = peer;
        alice = host ? self : peer;
        bob = host ? peer : self;
        mc.getConnection().getConnection().channel().pipeline().addBefore("packet_handler", OBSERVER,
                new ChannelDuplexHandler() {
                    @Override public void channelRead(ChannelHandlerContext context, Object message) {
                        if (message instanceof ClientboundCustomPayloadPacket packet
                                && packet.payload() instanceof GroupChatPayloads.Response response
                                && response.request().equals(metadataRequest)) {
                            responses.put(response.request(), response);
                        }
                        context.fireChannelRead(message);
                    }

                    @Override public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                        if (message instanceof ServerboundCustomPayloadPacket packet) {
                            recordOutgoing(packet);
                        }
                        context.write(message, promise);
                    }
                });
    }

    private void recordOutgoing(ServerboundCustomPayloadPacket packet) {
        long now = System.nanoTime();
        switch (packet.payload()) {
            case Selection p -> outgoing.add(new Outgoing("Selection", p.group(), null, p.voice(), p.members(), now));
            case VoiceMode p -> outgoing.add(new Outgoing(p.call() == null ? "VoiceMode OPEN" : "VoiceMode JOIN",
                    p.group(), p.call(), true, List.of(), now));
            case Request p -> outgoing.add(new Outgoing(p.action().name(), p.group(), p.call(), null, List.of(), now));
            default -> { }
        }
    }

    private void openConversation(Minecraft mc) throws Exception {
        if (!phoneReady(mc)) return;
        if (setup.equals("waiting to request group metadata")) {
            if (System.nanoTime() - started < 700_000_000L) return;
            if (!host && !seen("group-created")) return;
            setup = host ? "CREATE reply" : "LIST reply";
            PacketDistributor.sendToServer(new GroupChatPayloads.Request(metadataRequest,
                    host ? GroupChatPayloads.Action.CREATE : GroupChatPayloads.Action.LIST,
                    null, 0, host ? GROUP_NAME : "", host ? List.of(Actor.player(bob)) : List.of()));
            return;
        }
        var receipt = responses.remove(metadataRequest);
        if (receipt == null) return;
        require(receipt.status() == GroupChatPayloads.Status.OK, setup + " failed " + receipt.status());
        group = receipt.groups().stream().filter(g -> GROUP_NAME.equals(g.name())).findFirst().orElseThrow();
        checkMembers(group.members(), true);
        if (host) writeSignal("group-created");
        var open = GroupChatPage.class.getDeclaredMethod("chat", Group.class);
        open.setAccessible(true);
        conversation = (GroupChatPage) open.invoke(null, group);
        PhoneOverlay.pushPage(conversation);
        beginMode();
    }

    private void beginMode() {
        run.packetStart = outgoing.size();
        run.since = System.nanoTime();
    }

    boolean tick(Minecraft mc) throws Exception {
        long now = System.nanoTime();
        long since = conversation == null ? started : run.since;
        require(now - since < 45_000_000_000L, "group substate timeout " + this);
        if (conversation == null) {
            openConversation(mc);
            return false;
        }
        if (!phoneReady(mc)) return false;
        var current = PhoneOverlay.getCurrentPage();
        var state = GroupVideoClient.state(group.id());
        switch (run.step) {
            case TOOL -> {
                if (current != conversation || !run.drawn) break;
                if (host) {
                    if (!seen("group-" + run.mode() + "-bob-ready-" + group.id())) break;
                } else {
                    if (!GroupVideoClient.matchesInvitation(state, group.id(), null, run.voice)) break;
                    if (run.call == null) {
                        run.call = state.call();
                        run.data.put("invited", state);
                        require(alice.equals(state.host()), "wrong invitation host");
                        require(state.members().isEmpty(), "INVITED unexpectedly advertised a joined roster");
                        require(run.voice || !run.call.equals(voice.call), "video reused the voice call UUID");
                        note("typed INVITED " + run.mode());
                    }
                }
                var extensions = (ChatPage) field(conversation, "extensions");
                int offset = top(conversation) + contentHeight(conversation) - PhoneOverlay.getPhoneHeight();
                if (clickChatTool(extensions, run.voice ? 2 : 3, offset)) {
                    step(host ? Step.PICKER : Step.INVITATION);
                }
            }
            case PICKER -> {
                if (!(current instanceof GroupChatPage picker) || field(picker, "callOrigin") != conversation
                        || !run.drawn) break;
                selectAndConfirm(picker);
                require(PhoneOverlay.getCurrentPage() == conversation && field(conversation, "groupDial") != null,
                        "selection confirmation did not start group dial");
                step(Step.DIAL);
            }
            case DIAL -> {
                if (!(current instanceof VideoCallPage page) || !matchesPage(page)) break;
                require(run.dialAt > 0, "one-second dial had no drawn frame");
                run.page = page;
                step(Step.CONNECTED);
            }
            case INVITATION -> {
                if (!run.drawn || !(current instanceof VideoCallPage page) || !matchesPage(page)) break;
                require(GroupVideoClient.matchesInvitation(state, group.id(), run.call, run.voice),
                        "INVITED expired before Join");
                require(operations().isEmpty(), "opening the existing invitation sent a call request");
                run.page = page;
                int buttonHeight = (int) invoke(page, "px", new Class<?>[]{int.class}, 22);
                click(PhoneOverlay.getPhoneWidth() / 4.0,
                        top(page) + contentHeight(page) / 2 + buttonHeight / 2.0);
                step(Step.CONNECTED);
            }
            case CONNECTED -> {
                if (!run.drawn || state == null || state.status() != Status.JOINED || state.members().size() != 2) break;
                checkJoined(state, true);
                var operations = operations();
                if (operations.isEmpty()) break;
                verifyOpening(operations);
                run.beforeMinimize = operations.size();
                run.timerBefore = GroupVideoClient.elapsedMillis();
                run.data.put("timerBeforeMinimizeMillis", run.timerBefore);
                clickControl(run.page, "MINIMIZE");
                require(PhoneOverlay.getCurrentPage() == conversation, "minimize did not return to the group conversation");
                step(Step.MINIMIZED);
            }
            case MINIMIZED -> {
                if (!run.drawn || !suspendedBannerRendered()
                        || GroupVideoClient.elapsedMillis() < run.timerBefore + 1_050) break;
                checkJoined(state, true);
                verifyNoReopen();
                run.data.put("timerWhileMinimizedMillis", GroupVideoClient.elapsedMillis());
                var bounds = (ScreenRectangle) staticField(VoiceCallHud.class, "suspendedBounds");
                run.data.put("resumeBounds", List.of(bounds.left(), bounds.top(), bounds.width(), bounds.height()));
                click(bounds.left() + bounds.width() / 2.0, bounds.top() + bounds.height() / 2.0);
                require(PhoneOverlay.getCurrentPage() == run.page, "resume restored a different page");
                step(Step.RESUMED);
            }
            case RESUMED -> {
                if (!run.drawn) break;
                checkJoined(state, true);
                verifyNoReopen();
                writeSignal(callSignal(role + "-restored"));
                step(Step.END);
            }
            case END -> {
                if (run.endedAt != 0) {
                    step(Step.RETURN);
                    break;
                }
                if (!seen(callSignal((host ? "Bob" : "Alice") + "-restored"))) break;
                if (!host && run.voice) {
                    checkJoined(state, true);
                    clickControl(run.page, "HANGUP");
                    step(Step.RETURN);
                } else if (host && (!run.voice || seen(callSignal("Bob-returned")))) {
                    checkJoined(state, !run.voice);
                    run.data.put("beforeHostEnd", state);
                    clickControl(run.page, "HANGUP");
                    step(Step.RETURN);
                }
            }
            case RETURN -> {
                if (!run.drawn) break;
                checkEndOperations();
                writeSignal(callSignal(role + "-returned"));
                run.data.put("ok", true);
                step(Step.DONE);
                if (!run.voice) return true;
                run = video;
                beginMode();
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private void selectAndConfirm(GroupChatPage picker) throws Exception {
        var eligible = (List<?>) invoke(picker, "matchingMembers", new Class<?>[0]);
        require(eligible.size() == 1 && eligible.getFirst() instanceof Member m
                && m.actor().equals(Actor.player(bob)) && m.name().equals("HuhuBob"), "wrong eligible roster " + eligible);
        run.data.put("eligible", eligible);
        int inset = number(picker, "settingsInset"), width = number(picker, "settingsWidth");
        double x = inset + width / 2.0;
        int listY = number(picker, "settingsListY");
        var scrollY = PhonePage.class.getDeclaredMethod("scrollY", int.class);
        scrollY.setAccessible(true);
        int rowY = (int) scrollY.invoke(picker, listY) + number(picker, "settingsRowHeight") / 2;
        require(eligible.getFirst().equals(invoke(picker, "settingsMemberAt",
                new Class<?>[]{double.class, double.class}, x, (double) rowY)), "picker coordinate did not hit Bob");
        click(x, top(picker) + rowY);
        require(Set.of(bob).equals(field(picker, "callSelection")), "picker did not select exactly Bob");
        click(x, top(picker) + (number(picker, "callConfirmY") + listY) / 2.0);
    }

    void frame(Minecraft mc) throws Exception {
        if (conversation == null) return;
        var current = PhoneOverlay.getCurrentPage();
        var state = GroupVideoClient.state(group.id());
        if ((run.step == Step.END || run.step == Step.RETURN) && run.endedAt == 0 && current == run.page
                && Boolean.TRUE.equals(staticField(PhoneOverlay.class, "callEndDrawn"))
                && staticField(PhoneOverlay.class, "visibleCallEnd") instanceof CallEndSnapshot end
                && end.session().equals(CallEndSnapshot.Session.group(group.id(), run.call))) {
            run.endedAt = end.endedAtNanos();
            run.data.put("endedAtNanos", run.endedAt);
            run.data.put("endFrameDelayNanos", System.nanoTime() - run.endedAt);
            picture(mc, "end");
        }
        if (run.drawn) return;
        switch (run.step) {
            case TOOL -> {
                if (current != conversation) return;
                picture(mc, "conversation");
                if (!host) writeSignal("group-" + run.mode() + "-bob-ready-" + group.id());
            }
            case PICKER -> {
                if (!(current instanceof GroupChatPage picker) || field(picker, "callOrigin") != conversation) return;
                picture(mc, "picker");
            }
            case DIAL -> {
                if (current != conversation || field(conversation, "groupDial") == null) return;
                run.dialAt = (long) field(conversation, "groupDialFirstFrame");
                if (run.dialAt == 0) return;
                run.data.put("dialFirstFrameNanos", run.dialAt);
                picture(mc, "dial");
            }
            case INVITATION -> {
                if (!(current instanceof VideoCallPage page) || !matchesPage(page)
                        || !Boolean.TRUE.equals(field(page, "invitationButtonsDrawn"))) return;
                require(run.call.equals(field(page, "invitationCall")), "Join buttons belong to a different offer");
                picture(mc, "invited");
            }
            case CONNECTED, RESUMED -> {
                if (current != run.page || state == null || state.status() != Status.JOINED
                        || state.members().size() != 2 || !mediaReady()) return;
                if (run.call == null) {
                    run.call = state.call();
                    require(run.voice || !run.call.equals(voice.call), "video reused the voice call UUID");
                }
                checkJoined(state, true);
                if (run.roster == null) {
                    run.roster = state.members();
                    run.data.put("joined", state);
                    run.data.put("remoteVideoTextureObserved", !run.voice);
                    checkLayout();
                }
                picture(mc, run.step == Step.CONNECTED ? "joined" : "restored");
            }
            case MINIMIZED -> {
                if (current != conversation || !suspendedBannerRendered()
                        || GroupVideoClient.elapsedMillis() < run.timerBefore + 1_050) return;
                checkJoined(state, true);
                picture(mc, "minimized");
            }
            case RETURN -> {
                if (current != conversation || run.endedAt == 0) return;
                long delay = System.nanoTime() - run.endedAt;
                require(delay >= 500_000_000L && delay < 2_000_000_000L, "unexpected return delay " + delay);
                run.data.put("returnDelayNanos", delay);
                picture(mc, "returned");
            }
            default -> { return; }
        }
        run.drawn = true;
    }

    private void checkLayout() throws Exception {
        var method = controlMethod(run.page, "hasControl");
        method.setAccessible(true);
        List<String> visible = new ArrayList<>();
        for (Object icon : method.getParameterTypes()[0].getEnumConstants()) {
            if ((boolean) method.invoke(run.page, icon)) visible.add(((Enum<?>) icon).name());
        }
        var expected = run.voice ? Set.of("MINIMIZE", "MIC", "SPEAKER", "HANGUP")
                : Set.of("MINIMIZE", "FLIP", "MIC", "SPEAKER", "HANGUP");
        require(Set.copyOf(visible).equals(expected), "wrong group controls " + visible);
        run.data.put("controls", visible);
    }

    private boolean mediaReady() throws Exception {
        if (run.voice) return !run.page.hasActiveVideo();
        if (!run.page.hasActiveVideo() || !Objects.equals(GroupVideoClient.callId(),
                staticField(PlayerCallRemoteVideoTexture.class, "groupCall"))) return false;
        var feeds = (Map<?, ?>) staticField(PlayerCallRemoteVideoTexture.class, "GROUP");
        Object feed = feeds.get(Actor.player(peer));
        return feed != null && field(feed, "location") != null;
    }

    private boolean matchesPage(VideoCallPage page) {
        return page.matchesGroup(group.id()) && page.isVoiceCall() == run.voice;
    }

    private void checkJoined(Snapshot state, boolean shared) {
        require(state != null && state.status() == Status.JOINED && group.id().equals(state.group())
                && alice.equals(state.host()) && run.call.equals(state.call()) && matchesPage(run.page)
                && GroupVideoClient.isVoice(state) == run.voice, "group session or mode changed " + state);
        checkMembers(state.members(), shared);
        if (shared && run.roster != null) require(run.roster.equals(state.members()), "joined roster changed");
    }

    private void checkMembers(List<Member> members, boolean shared) {
        require(members.size() == (shared ? 2 : 1)
                && members.stream().anyMatch(m -> m.actor().equals(Actor.player(alice)) && m.name().equals("HuhuAlice"))
                && (!shared || members.stream().anyMatch(m -> m.actor().equals(Actor.player(bob))
                        && m.name().equals("HuhuBob"))), "unexpected player roster " + members);
    }

    private List<Outgoing> operations() {
        return List.copyOf(outgoing).stream().skip(run.packetStart).filter(p -> !"SUBSCRIBE".equals(p.operation())).toList();
    }

    private void verifyOpening(List<Outgoing> packets) {
        require(packets.size() == 1, "expected one UI call operation " + packets);
        var p = packets.getFirst();
        require(group.id().equals(p.group()), "operation targeted the wrong group " + p);
        if (host) {
            require(p.operation().equals("Selection") && Objects.equals(p.voice(), run.voice)
                    && p.selected().equals(List.of(bob)) && p.atNanos() - run.dialAt >= 1_000_000_000L,
                    "invalid selection or dial duration " + p);
            run.data.put("dialToSelectionNanos", p.atNanos() - run.dialAt);
        } else {
            require(p.operation().equals(run.voice ? "VoiceMode JOIN" : "JOIN") && run.call.equals(p.call()),
                    "expected one Join for the existing offer " + p);
        }
    }

    private void verifyNoReopen() {
        require(operations().size() == run.beforeMinimize, "minimize/resume emitted extra call operations " + operations());
    }

    private void checkEndOperations() {
        var packets = operations();
        boolean sendsEnd = host || run.voice;
        require(packets.size() == (sendsEnd ? 2 : 1), "unexpected call operations " + packets);
        if (sendsEnd) {
            var end = packets.getLast();
            require(end.operation().equals(host ? "HANGUP" : "LEAVE")
                    && group.id().equals(end.group()) && run.call.equals(end.call()), "wrong end operation " + end);
        }
        run.data.put("outgoing", List.copyOf(outgoing).stream().skip(run.packetStart).toList());
    }

    private static int number(Object page, String name) throws Exception {
        return (int) invoke(page, name, new Class<?>[0]);
    }

    private static int measure(PhonePage page, String method) throws Exception {
        var m = PhonePage.class.getDeclaredMethod(method);
        m.setAccessible(true);
        return (int) m.invoke(page);
    }

    private static int top(PhonePage page) throws Exception {
        return PhoneOverlay.getStatusBarHeight() + measure(page, "contentTop");
    }

    private static int contentHeight(PhonePage page) throws Exception { return measure(page, "contentViewHeight"); }
    private static boolean seen(String name) { return Files.exists(signal(name)); }

    private String callSignal(String event) { return "group-" + event + "-" + group.id() + "-" + run.call; }
    private String key(Run mode) { return role.toLowerCase(Locale.ROOT) + "-group-" + mode.mode(); }

    private void step(Step next) {
        run.step = next;
        run.since = System.nanoTime();
        run.drawn = false;
        note(next.name());
    }

    private void picture(Minecraft mc, String label) throws Exception {
        note(label);
        String name = key(run) + "-" + label + ".png";
        capture(mc, name);
        run.pictures.add(name);
    }

    private void note(String label) {
        var page = PhoneOverlay.getCurrentPage();
        run.views.add(new View(label, System.nanoTime(), GroupVideoClient.elapsedMillis(),
                page == null ? "" : page.getClass().getSimpleName(), System.identityHashCode(page)));
    }

    @Override public String toString() {
        return role + " " + (conversation == null ? setup : run.mode() + " " + run.step
                + " group=" + group.id() + " call=" + run.call + " drawn=" + run.drawn
                + " snapshot=" + GroupVideoClient.state(group.id()));
    }

    static void publish(TwoPlayerGroupCallAcceptance fixture, String role, Path dir, Gson gson,
                        Map<String, Object> checks, String reason) throws Exception {
        String prefix = "Alice".equals(role) ? "alice" : "bob";
        for (boolean voice : new boolean[]{true, false}) {
            Run mode = fixture == null ? new Run(voice) : voice ? fixture.voice : fixture.video;
            String key = prefix + "-group-" + mode.mode();
            String json = key + ".json";
            var evidence = new LinkedHashMap<>(mode.data);
            boolean ok = Boolean.TRUE.equals(evidence.get("ok"));
            evidence.put("ok", ok);
            evidence.put("reason", reason);
            evidence.put("views", mode.views);
            if (fixture != null) {
                evidence.put("group", fixture.group);
                evidence.put("call", mode.call);
                evidence.put("identities", Map.of("HuhuAlice", fixture.alice, "HuhuBob", fixture.bob));
                evidence.put("role", fixture.role);
                evidence.put("substate", fixture.toString());
                if (!ok && (mode == fixture.run)) evidence.put("outgoing", fixture.operations());
            }
            Files.writeString(dir.resolve(json), gson.toJson(evidence));
            var files = new ArrayList<>(mode.pictures);
            files.addFirst(json);
            checks.put(key, Map.of("status", ok ? "passed" : "failed", "evidence", files));
        }
    }
}
