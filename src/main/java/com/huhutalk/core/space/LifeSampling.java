package com.huhutalk.core.space;

import java.util.Objects;

/** Per-maid cadence, evaluated only at the existing 200-tick observation slots. */
final class LifeSampling {
    private Object entity;
    private Object owner;
    private Object dimension;
    private long previous = Long.MIN_VALUE;
    private long environmentCycle = Long.MIN_VALUE;
    private long inventoryCycle = Long.MIN_VALUE;

    record Due(boolean environment, boolean inventory, boolean reset) {}

    Due due(long now, String id, Object entity, Object owner, Object dimension) {
        boolean reset = previous == Long.MIN_VALUE || now < previous || this.entity != entity
                || !Objects.equals(this.owner, owner) || !Objects.equals(this.dimension, dimension);
        if (reset) {
            this.entity = entity;
            this.owner = owner;
            this.dimension = dimension;
            environmentCycle = Long.MIN_VALUE;
            inventoryCycle = Long.MIN_VALUE;
        }
        previous = now;
        long cycle = Math.floorDiv(now + 19, 200);
        int phase = Math.floorMod(id.hashCode(), 18);
        boolean environment = environmentCycle == Long.MIN_VALUE
                || (cycle > environmentCycle && Math.floorMod(cycle - phase, 3) == 0);
        boolean inventory = inventoryCycle == Long.MIN_VALUE
                || (cycle > inventoryCycle && Math.floorMod(cycle - phase, 18) == 0);
        if (environment) environmentCycle = cycle;
        if (inventory) inventoryCycle = cycle;
        return new Due(environment, inventory, reset);
    }
}
