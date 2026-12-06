package com.huhutalk.core.social;

import com.huhutalk.common.SystemText;
import com.huhutalk.common.chat.GroupChat;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupTeamDelegationTest {
    @Test
    public void typedWorkStartsAtTheExactMention() {
        var owner = GroupChat.Actor.player(UUID.randomUUID());
        var bell = GroupChat.Actor.maid(UUID.randomUUID());
        var leaf = GroupChat.Actor.maid(UUID.randomUUID());
        var group = new GroupChat.Group(UUID.randomUUID(), "Fixture", List.of(
                new GroupChat.Member(owner, "Owner", null),
                new GroupChat.Member(bell, "小铃", owner.id()),
                new GroupChat.Member(leaf, "小叶", owner.id())));
        var first = new GroupChat.Mention(bell, 0);
        var items = Set.of("minecraft:oak_log", "minecraft:wheat");
        for (String question : List.of(
                "@小铃 请在群里用一句话说说你负责收集哪种原木，句末带上 WORKLOG8。",
                "@小铃 你收集哪种原木？")) {
            assertNull(GroupTeamRequest.parseBindings(question, group, List.of(first), Set.of(bell), null, items::contains));
        }
        for (String command : List.of("@小铃 负责 小麦2", "@小铃 负责：小麦2",
                "@小铃：请种植小麦2", "@小铃 种小麦2")) {
            var bound = GroupTeamRequest.parseBindings(command, group, List.of(first), Set.of(bell), null, items::contains);
            assertEquals(Map.of("minecraft:wheat", 2), bound.request().items());
            assertEquals(Map.of("minecraft:wheat", bell.id()), bound.workers());
        }

        String firstClause = "@小铃 负责 minecraft:oak_log, ";
        var second = new GroupChat.Mention(leaf, firstClause.length());
        var both = List.of(first, second);
        var targets = Set.of(bell, leaf);
        var multi = GroupTeamRequest.parseBindings(firstClause + "@小叶 种小麦", group, both, targets, null, items::contains);
        assertEquals(Map.of("minecraft:oak_log", bell.id(), "minecraft:wheat", leaf.id()), multi.workers());
        for (String invalid : List.of("@小叶 负责 minecraft:oak_log", "@小铃 种小麦", "@小叶 种未知物品")) {
            var bound = GroupTeamRequest.parseBindings(firstClause + invalid, group, both, targets, null, items::contains);
            assertNull(bound.request());
            assertTrue(bound.workers().isEmpty());
        }
        for (var resolved : List.of(Set.<GroupChat.Actor>of(), Set.of(leaf))) {
            var bound = GroupTeamRequest.parseBindings("@小铃 种小麦", group, List.of(first), resolved, null, items::contains);
            assertNull(bound.request());
        }
        assertNull(GroupTeamRequest.parseBindings("@小铃 种小麦", group, List.of(), Set.of(bell), null,
                items::contains).request());
    }

    @Test
    public void treatsHuntedFertilizerAsAProcessWithFourDeliverables() {
        var expected = Map.of("minecraft:wheat", 10, "minecraft:milk_bucket", 1,
                "minecraft:diamond", 1, "minecraft:leather", 3);
        String request = "【不限感知】80分钟：minecraft:wheat x10、minecraft:milk_bucket x1、"
                + "minecraft:diamond x1、minecraft:leather x3";
        var process = GroupTeamRequest.parse(request + "；过程：请自行制作武器，猎取骷髅的骨头做骨粉给小麦施肥",
                expected::containsKey);
        assertNotNull(process);
        assertEquals(expected, process.items());
        assertTrue(process.huntedFertilizer());
        assertFalse(GroupTeamRequest.parse(request, expected::containsKey).huntedFertilizer());
    }

    @Test
    public void freezesRegistryIdsAndAllQuantities() {
        var registered = Set.of("minecraft:wheat", "minecraft:milk_bucket", "minecraft:diamond",
                "minecraft:leather", "example:custom2");
        var request = GroupTeamRequest.parse("【不限感知】请大家带回小麦10、1桶牛奶、钻石1、皮革3、2 example:custom2",
                registered::contains);
        assertNotNull(request);
        assertEquals(Map.of("minecraft:wheat", 10, "minecraft:milk_bucket", 1, "minecraft:diamond", 1,
                "minecraft:leather", 3, "example:custom2", 2), request.items());
        assertEquals(Map.of("minecraft:milk_bucket", 2, "minecraft:diamond", 1),
                GroupTeamRequest.parse("【不限感知】Collect 2 milk buckets and diamonds 1", registered::contains).items());
        assertEquals(Map.of("minecraft:wheat", 10, "example:custom2", 3),
                GroupTeamRequest.parse("【不限感知】收集小麦 x10、example:custom2×3", registered::contains).items());
        assertNull(GroupTeamRequest.parse("【不限感知】小麦10、未知物品1", registered::contains));
    }

    @Test
    public void parsesExactNaturalWorldCommission() {
        var expected = Map.of("minecraft:wheat", 10, "minecraft:milk_bucket", 1,
                "minecraft:diamond", 1, "minecraft:leather", 3);
        var request = GroupTeamRequest.parse("【不限感知】wheat 10, milk_bucket 1, diamond 1, leather 3",
                expected::containsKey);
        assertNotNull(request);
        assertEquals(GroupTeamRequest.Mode.START, request.mode());
        assertEquals(expected, request.items());
        assertEquals(0, request.minutes());
        var timed = GroupTeamRequest.parse("【不限感知】80分钟：wheat 10", expected::containsKey);
        assertNotNull(timed);
        assertEquals(80, timed.minutes());
        assertEquals(Map.of("minecraft:wheat", 10), timed.items());
        assertNull(GroupTeamRequest.parse("【不限感知】0 min: wheat 10", expected::containsKey));
    }

    @Test
    public void reportKeepsTranslationAndFitsAfterEscaping() {
        String key = "message.huhutalk.team.closed";
        int overhead = SystemText.of(key, "").length();
        String exact = "a".repeat(GroupChat.MAX_TEXT - overhead);
        assertEquals(SystemText.of(key, exact), GroupTeamDelegation.encodeReport("closed", exact));

        String prefix = "a".repeat(GroupChat.MAX_TEXT - overhead - 2);
        assertEquals(SystemText.of(key, prefix + "…"),
                GroupTeamDelegation.encodeReport("closed", prefix + "🌙later"));

        String escaped = "\"\\\n🌙".repeat(GroupChat.MAX_TEXT);
        String encoded = GroupTeamDelegation.encodeReport("closed", escaped);
        assertTrue(encoded.length() <= GroupChat.MAX_TEXT);
        String rendered = SystemText.render(encoded, (translation, args) -> {
            assertEquals(key, translation);
            assertEquals(1, args.length);
            return args[0].toString();
        });
        assertTrue(rendered.endsWith("…"));
        String retained = rendered.substring(0, rendered.length() - 1);
        assertTrue(escaped.startsWith(retained));
        int next = escaped.offsetByCodePoints(retained.length(), 1);
        assertTrue(SystemText.of(key, escaped.substring(0, next) + "…").length() > GroupChat.MAX_TEXT);
    }

    @Test
    public void parallelWorkersClaimDifferentGoalsAndCreditOnlyOnce() {
        var first = worker();
        var second = worker();
        var third = worker();
        var order = new GroupTeamLedger.Order(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 100, 7,
                List.of(first, second, third), Map.of("minecraft:oak_log", 5, "minecraft:spruce_log", 2,
                "minecraft:birch_log", 3));

        var oak = order.claim(first, "minecraft:oak_log", "a");
        assertNotNull(oak);
        assertNull(order.claim(second, "minecraft:oak_log", "duplicate"));
        assertNotNull(order.claim(second, "minecraft:spruce_log", "b"));
        assertNotNull(order.claim(third, "minecraft:birch_log", "c"));
        assertEquals(3, order.work.size());
        assertTrue(order.available(first).isEmpty());
        assertEquals(2, order.credit(oak, 2));
        assertEquals(0, order.credit(oak, 2));
        assertEquals(3, order.credit(order.work.get(first.entity()), 99));
        assertEquals(0, order.remaining("minecraft:oak_log"));

        for (int i = 0; i < GroupTeamLedger.MODEL_LIMIT; i++) assertTrue(order.charge());
        order.sequence++;
        order.wanted.put("minecraft:oak_log", 6);
        assertFalse(order.charge());
        assertEquals(100, order.started);
        assertEquals(1, order.remaining("minecraft:oak_log"));
    }

    @Test
    public void delayedFirstWorkerGetsPriorityAfterFailedAssignmentsAndExhaustedModelBudget() {
        var first = worker();
        var second = worker();
        var delayed = worker();
        var order = new GroupTeamLedger.Order(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 100, 7,
                List.of(first, second, delayed), Map.of("minecraft:wheat", 10, "minecraft:leather", 3));
        order.attempts.add(new GroupTeamLedger.Attempt(first, "minecraft:wheat", "acquisition_no_progress"));
        order.attempts.add(new GroupTeamLedger.Attempt(second, "minecraft:leather", "acquisition_no_progress"));
        order.modelCalls = order.modelLimit;
        assertFalse(order.charge());
        assertEquals(delayed, order.dispatchOrder().getFirst());
        assertNotNull(order.claim(delayed, "minecraft:wheat", "delayed-first"));
        assertNull(order.claim(second, "minecraft:wheat", "duplicate"));
        assertNotNull(order.claim(first, "minecraft:leather", "new-target"));
    }

    private static GroupTeamLedger.Worker worker() {
        return new GroupTeamLedger.Worker(UUID.randomUUID(), UUID.randomUUID());
    }

    @Test
    public void partialDeliveryAndCargoRetrySurviveReload() throws java.io.IOException {
        var carrier = worker();
        var peer = worker();
        String item = "minecraft:leather";
        var order = new GroupTeamLedger.Order(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 100, 7,
                List.of(carrier, peer), Map.of(item, 2));
        var original = order.claim(carrier, item, "original");
        assertEquals(1, order.credit(original, 1));
        order.work.clear();
        var unreachable = new GroupTeamLedger.Attempt(carrier, item, "team_handoff_unreachable");
        order.attempts.add(unreachable);
        order.cargo.put(carrier.entity(), Map.of(item, 1));
        var ledger = new GroupTeamLedger();
        ledger.put(order);
        var restored = binaryReload(ledger.save(new net.minecraft.nbt.CompoundTag(), null)).order(order.group);

        assertEquals(1, restored.remaining(item));
        var retry = restored.claim(carrier, item, "retry");
        assertNotNull(retry);
        assertEquals(1, retry.quantity());
        restored.work.clear();
        restored.attempts.add(unreachable);
        assertNull(restored.claim(carrier, item, "repeat"));
        assertNull(restored.claim(peer, item, "unneeded-acquisition"));
        restored.cargo.remove(carrier.entity());
        restored.cargo.put(peer.entity(), Map.of(item, 1));
        assertNotNull(restored.claim(peer, item, "relay"));
    }

    @Test
    public void reloadedReservationsPreservePartialTransfersWithoutCreditingOwner() throws java.io.IOException {
        var worker = worker();
        var order = new GroupTeamLedger.Order(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 100, 7,
                List.of(worker), Map.of("minecraft:milk_bucket", 2));
        var assignment = order.claim(worker, "minecraft:milk_bucket", "goal");
        var workerLocation = new GroupTeamLedger.WorkerPosition("minecraft:overworld",
                net.minecraft.world.level.ChunkPos.asLong(54, -16));
        order.workerPositions.put(worker.entity(), workerLocation);
        order.duration = 80 * GroupTeamLedger.TICKS_PER_MINUTE;
        order.recalling = true;
        order.reservations.put(worker.entity(), new GroupTeamLedger.Reservation("goal", "minecraft:bucket", 2, 0, 700)
                .credit(1));
        var ledger = new GroupTeamLedger();
        ledger.put(order);

        var audit = new GroupTeamDelegation.Audit(105, worker.entity(), "native_receipt", "team_handoff",
                null, null, null, "已移交一个实物桶".repeat(12_000));
        order.record(audit);
        var restored = binaryReload(ledger.save(new net.minecraft.nbt.CompoundTag(), null)).order(order.group);

        assertEquals(assignment, restored.work.get(worker.entity()));
        assertEquals(workerLocation, restored.workerPositions.get(worker.entity()));
        assertTrue(restored.workerChunks.isEmpty());
        assertEquals(List.of(audit), restored.audit);
        assertEquals(96000L, restored.duration);
        assertTrue(restored.recalling);
        assertEquals(1, restored.reservations.get(worker.entity()).remaining());
        assertEquals(2, restored.remaining("minecraft:milk_bucket"));
        assertTrue(restored.delivered.isEmpty());
    }

    @Test
    public void legacyEmptyAndInvalidOrdersDoNotHideValidRows() throws java.io.IOException {
        var group = UUID.randomUUID();
        var ledger = new GroupTeamLedger();
        ledger.put(new GroupTeamLedger.Order(UUID.randomUUID(), group, UUID.randomUUID(), 100, 7,
                List.of(worker()), Map.of("minecraft:wheat", 10)));
        var modern = ledger.save(new net.minecraft.nbt.CompoundTag(), null);
        var modernRows = modern.getList("orders", net.minecraft.nbt.Tag.TAG_COMPOUND);
        var valid = modernRows.getCompound(0);
        var corrupt = valid.copy();
        corrupt.putInt("length", -1);
        modernRows.add(0, corrupt);
        assertEquals(1, binaryReload(modern).orders().size());

        var legacy = new net.minecraft.nbt.CompoundTag();
        var rows = new net.minecraft.nbt.ListTag();
        rows.add(net.minecraft.nbt.StringTag.valueOf(""));
        rows.add(net.minecraft.nbt.StringTag.valueOf("{\"wanted\":{}}"));
        rows.add(net.minecraft.nbt.StringTag.valueOf(new String(valid.getByteArray("utf8"),
                java.nio.charset.StandardCharsets.UTF_8)));
        legacy.put("orders", rows);
        var restored = binaryReload(legacy);
        assertEquals(1, restored.orders().size());
        assertEquals(10, restored.order(group).remaining("minecraft:wheat"));
    }

    @Test
    public void recordedBoundaryPositionsAreWithinTheirRendezvousStands() {
        assertTrue(MiningMeeting.nearStand(new net.minecraft.world.phys.Vec3(57.400, 68, .024),
                new net.minecraft.core.BlockPos(57, 68, 0)));
        assertTrue(MiningMeeting.nearStand(new net.minecraft.world.phys.Vec3(57.041, 68, .900),
                new net.minecraft.core.BlockPos(57, 68, 1)));
        assertFalse(MiningMeeting.nearStand(new net.minecraft.world.phys.Vec3(57.041, 68, -.1),
                new net.minecraft.core.BlockPos(57, 68, 1)));
    }

    private static GroupTeamLedger binaryReload(net.minecraft.nbt.CompoundTag tag) throws java.io.IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        net.minecraft.nbt.NbtIo.writeCompressed(tag, bytes);
        return GroupTeamLedger.load(net.minecraft.nbt.NbtIo.readCompressed(
                new java.io.ByteArrayInputStream(bytes.toByteArray()),
                net.minecraft.nbt.NbtAccounter.create(4L * 1024 * 1024)), null);
    }
}
