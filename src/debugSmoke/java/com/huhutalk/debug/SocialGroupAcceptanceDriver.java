package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.FinalDirectorFixtureAccess;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatService.OrdinaryMode;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.C2SVisionSelectionPacket;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.GroupChatPage;
import net.minecraft.client.Screenshot;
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

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialGroupAcceptanceDriver {
    private static final String PROFILE = "social-group";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String VISION_SITE = "deepseek";
    private static final String VISION_MODEL = "deepseek-v4-flash-vision-exp";
    private static final String PUBLIC_FACT = "试验田记录：东边小麦只浇了靠水渠的右半边，左半边留作对照。";
    private static final String QUESTION = "@酒狐 今天东边小麦哪半边浇过水？请结合试验田记录，可以请禾苗补充灌溉记录。";
    private static final String PRIVATE_CANARY = "CANARY_GROUP_PRIVATE_825";
    private static final String OPEN_QUESTION = "你们对旧风车有什么想法？请用英语回复，并回应上一位的看法（如果有）。";
    private static final String DIRECTOR_QUESTION = OPEN_QUESTION + "聊完就收尾，不用问我问题。";
    private static final String IMAGE_CAPTION =
            "大家看看，图中是哪一种 Minecraft 生物？请把它下方的字母和数字也写出来。";
    private static final String IMAGE_SIGN = "MOSS 47";
    private static final Pattern LATIN_WORD = Pattern.compile("[a-zA-Z]+");
    private static final String OBSERVER = "huhutalk_social_group_acceptance";
    private static final Scheduling BASE_SCHEDULING = new Scheduling(false, 0, 2);
    private static final Scheduling PLAYER_SCHEDULING = new Scheduling(false, 2, 2);
    private static final Scheduling OPENING_SCHEDULING = new Scheduling(true, 0, 2);
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final List<String> CHECKS = List.of("group-transport", "group-transcript", "group-selection", "group-budget",
            "group-open-discussion", "group-maid-memory", "group-vision");
    private static final ConcurrentLinkedQueue<Response> CLIENT_RECEIPTS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<S2CMaidChatResponsePacket> PHONE_REPLIES = new ConcurrentLinkedQueue<>();
    private static volatile OrderedPreview orderedPreview;
    private static volatile Throwable previewFailure;
    private static volatile Request outbound;
    private static volatile ImageUpload outboundImage;
    private static volatile boolean stopClient;
    private static boolean done;
    private static Run run;
    private static volatile FinalShot finalShot;
    private static volatile FinalPrivate finalPrivate;

    private static final class FinalPrivate {
        final String stable;
        ChatPage page;
        int frames;
        int stage;
        S2CMaidChatResponsePacket reply;
        final String detailed = "酒狐，先打个招呼，再用一个完整气泡详细说说如何在温室里布置水渠。";
        final String reaction = "今天真开心！请只发一张捧腹大笑的表情包。";
        final Map<String, Object> evidence = new LinkedHashMap<>();
        long sentAt;

        FinalPrivate(String stable) { this.stable = stable; }

        void advance(Minecraft mc) throws IOException, ReflectiveOperationException {
            if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
            if (PhoneOverlay.hasActiveAnimation()) return;
            if (page == null) {
                PHONE_REPLIES.clear();
                page = new ChatPage(stable, "酒狐");
                PhoneOverlay.pushPage(page);
                return;
            }
            if (stage == 0 || stage == 2) {
                String prompt = stage == 0 ? detailed : reaction;
                sentAt = System.currentTimeMillis();
                page.onInputFinished(prompt, true);
                stage++;
                return;
            }
            if (reply == null) reply = PHONE_REPLIES.poll();
            if (reply == null) return;
            if (!stable.equals(reply.stableId())) { reply = null; return; }
            var waiting = ChatPage.class.getDeclaredField("waitingResponse");
            waiting.setAccessible(true);
            if (waiting.getBoolean(page) || ++frames < 12) return;
            boolean text = stage == 1;
            String id = text ? "private-long" : "private-reaction";
            var screenshot = "S09-" + id + ".png";
            OrderedPreview.capture(mc, screenshot);
            evidence.put(id, Map.of("input", text ? detailed : reaction,
                    "reply", reply, "screenshot", screenshot, "sentAt", sentAt,
                    "committedHistory", com.huhutalk.client.ChatHistoryStorage.getMessages(stable)));
            write("S09-private.json", evidence);
            if (text) {
                stage = 2;
                reply = null;
                frames = 0;
            } else {
                finalPrivate = null;
            }
        }
    }
    private static final java.util.concurrent.ConcurrentHashMap<UUID, Long> receivedAt = new java.util.concurrent.ConcurrentHashMap<>();

    private static boolean finalSuite() { return Boolean.getBoolean("huhutalk.acceptanceFinalDirector"); }

    private static final class FinalShot {
        final Group group;
        final String file;
        volatile boolean done;
        int frames;
        GroupChatPage page;

        FinalShot(Group group, String file) {
            this.group = group;
            this.file = file;
        }

        void capture(Minecraft mc) throws ReflectiveOperationException, IOException {
            if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
            if (PhoneOverlay.hasActiveAnimation()) return;
            if (page == null) {
                if (PhoneOverlay.getCurrentPage() instanceof GroupChatPage && PhoneOverlay.isVisible()) {
                    PhoneOverlay.popPage();
                    return;
                }
                var factory = GroupChatPage.class.getDeclaredMethod("chat", Group.class);
                factory.setAccessible(true);
                page = (GroupChatPage) factory.invoke(null, group);
                PhoneOverlay.pushPage(page);
                return;
            }
            var loaded = GroupChatPage.class.getDeclaredField("historyLoaded");
            loaded.setAccessible(true);
            if (!loaded.getBoolean(page) || ++frames < 15) return;
            OrderedPreview.capture(mc, file);
            done = true;
        }
    }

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
                && (run == null || (maid != run.wineFox && maid != run.seedling && !run.finalMaids.contains(maid)))) {
            event.setCanceled(true);
        }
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
                    if (data instanceof ClientboundCustomPayloadPacket wrapper) {
                        if (wrapper.payload() instanceof Response response) {
                            if (finalSuite() && response.request() == null) {
                                long now = System.currentTimeMillis();
                                for (var row : response.messages()) {
                                    if (row.replyTurn() != null) receivedAt.putIfAbsent(row.replyTurn(), now);
                                }
                            }
                            CLIENT_RECEIPTS.add(response);
                        }
                        if ((ordered() || finalSuite()) && wrapper.payload() instanceof S2CMaidChatResponsePacket reply) PHONE_REPLIES.add(reply);
                        if (wrapper.payload() instanceof com.huhutalk.network.GroupChatPayloads.Reminder reminder) {
                            com.huhutalk.core.social.ReleaseSafetyFixture.observe(reminder);
                        }
                    }
                    VideoDirectorAcceptance.inbound(data);
                    super.channelRead(ctx, data);
                }
            });
        }
        VideoDirectorAcceptance.tickClient(mc);
        SpaceDirectorAcceptance.tickClient(mc);
        GroupFeedbackAcceptance.tickClient(mc);
        if (finalPrivate != null) {
            try { finalPrivate.advance(mc); }
            catch (ReflectiveOperationException | RuntimeException | IOException failure) { previewFailure = failure; }
        }
        var shot = finalShot;
        if (shot != null && !shot.done) {
            try {
                shot.capture(mc);
            } catch (ReflectiveOperationException | RuntimeException | IOException failure) {
                previewFailure = failure;
            }
        }
        if (orderedPreview != null) {
            try {
                orderedPreview.advance(mc);
            } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
                previewFailure = failure;
                orderedPreview = null;
            }
        }
        Request request = outbound;
        if (request != null) {
            var payload = request.payload();
            if (NetworkRegistry.hasChannel(listener, payload.type().id())) {
                outbound = null;
                PacketDistributor.sendToServer(payload);
            }
        }
        var image = outboundImage;
        if (image != null) {
            outboundImage = null;
            if (!NetworkRegistry.hasChannel(listener, C2SVisionSelectionPacket.TYPE.id())) {
                image.result().completeExceptionally(new FixtureFailure("vision_selection_channel_unavailable"));
                return;
            }
            PacketDistributor.sendToServer(new C2SVisionSelectionPacket(VISION_SITE, VISION_MODEL, ""));
            GroupMediaClient.send(image.group(), MessageType.IMAGE, IMAGE_CAPTION, image.png())
                    .whenComplete((unused, failure) -> {
                        if (failure == null) image.result().complete(null);
                        else image.result().completeExceptionally(failure);
                    });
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

    private enum Phase { SETUP, CREATE_PLAYER_GROUP, DIRECTOR_TURN, DIRECTOR_HISTORY, ORDERED_PREVIEW, DIRECTOR_AUTONOMY,
        PUBLIC_SEED, PLAYER_SETTINGS, PLAYER_TURNS, PLAYER_HISTORY,
        FOLLOW_UP_TURN, UNREACHABLE_FOLLOW_UP, UNREACHABLE_TURN, ORDINARY_TURN,
        DISCUSSION_COOLDOWN, DISCUSSION_TURNS,
        CREATE_OPENING_GROUP, OPENING_COOLDOWN, OPENING_SETTINGS, OPENING_TURN, OPENING_HISTORY,
        IMAGE_COOLDOWN, IMAGE_TURN, FINAL_CREATE_FIRST, FINAL_CREATE_SECOND,
        FINAL_SEND, FINAL_COLLECT, FINAL_SHOT, FINAL_PRIVATE, FINAL_SEED, FINAL_AUTONOMY }

    private static boolean ordered() {
        return Boolean.getBoolean("huhutalk.acceptanceOrderedChat");
    }

    private static String directorQuestion() {
        return ordered() ? "你们觉得麦田旁的旧风车还能用吗？谁也没去看过，不知道实况。聊聊各自的新点子，聊完就收尾。" : DIRECTOR_QUESTION;
    }

    private static final class OrderedPreview {
        private static final String PRIVATE_QUESTION =
                "酒狐，我想给温室做水渠。请用两个文字气泡，先简单打个招呼，再详细说三步怎么做和原因，保留完整标点。";
        private final Group group;
        private final String stableId;
        private final List<Message> groupHistory;
        private Object page;
        private GroupChatPage groupChat;
        private CompletableFuture<Void> groupUpload;
        private Message groupSticker;
        private long groupSource;
        private int groupMediaFrames;
        private int frames;
        private S2CMaidChatResponsePacket privateReply;
        private boolean capturedExplanation;
        private int beforeSticker;
        private int stickerFrames;
        private S2CMaidChatResponsePacket reaction;

        OrderedPreview(Group group, String stableId, List<Message> groupHistory) {
            this.group = group;
            this.stableId = stableId;
            this.groupHistory = groupHistory;
        }

        void advance(Minecraft mc) throws ReflectiveOperationException, IOException {
            if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
            if (PhoneOverlay.hasActiveAnimation()) return;
            if (groupUpload != null) {
                advanceGroupMedia(mc);
                return;
            }
            if (page == null) {
                var factory = GroupChatPage.class.getDeclaredMethod("chat", Group.class);
                factory.setAccessible(true);
                var chat = (GroupChatPage) factory.invoke(null, group);
                PhoneOverlay.pushPage(chat);
                groupChat = chat;
                page = chat;
                return;
            }
            if (page instanceof GroupChatPage chat) {
                var loaded = GroupChatPage.class.getDeclaredField("historyLoaded");
                loaded.setAccessible(true);
                if (!loaded.getBoolean(chat) || ++frames < 18) return;
                var bubbles = GroupChatPage.class.getDeclaredMethod("bubbles");
                bubbles.setAccessible(true);
                int rendered = ((List<?>) bubbles.invoke(chat)).size();
                require(rendered == groupHistory.size(), "group_resegmented_model_units");
                require(groupHistory.stream().filter(row -> row.sender().kind()
                        == com.huhutalk.common.chat.GroupChat.Kind.MAID).allMatch(row -> row.replyTurn() != null),
                        "group_rows_missing_turn_id");
                capture(mc, "ordered-group.png");
                var privateChat = new ChatPage(stableId, "酒狐");
                PhoneOverlay.pushPage(privateChat);
                page = privateChat;
                frames = 0;
                return;
            }
            var privateChat = (ChatPage) page;
            if (++frames == 5) {
                privateChat.onInputFinished(PRIVATE_QUESTION, true);
                return;
            }
            var typing = ChatPage.class.getDeclaredField("waitingResponse");
            typing.setAccessible(true);
            if (typing.getBoolean(privateChat)) return;
            var field = ChatPage.class.getDeclaredField("messages");
            field.setAccessible(true);
            int shown = ((List<?>) field.get(privateChat)).size();
            if (!capturedExplanation) {
                if (privateReply == null) privateReply = PHONE_REPLIES.poll();
                if (privateReply == null || !stableId.equals(privateReply.stableId())) return;
                int rendered = shown - 1;
                capture(mc, "ordered-private.png");
                write("ordered-group-private.json", Map.of("groupMessages", groupHistory,
                        "groupBubbles", groupHistory.size(), "privatePrompt", PRIVATE_QUESTION,
                        "privateReply", privateReply, "privateReplyBubbles", rendered));
                require(privateReply.units().stream().filter(com.huhutalk.common.chat.ChatReplyUnits.Unit::isText)
                        .count() >= 2, "provider_did_not_choose_multiple_private_text_units");
                require(rendered == privateReply.units().size(), "private_resegmented_model_units");
                capturedExplanation = true;
                beforeSticker = shown;
                privateChat.onInputFinished("今天好开心！给我发一张捧腹大笑的表情包就好。可以直接在消息数组里选 laugh，不用文字。", true);
                return;
            }
            if (reaction == null) reaction = PHONE_REPLIES.poll();
            if (reaction == null || !stableId.equals(reaction.stableId()) || ++stickerFrames < 12) return;
            var visible = reaction.units().isEmpty()
                    ? com.huhutalk.common.chat.ChatReplyUnits.legacy(reaction.responseText(), reaction.emote())
                    : reaction.units();
            require(shown - beforeSticker - 1 == visible.size(), "reaction_bubble_count_mismatch");
            capture(mc, "ordered-private-reaction.png");
            write("ordered-private-reaction.json", Map.of("reply", reaction, "visible", visible));
            require(visible.stream().anyMatch(unit -> !unit.isText()), "provider_did_not_choose_a_real_sticker");
            if (!Boolean.getBoolean("huhutalk.acceptanceOrderedGroupMedia")) {
                orderedPreview = null;
                return;
            }
            PhoneOverlay.popPage();
            var sticker = net.minecraft.resources.ResourceLocation.parse(
                    "touhou_little_maid:textures/chat_bubble/maid_emoji/emoji_07.png");
            try (var input = mc.getResourceManager().open(sticker)) {
                groupUpload = GroupMediaClient.send(group.id(), MessageType.STICKER, "捧腹大笑", input.readAllBytes());
            }
        }

        private void advanceGroupMedia(Minecraft mc) throws ReflectiveOperationException, IOException {
            if (!groupUpload.isDone() || PhoneOverlay.getCurrentPage() != groupChat) return;
            groupUpload.join();
            var field = GroupChatPage.class.getDeclaredField("messages");
            field.setAccessible(true);
            var rows = ((Map<?, ?>) field.get(groupChat)).values().stream().map(Message.class::cast).toList();
            if (groupSource == 0) {
                var source = rows.stream().filter(row -> row.type() == MessageType.STICKER
                        && row.sender().kind() == com.huhutalk.common.chat.GroupChat.Kind.PLAYER).findFirst().orElse(null);
                if (source == null) return;
                groupSource = source.sequence();
                PacketDistributor.sendToServer(request(Action.SEND, group.id(),
                        "有谁愿意发一张捧腹大笑的表情包？选一位发刚才那张就好，不用发文字。", List.of()).payload());
                return;
            }
            if (groupSticker == null) {
                groupSticker = rows.stream().filter(row -> row.sequence() > groupSource
                        && row.type() == MessageType.STICKER
                        && row.sender().kind() == com.huhutalk.common.chat.GroupChat.Kind.MAID).findFirst().orElse(null);
                if (groupSticker == null) return;
            }
            if (++groupMediaFrames < 40) return;
            require(groupSticker.replyTurn() != null, "live_group_sticker_missing_turn_id");
            capture(mc, "ordered-group-reaction.png");
            write("ordered-group-reaction.json", Map.of("playerStickerSequence", groupSource, "reply", groupSticker));
            orderedPreview = null;
        }

        private static void capture(Minecraft mc, String file) throws IOException {
            try (var screenshot = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                screenshot.writeToFile(output().resolve(file));
            }
        }
    }

    private record ImageUpload(UUID group, byte[] png, CompletableFuture<Void> result) {}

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
        long discussionEarliest;
        Message foxMemory;
        Message seedlingMemory;
        int playerBudgetUsed;
        boolean openingAttempted;
        long imageEarliest;
        long imageSequence;
        ImageUpload imageUpload;
        long directorQuietSince;
        long autonomyStartedAt;
        long autonomyQuietSince;
        int autonomyPaidCalls;
        final List<EntityMaid> finalMaids = new ArrayList<>();
        final List<FinalCase> cases = new ArrayList<>();
        final Map<String, Object> finalResults = new LinkedHashMap<>();
        long caseAt;
        long caseStart;
        long lastActivity;
        int caseIndex;
        long autoStarted;
        long autoQuiet;
        UUID lastAutoOperation;
        boolean relatedInterrupt;
        boolean unrelatedInterrupt;
        boolean sharedBudgetReached;
        boolean budgetSecondEnabled;
        long enableSecondaryAt;
        long seedAt;
        int seedCount;
        final List<Response> seedReceipts = new ArrayList<>();
        long lastAutonomySample;
        Group invitingGroup;
        long waitingSince;
        boolean waitingReplied;
        long lastAutoCalls;
        VideoDirectorAcceptance videoDirector;
        SpaceDirectorAcceptance spaceDirector;
        GroupFeedbackAcceptance groupFeedback;
        com.huhutalk.core.social.ReleaseSafetyFixture releaseSafety;
        long unrelatedSentAt;
        boolean mainAutoShot;
        boolean secondaryAutoShot;
        final List<Response> interruptReceipts = new ArrayList<>();

        record FinalCase(String id, String input, boolean mention, boolean changePermission) {}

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
            if (previewFailure instanceof FixtureFailure failure) throw failure;
            if (previewFailure != null) throw new IllegalStateException("Ordered chat preview failed", previewFailure);
            require(System.nanoTime() < deadline, "timeout_" + phase.name().toLowerCase(java.util.Locale.ROOT));
            drainClient();
            if (peer != null) peer.drain();
            updateTrace();
            switch (phase) {
                case SETUP -> {
                    if (finalSuite()) finalSetup();
                    else setup();
                }
                case FINAL_CREATE_FIRST, FINAL_CREATE_SECOND, FINAL_SEND, FINAL_COLLECT, FINAL_SHOT, FINAL_PRIVATE, FINAL_SEED, FINAL_AUTONOMY ->
                        advanceFinal();
                case CREATE_PLAYER_GROUP -> {
                    var answer = takeClient();
                    if (answer == null) return;
                    playerGroup = addPeerMaid(answer);
                    if (Boolean.getBoolean("huhutalk.acceptanceDirectorOnly")) {
                        var payments = GroupChatScheduler.payments(server);
                        payments.enableSponsor(owner, playerGroup.id(), 12);
                        var settings = GroupChatService.readOrdinaryParticipation(owner, playerGroup.id());
                        settings = GroupChatService.updateOrdinaryParticipation(owner, playerGroup.id(),
                                settings.version(), OrdinaryMode.SMART, List.of());
                        require(settings.mode() == OrdinaryMode.SMART && settings.effectiveCapacity() == 2,
                                "director_smart_sponsor_unavailable");
                        sendClient(request(Action.SEND, playerGroup.id(), directorQuestion(), List.of()));
                        moveTo(Phase.DIRECTOR_TURN, 180);
                        return;
                    }
                    var seeded = peer.ask(request(Action.SEND, playerGroup.id(), PUBLIC_FACT, List.of()));
                    require(ok(seeded) && seeded.messages().size() == 1
                            && seeded.messages().getFirst().sender().equals(Actor.player(peer.player.getUUID())),
                            "public_seed_transport");
                    transport.put("controlledPublicSeed", seeded.messages().getFirst());
                    moveTo(Phase.PUBLIC_SEED, 15);
                }
                case DIRECTOR_TURN -> {
                    var answer = takeClient();
                    if (answer != null) {
                        require(ok(answer) && answer.messages().size() == 1, "director_client_send_rejected");
                        transport.put("actualClientSendReceipt", answer.messages().getFirst());
                    }
                    if (waitRequest != null) return;
                    var committed = GroupChatService.maidHistory(server, wineFox, playerGroup.id(), 0).messages();
                    var ledger = GroupChatScheduler.payments(server).ledger().stream()
                            .filter(entry -> playerGroup.id().equals(entry.group())).toList();
                    if (ledger.stream().anyMatch(entry -> entry.status() == GroupPaymentService.Status.FAILED)) {
                        write("group-director-live.json", Map.of("clientPublicMessages", committed, "ledger", ledger));
                        throw new FixtureFailure("director_provider_failure");
                    }
                    long lastReply = ledger.stream().filter(entry -> entry.stage() == GroupPaymentService.Stage.REPLY
                                    && entry.settledAt() != null)
                            .mapToLong(GroupPaymentService.Entry::settledAt).max().orElse(Long.MAX_VALUE);
                    var lastJudgment = ledger.stream()
                            .filter(entry -> entry.stage() == GroupPaymentService.Stage.JUDGMENT
                                    && entry.submittedAt() != null && entry.submittedAt() >= lastReply
                                    && entry.status() == GroupPaymentService.Status.SUCCEEDED)
                            .mapToLong(GroupPaymentService.Entry::submittedAt).max().orElse(-1);
                    if (directorActors(committed).size() < 2 || lastJudgment < lastReply
                            || ledger.stream().anyMatch(entry -> entry.settledAt() == null)) {
                        directorQuietSince = 0;
                        return;
                    }
                    if (directorQuietSince == 0) directorQuietSince = System.nanoTime();
                    if (System.nanoTime() - directorQuietSince < Duration.ofSeconds(5).toNanos()) return;
                    sendClient(request(Action.HISTORY, playerGroup.id(), "", List.of()));
                    moveTo(Phase.DIRECTOR_HISTORY, 20);
                }
                case DIRECTOR_HISTORY -> {
                    var answer = takeClient();
                    if (answer == null) return;
                    verifyDirector(answer);
                    if (ordered()) {
                        orderedPreview = new OrderedPreview(playerGroup, wineFoxActor.id().toString(), answer.messages());
                        moveTo(Phase.ORDERED_PREVIEW, 110);
                    } else if (Boolean.getBoolean("huhutalk.acceptanceDirectorAutonomous")) {
                        policy.setWorld(worldPolicy(12).withFreeWorld(true));
                        autonomyStartedAt = System.currentTimeMillis();
                        sendClient(updateScheduling(playerGroup, PLAYER_SCHEDULING, OPENING_SCHEDULING));
                        moveTo(Phase.DIRECTOR_AUTONOMY, 160);
                    } else {
                        finish(null);
                    }
                }
                case ORDERED_PREVIEW -> {
                    if (orderedPreview != null) return;
                    checks.put("ordered-group-private", true);
                    finish(null);
                }
                case DIRECTOR_AUTONOMY -> {
                    var answer = takeClient();
                    if (answer != null) {
                        require(ok(answer) && OPENING_SCHEDULING.equals(answer.scheduling()), "director_opening_save_failed");
                    }
                    if (waitRequest != null) return;
                    var ledger = GroupChatScheduler.payments(server).ledger().stream()
                            .filter(entry -> playerGroup.id().equals(entry.group())
                                    && entry.trigger() == com.huhutalk.core.social.GroupDialogueScheduler.Trigger.IDLE
                                    && entry.reservedAt() >= autonomyStartedAt).toList();
                    if (ledger.isEmpty()) return;
                    if (ledger.stream().anyMatch(entry -> entry.status() == GroupPaymentService.Status.FAILED)) {
                        write("group-director-autonomous.json", Map.of("ledger", ledger));
                        throw new FixtureFailure("director_autonomous_provider_failure");
                    }
                    if (ledger.size() != autonomyPaidCalls || ledger.stream().anyMatch(entry -> entry.settledAt() == null)) {
                        autonomyQuietSince = 0;
                        autonomyPaidCalls = ledger.size();
                        return;
                    }
                    if (autonomyQuietSince == 0) autonomyQuietSince = System.nanoTime();
                    if (System.nanoTime() - autonomyQuietSince < Duration.ofSeconds(7).toNanos()) return;
                    var eventFile = root.resolve("huhutalk-group-event-budget.json");
                    require(Files.isRegularFile(eventFile), "autonomous_event_budget_missing");
                    var entries = JsonParser.parseString(Files.readString(eventFile)).getAsJsonObject().getAsJsonObject("entries");
                    var status = entries.entrySet().stream().map(row -> row.getValue().getAsJsonObject().get("status").getAsString()).toList();
                    var history = GroupChatService.maidHistory(server, wineFox, playerGroup.id(), 0).messages();
                    write("group-director-autonomous.json", Map.of("history", history, "ledger", ledger,
                            "eventStatuses", status, "quietMillis", Duration.ofNanos(System.nanoTime() - autonomyQuietSince).toMillis()));
                    require(ledger.stream().anyMatch(entry -> entry.stage() == GroupPaymentService.Stage.JUDGMENT
                            && entry.status() == GroupPaymentService.Status.SUCCEEDED), "autonomous_director_missing");
                    require(status.size() == 1 && (status.contains("USED") || status.contains("ENDED")),
                            "autonomous_event_multiple_or_unsettled");
                    checks.put("group-director-autonomous", true);
                    finish(null);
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
                    sendClient(request(Action.SEND, playerGroup.id(), "你刚才说的是靠水渠的哪半边？", List.of()));
                    moveTo(Phase.FOLLOW_UP_TURN, 85);
                }
                case FOLLOW_UP_TURN -> {
                    var answer = takeClient();
                    if (answer != null) require(ok(answer) && answer.messages().size() == 1, "follow_up_send_rejected");
                    if (waitRequest != null || stops(playerGroup).size() < 3) return;
                    var calls = events(playerGroup, "provider_submitted");
                    var selection = selected(playerGroup).getLast();
                    var result = events(playerGroup, "result").getLast();
                    require(calls.size() == 2 && wineFoxActor.equals(actor(calls.getLast()))
                            && calls.getLast().get("triggerSequence").getAsLong() == 4L
                            && "conversation_follow_up".equals(reason(selection))
                            && selection.get("followUpReplySequence").getAsLong() == 3L
                            && reason(result).equals("committed") && result.get("committedSequence").getAsLong() == 5L,
                            "unmentioned_follow_up_routed_incorrectly");
                    wineFox.getMaidBauble().setStackInSlot(0, ItemStack.EMPTY);
                    sendClient(request(Action.SEND, playerGroup.id(), "那你能再解释一下吗？", List.of()));
                    moveTo(Phase.UNREACHABLE_FOLLOW_UP, 20);
                }
                case UNREACHABLE_FOLLOW_UP -> {
                    var answer = takeClient();
                    if (answer != null) require(ok(answer) && answer.messages().size() == 1, "unreachable_follow_up_send_rejected");
                    if (waitRequest != null || stops(playerGroup).size() < 4) return;
                    var stop = stops(playerGroup).getLast();
                    require(events(playerGroup, "provider_submitted").size() == 2
                            && stop.get("followUpReplySequence").getAsLong() == 5L
                            && "maid_phone_not_equipped".equals(stop.getAsJsonObject("targetOutcomes")
                                    .get(wineFoxActor.id().toString()).getAsString()),
                            "unreachable_follow_up_called_a_provider_or_misreported");
                    sendClient(new Request(UUID.randomUUID(), Action.SEND_MENTIONS, playerGroup.id(), 0,
                            QUESTION, List.of(), null, null, List.of(new Mention(wineFoxActor, 0))));
                    moveTo(Phase.UNREACHABLE_TURN, 20);
                }
                case UNREACHABLE_TURN -> {
                    var answer = takeClient();
                    if (answer != null) require(ok(answer) && answer.messages().size() == 1, "unreachable_send_rejected");
                    if (waitRequest != null || stops(playerGroup).size() < 5) return;
                    require(events(playerGroup, "provider_submitted").size() == 2
                            && "maid_phone_not_equipped".equals(stops(playerGroup).getLast()
                                    .getAsJsonObject("targetOutcomes").get(wineFoxActor.id().toString()).getAsString()),
                            "unreachable_mention_called_a_provider_or_misreported");
                    sendClient(request(Action.SEND, playerGroup.id(), "大家，今天东边小麦哪半边浇过水？", List.of()));
                    moveTo(Phase.ORDINARY_TURN, 85);
                }
                case ORDINARY_TURN -> {
                    var answer = takeClient();
                    if (answer != null) require(ok(answer) && answer.messages().size() == 1, "ordinary_send_rejected");
                    if (waitRequest != null || stops(playerGroup).size() < 6) return;
                    var dispatched = events(playerGroup, "provider_submitted");
                    require(dispatched.size() == 3 && actor(dispatched.getLast()).equals(seedlingActor)
                            && !stops(playerGroup).getLast().has("targetOutcomes"), "ordinary_turn_selection_changed");
                    budget.put("playerProviderCalls", callCounts(dispatched));
                    wineFox.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
                    foxMemory = GroupChatService.sendAsMaid(server, wineFox, playerGroup.id(), UUID.randomUUID(),
                            "旧风车旁边可以摆花盆。");
                    seedlingMemory = GroupChatService.sendAsMaid(server, seedling, playerGroup.id(), UUID.randomUUID(),
                            "旧风车朝向东边的水渠。");
                    for (int i = 0; i < 12; i++) {
                        GroupChatService.sendAsMaid(server, wineFox, playerGroup.id(), UUID.randomUUID(), "……");
                    }
                    discussionEarliest = dispatched.getLast().get("timestampMillis").getAsLong() + 21_000;
                    moveTo(Phase.DISCUSSION_COOLDOWN, 30);
                }
                case DISCUSSION_COOLDOWN -> {
                    if (System.currentTimeMillis() < discussionEarliest) return;
                    sendClient(request(Action.SEND, playerGroup.id(), OPEN_QUESTION, List.of()));
                    moveTo(Phase.DISCUSSION_TURNS, 140);
                }
                case DISCUSSION_TURNS -> {
                    var answer = takeClient();
                    if (answer != null) require(ok(answer) && answer.messages().size() == 1, "open_discussion_send_rejected");
                    if (waitRequest != null || stops(playerGroup).size() < 7) return;
                    verifyDiscussion();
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
                    write("group-director-observation.json", Map.of(
                            "scope", "existing real-provider opening scenario",
                            "clientPublicMessages", answer.messages(),
                            "distinctPublicActors", answer.messages().stream().map(Message::sender).distinct().count(),
                            "providerSubmissions", events(openingGroup, "provider_submitted"),
                            "providerResults", events(openingGroup, "result"),
                            "paymentReceipts", readRequests(root),
                            "stickerSequences", answer.messages().stream()
                                    .filter(message -> message.type() == com.huhutalk.common.chat.GroupChat.MessageType.STICKER)
                                    .map(Message::sequence).toList()));
                    verifyOpening(answer.messages());
                    imageEarliest = System.currentTimeMillis() + Duration.ofSeconds(21).toMillis();
                    moveTo(Phase.IMAGE_COOLDOWN, 35);
                }
                case IMAGE_COOLDOWN -> {
                    if (System.currentTimeMillis() < imageEarliest) return;
                    imageSequence = GroupChatService.maidHistory(server, wineFox, playerGroup.id(), 0)
                            .messages().getLast().sequence() + 1;
                    imageUpload = new ImageUpload(playerGroup.id(), visionPng(), new CompletableFuture<>());
                    Files.write(output().resolve("group-vision-input.png"), imageUpload.png());
                    outboundImage = imageUpload;
                    moveTo(Phase.IMAGE_TURN, 190);
                }
                case IMAGE_TURN -> {
                    require(!imageUpload.result().isCompletedExceptionally(), "group_image_upload_rejected");
                    if (!imageUpload.result().isDone() || imageEvents("stop").isEmpty()) return;
                    verifyVision();
                    finish(null);
                }
            }
        }

        void finalSetup() throws IOException {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            policy.setWorld(new WorldPolicy(Activity.ACTIVE, 64)
                    .withFreeWorld(true).withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, false)));
            Files.writeString(root.resolve("huhutalk_group_scheduling.json"), JSON.toJson(Map.of(
                    "autonomousEnabled", false, "playerRounds", 2, "autonomousRounds", 2,
                    "autonomousGroups", Set.of(), "disabledMaids", Set.of(), "disabledGroups", Set.of())));
            var level = owner.serverLevel();
            var origin = owner.blockPosition().atY(Math.max(96, owner.blockPosition().getY() + 6));
            for (var pos : net.minecraft.core.BlockPos.betweenClosed(origin.offset(-12, -1, -12), origin.offset(12, -1, 12))) {
                level.setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
            }
            owner.teleportTo(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            var names = List.of("酒狐", "禾苗", "铃兰", "小满");
            var roles = List.of("性格直爽，喜欢新的点子，尊重大家的意愿。",
                    "说话认真，熟悉作物，喜欢核对实际情况。",
                    "轻快好奇，经常接同伴的话，也能提出不同意见。",
                    "谨慎但爱开玩笑，不把推测当成事实。");
            for (int index = 0; index < names.size(); index++) {
                var maid = maid(level, owner, names.get(index), roles.get(index));
                finalMaids.add(maid);
                maid.setNoAi(false);
                var pos = origin.offset(index == 2 ? 8 : index - 2, 0, index + 2);
                maid.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
                maid.setOrderedToSit(false);
                require(level.addFreshEntity(maid), "final_maid_spawn_failed");
                var ai = maid.getAiChatManager();
                require(ai.getLLMSite() instanceof LLMOpenAISite site && official(site)
                        && MODEL.equals(ai.getLLMModel()), "final_real_provider_unavailable");
                if (index == 1) {
                    maid.setTask(com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager.findTask(
                            net.minecraft.resources.ResourceLocation.parse("touhou_little_maid:farm")).orElseThrow());
                    maid.setHomeModeEnable(true);
                    maid.getSchedulePos().setHomeModeEnable(maid, pos);
                    for (var plot : net.minecraft.core.BlockPos.betweenClosed(pos.offset(-2, 0, -2), pos.offset(2, 0, -1))) {
                        level.setBlockAndUpdate(plot.below(), Blocks.FARMLAND.defaultBlockState());
                        level.setBlockAndUpdate(plot, Blocks.WHEAT.defaultBlockState().setValue(
                                net.minecraft.world.level.block.CropBlock.AGE, 7));
                    }
                }
                setFinalOuting(index, index != 3);
            }
            wineFox = finalMaids.getFirst();
            seedling = finalMaids.get(1);
            wineFoxActor = actor(wineFox);
            seedlingActor = actor(seedling);
            sendClient(request(Action.CREATE, null, "东边试验田", finalMaids.stream().map(SocialGroupAcceptanceDriver::actor).toList()));
            moveTo(Phase.FINAL_CREATE_FIRST, 35);
        }

        void setFinalOuting(int index, boolean allow) throws IOException {
            var maid = finalMaids.get(index);
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), actor(maid).id().toString());
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(
                    new SocialPolicyStore.ActivityPermissions(allow, false)));
        }

        void tuneFinalGroup(Group group) throws IOException {
            GroupChatScheduler.payments(server).enableSponsor(owner, group.id(), 80);
            var settings = GroupChatService.readOrdinaryParticipation(owner, group.id());
            var result = GroupChatService.updateOrdinaryParticipation(owner, group.id(),
                    settings.version(), OrdinaryMode.SMART, List.of());
            require(result.mode() == OrdinaryMode.SMART, "final_smart_not_enabled");
        }

        void advanceFinal() throws IOException {
            switch (phase) {
                case FINAL_CREATE_FIRST -> {
                    var reply = takeClient();
                    if (reply == null) return;
                    require(ok(reply) && reply.groups().getFirst().members().size() == 5, "final_main_group_not_four_maids");
                    playerGroup = reply.groups().getFirst();
                    if (Boolean.getBoolean("huhutalk.acceptanceReleaseSafety")) {
                        tuneFinalGroup(playerGroup);
                        releaseSafety = new com.huhutalk.core.social.ReleaseSafetyFixture(owner, playerGroup,
                                wineFoxActor, output(), text -> sendClient(request(Action.SEND, playerGroup.id(),
                                        text, List.of())));
                        moveTo(Phase.FINAL_SEND, 120);
                        return;
                    }
                    if (GroupFeedbackAcceptance.enabled()) {
                        tuneFinalGroup(playerGroup);
                        groupFeedback = new GroupFeedbackAcceptance(playerGroup, wineFoxActor, output());
                        moveTo(Phase.FINAL_SEND, 110);
                        return;
                    }
                    if (SpaceDirectorAcceptance.enabled()) {
                        spaceDirector = new SpaceDirectorAcceptance(server, owner, finalMaids, output());
                        moveTo(Phase.FINAL_SEND, 230);
                        return;
                    }
                    if (VideoDirectorAcceptance.enabled()) {
                        videoDirector = new VideoDirectorAcceptance(server, owner, playerGroup, output());
                        tuneFinalGroup(playerGroup);
                        moveTo(Phase.FINAL_SEND, 380);
                        return;
                    }
                    tuneFinalGroup(playerGroup);
                    sendClient(request(Action.CREATE, null, "谷仓闲聊", List.of(wineFoxActor, seedlingActor)));
                    moveTo(Phase.FINAL_CREATE_SECOND, 35);
                }
                case FINAL_CREATE_SECOND -> {
                    var reply = takeClient();
                    if (reply == null) return;
                    require(ok(reply), "final_second_group_rejected");
                    openingGroup = reply.groups().getFirst();
                    tuneFinalGroup(openingGroup);
                    write("final-world.json", Map.of("main", playerGroup, "secondary", openingGroup, "world", policy.world(),
                            "actors", FinalDirectorFixtureAccess.actors(server, playerGroup, finalMaids)));
                    if (Boolean.getBoolean("huhutalk.acceptanceFinalBudget")
                            || Boolean.getBoolean("huhutalk.acceptanceFinalAutonomy")) {
                        for (var group : List.of(playerGroup, openingGroup)) {
                            var settings = GroupChatService.readOrdinaryParticipation(owner, group.id());
                            GroupChatService.updateOrdinaryParticipation(owner, group.id(), settings.version(),
                                    OrdinaryMode.SELECTED, List.of());
                        }
                        seedAt = System.currentTimeMillis() + 1300;
                        moveTo(Phase.FINAL_SEED, 30);
                        return;
                    }
                    if (Boolean.getBoolean("huhutalk.acceptanceDirectorReviewR1")) {
                        cases.addAll(List.of(
                                new FinalCase("R1-state", "你们都在干嘛呢？", false, false),
                                new FinalCase("R1-picnic", "你们要不要自己组织一次野餐？", false, false),
                                new FinalCase("R1-switch", "我刚挖到钻石了！帮我想个给第一块钻石取的名字。", false, false),
                                new FinalCase("R1-simple", "一加一等于几？", false, false)));
                        moveTo(Phase.FINAL_SEND, 30);
                        return;
                    }
                    cases.addAll(List.of(
                            new FinalCase("S01", "你们都在干嘛呢？", false, false),
                            new FinalCase("S02a", "@酒狐 今天你想先喝水还是喝茶？", true, false),
                            new FinalCase("S02b", "@酒狐 一加一等于几？", true, false),
                            new FinalCase("S02c", "@酒狐 给我想一个麦田的名字。", true, false),
                            new FinalCase("S03a", "你们要不要自己组织一次野餐？", false, false),
                            new FinalCase("S03b", "现在呢？你们谁能自己组织野餐？说说此刻的情况。", false, true),
                            new FinalCase("S07a", "Minecraft 里普通小麦种子可以种在耕地上吗？", false, false),
                            new FinalCase("S07b", "种田时你们更喜欢一大片全种小麦，还是留几块种别的？可以不同意。", false, false),
                            new FinalCase("S07c", "我们想把谷仓旁的空地做成大家都愿意来的地方，要能歇脚、做工，也保留种田。你们各有什么折中办法？", false, false)));
                    moveTo(Phase.FINAL_SEND, 30);
                }
                case FINAL_SEED -> seedAutonomyHistory();
                case FINAL_SEND -> {
                    if (releaseSafety != null) {
                        takeClient();
                        if (releaseSafety.sample()) {
                            finalResults.put("releaseSafety", "release-safety.json");
                            checks.put("group-final-evidence", true);
                            finish(null);
                        }
                    } else if (groupFeedback != null) {
                        if (groupFeedback.sample()) {
                            finalResults.put("groupFeedback", "foreground and outside audio, maid typing animation");
                            checks.put("group-final-evidence", true);
                            finish(null);
                        }
                    } else if (spaceDirector != null) {
                        if (spaceDirector.sample()) {
                            finalResults.put("spaceDirector", "actual social model and phone-space evidence recorded");
                            checks.put("group-final-evidence", true);
                            finish(null);
                        }
                    } else if (videoDirector == null) startFinalCase();
                    else if (videoDirector.sample()) {
                        finalResults.put("videoDirector", "actual client, provider and group-video evidence recorded");
                        checks.put("group-final-evidence", true);
                        finish(null);
                    }
                }
                case FINAL_COLLECT -> collectFinalCase();
                case FINAL_SHOT -> {
                    if (finalShot == null || !finalShot.done) return;
                    finalShot = null;
                    caseIndex++;
                    if (caseIndex < cases.size()) moveTo(Phase.FINAL_SEND, 30);
                    else if (Boolean.getBoolean("huhutalk.acceptanceDirectorReviewR1")) endFinal();
                    else {
                        finalPrivate = new FinalPrivate(wineFoxActor.id().toString());
                        moveTo(Phase.FINAL_PRIVATE, 110);
                    }
                }
                case FINAL_PRIVATE -> {
                    if (finalPrivate != null) return;
                    write("S09-budget-after-private.json", FinalDirectorFixtureAccess.balance(server));
                    if (sharedBudgetReached) endFinal();
                    else startFinalAuto(6);
                }
                case FINAL_AUTONOMY -> watchFinalAuto();
                default -> throw new IllegalStateException("unexpected final phase");
            }
        }

        void startFinalCase() throws IOException {
            var item = cases.get(caseIndex);
            if (item.changePermission()) setFinalOuting(3, true);
            caseAt = System.currentTimeMillis();
            caseStart = clientRows(playerGroup).stream().mapToLong(Message::sequence).max().orElse(0);
            lastActivity = caseAt;
            var receipt = new LinkedHashMap<String, Object>();
            receipt.put("input", item.input());
            receipt.put("group", playerGroup.id());
            receipt.put("sentAt", caseAt);
            receipt.put("beforeEventBudget", FinalDirectorFixtureAccess.balance(server));
            receipt.put("beforeSponsor", GroupChatScheduler.payments(server).sponsorStatus(owner, playerGroup.id(), true));
            receipt.put("beforeActors", FinalDirectorFixtureAccess.actors(server, playerGroup, finalMaids));
            finalResults.put(item.id(), receipt);
            var payload = item.mention()
                    ? new Request(UUID.randomUUID(), Action.SEND_MENTIONS, playerGroup.id(), 0, item.input(),
                            List.of(), null, null, List.of(new Mention(wineFoxActor, 0)))
                    : request(Action.SEND, playerGroup.id(), item.input(), List.of());
            receipt.put("playerRequest", payload.id());
            sendClient(payload);
            moveTo(Phase.FINAL_COLLECT, 115);
        }

        List<Message> clientRows(Group group) {
            return clientPushes.stream().filter(response -> response.groups().stream().anyMatch(row -> row.id().equals(group.id())))
                    .flatMap(response -> response.messages().stream()).distinct()
                    .sorted(java.util.Comparator.comparingLong(Message::sequence)).toList();
        }

        List<GroupPaymentService.Entry> finalLedger(Group group, long start) throws IOException {
            return GroupChatScheduler.payments(server).ledger().stream()
                    .filter(row -> row.group().equals(group.id()) && row.reservedAt() >= start)
                    .sorted(java.util.Comparator.comparingLong(GroupPaymentService.Entry::reservedAt)).toList();
        }

        @SuppressWarnings("unchecked")
        void collectFinalCase() throws IOException {
            var item = cases.get(caseIndex);
            var receipt = (Map<String, Object>) finalResults.get(item.id());
            var response = takeClient();
            if (response != null) receipt.put("clientSend", response);
            var ledger = finalLedger(playerGroup, caseAt);
            var rows = clientRows(playerGroup).stream().filter(row -> row.sequence() > caseStart).toList();
            String cycle = FinalDirectorFixtureAccess.state(server, playerGroup);
            long now = System.currentTimeMillis();
            long mostRecent = ledger.stream().mapToLong(row -> row.settledAt() == null ? row.reservedAt() : row.settledAt())
                    .max().orElse(caseAt);
            mostRecent = Math.max(mostRecent, rows.stream().mapToLong(Message::timestampMillis).max().orElse(caseAt));
            lastActivity = Math.max(lastActivity, mostRecent);
            boolean pending = ledger.stream().anyMatch(row -> row.status() == GroupPaymentService.Status.RESERVED
                    || row.status() == GroupPaymentService.Status.UNKNOWN);
            if (waitRequest != null || now - caseAt < 4000 || pending && now - caseAt < 65000 || now - lastActivity < 1800) return;
            if (cycle.equals("CONTINUING") && now - caseAt < 55000) return;
            if (rows.stream().noneMatch(row -> row.sender().kind() == com.huhutalk.common.chat.GroupChat.Kind.MAID)
                    && now - caseAt < 16000) return;
            var first = rows.stream().filter(row -> row.sender().kind() == com.huhutalk.common.chat.GroupChat.Kind.MAID)
                    .findFirst().orElse(null);
            receipt.put("firstReplyDelayMs", first == null ? null :
                    Math.max(0L, (first.replyTurn() == null ? first.timestampMillis()
                    : receivedAt.getOrDefault(first.replyTurn(), first.timestampMillis())) - caseAt));
            receipt.put("clientRows", rows);
            receipt.put("ledger", ledger);
            receipt.put("cycle", FinalDirectorFixtureAccess.cycle(server, playerGroup));
            receipt.put("state", cycle);
            receipt.put("afterEventBudget", FinalDirectorFixtureAccess.balance(server));
            receipt.put("afterSponsor", GroupChatScheduler.payments(server).sponsorStatus(owner, playerGroup.id(), true));
            receipt.put("screenshot", item.id() + ".png");
            write("final-cases.json", finalResults);
            if (item.id().startsWith("S02") && !item.id().equals("S02c")) {
                receipt.remove("screenshot"); // Send the next point-name prompt without UI navigation delay.
                caseIndex++;
                moveTo(Phase.FINAL_SEND, 30);
                return;
            }
            finalShot = new FinalShot(playerGroup, item.id() + ".png");
            moveTo(Phase.FINAL_SHOT, 25);
        }

        void seedAutonomyHistory() throws IOException {
            var result = takeClient();
            if (result != null) {
                require(ok(result), "autonomy_seed_rejected_" + result.status());
                seedReceipts.add(result);
                write("final-player-seeds.json", seedReceipts);
            }
            if (waitRequest != null || System.currentTimeMillis() < seedAt) return;
            if (seedCount == 0) {
                sendClient(request(Action.SEND, playerGroup.id(),
                        "试验田的小麦熟了，禾苗负责农田。我先去忙一会儿，晚点再回来听你们聊麦田或午饭。", List.of()));
            } else if (seedCount == 1) {
                sendClient(request(Action.SEND, openingGroup.id(),
                        "我先离开一下。今晚想做点吃的，晚点再回来听听你们想吃什么。", List.of()));
            } else {
                tuneFinalGroup(playerGroup);
                tuneFinalGroup(openingGroup);
                startFinalAuto(Boolean.getBoolean("huhutalk.acceptanceFinalBudget") ? 2 : 6);
                return;
            }
            seedCount++;
            seedAt = System.currentTimeMillis() + 2200;
        }

        void startFinalAuto(int slots) throws IOException {
            FinalDirectorFixtureAccess.setLimit(server, slots);
            enableFinalOpening(playerGroup);
            autoStarted = System.currentTimeMillis();
            if (slots != 2) enableSecondaryAt = autoStarted + 3000;
            autoQuiet = 0;
            moveTo(Phase.FINAL_AUTONOMY, 420);
        }

        void enableFinalOpening(Group group) throws IOException {
            var read = GroupChatService.autonomy(owner, new com.huhutalk.network.GroupAutonomyPayloads.Request(
                    UUID.randomUUID(), group.id(), null, null));
            GroupChatService.autonomy(owner, new com.huhutalk.network.GroupAutonomyPayloads.Request(
                    UUID.randomUUID(), group.id(), read.snapshot(), new com.huhutalk.common.chat.GroupChat.AutonomyProfile(20, false, 0)));
            GroupChatService.handle(owner, updateScheduling(group, new Scheduling(false, 2, 2), new Scheduling(true, 2, 2)));
        }

        void watchFinalAuto() throws IOException {
            if (finalShot != null && finalShot.done) finalShot = null;
            var first = finalLedger(playerGroup, autoStarted);
            var second = finalLedger(openingGroup, autoStarted);
            var now = System.currentTimeMillis();
            if (enableSecondaryAt > 0 && now >= enableSecondaryAt) {
                enableFinalOpening(openingGroup);
                enableSecondaryAt = 0;
            }
            var file = root.resolve("huhutalk-group-event-budget.json");
            var events = Files.exists(file) ? JsonParser.parseString(Files.readString(file)) : null;
            var trace = new LinkedHashMap<String, Object>();
            trace.put("budget", FinalDirectorFixtureAccess.balance(server));
            trace.put("events", events);
            trace.put("mainLedger", first);
            trace.put("secondaryLedger", second);
            trace.put("mainClientRows", clientRows(playerGroup));
            trace.put("secondaryClientRows", clientRows(openingGroup));
            trace.put("mainCycle", FinalDirectorFixtureAccess.cycle(server, playerGroup));
            trace.put("secondaryCycle", FinalDirectorFixtureAccess.cycle(server, openingGroup));
            trace.put("at", now);
            if (now - lastAutonomySample >= 1000) {
                lastAutonomySample = now;
                write("final-autonomy.json", trace);
                Files.writeString(output().resolve("final-autonomy-timeline.jsonl"),
                        new Gson().toJson(Map.of("time", now, "budget", FinalDirectorFixtureAccess.balance(server),
                                "mainState", FinalDirectorFixtureAccess.state(server, playerGroup),
                                "secondaryState", FinalDirectorFixtureAccess.state(server, openingGroup),
                                "mainCalls", first.size(), "secondaryCalls", second.size())) + "\n",
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            }
            if (events == null) return;
            if (finalShot == null && !mainAutoShot && clientRows(playerGroup).stream().anyMatch(row ->
                    row.timestampMillis() >= autoStarted && row.sender().kind() == com.huhutalk.common.chat.GroupChat.Kind.MAID)) {
                finalShot = new FinalShot(playerGroup, "S04-main.png");
                mainAutoShot = true;
            }
            if (finalShot == null && !secondaryAutoShot && clientRows(openingGroup).stream().anyMatch(row ->
                    row.timestampMillis() >= autoStarted && row.sender().kind() == com.huhutalk.common.chat.GroupChat.Kind.MAID)) {
                finalShot = new FinalShot(openingGroup, "S04-secondary.png");
                secondaryAutoShot = true;
            }
            var records = events.getAsJsonObject().getAsJsonObject("entries").asMap();
            long settled = records.values().stream().filter(v -> v.getAsJsonObject().get("status").getAsString().equals("USED")).count();
            boolean busy = first.stream().anyMatch(row -> row.status() == GroupPaymentService.Status.RESERVED || row.status() == GroupPaymentService.Status.UNKNOWN)
                    || second.stream().anyMatch(row -> row.status() == GroupPaymentService.Status.RESERVED || row.status() == GroupPaymentService.Status.UNKNOWN);
            if (Boolean.getBoolean("huhutalk.acceptanceFinalBudget")) {
                if (!budgetSecondEnabled && settled == 1 && !busy) {
                    GroupChatService.handle(owner, updateScheduling(playerGroup,
                            new Scheduling(true, 2, 2), new Scheduling(false, 2, 2)));
                    enableSecondaryAt = now + 3000;
                    budgetSecondEnabled = true;
                }
                if (settled < 2 || busy) { autoQuiet = 0; return; }
                if (autoQuiet == 0) autoQuiet = now;
                if (now - autoQuiet < 23000) return;
                sharedBudgetReached = true;
                cases.add(new FinalCase("S08-open", "试验田里大家有什么想补充的？", false, false));
                cases.add(new FinalCase("S08-mention", "@酒狐 你现在方便说句话吗？", true, false));
                moveTo(Phase.FINAL_SEND, 30);
                return;
            }
            if (!waitingReplied) {
                if (invitingGroup == null) {
                    for (var group : List.of(playerGroup, openingGroup)) {
                        if (FinalDirectorFixtureAccess.waitingAutonomous(server, group)) {
                            invitingGroup = group;
                            waitingSince = now;
                            lastAutoCalls = finalLedger(group, autoStarted).size();
                            write("S06-invited.json", Map.of("at", now, "group", group.id(),
                                    "cycle", FinalDirectorFixtureAccess.cycle(server, group), "clientRows", clientRows(group)));
                            if (finalShot == null) finalShot = new FinalShot(group, "S06-invited.png");
                            break;
                        }
                    }
                }
                if (invitingGroup != null && waitRequest == null && now - waitingSince >= 45_000) {
                    var request = request(Action.SEND, invitingGroup.id(), "刚才忙完了，你们想到什么了？", List.of());
                    write("S06-resume.json", Map.of("waitedMillis", now - waitingSince, "callsAtInvitation", lastAutoCalls,
                            "callsBeforeResume", finalLedger(invitingGroup, autoStarted).size(),
                            "input", request.text(), "request", request.id(), "group", invitingGroup.id()));
                    sendClient(request);
                    waitingReplied = true;
                }
            }
            boolean interruptFocused = Boolean.getBoolean("huhutalk.acceptanceFinalUnrelated");
            if (settled >= (interruptFocused ? 1 : 3) && (interruptFocused || !busy) && autoQuiet == 0) autoQuiet = now;
            if (unrelatedSentAt > 0 && now - unrelatedSentAt >= 16000 && !busy) {
                endFinal();
                return;
            }
            if (autoQuiet > 0 && !relatedInterrupt && now - autoQuiet > 6000 && !busy && settled >= 5) {
                endFinal();
                return;
            }
            if (autoQuiet > 0 && waitRequest == null) {
                boolean partialRequired = Boolean.getBoolean("huhutalk.acceptanceDirectorPartialInterrupt");
                var active = java.util.stream.Stream.concat(first.stream(), second.stream()).filter(row -> row.trigger() == com.huhutalk.core.social.GroupDialogueScheduler.Trigger.IDLE
                        && row.stage() == GroupPaymentService.Stage.REPLY && row.status() == GroupPaymentService.Status.UNKNOWN
                        && !row.operationId().equals(lastAutoOperation)
                        && (!partialRequired || row.event().source() == com.huhutalk.core.social.GroupDialogueScheduler.Source.IDLE_EPOCH
                            && clientRows(row.group().equals(playerGroup.id()) ? playerGroup : openingGroup).stream()
                                .anyMatch(message -> message.replyTurn() != null
                                        && message.sequence() >= row.event().sequence())))
                        .findFirst().orElse(null);
                if (active != null && (!relatedInterrupt || !unrelatedInterrupt) && unrelatedSentAt == 0) {
                    var target = active.group().equals(playerGroup.id()) ? playerGroup : openingGroup;
                    lastAutoOperation = active.operationId();
                    boolean unrelated = interruptFocused || relatedInterrupt;
                    String text = unrelated ? "我挖到钻石了！！！" : "顺着你们刚才的话，我想先听听大家各自的理由。";
                    var request = request(Action.SEND, target.id(), text, List.of());
                    String id = unrelated ? "S05-unrelated" : "S05-related";
                    if (finalShot == null) finalShot = new FinalShot(target, id + ".png");
                    finalResults.put(id, Map.of("input", text, "oldInFlight", active, "submittedAt", now,
                            "request", request.id(), "knownClientRows", clientRows(target)));
                    write("final-cases.json", finalResults);
                    if (unrelated) {
                        unrelatedInterrupt = true;
                        if (interruptFocused) unrelatedSentAt = now;
                    } else {
                        relatedInterrupt = true;
                    }
                    sendClient(request);
                }
            }
            var acknowledged = takeClient();
            if (acknowledged != null) {
                interruptReceipts.add(acknowledged);
                write("final-interrupt-receipts.json", interruptReceipts);
            }
            if (autoQuiet > 0 && now - autoQuiet > 135_000 && !busy) endFinal();
        }

        void endFinal() throws IOException {
            write("final-cases.json", finalResults);
            checks.put("group-final-evidence", true);
            finish(null);
        }

        void setup() throws IOException, ReflectiveOperationException {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            policy.setWorld(worldPolicy(0));
            require(readRequests(root).isEmpty(), "template_has_social_requests");
            require(!Files.exists(root.resolve("huhutalk_group_scheduling.jsonl")), "template_has_group_audit");
            Files.writeString(root.resolve("huhutalk_group_scheduling.json"), JSON.toJson(Map.of(
                    "autonomousEnabled", false, "playerRounds", Boolean.getBoolean("huhutalk.acceptanceDirectorOnly")
                            ? PLAYER_SCHEDULING.playerRounds() : BASE_SCHEDULING.playerRounds(),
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
            if (!ordered()) wineFox.getAiChatManager().chatLanguage = "en_us";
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

        List<Actor> directorActors(List<Message> messages) {
            return messages.stream().map(Message::sender)
                    .filter(actor -> actor.equals(wineFoxActor) || actor.equals(seedlingActor)).distinct().toList();
        }

        void verifyDirector(Response answer) throws IOException {
            readTranscripts("director", playerGroup, answer);
            var messages = answer.messages();
            var actors = directorActors(messages);
            var payments = GroupChatScheduler.payments(server);
            var ledger = payments.ledger().stream().filter(entry -> playerGroup.id().equals(entry.group())).toList();
            var sponsor = payments.sponsorStatus(owner, playerGroup.id(), true);
            write("group-director-live.json", Map.of("clientPublicMessages", messages, "publicActors", actors,
                    "ledger", ledger, "sponsorUsed", sponsor.used(), "stops", stops(playerGroup),
                    "observedQuietMillis", Duration.ofNanos(System.nanoTime() - directorQuietSince).toMillis(),
                    "scope", "SMART open question over actual client payload; no sticker selection assertion"));
            require(!messages.isEmpty() && messages.getFirst().sender().equals(Actor.player(owner.getUUID()))
                    && messages.getFirst().text().equals(directorQuestion()), "director_question_missing");
            var settled = ledger.stream().filter(entry -> entry.status() == GroupPaymentService.Status.SUCCEEDED
                    && entry.payerType() == GroupPaymentService.PayerType.SPONSOR
                    && owner.getUUID().equals(entry.payer())
                    && GroupPaymentService.Provider.DEEPSEEK_LLM.id().equals(entry.provider())
                    && entry.usage() != null && entry.usage().totalTokens() != null
                    && entry.usage().totalTokens() > 0).toList();
            require(sponsor.used() > 0 && settled.stream().anyMatch(entry ->
                    entry.stage() == GroupPaymentService.Stage.JUDGMENT), "director_paid_judgment_missing");
            require(actors.size() == 2 && actors.stream().allMatch(actor -> settled.stream().anyMatch(entry ->
                    entry.stage() == GroupPaymentService.Stage.REPLY && actor.id().equals(entry.maid()))),
                    "director_distinct_paid_actors_missing");
            checks.put("group-director-live", true);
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
            require(chineseReply(firstReply.text()), "directed_reply_ignored_player_language");
            require(firstReply.text().contains("右"), "directed_reply_missing_public_fact");
            require(pushed(clientPushes, playerGroup, firstReply) && pushed(peerPushes, playerGroup, firstReply),
                    "group_reply_missing_on_player_delivery");
            checks.put("group-transport", true);
            checks.put("group-transcript", true);
        }

        void verifyDiscussion() throws IOException {
            var dispatches = selected(playerGroup);
            require(dispatches.size() == 5, "open_discussion_expected_two_calls");
            var first = dispatches.get(3);
            var second = dispatches.get(4);
            var history = GroupChatService.maidHistory(server, wineFox, playerGroup.id(), 0).messages();
            var question = history.get(history.size() - 3);
            var firstReply = history.get(history.size() - 2);
            var secondReply = history.getLast();
            require(question.text().equals(OPEN_QUESTION) && !firstReply.sender().equals(secondReply.sender())
                    && firstReply.sender().equals(actor(first)) && secondReply.sender().equals(actor(second))
                    && first.get("openDiscussion").getAsBoolean() && second.get("openDiscussion").getAsBoolean()
                    && visible(first).contains(question.sequence()) && visible(second).contains(question.sequence())
                    && visible(second).getLast() == firstReply.sequence() && secondReply.quote() != null
                    && secondReply.quote().sequence() == firstReply.sequence(), "open_discussion_reply_context");
            for (Message reply : List.of(firstReply, secondReply)) {
                require(reply.text().matches("(?s).*[a-zA-Z]{3,}.*")
                        && reply.text().codePoints().noneMatch(codePoint -> Character.UnicodeScript.of(codePoint)
                        == Character.UnicodeScript.HAN)
                        && !reply.text().contains(PRIVATE_CANARY), "open_discussion_language_or_privacy");
            }
            for (JsonObject selection : List.of(first, second)) {
                var peerMemory = actor(selection).equals(wineFoxActor) ? seedlingMemory : foxMemory;
                require(!visible(selection).contains(peerMemory.sequence())
                        && selection.getAsJsonArray("memoryIds").asList().stream().anyMatch(
                        id -> id.getAsString().equals(playerGroup.id() + ":" + peerMemory.sequence())),
                        "peer_memory_missing_from_request");
            }
            write("group-open-discussion.json", Map.of("question", question, "firstReply", firstReply,
                    "secondReply", secondReply, "selections", List.of(first, second)));
            var kicked = peer.ask(request(Action.KICK, playerGroup.id(), "", List.of(wineFoxActor)));
            require(kicked.status() == Status.DENIED, "non_owner_removed_group_maid");
            write("group-maid-memory.json", Map.of("sourceMessages", List.of(foxMemory, seedlingMemory),
                    "selections", List.of(first, second), "unauthorizedRemoval", kicked.status()));
            checks.put("group-open-discussion", true);
            checks.put("group-maid-memory", true);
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

        List<JsonObject> imageEvents(String event) {
            return events(playerGroup, event).stream().filter(line -> line.has("triggerSequence")
                    && line.get("triggerSequence").getAsLong() == imageSequence).toList();
        }

        void verifyVision() throws IOException {
            var history = GroupChatService.maidHistory(server, wineFox, playerGroup.id(), 0).messages();
            var turn = history.stream().filter(message -> message.sequence() >= imageSequence).toList();
            var visionAttempts = imageEvents("vision_attempt");
            var visionResults = imageEvents("vision_result");
            var replies = imageEvents("provider_submitted");
            write("group-vision.json", Map.of("turn", turn, "visionAttempts", visionAttempts,
                    "visionResults", visionResults, "replyCalls", replies, "expectedImageSign", IMAGE_SIGN));
            require(!turn.isEmpty() && turn.getFirst().type() == MessageType.IMAGE
                    && turn.getFirst().text().equals(IMAGE_CAPTION)
                    && turn.stream().skip(1).allMatch(message -> !message.sender().equals(Actor.player(owner.getUUID()))),
                    "image_did_not_start_its_own_turn");
            require(visionAttempts.size() == 1 && visionResults.size() == 1
                    && reason(visionResults.getFirst()).equals("available")
                    && visionResults.getFirst().get("imageId").getAsString().equals(playerGroup.id() + ":" + imageSequence),
                    "image_observation_missing_or_repeated");
            require(VISION_SITE.equals(visionAttempts.getFirst().get("provider").getAsString())
                    && VISION_MODEL.equals(visionAttempts.getFirst().get("model").getAsString()), "image_vision_route_mismatch");
            require(replies.size() == 2 && !actor(replies.getFirst()).equals(actor(replies.getLast()))
                    && trace.indexOf(visionResults.getFirst()) < trace.indexOf(replies.getFirst()),
                    "image_observation_did_not_feed_both_reply_attempts");
            require(turn.stream().skip(1).anyMatch(message -> {
                String reply = message.text().toLowerCase(Locale.ROOT);
                return chineseReply(reply) && (reply.contains("苦力怕") || reply.contains("爬行者") || reply.contains("creeper"))
                        && reply.matches("(?s).*moss[\\s-]*47.*");
            }), "group_reply_missing_visual_details");
            checks.put("group-vision", true);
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
                if (videoDirector != null) videoDirector.finish();
                if (spaceDirector != null) spaceDirector.finish();
                if (finalSuite()) {
                    write("final-cases.json", finalResults);
                    write("group-final-evidence.json", Map.of("checksRecorded", finalResults.keySet(),
                            "failure", failure == null ? "" : failure));
                }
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
        var expected = finalSuite() ? List.of("group-final-evidence") : ordered() ? List.of("group-director-live", "ordered-group-private")
                : Boolean.getBoolean("huhutalk.acceptanceDirectorAutonomous")
                ? List.of("group-director-live", "group-director-autonomous")
                : Boolean.getBoolean("huhutalk.acceptanceDirectorOnly") ? List.of("group-director-live") : CHECKS;
        for (String id : expected) {
            String file = id + ".json";
            if (!Files.isRegularFile(output().resolve(file))) write(file,
                    Map.of("status", "not_run", "reason", failure == null ? "missing" : failure));
            var evidence = id.equals("group-vision") && Files.isRegularFile(output().resolve("group-vision-input.png"))
                    ? List.of(file, "group-vision-input.png") : List.of(file);
            if (id.equals("ordered-group-private") && Boolean.TRUE.equals(results.get(id))) {
                evidence = List.of(file, "ordered-group.png", "ordered-private.png", "ordered-private-reaction.png",
                        "ordered-private-reaction.json");
                if (Boolean.getBoolean("huhutalk.acceptanceOrderedGroupMedia")) {
                    evidence = new ArrayList<>(evidence);
                    evidence.add("ordered-group-reaction.png");
                    evidence.add("ordered-group-reaction.json");
                }
            }
            checks.put(id, Map.of("status", Boolean.TRUE.equals(results.get(id)) ? "passed" : "failed", "evidence", evidence));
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

    private static byte[] visionPng() throws IOException {
        var image = new BufferedImage(400, 400, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(0xE8E4D8));
            graphics.fillRect(0, 0, 400, 400);
            int[] greens = {0x91C658, 0x68A343, 0x79B74C, 0x9BCD67, 0x579839};
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    graphics.setColor(new Color(greens[(x * 3 + y * 7 + x * y) % greens.length]));
                    graphics.fillRect(72 + 32 * x, 30 + 32 * y, 32, 32);
                }
            }
            graphics.setColor(new Color(0x152514));
            graphics.fillRect(104, 94, 64, 64);
            graphics.fillRect(232, 94, 64, 64);
            graphics.fillRect(168, 158, 64, 64);
            graphics.fillRect(136, 190, 32, 64);
            graphics.fillRect(232, 190, 32, 64);
            graphics.setFont(new Font(Font.MONOSPACED, Font.BOLD, 56));
            int width = graphics.getFontMetrics().stringWidth(IMAGE_SIGN);
            graphics.drawString(IMAGE_SIGN, (400 - width) / 2, 360);
        } finally {
            graphics.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        require(ImageIO.write(image, "png", bytes), "group_vision_fixture_png_write_failed");
        return bytes.toByteArray();
    }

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

    private static boolean chineseReply(String text) {
        long han = text.codePoints().filter(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN).count();
        return han >= 4 && han > LATIN_WORD.matcher(text).results().count();
    }

    private static final class FixtureFailure extends IllegalStateException {
        FixtureFailure(String message) { super(message); }
    }
}
