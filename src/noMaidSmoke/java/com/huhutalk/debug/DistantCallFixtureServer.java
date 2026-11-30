package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.core.voice.PlayerCallMediaRelay;
import com.huhutalk.core.voice.PlayerCallSignalService;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Position and relay evidence for the fixed, two-account dedicated-server fixture. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.DEDICATED_SERVER)
public final class DistantCallFixtureServer {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String OBSERVER = "huhutalk_distant_call_input";
    private static Run run;

    private DistantCallFixtureServer() {}

    record Position(UUID uuid, String world, double x, double y, double z) {}
    record Scene(Position alice, Position bob, double horizontalBlocks, int playerTrackingBlocks, int serverTick,
                 long serverNanos, UUID callId) {}
    record Limits(long windowNanos, int audioBytes, int videoFrames, int videoBytes) {}
    record Window(UUID callId, UUID peer, long sequence, int nextFragment, boolean permitted, int audioBytes,
                  int videoFrames, int videoBytes, long oldestUsageNanos, long latestUsageNanos) {}
    record Admission(long ingressNanos, long observedNanos, long sequence, int fragments, int finalFragmentBytes,
                     PlayerCallMediaFrame.Kind kind, Window window) {}

    enum Probe {
        AUDIO(PlayerCallMediaFrame.Kind.AUDIO), VIDEO_FRAMES(PlayerCallMediaFrame.Kind.VIDEO),
        VIDEO_BYTES(PlayerCallMediaFrame.Kind.VIDEO);

        final PlayerCallMediaFrame.Kind kind;

        Probe(PlayerCallMediaFrame.Kind kind) { this.kind = kind; }

        // Leave the normal capture sequence space below the fixture inputs for this call.
        long first() { return 1_000_000L * (ordinal() + 1); }

        int count(Limits limits) {
            return switch (this) {
                case AUDIO -> limits.audioBytes() / PlayerCallMediaFrame.AUDIO_FRAME_BYTES;
                case VIDEO_FRAMES -> limits.videoFrames();
                case VIDEO_BYTES -> Math.ceilDiv(limits.videoBytes(), PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES);
            };
        }

        int usage(Window window) {
            return switch (this) {
                case AUDIO -> window.audioBytes();
                case VIDEO_FRAMES -> window.videoFrames();
                case VIDEO_BYTES -> window.videoBytes();
            };
        }

        int limit(Limits limits) {
            return switch (this) {
                case AUDIO -> limits.audioBytes();
                case VIDEO_FRAMES -> limits.videoFrames();
                case VIDEO_BYTES -> limits.videoBytes();
            };
        }

        String receipt(String sender, long sequence) { return sender + "-" + name() + "-" + sequence + ".json"; }
    }

    @SubscribeEvent
    public static void started(ServerStartedEvent event) throws IOException {
        if (!Boolean.getBoolean("huhutalk.distantCallFixture")) return;
        var server = event.getServer();
        require(server.isDedicatedServer() && !ModList.get().isLoaded("touhou_little_maid"), "Wrong distant-call host");
        Path output = Path.of(System.getProperty("huhutalk.distantCallFixtureOutput"));
        run = new Run(server, output);
        write(output.resolve("armed.json"), Map.of("profile", "no-maid-player-live-media", "dedicated", true));
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        if (run == null || run.server != event.getServer() || run.finished) return;
        try {
            run.tick();
        } catch (Exception failure) {
            run.finished = true;
            run.report("scene-failure.json", failure);
        }
    }

    @SubscribeEvent
    public static void stopping(ServerStoppingEvent event) {
        if (run == null || run.server != event.getServer()) return;
        run.removeObservers();
        run = null;
    }

    private static final class Run {
        final MinecraftServer server;
        final Path output;
        int stage;
        boolean finished;
        UUID distantCall;
        Channel aliceChannel, bobChannel;

        Run(MinecraftServer server, Path output) {
            this.server = server;
            this.output = output;
        }

