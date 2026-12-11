package com.huhutalk.client.voice;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.voice.GroupVideoLayout;
import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.common.voice.VoiceActivityDetector;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import com.huhutalk.network.GroupVideoPayloads.Action;
import com.huhutalk.network.GroupVideoPayloads.MaidCamera;
import com.huhutalk.network.GroupVideoPayloads.MaidFrame;
import com.huhutalk.network.GroupVideoPayloads.Speech;
import com.huhutalk.network.GroupVideoPayloads.Transcript;
import com.huhutalk.network.GroupVideoPayloads.JoinedTranscript;
import com.huhutalk.network.GroupVideoPayloads.JoinedTranscriptV2;
import com.huhutalk.network.GroupVideoPayloads.LocalTranscript;
import com.huhutalk.network.GroupVideoPayloads.TranscriptReceipt;
import com.huhutalk.network.GroupVideoPayloads.VisibleLine;
import com.huhutalk.network.GroupVideoPayloads.Request;
import com.huhutalk.network.GroupVideoPayloads.Snapshot;
import com.huhutalk.network.GroupVideoPayloads.Status;
import com.huhutalk.network.S2CPlayerCallMediaPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Authoritative roster, per-source media state and local audio controls for a group call. */
public final class GroupVideoClient {
    private static com.huhutalk.network.GroupVideoPayloads.FloorState floor;
    private static int interrupt;
    private static int lastTrackedTurn;
    private static long nextActivitySignal;
    private static CallAudioPlayer trackedAudio;
    private static boolean voiceActivity;
    private static boolean reportedBusy;
    private static Object audioRoom = new Object();

    private static final int AUDIO_QUEUE = 6;
    private static final long AUDIO_PERIOD = PlayerCallMediaFrame.AUDIO_FRAME_MILLIS * 1_000_000L;
    private static final PlayerCallPcmDevice DEVICE = new PlayerCallPcmDevice(true);
    private static final LinkedHashMap<UUID, Snapshot> OFFERS = new LinkedHashMap<>();
    private static final Map<Actor, Stream> STREAMS = new HashMap<>();
    private static final Map<UUID, CallAudioPlayer> MAID_AUDIO = new HashMap<>();
    private static final VoiceActivityDetector SPEECH = new VoiceActivityDetector();
    private static final CallSpeechInput RECOGNIZER = new CallSpeechInput();
    private static PendingSpeech pendingSpeech;
    private static boolean manualMode;
    private static boolean speechKeyDown;
    private static String speechResult;
    private static String recognizedText = "";
    private static com.huhutalk.network.GroupVideoPayloads.Progress replyProgress;
    private static long awaitingReceipt;
    private static long receiptDeadline;
    private static final String STT_STATUS = "gui.huhutalk.group_video.stt_";
    private static long levelAt;
    private static float microphoneLevel = -100;
    private record PendingSpeech(UUID call, UUID join, long generation, byte[] pcm) {}
    private static long maidVideoSequence;
    private static Snapshot active;
    private static final CallModes MODES = new CallModes();

    record CallKey(UUID group, UUID call) {
        static CallKey of(Snapshot state) {
            return new CallKey(state.group(), state.call());
        }
    }

    static final class CallModes {
        private final Map<UUID, CallKey> invites = new HashMap<>();
        private CallKey joinedVoice;
        // The optional mode marker immediately precedes its snapshot on the same connection.
        private CallKey pendingMarker;
        private final Map<UUID, CallKey> requests = new HashMap<>();
        private final LinkedHashMap<CallKey, Boolean> ended = new LinkedHashMap<>();

        void mark(CallKey key) {
            pendingMarker = key;
        }

        void reopen(UUID group, UUID call) {
            ended.keySet().removeIf(key -> key.group().equals(group) && (call == null || key.call().equals(call)));
        }

        void request(UUID group, UUID call) {
            requests.put(group, new CallKey(group, call));
        }

        boolean consume(CallKey key) {
            boolean marked = key.equals(pendingMarker);
            pendingMarker = null;
            return marked;
        }

        boolean expectsVoice(CallKey key) {
            CallKey voiceRequest = requests.get(key.group());
            return key.equals(joinedVoice) || key.equals(invites.get(key.group()))
                    || voiceRequest != null && voiceRequest.group().equals(key.group())
                    && (voiceRequest.call() == null || voiceRequest.equals(key));
        }

        void joined(CallKey key, boolean voice) {
            joinedVoice = voice ? key : null;
            forgetOffer(key.group());
            resolve(key);
        }

        void invited(CallKey key, boolean voice) {
            if (voice) invites.put(key.group(), key);
            else forgetOffer(key.group());
            resolve(key);
        }

        void resolve(CallKey key) {
            CallKey request = requests.get(key.group());
            if (request != null && (key.call() == null || request.call() == null || request.equals(key))) {
                requests.remove(key.group());
            }
        }

