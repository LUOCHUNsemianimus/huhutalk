package com.huhutalk.core.status;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.MaidStatus;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.contact.MaidContactEntry;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class MaidContactLifecycleGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void contactLifecycle(GameTestHelper helper) {
        new Trial(helper).start();
    }

    private static final class Trial implements GameTestListener {
        private final GameTestHelper h;
        private final MaidContactBook book;
        private EntityMaid maid;
        private String id;
        private long shutdownTime;
        private int deaths;

        Trial(GameTestHelper h) {
            this.h = h;
            this.book = MaidContactBook.get(h.getLevel().getServer());
            h.testInfo.addListener(this);
        }

        void start() {
            maid = new EntityMaid(h.getLevel());
            BlockPos pos = h.absolutePos(new BlockPos(1, 2, 1));
            maid.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
            maid.setNoAi(true);
            maid.setNoGravity(true);
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal("Contact Lifecycle Test Maid"));
            id = MaidStableIdHelper.getOrCreateStableId(maid);
            h.assertTrue(book.getEntry(id) == null, "initial: contact already exists: " + describe());
            h.assertTrue(h.getLevel().addFreshEntity(maid), "initial: maid spawn failed: " + describe());
            h.runAfterDelay(110, this::shutdown);
        }

        void shutdown() {
            MaidContactEntry entry = expect("shutdown scan", MaidStatus.SHUTDOWN);
            shutdownTime = entry.getLastSeenTime();
            deaths = entry.getDeathCount();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.runAfterDelay(110, this::online);
        }

        void online() {
            MaidContactEntry entry = expect("online scan", MaidStatus.ONLINE);
            String dimension = maid.level().dimension().location().toString();
            h.assertTrue(maid.getName().getString().equals(entry.getName())
                    && dimension.equals(entry.getDimension()) && entry.getLastSeenTime() > shutdownTime,
                    "online scan: name/dimension/time mismatch: " + describe() + " expectedDimension=" + dimension
                            + " shutdownTime=" + shutdownTime);
            h.assertTrue(maid.hurt(h.getLevel().damageSources().generic(), Float.MAX_VALUE),
                    "death damage: rejected: " + describe());
            h.runAfterDelay(1, this::dead);
        }

        void dead() {
            h.assertTrue(!maid.isAlive(), "death event: maid still alive: " + describe());
            MaidContactEntry entry = expect("death event", MaidStatus.DEAD);
            h.assertTrue(entry.getDeathCount() == deaths + 1,
                    "death event: death count did not increase once: " + describe() + " baseline=" + deaths);
            h.runAfterDelay(110, this::afterDeathScan);
        }

        void afterDeathScan() {
            MaidContactEntry entry = expect("post-death scan", MaidStatus.DEAD);
            h.assertTrue(entry.getDeathCount() == deaths + 1,
                    "post-death scan: death count changed: " + describe() + " baseline=" + deaths);
            h.succeed();
        }

        MaidContactEntry expect(String phase, MaidStatus expected) {
            MaidContactEntry entry = book.getEntry(id);
            String actual = describe();
            System.out.println("[MaidContactLifecycle] " + phase + " " + actual);
            h.assertTrue(entry != null && id.equals(entry.getStableId()) && entry.getStatus() == expected,
                    phase + ": expected " + expected + ": " + actual);
            return entry;
        }

        String describe() {
            MaidContactEntry entry = id == null ? null : book.getEntry(id);
            return "id=" + id + " entry=" + (entry == null ? "null" :
                    "{id=" + entry.getStableId() + ", status=" + entry.getStatus() + ", name=" + entry.getName()
                            + ", dimension=" + entry.getDimension() + ", time=" + entry.getLastSeenTime()
                            + ", deaths=" + entry.getDeathCount() + "}");
        }

        private void cleanup() {
            if (maid != null) maid.discard();
            if (id != null) book.remove(id);
        }

        public void testStructureLoaded(GameTestInfo test) {}
        public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
        public void testFailed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
        public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
    }
}
