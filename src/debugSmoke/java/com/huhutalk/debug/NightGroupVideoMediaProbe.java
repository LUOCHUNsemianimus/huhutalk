package com.huhutalk.debug;

import com.google.common.hash.Hashing;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupVideoPayloads.MaidFrame;
import com.huhutalk.network.GroupVideoPayloads.Snapshot;
import com.huhutalk.network.GroupVideoPayloads.Speech;
import com.huhutalk.network.S2CMaidOutingPacket;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.network.S2CPlayerCallMediaPacket;
import io.netty.channel.ChannelHandlerContext;
import com.huhutalk.network.GroupVideoPayloads.TrackedSpeech;
import com.huhutalk.network.GroupVideoPayloads.FloorInput;
import com.huhutalk.network.GroupVideoPayloads.FloorState;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelPromise;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Observes the traffic received by one connection, including peers without a renderer. */
final class NightGroupVideoMediaProbe extends ChannelDuplexHandler {
    record FloorEvent(long nanos, CustomPacketPayload payload) {}
    record SpeechEvent(long nanos, String protocol, UUID call, UUID join, long generation,
                       int turn, UUID maid, String contentHash, int chunk, String audioHash) {}
    record ToneEvent(long nanos, UUID call, UUID player, long sequence, int hz) {}
    private final ConcurrentLinkedQueue<FloorEvent> floorEvents = new ConcurrentLinkedQueue<>();
    private final List<SpeechEvent> speechEvents = new ArrayList<>();
    private final Map<UUID, ToneEvent> latestTones = new HashMap<>();

    private final ConcurrentLinkedQueue<C2SMaidCallAnswerPacket> callAnswers = new ConcurrentLinkedQueue<>();

    List<C2SMaidCallAnswerPacket> callAnswers() {
        return List.copyOf(callAnswers);
    }

