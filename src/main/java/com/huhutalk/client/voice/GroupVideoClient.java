package com.huhutalk.client.voice;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.voice.GroupVideoLayout;
import com.huhutalk.common.voice.VoiceActivityDetector;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.integration.maid.client.MaidCallSpeechBridge;
import com.huhutalk.network.GroupVideoPayloads;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import javax.sound.sampled.LineUnavailableException;
import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import com.huhutalk.network.GroupVideoPayloads.Action;
import com.huhutalk.network.GroupVideoPayloads.Request;
import com.huhutalk.network.GroupVideoPayloads.Snapshot;
import com.huhutalk.network.GroupVideoPayloads.Status;
import com.huhutalk.network.GroupVideoPayloads.VisibleLine;
import com.huhutalk.network.GroupVideoPayloads.MaidCamera;
import com.huhutalk.network.GroupVideoPayloads.MaidFrame;
import com.huhutalk.phone.PhoneOverlay;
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
import com.huhutalk.network.transport.PacketDistributor;

/** Authoritative roster, per-source media state and local audio controls for a group call. */
public final class GroupVideoClient {
    private static final int AUDIO_QUEUE = 6;
    private static final long AUDIO_PERIOD = PlayerCallMediaFrame.AUDIO_FRAME_MILLIS * 1_000_000L;
    private static final AudioFormat FORMAT = new AudioFormat(VoiceAudioInfo.WAV_SAMPLE_RATE,
            VoiceAudioInfo.WAV_BITS_PER_SAMPLE, VoiceAudioInfo.WAV_CHANNELS, true, false);
    private static final PlayerCallPcmDevice DEVICE = new PlayerCallPcmDevice(new PlayerCallPcmDevice.Provider() {
        @Override public TargetDataLine input() throws LineUnavailableException {
            if (!MaidModPresence.isLoaded()) return AudioSystem.getTargetDataLine(FORMAT);
            var selected = CallSpeechInput.configuredMicrophone();
            if (selected == null) throw new LineUnavailableException();
            return selected;
        }
        @Override public SourceDataLine output() throws LineUnavailableException {
            return AudioSystem.getSourceDataLine(FORMAT);
        }
    });
    private static final VoiceActivityDetector SPEECH = new VoiceActivityDetector();
    private static final CallSpeechInput RECOGNIZER = new CallSpeechInput();
    private static GroupVideoPayloads.FloorState floor;
    private static final String STT = "gui.huhutalk.group_video.stt_";
    private static long awaitingReceipt;
    private static long receiptDeadline;
    private static String speechResult;
    private static GroupVideoPayloads.Progress replyProgress;
    private static Component displayedSpeechStatus;
    private static CallAudioPlayer publicAudio;
    private static int publicTurn;

    static boolean matchesPlayback(GroupVideoPayloads.FloorState state, UUID call, UUID join, long generation) {
        return state != null && call.equals(state.call()) && join.equals(state.join())
                && generation == state.generation();
    }

    public static void receiveCaption(GroupVideoPayloads.TrackedCaption caption) {
        var line = caption.line();
        if (publicTurn == caption.turn() && matchesPlayback(floor, line.call(), line.join(), caption.generation())) {
            receiveLine(line);
        }
    }

