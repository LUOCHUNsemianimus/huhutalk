package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.common.hash.Hashing;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.agent.ProbeOwner;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupVideoPayloads;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static com.huhutalk.core.social.GroupTeamTrial.checked;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class GroupVideoMilestoneGameTest {
    private static final String OAK = "minecraft:oak_log";
    private static final String SPRUCE = "minecraft:spruce_log";
    private static final String TOPIC = "收工后我们用落叶拼一只狐狸。";
    private static final String QUESTION = " 请用中文说说你负责的原木和进度。";
    private static final String FOLLOW_UP = "收工后可以试试我们聊过的落叶狐狸。";

    @GameTest(template = "workflow_empty", batch = "group_video_milestone", timeoutTicks = 5000)
    public static void distinctAcquisitionsAllowSpeechThenSilence(GameTestHelper helper) throws Exception {
        new Trial(helper).start();
    }

    private record Source(String item, String goal, Actor worker, BlockPos feet, BlockPos root, int before) {}
    private record Packet(int turn, UUID maid, int index, String hash, String payloadHash) {}

    private static final class Trial {
        final GameTestHelper helper;
        final ServerLevel level;
        final GroupTeamTrial scene;
        final GroupConversationModelFixture model;
        final ProbeOwner.Connected joined;
        final ProbeOwner.Connected waiting;
        final Map<UUID, List<Packet>> packets = new LinkedHashMap<>();
        final Map<String, Object> evidence = new LinkedHashMap<>();
        final String marker = "KITE-" + UUID.randomUUID();
        final BlockPos origin = new BlockPos(832536, 234, 832024);
        UUID call;
        UUID orderId;
        Message historyTopic;
        Source oak;
        Source spruce;
        long defaultOffTick = -1;
        long firstSpeechAt;
        long silentAt;
        long autonomousBefore;

        Trial(GameTestHelper helper) throws IOException, ReflectiveOperationException {
            this.helper = helper;
            level = helper.getLevel();
            scene = new GroupTeamTrial(helper, false, origin);
            joined = ProbeOwner.connectWithoutWorldJoin(level, origin);
            waiting = ProbeOwner.connectWithoutWorldJoin(level, origin);
            model = new GroupConversationModelFixture(Trial::answer);
            scene.conversationCleanup(model, joined, waiting);
            model.installTts(level.getServer());
            for (var target : scene.targets) level.setBlockAndUpdate(target, Blocks.AIR.defaultBlockState());
            for (int i = 0; i < scene.maids.size(); i++) {
                var maid = scene.maids.get(i);
                maid.setCustomName(Component.literal("小工" + (i + 1)));
                model.configure(maid);
                maid.getAiChatManager().chatLanguage = "zh_cn";
            }
            for (var connection : List.of(scene.connection, joined, waiting)) {
                packets.put(connection.player().getUUID(), new ArrayList<>());
            }
        }

        void start() {
            helper.startSequence().thenIdle(5).thenWaitUntil(scene::contactsReady).thenExecute(this::prepare)
                    .thenWaitUntil(this::privateArchived).thenExecute(this::open)
                    .thenWaitUntil(() -> helper.assertTrue(order().work.size() == 3, "Waiting for three real work leases"))
                    .thenExecute(this::askProgress).thenWaitUntil(() -> awaitSpeech(1))
                    .thenExecute(() -> oak = plant(OAK)).thenWaitUntil(this::defaultOff)
                    .thenExecute(this::enableScheduling).thenWaitUntil(() -> awaitSpeech(3))
                    .thenExecute(() -> {
                        verifyMilestone(0, oak, FOLLOW_UP);
                        firstSpeechAt = System.nanoTime();
                    }).thenWaitUntil(() -> waitUntil(firstSpeechAt, 21_000))
                    .thenExecute(() -> spruce = plant(SPRUCE)).thenWaitUntil(() -> awaitSpeech(4))
                    .thenWaitUntil(this::verifySilence).thenExecute(this::saveEvidence).thenSucceed();
        }

        private void prepare() {
            scene.createGroup();
            scene.invite(joined.player());
            scene.invite(waiting.player());
            for (var maid : scene.maids) {
                MaidChatHandler.handlePhoneTextChat(scene.owner, actor(maid).id().toString(),
                        "我们私聊确认的落叶狐狸暗号是 " + marker, false, false);
            }
        }

        private void privateArchived() {
            for (var maid : scene.maids) {
                var member = scene.currentGroup().member(actor(maid));
                helper.assertTrue(ArchiveService.query(level.getServer(), scene.owner.getUUID(), actor(maid).id().toString(),
                        0, 5, null, marker).totalMatching() > 0 && !MaidGroupChatMembers.busy(level.getServer(), member, maid),
                        "Waiting for real private history and the private model to settle");
            }
        }

        private void open() {
            GroupVideoService.handle(scene.owner, new GroupVideoPayloads.Request(GroupVideoPayloads.Action.OPEN,
                    scene.group, null, 0));
            var invited = drain(joined);
            helper.assertTrue(invited != null && invited.status() == GroupVideoPayloads.Status.INVITED,
                    "The peer must receive the production invitation");
            call = invited.call();
            scene.video(joined.player(), call, GroupVideoPayloads.Action.JOIN, null);
            for (var maid : scene.maids) scene.video(scene.owner, call, GroupVideoPayloads.Action.JOIN_MAID, actor(maid).id());
            var roster = drain(joined);
            helper.assertTrue(roster != null && roster.status() == GroupVideoPayloads.Status.JOINED
                    && roster.members().size() == 5, "Expected two joined players and three real maids");
            evidence.put("joinedRoster", roster.members());
            var unjoined = drain(waiting);
            helper.assertTrue(unjoined != null && unjoined.status() == GroupVideoPayloads.Status.INVITED,
                    "The third group member must stay outside the call");
            scene.ask(new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.SEND,
                    scene.group, 0, TOPIC, List.of()));
            var history = checked(() -> GroupChatService.handleRequest(joined.player(), new GroupChatPayloads.Request(
                    UUID.randomUUID(), GroupChatPayloads.Action.HISTORY, scene.group, 0, "", List.of())));
            helper.assertTrue(history.status() == GroupChatPayloads.Status.OK, "Joined player could not read group history");
            historyTopic = history.messages().stream().filter(message -> message.text().equals(TOPIC)).findFirst().orElseThrow();
            scene.delegate("【不限感知】20分钟：带回橡木原木 x24、spruce_log x24、minecraft:birch_log ×24");
            orderId = order().id;
            autonomousBefore = autCalls();
        }

        private void askProgress() {
            var assignment = assignment(OAK);
            var member = scene.currentGroup().member(Actor.maid(assignment.worker().stableId()));
            GroupVideoService.transcript(scene.owner, new GroupVideoPayloads.Transcript(call,
                    GroupChat.mentionText(member) + QUESTION));
        }

        private static String answer(JsonObject input) {
            if (input.has("reportedMilestone")) {
                var acquired = input.getAsJsonObject("reportedMilestone").getAsJsonObject("acquired");
                if (input.get("followUp").getAsBoolean()) return acquired.has(OAK) ? FOLLOW_UP : "<END>";
                return acquired.has(OAK) ? "我刚采到了橡木原木。" : "我刚采到了云杉原木。";
            }
            if (input.has("participants") && input.get("request").getAsString().contains(QUESTION.strip())) {
                return "我负责采橡木原木，正在采集。";
            }
            return input.has("group") ? "<END>" : null;
        }

        private Source plant(String item) {
            var assignment = assignment(item);
            var maid = scene.maids.stream().filter(candidate -> candidate.getUUID().equals(assignment.worker().entity()))
                    .findFirst().orElseThrow();
            var feet = maid.blockPosition();
            var root = BlockPos.betweenClosedStream(origin.offset(-4, 0, -4), origin.offset(6, 0, 4))
                    .filter(pos -> pos.distSqr(feet) >= 4)
                    .filter(pos -> java.util.stream.IntStream.rangeClosed(0, 3).allMatch(y -> level.isEmptyBlock(pos.above(y))))
                    .map(BlockPos::immutable).min(Comparator.comparingDouble(feet::distSqr)).orElseThrow();
            int before = stock(Actor.maid(assignment.worker().stableId()), item);
            helper.assertTrue(root.distSqr(feet) <= 36 && before == 0, "Expected a nearby unreleased tree for " + item);
            level.setBlockAndUpdate(root.below(), Blocks.DIRT.defaultBlockState());
            for (int y = 0; y < 3; y++) {
                level.setBlockAndUpdate(root.above(y), (item.equals(OAK) ? Blocks.OAK_LOG : Blocks.SPRUCE_LOG).defaultBlockState());
            }
            var leaves = item.equals(OAK) ? Blocks.OAK_LEAVES : Blocks.SPRUCE_LEAVES;
            level.setBlockAndUpdate(root.above(3), leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false));
            return new Source(item, assignment.goal(), actor(maid), feet, root, before);
        }

        private int stock(Actor worker, String item) {
            var group = scene.currentGroup();
            var member = group.member(worker);
            var maid = MaidGroupChatMembers.find(level.getServer(), member);
            var task = checked(() -> GroupTaskSnapshot.read(level.getServer(), group, member, maid, group.members()));
            helper.assertTrue(task != null, "The worker has no verified active lease for " + item);
            return task.acquiredInStock(item);
        }

        private void defaultOff() {
            collectPackets();
            helper.assertTrue(milestoneTurns().isEmpty() && autCalls() == autonomousBefore,
                    "Default-off scheduling produced an autonomous request");
            int acquired = stock(oak.worker(), OAK);
            helper.assertTrue(acquired > oak.before(), "Waiting for native oak harvest while scheduling is off");
            if (defaultOffTick < 0) defaultOffTick = level.getGameTime();
            helper.assertTrue(level.getGameTime() - defaultOffTick >= 40, "Observing default-off scheduling");
            evidence.put("defaultOff", Map.of("oak", acquired, "autonomousReservations", autCalls(), "observedTicks", 40));
        }

        private void enableScheduling() {
            scene.ask(new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.UPDATE_SCHEDULING,
                    scene.group, 0, "", List.of(), new GroupChat.Scheduling(false, 2, 2),
                    new GroupChat.Scheduling(true, 2, 2)));
        }

        private void verifyMilestone(int index, Source source, String output) {
            var turns = milestoneTurns();
            var report = turns.get(index);
            var reply = turns.get(index + 1);
            var receipt = report.context().getAsJsonObject("reportedMilestone");
            int acquired = stock(source.worker(), source.item());
            helper.assertTrue(receipt.equals(reply.context().get("reportedMilestone"))
                            && !report.context().get("followUp").getAsBoolean() && reply.context().get("followUp").getAsBoolean()
                            && !report.context().get("speaker").equals(reply.context().get("speaker"))
                            && report.context().get("speaker").getAsString().equals(scene.currentGroup().member(source.worker()).name())
                            && receipt.getAsJsonObject("acquired").get(source.item()).getAsInt() <= acquired - source.before()
                            && receipt.getAsJsonObject("acquired").get(source.item()).getAsInt() > 0
                            && level.isEmptyBlock(source.root()) && order().id.equals(orderId)
                            && order().terminal.isEmpty() && GroupTeamDelegation.milestone(order()).delivered().isEmpty()
                            && scene.owner.getInventory().countItem(Items.OAK_LOG) == 0
                            && scene.owner.getInventory().countItem(Items.SPRUCE_LOG) == 0,
                    "Expected new native stock before any physical delivery for " + source.item());
            var context = reply.context().getAsJsonObject("context");
            var work = context.getAsJsonObject("recentWork");
            helper.assertTrue(reply.output().equals(output) && !reply.context().has("authorizedPrivateExcerpt")
                            && !reply.context().toString().contains(marker)
                            && "AGENT".equals(work.get("source").getAsString())
                            && work.get("lastAt").getAsLong() > work.get("firstAt").getAsLong()
                            && context.getAsJsonArray("groupHistory").asList().stream().map(row -> row.getAsJsonObject())
                            .anyMatch(row -> row.get("sequence").getAsLong() == historyTopic.sequence()
                                    && row.get("timestampMillis").getAsLong() == historyTopic.timestampMillis()
                                    && row.get("text").getAsString().equals(historyTopic.text())),
                    "Follow-up must see dated allowed topics without the archived private marker");
            evidence.put(source.item(), Map.of("source", source, "verifiedStock", acquired, "report", report, "followUp", reply));
        }

        private void verifySilence() {
            awaitSpeech(4);
            var turns = milestoneTurns();
            helper.assertTrue(turns.size() <= 4, "Duplicate milestone model request");
            var receipts = receipts();
            boolean settled = receipts.stream().anyMatch(row -> "group_video_silent".equals(row.get("result").getAsString()));
            helper.assertTrue(turns.size() == 4 && settled, "Waiting for production settlement of <END>: " + model.diagnostics());
            if (silentAt == 0) silentAt = System.nanoTime();
            waitUntil(silentAt, 2000);
            verifyMilestone(2, spruce, "<END>");
            helper.assertTrue(!turns.getFirst().context().getAsJsonObject("reportedMilestone").get("receipt")
                            .equals(turns.get(2).context().getAsJsonObject("reportedMilestone").get("receipt"))
                            && autCalls() - autonomousBefore == 4,
                    "Two different milestones must use exactly four autonomous reservations");
            var spoken = List.of(model.turns().stream().filter(turn -> turn.context().has("participants")
                    && turn.context().get("request").getAsString().contains(QUESTION.strip())).findFirst().orElseThrow(),
                    turns.get(0), turns.get(1), turns.get(2));
            var texts = spoken.stream().map(GroupConversationModelFixture.Turn::output).toList();
            helper.assertTrue(model.synthesis().equals(texts), "Unexpected TTS request after the second report");
            var expectedAudio = new ArrayList<Packet>();
            for (int i = 0; i < spoken.size(); i++) {
                String speaker = spoken.get(i).context().get("speaker").getAsString();
                var maid = scene.currentGroup().members().stream().filter(member -> member.name().equals(speaker))
                        .findFirst().orElseThrow().actor().id();
                String hash = Hashing.sha256().hashBytes(GroupConversationModelFixture.audio(i + 1)).toString();
                expectedAudio.add(new Packet(i + 1, maid, 0, hash, hash));
            }
            helper.assertTrue(packets.get(scene.owner.getUUID()).equals(expectedAudio)
                            && packets.get(joined.player().getUUID()).equals(expectedAudio)
                            && packets.get(waiting.player().getUUID()).isEmpty(),
                    "Only joined players may receive the exact ordered speech packets");
            evidence.put("liveQuestion", spoken.getFirst());
            evidence.put("groupHistoryTopic", historyTopic);
            evidence.put("privateArchiveVerifiedFor", scene.maids.stream().map(Trial::actor).toList());
            evidence.put("speechPackets", packets);
            evidence.put("synthesisTexts", texts);
            evidence.put("autonomousReservations", autCalls() - autonomousBefore);
            evidence.put("policyReceipts", receipts);
            evidence.put("silentWindowMillis", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - silentAt));
        }

        private List<JsonObject> receipts() {
            var file = level.getServer().getWorldPath(LevelResource.ROOT).resolve("huhutalk_social/policy.json");
            var rows = checked(() -> JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("requests"));
            return rows.asMap().values().stream().map(row -> row.getAsJsonObject())
                    .filter(row -> scene.group.toString().equals(row.get("reference").getAsString()))
                    .sorted(Comparator.comparingLong(row -> row.get("startedAt").getAsLong())).toList();
        }

        private void saveEvidence() {
            evidence.put("order", GroupTeamDelegation.teamStatus(scene.owner, scene.group));
            evidence.put("materialReceipt", GroupTeamDelegation.milestone(order()));
            evidence.put("execution", "dedicated-server embedded packet receivers");
            evidence.put("thread", Thread.currentThread().getName());
            var fixtureResults = FMLPaths.GAMEDIR.get().resolveSibling("results");
            var results = Files.isDirectory(fixtureResults) ? fixtureResults : level.getServer().getWorldPath(LevelResource.ROOT);
            checked(() -> Files.writeString(results.resolve("group-video-milestone-receipts.json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(evidence)));
            com.huhutalk.HuhuTalk.LOGGER.info("group-video-milestone evidence={}", new GsonBuilder().create().toJson(evidence));
        }

        private void awaitSpeech(int count) {
            collectPackets();
            var ownerPackets = packets.get(scene.owner.getUUID());
            var joinedPackets = packets.get(joined.player().getUUID());
            helper.assertTrue(ownerPackets.size() <= count && joinedPackets.size() <= count
                            && packets.get(waiting.player().getUUID()).isEmpty() && model.synthesis().size() <= count,
                    "Unexpected synthesis or speech packet");
            helper.assertTrue(ownerPackets.size() == count && joinedPackets.size() == count,
                    "Waiting for " + count + " real speech packets: " + model.diagnostics() + ", TTS=" + model.synthesis());
        }

        private void collectPackets() {
            drain(scene.connection);
            drain(joined);
            drain(waiting);
            // The dedicated GameTest host advances ticks faster than the wall-clock voice cooldown.
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
        }

        private GroupVideoPayloads.Snapshot drain(ProbeOwner.Connected receiver) {
            GroupVideoPayloads.Snapshot latest = null;
            receiver.channel().runPendingTasks();
            for (Object packet; (packet = receiver.channel().readOutbound()) != null;) {
                try {
                    if (!(packet instanceof ClientboundCustomPayloadPacket wrapper)) continue;
                    if (wrapper.payload() instanceof GroupVideoPayloads.Snapshot snapshot && scene.group.equals(snapshot.group())) latest = snapshot;
                    if (wrapper.payload() instanceof GroupVideoPayloads.Speech speech && speech.call().equals(call)) {
                        packets.get(receiver.player().getUUID()).add(new Packet(speech.turn(), speech.maid(), speech.index(),
                                speech.ref().contentHash(), Hashing.sha256().hashBytes(speech.data()).toString()));
                    }
                } finally {
                    ReferenceCountUtil.release(packet);
                }
            }
            return latest;
        }

        private void waitUntil(long started, long millis) {
            collectPackets();
            helper.assertTrue(System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(millis),
                    "Waiting for " + millis + " ms of real time");
        }

        private List<GroupConversationModelFixture.Turn> milestoneTurns() {
            return model.turns().stream().filter(turn -> turn.context().has("reportedMilestone")).toList();
        }

        private long autCalls() {
            return scene.policy.usedToday(SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY, System.currentTimeMillis());
        }

        private GroupTeamLedger.Order order() { return GroupTeamLedger.get(level.getServer()).order(scene.group); }

        private GroupTeamLedger.Assignment assignment(String item) {
            return order().work.values().stream().filter(work -> work.item().equals(item)).findFirst().orElseThrow();
        }

        private static Actor actor(EntityMaid maid) {
            return Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
        }
    }
}
