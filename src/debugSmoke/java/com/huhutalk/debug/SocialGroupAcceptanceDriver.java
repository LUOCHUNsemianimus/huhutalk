package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialGroupAcceptanceDriver {
    private static final String PROFILE = "social-group";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String PUBLIC_FACT = "试验田记录：东边小麦只浇了靠水渠的右半边，左半边留作对照。";
    private static final String QUESTION = "@酒狐 今天东边小麦哪半边浇过水？请结合试验田记录，可以请禾苗补充灌溉记录。";
    private static final String PRIVATE_CANARY = "CANARY_GROUP_PRIVATE_825";
    private static final String OBSERVER = "huhutalk_social_group_acceptance";
    private static final Scheduling BASE_SCHEDULING = new Scheduling(false, 0, 2);
    private static final Scheduling PLAYER_SCHEDULING = new Scheduling(false, 2, 2);
    private static final Scheduling OPENING_SCHEDULING = new Scheduling(true, 0, 2);
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final List<String> CHECKS = List.of("group-transport", "group-transcript", "group-selection", "group-budget");
    private static final ConcurrentLinkedQueue<Response> CLIENT_RECEIPTS = new ConcurrentLinkedQueue<>();
    private static volatile Request outbound;
    private static volatile boolean stopClient;
    private static boolean done;
    private static Run run;

    private SocialGroupAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onJoin(EntityJoinLevelEvent event) {
        if (!enabled() || !(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof EntityMaid maid)) return;
        var server = level.getServer();
        if (!server.isDedicatedServer() && world(server).equals(expectedWorld())
                && (run == null || (maid != run.wineFox && maid != run.seedling))) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onClient(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (stopClient) {
            mc.stop();
            return;
        }
        var listener = mc.getConnection();
        if (listener == null || mc.player == null) return;
        var channel = listener.getConnection().channel();
        if (channel.pipeline().get(OBSERVER) == null) {
            channel.pipeline().addBefore("packet_handler", OBSERVER, new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object data) throws Exception {
                    if (data instanceof ClientboundCustomPayloadPacket wrapper
                            && wrapper.payload() instanceof Response response) CLIENT_RECEIPTS.add(response);
                    super.channelRead(ctx, data);
                }
            });
        }
        Request request = outbound;
        if (request != null) {
            var payload = request.payload();
            if (NetworkRegistry.hasChannel(listener, payload.type().id())) {
                outbound = null;
                PacketDistributor.sendToServer(payload);
            }
        }
    }

    @SubscribeEvent
    public static void onServer(ServerTickEvent.Pre event) {
        var server = event.getServer();
        if (!enabled() || done || server.isDedicatedServer() || !world(server).equals(expectedWorld())) return;
        if (server.getPlayerList().getPlayers().size() != 1 || server.getTickCount() % 5 != 0) return;
        try {
            if (run == null) run = new Run(server, server.getPlayerList().getPlayers().getFirst());
            run.tick();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            String code = failure instanceof FixtureFailure ? failure.getMessage() : failure.getClass().getSimpleName();
            try {
                if (run == null) report(Map.of(), code);
                else run.finish(code);
            } catch (IOException | RuntimeException evidenceFailure) {
                HuhuTalk.LOGGER.error("Could not save group evidence ({})", evidenceFailure.getClass().getSimpleName());
            } finally {
                done = true;
                stopClient = true;
            }
        }
    }

    private enum Phase { SETUP, CREATE_PLAYER_GROUP, PUBLIC_SEED, PLAYER_SETTINGS, PLAYER_TURNS, PLAYER_HISTORY,
        UNREACHABLE_TURN, ORDINARY_TURN,
        CREATE_OPENING_GROUP, OPENING_COOLDOWN, OPENING_SETTINGS, OPENING_TURN, OPENING_HISTORY }

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer owner;
        final Path root;
        final SocialPolicyStore policy;
        final Map<String, Boolean> checks = new LinkedHashMap<>();
        final Map<UUID, Response> clientReplies = new LinkedHashMap<>();
        final List<Response> clientPushes = new ArrayList<>();
        final List<Response> peerPushes = new ArrayList<>();
        final Map<String, Object> transport = new LinkedHashMap<>();
        final Map<String, Object> transcripts = new LinkedHashMap<>();
        final Map<String, Object> budget = new LinkedHashMap<>();
        List<JsonObject> trace = List.of();
        Phase phase;
        long deadline;
        UUID waitRequest;
        ControlledPlayer peer;
        EntityMaid wineFox;
        EntityMaid seedling;
        Actor wineFoxActor;
        Actor seedlingActor;
        Group playerGroup;
        Group openingGroup;
        long openingEarliest;
        int playerBudgetUsed;
        boolean openingAttempted;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            this.server = server;
            this.owner = owner;
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && owner.serverLevel() == server.overworld(),
                    "isolated_world_mismatch");
            policy = SpaceService.socialPolicy(server);
            moveTo(Phase.SETUP, 30);
        }

        void tick() throws IOException, ReflectiveOperationException {
            require(System.nanoTime() < deadline, "timeout_" + phase.name().toLowerCase(java.util.Locale.ROOT));
            drainClient();
            if (peer != null) peer.drain();
            updateTrace();
            switch (phase) {
                case SETUP -> setup();
                case CREATE_PLAYER_GROUP -> {
                    var answer = takeClient();
                    if (answer == null) return;
                    playerGroup = addPeerMaid(answer);
                    var seeded = peer.ask(request(Action.SEND, playerGroup.id(), PUBLIC_FACT, List.of()));
                    require(ok(seeded) && seeded.messages().size() == 1
                            && seeded.messages().getFirst().sender().equals(Actor.player(peer.player.getUUID())),
                            "public_seed_transport");
                    transport.put("controlledPublicSeed", seeded.messages().getFirst());
                    moveTo(Phase.PUBLIC_SEED, 15);
                }
                case PUBLIC_SEED -> {
                    if (stops(playerGroup).isEmpty()) return;
                    require(events(playerGroup, "provider_submitted").isEmpty(), "disabled_seed_called_provider");
                    var memberRead = peer.ask(request(Action.SCHEDULING, playerGroup.id(), "", List.of()));
                    var memberWrite = peer.ask(updateScheduling(playerGroup, BASE_SCHEDULING, OPENING_SCHEDULING));
                    require(ok(memberRead) && BASE_SCHEDULING.equals(memberRead.scheduling())
                            && memberWrite.status() == Status.DENIED, "group_settings_member_permission");
                    transport.put("memberSchedulingRead", memberRead.scheduling());
                    transport.put("memberSchedulingWrite", memberWrite.status());
                    sendClient(updateScheduling(playerGroup, BASE_SCHEDULING, PLAYER_SCHEDULING));
                    moveTo(Phase.PLAYER_SETTINGS, 20);
                }
                case PLAYER_SETTINGS -> {
                    var answer = takeClient();
                    if (answer == null) return;
                    require(ok(answer) && PLAYER_SCHEDULING.equals(answer.scheduling()), "player_rounds_save_failed");
                    transport.put("creatorPlayerScheduling", answer.scheduling());
                    sendClient(new Request(UUID.randomUUID(), Action.SEND_MENTIONS, playerGroup.id(), 0,
                            QUESTION, List.of(), null, null, List.of(new Mention(wineFoxActor, 0))));
                    moveTo(Phase.PLAYER_TURNS, 145);
                }
                case PLAYER_TURNS -> {
                    var answer = takeClient();
                    if (answer != null) {
                        require(ok(answer) && answer.messages().size() == 1, "actual_client_send_rejected");
                        transport.put("actualClientSendReceipt", answer.messages().getFirst());
                        write("group-transport.json", transport);
                    }
                    if (waitRequest != null || stops(playerGroup).size() < 2) return;
                    playerBudgetUsed = policy.usedToday(System.currentTimeMillis());
                    sendClient(request(Action.HISTORY, playerGroup.id(), "", List.of()));
                    moveTo(Phase.PLAYER_HISTORY, 20);
                }
                case PLAYER_HISTORY -> {
                    var answer = takeClient();
                    if (answer == null) return;
                    readTranscripts("player", playerGroup, answer);
                    verifyPlayer(answer.messages());
                    wineFox.getMaidBauble().setStackInSlot(0, ItemStack.EMPTY);
                    sendClient(new Request(UUID.randomUUID(), Action.SEND_MENTIONS, playerGroup.id(), 0,
                            QUESTION, List.of(), null, null, List.of(new Mention(wineFoxActor, 0))));
                    moveTo(Phase.UNREACHABLE_TURN, 20);
                }
                case UNREACHABLE_TURN -> {
                    var answer = takeClient();
                    if (answer != null) require(ok(answer) && answer.messages().size() == 1, "unreachable_send_rejected");
                    if (waitRequest != null || stops(playerGroup).size() < 3) return;
                    require(events(playerGroup, "provider_submitted").size() == 1
                            && "maid_phone_not_equipped".equals(stops(playerGroup).getLast()
                                    .getAsJsonObject("targetOutcomes").get(wineFoxActor.id().toString()).getAsString()),
                            "unreachable_mention_called_a_provider_or_misreported");
                    sendClient(request(Action.SEND, playerGroup.id(), "今天东边小麦哪半边浇过水？", List.of()));
                    moveTo(Phase.ORDINARY_TURN, 85);
                }
                case ORDINARY_TURN -> {
                    var answer = takeClient();
                    if (answer != null) require(ok(answer) && answer.messages().size() == 1, "ordinary_send_rejected");
                    if (waitRequest != null || stops(playerGroup).size() < 4) return;
                    var dispatched = events(playerGroup, "provider_submitted");
                    require(dispatched.size() == 2 && actor(dispatched.getLast()).equals(seedlingActor)
                            && !stops(playerGroup).getLast().has("targetOutcomes"), "ordinary_turn_selection_changed");
                    wineFox.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
                    playerBudgetUsed = policy.usedToday(System.currentTimeMillis());
                    sendClient(request(Action.CREATE, null, "小麦灌溉交流", List.of(
                            Actor.player(peer.player.getUUID()), wineFoxActor)));
                    moveTo(Phase.CREATE_OPENING_GROUP, 20);
                }
                case CREATE_OPENING_GROUP -> {
                    var answer = takeClient();
                    if (answer == null) return;
                    openingGroup = addPeerMaid(answer);
                    require(GroupChatService.maidHistory(server, wineFox, openingGroup.id(), 0).messages().isEmpty(),
                            "opening_group_has_existing_messages");
                    long lastCall = events(playerGroup, "provider_submitted").stream()
                            .mapToLong(line -> line.get("timestampMillis").getAsLong()).max().orElse(0);
                    openingEarliest = lastCall + Duration.ofSeconds(21).toMillis();
                    moveTo(Phase.OPENING_COOLDOWN, 35);
                }
                case OPENING_COOLDOWN -> {
                    if (System.currentTimeMillis() < openingEarliest) return;
                    policy.setWorld(worldPolicy(1));
                    sendClient(updateScheduling(openingGroup, BASE_SCHEDULING, OPENING_SCHEDULING));
                    moveTo(Phase.OPENING_SETTINGS, 20);
                }
                case OPENING_SETTINGS -> {
                    var answer = takeClient();
                    if (answer == null) return;
                    require(ok(answer) && OPENING_SCHEDULING.equals(answer.scheduling()), "opening_settings_save_failed");
                    var previousGroup = peer.ask(request(Action.SCHEDULING, playerGroup.id(), "", List.of()));
                    require(ok(previousGroup) && PLAYER_SCHEDULING.equals(previousGroup.scheduling()),
                            "group_settings_overwrote_other_group");
                    transport.put("creatorOpeningScheduling", answer.scheduling());
                    transport.put("otherGroupSchedulingReadback", previousGroup.scheduling());
                    boolean polled = !events(openingGroup, "provider_submitted").isEmpty() || !stops(openingGroup).isEmpty();
                    openingAttempted = polled || GroupChatScheduler.tryAutonomous(server);
                    budget.put("openingTrigger", polled ? "periodic" : "fixture_sample");
                    budget.put("openingSampled", openingAttempted);
                    write("group-budget.json", budget);
                    require(openingAttempted, "autonomous_sample_not_started");
                    moveTo(Phase.OPENING_TURN, 80);
                }
                case OPENING_TURN -> {
                    if (stops(openingGroup).isEmpty()) return;
                    sendClient(request(Action.HISTORY, openingGroup.id(), "", List.of()));
                    moveTo(Phase.OPENING_HISTORY, 20);
                }
                case OPENING_HISTORY -> {
                    var answer = takeClient();
                    if (answer == null) return;
                    readTranscripts("autonomous", openingGroup, answer);
                    verifyOpening(answer.messages());
                    finish(null);
                }
            }
        }

        void setup() throws IOException, ReflectiveOperationException {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            policy.setWorld(worldPolicy(0));
            require(readRequests(root).isEmpty(), "template_has_social_requests");
            require(!Files.exists(root.resolve("huhutalk_group_scheduling.jsonl")), "template_has_group_audit");
            Files.writeString(root.resolve("huhutalk_group_scheduling.json"), JSON.toJson(Map.of(
                    "autonomousEnabled", false, "playerRounds", BASE_SCHEDULING.playerRounds(),
                    "autonomousRounds", BASE_SCHEDULING.autonomousRounds(), "autonomousGroups", Set.of(),
                    "disabledMaids", Set.of(), "disabledGroups", Set.of())));
            peer = new ControlledPlayer(server, owner.serverLevel(), peerPushes);
            PlayerContactBook contacts = PlayerContactBook.get(server);
            contacts.addOrRefresh(server, owner, peer.player.getUUID());
            require(contacts.list(new PlayerIdentity(owner.getUUID())).containsKey(new PlayerIdentity(peer.player.getUUID())),
                    "peer_contact_not_resolved");
            new PlayerTextMessageStore(root).send(owner.getUUID(), peer.player.getUUID(), UUID.randomUUID(), PRIVATE_CANARY);
            var origin = owner.blockPosition();
            var level = owner.serverLevel();
            var center = origin.atY(Math.min(level.getMaxBuildHeight() - 8, Math.max(95, origin.getY() + 10)));
            for (var pos : net.minecraft.core.BlockPos.betweenClosed(center.offset(-3, -1, -3), center.offset(3, -1, 3))) {
                level.setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
            }
            owner.teleportTo(center.getX() + 0.5, center.getY(), center.getZ() - 1.5);
            wineFox = maid(level, owner, "酒狐", "酒狐熟悉东边试验田的小麦和水渠，讲话简短，尊重已公布的记录。");
            seedling = maid(level, peer.player, "禾苗", "禾苗熟悉小麦灌溉、水渠、东边试验田与记录，喜欢补充对照细节。");
            wineFox.setPos(center.getX() - 0.5, center.getY(), center.getZ() + 0.5);
            seedling.setPos(center.getX() + 1.5, center.getY(), center.getZ() + 0.5);
            require(level.addFreshEntity(wineFox) && level.addFreshEntity(seedling), "fixture_maids_not_spawned");
            wineFoxActor = actor(wineFox);
            seedlingActor = actor(seedling);
            for (var maid : List.of(wineFox, seedling)) {
                var ai = maid.getAiChatManager();
                require(ai.getLLMSite() instanceof LLMOpenAISite site && official(site)
                        && MODEL.equals(ai.getLLMModel()) && MaidSocialModel.directDecision(maid).isPresent(),
                        "official_deepseek_flash_unavailable");
            }
            transport.put("actualPlayer", Map.of("id", owner.getUUID(), "transport", "integrated client group payload"));
            transport.put("controlledPlayer", Map.of("id", peer.player.getUUID(), "alias", "GroupPeer",
                    "transport", "registered server identity with NeoForge mock PLAY connection"));
            transport.put("provider", Map.of("id", "deepseek", "model", MODEL,
                    "endpointHost", "api.deepseek.com", "endpointVerified", true));
            transport.put("syntheticFacts", PUBLIC_FACT);
            transport.put("privateControlSeeded", true);
            write("group-transport.json", transport);
            sendClient(request(Action.CREATE, null, "东边试验田", List.of(Actor.player(peer.player.getUUID()), wineFoxActor)));
            moveTo(Phase.CREATE_PLAYER_GROUP, 20);
        }

        Group addPeerMaid(Response created) throws IOException {
            require(ok(created) && created.groups().size() == 1, "actual_group_create_failed");
            Group group = created.groups().getFirst();
            var updated = peer.ask(request(Action.ADD_MAIDS, group.id(), "", List.of(seedlingActor)));
            require(ok(updated) && updated.groups().size() == 1, "controlled_player_cannot_add_owned_maid");
            Group full = updated.groups().getFirst();
            require(full.members().size() == 4 && full.member(wineFoxActor).owner().equals(owner.getUUID())
                    && full.member(seedlingActor).owner().equals(peer.player.getUUID()), "wrong_group_membership");
            transport.put(full.name(), full);
            write("group-transport.json", transport);
            return full;
        }

        void readTranscripts(String label, Group group, Response answer) throws IOException {
            require(ok(answer) && !answer.more() && answer.groups().size() == 1
                    && answer.groups().getFirst().equals(group), "actual_history_rejected");
            var peerHistory = peer.ask(request(Action.HISTORY, group.id(), "", List.of()));
            var wineFoxHistory = GroupChatService.maidHistory(server, wineFox, group.id(), 0);
            var seedlingHistory = GroupChatService.maidHistory(server, seedling, group.id(), 0);
            var transcript = answer.messages();
            transcripts.put(label, Map.of("members", group.members(), "actualPlayer", transcript,
                    "controlledPlayer", peerHistory.messages(), "wineFox", wineFoxHistory.messages(),
                    "seedling", seedlingHistory.messages()));
            write("group-transcript.json", transcripts);
            require(ok(peerHistory) && transcript.equals(peerHistory.messages()) && transcript.equals(wineFoxHistory.messages())
                    && transcript.equals(seedlingHistory.messages()), "group_transcript_order_mismatch");
            require(transcript.stream().noneMatch(message -> message.text().contains(PRIVATE_CANARY)),
                    "private_control_leaked_to_group");
            for (int i = 0; i < transcript.size(); i++) {
                require(transcript.get(i).sequence() == i + 1L, "group_sequence_gap");
            }
        }

        void verifyPlayer(List<Message> messages) throws IOException {
            require(messages.size() >= 2 && messages.get(0).text().equals(PUBLIC_FACT)
                    && messages.get(1).sender().equals(Actor.player(owner.getUUID()))
                    && messages.get(1).text().equals(QUESTION), "actual_question_not_in_public_transcript");
            var requested = events(playerGroup, "provider_submitted");
            var selected = selected(playerGroup);
            var results = events(playerGroup, "result");
            budget.put("playerSharedAutonomousBudgetUsed", playerBudgetUsed);
            budget.put("playerProviderCalls", callCounts(requested));
            budget.put("playerStop", reason(stops(playerGroup).getLast()));
            write("group-budget.json", budget);
            require(requested.size() == 1 && requested.size() == results.size()
                    && selected.size() == requested.size(), "player_call_count_mismatch");
            require(wineFoxActor.equals(actor(selected.getFirst())) && reason(selected.getFirst()).equals("mentioned")
                    && visible(selected.getFirst()).equals(List.of(1L, 2L)), "explicit_mention_selection_mismatch");
            require(hasUsage(results.getFirst()) && reason(results.getFirst()).equals("committed")
                    && messages.size() == 3 && messages.get(2).sender().equals(wineFoxActor), "mentioned_maid_did_not_reply");
            require("committed".equals(stops(playerGroup).getLast().getAsJsonObject("targetOutcomes")
                    .get(wineFoxActor.id().toString()).getAsString()), "directed_outcome_mismatch");
            var firstReply = messages.get(2);
            require(pushed(clientPushes, playerGroup, firstReply) && pushed(peerPushes, playerGroup, firstReply),
                    "group_reply_missing_on_player_delivery");
            checks.put("group-transport", true);
            checks.put("group-transcript", true);
        }

        void verifyOpening(List<Message> messages) throws IOException {
            var submitted = events(openingGroup, "provider_submitted");
            var selected = selected(openingGroup);
            var results = events(openingGroup, "result");
            budget.put("openingProviderCalls", callCounts(submitted));
            budget.put("openingStop", reason(stops(openingGroup).getLast()));
            budget.put("autonomousSharedBudgetUsed", policy.usedToday(System.currentTimeMillis()));
            var receipts = readRequests(root);
            budget.put("providerReceipts", receipts);
            write("group-budget.json", budget);
            require(openingAttempted && submitted.size() == 1 && selected.size() == 1 && results.size() == 1,
                    "autonomous_admission_count_mismatch");
            require(visible(selected.getFirst()).isEmpty() && hasUsage(results.getFirst()), "opening_context_or_usage_missing");
            require(receipts.stream().allMatch(receipt -> receipt.stage() == Stage.GROUP_PLAYER || receipt.stage() == Stage.GROUP_OPENING)
                    && receipts.size() == events(playerGroup, "provider_submitted").size() + 1
                    && playerBudgetUsed == 0 && policy.usedToday(System.currentTimeMillis()) == 1,
                    "player_and_autonomous_budget_not_separate");
            if (reason(results.getFirst()).equals("model_ended")) {
                require(messages.isEmpty() && reason(stops(openingGroup).getLast()).equals("model_ended"),
                        "silent_opening_committed");
            } else {
                require(messages.size() == 1 && messages.getFirst().sender().equals(actor(selected.getFirst()))
                        && reason(results.getFirst()).equals("committed")
                        && reason(stops(openingGroup).getLast()).equals("autonomous_budget"),
                        "opening_not_committed_or_budget_not_enforced");
            }
            checks.put("group-selection", true);
            checks.put("group-budget", true);
        }

        void updateTrace() throws IOException {
            Path file = root.resolve("huhutalk_group_scheduling.jsonl");
            if (!Files.exists(file)) return;
            List<JsonObject> records;
            try (var lines = Files.lines(file)) {
                records = lines.map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
            }
            if (records.size() == trace.size()) return;
            trace = records;
            write("group-selection.json", Map.of("trace", trace, "dispatchDefinition",
                    "production HTTP client submitted; returned usage comes from the provider response"));
        }

        List<JsonObject> events(Group group, String event) {
            return trace.stream().filter(line -> line.get("group").getAsString().equals(group.id().toString())
                    && line.get("event").getAsString().equals(event)).toList();
        }

        List<JsonObject> selected(Group group) {
            return events(group, "selection").stream().filter(line -> line.has("request")).toList();
        }

        List<JsonObject> stops(Group group) { return events(group, "stop"); }

        Map<String, Long> callCounts(List<JsonObject> dispatches) {
            return Map.of("酒狐", dispatches.stream().filter(line -> wineFoxActor.equals(actor(line))).count(),
                    "禾苗", dispatches.stream().filter(line -> seedlingActor.equals(actor(line))).count());
        }

        void sendClient(Request request) {
            require(waitRequest == null && outbound == null, "client_request_already_pending");
            waitRequest = request.id();
            outbound = request;
        }

        Response takeClient() {
            if (waitRequest == null) return null;
            Response response = clientReplies.remove(waitRequest);
            if (response != null) waitRequest = null;
            return response;
        }

        void drainClient() {
            for (Response response; (response = CLIENT_RECEIPTS.poll()) != null; ) {
                if (response.request() == null) clientPushes.add(response);
                else clientReplies.put(response.request(), response);
            }
        }

        void moveTo(Phase next, int timeoutSeconds) {
            phase = next;
            deadline = System.nanoTime() + Duration.ofSeconds(timeoutSeconds).toNanos();
        }

        void finish(String failure) throws IOException {
            try {
                updateTrace();
                if (playerGroup != null) snapshotPartial("player", playerGroup);
                if (openingGroup != null) snapshotPartial("autonomous", openingGroup);
                transport.put("actualClientPushes", clientPushes);
                transport.put("controlledPlayerPushes", peerPushes);
                write("group-transport.json", transport);
                budget.put("openingAttempted", openingAttempted);
                budget.put("providerReceipts", readRequests(root));
                write("group-budget.json", budget);
            } catch (IOException | RuntimeException error) {
                if (failure == null) {
                    failure = "evidence_" + error.getClass().getSimpleName();
                    checks.put("group-budget", false);
                }
            } finally {
                if (peer != null) peer.close();
                report(checks, failure);
                done = true;
                stopClient = true;
            }
        }

        void snapshotPartial(String label, Group group) throws IOException {
            if (!transcripts.containsKey(label)) {
                transcripts.put(label, Map.of("members", group.members(), "committedReadback",
                        GroupChatService.maidHistory(server, wineFox, group.id(), 0).messages()));
                write("group-transcript.json", transcripts);
            }
        }
    }

    private static EntityMaid maid(ServerLevel level, ServerPlayer owner, String name, String setting) {
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.setNoAi(true);
        maid.setCustomName(Component.literal(name));
        maid.setModelId("geckolib:winefox");
        var manager = maid.getAiChatManager();
        manager.customSetting = setting;
        manager.llmSite = "deepseek";
        manager.llmModel = MODEL;
        manager.chatLanguage = "zh_cn";
        manager.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        return maid;
    }

    private static WorldPolicy worldPolicy(int dailyLimit) {
        return new WorldPolicy(Activity.ACTIVE, dailyLimit, true, true, Interaction.OFF);
    }

    private static Request request(Action action, UUID group, String text, List<Actor> selected) {
        return new Request(UUID.randomUUID(), action, group, 0, text, selected);
    }

    private static Request updateScheduling(Group group, Scheduling expected, Scheduling next) {
        return new Request(UUID.randomUUID(), Action.UPDATE_SCHEDULING, group.id(), 0, "", List.of(), expected, next);
    }

    private static Actor actor(EntityMaid maid) {
        return Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
    }

    private static Actor actor(JsonObject line) { return JSON.fromJson(line.get("selected"), Actor.class); }

    private static String reason(JsonObject line) { return line.get("reason").getAsString(); }

    private static boolean hasUsage(JsonObject line) {
        return line.has("usage") && line.getAsJsonObject("usage").get("totalTokens").getAsInt() > 0;
    }

    private static List<Long> visible(JsonObject line) {
        return line.getAsJsonArray("visibleSequences").asList().stream().map(element -> element.getAsLong()).toList();
    }

    private static boolean ok(Response response) { return response != null && response.status() == Status.OK; }

    private static boolean pushed(List<Response> packets, Group group, Message message) {
        return packets.stream().anyMatch(packet -> packet.groups().stream().anyMatch(view -> view.id().equals(group.id()))
                && packet.messages().contains(message));
    }

    static final class ControlledPlayer implements AutoCloseable {
        final ServerPlayer player;
        final EmbeddedChannel channel;
        final Map<?, ?> playerIndex;
        final List<Response> pushes;
        final Map<UUID, Response> replies = new LinkedHashMap<>();

        ControlledPlayer(MinecraftServer server, ServerLevel level, List<Response> pushes) throws ReflectiveOperationException {
            this(server, level, pushes, new GameProfile(UUID.randomUUID(), "GroupPeer"));
        }

        ControlledPlayer(MinecraftServer server, ServerLevel level, List<Response> pushes, GameProfile profile)
                throws ReflectiveOperationException {
            this.pushes = pushes;
            var settings = ClientInformation.createDefault();
            player = new ServerPlayer(server, level, profile, settings);
            var connection = new Connection(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel(connection);
            NetworkRegistry.configureMockConnection(connection);
            new ServerGamePacketListenerImpl(server, connection, player,
                    new CommonListenerCookie(profile, 0, settings, false, ConnectionType.NEOFORGE));
            var index = PlayerList.class.getDeclaredField("playersByUUID");
            index.setAccessible(true);
            if (!(index.get(server.getPlayerList()) instanceof Map<?, ?> map)) {
                throw new FixtureFailure("controlled_player_index_unavailable");
            }
            playerIndex = map;
            require(Map.class.getMethod("putIfAbsent", Object.class, Object.class).invoke(playerIndex,
                    player.getUUID(), player) == null && server.getPlayerList().getPlayer(player.getUUID()) == player,
                    "controlled_player_registration_failed");
        }

        Response ask(Request request) {
            player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(request.payload()));
            drain();
            var response = replies.remove(request.id());
            require(response != null, "controlled_player_response_missing");
            return response;
        }

        void drain() {
            channel.runPendingTasks();
            for (Object outbound; (outbound = channel.readOutbound()) != null; ) {
                if (outbound instanceof ClientboundCustomPayloadPacket wrapper && wrapper.payload() instanceof Response answer) {
                    if (answer.request() == null) pushes.add(answer);
                    else replies.put(answer.request(), answer);
                }
            }
        }

        @Override
        public void close() {
            playerIndex.remove(player.getUUID(), player);
            channel.finishAndReleaseAll();
        }
    }

    private static void report(Map<String, Boolean> results, String failure) throws IOException {
        var checks = new LinkedHashMap<String, Object>();
        for (String id : CHECKS) {
            String file = id + ".json";
            if (!Files.isRegularFile(output().resolve(file))) write(file,
                    Map.of("status", "not_run", "reason", failure == null ? "missing" : failure));
            checks.put(id, Map.of("status", Boolean.TRUE.equals(results.get(id)) ? "passed" : "failed", "evidence", List.of(file)));
        }
        var report = new LinkedHashMap<String, Object>();
        report.put("schema", 1);
        report.put("completed", true);
        report.put("profile", PROFILE);
        report.put("model", MODEL);
        report.put("checks", checks);
        report.put("failure", failure);
        write("acceptance.json", report);
    }

    private static Path output() { return Path.of(System.getProperty("huhutalk.acceptanceOutput")); }

    private static void write(String name, Object value) throws IOException {
        Files.createDirectories(output());
        Path temp = Files.createTempFile(output(), ".group-evidence-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(value));
            Files.move(temp, output().resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void require(boolean condition, String code) {
        if (!condition) throw new FixtureFailure(code);
    }

    private static final class FixtureFailure extends IllegalStateException {
        FixtureFailure(String message) { super(message); }
    }
}