        void forgetOffer(UUID group) { invites.remove(group); }

        boolean isVoice(CallKey key) {
            return key.equals(joinedVoice) || key.equals(invites.get(key.group()));
        }

        boolean matchesInvitation(Snapshot state, UUID group, UUID call, boolean voice) {
            return state != null && state.status() == Status.INVITED && state.call() != null
                    && group.equals(state.group()) && (call == null || call.equals(state.call()))
                    && isVoice(CallKey.of(state)) == voice;
        }

        boolean ended(CallKey key) { return ended.containsKey(key); }

        void end(CallKey key) {
            if (key.call() == null) return;
            ended.put(key, true);
            if (ended.size() > 64) ended.pollFirstEntry();
        }

        void endJoined() { joinedVoice = null; }

        void reset() {
            invites.clear();
            requests.clear();
            ended.clear();
            joinedVoice = pendingMarker = null;
        }
    }

    public static boolean voiceAvailable() {
        var connection = Minecraft.getInstance().getConnection();
        return available() && connection != null
                && NetworkRegistry.hasChannel(connection, com.huhutalk.network.GroupVideoPayloads.VoiceMode.TYPE.id());
    }

    public static void receiveVoiceMode(com.huhutalk.network.GroupVideoPayloads.VoiceMode packet) {
        if (!voiceAvailable() || packet.call() == null) return;
        MODES.mark(new CallKey(packet.group(), packet.call()));
    }

    public static boolean isVoice(Snapshot state) {
        return state != null && MODES.isVoice(CallKey.of(state));
    }

    public static boolean isActiveVoice() { return isVoice(active); }

    /** Only maids that have joined the active call, independent of the visible video page. */
    public static boolean isMaidInCall(String stableId) {
        if (active == null || stableId == null) return false;
        for (Member member : active.members()) {
            if (member.actor().kind() == Kind.MAID && member.actor().id().toString().equals(stableId)) return true;
        }
        return false;
    }

    public static boolean matchesInvitation(Snapshot state, UUID group, UUID call, boolean voice) {
        return MODES.matchesInvitation(state, group, call, voice);
    }
    private static int subscribedPage = -1;
    private static long audioSequence, videoSequence, joinedAt, nextAudio;
    private static long transcriptSequence;
    private static final java.util.ArrayDeque<VisibleLine> visibleLines = new java.util.ArrayDeque<>();

    public static void submitText(UUID group, String text) {
        submitText(group, text, 0);
    }

