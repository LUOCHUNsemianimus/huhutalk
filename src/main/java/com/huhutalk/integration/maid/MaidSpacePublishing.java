package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.DefaultLLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.Gson;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.space.SpaceStore.MaidReplyTarget;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.chat.CommentMaidSpaceTool;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.social.MaidLifeFacts.Inventory;
import com.huhutalk.core.social.MaidLifeFacts.ItemCount;
import com.huhutalk.core.social.MaidLifeProfile.Sample;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidStorageTasks.Target;
import com.huhutalk.core.social.MaidStorageTasks.Transfer;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.network.S2CMaidFramedSelfiePacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Keep optional maid types outside of the common space service. */
public final class MaidSpacePublishing {
    private static final Gson GSON = new Gson();
    private static final int HOME_RADIUS = 32;

    private MaidSpacePublishing() {}

    public static boolean isEligible(Entity entity) {
        return entity instanceof EntityMaid maid && maid.isAlive() && !maid.isRemoved()
                && maid.getOwnerUUID() != null && maid.level() instanceof ServerLevel level
                && level.getEntity(maid.getUUID()) == maid;
    }

    /** The current TLM home and HuhuTalk move state establish a sampled stay near home. */
    public static String observedHome(Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !maid.isHomeModeEnable() || !maid.hasRestriction()
                || MaidMoveData.hasTarget(maid) || maid.isPassenger() || !maid.isWithinRestriction()
                || maid.getRestrictCenter().distSqr(maid.blockPosition()) > HOME_RADIUS * HOME_RADIUS) return null;
        return maid.level().dimension().location() + "/" + maid.getRestrictCenter().asLong();
    }

    public static boolean isOutsideObservedHome(Entity maid, String homeKey) {
        int separator = homeKey.lastIndexOf('/');
        if (separator < 0) return false;
        if (!maid.level().dimension().location().toString().equals(homeKey.substring(0, separator))) return true;
        BlockPos center = BlockPos.of(Long.parseLong(homeKey.substring(separator + 1)));
        return center.distSqr(maid.blockPosition()) > HOME_RADIUS * HOME_RADIUS;
    }

    public static Sample observeLife(Entity entity, ServerPlayer owner) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var task = maid.getTask();
        boolean nearby = owner != null && owner.isAlive() && owner.level() == maid.level()
                && owner.distanceToSqr(maid) <= HOME_RADIUS * HOME_RADIUS;
        return new Sample(maid.isHomeModeEnable(), observedHome(maid), AgentGoalService.isFollowingOwner(maid),
                task == null ? null : task.getUid().toString(), maid.getScheduleDetail() == Activity.WORK,
                AgentGoalService.hasActiveGoal(maid), nearby);
    }

    public static boolean hasWorkTask(Sample sample) {
        return sample.taskId() != null && !TaskManager.getIdleTask().getUid().toString().equals(sample.taskId());
    }

    public static GroupActivity.Original observeGroupActivity(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var sample = observeLife(maid, null);
        var priority = GroupActivity.Priority.FREE;
        if (sample.agentActive() || sample.followingOwner() || MaidMoveData.hasTarget(maid)
                || !maid.canBrainMoving() || maid.isVehicle() || maid.getTarget() != null
                || MaidPicnicMovement.interrupted(maid)) {
            priority = GroupActivity.Priority.PLAYER;
        } else if (maid.getTask() != MaidPicnicMovement.TASK && hasWorkTask(sample)) {
            priority = GroupActivity.Priority.WORK;
        }
        var schedule = maid.getSchedulePos();
        var position = new GroupActivity.Place(maid.level().dimension().location().toString(), activityBlock(maid.blockPosition()));
        return new GroupActivity.Original(maid.getUUID(), position, sample.taskId() == null ? "" : sample.taskId(),
                maid.getScheduleDetail().toString(), sample.homeMode(), maid.isOrderedToSit(), sample.followingOwner(),
                maid.hasRestriction() ? activityBlock(maid.getRestrictCenter()) : null, maid.getRestrictRadius(),
                activityBlock(schedule.getWorkPos()), activityBlock(schedule.getIdlePos()), activityBlock(schedule.getSleepPos()),
                priority, maid.getSchedule().name());
    }

    private static GroupActivity.Block activityBlock(BlockPos position) {
        return position == null ? null : new GroupActivity.Block(position.getX(), position.getY(), position.getZ());
    }

    public static Inventory observeInventory(Entity entity, long now) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var inventory = maid.getAvailableInv(false);
        var counts = new TreeMap<String, Long>();
        int occupied = 0;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            var stack = inventory.getStackInSlot(slot);
            if (stack.isEmpty()) continue;
            occupied++;
            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            counts.merge(itemId, (long) stack.getCount(), Long::sum);
        }
        return new Inventory(now, occupied, inventory.getSlots(),
                counts.entrySet().stream().map(entry -> new ItemCount(entry.getKey(), entry.getValue())).toList());
    }

    public static void recordHarvest(EntityMaid maid, ServerLevel level, Inventory before) {
        if (!(maid instanceof StableIdProvider identity)) return;
        var previous = new TreeMap<String, Long>();
        before.items().forEach(item -> previous.put(item.itemId(), item.count()));
        var outputs = observeInventory(maid, level.getGameTime()).items().stream()
                .filter(item -> item.count() > previous.getOrDefault(item.itemId(), 0L))
                .map(item -> new ItemCount(item.itemId(), item.count() - previous.getOrDefault(item.itemId(), 0L)))
                .toList();
        if (!outputs.isEmpty()) {
            SpaceService.recordMaidWorkOutput(level, maid.getUUID(), maid.getOwnerUUID(), identity.getStableId(),
                    Kind.HARVEST_OUTPUT, UUID.randomUUID().toString(), outputs);
        }
    }

    public static void recordStorageTransfer(EntityMaid maid, ServerLevel level, BlockPos pos,
                                             Map<String, Transfer> transfers) {
        if (!(maid instanceof StableIdProvider identity)) return;
        var target = new Target(level.dimension().location().toString(), pos.getX(), pos.getY(), pos.getZ());
        SpaceService.recordStorageTransfer(level.getServer(), maid, maid.getOwnerUUID(),
                identity.getStableId(), target, transfers);
    }

    public static boolean supportsGroupCapture(ServerPlayer owner) {
        return NetworkRegistry.hasChannel(owner.connection, S2CMaidFramedSelfiePacket.TYPE.id());
    }

    public static boolean hasPhone(Entity entity) {
        return entity instanceof EntityMaid maid && PhoneHelper.hasPhone(maid);
    }

    /** Existing real client camera. A group capture is delivered only inside the owner's chat. */
    public static boolean requestFarmGroupCapture(ServerPlayer owner, Entity entity, String maidId) {
        if (!(entity instanceof EntityMaid maid) || !maid.isOwnedBy(owner) || maid.level() != owner.level()
                || maid.distanceToSqr(owner) > MaidSelfieFraming.GROUP_MAX_DISTANCE * MaidSelfieFraming.GROUP_MAX_DISTANCE
                || !supportsGroupCapture(owner)) return false;
        BlockPos center = maid.blockPosition();
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-3, -2, -3), center.offset(3, 0, 3))) {
            if (maid.level().getBlockState(pos).is(Blocks.FARMLAND)) {
                PacketDistributor.sendToPlayer(owner, new S2CMaidFramedSelfiePacket(
                        maidId, maid.getId(), maid.getUUID(), MaidSelfieFraming.GROUP.id(), 0));
                return true;
            }
        }
        return false;
    }

    public static Optional<AutomaticCommentModel> automaticCommentModel(ServerPlayer owner, Entity entity) {
        return automaticCommentModel(owner.getServer(), owner.getUUID(), entity);
    }

    public static Optional<AutomaticCommentModel> automaticCommentModel(MinecraftServer server, UUID ownerId,
                                                                            Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !isEligible(maid) || !maid.isTame()
                || maid.getServer() != server || !ownerId.equals(maid.getOwnerUUID())
                || !PhoneHelper.hasPhone(maid)) return Optional.empty();
        return spaceModel(maid);
    }

    private static Optional<AutomaticCommentModel> spaceModel(EntityMaid maid) {
        if (!AIConfig.LLM_ENABLED.get()) return Optional.empty();
        var manager = maid.getAiChatManager();
        var site = manager.getLLMSite();
        if (site == null || !site.enabled()) return Optional.empty();
        if (site instanceof LLMOpenAISite openAI && (manager.getLLMModel().isBlank()
                || (DefaultLLMSite.DEEPSEEK.id().equals(site.id()) && openAI.secretKey().isBlank()))) {
            return Optional.empty();
        }
        return Optional.of((text, replying) -> CommentMaidSpaceTool.requestAutomaticComment(manager, site, text, replying));
    }

    public static boolean spaceReplyBusy(MinecraftServer server, UUID ownerId, Entity entity, String maidId) {
        return entity instanceof EntityMaid maid && (MaidSocialModel.isOccupied(server, ownerId, maid, maidId)
                || AgentGoalService.hasActiveGoal(maid));
    }

    public static Optional<RequestedReplyModel> requestedReplyModel(EntityMaid maid) {
        if (!isEligible(maid) || !AIConfig.LLM_ENABLED.get()) return Optional.empty();
        var manager = maid.getAiChatManager();
        var site = manager.getLLMSite();
        if (site == null || !site.enabled() || manager.getLLMModel().isBlank()
                || (site instanceof LLMOpenAISite openAI && DefaultLLMSite.DEEPSEEK.id().equals(site.id())
                && openAI.secretKey().isBlank())) return Optional.empty();
        return Optional.of(target -> CommentMaidSpaceTool.requestOwnerReply(manager, site, replyContext(maid, target)));
    }

    public static String replyContext(Entity maid, MaidReplyTarget target) {
        var post = target.post();
        String role = MaidSocialModel.roleTemplate(maid).orElse("");
        if (role.length() > 2048) role = role.substring(0, 2048);
        String replyingMaid = maid instanceof StableIdProvider identity ? identity.getStableId() : "";
        return GSON.toJson(new ReplyContext(replyingMaid, role, post.author(), post.text(), target.parent(),
                target.incoming()));
    }

    private record ReplyContext(String replyingMaidId, String characterSetting, SpaceSubject postAuthor,
                                String postText, Comment parentComment, Comment commentToAnswer) {}

    @FunctionalInterface
    public interface RequestedReplyModel {
        CompletableFuture<Reply> request(MaidReplyTarget target);
    }

    @FunctionalInterface
    public interface AutomaticCommentModel {
        CompletableFuture<Reply> request(String text, boolean replying);
    }
}
