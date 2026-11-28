package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentLookAroundTest {
    @Test public void headMustReachEachSectorAndSweepFinishesAtSameStation() {
        var sweep = new AgentLookAround();
        var station = new Vec3(0.5, 64, 0.5);
        sweep.reset(station, AgentScoutObservation.ResourceTarget.LOG, 175, 10);
        assertTrue(sweep.arrived(-185));
        sweep.observed();
        assertFalse(sweep.arrived(175));
        assertTrue(sweep.arrived(-140));
        for (int i = 1; i < AgentLookAround.SECTORS; i++) sweep.observed();
        assertTrue(sweep.done(20));
        assertTrue(sweep.matches(station.add(0.05, 0, 0), AgentScoutObservation.ResourceTarget.LOG));
        assertFalse(sweep.matches(station.add(0.5, 0, 0), AgentScoutObservation.ResourceTarget.LOG));
        assertFalse(sweep.matches(station, AgentScoutObservation.ResourceTarget.STONE));
        sweep.reset(station, AgentScoutObservation.ResourceTarget.LOG, 0, 30);
        assertTrue(sweep.done(30 + AgentLookAround.TIMEOUT));
    }

    @Test public void interruptionsCannotExtendEpisodeButArrivalAtNewStandCanRestart() {
        var sweep = new AgentLookAround();
        var start = new Vec3(.5, 64, .5);
        var kind = AgentScoutObservation.ResourceTarget.IRON;
        sweep.startIfNeeded(start, kind, 0, 10);
        for (int tick = 11; tick < 130; tick++) {
            sweep.interrupt();
            sweep.prepare(start.add((tick % 2) * .2, 0, 0), kind, tick, tick);
            assertFalse(sweep.done(tick));
        }
        assertTrue(sweep.done(130));
        sweep.navigationArrived();
        sweep.prepare(start.add(.2, 0, 0), kind, 0, 131);
        assertTrue(sweep.done(131));
        sweep.prepare(start.add(2, 0, 0), kind, 0, 132);
        assertFalse(sweep.done(132));
        assertTrue(sweep.done(252));
    }

    @Test public void sectorUsesActualHorizontalBearingAndWraps() {
        Vec3 eye = new Vec3(0.5, 65, 0.5);
        assertTrue(AgentLookAround.inSector(eye, new BlockPos(0, 64, 10), 0));
        assertFalse(AgentLookAround.inSector(eye, new BlockPos(10, 64, 0), 0));
        assertTrue(AgentLookAround.inSector(eye, new BlockPos(0, 64, -10), -180));
        assertTrue(AgentLookAround.inSector(eye, new BlockPos(-10, 64, 0), 90));
        assertTrue(AgentLookAround.inSector(eye, new BlockPos(-5, 64, 10), -3));
    }
    @Test public void changingRequestedKindDoesNotRestartAtSameStand() {
        var sweep = new AgentLookAround();
        var stand = new Vec3(.5, 64, .5);
        sweep.request(AgentScoutObservation.ResourceTarget.LOG);
        sweep.startIfNeeded(stand, AgentScoutObservation.ResourceTarget.LOG, 0, 0);
        for (int i = 0; i < AgentLookAround.SECTORS; i++) sweep.observed();
        sweep.finishExplicit();
        sweep.request(AgentScoutObservation.ResourceTarget.STONE);
        sweep.startIfNeeded(stand, AgentScoutObservation.ResourceTarget.STONE, 0, 1);
        sweep.prepare(stand, AgentScoutObservation.ResourceTarget.STONE, 0, 1);
        assertTrue(sweep.done(1));
        sweep.navigationArrived();
        sweep.prepare(stand.add(2, 0, 0), AgentScoutObservation.ResourceTarget.STONE, 0, 2);
        assertFalse(sweep.done(2));
    }
    @Test public void automaticNeedChangeStillStartsNewSweep() {
        var sweep = new AgentLookAround();
        var stand = new Vec3(.5, 64, .5);
        sweep.startIfNeeded(stand, AgentScoutObservation.ResourceTarget.LOG, 0, 0);
        for (int i = 0; i < AgentLookAround.SECTORS; i++) sweep.observed();
        assertTrue(sweep.done(1));
        sweep.startIfNeeded(stand, AgentScoutObservation.ResourceTarget.STONE, 0, 2);
        assertFalse(sweep.done(2));
        assertTrue(sweep.matches(stand, AgentScoutObservation.ResourceTarget.STONE));
    }
}
