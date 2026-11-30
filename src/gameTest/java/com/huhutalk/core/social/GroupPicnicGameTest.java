package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.social.GroupActivity.Consent;
import com.huhutalk.core.social.GroupActivity.Participation;
import com.huhutalk.core.social.GroupActivity.Phase;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class GroupPicnicGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 600)
    public static void groupChatPicnicWalksAndOnlyMovesConsentingMaids(GameTestHelper helper) throws IOException {
        new Trial(helper).start();
    }

    private static final class Trial {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final BlockPos origin = new BlockPos(827016, 230, 827016);
        private final BlockPos picnic = origin.east(12);
        private final ServerPlayer owner;
        private final EntityMaid host;
        private final EntityMaid guest;
        private final EntityMaid worker;
        private final SocialPolicyStore policy;
        private final SocialPolicyStore.WorldPolicy previousPolicy;
        private final GroupActivityService activities;
        private UUID group;
        private UUID id;
        private Request proposal;

        Trial(GameTestHelper helper) throws IOException {
            this.helper = helper;
            level = helper.getLevel();
            for (int x = (origin.getX() >> 4) - 1; x <= (origin.getX() >> 4) + 1; x++) {
                for (int z = (origin.getZ() >> 4) - 1; z <= (origin.getZ() >> 4) + 1; z++) {
                    level.setChunkForced(x, z, true);
                    level.getChunk(x, z);
                }
            }
            for (int x = -3; x <= 16; x++) {
                for (int z = -5; z <= 5; z++) {
                    level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                    for (int y = 0; y < 3; y++) {
                        level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
                    }
                }
            }
            owner = helper.makeMockServerPlayerInLevel();
            owner.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            host = spawn("Picnic Host", origin.north(2));
            guest = spawn("Picnic Guest", origin.south(2));
            worker = spawn("Picnic Farmer", origin.south(4));
            worker.setTask(TaskManager.findTask(ResourceLocation.parse("touhou_little_maid:farm")).orElseThrow());
            host.getSchedulePos().setIdlePos(picnic);
            host.getSchedulePos().setDimension(level.dimension().location());
            policy = SpaceService.socialPolicy(level.getServer());
            previousPolicy = policy.world();
            policy.setWorld(previousPolicy.withActivity(Activity.ACTIVE).withFreeWorld(true)
                    .withActivityPermissions(new ActivityPermissions(true, true)));
            for (EntityMaid maid : List.of(host, guest, worker)) {
                var scope = scope(maid);
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                        .withActivityPermissions(new ActivityPermissions(true, false)));
            }
            activities = SpaceService.groupActivities(level.getServer());
        }

        void start() {
            var create = new Request(UUID.randomUUID(), Action.CREATE, null, 0, "Picnic",
                    List.of(actor(host), actor(guest), actor(worker)));
            group = request(create).groups().getFirst().id();
            proposal = message("/picnic");
            helper.startSequence().thenIdle(3)
                    .thenExecute(this::propose)
                    .thenWaitUntil(this::departed)
                    .thenExecute(this::contactAndReplay)
                    .thenWaitUntil(this::arrived)
                    .thenExecute(this::recall)
                    .thenWaitUntil(this::returned)
                    .thenExecute(this::cleanup)
                    .thenSucceed();
        }

        void propose() {
            request(proposal);
            var activity = activities.inProgress().stream().filter(entry -> entry.plan().groupId().equals(group))
                    .findFirst().orElseThrow();
            id = activity.plan().id();
            helper.assertTrue(activity.phase() == Phase.PLANNED, "Proposal must precede departure");
            helper.assertTrue(member(host).consent() == Consent.ACCEPTED && member(guest).consent() == Consent.ACCEPTED,
                    "Both available maids should accept the picnic");
            helper.assertTrue(member(worker).consent() == Consent.DECLINED && member(worker).original() == null,
                    "The working maid must decline without taking a task snapshot");
            helper.assertTrue(hasMessage(host, "invite") && hasMessage(guest, "accept") && hasMessage(worker, "decline"),
                    "The proposal and decisions must appear in real group history");
        }

        void departed() {
            helper.assertTrue(activity().phase() == Phase.ACTIVE, "The activity should have started");
            helper.assertTrue(host.getTask() == MaidPicnicMovement.TASK && guest.getTask() == MaidPicnicMovement.TASK,
                    "Both consenting entities should enter the picnic task");
            helper.assertTrue(host.getNavigation().getPath() != null || guest.getNavigation().getPath() != null,
                    "At least one participating entity must have an actual navigation path");
            helper.assertTrue(displacement(host) >= 2 && displacement(guest) >= 2, "Both entities must physically depart");
            workerStillFarms();
        }

        void contactAndReplay() {
            int before = history().size();
            var original = member(host).original();
            request(proposal);
            helper.assertTrue(history().size() == before && original.equals(member(host).original())
                    && activities.inProgress().stream().filter(entry -> entry.plan().groupId().equals(group)).count() == 1,
                    "Replaying the same group proposal must preserve its messages, activity and original task snapshot");
            request(message("/picnic contact " + id));
            helper.assertTrue(hasMessage(host, "walking") || hasMessage(guest, "walking"),
                    "En-route contact should return an actual maid's position");
        }

        void arrived() {
            helper.assertTrue(MaidPicnicMovement.arrived(host, activity().plan().destination())
                    && MaidPicnicMovement.arrived(guest, activity().plan().destination()),
                    "Both accepting maids must reach the selected place");
            workerStillFarms();
        }

        void recall() {
            request(message("/picnic status " + id));
            helper.assertTrue(hasMessage(host, "arrived") && hasMessage(guest, "arrived"),
                    "Querying after arrival must report the live arrival");
            request(message("/picnic recall " + id));
            helper.assertTrue(activity().phase() == Phase.RETURNING, "Recall must end outbound participation");
        }

        void returned() {
            helper.assertTrue(activity().phase() == Phase.CANCELLED, "The recalled outing must release its members");
            for (EntityMaid maid : List.of(host, guest)) {
                helper.assertTrue(maid.getTask() == TaskManager.getIdleTask()
                        && member(maid).participation() == Participation.RESTORED && displacement(maid) <= 2,
                        "The recalled maid must walk back and yield to her earlier task");
            }
            workerStillFarms();
        }

        void workerStillFarms() {
            helper.assertTrue(worker.getTask().getUid().getPath().equals("farm"), "The declined maid must keep farming");
        }

        EntityMaid spawn(String name, BlockPos feet) {
            var maid = new EntityMaid(level);
            maid.setCustomName(net.minecraft.network.chat.Component.literal(name));
            maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false);
            maid.setPersistenceRequired();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            MaidStableIdHelper.getOrCreateStableId(maid);
            helper.assertTrue(level.addFreshEntity(maid), "Could not spawn " + name);
            return maid;
        }

        double displacement(EntityMaid maid) {
            var original = member(maid).original().position().position();
            return maid.blockPosition().distSqr(new BlockPos(original.x(), original.y(), original.z()));
        }

        GroupActivity activity() { return activities.find(id).orElseThrow(); }
        GroupActivity.Member member(EntityMaid maid) {
            return activity().members().stream().filter(member -> member.scope().equals(scope(maid))).findFirst().orElseThrow();
        }
        Scope scope(EntityMaid maid) { return new Scope(owner.getUUID(), actor(maid).id().toString()); }
        Actor actor(EntityMaid maid) { return Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid))); }
        Request message(String text) { return new Request(UUID.randomUUID(), Action.SEND, group, 0, text, List.of()); }
        List<com.huhutalk.common.chat.GroupChat.Message> history() {
            return request(new Request(UUID.randomUUID(), Action.HISTORY, group, 0, "", List.of())).messages();
        }
        boolean hasMessage(EntityMaid maid, String key) {
            return history().stream().anyMatch(message -> message.sender().equals(actor(maid))
                    && message.text().contains("\"gui.huhutalk.group_chat.picnic." + key + "\""));
        }

        Response request(Request request) {
            try {
                Response response = GroupChatService.handleRequest(owner, request);
                helper.assertTrue(response.status() == Status.OK, "Group request failed: " + request.action());
                return response;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        void cleanup() {
            for (EntityMaid maid : List.of(host, guest, worker)) maid.discard();
            owner.discard();
            for (int x = (origin.getX() >> 4) - 1; x <= (origin.getX() >> 4) + 1; x++) {
                for (int z = (origin.getZ() >> 4) - 1; z <= (origin.getZ() >> 4) + 1; z++) {
                    level.setChunkForced(x, z, false);
                }
            }
            try {
                policy.setWorld(previousPolicy);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