    @Override
    public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
        if (message instanceof ServerboundCustomPayloadPacket wrapper) {
            if (wrapper.payload() instanceof FloorInput input) {
                floorEvents.add(new FloorEvent(System.nanoTime(), input));
            }
            if (wrapper.payload() instanceof C2SMaidCallAnswerPacket answer) callAnswers.add(answer);
        }
        context.write(message, promise);
    }

    private record Received(long nanos, CustomPacketPayload payload) {}
    private final ConcurrentLinkedQueue<Received> incoming = new ConcurrentLinkedQueue<>();
    private final Map<Actor, Video> videos = new LinkedHashMap<>();
    private final Map<Actor, Integer> videoPackets = new HashMap<>();
    private final Map<UUID, Integer> tones = new HashMap<>();
    private final Map<Integer, VoiceChunkAssembler> speech = new HashMap<>();
    private final Map<UUID, String> spoken = new HashMap<>();
    private final Map<Integer, String> speechHashes = new LinkedHashMap<>();
    private final List<Message> groupMessages = new ArrayList<>();
    private final Map<UUID, Response> clientResponses = new HashMap<>();
    private final java.util.Set<String> receivedSpeechHashes = new java.util.HashSet<>();
    private UUID call;
    private Snapshot snapshot;
    private int mediaPackets;
    private int speechPackets;
    private final Map<Integer, UUID> spokenTurns = new LinkedHashMap<>();

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        if (message instanceof Packet<?> packet) observePacket(packet);
        context.fireChannelRead(message);
    }

    private final java.util.concurrent.ConcurrentLinkedQueue<String> textSourceNotices =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    List<String> textSourceNotices() {
        return List.copyOf(textSourceNotices);
    }

    private final java.util.concurrent.atomic.AtomicLong highFormatNotices = new java.util.concurrent.atomic.AtomicLong();

    private final java.util.concurrent.atomic.AtomicLong highChangedNotices = new java.util.concurrent.atomic.AtomicLong();

    long highChangedNotices() {
        return highChangedNotices.get();
    }

    long highFormatNotices() {
        return highFormatNotices.get();
    }

    void observeHighFeedback(Object message) {
        if (message instanceof ClientboundBundlePacket bundle) bundle.subPackets().forEach(this::observeHighFeedback);
        if (message instanceof ClientboundSystemChatPacket system
                && system.content().getContents() instanceof TranslatableContents translation) {
            if (GroupDialogueWaitPolicyScenario.FORMAT_NOTICE.equals(translation.getKey())) {
                highFormatNotices.incrementAndGet();
            } else if ("huhutalk.group.dialogue.high_changed".equals(translation.getKey())) {
                highChangedNotices.incrementAndGet();
            }
        }
    }

    private void observePacket(Packet<?> packet) {
        if (packet instanceof ClientboundSystemChatPacket) observeHighFeedback(packet);
        if (packet instanceof ClientboundBundlePacket bundle) bundle.subPackets().forEach(this::observePacket);
        if (packet instanceof ClientboundCustomPayloadPacket wrapper) receive(wrapper.payload());
        if (packet instanceof ClientboundSystemChatPacket system
                && system.content().getContents() instanceof TranslatableContents translation
                && (GroupDialogueTextSourceScenario.MISSING.equals(translation.getKey())
                    || GroupDialogueTextSourceScenario.DISABLED.equals(translation.getKey()))) {
            textSourceNotices.add(translation.getKey());
        }
    }

    private final ConcurrentLinkedQueue<S2CMaidOutingPacket> outingPackets = new ConcurrentLinkedQueue<>();
    private volatile java.util.Set<String> observedOutingMaids = java.util.Set.of();

    void observeOutingMaids(java.util.Set<String> maids) {
        observedOutingMaids = java.util.Set.copyOf(maids);
    }

    List<S2CMaidOutingPacket> outingPackets() {
        return List.copyOf(outingPackets);
    }

    private final ConcurrentLinkedQueue<S2CMaidCallInvitationPacket> callInvitations = new ConcurrentLinkedQueue<>();
    private final java.util.Set<UUID> spaceExchanges = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<UUID, com.huhutalk.network.S2CSpacePacket> spaceResponses =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, com.huhutalk.network.GroupSpaceForwardPayloads.Result> spaceForwards =
            new java.util.concurrent.ConcurrentHashMap<>();

    void watchSpace(UUID exchange) {
        spaceExchanges.add(exchange);
    }

    com.huhutalk.network.S2CSpacePacket takeSpace(UUID exchange) {
        return spaceResponses.remove(exchange);
    }

    com.huhutalk.network.GroupSpaceForwardPayloads.Result takeSpaceGroupForward(UUID exchange) {
        return spaceForwards.remove(exchange);
    }

    List<S2CMaidCallInvitationPacket> callInvitations() {
        return List.copyOf(callInvitations);
    }

    void receive(CustomPacketPayload packet) {
        if (packet instanceof com.huhutalk.network.S2CSpacePacket space
                && spaceExchanges.remove(space.exchange())) spaceResponses.put(space.exchange(), space);
        if (packet instanceof com.huhutalk.network.GroupSpaceForwardPayloads.Result result
                && spaceExchanges.remove(result.id())) spaceForwards.put(result.id(), result);
        if (packet instanceof S2CMaidCallInvitationPacket invitation) callInvitations.add(invitation);
        if (packet instanceof S2CMaidOutingPacket outing && observedOutingMaids.contains(outing.stableId())) {
            outingPackets.add(outing);
        }
        if (packet instanceof FloorState state) floorEvents.add(new FloorEvent(System.nanoTime(), state));
        if (packet instanceof Snapshot || packet instanceof S2CPlayerCallMediaPacket
                || packet instanceof MaidFrame || packet instanceof Speech || packet instanceof TrackedSpeech
                || packet instanceof Response) incoming.add(new Received(System.nanoTime(), packet));
    }

    void drain(UUID group) throws IOException {
        for (Received event; (event = incoming.poll()) != null;) {
            switch (event.payload()) {
                case Response response when response.request() != null -> clientResponses.put(response.request(), response);
                case Response response when response.groups().stream().anyMatch(row -> row.id().equals(group)) ->
                        groupMessages.addAll(response.messages());
                case Snapshot next when next.group().equals(group) -> {
                    snapshot = next;
                    call = next.call();
                }
                case S2CPlayerCallMediaPacket player -> record(Actor.player(player.frame().peer()), player.frame(), event.nanos());
                case MaidFrame maid -> record(Actor.maid(maid.frame().peer()), maid.frame(), event.nanos());
                case Speech reply -> recordSpeech(reply, null, -1, event.nanos());
                case TrackedSpeech tracked -> recordSpeech(tracked.speech(), tracked.join(), tracked.generation(), event.nanos());
                default -> { }
            }
        }
    }

    private void recordSpeech(Speech reply, UUID join, long generation, long now) throws IOException {
        String protocol = join == null ? "Speech" : "TrackedSpeech";
        speechEvents.add(new SpeechEvent(now, protocol, reply.call(), join, generation, reply.turn(),
                reply.maid(), reply.ref().contentHash(), reply.index(), null));
        if (!reply.call().equals(call)) return;
        mediaPackets++;
        speechPackets++;
        receivedSpeechHashes.add(reply.ref().contentHash());
        var chunks = speech.computeIfAbsent(reply.turn(), turn -> new VoiceChunkAssembler(reply.ref()));
        chunks.accept(reply.index(), chunks.expectedChunkCount(), reply.ref(), reply.data());
        if (chunks.isComplete()) {
            String hash = hash(chunks.audio());
            spoken.put(reply.maid(), hash);
            speechHashes.put(reply.turn(), hash);
            if (spokenTurns.putIfAbsent(reply.turn(), reply.maid()) != null) {
                throw new IOException("Duplicate completed speech turn " + reply.turn());
            }
            speech.remove(reply.turn());
            speechEvents.add(new SpeechEvent(now, protocol, reply.call(), join, generation, reply.turn(),
                    reply.maid(), reply.ref().contentHash(), reply.index(), hash));
        }
    }

    private void record(Actor actor, PlayerCallMediaFrame frame, long nanos) throws IOException {
        if (!frame.callId().equals(call)) return;
        mediaPackets++;
        if (frame.kind() == PlayerCallMediaFrame.Kind.AUDIO) {
            if (frame.sequence() >= 1_000_000) {
                int frequency = toneFrequency(frame.data());
                if (frequency == 0) throw new IllegalStateException("Unexpected fixture PCM from " + actor);
                tones.put(actor.id(), frequency);
                latestTones.put(actor.id(), new ToneEvent(nanos, frame.callId(), actor.id(),
                        frame.sequence(), frequency));
            }
        } else {
            videoPackets.merge(actor, 1, Integer::sum);
            videos.computeIfAbsent(actor, key -> new Video()).accept(frame);
        }
    }

    List<FloorEvent> floorEvents() { return List.copyOf(floorEvents); }
    List<SpeechEvent> speechEvents() { return List.copyOf(speechEvents); }
    ToneEvent latestTone(UUID player) { return latestTones.get(player); }
    FloorState floorState() {
        return floorEvents().reversed().stream().map(FloorEvent::payload)
                .filter(FloorState.class::isInstance).map(FloorState.class::cast)
                .filter(state -> state.call().equals(call)).findFirst().orElse(null);
    }

    Snapshot snapshot() { return snapshot; }
    int mediaPackets() { return mediaPackets; }
    Map<UUID, Integer> tones() { return Map.copyOf(tones); }
    Map<UUID, String> spoken() { return Map.copyOf(spoken); }
    Map<Integer, UUID> spokenTurns() { return Map.copyOf(spokenTurns); }
    Map<Integer, String> speechHashes() { return Map.copyOf(speechHashes); }
    Response takeResponse(UUID request) { return clientResponses.remove(request); }
    List<Message> groupMessages() { return List.copyOf(groupMessages); }
    boolean receivedSpeech(String hash) { return receivedSpeechHashes.contains(hash); }
    int speechPackets() { return speechPackets; }
    int videoPacketsFrom(Actor actor) { return videoPackets.getOrDefault(actor, 0); }

    long videoFramesFrom(Actor actor) {
        var video = videos.get(actor);
        return video == null ? 0 : video.frames;
    }

    Map<Actor, String> videoHashes() {
        var hashes = new LinkedHashMap<Actor, String>();
        videos.forEach((actor, video) -> {
            if (video.hash != null) hashes.put(actor, video.hash);
        });
        return hashes;
    }

    static String hash(byte[] data) { return Hashing.sha256().hashBytes(data).toString(); }

    static byte[] tone(int frequency) {
        var pcm = ByteBuffer.allocate(PlayerCallMediaFrame.AUDIO_FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        while (pcm.hasRemaining()) {
            double phase = 2 * Math.PI * frequency * (pcm.position() / 2) / PlayerCallMediaFrame.AUDIO_SAMPLE_RATE;
            pcm.putShort((short) Math.round(6000 * Math.sin(phase)));
        }
        return pcm.array();
    }

    private static int toneFrequency(byte[] pcm) {
        for (int frequency : new int[]{400, 650, 900, 1150}) {
            if (Arrays.equals(pcm, tone(frequency))) return frequency;
        }
        return 0;
    }

    private static final class Video {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private long sequence = -1;
        private int next;
        private String hash;
        private long frames;

        void accept(PlayerCallMediaFrame frame) throws IOException {
            if (frame.fragmentIndex() == 0) {
                sequence = frame.sequence();
                bytes.reset();
                next = 0;
            }
            if (frame.sequence() != sequence || frame.fragmentIndex() != next) return;
            bytes.writeBytes(frame.data());
            if (++next == frame.fragmentCount()) {
                byte[] jpeg = bytes.toByteArray();
                String digest = NightGroupVideoMediaProbe.hash(jpeg);
                if (!digest.equals(hash)) {
                    if (!"1".equals(System.getenv("HUHUTALK_GROUP_VIDEO_FPS_FIXTURE"))) {
                        PlayerCallVideoCodec.decode(jpeg).flush();
                    }
                    hash = digest;
                }
                frames++;
            }
        }
    }
}
