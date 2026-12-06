package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskBowAttack;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Skeleton;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class GroupTeamRolesGameTest {
    @GameTest(template = "workflow_empty", batch = "team_roles", timeoutTicks = 300)
    public static void ownerReassignsNativeGuardToProtectWeakCollector(GameTestHelper helper) throws IOException {
        guardTrial(helper, false);
    }

    @GameTest(template = "workflow_empty", batch = "explicit_team_guard", timeoutTicks = 300)
    public static void explicitGuardFollowsAndTargetsThreat(GameTestHelper helper) throws IOException {
        guardTrial(helper, true);
    }

    private static void guardTrial(GameTestHelper helper, boolean explicit) throws IOException {
        var origin = new BlockPos(explicit ? 850070 : 849046, 234, 832024);
        var trial = new GroupTeamTrial(helper, false, origin);
        var threat = new Skeleton(EntityType.SKELETON, helper.getLevel()) {
            @Override
            protected boolean shouldDespawnInPeaceful() {
                return false;
            }
        };
        threat.setNoAi(true);
        cleanupOnFailure(helper, trial, threat::discard);
        var weak = trial.maids.get(0);
        var guard = trial.maids.get(1);
        var other = trial.maids.get(2);
        weak.setCustomName(Component.literal("Field Worker"));
        guard.setCustomName(Component.literal("Archer"));
        other.setCustomName(Component.literal("Reserve"));
        if (explicit) {
            weak.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        } else {
            weak.setHealth(weak.getMaxHealth() * 0.4f);
        }
        weak.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.IRON_SHOVEL));
        guard.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.ARROW, 32));
        guard.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
        guard.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        guard.setPos(origin.getX() - 4.5, origin.getY(), origin.getZ() + 4.5);
        for (int x = 3; x <= 5; x++) {
            helper.getLevel().setBlockAndUpdate(origin.offset(x, 0, -2), Blocks.SAND.defaultBlockState());
        }
        var ledger = GroupTeamLedger.get(helper.getLevel().getServer());
        var progress = new GuardWorkEvidence();
        if (explicit) {
            for (int x = 2; x <= 6; x++) for (int z = -4; z <= 4; z += 2) {
                helper.getLevel().setBlockAndUpdate(origin.offset(x, 0, z), Blocks.SAND.defaultBlockState());
            }
            helper.onEachTick(() -> {
                if (trial.group == null) return;
                var order = ledger.order(trial.group);
                if (order == null) return;
                int sand = 0;
                var bag = weak.getAvailableBackpackInv();
                for (int slot = 0; slot < bag.getSlots(); slot++) {
                    var stack = bag.getStackInSlot(slot);
                    if (stack.is(Items.SAND)) sand += stack.getCount();
                }
                int gain = sand - progress.sand;
                progress.sand = sand;
                var assignment = order.work.get(weak.getUUID());
                if (gain <= 0 || assignment == null || !assignment.item().equals("minecraft:sand")
                        || !GroupTeamGuard.owns(guard, order)) return;
                long tick = helper.getLevel().getGameTime();
                var walk = guard.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
                boolean following = walk != null
                        && walk.getTarget() instanceof net.minecraft.world.entity.ai.behavior.EntityTracker tracker
                        && tracker.getEntity() == weak;
                boolean targeting = guard.getTarget() == threat;
                progress.following |= following;
                progress.targeting |= targeting;
                com.mojang.logging.LogUtils.getLogger().info(
                        "Explicit guard work order={} tick={} goal={} collector={} archer={} sandGain={} following={} targeting={}",
                        order.id, tick, assignment.goal(), weak.getUUID(), guard.getUUID(), gain, following, targeting);
            });
        }
        var sequence = helper.startSequence().thenIdle(5).thenWaitUntil(trial::contactsReady).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    trial.delegate("【不限感知】sand x64");
                    var order = ledger.order(trial.group);
                    send(helper, trial, "职责 Field Worker 采集", List.of());
                    if (!explicit) send(helper, trial, "职责 Field Worker 猎手", List.of());
                    if (explicit) {
                        var member = trial.currentGroup().members().stream()
                                .filter(m -> m.name().equals("Archer")).findFirst().orElseThrow();
                        send(helper, trial, GroupChat.mentionText(member) + " 请负责护卫",
                                List.of(new Mention(member.actor(), 0)));
                        helper.assertTrue(order.roles.get(member.actor().id()) == GroupTeamRoles.Role.GUARD
                                        && !new GroupTeamRoles.Capability(weak, null).needsEscort(),
                                "Explicit guard requires a persisted role and a protected collector");
                    }
                    var weakWorker = order.roster.stream().filter(w -> w.entity().equals(weak.getUUID())).findFirst().orElseThrow();
                    helper.assertTrue(order.roles.get(weakWorker.stableId()) == GroupTeamRoles.Role.GATHERER,
                            "The weak worker's hunter refusal must keep the previous role");
                    helper.assertTrue(new GroupTeamRoles.Capability(guard, null).guardTask() instanceof TaskBowAttack
                                    && new GroupTeamRoles.Capability(other, null).guardTask() == null,
                            "Native bow selection uses real armor, a bow and arrow inventory");
                }).thenWaitUntil(() -> {
                    var order = ledger.order(trial.group);
                    var assignment = order.work.get(weak.getUUID());
                    helper.assertTrue(assignment != null && assignment.item().equals("minecraft:sand")
                                    && !order.work.containsKey(guard.getUUID()) && GroupTeamGuard.owns(guard, order)
                                    && guard.getTask() instanceof TaskBowAttack,
                            "Waiting for sand work and native guard. Collector goal: "
                                    + (assignment == null ? "none" : assignment.goal())
                                    + ", delivered: " + (assignment == null ? 0 : assignment.reported())
                                    + ", archer task: " + guard.getTask().getUid()
                                    + ", sleeping: " + guard.isSleeping()
                                    + ", tick: " + helper.getLevel().getGameTime());
                    var walk = guard.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
                    helper.assertTrue(explicit ? progress.following : walk != null
                                    && walk.getTarget() instanceof net.minecraft.world.entity.ai.behavior.EntityTracker tracker
                                    && tracker.getEntity() == weak,
                            "Waiting for the guard to follow " + weak.getUUID() + ": " + walk
                                    + ", distance: " + guard.distanceTo(weak));
                    com.mojang.logging.LogUtils.getLogger().info("Guard fixture tick={} order={} archer={} collector={} assignment={}",
                            helper.getLevel().getGameTime(), order.id, guard.getUUID(), weak.getUUID(), assignment);
                });
        if (explicit) sequence.thenExecute(() -> {
            threat.setPos(weak.getX() + 1, weak.getY(), weak.getZ());
            helper.assertTrue(helper.getLevel().addFreshEntity(threat), "The actual threat must spawn");
        }).thenWaitUntil(() -> {
            var order = ledger.order(trial.group);
            helper.assertTrue(progress.targeting,
                    "Waiting for native targeting on a tick with actual sand gain");
            com.mojang.logging.LogUtils.getLogger().info("Guard threat tick={} order={} archer={} collector={} target={}",
                    helper.getLevel().getGameTime(), order.id, guard.getUUID(), weak.getUUID(), threat.getUUID());
        });
        sequence.thenExecute(() -> {
                    var order = ledger.order(trial.group);
                    var member = trial.currentGroup().members().stream()
                            .filter(m -> m.name().equals("Archer")).findFirst().orElseThrow();
                    send(helper, trial, GroupChat.mentionText(member) + " 请改任采集",
                            List.of(new Mention(member.actor(), 0)));
                    helper.assertTrue(order.roles.get(member.actor().id()) == GroupTeamRoles.Role.GATHERER
                                    && guard.getTask() == TaskManager.getIdleTask()
                                    && !GroupTeamGuard.owns(guard, order),
                            "The structured @ reassigns the role and releases the real guard mode");
                    var saved = GroupTeamLedger.load(ledger.save(new net.minecraft.nbt.CompoundTag(), trial.owner.registryAccess()),
                            trial.owner.registryAccess());
                    helper.assertTrue(saved.order(trial.group).roles.equals(order.roles),
                            "Role overrides must round-trip with stable roster identities");
                    send(helper, trial, "【不限感知】取消", List.of());
                    threat.discard();
                    trial.cleanup();
                }).thenSucceed();
    }

    private static final class GuardWorkEvidence {
        int sand;
        boolean following;
        boolean targeting;
    }

    @GameTest(template = "workflow_empty", batch = "team_native_hunt", timeoutTicks = 380)
    public static void bowHunterWithoutAxeUsesNativeDamageAndProvesPickup(GameTestHelper helper) throws IOException {
        var origin = new BlockPos(849558, 234, 832024);
        var trial = new GroupTeamTrial(helper, false, origin);
        var level = helper.getLevel();
        var hunter = trial.maids.getFirst();
        hunter.setCustomName(Component.literal("Bow Hunter"));
        for (var maid : trial.maids) maid.getAvailableBackpackInv().setStackInSlot(0, ItemStack.EMPTY);
        hunter.setTask(TaskManager.findTask(TaskBowAttack.UID).orElseThrow());
        hunter.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SHOVEL));
        hunter.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        var bag = hunter.getAvailableBackpackInv();
        bag.setStackInSlot(0, new ItemStack(Items.BOW));
        helper.assertTrue(!new GroupTeamRoles.Capability(hunter, null).canHunt(true),
                "An uncharged bow without arrows must not qualify as a hostile hunt loadout");
        bag.setStackInSlot(1, new ItemStack(Items.ARROW, 32));
        var skeleton = new Skeleton(EntityType.SKELETON, level) {
            @Override
            protected boolean shouldDespawnInPeaceful() {
                return false;
            }
        };
        cleanupOnFailure(helper, trial, skeleton::discard);
        skeleton.setNoAi(true);
        skeleton.setPos(origin.getX() + 4.5, origin.getY(), origin.getZ() - 2.5);
        skeleton.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        skeleton.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BONE));
        skeleton.setDropChance(EquipmentSlot.MAINHAND, 2.0f);
        skeleton.setHealth(1);
        var ledger = GroupTeamLedger.get(level.getServer());

        helper.startSequence().thenIdle(5).thenWaitUntil(trial::contactsReady).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    trial.delegate("【不限感知】minecraft:bone x1");
                    send(helper, trial, "职责 Bow Hunter 猎手", List.of());
                }).thenWaitUntil(() -> {
                    var order = ledger.order(trial.group);
                    helper.assertTrue(order.work.containsKey(hunter.getUUID()),
                            "The bow-and-arrows worker must receive a hostile hunting assignment without an axe");
                }).thenExecute(() -> helper.assertTrue(level.addFreshEntity(skeleton), "The real hunt target must spawn"))
                .thenWaitUntil(() -> helper.assertTrue(hunter.getTarget() == skeleton
                                && hunter.getTask() instanceof TaskBowAttack && hunter.getMainHandItem().is(Items.BOW),
                        "Native bow mode must use the leased target in Brain and equip from the backpack"))
                .thenWaitUntil(() -> {
                    var order = ledger.order(trial.group);
                    helper.assertTrue(skeleton.isDeadOrDying() && order.audit.stream().anyMatch(row ->
                                    hunter.getUUID().equals(row.maid()) && row.request().equals("hunt_pickup")
                                            && row.detail().contains(skeleton.getUUID().toString())),
                            "The native shot must kill the target and the actual bone pickup must be proven");
                    helper.assertTrue(hunter.getMainHandItem().is(Items.IRON_SHOVEL)
                                    && bag.getStackInSlot(0).is(Items.BOW)
                                    && bag.getStackInSlot(1).getCount() < 32
                                    && hunter.getTarget() == null,
                            "After native ammo use, restore the hand and release the exact target");
                }).thenExecute(() -> {
                    send(helper, trial, "【不限感知】取消", List.of());
                    skeleton.discard();
                    trial.cleanup();
                }).thenSucceed();
    }

    private static void send(GameTestHelper helper, GroupTeamTrial trial, String text, List<Mention> mentions) {
        var action = mentions.isEmpty() ? Action.SEND : Action.SEND_MENTIONS;
        var result = trial.ask(new Request(UUID.randomUUID(), action, trial.group, 0, text, List.of(),
                null, null, mentions));
        helper.assertTrue(result.status() == Status.OK, "The role command must be accepted by the group transport");
    }

    private static void cleanupOnFailure(GameTestHelper helper, GroupTeamTrial trial, Runnable discardTarget) {
        helper.testInfo.addListener(new GameTestListener() {
            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}

            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) {
                try {
                    if (trial.group != null) trial.ask(new Request(UUID.randomUUID(), Action.SEND, trial.group,
                            0, "【不限感知】取消", List.of()));
                } finally {
                    discardTarget.run();
                    trial.cleanup();
                }
            }
        });
    }
}
