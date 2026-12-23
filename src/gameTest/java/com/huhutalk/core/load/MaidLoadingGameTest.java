package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.init.HuhuTalkItems;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class MaidLoadingGameTest {
    private static final TicketType<String> CONTROL = TicketType.create("huhutalk_loading_control", String::compareTo);

    @GameTest(template = "workflow_empty", timeoutTicks = 12000)
    public static void remoteProResidence(GameTestHelper h) {
        var level = h.getLevel();
        var origin = new ChunkPos(h.absolutePos(BlockPos.ZERO));
        var from = new ChunkPos(origin.x + 48, origin.z + 48);
        var to = new ChunkPos(from.x + 1, from.z);
        h.assertTrue(level.setChunkForced(from.x, from.z, true), "setup chunk already forced");
        h.assertTrue(level.setChunkForced(to.x, to.z, true), "target chunk already forced");
        level.getChunk(from.x, from.z);
        level.getChunk(to.x, to.z);
        spawn(h, level, from, to);
    }

    private static void spawn(GameTestHelper h, ServerLevel level, ChunkPos from, ChunkPos to) {
        if (!level.isPositionEntityTicking(from.getMiddleBlockPosition(150))
                || !level.isPositionEntityTicking(to.getMiddleBlockPosition(150))) {
            h.runAfterDelay(5, () -> spawn(h, level, from, to));
            return;
        }
        var maid = new EntityMaid(level);
        maid.setNoGravity(true);
        maid.setNoAi(true);
        maid.setInvulnerable(true);
        maid.setPersistenceRequired();
        maid.setTame(true, true);
        maid.setOwnerUUID(UUID.randomUUID());
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        maid.setPos(from.getMiddleBlockX(), 150, from.getMiddleBlockZ());
        h.assertTrue(level.addFreshEntity(maid), "spawn");
        String id = MaidStableIdHelper.getOrCreateStableId(maid);
        h.runAfterDelay(20, () -> move(h, level, maid, id, from, to));
    }

    private static void move(GameTestHelper h, ServerLevel level, EntityMaid maid, String id, ChunkPos from, ChunkPos to) {
        var server = level.getServer();
        if (server.getTickCount() % 5 != 1) {
            h.runAfterDelay(1, () -> move(h, level, maid, id, from, to));
            return;
        }
        var entry = MaidContactBook.get(server).getEntry(id);
        h.assertTrue(entry != null && from.equals(entry.getLastChunkPos()), "missing initial ticket record "
                + entry + " loaded=" + (level.getEntity(maid.getUUID()) == maid) + " pos=" + maid.chunkPosition()
                + " expected=" + from + " id=" + id + " now=" + MaidStableIdHelper.getOrCreateStableId(maid));
        maid.setPos(to.getMiddleBlockX(), 150, to.getMiddleBlockZ());
        h.runAfterDelay(1, () -> {
            LogUtils.getLogger().info("HT_LOAD movedWithinTick={}", to.equals(entry.getLastChunkPos()));
            h.assertTrue(to.equals(entry.getLastChunkPos()), "movement waited for periodic scan");
        });
        h.runAfterDelay(7, () -> {
            h.assertTrue(to.equals(entry.getLastChunkPos()), "missing destination");
            h.assertTrue(level.setChunkForced(from.x, from.z, false), "remove setup ticket");
            h.assertTrue(level.setChunkForced(to.x, to.z, false), "remove target ticket");
        });
        h.runAfterDelay(105, () -> {
            h.assertTrue(level.players().isEmpty(), "remote test requires no players");
            h.assertTrue(level.getEntity(maid.getUUID()) == maid, "Pro unloaded");
            int before = maid.tickCount;
            h.runAfterDelay(40, () -> {
                h.assertTrue(level.getEntity(maid.getUUID()) == maid, "Pro lost during sample");
                LogUtils.getLogger().info("HT_LOAD resident=true normalDelta={} entityTicking={}",
                        maid.tickCount - before, level.isPositionEntityTicking(maid.blockPosition()));
                level.getChunkSource().addRegionTicket(CONTROL, to, 3, id, true);
                h.runAfterDelay(45, () -> {
                    int start = maid.tickCount;
                    h.runAfterDelay(40, () -> {
                        LogUtils.getLogger().info("HT_LOAD controlDistance3Delta={}", maid.tickCount - start);
                        h.assertTrue(maid.tickCount > start, "control failed to tick");
                        benchmark(h, level, maid, id);
                        level.getChunkSource().removeRegionTicket(CONTROL, to, 3, id, true);
                        transfer(h, maid, id);
                    });
                });
            });
        });
    }

    private static void transfer(GameTestHelper h, EntityMaid maid, String id) {
        var server = h.getLevel().getServer();
        var target = server.getLevel(Level.NETHER);
        var dest = new ChunkPos(85, 97);
        h.assertTrue(target != null && target.setChunkForced(dest.x, dest.z, true), "Nether setup");
        // GameTest 以无等待模式推进 tick。先让下界生成实体运算需要的邻域。
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) target.getChunk(dest.x + x, dest.z + z);
        }
        LogUtils.getLogger().info("HT_LOAD netherPrepared=true");
        enterNether(h, maid, id, target, dest);
    }

    private static void enterNether(GameTestHelper h, EntityMaid maid, String id, ServerLevel target, ChunkPos dest) {
        var position = dest.getMiddleBlockPosition(150);
        if (!target.isPositionEntityTicking(position)) {
            h.runAfterDelay(5, () -> enterNether(h, maid, id, target, dest));
            return;
        }
        var server = target.getServer();
        LogUtils.getLogger().info("HT_LOAD netherReady=true");
        // 与 MaidMoveData 相同的跨维度传送入口。TLM 的传送门 changeDimension 会拒绝转移。
        var uuid = maid.getUUID();
        h.assertTrue(maid.teleportTo(target, position.getX() + 0.5, position.getY(), position.getZ() + 0.5,
                java.util.Set.of(), maid.getYRot(), maid.getXRot()), "teleportTo failed");
        var arrived = target.getEntity(uuid);
        h.assertTrue(arrived instanceof EntityMaid && arrived != maid, "dimension transfer failed");
        var current = (EntityMaid) arrived;
        h.runAfterDelay(2, () -> {
            var entry = MaidContactBook.get(server).getEntry(id);
            h.assertTrue(MaidStableIdHelper.findMaid(server, id) == current, "wrong instance after transfer");
            h.assertTrue(entry.getDimensionKey() == Level.NETHER && dest.equals(entry.getLastChunkPos()), "wrong dimension");
            target.setChunkForced(dest.x, dest.z, false);
            h.runAfterDelay(100, () -> {
                h.assertTrue(target.getEntity(current.getUUID()) == current, "unloaded after transfer");
                LogUtils.getLogger().info("HT_LOAD netherResident=true");
                current.getMaidBauble().setStackInSlot(0, ItemStack.EMPTY);
                h.runAfterDelay(8, () -> {
                    h.assertTrue(entry.getLastPhoneTier() == null, "phone removal ignored");
                    current.discard();
                    h.assertTrue(MaidStableIdHelper.findMaid(server, id) == null, "stale index after removal");
                    MaidContactBook.get(server).remove(id);
                    h.succeed();
                });
            });
        });
    }

    private static void benchmark(GameTestHelper h, ServerLevel level, EntityMaid maid, String id) {
        var stands = new ArrayList<ArmorStand>();
        for (int i = 0; i < 256; i++) {
            var stand = new ArmorStand(level, maid.getX(), maid.getY(), maid.getZ());
            h.assertTrue(level.addFreshEntity(stand), "stand spawn");
            stands.add(stand);
        }
        String missing = UUID.randomUUID().toString();
        var samples = new long[31];
        for (int i = -10; i < samples.length; i++) {
            long start = System.nanoTime();
            for (int j = 0; j < 100; j++) {
                h.assertTrue(MaidStableIdHelper.findMaid(level.getServer(), id) == maid, "lookup");
                h.assertTrue(MaidStableIdHelper.findMaid(level.getServer(), missing) == null, "false hit");
            }
            if (i >= 0) samples[i] = (System.nanoTime() - start) / 100;
        }
        Arrays.sort(samples);
        LogUtils.getLogger().info("HT_LOAD lookupPairNs={} p95={}", samples[15], samples[29]);
        stands.forEach(ArmorStand::discard);
    }
}