    public static void receiveTracked(GroupVideoPayloads.TrackedSpeech packet) {
        var speech = packet.speech();
        var state = floor;
        if (leaving || isActiveVoice() || !speech.call().equals(callId())
                || !matchesPlayback(state, speech.call(), packet.join(), packet.generation())
                || speech.turn() <= state.cutoff() || speech.turn() < publicTurn) return;
        long now = System.nanoTime();
        if (speech.turn() > publicTurn) {
            if (speech.index() != 0) return;
            stopPublicAudio();
            publicTurn = speech.turn();
            publicAudio = new CallAudioPlayer(new CallAudioPlayer.Listener() {
                @Override public void onPlayed(int turn, int part) { terminal(GroupVideoPayloads.FloorAction.PLAYED); }
                @Override public void onFailure() { terminal(GroupVideoPayloads.FloorAction.FAILED); }

                private void terminal(GroupVideoPayloads.FloorAction action) {
                    if (!leaving && speech.call().equals(callId()) && publicTurn == speech.turn()
                            && matchesPlayback(floor, speech.call(), packet.join(), packet.generation())) {
                        PacketDistributor.sendToServer(new GroupVideoPayloads.FloorInput(
                                speech.call(), packet.join(), packet.generation(), action, speech.turn()));
                    }
                }
            }, true, state.call());
            publicAudio.beginPiece(speech.maid().toString(), speech.turn(), 0, speech.ref(), now);
            publicAudio.setPlaybackMuted(playbackMuted);
        }
        if (publicAudio != null && speech.maid().toString().equals(publicAudio.maidId())) {
            publicAudio.acceptChunk(speech.turn(), 0, speech.ref(), speech.index(),
                    com.huhutalk.common.voice.VoiceProtocol.chunkCount(speech.ref().byteSize()), speech.data(), now);
        }
    }

    private static void stopPublicAudio() {
        if (publicAudio != null) publicAudio.reset();
        publicAudio = null;
    }
    private static byte[] pendingSpeech;
    private static final RecognitionEpoch recognition = new RecognitionEpoch();
    private static boolean held, requireRelease, leaving, ready, reportedActivity, reportedQuiet, reportedIdleActivity;
    private static long activityAt, transcriptSequence, levelAt;
    private static final TranscriptHistory HISTORY = new TranscriptHistory();
    private static int level = -100;
    private static HuhuTalkClientSettings.GroupMicrophone microphone;

    static final class TranscriptHistory {
        private static final int CAPACITY = 64;
        private final ArrayDeque<VisibleLine> lines = new ArrayDeque<>();
        private VisibleLine selected;

        boolean receive(UUID call, UUID join, VisibleLine line) {
            if (!line.call().equals(call) || !line.join().equals(join) || line.sequence() <= 0
                    || !lines.isEmpty() && line.sequence() <= lines.getFirst().sequence()) return false;
            lines.addFirst(line);
            if (lines.size() > CAPACITY && lines.removeLast().equals(selected)) selected = null;
            return true;
        }

        List<VisibleLine> lines() {
            return List.copyOf(lines);
        }

        boolean toggle(VisibleLine line) {
            if (!lines.contains(line)) return false;
            selected = line.equals(selected) ? null : line;
            return true;
        }

        long quote(UUID call, UUID join) {
            return selected != null && selected.call().equals(call) && selected.join().equals(join)
                    ? selected.sequence() : 0;
        }

        long takeQuote(UUID call, UUID join) {
            long quote = quote(call, join);
            if (quote != 0) selected = null;
            return quote;
        }

        void clear() {
            lines.clear();
            selected = null;
        }
    }

    static final class RecognitionEpoch {
        private long epoch;

        void invalidate() { epoch++; }

