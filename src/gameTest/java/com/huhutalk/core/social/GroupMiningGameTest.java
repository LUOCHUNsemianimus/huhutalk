package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.agent.AgentGroupMining;
import com.huhutalk.core.agent.ProbeOwner;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class GroupMiningGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 2400)
    public static void groupMiningWalksCollectsAndRestores(GameTestHelper helper) throws IOException {
        new Trial(helper).start();
    }

    private static final class Trial {
        private final BlockPos start = new BlockPos(827528, 230, 827528);
        private final List<BlockPos> ores = new ArrayList<>();
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final ServerPlayer owner;
        private final EntityMaid leader;
        private final EntityMaid follower;
        private final EntityMaid declined;
        private final SocialPolicyStore policy;
        private final SocialPolicyStore.WorldPolicy originalPolicy;
        private final GroupActivityService journal;
        private UUID group;
        private UUID id;
        private boolean walkedTogether;

        Trial(GameTestHelper helper) throws IOException {
            this.helper = helper;
            level = helper.getLevel();
            forceChunks(true);
            for (int x = -6; x <= 22; x++) for (int z = -6; z <= 6; z++) {
                level.setBlockAndUpdate(start.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(start.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            for (int x : new int[]{8, 11, 14, 17}) for (int z : new int[]{-3, 3}) {
                var ore = start.offset(x, 0, z);
                ores.add(ore);
                level.setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
            }
            owner = ProbeOwner.register(helper.makeMockServerPlayerInLevel());
            owner.setPos(start.getX() - 4, start.getY(), start.getZ());
            leader = spawn("Leader", start);
            follower = spawn("Follower", start.south(2));
            declined = spawn("Declined", start.south(4));
            policy = SpaceService.socialPolicy(level.getServer());
            originalPolicy = policy.world();
            policy.setWorld(originalPolicy.withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                    .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true)));
            for (EntityMaid maid : List.of(leader, follower, declined)) {
                var scope = scope(maid);
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                        .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true)));
            }
            journal = SpaceService.groupActivities(level.getServer());
        }

        void start() {
            group = request(new Request(UUID.randomUUID(), Action.CREATE, null, 0, "Mining",
                    List.of(actor(leader), actor(follower), actor(declined)))).groups().getFirst().id();
            helper.startSequence().thenIdle(5).thenExecute(this::invite).thenWaitUntil(this::returned)
                    .thenExecute(this::cleanup).thenSucceed();
        }

        private void invite() {
            send("/mining invite " + actor(leader).id());
            id = journal.latestMining(group).orElseThrow().plan().id();
            send("/mining accept " + actor(leader).id());
            send("/mining accept " + actor(follower).id());
            send("/mining decline " + actor(declined).id());
            helper.assertTrue(member(declined).consent() == GroupActivity.Consent.DECLINED,
                    "A declined maid must remain outside the expedition");
        }

        private void returned() {
            var activity = journal.find(id).orElseThrow();
            walkedTogether |= displacement(leader) >= 9 && displacement(follower) >= 9;
            helper.assertTrue(activity.phase() == GroupActivity.Phase.FINISHED
                    && activity.end() == GroupActivity.End.MINING_COMPLETE, "Expecting completed physical mining and return");
            helper.assertTrue(walkedTogether && ores.stream().filter(level::isEmptyBlock).count() >= 6,
                    "Both maids must walk out and real ore must disappear");
            for (var maid : List.of(leader, follower)) {
                helper.assertTrue(AgentGroupMining.rawIron(maid) == activity.mining().cap()
                        && activity.mining().rawIron().get(scope(maid).maidId()) == activity.mining().cap(),
                        "Raw iron must be recorded and retained in each miner's backpack");
                helper.assertTrue(member(maid).participation() == GroupActivity.Participation.RESTORED
                        && MaidPicnicMovement.pendingActivity(maid) == null && maid.getTask() == TaskManager.getIdleTask()
                        && displacement(maid) <= 2, "Each maid must walk to her own original place and restore her task");
            }
            helper.assertTrue(member(declined).original() == null && AgentGroupMining.rawIron(declined) == 0,
                    "The declined maid must not mine or receive iron");
            helper.assertTrue(activity.mining().used() == 0, "No model dispatch must consume zero calls");
        }

        private double displacement(EntityMaid maid) {
            var place = member(maid).original();
            if (place == null) return 0;
            var point = place.position().position();
            return maid.blockPosition().distSqr(new BlockPos(point.x(), point.y(), point.z()));
        }

        private EntityMaid spawn(String name, BlockPos feet) {
            var maid = new EntityMaid(level);
            maid.setCustomName(Component.literal(name));
            maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false);
            maid.setTask(TaskManager.getIdleTask());
            maid.setPersistenceRequired();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.IRON_PICKAXE), false);
            MaidStableIdHelper.getOrCreateStableId(maid);
            helper.assertTrue(level.addFreshEntity(maid), "Could not spawn " + name);
            return maid;
        }

        private void forceChunks(boolean force) {
            for (int x = (start.getX() >> 4) - 1; x <= (start.getX() >> 4) + 1; x++) {
                for (int z = (start.getZ() >> 4) - 1; z <= (start.getZ() >> 4) + 1; z++) {
                    level.setChunkForced(x, z, force);
                    if (force) level.getChunk(x, z);
                }
            }
        }

        private GroupActivity.Member member(EntityMaid maid) {
            return journal.find(id).orElseThrow().members().stream().filter(member -> member.scope().equals(scope(maid)))
                    .findFirst().orElseThrow();
        }

        private SocialPolicyStore.Scope scope(EntityMaid maid) {
            return new SocialPolicyStore.Scope(owner.getUUID(), actor(maid).id().toString());
        }

        private Actor actor(EntityMaid maid) {
            return Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
        }

        private void send(String text) { request(new Request(UUID.randomUUID(), Action.SEND, group, 0, text, List.of())); }

        private Response request(Request request) {
            try {
                var reply = GroupChatService.handleRequest(owner, request);
                helper.assertTrue(reply.status() == Status.OK, "Group request failed: " + request.action());
                return reply;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private void cleanup() {
            for (var maid : List.of(leader, follower, declined)) maid.discard();
            ProbeOwner.unregister(owner);
            owner.discard();
            forceChunks(false);
            try {
                policy.setWorld(originalPolicy);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
