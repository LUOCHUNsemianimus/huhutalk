package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.move.MoveArrival;
import com.huhutalk.core.supply.RemoteSupplySession;
import com.huhutalk.core.supply.RemoteSupplySessions;
import com.huhutalk.core.supply.TaskRemoteSupply;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(HuhuTalk.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MaidRemoteWorkGameTest {
    @GameTest(batch = "remoteSupplyLifecycle", template = "port_empty", timeoutTicks = 100)
    public static void remoteSupplyTaskLifecycle(GameTestHelper helper) {
        new Trial(helper).start();
    }

    private static final class Trial {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private ServerPlayer owner;
        private ProbeOwner probe;
        private final EntityMaid maid;
        private String stableId;

        private Trial(GameTestHelper helper) {
            this.helper = helper;
            level = helper.getLevel();
            maid = new EntityMaid(level);
        }

        private void start() {
            try {
                BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
                probe = ProbeOwner.connect(level, origin);
                owner = probe.player();
                maid.setPos(origin.getX() + 1.5, origin.getY(), origin.getZ() + 0.5);
                maid.setNoGravity(true);
                maid.setNoAi(true);
                maid.setInvulnerable(true);
                maid.setTame(true);
                maid.setOwnerUUID(owner.getUUID());
                maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                maid.getMaidInv().setStackInSlot(0, new ItemStack(Items.BREAD, 3));
                helper.assertTrue(level.addFreshEntity(maid), "maid must join the test level");
                stableId = MaidStableIdHelper.getOrCreateStableId(maid);
                maid.setTask(TaskRemoteSupply.INSTANCE);
                later(this::supply);
            } catch (RuntimeException | AssertionError failure) {
                cleanup();
                throw failure;
            }
        }

        private void supply() {
            RemoteSupplySession session = RemoteSupplySessions.get(stableId);
            var playerList = level.getServer().getPlayerList();
            helper.assertTrue(owner.isAlive() && !owner.isSpectator()
                            && playerList.getPlayer(owner.getUUID()) == owner && playerList.getPlayers().contains(owner),
                    "owner must be alive and online" + state());
            helper.assertTrue(maid.getOwner() == owner, "maid must resolve its owner" + state());
            helper.assertTrue(LoadedMaidIndex.find(level.getServer(), stableId) == maid,
                    "maid must resolve from the loaded index" + state());
            helper.assertTrue(PhoneHelper.hasPhone(maid), "maid must wear a recognized phone" + state());
            helper.assertTrue(session != null && !session.isPaused(), "END reconciliation must open a session" + state());
            owner.getFoodData().setFoodLevel(4);
            later(() -> afterSupply(session));
        }

        private void afterSupply(RemoteSupplySession session) {
            helper.assertTrue(owner.getFoodData().getFoodLevel() == 9
                    && maid.getMaidInv().getStackInSlot(0).getCount() == 2,
                    "must consume one bread and restore five food" + state());
            MaidMoveData.orderCoordinate(maid, maid.blockPosition().west(8), level.dimension(), MoveArrival.HOME);
            later(() -> {
                helper.assertTrue(RemoteSupplySessions.get(stableId) == session && session.isPaused(),
                        "movement must pause the original work session" + state());
                MaidMoveData.applyArrival(maid);
                later(() -> {
                    helper.assertTrue(maid.getTask() == TaskRemoteSupply.INSTANCE
                            && RemoteSupplySessions.get(stableId) == session && !session.isPaused(),
                            "arrival must restore the task and resume the original session" + state());
                    maid.setTask(TaskManager.getIdleTask());
                    later(() -> {
                        helper.assertTrue(RemoteSupplySessions.get(stableId) == null,
                                "switching to idle must close the work session" + state());
                        cleanup();
                        helper.succeed();
                    });
                });
            });
        }

        private void later(Runnable step) {
            helper.runAfterDelay(12, () -> {
                try {
                    step.run();
                } catch (RuntimeException | AssertionError failure) {
                    cleanup();
                    throw failure;
                }
            });
        }

        private String state() {
            var server = level.getServer();
            var session = RemoteSupplySessions.get(stableId);
            return " [owner=" + owner.getUUID() + ", alive=" + owner.isAlive()
                    + ", ownerRemoved=" + owner.getRemovalReason()
                    + ", online=" + server.getPlayerList().getPlayer(owner.getUUID())
                    + ", maid=" + maid.getUUID() + ", ownerUuid=" + maid.getOwnerUUID()
                    + ", resolvedOwner=" + maid.getOwner() + ", maidAlive=" + maid.isAlive()
                    + ", maidRemoved=" + maid.getRemovalReason()
                    + ", visible=" + LoadedMaidIndex.isVisible(level, maid)
                    + ", stableId=" + stableId + ", indexed=" + LoadedMaidIndex.find(server, stableId)
                    + ", task=" + maid.getTask().getUid() + ", session=" + session
                    + ", paused=" + (session != null && session.isPaused())
                    + ", food=" + owner.getFoodData().getFoodLevel()
                    + ", phoneSlot=" + maid.getMaidBauble().getStackInSlot(0)
                    + ", supplySlot=" + maid.getMaidInv().getStackInSlot(0) + "]";
        }

        private void cleanup() {
            try {
                if (MaidMoveData.hasTarget(maid)) {
                    MaidMoveData.applyArrival(maid);
                }
                maid.discard();
                if (stableId != null) {
                    RemoteSupplySessions.close(stableId);
                    MaidContactBook.get(level.getServer()).remove(stableId);
                }
            } finally {
                if (probe != null) {
                    probe.close();
                }
            }
        }
    }
}
