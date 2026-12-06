package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class AgentRanchWorkTest {
    @Rule public final TemporaryFolder saves = new TemporaryFolder();

    @Test
    public void reopensWorkEvidenceWithWorldDimensionAndOwnerScope() throws IOException {
        var overworld = ResourceLocation.withDefaultNamespace("overworld");
        var nether = ResourceLocation.withDefaultNamespace("the_nether");
        var owner = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var position = new BlockPos(12, 64, -20);
        var product = "minecraft:milk_bucket";
        var feed = new AgentRanchWork.Fact(UUID.randomUUID(), owner, maid, overworld, position, 1200,
                AgentRanchWork.Kind.FEED, ResourceLocation.withDefaultNamespace("cow"), Set.of(product),
                List.of(UUID.randomUUID()), "minecraft:wheat consumed=1");
        var census = new AgentRanchWork.Fact(UUID.randomUUID(), owner, maid, overworld, position, 25200,
                AgentRanchWork.Kind.CENSUS, feed.species(), Set.of(product), List.of(), "complete count=0");

        var world = new AgentRanchWork();
        world.record(feed);
        world.record(census);
        world.registerPen(overworld, feed.species(), position, Set.of(position, position.east()));
        var savedFile = saves.newFile("ranch-work.dat").toPath();
        NbtIo.writeCompressed(world.save(new CompoundTag(), null), savedFile);
        var reopened = AgentRanchWork.load(NbtIo.readCompressed(savedFile, NbtAccounter.unlimitedHeap()), null);
        assertEquals(feed, reopened.lookup(feed.id()));
        assertEquals(census, reopened.lookup(census.id()));
        assertEquals(List.of(feed), reopened.known(owner, maid, overworld, product));
        assertTrue(reopened.known(owner, maid, nether, product).isEmpty());
        assertTrue(reopened.known(UUID.randomUUID(), maid, overworld, product).isEmpty());
        assertTrue(reopened.known(owner, UUID.randomUUID(), overworld, product).isEmpty());
        assertEquals(List.of(position), reopened.penAnchors(overworld, feed.species(), position.east().above()));
        assertTrue(reopened.penAnchors(overworld, feed.species(), position.west()).isEmpty());
        assertTrue(reopened.penAnchors(nether, feed.species(), position).isEmpty());

        var otherFile = saves.newFile("other-world-ranch-work.dat").toPath();
        NbtIo.writeCompressed(new AgentRanchWork().save(new CompoundTag(), null), otherFile);
        var otherSave = AgentRanchWork.load(NbtIo.readCompressed(otherFile, NbtAccounter.unlimitedHeap()), null);
        assertTrue(otherSave.known(owner, maid, overworld, product).isEmpty());
        assertTrue(otherSave.penAnchors(overworld, feed.species(), position).isEmpty());
    }
}
