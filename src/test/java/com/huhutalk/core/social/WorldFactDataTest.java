package com.huhutalk.core.social;

import com.huhutalk.core.social.WorldFactData.Kind;
import com.huhutalk.core.social.WorldFactData.Knowledge;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class WorldFactDataTest {
    private static final ResourceLocation OVERWORLD = ResourceLocation.withDefaultNamespace("overworld");
    private static final ResourceLocation NETHER = ResourceLocation.withDefaultNamespace("the_nether");
    private static final ResourceLocation DAMAGE = ResourceLocation.withDefaultNamespace("fall");
    private static final ResourceLocation ADVANCEMENT = ResourceLocation.withDefaultNamespace("story/smelt_iron");
    private static final BlockPos POSITION = new BlockPos(21, 64, -3);
    private static final long POLL = 200;
    private static final String HOME = "minecraft:overworld/64";
    private final UUID owner = UUID.randomUUID();
    private final UUID follower = UUID.randomUUID();
    private final UUID homeMaid = UUID.randomUUID();

    @Test
    public void incidentAudienceSurvivesReloadAndNeverBackfillsFromLaterEvents() throws IOException {
        var data = new WorldFactData();
        data.recordIncident(owner, Kind.ADVANCEMENT, 4, NETHER, POSITION, ADVANCEMENT, () -> List.of(follower));
        data.recordIncident(owner, Kind.DEATH, 6, NETHER, POSITION, DAMAGE, () -> List.of(follower));
        data.recordIncident(owner, Kind.DANGER, 8, NETHER, POSITION, DAMAGE, () -> List.of(follower));
        data.recordIncident(owner, Kind.DANGER, 8, OVERWORLD, POSITION, DAMAGE, List::of);
        var before = data.knownFacts(owner, follower, 9);
        assertEquals(List.of(Kind.ADVANCEMENT, Kind.DEATH, Kind.DANGER),
                before.stream().map(WorldFactData.KnownFact::kind).toList());
        assertTrue(before.stream().allMatch(fact -> fact.knowledge() == Knowledge.WITNESSED
                && fact.evidence().dimension().equals(NETHER) && fact.evidence().position().equals(POSITION)));

        var restored = roundTrip(data);
        restored.recordIncident(owner, Kind.ADVANCEMENT, 10, OVERWORLD, POSITION, ADVANCEMENT,
                this::unexpectedWitnessScan);
        restored.recordIncident(owner, Kind.DEATH, 6, NETHER, POSITION, DAMAGE, this::unexpectedWitnessScan);
        restored.recordIncident(owner, Kind.DANGER, 10, NETHER, POSITION, DAMAGE, this::unexpectedWitnessScan);
        restored.recordIncident(owner, Kind.DANGER, 10, OVERWORLD, POSITION, DAMAGE, this::unexpectedWitnessScan);
        assertEquals(before, restored.knownFacts(owner, follower, 10));
        assertTrue(restored.knownFacts(owner, homeMaid, 10).isEmpty());
        assertTrue(restored.knownFacts(UUID.randomUUID(), follower, 10).isEmpty());
        assertTrue(new WorldFactData().knownFacts(owner, follower, 10).isEmpty());

        restored.recordIncident(owner, Kind.DANGER, 200, OVERWORLD, POSITION, DAMAGE, () -> List.of(homeMaid));
        assertEquals(OVERWORLD, restored.knownFacts(owner, homeMaid, 200).getFirst().evidence().dimension());
        assertEquals(before, restored.knownFacts(owner, follower, 200));
    }

    @Test
    public void longAbsenceAndReturnOnlyExposeObservedDurationToTheMaidAtHome() throws IOException {
        var data = new WorldFactData();
        sample(data, false, 0);
        long threshold = POLL + WorldFactData.LONG_ABSENCE_TICKS;
        for (long now = POLL; now < threshold; now += POLL) sample(data, true, now);
        assertTrue(data.knownFacts(owner, homeMaid, threshold - 1).isEmpty());
        data = roundTrip(data);
        sample(data, true, threshold);
        sample(data, true, threshold);
        var absence = data.knownFacts(owner, homeMaid, threshold).getFirst();
        assertEquals(Kind.LONG_ABSENCE, absence.kind());
        assertDurationOnly(absence, WorldFactData.LONG_ABSENCE_TICKS);

        data = roundTrip(data);
        sample(data, true, threshold + POLL);
        sample(data, false, threshold + 2 * POLL);
        sample(data, false, threshold + 3 * POLL);
        var facts = data.knownFacts(owner, homeMaid, threshold + 3 * POLL);
        assertEquals(2, facts.size());
        assertEquals(absence, facts.getFirst());
        assertEquals(Kind.RETURN_HOME, facts.getLast().kind());
        assertDurationOnly(facts.getLast(), WorldFactData.LONG_ABSENCE_TICKS + POLL);
        assertEquals(facts, roundTrip(data).knownFacts(owner, homeMaid, threshold + 3 * POLL));
        assertTrue(data.knownFacts(owner, follower, threshold + 3 * POLL).isEmpty());
        assertTrue(data.knownFacts(UUID.randomUUID(), homeMaid, threshold + 3 * POLL).isEmpty());
    }

    @Test
    public void unobservedGapOrUnloadCannotInventAnAbsenceOrReturn() throws IOException {
        var data = new WorldFactData();
        sample(data, false, 0);
        sample(data, true, POLL);
        long gapEnd = POLL + WorldFactData.LONG_ABSENCE_TICKS;
        data = roundTrip(data);
        sample(data, true, gapEnd);
        sample(data, false, gapEnd + POLL);
        assertTrue(data.knownFacts(owner, homeMaid, gapEnd + POLL).isEmpty());

        long end = 2 * gapEnd + POLL;
        for (long now = gapEnd + 2 * POLL; now <= end; now += POLL) sample(data, true, now);
        var absence = data.knownFacts(owner, homeMaid, end);
        assertEquals(1, absence.size());
        data.forgetHomeObservation(owner, homeMaid);
        data = roundTrip(data);
        sample(data, false, end + POLL);
        assertEquals(absence, data.knownFacts(owner, homeMaid, end + POLL));
    }

    @Test
    public void capsEncodedSizeAndPrunesExpiredFactsAndHomeWatches() throws IOException {
        var data = new WorldFactData();
        for (int group = 0; group < 9; group++) {
            UUID person = group == 0 ? owner : UUID.randomUUID();
            for (int i = 0; i <= WorldFactData.MAX_OWNER_FACTS; i++) {
                long at = group * 1000L + i;
                var witnesses = new ArrayList<UUID>();
                witnesses.add(follower);
                while (witnesses.size() <= WorldFactData.MAX_WITNESSES) witnesses.add(UUID.randomUUID());
                data.recordIncident(person, Kind.DEATH, at, OVERWORLD, POSITION, DAMAGE, () -> witnesses);
            }
        }
        var tag = data.save(new CompoundTag(), null);
        var facts = tag.getList("facts", Tag.TAG_COMPOUND);
        assertEquals(WorldFactData.MAX_FACTS, facts.size());
        assertEquals(WorldFactData.MAX_WITNESSES, facts.getCompound(0).getList("audience", Tag.TAG_INT_ARRAY).size());
        assertTrue(compress(data).length < 768 * 1024);

        data = new WorldFactData();
        for (int i = 0; i <= WorldFactData.MAX_OWNER_FACTS; i++) {
            data.recordIncident(owner, Kind.DEATH, i, OVERWORLD, POSITION, DAMAGE, () -> List.of(follower));
        }
        var known = data.knownFacts(owner, follower, WorldFactData.MAX_OWNER_FACTS);
        assertEquals(WorldFactData.MAX_OWNER_FACTS, known.size());
        assertEquals(1L, known.getFirst().evidence().gameTick());
        sample(data, false, 0);
        data = roundTrip(data);
        long expired = WorldFactData.RETAIN_TICKS + WorldFactData.MAX_OWNER_FACTS;
        assertTrue(data.knownFacts(owner, follower, expired).isEmpty());
        assertFalse(data.isDirty());
        data.prune(expired);
        assertTrue(data.isDirty());
        tag = data.save(new CompoundTag(), null);
        assertTrue(tag.getList("facts", Tag.TAG_COMPOUND).isEmpty());
        assertTrue(tag.getList("homes", Tag.TAG_COMPOUND).isEmpty());
    }

    private void sample(WorldFactData data, boolean away, long now) {
        data.observeHome(owner, homeMaid, OVERWORLD, HOME, away, now, POLL);
    }

    private List<UUID> unexpectedWitnessScan() {
        fail("A duplicate must keep the audience from the original observation");
        return List.of();
    }

    private static void assertDurationOnly(WorldFactData.KnownFact fact, long duration) {
        assertEquals(Knowledge.DURATION_ONLY, fact.knowledge());
        assertEquals(duration, fact.observedAwayTicks());
        assertNull(fact.evidence());
    }

    private static WorldFactData roundTrip(WorldFactData data) throws IOException {
        byte[] bytes = compress(data);
        var tag = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.create(4 * 1024 * 1024));
        return WorldFactData.load(tag, null);
    }

    private static byte[] compress(WorldFactData data) throws IOException {
        var out = new ByteArrayOutputStream();
        NbtIo.writeCompressed(data.save(new CompoundTag(), null), out);
        return out.toByteArray();
    }
}
