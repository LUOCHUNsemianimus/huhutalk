package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.MaidSchedule;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.item.EntityChair;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskFishing;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.SystemText;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.agent.AgentBookOrder;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.agent.ProbeOwner;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupVideoPayloads;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.animal.Wolf;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityMountEvent;

public final class GroupChatGameTestAccess {
    public static void setTeamDeadline(ServerPlayer owner, UUID group, long deadline) {
        var ledger = GroupTeamLedger.get(owner.getServer());
        var order = ledger.order(group);
        order.duration = deadline - order.started;
        ledger.put(order);
    }

    private GroupChatGameTestAccess() {}

    public static Response handleRequest(ServerPlayer owner, Request request) throws IOException {
        return GroupChatService.handleRequest(owner, request);
    }

    public static void requireCommissionContacts(GameTestHelper helper, ServerPlayer owner, List<Actor> members) {
        try {
            var contacts = handleRequest(owner, new Request(UUID.randomUUID(), Action.CONTACTS, null, 0, "", List.of()));
            var resolved = contacts.candidates().stream().filter(member -> owner.getUUID().equals(member.owner()))
                    .map(Member::actor).toList();
            helper.assertTrue(contacts.status() == Status.OK && resolved.containsAll(members),
                    "Waiting for authenticated commission contacts. Resolved " + resolved.size());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}

/** Shared fixture for the team delegation and isolated fishing GameTests. */
final class GroupTeamTrial {
    private final GameTestHelper helper;
    private final ServerLevel level;
    final ProbeOwner.Connected connection;
    final ServerPlayer owner;
    final SocialPolicyStore policy;
    private final SocialPolicyStore.WorldPolicy priorPolicy;
    private final BlockPos origin;
    final List<EntityMaid> maids = new ArrayList<>();
    final List<BlockPos> targets;
    private final Map<net.minecraft.world.item.Item, Integer> logBaseline;
    UUID group;
    private boolean concurrent;
    private EntityMaid carrier;
    private String originalGoal;
    private boolean fixtureDismount;
    private final LinkedHashSet<GroupTeamDelegation.Audit> fishingProof = new LinkedHashSet<>();

    private void captureFishingProof() {
        if (group != null) {
            var order = GroupTeamLedger.get(level.getServer()).order(group);
            if (order != null) for (var entry : order.audit) {
                if (entry.request().startsWith("fishing_") || entry.request().equals("delivery")) fishingProof.add(entry);
            }
        }
        helper.runAfterDelay(10, this::captureFishingProof);
    }

    GroupTeamTrial(GameTestHelper helper, boolean cargo) throws IOException {
        this(helper, cargo, new BlockPos(cargo ? 832088 : 832024, 234, 832024));
    }

    GroupTeamTrial(GameTestHelper helper, boolean cargo, BlockPos origin) throws IOException {
        this.helper = helper;
        level = helper.getLevel();
        this.origin = origin;
        targets = List.of(origin.offset(5, 0, -3), origin.offset(6, 0, 0), origin.offset(5, 0, 3));
        level.setChunkForced(origin.getX() >> 4, origin.getZ() >> 4, true);
        for (int x = -5; x <= 7; x++) for (int z = -5; z <= 5; z++) {
            level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            for (int y = 0; y < 3; y++) {
                level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
        }
        if (!cargo) {
            level.setBlockAndUpdate(targets.get(0), Blocks.OAK_LOG.defaultBlockState());
            level.setBlockAndUpdate(targets.get(1), Blocks.SPRUCE_LOG.defaultBlockState());
            level.setBlockAndUpdate(targets.get(2), Blocks.BIRCH_LOG.defaultBlockState());
        }
        connection = ProbeOwner.connect(level, origin);
        owner = connection.player();
        logBaseline = Map.of(Items.OAK_LOG, owner.getInventory().countItem(Items.OAK_LOG),
                Items.SPRUCE_LOG, owner.getInventory().countItem(Items.SPRUCE_LOG),
                Items.BIRCH_LOG, owner.getInventory().countItem(Items.BIRCH_LOG));
        policy = SpaceService.socialPolicy(level.getServer());
        priorPolicy = policy.world();
        var activity = new SocialPolicyStore.ActivityPermissions(true, true);
        policy.setWorld(priorPolicy.withActivity(SocialPolicyStore.Activity.ACTIVE)
                .withFreeWorld(true).withActivityPermissions(activity));
        for (int z : new int[]{-3, 0, 3}) {
            var maid = new EntityMaid(level);
            maid.setPos(origin.getX() - 1.5, origin.getY(), origin.getZ() + z + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false);
            maid.setTask(TaskManager.getIdleTask());
            maid.setPersistenceRequired();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.WOODEN_AXE), false);
            if (cargo) maid.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.WHEAT, 7));
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(maid));
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(activity));
            helper.assertTrue(level.addFreshEntity(maid), "Eligible phone-equipped maid must spawn");
            maids.add(maid);
        }
    }

    void startWorkingConversation() throws IOException {
        var server = level.getServer();
        var model = new GroupConversationModelFixture();
        var peer = ProbeOwner.connectWithoutWorldJoin(level, origin);
        conversationCleanup(model, peer);
        for (int i = 0; i < maids.size(); i++) {
            maids.get(i).setCustomName(Component.literal("Worker" + (i + 1)));
        }
        var orderId = new UUID[1];
        var callId = new UUID[1];
        var questionId = UUID.randomUUID();
        String question = "Everyone, what are you working on?";
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup).thenExecute(() -> invite(peer.player())).thenExecute(this::delegate)
                .thenWaitUntil(() -> helper.assertTrue(GroupTeamLedger.get(server).order(group).work.size() == 3,
                        "Waiting for three active work leases"))
                .thenExecute(() -> {
                    var order = GroupTeamLedger.get(server).order(group);
                    orderId[0] = order.id;
                    concurrent = true;
                    for (var maid : maids) {
                        var assignment = order.work.get(maid.getUUID());
                        var current = currentGroup();
                        var member = current.member(Actor.maid(assignment.worker().stableId()));
                        var snapshot = checked(() -> GroupTaskSnapshot.read(server, current, member, maid, current.members()));
                        var stableId = assignment.worker().stableId().toString();
                        var privateFacts = AgentGoalService.ownerTaskFacts(owner, maid, stableId);
                        var progress = AgentGoalService.teamWorkerProgress(server, maid.getUUID(), assignment.goal());
                        com.huhutalk.HuhuTalk.LOGGER.info("working-group-lease worker={} goal={} onlineOwner={} mayReport={} progress={} facts={}",
                                member.name(), assignment.goal(), server.getPlayerList().getPlayer(owner.getUUID()) == owner,
                                checked(() -> GroupTeamDelegation.mayReport(server, current, order, assignment.worker())),
                                progress, snapshot);
                        helper.assertTrue(snapshot != null && snapshot.memberFacts() != null
                                        && assignment.item().equals(snapshot.memberTask())
                                        && snapshot.memberFacts().get("counts_verified").getAsBoolean()
                                        && assignment.item().equals(snapshot.memberFacts().getAsJsonArray("requirements")
                                                .get(0).getAsJsonObject().get("item").getAsString())
                                        && !snapshot.memberFacts().has("scope") && !snapshot.memberFacts().has("request")
                                        && !progress.terminal() && privateFacts.isEmpty()
                                        && (snapshot.milestone() != null) == assignment.worker().equals(order.roster.getFirst()),
                                "Each member needs its own verified work, fenced off from private chat");
                        helper.assertTrue(AgentGoalService.teamTaskFacts(owner, maid, stableId, UUID.randomUUID(),
                                        assignment.goal()).isEmpty(), "A lease must not be readable from another group");
                        model.configure(maid);
                    }
                    GroupVideoService.handle(owner, new GroupVideoPayloads.Request(GroupVideoPayloads.Action.OPEN,
                            group, null, 0));
                    var invitation = videoSnapshot(peer, GroupVideoPayloads.Status.INVITED);
                    helper.assertTrue(invitation != null, "Group peer did not receive the real video invitation");
                    callId[0] = invitation.call();
                    video(peer.player(), callId[0], GroupVideoPayloads.Action.JOIN, null);
                    for (var member : members()) video(owner, callId[0], GroupVideoPayloads.Action.JOIN_MAID, member.id());
                    var joined = videoSnapshot(peer, GroupVideoPayloads.Status.JOINED);
                    helper.assertTrue(joined != null && joined.members().size() == 5,
                            "Invited peer must see the owner and the three actual working maids");
                    GroupVideoService.logout(peer.player());
                    video(peer.player(), callId[0], GroupVideoPayloads.Action.JOIN, null);
                    var rejoined = videoSnapshot(peer, GroupVideoPayloads.Status.JOINED);
                    helper.assertTrue(rejoined != null && rejoined.members().equals(joined.members()),
                            "The same identity must be able to rejoin the running group call");
                    var request = new Request(questionId, Action.SEND, group, 0, question, List.of());
                    ask(request);
                    ask(request);
                    GroupVideoService.transcript(owner, new GroupVideoPayloads.Transcript(callId[0],
                            "@Worker2 What is your current assignment?"));
                }).thenWaitUntil(() -> {
                    var turns = model.turns();
                    var video = turns.stream().filter(turn -> turn.context().has("participants")
                            && turn.context().get("request").getAsString().contains("current assignment")).toList();
                    var chat = turns.stream().filter(turn -> turn.context().has("triggerSequence")).toList();
                    helper.assertTrue(video.size() == 1 && chat.size() == 2,
                            "Waiting for a video response and two group speakers: " + model.diagnostics());
                    helper.assertTrue(video.getFirst().context().get("speaker").getAsString().equals("Worker2")
                                    && video.getFirst().context().getAsJsonObject("taskFacts").has("memberFacts")
                                    && chat.getFirst().context().getAsJsonObject("taskFacts").has("memberFacts"),
                            "Both outlets must see real progress and the named video worker must speak for herself");
                    String firstSpeaker = chat.getFirst().context().get("speaker").getAsString();
                    helper.assertTrue(chat.get(1).context().getAsJsonArray("messages").asList().stream()
                                    .map(row -> row.getAsJsonObject())
                                    .anyMatch(row -> firstSpeaker.equals(row.get("author").getAsString())
                                            && (firstSpeaker + " checked the work.").equals(row.get("text").getAsString())),
                            "The second speaker must read the preceding committed reply");
                }).thenWaitUntil(this::delivered).thenExecute(() -> {
                    var order = GroupTeamLedger.get(server).order(group);
                    var chat = model.turns().stream().filter(turn -> turn.context().has("triggerSequence")).toList();
                    var speakers = chat.stream().map(turn -> turn.context().get("speaker").getAsString()).distinct().count();
                    var history = groupMessages(group);
                    helper.assertTrue(order.id.equals(orderId[0]) && chat.size() == 2 && speakers == chat.size()
                                    && history.stream().filter(message -> message.sender().kind() == Kind.MAID
                                            && message.text().endsWith(" checked the work.")).count() == 2
                                    && history.stream().filter(message -> question.equals(message.text())).count() == 1,
                            "One unchanged order, one accepted input and a bounded, distinct chat turn per speaker");
                    com.huhutalk.HuhuTalk.LOGGER.info("working-group-chat-video order={} thread={} socialModelCalls={} {}",
                            order.id, Thread.currentThread().getName(), model.turns().size(), model.diagnostics());
                    video(owner, callId[0], GroupVideoPayloads.Action.HANGUP, null);
                }).thenSucceed();
    }

    void startPrivateSharing() throws IOException {
        var server = level.getServer();
        var model = new GroupConversationModelFixture();
        var maid = maids.getFirst();
        maid.setCustomName(Component.literal("Worker1"));
        model.configure(maid);
        var actor = members().getFirst();
        String marker = "comet-" + UUID.randomUUID();
        String memory = "The red kite from our conversation was named " + marker;
        String question = "Do you remember the red kite we talked about?";
        var otherGroup = new UUID[1];
        var cooldown = new SocialPolicyStore.Request[1];
        var waitStarted = new long[1];
        var scenePeer = ProbeOwner.connectWithoutWorldJoin(level, origin);
        conversationCleanup(model, scenePeer);
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(() -> {
                    group = createNamedGroup("Kite club", List.of(actor));
                    otherGroup[0] = createNamedGroup("Other kite club", List.of(actor));
                    MaidChatHandler.handlePhoneTextChat(owner, actor.id().toString(), memory, false, false);
                    helper.assertTrue(ArchiveService.query(server, owner.getUUID(), actor.id().toString(), 0, 5,
                                    null, marker).totalMatching() == 1,
                            "Normal phone entry must archive the real player message containing the unique marker");
                }).thenWaitUntil(() -> helper.assertTrue(!MaidGroupChatMembers.busy(server,
                        currentGroup().member(actor), maid), "Waiting for the private phone reply to settle"))
                .thenExecute(() -> ask(new Request(UUID.randomUUID(), Action.SEND, group, 0, question, List.of())))
                .thenWaitUntil(() -> requireReplies(group, 1, model))
                .thenExecute(() -> {
                    cooldown[0] = lastGroupReceipt(group);
                    requireSettledTurn(cooldown[0], SocialPolicyStore.Status.SUCCEEDED);
                    waitStarted[0] = System.nanoTime();
                }).thenWaitUntil(() -> awaitUnaddressedTurn(cooldown[0], waitStarted[0]))
                .thenExecute(() -> {
                    helper.assertTrue(model.turns().stream().noneMatch(turn -> turn.context().has("authorizedPrivateExcerpt")),
                            "Default sharing must keep the unique private marker out of group model input");
                    helper.assertTrue(marked(group, marker) == 0, "Default sharing must keep private text out of group history");
                    grant(actor, GroupPrivateSharing.Audience.FRIENDS_AND_STRANGERS);
                    ask(new Request(UUID.randomUUID(), Action.SEND, group, 0, question, List.of()));
                }).thenWaitUntil(() -> requireReplies(group, 2, model))
                .thenExecute(() -> {
                    helper.assertTrue(marked(group, marker) == 1, "A natural question must surface the authorized kite story");
                    cooldown[0] = lastGroupReceipt(group);
                    requireSettledTurn(cooldown[0], SocialPolicyStore.Status.SUCCEEDED);
                    waitStarted[0] = System.nanoTime();
                }).thenWaitUntil(() -> awaitUnaddressedTurn(cooldown[0], waitStarted[0]))
                .thenExecute(() -> {
                    ask(new Request(UUID.randomUUID(), Action.SEND, otherGroup[0], 0, question, List.of()));
                }).thenWaitUntil(() -> requireReplies(otherGroup[0], 1, model))
                .thenExecute(() -> {
                    helper.assertTrue(marked(otherGroup[0], marker) == 0 && privateTurns(model, marker) == 1,
                            "The grant must not cross into the second group's model input or history");
                    cooldown[0] = lastGroupReceipt(otherGroup[0]);
                    requireSettledTurn(cooldown[0], SocialPolicyStore.Status.SUCCEEDED);
                    waitStarted[0] = System.nanoTime();
                }).thenWaitUntil(() -> awaitUnaddressedTurn(cooldown[0], waitStarted[0]))
                .thenExecute(() -> {
                    model.holdPrivate();
                    ask(new Request(UUID.randomUUID(), Action.SEND, group, 0, question, List.of()));
                }).thenWaitUntil(() -> helper.assertTrue(privateTurns(model, marker) == 2, "Waiting for an in-flight private reply"))
                .thenExecute(() -> {
                    grant(actor, GroupPrivateSharing.Audience.OFF);
                    model.releasePrivate();
                }).thenWaitUntil(() -> requireIdle(actor))
                .thenExecute(() -> {
                    var revoked = lastGroupReceipt(group);
                    requireSettledTurn(revoked, SocialPolicyStore.Status.FAILED);
                    helper.assertTrue("permission_changed".equals(revoked.result()),
                            "Expected the delayed reply to settle as revoked: " + revoked);
                    helper.assertTrue(marked(group, marker) == 0, "Revocation must hide old history and reject the delayed result");
                    cooldown[0] = revoked;
                    waitStarted[0] = System.nanoTime();
                }).thenWaitUntil(() -> awaitUnaddressedTurn(cooldown[0], waitStarted[0]))
                .thenExecute(() -> {
                    grant(actor, GroupPrivateSharing.Audience.FRIENDS_AND_STRANGERS);
                    model.holdPrivate();
                    ask(new Request(UUID.randomUUID(), Action.SEND, group, 0, question, List.of()));
                }).thenWaitUntil(() -> helper.assertTrue(privateTurns(model, marker) == 3, "Waiting for the private input before inviting"))
                .thenExecute(() -> {
                    invite(scenePeer.player());
                    model.releasePrivate();
                }).thenWaitUntil(() -> requireIdle(actor))
                .thenExecute(() -> {
                    var audienceChanged = lastGroupReceipt(group);
                    requireSettledTurn(audienceChanged, SocialPolicyStore.Status.FAILED);
                    helper.assertTrue(!audienceChanged.id().equals(cooldown[0].id())
                                    && "permission_changed".equals(audienceChanged.result()),
                            "Expected the delayed reply to settle after audience invalidation: " + audienceChanged);
                    helper.assertTrue(marked(group, marker) == 0, "A newly invited listener must invalidate the in-flight reply");
                    helper.assertTrue(genericGroupReplies(group) == 1,
                            "Neither delayed request may append an unmarked fallback or a private message");
                    com.huhutalk.HuhuTalk.LOGGER.info("natural-group-private-sharing thread={} socialModelCalls={} {}",
                            Thread.currentThread().getName(), model.turns().size(), model.diagnostics());
                }).thenSucceed();
    }

    private void requireSettledTurn(SocialPolicyStore.Request receipt, SocialPolicyStore.Status expected) {
        helper.assertTrue(receipt.status() == expected, "Expected a settled group turn: " + receipt);
    }

    private SocialPolicyStore.Request lastGroupReceipt(UUID target) {
        var path = level.getServer().getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_scheduling.jsonl");
        return checked(() -> {
            try (var rows = Files.lines(path)) {
                UUID request = rows.map(row -> JsonParser.parseString(row).getAsJsonObject())
                        .filter(row -> target.toString().equals(row.get("group").getAsString())
                                && "result".equals(row.get("event").getAsString()))
                        .map(row -> UUID.fromString(row.get("request").getAsString()))
                        .reduce((first, second) -> second).orElseThrow();
                return policy.receipt(request).orElseThrow();
            }
        });
    }

    private void awaitUnaddressedTurn(SocialPolicyStore.Request settled, long waitStarted) {
        long now = System.currentTimeMillis();
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - waitStarted);
        boolean reserved = policy.groupCoolingDown(settled.scope(), now, 0);
        // A dedicated GameTest can consume thousands of ticks in seconds. Pace only this
        // wait so the real scheduler can finish its wall-clock cooldown between turns.
        if (policy.groupCoolingDown(settled.scope(), now, 20_000)) {
            helper.assertTrue(elapsed < 25_000, "Group cooldown exceeded the fixture limit: " + settled
                    + ", stillReserved=" + reserved + ", waitMillis=" + elapsed);
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
        }
        helper.assertTrue(!policy.groupCoolingDown(settled.scope(), System.currentTimeMillis(), 20_000),
                "Waiting for the normal unaddressed turn cooldown: request=" + settled.id()
                        + ", status=" + settled.status() + ", startedAt=" + settled.startedAt()
                        + ", stillReserved=" + reserved + ", waitMillis=" + elapsed);
        com.huhutalk.HuhuTalk.LOGGER.info(
                "natural-group-private-sharing cooldown request={} status={} startedAt={} waitMillis={}",
                settled.id(), settled.status(), settled.startedAt(), elapsed);
    }

    private GroupVideoPayloads.Snapshot videoSnapshot(ProbeOwner.Connected connection, GroupVideoPayloads.Status status) {
        GroupVideoPayloads.Snapshot latest = null;
        connection.channel().runPendingTasks();
        for (Object packet; (packet = connection.channel().readOutbound()) != null; ) {
            if (packet instanceof ClientboundCustomPayloadPacket wrapper
                    && wrapper.payload() instanceof GroupVideoPayloads.Snapshot snapshot && snapshot.status() == status) {
                latest = snapshot;
            }
        }
        return latest;
    }

    void video(ServerPlayer player, UUID call, GroupVideoPayloads.Action action, UUID maid) {
        GroupVideoService.handle(player, new GroupVideoPayloads.Request(action, group, call, 0, maid));
    }

    com.huhutalk.common.chat.GroupChat.Group currentGroup() {
        return checked(() -> GroupChatService.store(level.getServer()).group(group));
    }

    private UUID createNamedGroup(String name, List<Actor> selected) {
        return ask(new Request(UUID.randomUUID(), Action.CREATE, null, 0, name, selected)).groups().getFirst().id();
    }

    void invite(ServerPlayer peer) {
        PlayerContactBook.get(level.getServer()).addOrRefresh(level.getServer(), owner, peer.getUUID());
        var response = ask(new Request(UUID.randomUUID(), Action.INVITE, group, 0, "", List.of(Actor.player(peer.getUUID()))));
        helper.assertTrue(response.groups().getFirst().member(Actor.player(peer.getUUID())) != null,
                "Expected the invited player in the persisted membership");
    }

    com.huhutalk.network.GroupChatPayloads.Response ask(Request request) {
        var response = checked(() -> GroupChatService.handleRequest(owner, request));
        helper.assertTrue(response.status() == Status.OK, "Group request failed: " + response.status());
        return response;
    }

    private List<com.huhutalk.common.chat.GroupChat.Message> groupMessages(UUID target) {
        return ask(new Request(UUID.randomUUID(), Action.HISTORY, target, 0, "", List.of())).messages();
    }

    private long genericGroupReplies(UUID target) {
        return groupMessages(target).stream().filter(message -> message.sender().kind() == Kind.MAID).count();
    }

    private void requireReplies(UUID target, int count, GroupConversationModelFixture model) {
        helper.assertTrue(genericGroupReplies(target) == count,
                "Waiting for " + count + " committed group replies: " + model.diagnostics());
    }

    void conversationCleanup(GroupConversationModelFixture model, ProbeOwner.Connected... peers) {
        helper.testInfo.addListener(new GameTestListener() {
            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { release(); }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) { release(); }
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}

            private void release() {
                GroupVideoService.logout(owner);
                for (var peer : peers) GroupVideoService.logout(peer.player());
                model.close();
                for (var peer : peers) peer.close();
                cleanup();
            }
        });
    }

    private long marked(UUID target, String marker) {
        return groupMessages(target).stream().filter(message -> message.text().contains(marker)).count();
    }

    private static long privateTurns(GroupConversationModelFixture model, String marker) {
        return model.turns().stream().filter(turn -> turn.context().has("authorizedPrivateExcerpt")
                && turn.context().get("authorizedPrivateExcerpt").getAsString().contains(marker)).count();
    }

    private void grant(Actor maid, GroupPrivateSharing.Audience audience) {
        checked(() -> {
            GroupPrivateSharing.set(owner, group, maid.id(), audience);
            return null;
        });
    }

    private void requireIdle(Actor maid) {
        var scope = new SocialPolicyStore.Scope(owner.getUUID(), maid.id().toString());
        helper.assertTrue(!policy.groupCoolingDown(scope, System.currentTimeMillis(), 0), "Waiting for the delayed turn to settle");
    }

    @FunctionalInterface
    interface Checked<T> { T get() throws IOException; }

    static <T> T checked(Checked<T> action) {
        try {
            return action.get();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    void start() throws IOException {
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup).thenExecute(this::delegate).thenWaitUntil(this::delivered)
                .thenWaitUntil(this::reported)
                .thenExecute(this::cleanup).thenSucceed();
    }

    void startLive() {
        var foreign = spawnWolf(origin.offset(-3, 0, 0), UUID.randomUUID());
        var owned = spawnWolf(origin.offset(1, 0, 0), owner.getUUID());
        var foreignPosition = foreign.position();
        var foreignOwner = foreign.getOwnerUUID();
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup).thenExecute(() -> {
                    for (String species : List.of("zombie", "villager", "cod", "panda")) {
                        send("【不限感知】带回 1 只活体 " + species);
                        helper.assertTrue(GroupTeamLedger.get(level.getServer()).order(group) == null,
                                "The authenticated group request must refuse live " + species);
                    }
                    var fish = GroupTeamRequest.parse("【不限感知】带回鳕鱼 x1");
                    helper.assertTrue(fish != null && !fish.live() && fish.items().containsKey("minecraft:cod"),
                            "Cod must parse as an item order");
                    for (String species : List.of("牛", "羊", "鸡", "猪", "狐", "狼", "兔子")) {
                        delegate("【不限感知】带回 1 只活体 " + species);
                        helper.assertTrue(GroupTeamLedger.get(level.getServer()).order(group).live(),
                                "The authenticated request must accept live " + species);
                        send("【不限感知】取消");
                    }
                    delegate("【不限感知】带回 1 只活体狗");
                }).thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.terminal.equals("completed"), "Waiting for signed live delivery");
                    helper.assertTrue(order.liveReceipts.equals(java.util.Set.of(owned.getUUID()))
                                    && owned.isAlive() && owned.isOrderedToSit() && !owned.isLeashed()
                                    && foreign.isAlive() && foreign.isOrderedToSit() && !foreign.isLeashed()
                                    && foreign.position().equals(foreignPosition)
                                    && foreignOwner.equals(foreign.getOwnerUUID()) && order.work.isEmpty(),
                            "Only the commissioning player's live wolf may be credited");
                    helper.assertTrue(maids.stream().allMatch(maid -> maid.getTask() == TaskManager.getIdleTask()),
                            "The live commission worker must resume its prior task");
                }).thenExecute(() -> {
                    owned.discard();
                    foreign.discard();
                    cleanup();
                }).thenSucceed();
    }

    void startFishing() {
        prepareFishing();
        maids.forEach(maid -> maid.setSchedule(MaidSchedule.ALL));
        traceFishingDismount();
        var shore = origin.east();
        var chair = new EntityChair(level, shore.getX() + .5, shore.getY(), shore.getZ() + .5, 0);
        chair.setOwner(owner);
        chair.setTameableCanRide(false);
        helper.assertTrue(level.addFreshEntity(chair), "Owner's native fishing chair must spawn");
        var obstruction = new Villager(EntityType.VILLAGER, level);
        obstruction.setNoAi(true);
        var obstructedAt = new long[1];
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup).thenExecute(() -> delegate("【不限感知】钓 1 条鳕鱼"))
                .thenWaitUntil(() -> fishingWorker(chair))
                .thenExecute(() -> send("【不限感知】召回"))
                .thenWaitUntil(() -> {
                    assertFishingRestored(chair);
                    helper.assertTrue("recalled".equals(GroupTeamLedger.get(level.getServer()).order(group).terminal),
                            "The active fishing order must end through the player's recall");
                })
                .thenExecute(() -> {
                    helper.assertTrue(owner.getInventory().countItem(Items.COD) == 0, "Recall before the reel must transfer no fish");
                    delegate("【不限感知】钓 1 条鳕鱼");
                })
                .thenWaitUntil(() -> fishingWorker(chair))
                .thenExecute(() -> {
                    obstructedAt[0] = level.getGameTime();
                    obstruction.setPos(chair.getX() - .1, chair.getY(), chair.getZ());
                    helper.assertTrue(level.addFreshEntity(obstruction), "A real villager must enter the exit area");
                }).thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.audit.stream().anyMatch(row -> row.tick() >= obstructedAt[0]
                                    && row.request().equals("fishing_waiting")
                                    && row.detail().startsWith("fishing_landing_occupied")),
                            "Waiting for the actual exit obstruction to pause fishing");
                    helper.assertTrue(!chair.getPassengers().isEmpty(), "The worker must not dismount into the blocker");
                }).thenExecute(obstruction::discard)
                .thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.audit.stream().anyMatch(row -> row.tick() >= obstructedAt[0]
                                    && row.request().equals("fishing_landing_clear")),
                            "Waiting for the fishing worker to resume after the obstruction leaves");
                })
                .thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.terminal.equals("completed"),
                            "Waiting for genuine cod delivery, order state " + order.terminal);
                    helper.assertTrue(owner.getInventory().countItem(Items.COD) == 1
                                    && order.delivered.getOrDefault("minecraft:cod", 0) == 1,
                            "Exactly one caught cod must reach the commissioning owner's inventory");
                    helper.assertTrue(order.audit.stream().anyMatch(row -> row.request().equals("fishing_reel")
                            && row.detail().contains("\"credited\":1") && row.detail().contains("\"native_drops\":[{")
                            && row.detail().contains("\"native_experience_spawns\":[{")),
                            "A native reel must prove the spawned item, XP orb and actual backpack gain");
                    helper.assertTrue(order.audit.stream().anyMatch(row -> row.request().equals("delivery")),
                            "The ordinary handoff must journal the transfer");
                    assertFishingRestored(chair);
                }).thenExecute(() -> {
                    chair.discard();
                    cleanup();
                }).thenSucceed();
    }

    void startFishingBoat() {
        // Keep the pool, launch and shore in the single forced fixture chunk.
        for (var pos : BlockPos.betweenClosed(origin.offset(1, -4, -4), origin.offset(8, -1, 4))) {
            level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        }
        prepareFishing();
        maids.forEach(maid -> maid.setSchedule(MaidSchedule.ALL));
        traceFishingDismount();
        helper.testInfo.addListener(new GameTestListener() {
            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) {}

            @Override
            public void testFailed(GameTestInfo test, GameTestRunner runner) {
                var order = group == null ? null : GroupTeamLedger.get(level.getServer()).order(group);
                try {
                    var audit = order == null ? List.of() : new ArrayList<>(order.audit).reversed().stream()
                            .filter(row -> !row.request().startsWith("intent/scout")).limit(12).toList();
                    var seats = level.getEntitiesOfClass(Entity.class, new AABB(origin).inflate(12, 4, 8),
                            entity -> entity instanceof Boat || entity instanceof EntityChair);
                    System.out.println("[fishing-boat-cancel] rules mobSpawning="
                            + level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING)
                            + " mobGriefing=" + level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                            + " entityDrops=" + level.getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)
                            + " seats=" + seats + " workers=" + maids.stream().map(maid -> maid.getUUID()
                            + "@" + maid.blockPosition().toShortString() + " task=" + maid.getTask().getUid()
                            + " vehicle=" + maid.getVehicle() + " hook=" + maid.fishing).toList() + " audit=" + audit);
                    if (order != null && order.terminal.isEmpty()) send("【不限感知】取消");
                } finally {
                    cleanup();
                }
            }
        });
        level.setBlockAndUpdate(origin.offset(0, 0, 1), Blocks.CRAFTING_TABLE.defaultBlockState());
        maids.forEach(maid -> maid.getAvailableBackpackInv().setStackInSlot(2, new ItemStack(Items.OAK_PLANKS, 5)));
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup).thenExecute(() -> delegate("【不限感知】钓 1 条鳕鱼"))
                .thenWaitUntil(() -> {
                    var worker = maids.stream().filter(maid -> maid.getVehicle() instanceof Boat
                            && maid.getTask() instanceof TaskFishing && maid.fishing != null
                            && maid.fishing.isAlive() && maid.fishing.getMaidOwner() == maid).findFirst();
                    helper.assertTrue(worker.isPresent(), "Waiting for a native hook cast from the crafted boat");
                    carrier = worker.orElseThrow();
                    helper.assertTrue(backpackCount(carrier, Items.OAK_PLANKS) == 0
                                    && backpackCount(carrier, Items.OAK_BOAT) == 0,
                            "The real recipe must consume five planks and put its boat in the water");
                })
                .thenExecute(() -> send("【不限感知】取消"))
                .thenWaitUntil(() -> {
                    helper.assertTrue(carrier.getTask() == TaskManager.getIdleTask() && carrier.fishing == null
                                    && carrier.getVehicle() == null && !carrier.isInLiquid(),
                            "The canceled worker must dismount on shore and return to work");
                    helper.assertTrue(backpackCount(carrier, Items.OAK_BOAT) == 1
                                    && backpackCount(carrier, Items.OAK_PLANKS) == 0
                                    && owner.getInventory().countItem(Items.COD) == 0,
                            "Cancellation must recover one paid-for boat and credit no fish");
                }).thenExecute(this::cleanup).thenSucceed();
    }

    void startBookFishing() {
        captureFishingProof();
        maids.forEach(maid -> maid.setMaidBackpackType(new BigBackpack()));
        prepareFishing();
        maids.forEach(maid -> maid.setSchedule(MaidSchedule.ALL));
        traceFishingDismount();
        var shore = origin.east();
        var chair = new EntityChair(level, shore.getX() + .5, shore.getY(), shore.getZ() + .5, 0);
        chair.setOwner(owner);
        chair.setTameableCanRide(false);
        helper.assertTrue(level.addFreshEntity(chair), "The native fishing chair must spawn");
        var alternate = alternateFishingChair();
        var anvil = origin.offset(0, 0, 2);
        level.setBlockAndUpdate(anvil, Blocks.ANVIL.defaultBlockState());
        var merchant = sweepingMerchant();
        fundWorkers();
        var wanted = Map.of("minecraft:sharpness", 5, "minecraft:unbreaking", 3, "minecraft:sweeping_edge", 2);
        seedPrivateBooks(wanted);
        var enchantments = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        for (var maid : maids) {
            var bag = maid.getAvailableBackpackInv();
            bag.getStackInSlot(1).enchant(enchantments.getHolderOrThrow(Enchantments.UNBREAKING), 3);
            bag.getStackInSlot(1).enchant(enchantments.getHolderOrThrow(Enchantments.LUCK_OF_THE_SEA), 3);
        }
        setFriendlyFishing(false);
        int ownerExperience = owner.experienceLevel;
        var interruptedSession = new UUID[1];
        var interruptedAt = new long[1];
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup)
                .thenExecute(() -> delegate("【不限感知】120分钟：钓一本附魔书（锋利V、耐久III、横扫之刃II）"))
                .thenWaitUntil(() -> fishingWorker(chair, alternate))
                .thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.audit.stream().anyMatch(row -> row.request().equals("fishing_reel")
                                    && row.detail().contains("\"order_effective_water_ticks\":0")),
                            "Friendly off must leave the timer at zero through a genuine reel");
                }).thenExecute(() -> {
                    setFriendlyFishing(true);
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    var active = order.audit.stream().filter(row -> row.request().equals("fishing_started"))
                            .reduce((first, last) -> last).orElseThrow();
                    interruptedSession[0] = UUID.fromString(active.detail().split(" ", 2)[0]);
                    interruptedAt[0] = level.getGameTime();
                    var worker = maids.stream().filter(maid -> maid.getVehicle() == chair || maid.getVehicle() == alternate)
                            .findFirst().orElseThrow();
                    fixtureDismount = true;
                    try {
                        worker.stopRiding();
                    } finally {
                        fixtureDismount = false;
                    }
                }).thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.terminal.isEmpty(), "A temporary dismount must not block the order");
                    helper.assertTrue(order.audit.stream().anyMatch(row -> row.request().equals("fishing_restored")
                                    && row.detail().startsWith(interruptedSession[0] + " fishing_worker_dismounted")),
                            "A lost passenger must be distinguished from other fishing interruptions");
                    helper.assertTrue(order.audit.stream().anyMatch(row -> row.request().equals("fishing_cast")
                                    && row.tick() >= interruptedAt[0] + 80
                                    && !row.detail().startsWith(interruptedSession[0].toString())),
                            "The active order must remount and cast with a new session after the retry delay");
                })
                .thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    var pity = fishingProof.stream().filter(row -> row.request().equals("fishing_pity")).findFirst();
                    helper.assertTrue(pity.isPresent(), "Waiting for a spawned guarantee after 36000 real water ticks");
                    var granted = pity.orElseThrow();
                    helper.assertTrue(granted.detail().contains("ticks=36000")
                                    && granted.detail().contains("minecraft:sharpness=4"),
                            "The proven fishing guarantee must produce a legal Sharpness IV material book");
                    carrier = maids.stream().filter(maid -> maid.getUUID().equals(granted.maid())).findFirst().orElseThrow();
                }).thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue("completed".equals(order.terminal), "Waiting for the exact anvil book to be delivered");
                }).thenIdle(10).thenExecute(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    var merges = fishingProof.stream().filter(row -> row.request().equals("fishing_anvil")).toList();
                    long received = owner.getInventory().items.stream()
                            .filter(stack -> AgentBookOrder.matches(stack, AgentBookOrder.ITEM, wanted)).count();
                    helper.assertTrue(received == 1 && order.delivered.get(AgentBookOrder.ITEM) == 1
                                    && !merges.isEmpty() && merges.getLast().detail().contains("\"exact\":true")
                                    && owner.experienceLevel == ownerExperience,
                            "One exact physical book must be delivered and only the worker must pay");
                    verifyAnvilSources();
                    for (var merge : merges) {
                        var row = com.google.gson.JsonParser.parseString(merge.detail()).getAsJsonObject();
                        int paid = row.get("levels_before").getAsInt() - row.get("levels_after").getAsInt();
                        helper.assertTrue(paid > 0 && paid == row.get("level_cost").getAsInt()
                                        && row.get("books_before").getAsInt() - row.get("books_after").getAsInt() == 1,
                                "Every actual native take must debit the displayed survival anvil cost");
                    }
                    var book = owner.getInventory().items.stream()
                            .filter(stack -> AgentBookOrder.matches(stack, AgentBookOrder.ITEM, wanted))
                            .findFirst().orElseThrow();
                    var proof = fishingProof.stream().filter(row -> row.request().equals("fishing_trade")
                            || row.request().equals("fishing_pity") || row.request().equals("fishing_anvil")
                            || row.request().equals("delivery")).toList();
                    System.out.println("[fishing-anvil-delivery] order=" + order.id + " owner=" + owner.getUUID()
                            + " inventory=" + book.save(level.registryAccess()) + " proof=" + proof);
                }).thenWaitUntil(this::reported).thenExecute(() -> {
                    verifyBookFishingStock(wanted);
                    chair.discard();
                    alternate.discard();
                    merchant.discard();
                    cleanup();
                }).thenSucceed();
    }

    private void verifyAnvilSources() {
        var granted = new HashSet<String>();
        var materialDrops = new java.util.HashMap<String, com.google.gson.JsonObject>();
        var available = new ArrayList<String>();
        int trades = 0;
        for (var entry : fishingProof) {
            switch (entry.request()) {
                case "fishing_pity" -> {
                    String drop = entry.detail().split(" ", 4)[2].substring("item=".length());
                    helper.assertTrue(granted.add(drop) && entry.detail().contains("ticks=36000"),
                            "Each guaranteed material must come from a different physical native drop");
                }
                case "fishing_reel" -> {
                    var reel = JsonParser.parseString(entry.detail()).getAsJsonObject();
                    for (var element : reel.getAsJsonArray("native_drops")) {
                        var drop = element.getAsJsonObject();
                        if (!drop.has("order_material_collected")) continue;
                        helper.assertTrue(drop.get("order_material_collected").getAsInt() == 1
                                        && !reel.getAsJsonArray("native_experience_spawns").isEmpty(),
                                "A material receipt must identify one collected book and its native XP spawn");
                        materialDrops.put(drop.get("entity").getAsString(), drop);
                        available.add(drop.get("components").getAsString());
                    }
                }
                case "fishing_trade" -> {
                    var trade = JsonParser.parseString(entry.detail()).getAsJsonObject();
                    helper.assertTrue(trade.get("uses_after").getAsInt() - trade.get("uses_before").getAsInt() == 1
                                    && trade.get("payment_a_before").getAsInt() - trade.get("payment_a_after").getAsInt() == 24
                                    && trade.get("payment_b_before").getAsInt() - trade.get("payment_b_after").getAsInt() == 1
                                    && trade.get("worker_xp_gain").getAsInt() > 0,
                            "The actual offer must debit 24 emeralds and one book and credit worker XP");
                    available.add(trade.get("item").getAsString());
                    trades++;
                }
                case "fishing_anvil" -> {
                    var merge = JsonParser.parseString(entry.detail()).getAsJsonObject();
                    helper.assertTrue(available.remove(merge.get("left").getAsString())
                                    && available.remove(merge.get("right").getAsString()),
                            "Both anvil inputs must retire prior physical order receipts");
                    available.add(merge.get("result").getAsString());
                }
            }
        }
        helper.assertTrue(trades == 1 && !granted.isEmpty() && granted.size() <= 3
                        && materialDrops.keySet().containsAll(granted),
                "The order must buy one offer and grant only individually collected native inputs");
    }

    void startNaturalBookFishing() {
        captureFishingProof();
        maids.forEach(maid -> maid.setMaidBackpackType(new BigBackpack()));
        prepareFishing();
        // Keep followers at the dry camp, clear of both exits during ordinary schedule changes.
        owner.setPos(origin.getX() - 3.5, origin.getY(), origin.getZ() + .5);
        traceFishingDismount();
        setFriendlyFishing(true);
        maids.forEach(maid -> maid.setSchedule(MaidSchedule.DAY));
        var shore = origin.east();
        var chair = new EntityChair(level, shore.getX() + .5, shore.getY(), shore.getZ() + .5, 0);
        chair.setOwner(owner);
        chair.setTameableCanRide(false);
        helper.assertTrue(level.addFreshEntity(chair), "The native fishing chair must spawn");
        var alternate = alternateFishingChair();
        var wanted = Map.of("minecraft:sharpness", 4, "minecraft:unbreaking", 3, "minecraft:mending", 1,
                "minecraft:fire_aspect", 2, "minecraft:knockback", 2, "minecraft:sweeping_edge", 3);
        seedPrivateBooks(wanted);
        var enchantments = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        for (var maid : maids) {
            var rod = maid.getAvailableBackpackInv().getStackInSlot(1);
            rod.enchant(enchantments.getHolderOrThrow(Enchantments.UNBREAKING), 3);
            rod.enchant(enchantments.getHolderOrThrow(Enchantments.LUCK_OF_THE_SEA), 3);
        }
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup)
                .thenExecute(() -> delegate("【不限感知】120分钟：钓一本附魔书（锋利IV、耐久III、经验修补I、火焰附加II、击退II、横扫之刃III）"))
                .thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue("completed".equals(order.terminal),
                            "Waiting for a direct exact delivery from a native hook, state=" + order.terminal);
                    var grant = fishingProof.stream().filter(row -> row.request().equals("fishing_pity")
                            && row.detail().contains("ticks=36000")).findFirst().orElseThrow();
                    String hook = grant.detail().split(" ", 2)[0].substring("hook=".length());
                    var reel = fishingProof.stream().filter(row -> row.request().equals("fishing_reel")
                                    && row.detail().contains("\"hook\":\"" + hook + "\"")
                                    && row.detail().contains("\"credited\":1")).findFirst();
                    helper.assertTrue(reel.isPresent()
                                    && fishingProof.stream().filter(row -> row.request().equals("fishing_pity")).count() == 1
                                    && fishingProof.stream().anyMatch(row -> row.request().equals("fishing_restored")
                                            && row.detail().contains(" fishing_schedule_paused ")),
                            "The 36000-water-tick hook must credit a real book after a native schedule pause");
                    System.out.println("[fishing-direct-hook] order=" + order.id + " proof=" + reel.orElseThrow().detail());
                }).thenWaitUntil(this::reported).thenIdle(100).thenExecute(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    var book = owner.getInventory().items.stream().filter(stack ->
                            AgentBookOrder.matches(stack, AgentBookOrder.ITEM, wanted)).findFirst().orElseThrow();
                    helper.assertTrue(owner.getInventory().countItem(Items.ENCHANTED_BOOK) == 1
                                    && order.delivered.getOrDefault(AgentBookOrder.ITEM, 0) == 1,
                            "Continued order ticks must leave one exact physical delivery in the owner inventory");
                    verifyBookFishingStock(wanted);
                    System.out.println("[fishing-direct-delivery] order=" + order.id
                            + " inventory=" + book.save(level.registryAccess()));
                    chair.discard();
                    alternate.discard();
                    cleanup();
                }).thenSucceed();
    }

    private void seedPrivateBooks(Map<String, Integer> wanted) {
        var registry = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        for (var maid : maids) {
            var book = new ItemStack(Items.ENCHANTED_BOOK);
            wanted.forEach((key, value) -> book.enchant(registry.getHolder(ResourceLocation.parse(key)).orElseThrow(), value));
            book.set(DataComponents.CUSTOM_NAME, Component.literal("Private exact book"));
            var wrong = new ItemStack(Items.ENCHANTED_BOOK);
            wrong.enchant(registry.getHolderOrThrow(Enchantments.SHARPNESS), 1);
            wrong.set(DataComponents.CUSTOM_NAME, Component.literal("Private Sharpness I"));
            maid.getAvailableBackpackInv().setStackInSlot(2, book);
            maid.getAvailableBackpackInv().setStackInSlot(3, wrong);
        }
    }

    private void verifyBookFishingStock(Map<String, Integer> wanted) {
        var order = GroupTeamLedger.get(level.getServer()).order(group);
        helper.assertTrue(maids.stream().allMatch(maid -> {
            var bag = maid.getAvailableBackpackInv();
            return AgentBookOrder.matches(bag.getStackInSlot(2), AgentBookOrder.ITEM, wanted)
                    && bag.getStackInSlot(2).getHoverName().getString().equals("Private exact book")
                    && bag.getStackInSlot(3).getHoverName().getString().equals("Private Sharpness I");
        }), "Every worker must keep both private books with their original components");
        helper.assertTrue(owner.getInventory().items.stream().noneMatch(stack -> stack.has(DataComponents.CUSTOM_NAME)
                        && AgentBookOrder.matches(stack, AgentBookOrder.ITEM, wanted)),
                "The owner must receive the order's exact output");
        var rows = fishingProof.stream().filter(row -> row.request().equals("fishing_reel"))
                .map(row -> JsonParser.parseString(row.detail()).getAsJsonObject()).toList();
        int kept = 0;
        int ashore = 0;
        for (var reel : rows) {
            for (var element : reel.getAsJsonArray("native_drops")) {
                var drop = element.getAsJsonObject();
                int bag = drop.get("backpack_collected").getAsInt();
                int shore = drop.get("ashore").getAsInt();
                helper.assertTrue(bag + shore == drop.get("native_count").getAsInt(),
                        "Each physical native output must be collected or retained ashore");
                kept += bag;
                ashore += shore;
            }
        }
        helper.assertTrue(kept > 1 && maids.stream().allMatch(maid -> maid.getTask() == TaskManager.getIdleTask()
                        && maid.fishing == null && maid.getVehicle() == null),
                "Workers must keep native outputs and restore their prior work after delivery");
        System.out.println("[fishing-stock-conservation] order=" + order.id + " collected=" + kept + " ashore=" + ashore
                + " native_reels=" + rows.size());
    }

    void startBookSupply(boolean withMerchant) {
        if (withMerchant) maids.forEach(maid -> maid.setMaidBackpackType(new BigBackpack()));
        prepareFishing();
        var merchant = withMerchant ? sweepingMerchant() : null;
        var offer = merchant == null ? null : sweepingOffer(merchant);
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup)
                .thenExecute(() -> delegate("【不限感知】钓一本附魔书（锋利V、横扫之刃II）"))
                .thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.audit.stream().anyMatch(row -> row.request().equals("fishing_book_supply_wait")
                                    && row.detail().contains("minecraft:sweeping_edge 2")
                                    && row.detail().contains(withMerchant ? "payment_missing" : "no_reachable_offer")),
                            "Waiting for the exact supply diagnostic");
                }).thenIdle(110).thenExecute(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.audit.stream().filter(row -> row.request().equals("fishing_book_supply_wait")).count() == 1
                                    && order.audit.stream().noneMatch(row -> row.request().equals("fishing_cast"))
                                    && maids.stream().allMatch(maid -> backpackCount(maid, Items.ENCHANTED_BOOK) == 0)
                                    && (offer == null || offer.getUses() == 0),
                            "An unfunded or unavailable offer must not spend, fish or deliver a book");
                    if (withMerchant) fundWorkers();
                }).thenWaitUntil(() -> {
                    if (!withMerchant) return;
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    var trade = order.audit.stream().filter(row -> row.request().equals("fishing_trade")).findFirst();
                    helper.assertTrue(trade.isPresent(), "Waiting for one paid native trade");
                    var receipt = com.google.gson.JsonParser.parseString(trade.orElseThrow().detail()).getAsJsonObject();
                    var payer = maids.stream().filter(maid -> maid.getUUID().equals(trade.orElseThrow().maid()))
                            .findFirst().orElseThrow();
                    helper.assertTrue(offer.getUses() == 1 && receipt.get("remaining_uses").getAsInt() == offer.getMaxUses() - 1
                                    && receipt.get("villager_xp_gain").getAsInt() > 0
                                    && receipt.get("worker_xp_gain").getAsInt() > 0
                                    && backpackCount(payer, Items.EMERALD) == 64 - offer.getCostA().getCount()
                                    && backpackCount(payer, Items.BOOK) == 7
                                    && backpackCount(payer, Items.ENCHANTED_BOOK) == 1
                                    && owner.getInventory().countItem(Items.ENCHANTED_BOOK) == 0,
                            "Only the worker pays, receives the book and earns the trade orb");
                    System.out.println("[fishing-paid-trade] order=" + order.id + " owner=" + owner.getUUID()
                            + " payer=" + payer.getUUID() + " receipt=" + receipt);
                }).thenExecute(() -> send("【不限感知】取消"))
                .thenWaitUntil(() -> helper.assertTrue(GroupTeamLedger.get(level.getServer()).order(group).terminal
                        .equals("cancelled"), "The commissioner must be able to stop the paused order"))
                .thenExecute(() -> {
                    if (merchant != null) merchant.discard();
                    cleanup();
                }).thenSucceed();
    }

    private void fundWorkers() {
        for (var maid : maids) {
            var bag = maid.getAvailableBackpackInv();
            bag.setStackInSlot(6, new ItemStack(Items.EMERALD, 64));
            bag.setStackInSlot(7, new ItemStack(Items.BOOK, 8));
        }
    }

    private EntityChair alternateFishingChair() {
        var shore = origin.east().north(2);
        var chair = new EntityChair(level, shore.getX() + .5, shore.getY(), shore.getZ() + .5, 0);
        chair.setOwner(owner);
        chair.setTameableCanRide(false);
        helper.assertTrue(level.addFreshEntity(chair), "The alternate native chair must spawn on dry shore");
        return chair;
    }

    private Villager sweepingMerchant() {
        var pos = origin.offset(-3, 0, 1);
        var enchantments = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        var sweeping = enchantments.getHolderOrThrow(Enchantments.SWEEPING_EDGE);
        boolean rebalanced = level.enabledFeatures().contains(FeatureFlags.TRADE_REBALANCE);
        var tradeTag = rebalanced ? net.minecraft.tags.TagKey.create(Registries.ENCHANTMENT,
                ResourceLocation.withDefaultNamespace("trades/savanna_common")) : EnchantmentTags.TRADEABLE;
        var flags = FeatureFlags.REGISTRY.toNames(level.enabledFeatures());
        helper.assertTrue(sweeping.is(tradeTag) && sweeping.value().getMaxLevel() >= 2,
                "The active enchantment registry must allow a native Sweeping Edge II quote: " + flags);
        var type = rebalanced ? VillagerType.SAVANNA : VillagerType.PLAINS;
        var seeds = RandomSource.create(0x48554855424F4F4BL);
        long enchantedOffers = 0;
        for (int attempt = 0; attempt < 2048; attempt++) {
            var villager = new Villager(EntityType.VILLAGER, level);
            long seed = seeds.nextLong();
            villager.setVillagerData(villager.getVillagerData().setType(type)
                    .setProfession(VillagerProfession.LIBRARIAN).setLevel(1));
            villager.getRandom().setSeed(seed);
            // getOffers generates and retains the active native offer list on this villager.
            var offer = sweepingOffer(villager);
            if (offer == null) {
                enchantedOffers += villager.getOffers().stream()
                        .filter(candidate -> candidate.getResult().is(Items.ENCHANTED_BOOK)).count();
                continue;
            }
            villager.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
            villager.setNoAi(true);
            helper.assertTrue(level.addFreshEntity(villager), "The librarian with a vanilla-generated offer must spawn");
            helper.assertTrue(sweepingOffer(villager) == offer, "The generated quote must remain in the live merchant's offers");
            System.out.println("[fishing-merchant] flags=" + flags + " villager=" + villager.getUUID()
                    + " type=" + type + " seed=" + seed
                    + " attempt=" + attempt + " level=" + villager.getVillagerData().getLevel()
                    + " offer=" + villager.getOffers().indexOf(offer) + " uses=" + offer.getUses()
                    + "/" + offer.getMaxUses() + " villagerXP=" + villager.getVillagerXp()
                    + " cost=" + offer.getCostA() + " + " + offer.getCostB()
                    + " result=" + offer.getResult().save(level.registryAccess()));
            return villager;
        }
        throw new IllegalStateException("No live Sweeping Edge II quote from 2048 independent novice seeds, flags="
                + flags + ", type=" + type + ", enchanted offers=" + enchantedOffers);
    }

    private net.minecraft.world.item.trading.MerchantOffer sweepingOffer(Villager villager) {
        var wanted = Map.of("minecraft:sweeping_edge", 2);
        return villager.getOffers().stream().filter(offer ->
                !offer.isOutOfStock() && AgentBookOrder.matches(offer.getResult(), AgentBookOrder.ITEM, wanted))
                .findFirst().orElse(null);
    }

    private void traceFishingDismount() {
        Consumer<EntityMountEvent> listener = new Consumer<>() {
            private final HashSet<String> recorded = new HashSet<>();

            @Override
            public void accept(EntityMountEvent event) {
                if (fixtureDismount || !event.isDismounting() || event.getLevel() != level
                        || !(event.getEntityMounting() instanceof EntityMaid maid) || !maids.contains(maid)
                        || !(maid.getTask() instanceof TaskFishing)) return;
                var token = maid.getPersistentData().getCompound("huhutalk_native_fishing");
                var seat = event.getEntityBeingMounted();
                if (seat == null || !token.hasUUID("seat") || !token.getUUID("seat").equals(seat.getUUID())) return;
                var order = group == null ? null : GroupTeamLedger.get(level.getServer()).order(group);
                if (order == null || !order.terminal.isEmpty() || order.recalling) return;
                var trace = new Throwable("Native fishing dismount caller");
                var stack = java.util.Arrays.asList(trace.getStackTrace());
                int lastStop = -1;
                for (int i = 0; i < stack.size(); i++) {
                    if (stack.get(i).getMethodName().equals("stopRiding")) lastStop = i;
                }
                var caller = lastStop + 1 < stack.size() ? stack.get(lastStop + 1) : stack.getFirst();
                boolean restoration = stack.stream().anyMatch(frame -> frame.getClassName()
                        .equals("com.huhutalk.core.agent.AgentNativeFishing") && frame.getMethodName().equals("restore"));
                var blockers = fishingLandingBlockers(maid, seat, BlockPos.of(token.getLong("shore")));
                String category = restoration ? (blockers.isEmpty() ? "restore" : "restore_occupied")
                        : caller.getClassName() + "." + caller.getMethodName();
                if (!recorded.add(category)) return;
                String goal = token.getString("goal");
                var brain = maid.getBrain();
                int dayTick = (int) Math.floorMod(level.getDayTime(), 24000L);
                System.out.println("[fishing-dismount] test=" + helper.testInfo.getTestName()
                        + " category=" + category + " tick=" + level.getGameTime()
                        + " dayTime=" + level.getDayTime() + " dayTick=" + dayTick
                        + " maid=" + maid.getUUID() + " position=" + maid.position()
                        + " task=" + maid.getTask().getUid() + " activity=" + brain.getActiveNonCoreActivity()
                        + " scheduled=" + brain.getSchedule().getActivityAt(dayTick)
                        + " sitting=" + maid.isOrderedToSit() + " sleeping=" + maid.isSleeping()
                        + " target=" + maid.getTarget() + " ownerMayBuild=" + owner.mayBuild()
                        + " outing=" + GroupTeamDelegation.permitsLocationOuting(level.getServer(), goal, maid.getUUID())
                        + " token=" + token + " seat=" + seat.getUUID() + " seatType=" + seat.getType()
                        + " seatPosition=" + seat.position() + " seatAlive=" + seat.isAlive()
                        + " occupants=" + seat.getPassengers().stream().map(Entity::getUUID).toList()
                        + " blockers=" + blockers + " hook=" + maid.fishing + " cancelled=" + event.isCanceled());
                trace.printStackTrace(System.out);
            }
        };
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST, EntityMountEvent.class, listener);
        helper.testInfo.addListener(new GameTestListener() {
            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo test, GameTestInfo rerun, GameTestRunner runner) {
                NeoForge.EVENT_BUS.unregister(listener);
            }
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) {
                NeoForge.EVENT_BUS.unregister(listener);
            }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) {
                NeoForge.EVENT_BUS.unregister(listener);
            }
        });
    }

    private List<String> fishingLandingBlockers(EntityMaid maid, Entity seat, BlockPos shore) {
        AABB exit;
        if (seat instanceof EntityChair) {
            var landing = seat.getDismountLocationForPassenger(maid);
            exit = maid.getDimensions(Pose.STANDING).makeBoundingBox(landing.x, landing.y, landing.z)
                    .expandTowards(0, -0.5, 0);
        } else {
            exit = new AABB(shore);
        }
        return level.getEntitiesOfClass(LivingEntity.class, exit,
                        entity -> entity != maid && entity != seat && entity.isAlive()).stream()
                .map(entity -> entity.getUUID() + " type=" + entity.getType() + " bounds=" + entity.getBoundingBox()
                        + " collides=" + maid.canCollideWith(entity) + " pushable=" + entity.isPushable()
                        + " physicallyBlocks=" + (maid.canCollideWith(entity) || entity.isPushable()))
                .toList();
    }

    private void setFriendlyFishing(boolean enabled) {
        try {
            policy.setWorld(policy.world().withFriendlyResources(enabled));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private void prepareFishing() {
        // Natural hook wait, biting and loot roll in source water with clear sky.
        for (int x = 2; x <= 7; x++) for (int z = -3; z <= 3; z++) {
            for (int y = -3; y <= -1; y++) {
                level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.WATER.defaultBlockState());
            }
            level.setBlockAndUpdate(origin.offset(x, 0, z), Blocks.AIR.defaultBlockState());
        }
        var lure = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.LURE);
        for (var maid : maids) {
            var rod = new ItemStack(Items.FISHING_ROD);
            rod.enchant(lure, 3);
            maid.getAvailableBackpackInv().setStackInSlot(1, rod);
            maid.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.WOODEN_SHOVEL));
        }
    }

    private static int backpackCount(EntityMaid maid, net.minecraft.world.item.Item item) {
        var bag = maid.getAvailableBackpackInv();
        int count = 0;
        for (int slot = 0; slot < bag.getSlots(); slot++) {
            var stack = bag.getStackInSlot(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private void fishingWorker(EntityChair... chairs) {
        helper.assertTrue(maids.stream().anyMatch(maid -> maid.getTask() instanceof TaskFishing
                        && java.util.Arrays.asList(chairs).contains(maid.getVehicle()) && maid.getMainHandItem().is(Items.FISHING_ROD)
                        && maid.fishing != null && maid.fishing.getMaidOwner() == maid),
                "Waiting for a worker with the original task, chair, mainhand rod and native hook");
    }

    private void assertFishingRestored(EntityChair chair) {
        helper.assertTrue(chair.getPassengers().isEmpty() && maids.stream().allMatch(maid ->
                        maid.getTask() == TaskManager.getIdleTask() && maid.getVehicle() == null && maid.fishing == null
                        && !maid.isInLiquid()
                        && maid.getMainHandItem().is(Items.WOODEN_SHOVEL)
                        && maid.getAvailableBackpackInv().getStackInSlot(1).is(Items.FISHING_ROD)),
                "All workers must dismount and restore their previous task and equipment");
    }

    private Wolf spawnWolf(BlockPos feet, UUID wolfOwner) {
        var wolf = new Wolf(EntityType.WOLF, level);
        wolf.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
        wolf.setNoAi(true);
        wolf.setOnGround(true);
        wolf.setTame(true, false);
        wolf.setOwnerUUID(wolfOwner);
        wolf.setOrderedToSit(true);
        helper.assertTrue(level.addFreshEntity(wolf), "The real wolf must join the test world");
        return wolf;
    }

    void startCargo() throws IOException {
        helper.startSequence().thenIdle(5).thenWaitUntil(this::contactsReady)
                .thenExecute(this::createGroup).thenExecute(() -> {
            for (int slot = 0; slot < owner.getInventory().items.size(); slot++) {
                owner.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }
            delegate("【不限感知】带回小麦 x10");
        }).thenWaitUntil(this::loadPartialCargo).thenIdle(30).thenExecute(this::replaceCargoAssignment)
                .thenWaitUntil(() -> helper.assertTrue(GroupTeamLedger.get(level.getServer()).order(group).work.values()
                        .stream().anyMatch(assignment -> assignment.worker().entity().equals(carrier.getUUID())
                            && assignment.item().equals("minecraft:spruce_log")), "Waiting for the same maid to change roles"))
                .thenExecute(() -> delegate("【不限感知】调整 小麦 x10"))
                .thenWaitUntil(this::checkPendingCargo).thenExecute(() -> {
                    owner.setPos(origin.getX() + 6.5, origin.getY(), origin.getZ() + .5);
                    owner.getInventory().setItem(0, ItemStack.EMPTY);
                }).thenWaitUntil(this::cargoDelivered).thenWaitUntil(this::reported).thenIdle(40)
                .thenExecute(() -> {
                    cargoDelivered();
                    cleanup();
                }).thenSucceed();
    }

    void startPartial() throws IOException {
        helper.startSequence().thenIdle(5)
                .thenWaitUntil(this::contactsReady).thenExecute(this::createGroup)
                .thenExecute(() -> delegate("【不限感知】80分钟：带回小麦 x10"))
                .thenWaitUntil(this::loadPartialCargo)
                .thenExecute(() -> owner.setPos(carrier.getX() + 1, carrier.getY(), carrier.getZ()))
                .thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue(order.remaining("minecraft:wheat") == 6 && wheat(carrier) == 7
                                    && owner.getInventory().countItem(Items.WHEAT) == 4
                                    && order.duration == 96000 && order.terminal.isEmpty(),
                            "Only four net new wheat should move and the six-wheat remainder must stay active");
                }).thenExecute(this::reloadLargePartialOrder).thenIdle(20).thenExecute(() -> {
                    helper.assertTrue(owner.getInventory().countItem(Items.WHEAT) == 4,
                            "Repeated settlement must leave the original seven wheat in the maid's backpack");
                    carrier.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.WHEAT, 13));
                    owner.setPos(carrier.getX() + 1, carrier.getY(), carrier.getZ());
                }).thenWaitUntil(() -> {
                    var order = GroupTeamLedger.get(level.getServer()).order(group);
                    helper.assertTrue("completed".equals(order.terminal) && wheat(carrier) == 7
                                    && owner.getInventory().countItem(Items.WHEAT) == 10
                                    && order.audit.stream().filter(row -> row.request().equals("delivery")).count() == 2,
                            "The second physical batch must deliver exactly the remaining six wheat");
                }).thenWaitUntil(this::reported).thenExecute(this::cleanup).thenSucceed();
    }

    private void reloadLargePartialOrder() {
        var server = level.getServer();
        var ledger = GroupTeamLedger.get(server);
        var original = ledger.order(group);
        var audit = new GroupTeamDelegation.Audit(level.getGameTime(), carrier.getUUID(), "fixture",
                "large_order", null, null, null, "村庄订单协作交付记录".repeat(10_000));
        original.record(audit);
        var tag = ledger.save(new CompoundTag(), level.registryAccess());
        try {
            var bytes = new ByteArrayOutputStream();
            NbtIo.writeCompressed(tag, bytes);
            var binary = NbtIo.readCompressed(new ByteArrayInputStream(bytes.toByteArray()),
                    NbtAccounter.create(8L * 1024 * 1024));
            var rows = binary.getList("orders", Tag.TAG_COMPOUND);
            helper.assertTrue(rows.stream().anyMatch(row -> row instanceof CompoundTag envelope
                            && group.equals(envelope.getUUID("group")) && envelope.getByteArray("utf8").length > 200_000),
                    "The physical partial delivery must survive a binary NBT row larger than 200 KB");
            var reopened = GroupTeamLedger.load(binary, level.registryAccess());
            var order = reopened.order(group);
            helper.assertTrue(order != null && order.id.equals(original.id) && order.owner.equals(owner.getUUID())
                            && order.roster.equals(original.roster) && order.audit.equals(original.audit)
                            && order.audit.contains(audit) && order.cargo.equals(original.cargo)
                            && order.work.equals(original.work) && order.remaining("minecraft:wheat") == 6
                            && order.delivered.get("minecraft:wheat") == 4,
                    "Reload must preserve actual partial delivery credit, source identities and outstanding work");
            server.overworld().getDataStorage().set("huhutalk_team_delegations", reopened);
        } catch (IOException failure) {
            helper.fail("Could not reload partial physical delivery from binary NBT: " + failure);
        }
    }

    private List<Actor> members() {
        return maids.stream().map(maid ->
                Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)))).toList();
    }

    void contactsReady() {
        try {
            var reply = GroupChatService.handleRequest(owner, new Request(UUID.randomUUID(), Action.CONTACTS,
                    null, 0, "", List.of()));
            helper.assertTrue(reply.status() == Status.OK && members().stream().allMatch(member ->
                            reply.candidates().stream().anyMatch(candidate -> candidate.actor().equals(member)
                                    && owner.getUUID().equals(candidate.owner()))),
                    "Waiting for the three joined owner's eligible watch contacts: " + reply.status());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    void createGroup() {
        try {
            var reply = GroupChatService.handleRequest(owner, new Request(UUID.randomUUID(), Action.CREATE, null,
                    0, "Team work", members()));
            helper.assertTrue(reply.status() == Status.OK && !reply.groups().isEmpty(),
                    "Could not create the three-person cargo team: " + reply);
            group = reply.groups().getFirst().id();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void delegate() {
        delegate("【不限感知】带回橡木原木 x1、spruce_log x1、minecraft:birch_log ×1");
    }

    void delegate(String commission) {
        helper.assertTrue(send(commission) == Status.OK
                        && GroupTeamLedger.get(level.getServer()).order(group) != null,
                "Authenticated group send must install a parent delegation");
    }

    private Status send(String commission) {
        try {
            var reply = GroupChatService.handleRequest(owner, new Request(UUID.randomUUID(), Action.SEND, group, 0,
                    commission, List.of()));
            return reply.status();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void loadPartialCargo() {
        var order = GroupTeamLedger.get(level.getServer()).order(group);
        helper.assertTrue(order.work.size() == 1, "Waiting for a real wheat assignment");
        var assignment = order.work.values().iterator().next();
        originalGoal = assignment.goal();
        carrier = maids.stream().filter(maid -> maid.getUUID().equals(assignment.worker().entity())).findFirst().orElseThrow();
        maids.stream().filter(maid -> maid != carrier).forEach(maid -> maid.setOrderedToSit(true));
        carrier.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.WHEAT, 11));
    }

    private void replaceCargoAssignment() {
        var order = GroupTeamLedger.get(level.getServer()).order(group);
        helper.assertTrue(order.cargo.get(carrier.getUUID()).get("minecraft:wheat") == 4
                        && order.remaining("minecraft:wheat") == 10,
                "Four net wheat and seven pre-existing wheat must leave the order pending");
        carrier.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.WHEAT, 23));
        delegate("【不限感知】调整 云杉原木 x1");
    }

    private void checkPendingCargo() {
        var ledger = GroupTeamLedger.get(level.getServer());
        var order = ledger.order(group);
        var replacement = order.work.get(carrier.getUUID());
        helper.assertTrue(replacement != null && replacement.item().equals("minecraft:wheat")
                        && !replacement.goal().equals(originalGoal),
                "Waiting for the carrier to take the new delivery assignment");
        helper.assertTrue(order.remaining("minecraft:wheat") == 10 && wheat(carrier) == 23,
                "A full recipient inventory must preserve every wheat");
        var reopened = GroupTeamLedger.load(ledger.save(new CompoundTag(), level.registryAccess()), level.registryAccess())
                .order(group);
        helper.assertTrue(reopened.startingStock.get(carrier.getUUID()).get("minecraft:wheat") == 7
                        && reopened.cargo(replacement.worker(), "minecraft:wheat") == 16
                        && reopened.work.get(carrier.getUUID()).goal().equals(replacement.goal()),
                "The world ledger must save the original inventory, remaining cargo and current assignment");
    }

    private void cargoDelivered() {
        var order = GroupTeamLedger.get(level.getServer()).order(group);
        helper.assertTrue(order.terminal.equals("completed"), "Waiting for physical wheat delivery");
        helper.assertTrue(owner.getInventory().countItem(Items.WHEAT) == 10 && wheat(carrier) == 13
                        && order.delivered.get("minecraft:wheat") == 10,
                "The owner receives exactly ten wheat and the carrier keeps starting stock and surplus");
        var receipts = order.audit.stream().filter(row -> row.phase().equals("native_receipt")
                && row.request().equals("delivery")).toList();
        helper.assertTrue(receipts.size() == 1, "Exactly one physical receipt must survive repeated polls");
        var receipt = com.google.gson.JsonParser.parseString(receipts.getFirst().detail()).getAsJsonObject();
        helper.assertTrue(receipt.get("distance_squared").getAsDouble() <= 9
                        && receipt.get("owner_feet").getAsLong() == owner.blockPosition().asLong(),
                "Delivery must happen beside the owner's changed position");
        var ledger = GroupTeamLedger.get(level.getServer());
        var reopened = GroupTeamLedger.load(ledger.save(new CompoundTag(), level.registryAccess()), level.registryAccess())
                .order(group);
        helper.assertTrue(reopened.delivered.get("minecraft:wheat") == 10 && reopened.work.isEmpty(),
                "The saved completed order must retain the credit without a live delivery lease");
    }

    private static int wheat(EntityMaid maid) {
        return maid.getAvailableBackpackInv().getStackInSlot(1).getCount();
    }

    private void delivered() {
        var order = GroupTeamLedger.get(level.getServer()).order(group);
        concurrent |= order.work.size() == 3;
        if (!order.terminal.equals("completed")) {
            var workers = maids.stream().map(maid -> maid.getUUID() + " feet=" + maid.blockPosition().toShortString()
                    + " logs=" + logBaseline.keySet().stream()
                        .map(log -> log + " x" + backpackCount(maid, log)).toList()).toList();
            helper.fail("Waiting for three physical handoffs. Delivered=" + order.delivered
                    + " owner=" + owner.blockPosition().toShortString() + " workers=" + workers);
        }
        helper.assertTrue(concurrent, "Three independent worker leases must have overlapped");
        helper.assertTrue(targets.stream().allMatch(level::isEmptyBlock), "The actual world logs must have been harvested");
        for (var entry : logBaseline.entrySet()) {
            helper.assertTrue(owner.getInventory().countItem(entry.getKey()) - entry.getValue() == 1,
                    "Exactly one net log of each species must reach the player");
        }
        helper.assertTrue(order.work.isEmpty() && maids.stream().allMatch(
                maid -> maid.getTask() == TaskManager.getIdleTask() && !maid.isOrderedToSit()),
                "All three workers must release their leases and restore their tasks");
    }

    private void reported() {
        var order = GroupTeamLedger.get(level.getServer()).order(group);
        helper.assertTrue(order.announced, "Waiting for the maid's group receipt");
        try {
            var player = Actor.player(owner.getUUID());
            var page = GroupChatService.store(level.getServer()).history(group, player, null, 0);
            boolean receipt = page.messages().stream().anyMatch(message -> message.sender().kind() == Kind.MAID
                    && "message.huhutalk.team.completed".equals(SystemText.render(message.text(), (key, args) -> key)));
            helper.assertTrue(receipt, "The finished order must appear in normal group history");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    void cleanup() {
        maids.forEach(EntityMaid::discard);
        if (group != null) {
            var order = GroupTeamLedger.get(level.getServer()).order(group);
            if (order != null) {
                String prefix = "team/" + order.id + "/";
                level.getEntitiesOfClass(ItemEntity.class, new AABB(origin).inflate(14, 5, 10),
                        drop -> drop.getPersistentData().getCompound("huhutalk_order_fishing_drop")
                                .getString("goal").startsWith(prefix)).forEach(ItemEntity::discard);
            }
        }
        connection.close();
        level.setChunkForced(origin.getX() >> 4, origin.getZ() >> 4, false);
        try {
            policy.setWorld(priorPolicy);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