        void tick() throws Exception {
            ServerPlayer alice = server.getPlayerList().getPlayerByName("HuhuAlice");
            ServerPlayer bob = server.getPlayerList().getPlayerByName("HuhuBob");
            if (alice == null || bob == null || server.getPlayerCount() != 2) return;
            require(isFixturePlayer(alice) && isFixturePlayer(bob), "Expected fixed loopback offline profiles");
            switch (stage) {
                case 0 -> {
                    if (!Files.exists(output.resolveSibling("live-Alice-ready.signal"))
                            || !Files.exists(output.resolveSibling("live-Bob-ready.signal"))) return;
                    var world = alice.serverLevel();
                    int x = alice.getBlockX() + 1024, z = alice.getBlockZ();
                    int y = world.getMaxBuildHeight() - 12;
                    platform(world, x, y, z);
                    require(bob.teleportTo(world, x + 0.5, y, z + 0.5, Set.of(), bob.getYRot(), bob.getXRot()),
                            "Same-dimension teleport failed");
                    write(output.resolve("distant.json"), scene(alice, bob, null, false));
                    stage++;
                }
                case 1 -> {
                    UUID id = agreedCall("live-", "-live.signal", output.getParent());
                    if (id == null) return;
                    require(connected(id, alice, bob), "Distant call is not connected on the server");
                    distantCall = id;
                    write(output.resolve("distant-connected.json"), scene(alice, bob, id, false));
                    try {
                        Limits limits = new Limits(relayField("SECOND").getLong(null),
                                relayField("AUDIO_BYTES_PER_SECOND").getInt(null),
                                relayField("VIDEO_FRAMES_PER_SECOND").getInt(null),
                                relayField("VIDEO_BYTES_PER_SECOND").getInt(null));
                        Field states = relayField("STATES");
                        aliceChannel = observe(alice, bob, limits, states);
                        bobChannel = observe(bob, alice, limits, states);
                        write(output.resolve("limits.json"), limits);
                    } catch (Exception failure) {
                        removeObservers();
                        report("limits-failure.json", failure);
                    }
                    stage++;
                }
                case 2 -> {
                    UUID id = agreedCall("", "-distant-ended.json", output);
                    if (id == null) return;
                    require(id.equals(distantCall) && !connected(id, alice, bob), "Distant call still active");
                    removeObservers();
                    var nether = server.getLevel(Level.NETHER);
                    require(nether != null, "Nether unavailable on the fixture server");
                    int y = nether.dimensionType().logicalHeight() + 1;
                    platform(nether, 0, y, 0);
                    require(bob.teleportTo(nether, 0.5, y, 0.5,
                            Set.of(), bob.getYRot(), bob.getXRot()), "Cross-dimension teleport failed");
                    write(output.resolve("cross.json"), scene(alice, bob, null, true));
                    stage++;
                }
                case 3 -> {
                    UUID id = agreedCall("", "-cross-connected.json", output);
                    if (id == null) return;
                    require(!id.equals(distantCall) && connected(id, alice, bob), "Cross-dimension call missing on server");
                    write(output.resolve("cross-connected.json"), scene(alice, bob, id, true));
                    finished = true;
                }
                default -> throw new IllegalStateException("Unexpected server stage " + stage);
            }
        }

        private boolean connected(UUID id, ServerPlayer alice, ServerPlayer bob) {
            return PlayerCallSignalService.permitsMedia(server, id, alice.getUUID(), bob.getUUID(), PlayerCallState.Kind.VIDEO)
                    && PlayerCallSignalService.permitsMedia(server, id, bob.getUUID(), alice.getUUID(), PlayerCallState.Kind.VIDEO);
        }

        private Scene scene(ServerPlayer alice, ServerPlayer bob, UUID callId, boolean cross) {
            double distance = Math.hypot(alice.getX() - bob.getX(), alice.getZ() - bob.getZ());
            int tracking = server.getScaledTrackingDistance(EntityType.PLAYER.clientTrackingRange() * 16);
            require((alice.level() != bob.level()) == cross && (cross || distance > tracking), "Unexpected server placement");
            return new Scene(position(alice), position(bob), distance, tracking, server.getTickCount(), System.nanoTime(), callId);
        }

