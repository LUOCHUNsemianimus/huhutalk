package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.agent.ProbeOwner;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.move.MoveArrival;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.supply.RemoteSupplyService;
import com.huhutalk.core.supply.RemoteSupplySessions;
import com.huhutalk.core.supply.TaskRemoteSupply;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class MaidRemoteWorkGameTest {
    private static final TicketType<String> CONTROL = TicketType.create("ht_work_control", String::compareTo);

    @GameTest(template = "workflow_empty", batch = "huhutalk_remote_work", timeoutTicks = 24000)
    public static void remoteWork(GameTestHelper h) {
        new Trial(h).start();
    }

    private static final class Trial {
        final GameTestHelper h;
        final ServerLevel level;
        final List<EntityMaid> maids = new ArrayList<>();
        final List<ChunkPos> sites = new ArrayList<>();
        final UUID outing = UUID.randomUUID();
        final ProbeOwner.Connected client;
        int legs;
        int phase;
        boolean forced;

        Trial(GameTestHelper h) {
            this.h = h;
            level = h.getLevel();
            client = ProbeOwner.connect(level, h.absolutePos(BlockPos.ZERO).above(2));
        }

        void control(boolean enable) {
            if (forced == enable) return;
            for (var site : sites) {
                if (enable) level.getChunkSource().addRegionTicket(CONTROL, site, 3, "control", true);
                else level.getChunkSource().removeRegionTicket(CONTROL, site, 3, "control", true);
            }
            forced = enable;
        }

        void start() {
            var origin = new ChunkPos(h.absolutePos(BlockPos.ZERO));
            for (int i = 0; i < 4; i++) sites.add(new ChunkPos(origin.x + 40 + 24 * (i % 2), origin.z + 40 + 24 * (i / 2)));
            control(true);
            for (var site : sites) {
                for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++) level.getChunk(site.x+x, site.z+z);
            }
            ready();
        }

        void ready() {
            for (var site : sites) {
                if (!level.isPositionEntityTicking(site.getMiddleBlockPosition(150).north(16))) {
                    h.runAfterDelay(10, this::ready);
                    return;
                }
            }
            level.setDayTime(2000);
            for (var site : sites) {
                var center = site.getMiddleBlockPosition(150);
                for (int x = -22; x <= 6; x++) for (int z = -5; z <= 5; z++) {
                    level.setBlock(center.offset(x,-1,z), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                }
                var pen = center.north(16);
                for (int x = -5; x <= 5; x++) for (int z = -5; z <= 5; z++) {
                    level.setBlock(pen.offset(x,-1,z), Blocks.STONE.defaultBlockState(), 2);
                    if (Math.abs(x)==5 || Math.abs(z)==5) for (int y=0; y<3; y++)
                        level.setBlock(pen.offset(x,y,z), Blocks.GLASS.defaultBlockState(), 2);
                }
                for (int i=0; i<12; i++) {
                    var cow = new Cow(EntityType.COW, level);
                    cow.setPersistenceRequired();
                    cow.setPos(pen.getX()-2.5+2*(i%4),150,pen.getZ()-1.5+2*(i/4));
                    h.assertTrue(level.addFreshEntity(cow), "cow spawn");
                }
                var maid = new EntityMaid(level);
                maid.setTame(true, true);
                maid.setOwnerUUID(client.player().getUUID());
                maid.setPersistenceRequired();
                maid.setInvulnerable(true);
                maid.setPos(center.getX()+0.5,150,center.getZ()+0.5);
                var sp = maid.getSchedulePos();
                sp.setWorkPos(center); sp.setIdlePos(center); sp.setSleepPos(center);
                sp.restrictTo(maid); maid.setHomeModeEnable(true);
                maid.setMaidBackpackType(new BigBackpack());
                maid.getMaidBauble().setStackInSlot(0,new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                h.assertTrue(level.addFreshEntity(maid), "maid spawn");
                maids.add(maid);
            }
            h.runAfterDelay(30, () -> {
                control(false);
                h.runAfterDelay(250, this::begin);
            });
        }

        void begin() {
            for (int i=0; i<4; i++) {
                var m = maids.get(i);
                h.assertTrue(level.getEntity(m.getUUID()) == m && !level.isPositionEntityTicking(m.blockPosition()), "baseline residency");
                var p = sites.get(i).getMiddleBlockPosition(150);
                m.setPos(p.getX()+0.5,150,p.getZ()+0.5);
            }
            sample("idle");
            var supplier = maids.get(2);
            h.assertTrue(supplier.getOwner()==client.player(), "mock owner resolution");
            supplier.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.BREAD, 3), false);
            supplier.setTask(TaskRemoteSupply.INSTANCE);
            var guest = maids.get(1);
            guest.getSchedulePos().setDimension(level.dimension().location());
            guest.restrictTo(guest.blockPosition(), 24);
            h.assertTrue(MaidPicnicMovement.canLeave(guest), "picnic starting position is not eligible");
            var original = MaidSpacePublishing.observeGroupActivity(maids.get(1));
            var dest = sites.get(1).getMiddleBlockPosition(150).west(6);
            var place = new GroupActivity.Place(level.dimension().location().toString(),
                    new GroupActivity.Block(dest.getX(),dest.getY(),dest.getZ()));
            var phone = maids.getFirst();
            MaidMoveData.orderCoordinate(phone, sites.getFirst().getMiddleBlockPosition(150).west(16), level.dimension(), MoveArrival.MEET);
            h.runAfterDelay(25, () -> supply(supplier));
            outing(original, place, 0, false);
        }

        void supply(EntityMaid maid) {
            var id = MaidStableIdHelper.getOrCreateStableId(maid);
            var session = RemoteSupplySessions.get(id);
            client.player().getFoodData().setFoodLevel(4);
            try {
                var method = RemoteSupplyService.class.getDeclaredMethod("trySupplyFor", ServerPlayer.class, long.class);
                method.setAccessible(true);
                method.invoke(null, client.player(), (long)level.getServer().getTickCount());
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            int food = client.player().getFoodData().getFoodLevel();
            int left = maid.getAvailableBackpackInv().getStackInSlot(0).getCount();
            LogUtils.getLogger().info("HT_WORK session={} food={} bread={} ticking={}", session!=null, food, left,
                    level.isPositionEntityTicking(maid.blockPosition()));
            h.assertTrue(session!=null && food==9 && left==2 && !level.isPositionEntityTicking(maid.blockPosition()),
                    "supply must send one item without ticking the maid");
            MaidMoveData.orderCoordinate(maid, sites.get(2).getMiddleBlockPosition(150).west(16), level.dimension(), MoveArrival.HOME);
            h.runAfterDelay(15, () -> {
                h.assertTrue(session.isPaused(), "supply session must pause during travel");
                LogUtils.getLogger().info("HT_WORK paused=true");
            });
            h.runAfterDelay(175, () -> {
                h.assertTrue(session==RemoteSupplySessions.get(id) && !session.isPaused()
                        && maid.getTask()==TaskRemoteSupply.INSTANCE, "supply must resume the same session");
                LogUtils.getLogger().info("HT_WORK resumed=true");
                maid.setTask(TaskManager.getIdleTask());
                h.runAfterDelay(20, () -> {
                    h.assertTrue(RemoteSupplySessions.get(id)==null, "stale supply session");
                    LogUtils.getLogger().info("HT_WORK closed=true");
                });
            });
        }

        void outing(GroupActivity.Original original, GroupActivity.Place dest, int tick, boolean reached) {
            var m = maids.get(1);
            if (tick < 130) {
                boolean issued = MaidPicnicMovement.travel(m, outing, original, dest);
                if (tick==0) h.assertTrue(issued, "picnic did not start");
                boolean arrived = reached || MaidPicnicMovement.arrived(m,dest);
                h.runAfterDelay(5, () -> outing(original,dest,tick+5,arrived));
            } else {
                var state = MaidPicnicMovement.release(m,outing,original,true);
                if (tick<300 && state==GroupActivity.Participation.RETURNING) {
                    h.runAfterDelay(5, () -> outing(original,dest,tick+5,reached));
                    return;
                }
                LogUtils.getLogger().info("HT_WORK picnicArrived={} returned={}", reached, state);
                h.assertTrue(reached && state == GroupActivity.Participation.RESTORED
                        && MaidPicnicMovement.arrived(m,original.position()) && original.taskId().equals(m.getTask().getUid().toString()),
                        "picnic must arrive and restore the original task and position");
                h.runAfterDelay(250, this::waitPoint);
            }
        }

        void waitPoint() {
            var m=maids.getFirst();
            LogUtils.getLogger().info("HT_WORK meet={} waiting={} ticking={}", MaidMoveData.wasArrivedNotified(m),
                    MaidMoveData.hasTarget(m),level.isPositionEntityTicking(m.blockPosition()));
            h.assertTrue(MaidMoveData.wasArrivedNotified(m) && MaidMoveData.hasTarget(m)
                    && !level.isPositionEntityTicking(m.blockPosition()), "meeting failed to wait in standby");
            cycle();
        }

        void cycle() {
            if (phase==8) {
                control(false);
                h.runAfterDelay(240, this::finish);
                return;
            }
            control(phase%4==0 || phase%4==3);
            legs=0;
            runWalk(0);
        }

        void runWalk(int tick) {
            for (int i=0; i<4; i++) {
                var m=maids.get(i);
                var p=sites.get(i).getMiddleBlockPosition(150);
                if (tick==0 || !MaidMoveData.hasTarget(m)) {
                    if (tick>0) legs++;
                    var goal=m.getX()<p.getX()-8 ? p : p.west(16);
                    MaidMoveData.orderCoordinate(m, goal, level.dimension(), MoveArrival.HOME);
                }
            }
            if (tick==200) legs=0;
            if (tick<400) {
                h.runAfterDelay(1, () -> runWalk(tick+1));
                return;
            }
            sample(forced?"wide":"native");
            h.assertTrue(legs>=4, "no sustained walking throughput");
            phase++;
            cycle();
        }

        void sample(String label) {
            var times=level.getServer().getTickTimesNanos().clone();
            Arrays.sort(times);
            int ticking=0, neighbors=0;
            for (int i=0;i<4;i++) {
                if(level.isPositionEntityTicking(maids.get(i).blockPosition())) ticking++;
                if(level.isPositionEntityTicking(sites.get(i).getMiddleBlockPosition(150).north(16))) neighbors++;
            }
            LogUtils.getLogger().info("HT_SAMPLE mode={} phase={} legs={} ticking={} neighbors={} p50={} p95={}",
                    label,phase,legs,ticking,neighbors,times[50],times[94]);
        }

        void finish() {
            sample("rest");
            for (var m:maids) {
                h.assertTrue(level.getEntity(m.getUUID())==m, "lost resident");
                h.assertTrue(!MaidMoveData.hasTarget(m) && !level.isPositionEntityTicking(m.blockPosition()), "not back in standby");
            }
            watchAndBlocked();
        }

        void watchAndBlocked() {
            var watch = maids.getFirst();
            var wifi = WifiBlockRegistry.get(level.getServer());
            var anchor = watch.chunkPosition();
            wifi.add(level.dimension(),anchor);
            watch.getMaidBauble().setStackInSlot(0,new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            var goal=sites.getFirst().getMiddleBlockPosition(150);
            if (watch.getX()>goal.getX()-8) goal=goal.west(16);
            MaidMoveData.orderCoordinate(watch,goal,level.dimension(),MoveArrival.HOME);
            var blocked=maids.get(1);
            blocked.setNoAi(true);
            MaidMoveData.orderCoordinate(blocked,blocked.blockPosition().west(10),level.dimension(),MoveArrival.HOME);
            h.runAfterDelay(200, () -> {
                h.assertTrue(!MaidMoveData.hasTarget(watch) && level.getEntity(watch.getUUID())==watch,"covered watch");
                h.assertTrue(level.isPositionEntityTicking(blocked.blockPosition()),"blocked command lost initial lease");
                wifi.remove(level.dimension(),anchor);
                MaidMoveData.orderCoordinate(watch,watch.blockPosition().west(10),level.dimension(),MoveArrival.HOME);
                h.runAfterDelay(350, () -> {
                    h.assertTrue(!level.isPositionEntityTicking(watch.blockPosition()),"watch outside WiFi received ticks");
                    h.assertTrue(level.getEntity(blocked.getUUID())==blocked && !level.isPositionEntityTicking(blocked.blockPosition())
                            && MaidMoveData.hasTarget(blocked),"stuck command must back off without losing target");
                    LogUtils.getLogger().info("HT_WORK watch=true backoff=true");
                    cleanup();
                });
            });
        }

        void cleanup() {
            for (var m:maids) {
                if (MaidMoveData.hasTarget(m)) MaidMoveData.applyArrival(m);
                m.getMaidBauble().setStackInSlot(0,ItemStack.EMPTY);
                m.discard();
                com.huhutalk.core.contact.MaidContactBook.get(level.getServer()).remove(MaidStableIdHelper.getOrCreateStableId(m));
            }
            client.close();
            h.succeed();
        }
    }
}