        CallSpeechInput.Listener guard(CallSpeechInput.Listener listener) {
            long captured = epoch;
            return new CallSpeechInput.Listener() {
                @Override public void onTranscript(String text, int turn, long generation) {
                    if (captured == epoch) listener.onTranscript(text, turn, generation);
                }
                @Override public void onFailure(String reason, int turn, long generation) {
                    if (captured == epoch) listener.onFailure(reason, turn, generation);
                }
            };
        }
    }
    private static final LinkedHashMap<UUID, Snapshot> OFFERS = new LinkedHashMap<>();
    private static final Map<Actor, Stream> STREAMS = new HashMap<>();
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
            if (ended.size() > 64) ended.remove(ended.keySet().iterator().next());
        }

        void endJoined() { joinedVoice = null; }

        void reset() {
            invites.clear();
            requests.clear();
            ended.clear();
            joinedVoice = pendingMarker = null;
        }
    }

    public static boolean voiceAvailable() { return available(); }

    public static void receiveVoiceMode(com.huhutalk.network.GroupVideoPayloads.VoiceMode packet) {
        if (!voiceAvailable() || packet.call() == null) return;
        MODES.mark(new CallKey(packet.group(), packet.call()));
    }

    public static boolean isVoice(Snapshot state) {
        return state != null && MODES.isVoice(CallKey.of(state));
    }

    public static boolean isActiveVoice() { return isVoice(active); }

    public static boolean matchesInvitation(Snapshot state, UUID group, UUID call, boolean voice) {
        return MODES.matchesInvitation(state, group, call, voice);
    }
    private static int subscribedPage = -1;
    private static long audioSequence, videoSequence, joinedAt, nextAudio;
    private static boolean muted, playbackMuted;
    private GroupVideoClient() {}

    public static boolean available() {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        return mc.player != null && connection != null;
    }

    public static Snapshot state(UUID group) {
        return active != null && active.group().equals(group) ? active : OFFERS.get(group);
    }

    public static Snapshot activeSession() {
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

    public static void openSelected(UUID group, boolean voice, List<UUID> members) {
        if (!available()) return;
        OFFERS.remove(group);
        MODES.reopen(group, null);
        if (voice) MODES.request(group, null);
        PacketDistributor.sendToServer(new com.huhutalk.network.GroupVideoPayloads.Selection(group, voice, members));
    }


    public static void action(UUID group, Action action) {
        Snapshot state = state(group);
        if (!available() || state == null || state.call() == null) return;
        if (action == Action.JOIN && isVoice(state)) MODES.request(group, state.call());
        if (state == active && (action == Action.LEAVE || action == Action.HANGUP)) {
            stopPublicAudio();
            clearSpeech();
            leaving = true;
            HISTORY.clear();
        }
        PacketDistributor.sendToServer(new Request(action, group, state.call(), -1));
    }

    public static void setMaidJoined(UUID group, UUID maid, boolean joined) {
        Snapshot room = activeSession();
        if (room == null || !room.group().equals(group) || !contains(room.ownedMaids(), Actor.maid(maid))) return;
        PacketDistributor.sendToServer(new Request(joined ? Action.JOIN_MAID : Action.LEAVE_MAID,
                group, room.call(), -1, maid));
    }

    private static UUID visibleGroup;
    private static int visiblePage = -1;

    public static void subscribe(UUID group, int page) {
        visibleGroup = group;
        visiblePage = page;
        refreshSubscription();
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
                    PhoneVoicePlayer.resetAll();
                    DEVICE.start();
                }
                if (sameActive && !active.members().equals(state.members())) cancelRecognition();
                MODES.joined(key, voice);
                active = state;
                OFFERS.remove(state.group());
                STREAMS.keySet().removeIf(actor -> !isMember(actor));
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
                        || offer == null && (sameActive || state.group().equals(visibleGroup))) {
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
                        && !state.group().equals(visibleGroup)) {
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

    private static void trimOffers() {
        if (OFFERS.size() > 32) {
            UUID oldest = OFFERS.keySet().iterator().next();
            OFFERS.remove(oldest);
            MODES.forgetOffer(oldest);
        }
    }

    public static void refreshSubscription() {
        if (active == null || isActiveVoice() || !available()) return;
        int page = active.group().equals(visibleGroup) ? visiblePage : -1;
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
        if (active == null || isActiveVoice() || subscribedPage < 0 || !active.group().equals(visibleGroup)) return List.of();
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

    private static boolean isMember(Actor actor) {
        return active != null && contains(active.members(), actor);
    }

    private static boolean contains(List<Member> members, Actor actor) {
        return members.stream().anyMatch(m -> m.actor().equals(actor));
    }

    public static List<MaidCamera> maidCameras() {
        return active == null || isActiveVoice() ? List.of() : active.cameras();
    }

    public static void receiveMaidVideo(PlayerCallMediaFrame frame) {
        if (!frame.callId().equals(callId()) || frame.kind() != PlayerCallMediaFrame.Kind.VIDEO) return;
        Actor source = Actor.maid(frame.peer());
        if (contains(visibleMembers(), source)) {
            STREAMS.computeIfAbsent(source, ignored -> new Stream()).receiveVideo(frame);
        }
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
        publishJpeg(id, id, jpeg);
    }

    public static void publishMaidJpeg(UUID call, UUID maid, byte[] jpeg) {
        if (isActiveVoice() || !call.equals(callId()) || !available() || jpeg.length == 0
                || jpeg.length > PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES
                || maidCameras().stream().noneMatch(camera -> camera.maid().equals(maid))) return;
        publishJpeg(call, maid, jpeg);
    }

    private static void publishJpeg(UUID call, UUID source, byte[] jpeg) {
        long sequence = videoSequence++;
        int fragmentSize = PlayerCallMediaFrame.MAX_VIDEO_FRAGMENT_BYTES;
        int count = (jpeg.length + fragmentSize - 1) / fragmentSize;
        for (int i = 0; i < count; i++) {
            var frame = new PlayerCallMediaFrame(call, source, PlayerCallMediaFrame.Kind.VIDEO, sequence, i, count,
                    Arrays.copyOfRange(jpeg, i * fragmentSize, Math.min(jpeg.length, (i + 1) * fragmentSize)));
            if (source.equals(call)) PacketDistributor.sendToServer(new C2SPlayerCallMediaPacket(frame));
            else PacketDistributor.sendToServer(new MaidFrame(frame));
        }
    }

    private static void send(PlayerCallMediaFrame.Kind kind, long sequence, int index, int count, byte[] data) {
        UUID id = callId();
        PacketDistributor.sendToServer(new C2SPlayerCallMediaPacket(
                new PlayerCallMediaFrame(id, id, kind, sequence, index, count, data)));
    }

    public static void receiveFloor(GroupVideoPayloads.FloorState next) {
        if (!next.call().equals(callId()) || leaving || isActiveVoice()) return;
        if (floor != null && next.join().equals(floor.join()) && next.generation() < floor.generation()) return;
        if (floor == null || !next.join().equals(floor.join()) || next.generation() != floor.generation()) {
            stopPublicAudio();
            publicTurn = 0;
            clearSpeech();
            replyProgress = null;
            if (floor == null || !next.join().equals(floor.join())) {
                HISTORY.clear();
                clearReceipt();
            }
            PhoneOverlay.requestRedraw();
            requireRelease = ClientModEvents.QUICK_VOICE.isDown();
        }
        if (next.cutoff() > 0 && publicTurn <= next.cutoff()) stopPublicAudio();
        if (floor == null || floor.enabled() != next.enabled() || floor.frequency() != next.frequency()
                || floor.manage() != next.manage()) PhoneOverlay.requestRedraw();
        floor = next;
    }

    public static boolean hasTranscript(UUID group, UUID call) {
        var session = activeSession();
        return session != null && !leaving && !isActiveVoice() && session.group().equals(group)
                && session.call().equals(call);
    }

    public static List<VisibleLine> visibleLines(UUID group, UUID call) {
        return hasTranscript(group, call) ? HISTORY.lines() : List.of();
    }

    public static long selectedQuote(UUID group, UUID call) {
        return hasTranscript(group, call) && floor != null ? HISTORY.quote(call, floor.join()) : 0;
    }

    public static boolean toggleQuote(UUID group, VisibleLine line) {
        if (!hasTranscript(group, line.call()) || !HISTORY.toggle(line)) return false;
        PhoneOverlay.requestRedraw();
        return true;
    }

    public static void receiveLine(VisibleLine line) {
        if (activeSession() == null || leaving || isActiveVoice() || floor == null) return;
        if (HISTORY.receive(floor.call(), floor.join(), line)) PhoneOverlay.requestRedraw();
    }

    public static boolean canManageIdle(UUID call) {
        return !leaving && floor != null && floor.call().equals(call) && floor.manage();
    }

    public static boolean idleEnabled() { return floor != null && floor.enabled(); }

    public static int idleFrequency() { return floor == null ? 2 : floor.frequency(); }

    public static void idleSettings(UUID call, boolean enabled, int frequency) {
        if (!canManageIdle(call) || frequency < 1 || frequency > 2) return;
        PacketDistributor.sendToServer(new GroupVideoPayloads.FloorInput(call, floor.join(), floor.generation(),
                GroupVideoPayloads.FloorAction.SETTINGS, (enabled ? 2 : 0) + frequency - 1));
    }

    public static boolean recognitionConfigured() {
        return MaidModPresence.isLoaded() && MaidCallSpeechBridge.configuredRecognizer() != null;
    }

    public static boolean ownsSpeechKey() {
        return activeSession() != null && ready && !leaving && microphone != null && !microphone.automatic();
    }

    public static int microphoneLevel() {
        return !muted && System.nanoTime() - levelAt < 500_000_000L ? level : -100;
    }

    public static void cancelRecognition() {
        clearSpeech();
        requireRelease = ClientModEvents.QUICK_VOICE.isDown();
    }

    private static void clearSpeech() {
        recognition.invalidate();
        SPEECH.cancel();
        pendingSpeech = null;
        RECOGNIZER.cancel();
        if ((reportedActivity || reportedQuiet || reportedIdleActivity) && activeSession() != null && floor != null)
            reportActivity(false, false, false, System.nanoTime());
        reportedActivity = false;
        reportedQuiet = false;
        reportedIdleActivity = false;
        held = false;
        levelAt = 0;
    }

    private static void reportActivity(boolean speaking, boolean idleActivity, boolean quiet, long now) {
        PacketDistributor.sendToServer(new GroupVideoPayloads.FloorInput(floor.call(), floor.join(), floor.generation(),
                speaking || idleActivity ? GroupVideoPayloads.FloorAction.ACTIVITY : GroupVideoPayloads.FloorAction.QUIET,
                !speaking && (idleActivity || quiet) ? 1 : 0));
        reportedActivity = speaking;
        reportedIdleActivity = idleActivity;
        reportedQuiet = quiet;
        activityAt = now;
    }

    private static boolean canSubmit(GroupVideoPayloads.FloorState source) {
        return activeSession() != null && !leaving && !muted && floor != null
                && floor.call().equals(source.call()) && floor.join().equals(source.join())
                && floor.generation() == source.generation()
                && microphone.equals(HuhuTalkClientSettings.groupMicrophone()) && recognitionConfigured();
    }

    static boolean matchesReceipt(GroupVideoPayloads.FloorState state, long awaiting,
                                  GroupVideoPayloads.TranscriptReceipt receipt) {
        return state != null && awaiting != 0 && awaiting == receipt.sequence()
                && state.call().equals(receipt.call()) && state.join().equals(receipt.join());
    }

    public static void receiveTranscriptReceipt(GroupVideoPayloads.TranscriptReceipt receipt) {
        if (leaving || !matchesReceipt(floor, awaitingReceipt, receipt)) return;
        awaitingReceipt = 0;
        speechResult = STT + (receipt.accepted() ? "received" : "rejected");
        PhoneOverlay.requestRedraw();
    }

    public static void receiveProgress(GroupVideoPayloads.Progress progress) {
        if (leaving || !matchesPlayback(floor, progress.call(), progress.join(), progress.generation())
                || replyProgress != null && progress.sequence() <= replyProgress.sequence()) return;
        replyProgress = progress;
        PhoneOverlay.requestRedraw();
    }

    private static void clearReceipt() {
        awaitingReceipt = 0;
        speechResult = null;
    }

    public static Component replyStatus() {
        if (replyProgress == null) return null;
        return switch (replyProgress.phase()) {
            case IDLE -> null;
            case DIRECTING -> Component.translatable("gui.huhutalk.group_video.reply_directing");
            case THINKING -> Component.translatable("message.huhutalk.voice_call.thinking");
            case SYNTHESIZING -> Component.translatable("message.huhutalk.voice_call.synthesizing");
            case PLAYING -> Component.translatable("message.huhutalk.voice_call.speaking");
        };
    }

    public static Component speechStatus() {
        if (active == null || isActiveVoice() || active.members().stream()
                .noneMatch(member -> member.actor().kind() == Kind.MAID)) return null;
        if (muted) return Component.translatable(STT + "muted");
        if (!recognitionConfigured()) return Component.translatable("message.huhutalk.voice_call.stt_unavailable");
        if (floor == null) return Component.translatable(STT + "connecting");
        var failure = DEVICE.failure(PlayerCallPcmDevice.Direction.INPUT);
        if (failure != null) return Component.translatable(switch (failure) {
            case BUSY -> "message.huhutalk.voice_call.mic_busy";
            case NO_DEVICE -> "message.huhutalk.voice_call.no_mic";
            case DEVICE_ERROR -> STT + "mic_error";
        });
        if (SPEECH.isTriggered()) return Component.translatable(STT + "recording");
        if (RECOGNIZER.isBusy() || pendingSpeech != null) {
            return Component.translatable("message.huhutalk.voice_call.recognizing");
        }
        if (speechResult != null) return Component.translatable(speechResult);
        if (levelAt == 0) return Component.translatable(STT + "opening");
        if (microphone != null && !microphone.automatic()) {
            return Component.translatable(STT + "push_to_talk", ClientModEvents.QUICK_VOICE.getTranslatedKeyMessage());
        }
        return Component.translatable(STT + "listening");
    }

    private static void completeSpeech(VoiceActivityDetector.Event event) {
        if (event == VoiceActivityDetector.Event.NONE || event == VoiceActivityDetector.Event.STARTED) return;
        if (event == VoiceActivityDetector.Event.COMPLETED && ready && pendingSpeech == null) {
            pendingSpeech = SPEECH.audio();
        } else if (event == VoiceActivityDetector.Event.DISCARDED && ready
                && pendingSpeech == null && !RECOGNIZER.isBusy() && awaitingReceipt == 0) {
            speechResult = STT + "too_short";
        }
        SPEECH.cancel();
    }

    private static void recognizePending() {
        if (pendingSpeech == null || RECOGNIZER.isBusy()) return;
        var source = floor;
        byte[] pcm = pendingSpeech;
        pendingSpeech = null;
        clearReceipt();
        RECOGNIZER.recognizePcm(pcm, recognition.guard(new CallSpeechInput.Listener() {
                @Override public void onTranscript(String text, int turn, long generation) {
                    if (!canSubmit(source)) return;
                    String line = text.strip();
                    if (line.isEmpty()) return;
                    int limit = GroupVideoPayloads.Transcript.MAX_TEXT;
                    if (line.length() > limit) {
                        int end = Character.isHighSurrogate(line.charAt(limit - 1)) ? limit - 1 : limit;
                        line = line.substring(0, end);
                    }
                    long quote = HISTORY.takeQuote(source.call(), source.join());
                    awaitingReceipt = ++transcriptSequence;
                    receiptDeadline = System.nanoTime() + 5_000_000_000L;
                    speechResult = STT + "sending";
                    PacketDistributor.sendToServer(new GroupVideoPayloads.LocalTranscript(
                            new GroupVideoPayloads.JoinedTranscriptV2(source.call(), source.join(), source.generation(),
                                    awaitingReceipt, line, quote)));
                    if (quote != 0) PhoneOverlay.requestRedraw();
                }

                @Override public void onFailure(String reason, int turn, long generation) {
                    if (canSubmit(source)) speechResult = reason;
                }
        }));
    }

    public static void tick() {
        if (active == null) return;
        if (activeSession() == null) {
            reset();
            return;
        }
        if (publicAudio != null) publicAudio.tick(System.nanoTime());
        refreshSubscription();
        var settings = HuhuTalkClientSettings.groupMicrophone();
        boolean configured = floor != null && !leaving && active.members().stream()
                .anyMatch(member -> member.actor().kind() == Kind.MAID) && recognitionConfigured();
        if (ready != configured || !settings.equals(microphone)) cancelRecognition();
        ready = configured;
        microphone = settings;
        var mc = Minecraft.getInstance();
        boolean manual = ready && !settings.automatic();
        boolean keyDown = ClientModEvents.QUICK_VOICE.isDown();
        if (!keyDown) requireRelease = false;
        boolean pressed = manual && !muted && mc.screen == null && !requireRelease && keyDown;
        if (manual && mc.screen != null && (held || pendingSpeech != null || RECOGNIZER.isBusy())) cancelRecognition();
        SPEECH.configure(settings.thresholdDbfs(), settings.silenceMillis());
        if (pressed && !held) SPEECH.startManual();
        boolean audible = false;
        byte[] frame;
        while ((frame = DEVICE.pollCapturedFrame()) != null) {
            if (!muted) {
                send(PlayerCallMediaFrame.Kind.AUDIO, audioSequence++, 0, 1, frame);
                level = Math.round(VoiceActivityDetector.frameDbfs(frame));
                levelAt = System.nanoTime();
                audible |= level >= settings.thresholdDbfs();
                if (floor != null && !leaving && (!manual || (held || pressed) && SPEECH.isTriggered())) {
                    completeSpeech(SPEECH.accept(frame, 0, frame.length));
                }
            }
        }
        if (held && !pressed) completeSpeech(SPEECH.stopManual());
        held = pressed;
        long now = System.nanoTime();
        if (awaitingReceipt != 0 && now - receiptDeadline >= 0) {
            awaitingReceipt = 0;
            speechResult = STT + "no_receipt";
        }
        boolean speaking = !leaving && !muted && (SPEECH.isTriggered()
                || pendingSpeech != null || RECOGNIZER.isBusy());
        boolean eligible = ready && !muted && !leaving && floor != null && floor.enabled()
                && levelAt != 0 && now - levelAt < 500_000_000L;
        boolean idleActivity = eligible && (audible || level >= settings.thresholdDbfs() || held || awaitingReceipt != 0);
        boolean quiet = eligible && !speaking && !idleActivity;
        if (floor != null && (speaking != reportedActivity || quiet != reportedQuiet
                || idleActivity != reportedIdleActivity
                || (speaking || idleActivity || quiet) && now - activityAt >= 500_000_000L)) {
            reportActivity(speaking, idleActivity, quiet, now);
        }
        if (ready) recognizePending();
        Component status = speechStatus();
        if (!java.util.Objects.equals(displayedSpeechStatus, status)) {
            displayedSpeechStatus = status;
            PhoneOverlay.requestRedraw();
        }
        if (nextAudio == 0 || now - nextAudio > AUDIO_PERIOD * AUDIO_QUEUE) nextAudio = now;
        while (now - nextAudio >= 0) {
            nextAudio += AUDIO_PERIOD;
            if (!playbackMuted) playMixedFrame();
        }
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
            int sample = net.minecraft.util.Mth.clamp(sums[i], Short.MIN_VALUE, Short.MAX_VALUE);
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
        while (DEVICE.pollCapturedFrame() != null) {
            // Discard frames queued before the mute transition.
        }
        cancelRecognition();
    }

    public static void togglePlaybackMute() {
        playbackMuted = !playbackMuted;
        DEVICE.setPlaybackMuted(playbackMuted);
        if (publicAudio != null) publicAudio.setPlaybackMuted(playbackMuted);
        STREAMS.values().forEach(stream -> stream.audio.clear());
    }

    public static void reset() {
        lastEnd = null;
        endMedia();
        OFFERS.clear();
        MODES.reset();
        visibleGroup = null;
        visiblePage = -1;
    }

    private static void endMedia() {
        clearSpeech();
        stopPublicAudio();
        publicTurn = 0;
        floor = null;
        leaving = ready = false;
        transcriptSequence = 0;
        clearReceipt();
        replyProgress = null;
        displayedSpeechStatus = null;
        HISTORY.clear();
        active = null;
        MODES.endJoined();
        subscribedPage = -1;
        STREAMS.clear();
        audioSequence = videoSequence = nextAudio = 0;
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
