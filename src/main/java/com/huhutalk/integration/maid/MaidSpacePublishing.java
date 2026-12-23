package com.huhutalk.integration.maid;

import com.huhutalk.core.space.SpaceService.AutomaticSource;
import com.huhutalk.core.space.SpaceService.SourceStatus;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.SupportModelSelect;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.DefaultLLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.Gson;
import com.huhutalk.common.MaidStableIdHelper;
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
import com.huhutalk.core.social.MaidLifeProfile.Company;
import com.huhutalk.core.social.MaidLifeProfile.Situation;
import com.huhutalk.core.social.MaidLifeProfile.Terrain;
import com.huhutalk.core.social.MaidStorageTasks.Target;
import com.huhutalk.core.social.MaidStorageTasks.Transfer;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.core.social.SocialModel.DispatchObserver;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.network.S2CMaidFramedSelfiePacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Keep optional maid types outside of the common space service. */
public final class MaidSpacePublishing {
    private static final Gson GSON = new Gson();
    private static final int HOME_RADIUS = 32;
    private static final int COMPANY_RADIUS = 8;

    private MaidSpacePublishing() {}

    public static TamableAnimal findMaid(MinecraftServer server, String stableId) {
        return MaidStableIdHelper.findMaid(server, stableId);
    }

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
        return observeLife(entity, owner, null);
    }

    public static Sample observeLife(Entity entity, ServerPlayer owner, Situation environment) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var task = maid.getTask();
        boolean availableOwner = owner != null && owner.isAlive() && !owner.isSpectator() && maid.isOwnedBy(owner);
        boolean nearby = availableOwner && owner.level() == maid.level()
                && owner.distanceToSqr(maid) <= HOME_RADIUS * HOME_RADIUS;
        boolean agentActive = AgentGoalService.hasActiveGoal(maid);
        boolean followingPath = AgentGoalService.isFollowingOwner(maid);
        // TLM clears its owner walk target within follow range. Non-home movable maids still intend to follow.
        boolean following = nearby && !maid.isHomeModeEnable() && maid.canBrainMoving()
                && !MaidMoveData.hasTarget(maid) && (followingPath || (!agentActive && maid.getTarget() == null
                        && task != MaidPicnicMovement.TASK));
        var company = following ? Company.FOLLOWING_OWNER : nearby ? Company.OWNER_NEARBY : localCompany(maid);
        if (environment == null) environment = observeEnvironment(entity);
        return new Sample(maid.isHomeModeEnable(), observedHome(maid), following,
                task == null ? null : task.getUid().toString(), maid.getScheduleDetail() == Activity.WORK,
                agentActive, nearby, new Situation(company, environment.terrain(), environment.biome()));
    }

    public static Situation observeEnvironment(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var biome = maid.level().getBiome(maid.blockPosition()).unwrapKey()
                .map(key -> key.location().toString()).orElse(null);
        return new Situation(Company.UNKNOWN, nearbyTerrain(maid), biome);
    }

    private static Company localCompany(EntityMaid maid) {
        var level = maid.level();
        double radiusSquared = COMPANY_RADIUS * COMPANY_RADIUS;
        boolean otherPlayer = level.players().stream().anyMatch(player -> player.isAlive() && !player.isSpectator()
                && player.distanceToSqr(maid) <= radiusSquared);
        if (otherPlayer || !level.getEntitiesOfClass(EntityMaid.class, maid.getBoundingBox().inflate(COMPANY_RADIUS),
                other -> other != maid && other.isAlive() && other.distanceToSqr(maid) <= radiusSquared).isEmpty()) {
            return Company.OTHER_COMPANY;
        }
        BlockPos center = maid.blockPosition();
        return level.hasChunksAt(center.offset(-COMPANY_RADIUS, 0, -COMPANY_RADIUS),
                center.offset(COMPANY_RADIUS, 0, COMPANY_RADIUS)) ? Company.ALONE_LOCALLY : Company.UNKNOWN;
    }

    private static Terrain nearbyTerrain(EntityMaid maid) {
        BlockPos center = maid.blockPosition();
        var min = center.offset(-3, -2, -3);
        var max = center.offset(3, 0, 3);
        if (!maid.level().hasChunksAt(min, max)) return Terrain.UNKNOWN;
        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            if (maid.level().getBlockState(pos).is(Blocks.FARMLAND)) return Terrain.FARMLAND_NEARBY;
        }
        return Terrain.NO_FARMLAND_OBSERVED;
    }

    public static boolean hasWorkTask(Sample sample) {
        return sample.taskId() != null && !TaskManager.getIdleTask().getUid().toString().equals(sample.taskId());
    }

    public static GroupActivity.Original observeGroupActivity(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var task = maid.getTask();
        boolean following = AgentGoalService.isFollowingOwner(maid);
        var priority = GroupActivity.Priority.FREE;
        if (MaidPicnicMovement.playerMovement(maid)) {
            priority = GroupActivity.Priority.PLAYER;
        } else if (task != null && task != MaidPicnicMovement.TASK && !task.getUid().equals(TaskManager.getIdleTask().getUid())) {
            priority = GroupActivity.Priority.WORK;
        }
        var schedule = maid.getSchedulePos();
        var position = new GroupActivity.Place(maid.level().dimension().location().toString(), activityBlock(maid.blockPosition()));
        return new GroupActivity.Original(maid.getUUID(), position, task == null ? "" : task.getUid().toString(),
                maid.getScheduleDetail().toString(), maid.isHomeModeEnable(), maid.isOrderedToSit(), following,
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
        if (nearbyTerrain(maid) != Terrain.FARMLAND_NEARBY) return false;
        PacketDistributor.sendToPlayer(owner, new S2CMaidFramedSelfiePacket(
                maidId, maid.getId(), maid.getUUID(), MaidSelfieFraming.GROUP.id(), 0));
        return true;
    }

    public static Optional<AutomaticCommentModel> automaticCommentModel(ServerPlayer owner, Entity entity) {
        return automaticCommentModel(owner.getServer(), owner.getUUID(), entity);
    }

    public static Optional<AutomaticCommentModel> automaticCommentModel(MinecraftServer server, UUID ownerId,
                                                                            Entity entity) {
        return resolveAutomaticSource(server, ownerId, entity).invocation();
    }

    public static AutomaticSource automaticSource(MinecraftServer server, UUID ownerId, Entity entity) {
        return resolveAutomaticSource(server, ownerId, entity).source();
    }

    private record AutomaticResolution(AutomaticSource source, Optional<AutomaticCommentModel> invocation) {
        private static AutomaticResolution unavailable(SourceStatus status) {
            return new AutomaticResolution(AutomaticSource.unavailable(status), Optional.empty());
        }
    }

    private static AutomaticResolution resolveAutomaticSource(MinecraftServer server, UUID ownerId, Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !isEligible(maid) || !maid.isTame()
                || maid.getServer() != server || !ownerId.equals(maid.getOwnerUUID())
                || !PhoneHelper.hasPhone(maid)) return AutomaticResolution.unavailable(SourceStatus.MAID_UNAVAILABLE);
        return spaceModel(maid);
    }

    private static AutomaticResolution spaceModel(EntityMaid maid) {
        var resolution = resolveSpaceModel(maid.getAiChatManager());
        if (resolution.selection() == null) return AutomaticResolution.unavailable(resolution.status());

        var selection = resolution.selection();
        var source = new AutomaticSource(SourceStatus.AVAILABLE,
                publicLabel(selection.site().id()), publicLabel(selection.model()));
        return new AutomaticResolution(source, Optional.of(new SelectedAutomaticModel(selection)));
    }

    private record SpaceModelResolution(SourceStatus status, SpaceModelSelection selection) {}

    private record SpaceModelSelection(MaidAIChatManager manager, String configuredSite, String configuredModel,
                                       LLMSite site, String model) {
        boolean isCurrent() {
            var server = manager.getMaid().getServer();
            if (server == null || !server.isSameThread()
                    || !Objects.equals(configuredSite, manager.llmSite)
                    || !Objects.equals(configuredModel, manager.llmModel)) {
                return false;
            }
            var current = resolveSpaceModel(manager).selection();
            return current != null && current.site() == site && model.equals(current.model())
                    && manager.getLLMSite() == site
                    && (!(site instanceof SupportModelSelect) || model.equals(manager.getLLMModel()));
        }
    }

    private static SpaceModelResolution resolveSpaceModel(MaidAIChatManager manager) {
        if (!AIConfig.LLM_ENABLED.get()) return new SpaceModelResolution(SourceStatus.LLM_DISABLED, null);
        String siteId = manager.llmSite;
        String configuredModel = manager.llmModel;
        // Unconfigured maids use the same default site (and its existing credentials) as private chat.
        // An explicit invalid or disabled override still stops before dispatch.
        boolean inheritsSite = siteId == null || siteId.isBlank();
        var site = inheritsSite ? manager.getLLMSite() : AvailableSites.getLLMSite(siteId);
        if (site == null) return new SpaceModelResolution(SourceStatus.SITE_MISSING, null);
        if (!site.enabled()) return new SpaceModelResolution(SourceStatus.SITE_DISABLED, null);

        String model = "";
        if (site instanceof SupportModelSelect select) {
            if (select.models().isEmpty()) return new SpaceModelResolution(SourceStatus.MODEL_MISSING, null);
            if (inheritsSite) {
                model = manager.getLLMModel();
            } else if (configuredModel == null || configuredModel.isBlank()) {
                model = select.getDefaultModel();
            } else {
                model = configuredModel;
            }
            if (model == null || model.isBlank() || !select.models().containsKey(model)) {
                return new SpaceModelResolution(SourceStatus.MODEL_MISSING, null);
            }
        }
        if (site instanceof LLMOpenAISite openAI && DefaultLLMSite.DEEPSEEK.id().equals(site.id())
                && openAI.secretKey().isBlank()) {
            return new SpaceModelResolution(SourceStatus.CREDENTIAL_MISSING, null);
        }
        return new SpaceModelResolution(SourceStatus.AVAILABLE,
                new SpaceModelSelection(manager, siteId, configuredModel, site, model));
    }

    private static CompletableFuture<Reply> changedModel() {
        return CompletableFuture.completedFuture(new Reply(
                Status.FAILED, null, "model_source_changed", null));
    }

    private static String publicLabel(String value) {
        return value.length() <= AutomaticSource.MAX_LABEL && value.matches("[A-Za-z0-9_.:/@-]+")
                && !value.contains("://") && !value.startsWith("/") ? value : "";
    }

    public static boolean spaceReplyBusy(MinecraftServer server, UUID ownerId, Entity entity, String maidId) {
        return entity instanceof EntityMaid maid && (MaidSocialModel.isOccupied(server, ownerId, maid, maidId)
                || AgentGoalService.hasActiveGoal(maid));
    }

    public static Optional<RequestedReplyModel> requestedReplyModel(EntityMaid maid) {
        if (!isEligible(maid)) return Optional.empty();
        var selection = resolveSpaceModel(maid.getAiChatManager()).selection();
        if (selection == null || selection.model().isBlank()) return Optional.empty();
        return Optional.of(target -> {
            String context = replyContext(maid, target);
            return selection.isCurrent()
                    ? CommentMaidSpaceTool.requestOwnerReply(selection.manager(), selection.site(), context)
                    : changedModel();
        });
    }

    public record RequestedCommentModel(SourceStatus status,
                                        Optional<Supplier<CompletableFuture<Optional<String>>>> invocation) {}

    public static RequestedCommentModel requestedCommentModel(EntityMaid maid, UUID postId, String postText) {
        if (!isEligible(maid)) {
            return new RequestedCommentModel(SourceStatus.MAID_UNAVAILABLE, Optional.empty());
        }
        var resolution = resolveSpaceModel(maid.getAiChatManager());
        var selection = resolution.selection();
        if (selection == null) return new RequestedCommentModel(resolution.status(), Optional.empty());
        return new RequestedCommentModel(resolution.status(), Optional.of(() -> selection.isCurrent()
                ? CommentMaidSpaceTool.requestComment(selection.manager(), selection.site(), postId, postText, true)
                : CompletableFuture.failedFuture(new IllegalStateException("Space model source changed"))));
    }

    public static String replyContext(Entity maid, MaidReplyTarget target) {
        var post = target.post();
        String replyingMaid = maid instanceof StableIdProvider identity ? identity.getStableId() : "";
        return GSON.toJson(new ReplyContext(replyingMaid, characterSetting(maid), post.author(), post.text(), target.parent(),
                target.incoming()));
    }

    private static String characterSetting(Entity maid) {
        String role = MaidSocialModel.roleTemplate(maid).orElse("");
        return role.length() > 2048 ? role.substring(0, 2048) : role;
    }

    private record CommentContext(String characterSetting, String postText) {}

    private record ReplyContext(String replyingMaidId, String characterSetting, SpaceSubject postAuthor,
                                String postText, Comment parentComment, Comment commentToAnswer) {}

    @FunctionalInterface
    public interface RequestedReplyModel {
        CompletableFuture<Reply> request(MaidReplyTarget target);
    }

    @FunctionalInterface
    public interface AutomaticCommentModel {
        CompletableFuture<Reply> request(String text, boolean replying);

        default CompletableFuture<Reply> smartRequest(String context, DispatchObserver observer) {
            return request(context, true, observer);
        }

        default boolean tracksDispatch() {
            return false;
        }

        default boolean matchesDispatch(String provider, String model) {
            return false;
        }

        default CompletableFuture<Reply> request(String text, boolean replying, DispatchObserver observer) {
            return request(text, replying);
        }
    }

    private record SelectedAutomaticModel(SpaceModelSelection selection)
            implements AutomaticCommentModel {
        @Override
        public CompletableFuture<Reply> smartRequest(String context, DispatchObserver observer) {
            return selection.isCurrent()
                    ? CommentMaidSpaceTool.requestSmartInteraction(selection.manager(), selection.site(), context, observer)
                    : changedModel();
        }

        @Override
        public boolean tracksDispatch() {
            // The fixed TLM site constructs the exact client intercepted by the mixin.
            return selection.site().getClass() == LLMOpenAISite.class;
        }

        @Override
        public boolean matchesDispatch(String provider, String model) {
            return selection.site().id().equals(provider) && selection.model().equals(model)
                    && selection.isCurrent();
        }

        @Override
        public CompletableFuture<Reply> request(String text, boolean replying) {
            return request(text, replying, null);
        }

        @Override
        public CompletableFuture<Reply> request(String text, boolean replying, DispatchObserver observer) {
            String context = replying ? text
                    : GSON.toJson(new CommentContext(characterSetting(selection.manager().getMaid()), text));
            return selection.isCurrent()
                    ? CommentMaidSpaceTool.requestAutomaticComment(selection.manager(), selection.site(), context, replying, observer)
                    : changedModel();
        }
    }
}
