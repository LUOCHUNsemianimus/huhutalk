package com.huhutalk.core.space;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.social.MaidLifeStore;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class MaidLifePollGameTest {
    @GameTest(template = "workflow_empty", batch = "huhutalk_life_poll", timeoutTicks = 600)
    public static void lifePoll(GameTestHelper h) {
        var level = h.getLevel();
        var server = level.getServer();
        // Advance only the world clock. Exclude unrelated 5-tick group work and 200-tick news.
        if (server.getTickCount() % 5 == 0) {
            h.runAfterDelay(1, () -> lifePoll(h));
            return;
        }
        var data = server.getWorldData().overworldData();
        long original = level.getGameTime();
        long base = Math.floorDiv(original, 6000L) * 6000L + 6000;
        var maids = new ArrayList<EntityMaid>();
        var ids = new ArrayList<String>();
        UUID owner = UUID.randomUUID();
        try {
            var at = h.absolutePos(BlockPos.ZERO).above(2);
            for (int i = 0; i < 60; i++) {
                var maid = new EntityMaid(level);
                maid.setPos(at.getX()+0.5+i%3, at.getY(), at.getZ()+0.5+i%4);
                maid.setNoAi(true);
                maid.setNoGravity(true);
                maid.setTame(true, true);
                maid.setOwnerUUID(owner);
                maid.setMaidBackpackType(new BigBackpack());
                var bag = maid.getAvailableBackpackInv();
                for (int j = 0; j < 12; j++) {
                    var item = j%2 == 0 ? Items.BREAD : Items.CARROT;
                    h.assertTrue(bag.insertItem(j, new ItemStack(item, 2), false).isEmpty(), "fixture backpack");
                }
                ids.add(MaidStableIdHelper.getOrCreateStableId(maid));
                h.assertTrue(level.addFreshEntity(maid), "maid join");
                maids.add(maid);
            }
            var last = new long[maids.size()];
            for (int cycle = 1; cycle <= 30; cycle++) {
                long end = base + cycle*200L;
                long sum = 0, peak = 0;
                for (long t = end-199; t <= end; t++) {
                    data.setGameTime(t);
                    long start = System.nanoTime();
                    SpaceService.tick(server);
                    long elapsed = System.nanoTime()-start;
                    peak = Math.max(peak, elapsed);
                    sum += elapsed;
                }
                var archive = archive(server);
                int[] bins = new int[200];
                for (int i = 0; i < ids.size(); i++) {
                    var current = archive.profile(owner, ids.get(i), end, 200).orElseThrow().current();
                    h.assertTrue(current != null, "missed observation");
                    h.assertTrue(cycle == 1 || current.at()-last[i] == 200, "unstable cadence");
                    h.assertTrue(current.observedTaskTicks() == (cycle-1)*200L, "lost continuous task history");
                    last[i] = current.at();
                    bins[(int)(end-current.at())]++;
                }
                LogUtils.getLogger().info("HT_LIFE cycle={} peakNs={} sumNs={} maxMaids={} activeTicks={}",
                        cycle, peak, sum, Arrays.stream(bins).max().orElseThrow(), Arrays.stream(bins).filter(x->x>0).count());
            }
            var archive = archive(server);
            var nextOwner = UUID.randomUUID();
            maids.get(0).setOwnerUUID(nextOwner);
            maids.get(1).discard();
            for (int j=1; j<=200; j++) {
                data.setGameTime(base+6000+j);
                SpaceService.tick(server);
            }
            long now = level.getGameTime();
            h.assertTrue(archive.profile(owner, ids.get(0), now, 200).orElseThrow().current()==null, "old owner");
            h.assertTrue(archive.profile(nextOwner, ids.get(0), now, 200).orElseThrow().current().observedTaskTicks()==0,
                    "new owner inherited task time");
            h.assertTrue(archive.profile(owner, ids.get(1), now, 200).orElseThrow().current()==null, "removed maid");
            h.assertTrue(archive.profile(owner, ids.get(2), now, 200).orElseThrow().current().observedTaskTicks()==6000,
                    "other maid rescheduled");
            LogUtils.getLogger().info("HT_LIFE ownership=true removed=true continuity=true");
        } finally {
            data.setGameTime(original);
            for (var maid : maids) if (!maid.isRemoved()) maid.discard();
        }
        h.succeed();
    }

    private static MaidLifeStore archive(MinecraftServer server) {
        try {
            var states = SpaceService.class.getDeclaredField("STATES");
            states.setAccessible(true);
            var state = ((Map<?,?>) states.get(null)).get(server);
            var field = state.getClass().getDeclaredField("maidLife");
            field.setAccessible(true);
            return (MaidLifeStore) field.get(state);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