    public static void submitText(UUID group, String text, long quote) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null
                || active == null || floor == null || !active.group().equals(group)
                || !active.call().equals(floor.call()) || text.isBlank() || text.length() > Transcript.MAX_TEXT) return;
        int version = transcriptVersion(NetworkRegistry.hasChannel(connection, JoinedTranscript.TYPE.id()),
                NetworkRegistry.hasChannel(connection, JoinedTranscriptV2.TYPE.id()));
        if (version == 2) {
            PacketDistributor.sendToServer(new JoinedTranscriptV2(floor.call(), floor.join(),
                    floor.generation(), ++transcriptSequence, text.strip(), quote));
        } else if (version == 1 && quote == 0) {
            PacketDistributor.sendToServer(new JoinedTranscript(floor.call(), floor.join(),
                    floor.generation(), ++transcriptSequence, text.strip()));
        }
    }

    public static int transcriptVersion(boolean v1, boolean v2) {
        return v2 ? 2 : v1 ? 1 : 0;
    }

    public static java.util.List<VisibleLine> visibleLines(UUID group) {
        if (active == null || floor == null || !active.group().equals(group)) return java.util.List.of();
        return visibleLines.stream().filter(line -> line.call().equals(floor.call()) && line.join().equals(floor.join()))
                .toList();
    }

    public static void receiveVisibleLine(VisibleLine line) {
        if (floor == null || !line.call().equals(floor.call()) || !line.join().equals(floor.join())) return;
        if (line.sequence() == 0) {
            visibleLines.clear();
            return;
        }
        visibleLines.addFirst(line);
        if (visibleLines.size() > 64) visibleLines.removeLast();
    }
    private static boolean muted, playbackMuted;

    private GroupVideoClient() {}

    public static boolean available() {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        return mc.player != null && connection != null
                && NetworkRegistry.hasChannel(connection, Request.TYPE.id())
                && NetworkRegistry.hasChannel(connection, Snapshot.TYPE.id())
                && NetworkRegistry.hasChannel(connection, C2SPlayerCallMediaPacket.TYPE.id())
                && NetworkRegistry.hasChannel(connection, S2CPlayerCallMediaPacket.TYPE.id())
                && NetworkRegistry.hasChannel(connection, MaidFrame.TYPE.id())
                && NetworkRegistry.hasChannel(connection, Transcript.TYPE.id())
                && NetworkRegistry.hasChannel(connection, Speech.TYPE.id());
    }

    public static Snapshot state(UUID group) {
        return active != null && active.group().equals(group) ? active : OFFERS.get(group);
    }

    static Snapshot activeSession() {
        return active != null && active.call() != null && active.status() == Status.JOINED
                && available() && Minecraft.getInstance().getConnection().getConnection().isConnected()
                ? active : null;
    }

    private static CallEndSnapshot lastEnd;

    public static CallEndSnapshot lastEnd() { return lastEnd; }

    public static UUID callId() { return active == null ? null : active.call(); }

    public static long elapsedMillis() {
        return active == null ? 0 : (System.nanoTime() - joinedAt) / 1_000_000L;
    }

    public static boolean selectionAvailable() {
        var connection = Minecraft.getInstance().getConnection();
        return available() && connection != null && NetworkRegistry.hasChannel(connection,
                com.huhutalk.network.GroupVideoPayloads.Selection.TYPE.id());
    }

    public static void openSelected(UUID group, boolean voice, List<UUID> members) {
        if (!selectionAvailable() || voice && !voiceAvailable()) return;
        OFFERS.remove(group);
        MODES.reopen(group, null);
        if (voice) MODES.request(group, null);
        PacketDistributor.sendToServer(new com.huhutalk.network.GroupVideoPayloads.Selection(group, voice, members));
    }

    public static void open(UUID group) {
        open(group, false);
    }

    public static void open(UUID group, boolean voice) {
        if (voice ? !voiceAvailable() : !available()) return;
        Snapshot joined = activeSession();
        if (joined != null && joined.group().equals(group)) return;
        Snapshot old = OFFERS.get(group);
        if (old != null && old.status() != Status.INVITED) OFFERS.remove(group);
        MODES.reopen(group, null);
        if (voice) {
            MODES.request(group, null);
            PacketDistributor.sendToServer(new com.huhutalk.network.GroupVideoPayloads.VoiceMode(group, null));
        } else PacketDistributor.sendToServer(new Request(Action.OPEN, group, null, -1));
    }

    public static void action(UUID group, Action action) {
        Snapshot state = state(group);
        if (available() && state != null && state.call() != null) {
            if (action == Action.JOIN && isVoice(state)) {
                if (voiceAvailable()) {
                    MODES.request(group, state.call());
                    PacketDistributor.sendToServer(
                            new com.huhutalk.network.GroupVideoPayloads.VoiceMode(group, state.call()));
                }
            } else PacketDistributor.sendToServer(new Request(action, group, state.call(), -1));
        }
    }

    public static List<MaidCamera> cameras() { return active == null ? List.of() : active.cameras(); }

    public static void manageMaid(UUID group, UUID maid, boolean join) {
        Snapshot state = state(group);
        if (available() && state != null && state.status() == Status.JOINED) {
            PacketDistributor.sendToServer(new Request(join ? Action.JOIN_MAID : Action.LEAVE_MAID,
                    group, state.call(), -1, maid));
        }
    }

    public static void receive(Snapshot state) {
        CallKey key = CallKey.of(state);
        boolean markedVoice = MODES.consume(key);
        boolean sameActive = active != null && key.equals(CallKey.of(active));
        if (MODES.ended(key) && (state.status() == Status.JOINED || state.status() == Status.INVITED)) return;
        switch (state.status()) {
            case JOINED -> {
                if (state.call() == null || !sameActive && !markedVoice && MODES.expectsVoice(key)) return;
                boolean voice = sameActive ? isActiveVoice() : markedVoice;
                if (!sameActive) {
                    if (active != null) MODES.end(CallKey.of(active));
                    endMedia();
                    lastEnd = null;
                    joinedAt = System.nanoTime();
                    VoiceAudioFocus.setGroupVideoActive(true);
                    DEVICE.start();
                }
                if (sameActive && !active.members().equals(state.members())) resetMicrophoneActivity();
                MODES.joined(key, voice);
                active = state;
                if (trackedAudio != null && !isMaidInCall(trackedAudio.maidId())) {
                    trackedAudio.reset();
                    trackedAudio = null;
                }
                OFFERS.remove(state.group());
                STREAMS.keySet().removeIf(actor -> !isMember(actor));
                MAID_AUDIO.entrySet().removeIf(entry -> {
                    if (isMember(Actor.maid(entry.getKey()))) return false;
                    entry.getValue().reset();
                    return true;
                });
                if (!hasMaid()) resetMicrophoneActivity();
                refreshSubscription();
            }
            case ENDED -> {
                MODES.end(key);
                MODES.resolve(key);
                if (sameActive) {
                    String call = state.call().toString();
                    lastEnd = new CallEndSnapshot(CallEndSnapshot.Session.group(state.group(), state.call()),
                            call, System.nanoTime(), "gui.huhutalk.group_video.ended");
                    endMedia();
                }
                Snapshot offer = OFFERS.get(state.group());
                if (offer != null && key.equals(CallKey.of(offer))
                        || offer == null && (sameActive || displaying(state.group()))) {
                    MODES.forgetOffer(state.group());
                    OFFERS.put(state.group(), state);
                    trimOffers();
                }
            }
            case INVITED -> {
                if (sameActive || state.call() == null) return;
                Snapshot previous = OFFERS.get(state.group());
                if (previous != null && key.equals(CallKey.of(previous)) && previous.status() == Status.ENDED) return;
                if (!markedVoice && MODES.expectsVoice(key)) {
                    if (previous == null || !key.equals(CallKey.of(previous))) return;
                    markedVoice = MODES.isVoice(key);
                }
                MODES.invited(key, markedVoice);
                OFFERS.put(state.group(), state);
                trimOffers();
                if ((previous == null || !state.call().equals(previous.call()))
                        && !HuhuTalkClientSettings.isDndEnabled()
                        && !displaying(state.group())) {
                    var player = Minecraft.getInstance().player;
                    if (player != null) player.displayClientMessage(
                            Component.translatable("gui.huhutalk.group_video.incoming", state.name()), true);
                }
            }
            case BUSY, UNAVAILABLE -> {
                Snapshot previous = OFFERS.get(state.group());
                MODES.resolve(key);
                if (previous == null || previous.status() != Status.INVITED) {
                    OFFERS.put(state.group(), state);
                    trimOffers();
                }
                var player = Minecraft.getInstance().player;
                if (player != null) player.displayClientMessage(Component.translatable(
                        state.status() == Status.BUSY ? "gui.huhutalk.group_video.busy"
                                : "gui.huhutalk.group_video.unavailable"), true);
            }
        }
        PhoneOverlay.requestRedraw();
    }

    private static boolean displaying(UUID group) {
        return PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && page.matchesGroup(group);
    }

    private static void trimOffers() {
        if (OFFERS.size() > 32) MODES.forgetOffer(OFFERS.pollFirstEntry().getKey());
    }

    public static void refreshSubscription() {
        if (active == null || isActiveVoice() || !available()) return;
        int page = displaying(active.group()) && PhoneOverlay.getCurrentPage() instanceof VideoCallPage video
                ? video.groupPage() : -1;
        if (subscribedPage != page) {
            subscribedPage = page;
            PacketDistributor.sendToServer(new Request(Action.SUBSCRIBE, active.group(), active.call(), page));
        }
        List<Member> visible = visibleMembers();
        STREAMS.forEach((id, stream) -> {
            if (!contains(visible, id)) stream.clearVideo();
        });
    }

    public static List<Member> visibleMembers() {
        if (active == null || isActiveVoice() || subscribedPage < 0 || !displaying(active.group())) return List.of();
        return GroupVideoLayout.page(active.members(), subscribedPage);
    }

    public static boolean receiveMedia(PlayerCallMediaFrame frame) {
        if (!frame.callId().equals(callId())) return false;
        Actor source = Actor.player(frame.peer());
        if (!isMember(source) || source.id().equals(Minecraft.getInstance().player.getUUID())) return true;
        if (frame.kind() == PlayerCallMediaFrame.Kind.AUDIO) {
            var stream = STREAMS.computeIfAbsent(source, ignored -> new Stream());
            if (frame.sequence() > stream.audioIn) {
                stream.audioIn = frame.sequence();
                if (!playbackMuted) {
                    if (stream.audio.size() == AUDIO_QUEUE) stream.audio.removeFirst();
                    stream.audio.addLast(frame.data());
                }
            }
        } else if (contains(visibleMembers(), source)) {
            STREAMS.computeIfAbsent(source, ignored -> new Stream()).receiveVideo(frame);
        }
        return true;
    }

    public static void receiveMaidVideo(PlayerCallMediaFrame frame) {
        if (isActiveVoice() || !frame.callId().equals(callId()) || frame.kind() != PlayerCallMediaFrame.Kind.VIDEO) return;
        Actor source = Actor.maid(frame.peer());
        if (contains(visibleMembers(), source)) STREAMS.computeIfAbsent(source, ignored -> new Stream()).receiveVideo(frame);
    }

    public static com.huhutalk.network.GroupVideoPayloads.FloorState floorState() { return floor; }

    public static void receiveFloor(com.huhutalk.network.GroupVideoPayloads.FloorState state) {
        if (!state.call().equals(callId())) return;
        if (floor != null && state.generation() < floor.generation()) return;
        if (floor == null || state.generation() != floor.generation() || state.cutoff() > floor.cutoff()) {
            if (trackedAudio != null && (floor == null || state.generation() != floor.generation()
                    || trackedAudio.turn() <= state.cutoff())) trackedAudio.reset();
        }
        if (floor == null) {
            MAID_AUDIO.values().forEach(CallAudioPlayer::reset);
            MAID_AUDIO.clear();
        }
        if (floor == null || !state.join().equals(floor.join()) || state.generation() != floor.generation()) {
            replyProgress = null;
            resetMicrophoneActivity();
            nextActivitySignal = 0;
            reportedBusy = false;
        }
        floor = state;
    }

    public static void interruptMaids() {
        if (active == null) return;
        if (trackedAudio != null) trackedAudio.reset();
        MAID_AUDIO.values().forEach(CallAudioPlayer::reset);
        if (floor != null && interrupt <= floor.interrupt()) {
            floorInput(com.huhutalk.network.GroupVideoPayloads.FloorAction.INTERRUPT, ++interrupt);
        }
    }

    public static void idleSettings(boolean enabled, int frequency) {
        if (floor != null && floor.manage()) floorInput(
                com.huhutalk.network.GroupVideoPayloads.FloorAction.SETTINGS, (enabled ? 2 : 0) + frequency - 1);
    }

    private static void floorInput(com.huhutalk.network.GroupVideoPayloads.FloorAction action, int value) {
        PacketDistributor.sendToServer(new com.huhutalk.network.GroupVideoPayloads.FloorInput(
                floor.call(), floor.join(), floor.generation(), action, value));
    }

    public static void receiveTracked(com.huhutalk.network.GroupVideoPayloads.TrackedSpeech packet) {
        Speech speech = packet.speech();
        var state = floor;
        if (state == null || !speech.call().equals(callId()) || !packet.join().equals(state.join())
                || packet.generation() != state.generation() || speech.turn() <= state.cutoff()
                || interrupt > state.interrupt() || !isMember(Actor.maid(speech.maid()))) return;
        long now = System.nanoTime();
        if (speech.index() == 0 && speech.turn() > lastTrackedTurn) {
            lastTrackedTurn = speech.turn();
            if (trackedAudio != null) trackedAudio.reset();
            trackedAudio = new CallAudioPlayer(new CallAudioPlayer.Listener() {
                @Override public void onPlayed(int turn, int part) { terminal(true); }
                @Override public void onFailure() { terminal(false); }

                private void terminal(boolean played) {
                    if (floor != null && state.join().equals(floor.join())
                            && state.generation() == floor.generation() && speech.turn() > floor.cutoff()
                            && interrupt <= floor.interrupt()) {
                        floorInput(played ? com.huhutalk.network.GroupVideoPayloads.FloorAction.PLAYED
                                : com.huhutalk.network.GroupVideoPayloads.FloorAction.FAILED, speech.turn());
                    }
                }
            }, true, audioRoom);
            trackedAudio.beginPiece(speech.maid().toString(), speech.turn(), 0, speech.ref(), now);
            trackedAudio.setPlaybackMuted(playbackMuted);
        }
        if (trackedAudio != null && trackedAudio.turn() == speech.turn()
                && speech.maid().toString().equals(trackedAudio.maidId())) {
            trackedAudio.acceptChunk(speech.turn(), 0, speech.ref(), speech.index(),
                    VoiceProtocol.chunkCount(speech.ref().byteSize()), speech.data(), now);
        }
    }

    public static void receiveSpeech(Speech speech) {
        if (floor != null) return;
        if (!speech.call().equals(callId()) || !isMember(Actor.maid(speech.maid()))) return;
        CallAudioPlayer audio = MAID_AUDIO.computeIfAbsent(speech.maid(), id ->
                new CallAudioPlayer(new CallAudioPlayer.Listener() {
                    @Override public void onPlayed(int turn, int part) {}
                    @Override public void onFailure() {
                        com.huhutalk.HuhuTalk.LOGGER.debug("Group video playback failed for {}", id);
                    }
                }, false, audioRoom));
        audio.setPlaybackMuted(playbackMuted);
        long now = System.nanoTime();
        if (speech.index() == 0) audio.beginPiece(speech.maid().toString(), speech.turn(), 0, speech.ref(), now);
        audio.acceptChunk(speech.turn(), 0, speech.ref(), speech.index(),
                VoiceProtocol.chunkCount(speech.ref().byteSize()), speech.data(), now);
    }

    private static boolean isMember(Actor actor) {
        return active != null && contains(active.members(), actor);
    }

    private static boolean hasMaid() {
        return active != null && active.members().stream().anyMatch(m -> m.actor().kind() == Kind.MAID);
    }

    private static boolean contains(List<Member> members, Actor actor) {
        return members.stream().anyMatch(m -> m.actor().equals(actor));
    }

    public static byte[] pollJpeg(Actor actor) {
        Stream stream = STREAMS.get(actor);
        if (stream == null) return null;
        byte[] jpeg = stream.jpeg;
        stream.jpeg = null;
        return jpeg;
    }

    public static void publishJpeg(UUID id, byte[] jpeg) {
        if (isActiveVoice() || !id.equals(callId()) || !available() || jpeg.length == 0
                || jpeg.length > PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES) return;
        publishJpeg(id, id, jpeg, videoSequence++, false);
    }

    public static void publishMaidJpeg(UUID call, UUID maid, byte[] jpeg) {
        if (isActiveVoice() || !call.equals(callId()) || !available() || jpeg.length == 0
                || jpeg.length > PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES
                || cameras().stream().noneMatch(camera -> camera.maid().equals(maid))) return;
        publishJpeg(call, maid, jpeg, maidVideoSequence++, true);
    }

    private static void publishJpeg(UUID call, UUID source, byte[] jpeg, long sequence, boolean maid) {
        int fragmentSize = PlayerCallMediaFrame.MAX_VIDEO_FRAGMENT_BYTES;
        int count = (jpeg.length + fragmentSize - 1) / fragmentSize;
        for (int i = 0; i < count; i++) {
            var frame = new PlayerCallMediaFrame(call, source, PlayerCallMediaFrame.Kind.VIDEO, sequence, i, count,
                    Arrays.copyOfRange(jpeg, i * fragmentSize, Math.min(jpeg.length, (i + 1) * fragmentSize)));
            if (maid) PacketDistributor.sendToServer(new MaidFrame(frame));
            else PacketDistributor.sendToServer(new C2SPlayerCallMediaPacket(frame));
        }
    }

    private static void send(PlayerCallMediaFrame.Kind kind, long sequence, int index, int count, byte[] data) {
        UUID id = callId();
        PacketDistributor.sendToServer(new C2SPlayerCallMediaPacket(
                new PlayerCallMediaFrame(id, id, kind, sequence, index, count, data)));
    }

    public static void tick() {
        if (active == null) return;
        if (!available()) {
            reset();
            return;
        }
        refreshSubscription();
        var connection = Minecraft.getInstance().getConnection();
        boolean localStt = floor != null && hasMaid() && supportsLocalSpeech(connection);
        var settings = HuhuTalkClientSettings.callMicrophone();
        boolean manual = localStt && !settings.automatic();
        if (manual != manualMode) {
            resetMicrophoneActivity();
            manualMode = manual;
        }
        boolean held = manual && !muted && Minecraft.getInstance().screen == null
                && com.huhutalk.event.ClientModEvents.QUICK_VOICE.isDown();
        if (held && !speechKeyDown) {
            SPEECH.startManual();
            reportActivity();
        } else if (!held && speechKeyDown) {
            completeSpeech(SPEECH.stopManual(), localStt);
        }
        speechKeyDown = held;
        // Extra headroom at onset reduces pickup from maid playback; PTT and louder speech may interrupt.
        int playbackHeadroom = !manual && !SPEECH.isTriggered() && trackedAudio != null
                && trackedAudio.hasActivePiece() && !playbackMuted ? 8 : 0;
        SPEECH.configure(settings.thresholdDbfs() + playbackHeadroom, settings.silenceMillis());
        byte[] frame;
        while ((frame = DEVICE.pollCapturedFrame()) != null) {
            if (!muted) {
                send(PlayerCallMediaFrame.Kind.AUDIO, audioSequence++, 0, 1, frame);
                microphoneLevel = VoiceActivityDetector.frameDbfs(frame);
                levelAt = System.nanoTime();
                if (!manual || held && SPEECH.isTriggered()) observeMicrophoneActivity(frame, localStt);
            }
        }
        long now = System.nanoTime();
        if (awaitingReceipt != 0 && now - receiptDeadline >= 0) {
            awaitingReceipt = 0;
            speechResult = STT_STATUS + "no_receipt";
        }
        if (floor != null && now - nextActivitySignal >= 0) {
            boolean busy = !muted && (voiceActivity || SPEECH.isTriggered() || RECOGNIZER.isBusy()
                    || pendingSpeech != null);
            floorInput(busy ? com.huhutalk.network.GroupVideoPayloads.FloorAction.ACTIVITY
                    : com.huhutalk.network.GroupVideoPayloads.FloorAction.QUIET, 0);
            reportedBusy = busy;
            nextActivitySignal = now + 500_000_000L;
            voiceActivity = false;
        }
        if (localStt && pendingSpeech != null && !RECOGNIZER.isBusy()) recognizePending();
        if (trackedAudio != null) trackedAudio.tick(now);
        MAID_AUDIO.values().forEach(audio -> audio.tick(now));
        if (nextAudio == 0 || now - nextAudio > AUDIO_PERIOD * AUDIO_QUEUE) nextAudio = now;
        while (now - nextAudio >= 0) {
            nextAudio += AUDIO_PERIOD;
            if (!playbackMuted) playMixedFrame();
        }
    }

    private static void observeMicrophoneActivity(byte[] frame, boolean localStt) {
        var event = SPEECH.accept(frame, 0, frame.length);
        if (SPEECH.isTriggered() || event == VoiceActivityDetector.Event.COMPLETED) reportActivity();
        completeSpeech(event, localStt);
    }

    private static void reportActivity() {
        voiceActivity = true;
        if (floor != null && !reportedBusy) {
            floorInput(com.huhutalk.network.GroupVideoPayloads.FloorAction.ACTIVITY, 0);
            reportedBusy = true;
            nextActivitySignal = System.nanoTime() + 500_000_000L;
        }
    }

    private static void completeSpeech(VoiceActivityDetector.Event event, boolean localStt) {
        if (event == VoiceActivityDetector.Event.DISCARDED) {
            if (localStt && pendingSpeech == null && !RECOGNIZER.isBusy() && awaitingReceipt == 0) {
                speechResult = STT_STATUS + "too_short";
                recognizedText = "";
            }
        } else if (event == VoiceActivityDetector.Event.COMPLETED) {
            if (localStt && floor != null && pendingSpeech == null) {
                pendingSpeech = new PendingSpeech(floor.call(), floor.join(), floor.generation(), SPEECH.audio());
            }
            SPEECH.cancel();
        }
    }

    private static void recognizePending() {
        PendingSpeech speech = pendingSpeech;
        pendingSpeech = null;
        recognizedText = "";
        awaitingReceipt = 0;
        RECOGNIZER.recognizePcm(speech.pcm(), new CallSpeechInput.Listener() {
            @Override public void onTranscript(String text, int turn, long epoch) {
                if (!currentSpeech(speech)) return;
                recognizedText = text;
                long sequence = ++transcriptSequence;
                var connection = Minecraft.getInstance().getConnection();
                if (!supportsLocalSpeech(connection)) {
                    speechResult = STT_STATUS + "unavailable";
                    return;
                }
                if (NetworkRegistry.hasChannel(connection, TranscriptReceipt.TYPE.id())) {
                    awaitingReceipt = sequence;
                    receiptDeadline = System.nanoTime() + 5_000_000_000L;
                    speechResult = STT_STATUS + "sending";
                } else {
                    speechResult = STT_STATUS + "sent";
                }
                var input = new JoinedTranscriptV2(speech.call(), speech.join(), speech.generation(), sequence, text, 0);
                PacketDistributor.sendToServer(new LocalTranscript(input));
                // Recognition finished. Release the director from this client's speech hold immediately.
                if (!SPEECH.isTriggered() && pendingSpeech == null) {
                    floorInput(com.huhutalk.network.GroupVideoPayloads.FloorAction.QUIET, 0);
                    voiceActivity = reportedBusy = false;
                }
            }

            @Override public void onFailure(String reason, int turn, long epoch) {
                if (currentSpeech(speech)) speechResult = reason;
            }
        });
    }

    private static boolean currentSpeech(PendingSpeech speech) {
        return active != null && !muted && floor != null && floor.call().equals(speech.call())
                && floor.join().equals(speech.join()) && floor.generation() == speech.generation();
    }

    private static boolean supportsLocalSpeech(net.minecraft.client.multiplayer.ClientPacketListener connection) {
        return connection != null && NetworkRegistry.hasChannel(connection, LocalTranscript.TYPE.id());
    }

    public static void receiveTranscriptReceipt(TranscriptReceipt receipt) {
        if (floor == null || !floor.call().equals(receipt.call()) || !floor.join().equals(receipt.join())
                || awaitingReceipt == 0 || receipt.sequence() != awaitingReceipt) return;
        awaitingReceipt = 0;
        speechResult = STT_STATUS + (receipt.accepted() ? "received" : "rejected");
    }

    public static void receiveProgress(com.huhutalk.network.GroupVideoPayloads.Progress incoming) {
        if (floor == null || !floor.call().equals(incoming.call()) || !floor.join().equals(incoming.join())
                || replyProgress != null && incoming.sequence() < replyProgress.sequence()) return;
        replyProgress = incoming;
        com.huhutalk.client.render.PhoneScreenTarget.markDirty();
    }

    public static Component speechStatus() {
        if (!hasMaid()) return Component.translatable(STT_STATUS + "no_maid");
        if (replyProgress != null && !SPEECH.isTriggered() && !RECOGNIZER.isBusy() && pendingSpeech == null) {
            String key = switch (replyProgress.phase()) {
                case IDLE -> null;
                case DIRECTING -> "gui.huhutalk.group_video.reply_directing";
                case THINKING -> "message.huhutalk.voice_call.thinking";
                case SYNTHESIZING -> "message.huhutalk.voice_call.synthesizing";
                case PLAYING -> "message.huhutalk.voice_call.speaking";
            };
            if (key != null) return Component.translatable(key);
        }
        if (muted) return Component.translatable(STT_STATUS + "muted");
        if (floor == null) return Component.translatable(STT_STATUS + "connecting");
        if (!supportsLocalSpeech(Minecraft.getInstance().getConnection())) {
            return Component.translatable(STT_STATUS + "unavailable");
        }
        var failure = DEVICE.failure(PlayerCallPcmDevice.Direction.INPUT);
        if (failure != null) {
            return Component.translatable(switch (failure) {
                case BUSY -> "message.huhutalk.voice_call.mic_busy";
                case NO_DEVICE -> "message.huhutalk.voice_call.no_mic";
                case DEVICE_ERROR -> STT_STATUS + "mic_error";
            });
        }
        if (SPEECH.isTriggered()) return Component.translatable(STT_STATUS + "recording");
        if (RECOGNIZER.isBusy() || pendingSpeech != null) {
            return Component.translatable("message.huhutalk.voice_call.recognizing");
        }
        if (speechResult != null) return Component.translatable(speechResult);
        if (levelAt == 0) return Component.translatable(STT_STATUS + "opening");
        if (!HuhuTalkClientSettings.callMicrophone().automatic()) {
            return Component.translatable(STT_STATUS + "push_to_talk",
                    com.huhutalk.event.ClientModEvents.QUICK_VOICE.getTranslatedKeyMessage());
        }
        return Component.translatable(STT_STATUS + "listening", microphoneLevel());
    }

    public static String recognizedSpeech() { return recognizedText; }

    public static int microphoneLevel() {
        return !muted && System.nanoTime() - levelAt < 500_000_000L ? Math.round(microphoneLevel) : -100;
    }

    private static void resetMicrophoneActivity() {
        SPEECH.cancel();
        RECOGNIZER.cancel();
        pendingSpeech = null;
        speechKeyDown = false;
        speechResult = null;
        recognizedText = "";
        awaitingReceipt = 0;
        levelAt = 0;
    }

    private static void playMixedFrame() {
        int[] sums = null;
        for (Stream stream : STREAMS.values()) {
            byte[] pcm = stream.audio.pollFirst();
            if (pcm == null) continue;
            if (sums == null) sums = new int[pcm.length / 2];
            for (int i = 0; i < sums.length; i++) {
                sums[i] += (pcm[2 * i] & 0xff) | (pcm[2 * i + 1] << 8);
            }
        }
        if (sums == null) return;
        byte[] mixed = new byte[PlayerCallMediaFrame.AUDIO_FRAME_BYTES];
        for (int i = 0; i < sums.length; i++) {
            int sample = Math.clamp(sums[i], Short.MIN_VALUE, Short.MAX_VALUE);
            mixed[2 * i] = (byte) sample;
            mixed[2 * i + 1] = (byte) (sample >> 8);
        }
        DEVICE.play(mixed);
    }

    public static boolean isMuted() { return muted; }
    public static boolean isPlaybackMuted() { return playbackMuted; }

    public static void toggleMute() {
        muted = !muted;
        DEVICE.setMuted(muted);
        if (muted) resetMicrophoneActivity();
    }

    public static void togglePlaybackMute() {
        playbackMuted = !playbackMuted;
        DEVICE.setPlaybackMuted(playbackMuted);
        STREAMS.values().forEach(stream -> stream.audio.clear());
        MAID_AUDIO.values().forEach(player -> player.setPlaybackMuted(playbackMuted));
        if (trackedAudio != null) trackedAudio.setPlaybackMuted(playbackMuted);
    }

    public static void reset() {
        lastEnd = null;
        endMedia();
        OFFERS.clear();
        MODES.reset();
    }

    private static void endMedia() {
        active = null;
        MODES.endJoined();
        if (trackedAudio != null) trackedAudio.reset();
        trackedAudio = null;
        floor = null;
        replyProgress = null;
        interrupt = lastTrackedTurn = 0;
        audioRoom = new Object();
        reportedBusy = false;
        nextActivitySignal = 0;
        voiceActivity = false;
        subscribedPage = -1;
        STREAMS.clear();
        MAID_AUDIO.values().forEach(CallAudioPlayer::reset);
        MAID_AUDIO.clear();
        resetMicrophoneActivity();
        audioSequence = videoSequence = maidVideoSequence = nextAudio = 0;
        muted = playbackMuted = false;
        DEVICE.stop();
        DEVICE.setMuted(false);
        DEVICE.setPlaybackMuted(false);
        VoiceAudioFocus.setGroupVideoActive(false);
    }

    private static final class Stream {
        final ArrayDeque<byte[]> audio = new ArrayDeque<>();
        long audioIn = -1, videoIn = -1;
        int next, count;
        ByteArrayOutputStream pending;
        byte[] jpeg;

        void clearVideo() {
            pending = null;
            jpeg = null;
        }

        void receiveVideo(PlayerCallMediaFrame frame) {
            if (frame.fragmentIndex() == 0 && frame.sequence() > videoIn) {
                videoIn = frame.sequence();
                count = frame.fragmentCount();
                next = 0;
                pending = new ByteArrayOutputStream();
            }
            if (pending == null || frame.sequence() != videoIn || frame.fragmentIndex() != next
                    || frame.fragmentCount() != count) return;
            pending.writeBytes(frame.data());
            if (++next == count) {
                jpeg = pending.toByteArray();
                pending = null;
            }
        }
    }
}
