package com.huhutalk.debug;

import com.google.gson.JsonParser;
import com.huhutalk.init.HuhuTalkItems;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Dedicated fixture, armed only by the fixed host and both chat clients. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.DEDICATED_SERVER)
public final class PhonePosePairServer {
    private static MinecraftServer server;
    private static Path results;
    private static ServerPlayer alice, bob;
    private static ItemStack saved;
    private static int selected;
    private static double ax, ay, az, bx, by, bz;
    private static float ar, ap, br, bp;
    private static boolean placed, done;

    private PhonePosePairServer() {}

    @SubscribeEvent public static void start(ServerStartedEvent event) throws Exception {
        if (!"1".equals(System.getenv("HUHUTALK_POSE_PAIR22"))) return;
        MinecraftServer candidate = event.getServer();
        Path game = Path.of("").toAbsolutePath().normalize();
        if (!candidate.isDedicatedServer() || candidate.usesAuthentication() || ModList.get().isLoaded("touhou_little_maid")
                || !game.endsWith(Path.of("game", "pro-smoke"))) return;
        Path root = game.getParent().getParent();
        Path manifest = root.resolve("manifest.json");
        if (!Files.isRegularFile(manifest) || !"no-maid-player-chat".equals(JsonParser.parseString(Files.readString(manifest))
                .getAsJsonObject().get("profile").getAsString())) return;
        server = candidate;
        results = root.resolve("results");
    }

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) throws Exception {
        if (server == null || event.getServer() != server || done) return;
        if (placed) {
            if (Files.exists(results.resolve("pose-peer-restore.signal"))) {
                restore();
                Files.writeString(results.resolve("pose-peer-restored.signal"), "restored");
                done = true;
            }
            return;
        }
        if (!Files.exists(results.resolve("pose-peer-Alice-ready.signal"))
                || !Files.exists(results.resolve("pose-peer-Bob-ready.signal"))) return;
        alice = server.getPlayerList().getPlayerByName("HuhuAlice");
        bob = server.getPlayerList().getPlayerByName("HuhuBob");
        if (alice == null || bob == null || server.getPlayerCount() != 2) return;
        if (!fixture(alice) || !fixture(bob) || alice.serverLevel() != bob.serverLevel())
            throw new IllegalStateException("pose fixture players or world invalid");
        var world = alice.serverLevel();
        BlockPos ground = null;
        for (int dx = -20; dx <= 20 && ground == null; dx++) for (int dz = -20; dz <= 20 && ground == null; dz++) {
            int x = alice.getBlockX() + dx, z = alice.getBlockZ() + dz;
            int y = world.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
            boolean clear = true;
            for (int n = 0; n <= 3; n++) {
                BlockPos p = new BlockPos(x, y, z + n);
                if (!world.getBlockState(p.below()).isSolidRender(world, p.below())
                        || !world.isEmptyBlock(p) || !world.isEmptyBlock(p.above())) clear = false;
            }
            if (clear) ground = new BlockPos(x, y, z);
        }
        if (ground == null) throw new IllegalStateException("no flat pose fixture site");
        ax = alice.getX(); ay = alice.getY(); az = alice.getZ(); ar = alice.getYRot(); ap = alice.getXRot();
        bx = bob.getX(); by = bob.getY(); bz = bob.getZ(); br = bob.getYRot(); bp = bob.getXRot();
        selected = alice.getInventory().selected;
        saved = alice.getMainHandItem().copy();
        placed = true;
        alice.getInventory().setItem(selected, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        alice.getInventory().setChanged();
        if (!alice.teleportTo(world, ground.getX() + .5, ground.getY(), ground.getZ() + .5, Set.of(), 0, 0)
                || !bob.teleportTo(world, ground.getX() + .5, ground.getY(), ground.getZ() + 3.5, Set.of(), 180, 0))
            throw new IllegalStateException("pose fixture teleport failed");
        Files.writeString(results.resolve("pose-peer-placed.signal"), "placed");
    }

    @SubscribeEvent public static void stop(ServerStoppingEvent event) {
        if (event.getServer() == server) { restore(); server = null; }
    }

    private static boolean fixture(ServerPlayer player) {
        UUID id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + player.getGameProfile().getName()).getBytes(StandardCharsets.UTF_8));
        return id.equals(player.getUUID()) && player.connection.getConnection().getRemoteAddress() instanceof InetSocketAddress address
                && address.getAddress().isLoopbackAddress();
    }

    private static void restore() {
        if (!placed) return;
        alice.getInventory().setItem(selected, saved);
        alice.getInventory().setChanged();
        alice.teleportTo(alice.serverLevel(), ax, ay, az, Set.of(), ar, ap);
        bob.teleportTo(bob.serverLevel(), bx, by, bz, Set.of(), br, bp);
        placed = false;
    }
}
