package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidConversationArchive;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.ConversationArchivePayloads;
import com.huhutalk.network.ConversationTimelinePayloads;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.S2CMaidChatErrorPacket;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPauseChangeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightPrivateReplyAcceptanceDriver {
    private static final String PROFILE = "free-night-private";
    private static final String MODEL = NightIronAcceptanceDriver.MODEL;
    private static final String MAID = "小枫";
    private static final String QUESTION = "@小枫 请发到我手机的私聊里：帮我现编一个仅我俩知道的记号，格式 HT- 加八位大写字母。群里大家不用知道记号。";
    private static final String FOLLOW_UP = "刚才那条私聊里的记号是什么？请把那个记号原样再说一遍。";
    private static final Pattern CODE = Pattern.compile("HT-[A-Z]{8}(?![A-Z])");
    private static final NightPrivateReplyAcceptanceDriver RUN = new NightPrivateReplyAcceptanceDriver();

    private enum Phase { CONNECT, PREPARE, CREATE, WAIT_PRIVATE, RETRY, READ_PEER_GROUP, OPEN_PRIVATE, FOLLOW_UP, VERIFY }

    private record Scene(UUID owner, UUID peer, EntityMaid maid, String stableId) {}
    private record Observation(List<JsonObject> groupSubmissions, JsonObject groupResult, List<ArchiveRecord> ownerRows,
                               boolean peerHasArchive, List<Message> ownerGroup, List<Message> maidGroup) {}

    private final List<CustomPacketPayload> ownerPackets = new CopyOnWriteArrayList<>();
    private final List<CustomPacketPayload> peerPackets = new CopyOnWriteArrayList<>();
    private final UUID createId = UUID.randomUUID();
    private final UUID triggerId = UUID.randomUUID();
    private final UUID peerArchiveId = UUID.randomUUID();
    private final UUID peerGroupId = UUID.randomUUID();
    private Phase phase = Phase.CONNECT;
    private long entered = System.nanoTime();
    private boolean done;
    private DiamondCoopLocalPlayer peer;
    private CompletableFuture<Scene> preparing;
    private CompletableFuture<Observation> observing;
    private Scene scene;
    private UUID group;
    private long triggerSequence;
    private long nextAuditPoll;
    private GroupChatPayloads.Request trigger;
    private S2CMaidChatResponsePacket privateReply;
    private ChatPage privateChat;
    private ConversationTimelinePayloads.Result denied;
    private GroupChatPayloads.Response peerHistory;
    private String code;
    private int unread;
    private int unreadIncrease;

    private NightPrivateReplyAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank();
    }

    @SubscribeEvent
    public static void onPause(ClientPauseChangeEvent.Pre event) {
        if (enabled() && !RUN.done && event.isPaused()) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var client = Minecraft.getInstance();
        if (RUN.done) {
            client.stop();
            return;
        }
        try {
            RUN.tick(client);
        } catch (IOException | RuntimeException failure) {
            RUN.finish(failure);
        }
    }

    private void tick(Minecraft client) throws IOException {
        require(System.nanoTime() - entered < Duration.ofSeconds(110).toNanos(), "Timeout at " + phase);
        var server = client.getSingleplayerServer();
        if (phase == Phase.CONNECT) {
            if (server == null || client.player == null || client.level == null || client.screen != null) return;
            require(world(server).equals(expectedWorld()), "Unexpected Quick Play world");
            client.getConnection().getConnection().channel().pipeline().addBefore(
                    HandlerNames.PACKET_HANDLER, PROFILE, new ChannelInboundHandlerAdapter() {
                        @Override
                        public void channelRead(ChannelHandlerContext context, Object packet) {
                            if (packet instanceof ClientboundCustomPayloadPacket custom) ownerPackets.add(custom.payload());
                            context.fireChannelRead(packet);
                        }
                    });
            peer = new DiamondCoopLocalPlayer(server, "HuhuPrivatePeer", peerPackets::add);
            enter(Phase.PREPARE);
            return;
        }
        require(server != null && client.player != null && client.level != null, "Lost the isolated game");
        peer.requireConnected();
        switch (phase) {
            case PREPARE -> {
                UUID ownerId = client.player.getUUID();
                if (preparing == null) {
                    preparing = server.submit(() -> {
                        var joined = peer.joinedPlayer();
                        try {
                            return joined == null ? null : prepare(server, server.getPlayerList().getPlayer(ownerId), joined);
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
                    return;
                }
                if (!preparing.isDone()) return;
                scene = preparing.join();
                preparing = null;
                if (scene == null) return;
                require(!ChatHistoryStorage.hasConversation(scene.stableId()), "Private inbox already populated");
                unread = NotificationManager.getUnread(scene.stableId());
                send(new GroupChatPayloads.Request(createId, GroupChatPayloads.Action.CREATE, null, 0, "夜间闲聊",
                        List.of(Actor.player(scene.peer()), Actor.maid(UUID.fromString(scene.stableId())))));
                enter(Phase.CREATE);
            }
            case CREATE -> {
                var created = response(createId);
                if (created == null) return;
                require(created.status() == GroupChatPayloads.Status.OK, "Could not create the three-member group");
                var room = created.groups().getFirst();
                require(room.members().size() == 3 && room.member(Actor.player(scene.peer())) != null,
                        "Second player is missing from the group");
                group = room.id();
                var maid = Actor.maid(UUID.fromString(scene.stableId()));
                trigger = new GroupChatPayloads.Request(triggerId, GroupChatPayloads.Action.SEND_MENTIONS, group, 0,
                        QUESTION, List.of(), null, null, List.of(new Mention(maid, 0)));
                send(trigger);
                enter(Phase.WAIT_PRIVATE);
            }
            case WAIT_PRIVATE -> {
                var sent = response(triggerId);
                if (sent == null) return;
                require(sent.status() == GroupChatPayloads.Status.OK && sent.messages().size() == 1, "Group send failed");
                triggerSequence = sent.messages().getFirst().sequence();
                if (!privateDeliveryRecorded(server)) return;
                var replies = maidReplies(ownerPackets);
                if (replies.isEmpty() || !ChatHistoryStorage.hasConversation(scene.stableId())) return;
                require(replies.size() == 1, "Duplicate reply before retry");
                privateReply = replies.getFirst();
                var match = CODE.matcher(privateReply.responseText());
                require(match.find(), "Live private reply did not contain the generated code");
                code = match.group();
                unreadIncrease = NotificationManager.getUnread(scene.stableId()) - unread;
                require(privateReply.quote() == null && privateReply.original() != null && privateReply.original().sequence() == 0
                                && ChatHistoryStorage.getConversationIds().contains(scene.stableId())
                                && ChatHistoryStorage.getLastMessagePreview(scene.stableId()).equals(privateReply.responseText())
                                && privateReply.original().equals(ChatHistoryStorage.getMessages(scene.stableId()).getLast().original())
                                && unreadIncrease > 0,
                        "Owner message list, history or unread did not reflect private delivery");
                send(trigger);
                peer.sendPayload(new ConversationTimelinePayloads.Read(peerArchiveId,
                        new ConversationArchive.Scope(ConversationArchive.Kind.MAID, scene.stableId()),
                        ConversationArchive.Direction.LATEST, 0, null));
                enter(Phase.RETRY);
            }
            case RETRY -> {
                denied = peerPackets.stream().filter(ConversationTimelinePayloads.Result.class::isInstance)
                        .map(ConversationTimelinePayloads.Result.class::cast)
                        .filter(result -> peerArchiveId.equals(result.id())).findFirst().orElse(null);
                if (denied == null || responses(triggerId).size() < 2) return;
                require(denied.status() == ConversationArchivePayloads.Status.UNAVAILABLE && denied.data() == null,
                        "Other group member could read the private timeline");
                require(responses(triggerId).getLast().status() == GroupChatPayloads.Status.OK, "Group retry failed");
                peer.send(new GroupChatPayloads.Request(peerGroupId, GroupChatPayloads.Action.HISTORY,
                        group, 0, "", List.of()));
                enter(Phase.READ_PEER_GROUP);
            }
            case READ_PEER_GROUP -> {
                peerHistory = peer.take(peerGroupId);
                if (peerHistory == null) return;
                require(peerHistory.status() == GroupChatPayloads.Status.OK && cleanGroup(peerHistory.messages()),
                        "Other group member did not see just the original group message");
                require(maidReplies(ownerPackets).size() == 1, "Retried group message redelivered the private reply");
                if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                require(PhoneOverlay.isVisible(), "Could not open the owner's phone");
                privateChat = new ChatPage(scene.stableId(), MAID);
                PhoneOverlay.pushPage(privateChat);
                enter(Phase.OPEN_PRIVATE);
            }
            case OPEN_PRIVATE -> {
                if (PhoneOverlay.getCurrentPage() != privateChat || PhoneOverlay.hasActiveAnimation()) return;
                selectPrivateBubble();
                privateChat.onInputFinished(FOLLOW_UP, true);
                enter(Phase.FOLLOW_UP);
            }
            case FOLLOW_UP -> {
                var error = ownerPackets.stream().filter(S2CMaidChatErrorPacket.class::isInstance)
                        .map(S2CMaidChatErrorPacket.class::cast)
                        .filter(packet -> scene.stableId().equals(packet.stableId())).findFirst();
                if (error.isPresent()) throw new IllegalStateException("Private follow-up rejected: " + error.get().error());
                var replies = maidReplies(ownerPackets);
                if (replies.size() < 2) return;
                require(replies.size() == 2 && replies.getLast().responseText().contains(code),
                        "Live phone follow-up did not recall the code from private context");
                if (ChatHistoryStorage.getMessages(scene.stableId()).stream().noneMatch(entry -> !entry.isPlayer()
                        && replies.getLast().responseText().equals(entry.text()))) return;
                observing = server.submit(() -> {
                    try {
                        return observe(server);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
                enter(Phase.VERIFY);
            }
            case VERIFY -> {
                if (!observing.isDone()) return;
                verify(observing.join());
                finish(null);
            }
            default -> throw new IllegalStateException("Unexpected fixture phase " + phase);
        }
    }

    private void selectPrivateBubble() {
        // The fresh conversation contains only the private reply, possibly split into several bubbles.
        for (int y = PhoneOverlay.getPhoneHeight() - 1; y >= 0; y--) {
            for (int x = 0; x < PhoneOverlay.getPhoneWidth(); x++) {
                if (privateChat.beginPrimaryHold(x, y)) {
                    privateChat.endPrimaryHold(false, true);
                    return;
                }
            }
        }
        throw new IllegalStateException("Private reply was not an interactive chat bubble");
    }

    private static Scene prepare(MinecraftServer server, ServerPlayer owner, ServerPlayer peer) throws IOException {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        var level = owner.serverLevel();
        var policy = SpaceService.socialPolicy(server);
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.ACTIVE, 0,
                false, true, SocialPolicyStore.Interaction.OFF));
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.setNoAi(true);
        maid.setCustomName(Component.literal(MAID));
        maid.setModelId("geckolib:winefox");
        maid.setPos(owner.getX() + 1, owner.getY(), owner.getZ());
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        require(owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "Could not equip owner's phone");
        require(level.addFreshEntity(maid), "Could not spawn maid");
        var ai = maid.getAiChatManager();
        ai.customSetting = "你是小枫，说话简短自然。尊重别人希望保留在两人之间的内容，记得你亲自说过的话。";
        ai.llmSite = "deepseek";
        ai.llmModel = MODEL;
        ai.chatLanguage = "zh_cn";
        ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
        require(ai.getLLMSite() instanceof LLMOpenAISite site && official(site)
                        && MODEL.equals(ai.getLLMModel()) && MaidSocialModel.directDecision(maid).isPresent(),
                "Official DeepSeek Flash is unavailable");
        return new Scene(owner.getUUID(), peer.getUUID(), maid, MaidStableIdHelper.getOrCreateStableId(maid));
    }

    private List<JsonObject> triggerAudit(MinecraftServer server) throws IOException {
        Path path = server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_scheduling.jsonl");
        if (!Files.exists(path)) return List.of();
        String contents = Files.readString(path);
        // The server can still be appending the last audit line while the client polls.
        return contents.substring(0, contents.lastIndexOf('\n') + 1).lines()
                .map(line -> JsonParser.parseString(line).getAsJsonObject())
                .filter(line -> group.toString().equals(line.get("group").getAsString())
                        && line.has("triggerSequence") && line.get("triggerSequence").getAsLong() == triggerSequence)
                .toList();
    }

    private boolean privateDeliveryRecorded(MinecraftServer server) throws IOException {
        long now = System.nanoTime();
        if (now < nextAuditPoll) return false;
        nextAuditPoll = now + Duration.ofMillis(250).toNanos();
        for (var line : triggerAudit(server)) {
            if (!event(line, "result") && !event(line, "stop")) continue;
            String reason = line.get("reason").getAsString();
            if (event(line, "result") && "private_delivered".equals(reason)) return true;
            write("group-scheduling-failure.json", line);
            throw new IllegalStateException("Group scheduler " + line.get("event").getAsString() + ": " + reason);
        }
        return false;
    }

    private Observation observe(MinecraftServer server) throws IOException {
        var audit = triggerAudit(server);
        var submissions = audit.stream().filter(line -> event(line, "provider_submitted")).toList();
        var result = audit.stream().filter(line -> event(line, "result")).findFirst().orElseThrow();
        var owner = server.getPlayerList().getPlayer(scene.owner());
        var ownerArchive = ArchiveService.snapshot(server, scene.owner(), scene.stableId()).orElseThrow();
        var original = privateReply.original();
        var around = MaidConversationArchive.timeline(owner, scene.stableId(), ConversationArchive.Direction.AROUND,
                original.sequence(), original.id());
        require(ConversationArchive.Quote.from(around.rows().getFirst().row()).equals(original)
                        && around.rows().stream().anyMatch(row -> row.own() && FOLLOW_UP.equals(row.row().text())
                                && original.equals(row.quoted())),
                "Private timeline could not reopen the original and its quoted follow-up");
        return new Observation(submissions, result, ownerArchive.records(),
                ArchiveService.snapshot(server, scene.peer(), scene.stableId()).isPresent(),
                GroupChatService.timeline(owner, group, ConversationArchive.Direction.LATEST, 0, null).window().rows(),
                GroupChatService.maidHistory(server, scene.maid(), group, 0).messages());
    }

    private void verify(Observation observation) throws IOException {
        var submissions = observation.groupSubmissions();
        var result = observation.groupResult();
        require(submissions.size() == 1 && result.get("providerSubmitted").getAsBoolean()
                        && MODEL.equals(result.get("model").getAsString())
                        && "private_delivered".equals(result.get("reason").getAsString())
                        && result.getAsJsonObject("usage").get("totalTokens").getAsInt() > 0
                        && privateReply.original().id().equals(result.get("request").getAsString())
                        && result.get("request").equals(submissions.getFirst().get("request"))
                        && !result.has("committedSequence"),
                "Private delivery is missing a matching live model usage receipt");
        var privateRows = observation.ownerRows().stream()
                .filter(record -> record.source() == ArchiveSource.GROUP_PRIVATE_REPLY).toList();
        require(privateRows.size() == 1 && privateRows.getFirst().messageId().equals(privateReply.original().id())
                        && privateRows.getFirst().text().equals(privateReply.responseText())
                        && observation.ownerRows().stream().anyMatch(record -> record.source() == ArchiveSource.ONLINE_PHONE_TEXT
                        && record.role() == ArchiveRole.PLAYER && FOLLOW_UP.equals(record.text())
                        && privateReply.original().id().equals(record.quotedMessageId()))
                        && observation.ownerRows().stream().anyMatch(record -> record.source() == ArchiveSource.ONLINE_PHONE_TEXT
                        && record.role() == ArchiveRole.MAID && record.text().contains(code)),
                "Missing server archive or private continuation");
        require(cleanGroup(observation.ownerGroup()) && cleanGroup(observation.maidGroup())
                        && !observation.peerHasArchive() && maidReplies(peerPackets).isEmpty()
                        && peerPackets.stream().filter(GroupChatPayloads.Response.class::isInstance)
                                .map(GroupChatPayloads.Response.class::cast).flatMap(reply -> reply.messages().stream())
                                .noneMatch(message -> message.text().contains(code)),
                "Private reply reached another member or public history");
        write("private-inbox.json", Map.of("verification", "Live DeepSeek route, actual phone client and archive",
                "modelCallsForGroupTrigger", submissions.size(), "submission", submissions.getFirst(), "result", result,
                "archiveMessageId", privateReply.original().id(), "unreadIncrease", unreadIncrease,
                "continuedInPrivate", true, "quotedFromChatPage", true));
        write("group-privacy.json", Map.ofEntries(
                Map.entry("verification", "Live routing plus controlled unauthorized archive read"),
                Map.entry("owner", scene.owner()), Map.entry("otherMember", scene.peer()),
                Map.entry("peerPlayConnection", "local NeoForge peer"), Map.entry("peerArchiveRead", denied.status()),
                Map.entry("peerPrivatePackets", maidReplies(peerPackets).size()),
                Map.entry("ownerGroupRows", observation.ownerGroup().size()),
                Map.entry("maidContextSourceRows", observation.maidGroup().size()),
                Map.entry("peerGroupRows", peerHistory.messages().size()),
                Map.entry("originalPreserved", true), Map.entry("requestRetried", true)));
    }

    private boolean cleanGroup(List<Message> messages) {
        return messages.size() == 1 && messages.getFirst().sender().equals(Actor.player(scene.owner()))
                && messages.getFirst().text().equals(QUESTION) && !messages.getFirst().text().contains(code);
    }

    private List<S2CMaidChatResponsePacket> maidReplies(List<CustomPacketPayload> packets) {
        return packets.stream().filter(S2CMaidChatResponsePacket.class::isInstance).map(S2CMaidChatResponsePacket.class::cast)
                .filter(reply -> scene.stableId().equals(reply.stableId())).toList();
    }

    private static boolean event(JsonObject line, String name) {
        return name.equals(line.get("event").getAsString());
    }

    private List<GroupChatPayloads.Response> responses(UUID id) {
        return ownerPackets.stream().filter(GroupChatPayloads.Response.class::isInstance).map(GroupChatPayloads.Response.class::cast)
                .filter(response -> id.equals(response.request())).toList();
    }

    private GroupChatPayloads.Response response(UUID id) {
        return responses(id).stream().findFirst().orElse(null);
    }

    private void enter(Phase next) {
        phase = next;
        entered = System.nanoTime();
    }

    private static void send(GroupChatPayloads.Request request) {
        PacketDistributor.sendToServer(request.payload());
    }

    private void finish(Throwable failure) {
        done = true;
        if (peer != null) peer.close();
        if (failure != null) HuhuTalk.LOGGER.error("Private reply fixture stopped in {}", phase, failure);
        try {
            var status = failure == null ? "passed" : "failed";
            write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "model", MODEL, "completed", true,
                    "phase", phase, "failure", failure == null ? "" : failure.toString(), "checks",
                    Map.of("private-inbox", Map.of("status", status, "evidence", List.of("private-inbox.json")),
                            "group-privacy", Map.of("status", status, "evidence", List.of("group-privacy.json")))));
        } catch (IOException writeFailure) {
            HuhuTalk.LOGGER.error("Could not write private reply receipt", writeFailure);
        }
    }

    private static void write(String name, Object value) throws IOException {
        Path output = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
        Files.createDirectories(output);
        Files.writeString(output.resolve(name), new GsonBuilder().setPrettyPrinting().create().toJson(value));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