        private Channel observe(ServerPlayer sender, ServerPlayer peer, Limits limits, Field states) {
            String role = sender.getGameProfile().getName().substring(4);
            Channel channel = sender.connection.getConnection().channel();
            channel.pipeline().addBefore("packet_handler", OBSERVER, new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext context, Object message) {
                    long ingress = System.nanoTime();
                    context.fireChannelRead(message);
                    if (!(message instanceof ServerboundCustomPayloadPacket packet)
                            || !(packet.payload() instanceof C2SPlayerCallMediaPacket media)) return;
                    PlayerCallMediaFrame frame = media.frame();
                    if (!distantCall.equals(frame.callId()) || !peer.getUUID().equals(frame.peer())
                            || frame.fragmentIndex() + 1 != frame.fragmentCount()) return;
                    for (Probe probe : Probe.values()) {
                        long index = frame.sequence() - probe.first();
                        int count = probe.count(limits);
                        if (frame.kind() != probe.kind || (index != count && index != count + 1 && index != count + 2)) continue;
                        // Packet handling is queued ahead of this read on the same server executor.
                        server.execute(() -> {
                            try {
                                Window window = window(states, sender, frame);
                                write(output.resolve(probe.receipt(role, frame.sequence())), new Admission(ingress,
                                        System.nanoTime(), frame.sequence(), frame.fragmentCount(), frame.data().length,
                                        frame.kind(), window));
                            } catch (Exception failure) {
                                report("limits-failure.json", failure);
                            }
                        });
                    }
                }
            });
            return channel;
        }

        private Window window(Field states, ServerPlayer sender, PlayerCallMediaFrame frame) throws Exception {
            if (!(states.get(null) instanceof Map<?, ?> servers) || !(servers.get(server) instanceof Map<?, ?> players)) {
                throw new IllegalStateException("Relay did not create a server window");
            }
            Object state = players.get(sender);
            require(state != null, "Relay did not create a sender window");
            boolean audio = frame.kind() == PlayerCallMediaFrame.Kind.AUDIO;
            String queueName = audio ? "audio" : "video";
            if (!(get(state, queueName) instanceof Deque<?> queue) || queue.isEmpty()
                    || !(get(state, "videoFrames") instanceof Collection<?> videoFrames)
                    || !(get(state, "callId") instanceof UUID callId) || !(get(state, "peer") instanceof UUID peer)) {
                throw new IllegalStateException("Incomplete relay window for " + frame.kind());
            }
            boolean permitted = PlayerCallSignalService.permitsMedia(server, frame.callId(), sender.getUUID(), frame.peer(),
                    audio ? PlayerCallState.Kind.VOICE : PlayerCallState.Kind.VIDEO);
            return new Window(callId, peer, number(state, audio ? "audioSequence" : "videoSequence"),
                    Math.toIntExact(number(state, "nextFragment")), permitted, Math.toIntExact(number(state, "audioBytes")),
                    videoFrames.size(), Math.toIntExact(number(state, "videoBytes")),
                    number(queue.getFirst(), "time"), number(queue.getLast(), "time"));
        }

        void removeObservers() {
            remove(aliceChannel);
            remove(bobChannel);
        }

        void report(String file, Exception failure) {
            com.huhutalk.HuhuTalk.LOGGER.error("Distant call fixture {}", file, failure);
            try {
                write(output.resolve(file), Map.of("stage", stage, "reason", failure.toString()));
            } catch (IOException evidenceFailure) {
                com.huhutalk.HuhuTalk.LOGGER.error("Could not save distant-call failure", evidenceFailure);
            }
        }
    }

    private static void remove(Channel channel) {
        if (channel != null && channel.pipeline().get(OBSERVER) != null) channel.pipeline().remove(OBSERVER);
    }

    private static boolean isFixturePlayer(ServerPlayer player) {
        UUID offline = UUID.nameUUIDFromBytes(("OfflinePlayer:" + player.getGameProfile().getName()).getBytes(StandardCharsets.UTF_8));
        return player.getUUID().equals(offline) && player.connection.getConnection().getRemoteAddress() instanceof InetSocketAddress address
                && address.getAddress().isLoopbackAddress();
    }

    private static Position position(ServerPlayer player) {
        return new Position(player.getUUID(), player.level().dimension().location().toString(), player.getX(), player.getY(), player.getZ());
    }

    private static void platform(ServerLevel world, int x, int feetY, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                world.setBlockAndUpdate(new BlockPos(x + dx, feetY - 1, z + dz), Blocks.STONE.defaultBlockState());
            }
        }
    }

    private static UUID agreedCall(String prefix, String suffix, Path directory) throws IOException {
        Path alice = directory.resolve(prefix + "Alice" + suffix), bob = directory.resolve(prefix + "Bob" + suffix);
        if (!Files.exists(alice) || !Files.exists(bob)) return null;
        UUID id = UUID.fromString(Files.readString(alice));
        require(id.equals(UUID.fromString(Files.readString(bob))), "Different fixture call IDs");
        return id;
    }

    private static Field relayField(String name) throws ReflectiveOperationException {
        Field field = PlayerCallMediaRelay.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Object get(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static long number(Object target, String name) throws ReflectiveOperationException {
        if (get(target, name) instanceof Number number) return number.longValue();
        throw new IllegalStateException("Expected numeric relay field " + name);
    }

    static <T> T read(Path path, Class<T> type) throws IOException { return JSON.fromJson(Files.readString(path), type); }

    static void write(Path path, Object value) throws IOException { signal(path, JSON.toJson(value)); }

    static void signal(Path path, String value) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(temporary, value);
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
