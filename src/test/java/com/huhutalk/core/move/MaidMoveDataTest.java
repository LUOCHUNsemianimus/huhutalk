package com.huhutalk.core.move;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.SchedulePos;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MaidMoveDataTest {
    @Test
    public void originalHomeSnapshotSurvivesRelocation() {
        SchedulePos home = new SchedulePos(new BlockPos(-4, 65, 3), new BlockPos(8, 66, -9), null,
                new ResourceLocation("minecraft", "overworld"));
        CompoundTag tag = new CompoundTag();
        MaidMoveData.saveOriginalHome(home, tag);

        BlockPos destination = new BlockPos(200, 80, 100);
        home.setWorkPos(destination);
        home.setIdlePos(destination);
        home.setSleepPos(destination);

        assertEquals(-4, tag.getInt("owx"));
        assertEquals(65, tag.getInt("owy"));
        assertEquals(3, tag.getInt("owz"));
        assertEquals(8, tag.getInt("oix"));
        assertEquals(66, tag.getInt("oiy"));
        assertEquals(-9, tag.getInt("oiz"));
        assertFalse(tag.contains("osx"));
    }

    @Test
    public void legacyTargetHasNoRequestTime() {
        CompoundTag tag = new CompoundTag();
        tag.putString("arrival", "MEET");
        assertEquals(0L, MaidMoveData.requestTime(tag));
        tag.putLong("requestTime", 123L);
        assertEquals(123L, MaidMoveData.requestTime(tag));
    }

    @Test
    public void onlyNotifiedMeetHasAlreadyReleasedItsMoveCount() {
        CompoundTag tag = new CompoundTag();
        tag.putString("arrival", "MEET");
        assertFalse(MaidMoveData.alreadyWaiting(tag));
        tag.putBoolean("arrivedNotified", true);
        assertTrue(MaidMoveData.alreadyWaiting(tag));
        tag.putString("arrival", "HOME");
        assertFalse(MaidMoveData.alreadyWaiting(tag));
    }

    @Test
    public void meetRangeIncludesHorizontalBoundary() {
        assertTrue(MaidMoveToTask.ownerWithinMeetRange(8, 0));
        assertFalse(MaidMoveToTask.ownerWithinMeetRange(8, 1));
        assertFalse(MaidMoveToTask.ownerWithinMeetRange(6, 6));
    }
}
