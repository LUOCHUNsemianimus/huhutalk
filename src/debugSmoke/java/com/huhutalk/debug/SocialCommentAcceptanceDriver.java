package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.MaidSource;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.social.MaidStorageTasks.Target;
import com.huhutalk.core.social.MaidStorageTasks.Todo;
import com.huhutalk.core.social.MaidStorageTasks.Transfer;
import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Request;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.space.SpaceStore;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.mojang.authlib.GameProfile;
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
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.epochDay;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.official;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialCommentAcceptanceDriver {
    private static final String PROFILE = "social-comment";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String LANGUAGE = "zh_cn";
    private static final String SETTING = "酒狐嘴硬、念旧、不爱直说。她熟悉农田，关心熟人但不爱抢别人的话。";
    private static final String FARM_POST = "东边试验田那排小麦还绿着。今天只浇了靠水渠的右半边，留着左半边作对照。";
    private static final String PRIVATE_ITEM = "minecraft:amethyst_shard";
    private static final String PRIVATE_CONTROL_ITEM = "minecraft:echo_shard";
    private static final int POLL = 200;
    private static final int CAP = 5;
    private static final long STEP_TIMEOUT = Duration.ofSeconds(85).toNanos();
    private static final Gson JSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
    private static final List<String> CHECKS = List.of("active-message", "thread-reply", "target-isolation", "comment-budget");

    private static Run run;
    private static volatile boolean stop;
    private static volatile boolean finished;
    private static volatile boolean languageReady;
    private static volatile boolean languageFailed;
    private static boolean languageStarted;
    private static volatile ClientJob<?> job;
    private static ClientJob<?> startedJob;
    private static volatile Scope clientScope;
    private static volatile List<ClientMessage> history = List.of();

    private SocialCommentAcceptanceDriver() {}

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
                && (run == null || maid != run.maid)) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onClient(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (stop) {
            stop = false;
            mc.stop();
            return;
        }
        if (!languageStarted) {
            languageStarted = true;
            var languages = mc.getLanguageManager();
            if (LANGUAGE.equals(languages.getSelected())) {
                languageReady = true;
            } else {
                languages.setSelected(LANGUAGE);
                mc.reloadResourcePacks().whenComplete((ignored, failure) -> {
                    languageReady = failure == null;
                    languageFailed = failure != null;
                });
            }
        }
        var scope = clientScope;
        if (scope == null || mc.player == null || !scope.owner().equals(mc.player.getUUID())) return;
        history = ChatHistoryStorage.getMessages(scope.maidId()).stream()
                .filter(entry -> entry.outingId() != null)
                .map(entry -> new ClientMessage(entry.outingId(), entry.text())).toList();
        var pending = job;
        if (pending != null && pending != startedJob) {
            startedJob = pending;
            pending.start();
        }
    }

    @SubscribeEvent
    public static void onServer(ServerTickEvent.Pre event) {
        var server = event.getServer();
        if (!enabled() || finished || server.isDedicatedServer() || !world(server).equals(expectedWorld())) return;
        var players = server.getPlayerList().getPlayers();
        if (players.size() != 1) return;
        try {
            require(!languageFailed, "client_chinese_resources_failed");
            if (!languageReady) return;
            if (run == null) run = new Run(server, players.getFirst());
            run.tick();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            String code = failure instanceof FixtureFailure ? failure.getMessage() : failure.getClass().getSimpleName();
            try {
                if (run == null) report(Map.of(), code, Map.of());
                else run.finish(code);
            } catch (IOException | RuntimeException evidenceFailure) {
                HuhuTalk.LOGGER.error("Could not save social comment evidence ({})",
                        evidenceFailure.getClass().getSimpleName());
            } finally {
                finished = true;
                stop = true;
            }
        }
    }

    private record ClientMessage(UUID id, String text) {}
    private record ClientJob<T>(Supplier<CompletableFuture<T>> submit, CompletableFuture<T> receipt) {
        void start() {
            try {
                submit.get().whenComplete((value, failure) -> {
                    if (failure == null) receipt.complete(value);
                    else receipt.completeExceptionally(failure);
                });
            } catch (RuntimeException failure) {
                receipt.completeExceptionally(failure);
            }
        }
    }

    @FunctionalInterface
    private interface Action {
        void run() throws IOException, ReflectiveOperationException;
    }

    @FunctionalInterface
    private interface Poll {
        boolean ready() throws IOException, ReflectiveOperationException;
    }

    private record Step(String name, Poll poll) {}
    private record Dispatch(Request request, String input) {}
    private record ModelInput(String instruction, String input) {}
    private record BudgetLine(long admitted, Long observedDispatches, long responsesWithUsage, long reportedTotalTokens) {}

    private static final class Event {
        final String id;
        final String text;
        final boolean peer;
        final boolean automatic;
        final String routing;
        UUID target;
        UUID peerDraft;
        SpaceClient.Draft ownerDraft;
        Comment incoming;
        boolean dispatchObserved;

        Event(String id, String text, boolean peer, boolean automatic, String routing) {
            this.id = id;
            this.text = text;
            this.peer = peer;
            this.automatic = automatic;
            this.routing = routing;
        }
    }

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer owner;
        final ServerLevel level;
        final Path root;
        final SocialPolicyStore policy;
        final long day = epochDay();
        final ArrayDeque<Step> steps = new ArrayDeque<>();
        final Map<String, Boolean> checks = new LinkedHashMap<>();
        final Map<String, Object> active = new LinkedHashMap<>();
        final Map<String, Object> thread = new LinkedHashMap<>();
        final Map<String, Object> isolation = new LinkedHashMap<>();
        final Map<String, Object> budget = new LinkedHashMap<>();
        final Map<UUID, Dispatch> dispatches = new LinkedHashMap<>();
        final Map<UUID, Reply> responses = new LinkedHashMap<>();
        final List<ModelInput> lifeInputs = new ArrayList<>();
        final Map<String, Object> events = new LinkedHashMap<>();
        final SpaceSubject ownerSubject;
        EntityMaid maid;
        Scope scope;
        SpaceSubject maidSubject;
        SpaceStore space;
        Participant peer;
        Post post;
        Comment maidParent;
        Target privateTarget;
        Todo todo;
        boolean privatePending;
        boolean pendingControl;
        boolean activePassed;
        boolean hasThreadReply;
        boolean hasDirectReply;
        int emptyPolls;
        long lastCommentAt;
        long clock = System.currentTimeMillis();
        long deadline = System.nanoTime() + STEP_TIMEOUT;
        long requestedAt;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            this.server = server;
            this.owner = owner;
            level = owner.serverLevel();
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && level == server.overworld(), "isolated_world_mismatch");
            policy = SpaceService.socialPolicy(server);
            policy.setWorld(new WorldPolicy(Activity.ACTIVE, 0));
            require(readRequests(root).isEmpty(), "template_has_social_requests");
            for (var loaded : server.getAllLevels()) {
                for (var entity : loaded.getAllEntities()) {
                    require(!(entity instanceof EntityMaid), "template_maid_already_loaded");
                }
            }
            ownerSubject = SpaceSubject.player(owner.getUUID());
            plan();
        }

        void plan() {
            add("setup", this::setup);
            setting("space-post-off", Field.SPACE_POST, 0, active);
            setting("private-off", Field.PRIVATE_CHAT, 0, active);
            add("seed-private-todo", () -> {
                require(!policy.effective(scope).privateChat() && !policy.effective(scope).spacePost(), "private_setup_gate");
                limit(1);
                recordTransfer(PRIVATE_ITEM);
                privatePending = true;
                todo = todo(PRIVATE_ITEM);
                active.put("blockedTodoBeforeSampling", todo);
                for (int i = 0; i < 3; i++) sample();
                require(todo.equals(todo(PRIVATE_ITEM)) && readRequests(root).isEmpty() && lifeInputs.isEmpty()
                        && history.isEmpty(), "blocked_private_todo_dispatched_or_changed");
                active.put("blockedTodoAfterSampling", todo(PRIVATE_ITEM));
                active.put("blockedPolls", 3);
                active.put("blockedPrivate", Map.of("applications", 3, "admitted", 0, "providerAccess", false));
            });
            setting("private-on", Field.PRIVATE_CHAT, 1, active);
            waitFor("private-delivery", this::privateDelivery);
            setting("private-off-for-space", Field.PRIVATE_CHAT, 0, active);
            add("publish-farm-control", () -> {
                require(!policy.effective(scope).privateChat(), "private_reblock_failed");
                recordTransfer(PRIVATE_CONTROL_ITEM);
                pendingControl = true;
                post = SpaceService.publishMaid(server, maid, UUID.randomUUID(), MaidSource.LIFE_STATUS, FARM_POST, null);
                var read = peer.ask(new C2SSpacePacket.Detail(post.id()));
                require(read instanceof S2CSpacePacket.Details details && details.view().post().equals(post), "peer_farm_post_invisible");
                isolation.put("peerInitialReadback", read);
                isolation.put("farmPost", post);
                isolation.put("farmPostProvenance", "synthetic post through the trusted live-maid LIFE_STATUS publisher, independent of model output");
                isolation.put("pendingPrivateControl", todo(PRIVATE_CONTROL_ITEM));
                limit(2);
            });

            Event question = new Event("owner-question", "酒狐，靠水渠的试验田今天浇的是左半边还是右半边？",
                    false, true, "top_level_on_maid_post");
            scene(question, () -> null, comment -> {
                hasThreadReply = comment != null;
                maidParent = comment;
            });
            replay(question, "replay-after-first-result");
            add("admit-ordinary", () -> limit(3));
            Event ordinary = new Event("peer-ordinary", "路过留个脚印，今晚我要整理自己的矿洞灯笼。",
                    true, true, "different_author_top_level_on_same_post");
            scene(ordinary, () -> null, comment -> {
                if (maidParent == null) maidParent = comment;
            });
            add("allow-negative-control", () -> limit(4));
            Event unrelated = new Event("reply-to-owner", "我是在回你刚才的留言，矿洞灯笼下次一起数。",
                    true, false, "reply_to_player_parent");
            scene(unrelated, () -> question.incoming.id(), ignored -> {});

            setting("automatic-off", Field.SPACE_INTERACTION, 0, budget);
            Event off = new Event("automatic-off", "酒狐，试验田这条动态里哪一边留作对照？",
                    false, false, "maid_interaction_disabled");
            scene(off, () -> null, ignored -> {});
            setting("automatic-on", Field.SPACE_INTERACTION, 1, budget);
            replay(off, "replay-after-switch-on");

            add("ensure-maid-parent", () -> {
                if (maidParent == null) {
                    maidParent = space.addComment(maidSubject, post.id(), UUID.randomUUID(),
                            "【夹具预置评论】试验田的观察以动态正文为准。").orElseThrow();
                    thread.put("maidParentProvenance", "controlled persisted maid comment, seeded because both initial events produced no reply");
                } else {
                    thread.put("maidParentProvenance", "first persisted model reply selected before the direct reply test");
                }
                thread.put("maidParent", maidParent);
            });
            Event direct = new Event("direct-reply-to-maid", "酒狐，你刚才说留着试验田作对照，没浇水的是哪边？",
                    true, true, "direct_reply_to_existing_maid_comment_after_enable");
            scene(direct, () -> maidParent.id(), comment -> hasDirectReply = comment != null);

            add("exhaust-world-budget", () -> limit(policy.usedToday(clock)));
            Event capped = new Event("budget-exhausted", "酒狐，右边靠什么水渠？我是在问这条试验田动态。",
                    false, false, "world_daily_budget_exhausted");
            scene(capped, () -> null, ignored -> {});
            ownerFollowup(question);
            add("restore-budget-for-replay", () -> limit(CAP));
            replay(capped, "replay-after-budget-reopened");

            client("narrow-visibility", () -> SpaceClient.setMaidVisibility(maidSubject, MaidVisibilityChange.OWNER_ONLY),
                    result -> {
                        require(result instanceof S2CSpacePacket.Policy, "visibility_narrow_failed");
                        isolation.put("visibilityNarrowReceipt", result);
                    });
            add("peer-visibility-denials", () -> {
                var detail = peer.ask(new C2SSpacePacket.Detail(post.id()));
                var comment = peer.ask(new C2SSpacePacket.Comment(post.id(), UUID.randomUUID(),
                        "隐私收紧后这条访客留言不应进入帖子。", null));
                var hidden = new S2CSpacePacket.Failure(ErrorCode.NOT_FOUND);
                require(hidden.equals(detail) && hidden.equals(comment),
                        "hidden_thread_accepted_peer");
                isolation.put("peerAfterNarrow", Map.of("detail", detail, "comment", comment, "providerAccess", false));
            });
            client("read-owner-final-thread", () -> SpaceClient.comments(post.id(), 0, 40), result -> {
                require(result instanceof S2CSpacePacket.Comments, "owner_final_thread_unavailable");
                isolation.put("ownerFinalClientThread", result);
            });
            add("verify-final", this::verifyFinal);
        }

        void setup() throws IOException, ReflectiveOperationException {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            var origin = owner.blockPosition();
            var center = origin.atY(Math.min(level.getMaxBuildHeight() - 8, Math.max(95, origin.getY() + 10)));
            for (var pos : net.minecraft.core.BlockPos.betweenClosed(center.offset(-3, -1, -3), center.offset(3, -1, 3))) {
                level.setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
            }
            level.setBlockAndUpdate(center.offset(1, -1, 0), Blocks.FARMLAND.defaultBlockState());
            level.setBlockAndUpdate(center.offset(1, 0, 0), Blocks.WHEAT.defaultBlockState());
            owner.teleportTo(center.getX() + 0.5, center.getY(), center.getZ() - 1.5);
            require(owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                    || owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "owner_phone_unavailable");
            maid = new EntityMaid(level);
            maid.setPos(center.getX() + 0.5, center.getY(), center.getZ() + 0.5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal("酒狐"));
            maid.setModelId("geckolib:winefox");
            maid.setHomeModeEnable(false);
            var manager = maid.getAiChatManager();
            manager.customSetting = SETTING;
            manager.llmSite = "deepseek";
            manager.llmModel = MODEL;
            manager.chatLanguage = LANGUAGE;
            manager.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            require(level.addFreshEntity(maid), "could_not_spawn_fixture_maid");
            scope = new Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(maid));
            maidSubject = SpaceSubject.maid(scope.maidId());
            require(manager.getLLMSite() instanceof LLMOpenAISite site && official(site) && MODEL.equals(manager.getLLMModel())
                    && MaidSocialModel.lifeDecision(maid).isPresent()
                    && MaidSpacePublishing.automaticCommentModel(owner, maid).isPresent(), "official_flash_unavailable");
            clientScope = scope;
            privateTarget = new Target(level.dimension().location().toString(), center.getX() + 37,
                    center.getY(), center.getZ() + 29);
            peer = new Participant(server, level);
            new PlayerTextMessageStore(root).send(owner.getUUID(), peer.player.getUUID(), UUID.randomUUID(), "夹具好友关系。");
            space = new SpaceStore(root, id -> scope.maidId().equals(id) ? owner.getUUID() : null);
            SpaceService.setMaidVisibility(server, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS);
            SocialCareerAcceptanceDriver.installLifeProbes(server, () -> clock,
                    (instruction, input) -> lifeInputs.add(new ModelInput(instruction, input)));
            var state = field(SpaceService.class, "STATES").get(null);
            if (!(state instanceof Map<?, ?> states)) throw new FixtureFailure("space_state_unavailable");
            var current = Objects.requireNonNull(states.get(server));
            BiConsumer<Request, String> onRequest = (request, input) -> dispatches.put(request.id(), new Dispatch(request, input));
            BiConsumer<Request, Reply> onResponse = (request, reply) -> responses.put(request.id(), reply);
            field(current.getClass(), "spaceRequestTrace").set(current, onRequest);
            field(current.getClass(), "spaceResponseTrace").set(current, onResponse);
            active.put("scene", Map.of("scope", scope, "setting", SETTING, "language", LANGUAGE, "model", MODEL,
                    "inputProvenance", "new fixture maid, synthetic storage transfer and farm post, no real archive loaded for the maid"));
            isolation.put("controlledParticipant", Map.of("profile", peer.player.getGameProfile().getName(),
                    "id", peer.player.getUUID(), "transport", "NeoForge mock PLAY connection and registered server identity; no second client"));
        }

        boolean privateDelivery() throws IOException {
            require(policy.effective(scope).privateChat(), "private_gate_not_restored");
            if (server.getTickCount() % 20 == 0) recordTransfer(PRIVATE_ITEM);
            var receipt = find(Stage.STORAGE_NOTICE, todo.id().toString());
            if (receipt == null) {
                if (emptyPolls++ == 0) {
                    sample();
                }
                return false;
            }
            active.put("privateReceipt", receipt);
            if (receipt.status() == Status.RESERVED) return false;
            var delivered = receipt.lifeResult();
            var archive = ArchiveService.findByMessageId(server, owner.getUUID(), scope.maidId(), todo.id().toString());
            if (receipt.status() == Status.SUCCEEDED && history.stream().noneMatch(message -> message.id().equals(todo.id()))) {
                return false;
            }
            active.put("privateModelInputs", List.copyOf(lifeInputs));
            active.put("privateArchive", archive.orElse(null));
            active.put("ownerClientHistory", history);
            active.put("todoAfterFirstResult", todo(PRIVATE_ITEM));
            var foreign = ArchiveService.findByMessageId(server, peer.player.getUUID(), scope.maidId(), todo.id().toString());
            active.put("secondParticipantArchiveContainsPrivateMessage", foreign.isPresent());
            privatePending = false;
            activePassed = delivered != null && todo.id().equals(delivered.deliveredId())
                    && receipt.status() == Status.SUCCEEDED && "owner_storage_notice".equals(receipt.result())
                    && archive.filter(record -> record.source() == ArchiveSource.MAID_INITIATED_LIFE
                            && record.text().equals(delivered.body())).isPresent()
                    && history.equals(List.of(new ClientMessage(todo.id(), delivered.body())))
                    && foreign.isEmpty() && todo(PRIVATE_ITEM).notified() && lifeInputs.size() == 1;
            checks.put("active-message", activePassed);
            return true;
        }

        void ownerFollowup(Event question) {
            client("owner-followup-if-silent", () -> {
                if (!"silent".equals(eventDetails.get(question.id).get("disposition"))) {
                    return CompletableFuture.completedFuture("");
                }
                var text = "请在空间动态 " + post.id() + " 下补回评论 " + question.incoming.id() + "。";
                PacketDistributor.sendToServer(new C2SMaidChatPacket(scope.maidId(), text, true, true));
                return CompletableFuture.completedFuture(text);
            }, text -> {
                if (text.isEmpty()) {
                    budget.put("playerInstruction", "not_submitted: first question did not return SKIP");
                } else {
                    requestedAt = System.nanoTime();
                    budget.put("playerInstruction", text);
                    budget.put("phoneTurnTransport", "one C2SMaidChatPacket; main chat call count and usage unavailable");
                }
            });
            waitFor("observe-owner-followup", () -> {
                if (requestedAt == 0) return true;
                var receipt = find(Stage.REQUESTED_SPACE_REPLY, question.incoming.id().toString());
                budget.put("playerInstructionGeneration", receipt);
                if (receipt == null || receipt.status() == Status.RESERVED) {
                    if (System.nanoTime() - requestedAt < Duration.ofSeconds(60).toNanos()) return false;
                    budget.put("playerInstructionOutcome", receipt == null ? "no_tool_receipt" : "tool_generation_pending");
                    return true;
                }
                var replies = space.comments(ownerSubject, post.id(), 0, 40).orElseThrow().entries().stream()
                        .filter(note -> note.author().equals(maidSubject) && note.replyTo() != null
                                && note.replyTo().id().equals(question.incoming.id())).toList();
                require(replies.size() == ("published".equals(receipt.result()) ? 1 : 0)
                        && replies.stream().allMatch(note -> note.replyTo().author().equals(ownerSubject)),
                        "requested_reply_wrong_target");
                budget.put("playerInstructionReplies", replies);
                budget.put("playerInstructionOutcome", receipt.result());
                budget.put("dailyUsedAfterPlayerInstruction", policy.usedToday(clock));
                return true;
            });
        }

        void setting(String name, Field field, int value, Map<String, Object> proof) {
            client(name, () -> SocialSettingsClient.request(SocialSettingsClient.Session.current(), scope.maidId(), field, value),
                    result -> {
                        require(result.status() == com.huhutalk.network.SocialSettingsPayloads.Status.OK, "setting_failed_" + name);
                        require(settingMatches(result, field, value != 0), "setting_ineffective_" + name);
                        proof.put(name, result);
                    });
        }

        boolean settingMatches(Receipt result, Field field, boolean enabled) {
            var effective = result.snapshot().effective();
            return switch (field) {
                case PRIVATE_CHAT -> effective.privateChat() == enabled;
                case SPACE_POST -> effective.spacePost() == enabled;
                case SPACE_INTERACTION -> effective.spaceComment() == enabled && effective.spaceReply() == enabled;
                default -> throw new FixtureFailure("unexpected_setting_field");
            };
        }

        void scene(Event event, Supplier<UUID> parent, Consumer<Comment> delivered) {
            prepareComment(event, parent, false, event.id);
            waitFor("observe-" + event.id, () -> observe(event, delivered));
            client("client-read-" + event.id, () -> SpaceClient.comments(post.id(), 0, 40), result -> {
                var saved = eventEvidence(event.id);
                require(result instanceof S2CSpacePacket.Comments notes && notes.page().entries().contains(event.incoming)
                        && notes.page().entries().equals(saved.get("persistedThread")), "client_thread_diverged_" + event.id);
                saved.put("ownerClientReadback", result);
            });
        }

        void prepareComment(Event event, Supplier<UUID> parent, boolean replay, String label) {
            waitFor("rate-window-" + label, () -> System.nanoTime() - lastCommentAt >= Duration.ofMillis(325).toNanos()
                    || lastCommentAt == 0);
            add("prepare-" + label, () -> {
                if (!replay) {
                    event.target = parent.get();
                    event.peerDraft = event.peer ? UUID.randomUUID() : null;
                }
                // Clear the real per-maid cooldown before each admission or replay assertion.
                clock = Math.max(clock + 21_000, System.currentTimeMillis());
                require(Math.floorDiv(clock, Duration.ofDays(1).toMillis()) == day, "fixture_clock_crossed_budget_day");
                var evidence = eventEvidence(label);
                evidence.put("postId", post.id());
                evidence.put("actor", event.peer ? SpaceSubject.player(peer.player.getUUID()) : ownerSubject);
                evidence.put("text", event.text);
                evidence.put("parentCommentId", event.target);
                evidence.put("routing", event.routing);
                evidence.put("dailyUsedBefore", policy.usedToday(clock));
                evidence.put("dailyLimit", policy.world().dailyLimit());
                evidence.put("effective", policy.effective(scope));
                evidence.put("cooldownActive", policy.spaceReplyCoolingDown(scope, clock));
                lastCommentAt = System.nanoTime();
            });
            if (event.peer) {
                add("submit-" + label, () -> acceptComment(event, replay, label,
                        peer.ask(new C2SSpacePacket.Comment(post.id(), event.peerDraft, event.text, event.target))));
            } else {
                client("submit-" + label, () -> {
                    if (!replay) event.ownerDraft = SpaceClient.newDraft();
                    return SpaceClient.comment(post.id(), event.ownerDraft, event.text, event.target);
                }, result -> acceptComment(event, replay, label, result));
            }
        }

        void acceptComment(Event event, boolean replay, String label, S2CSpacePacket.Result result) {
            if (!(result instanceof S2CSpacePacket.Commented write)) throw new FixtureFailure("comment_not_written_" + label);
            var comment = write.comment();
            require(comment.text().equals(event.text)
                    && comment.author().equals(event.peer ? SpaceSubject.player(peer.player.getUUID()) : ownerSubject)
                    && Objects.equals(event.target, comment.replyTo() == null ? null : comment.replyTo().id()),
                    "incoming_comment_mismatch_" + label);
            if (replay) require(comment.equals(event.incoming), "replay_changed_comment_" + label);
            else event.incoming = comment;
            var evidence = eventEvidence(label);
            evidence.put("commentId", comment.id());
            evidence.put("incomingComment", comment);
            evidence.put("deduplication", replay ? "same_draft_same_persisted_comment" : "new_draft");
        }

        boolean observe(Event event, Consumer<Comment> delivered) throws IOException {
            String reference = event.incoming.id().toString();
            var receipt = find(Stage.SPACE_REPLY, reference);
            var proof = eventEvidence(event.id);
            proof.put("reservation", receipt);
            if (receipt != null) {
                var dispatch = dispatches.get(receipt.id());
                event.dispatchObserved = dispatch != null;
                proof.put("modelDispatch", dispatch);
                proof.put("firstModelResponse", responses.get(receipt.id()));
            }
            if (event.automatic && (receipt == null || receipt.status() == Status.RESERVED)) return false;
            if (!event.automatic && emptyPolls++ < 5) return false;
            var notes = space.comments(ownerSubject, post.id(), 0, 40).orElseThrow().entries();
            var children = notes.stream().filter(comment -> maidSubject.equals(comment.author()) && comment.replyTo() != null
                    && event.incoming.id().equals(comment.replyTo().id())).toList();
            proof.put("persistedThread", notes);
            proof.put("persistedReplies", children);
            proof.put("actualModelDispatches", event.dispatchObserved ? 1 : 0);
            proof.put("providerAccess", event.dispatchObserved ? "submitted_to_configured_client" : "not_accessed");
            proof.put("supplierResponseConfirmed", receipt != null && (receipt.usage() != null || receipt.status() == Status.SUCCEEDED));
            proof.put("disposition", receipt == null ? event.routing : receipt.result());
            require(children.size() <= 1, "duplicate_maid_reply_" + event.id);
            var child = children.isEmpty() ? null : children.getFirst();
            if (event.automatic) {
                require(receipt != null && event.dispatchObserved, "missing_model_dispatch_" + event.id);
                validateModelContext(dispatches.get(receipt.id()), event, notes);
                var response = responses.get(receipt.id());
                if ("space_reply".equals(receipt.result())) {
                    require(child != null && response != null && response.text().strip().equals(child.text())
                            && event.incoming.author().equals(child.replyTo().author()), "saved_reply_mismatch_" + event.id);
                } else {
                    require(child == null, "unexpected_saved_reply_" + event.id);
                    if ("silent".equals(receipt.result())) {
                        require(response != null && "SKIP".equals(response.text().strip()), "silence_without_first_skip");
                    }
                }
            } else {
                require(receipt == null && child == null, "blocked_event_reached_model_" + event.id);
            }
            delivered.accept(child);
            return true;
        }

        void validateModelContext(Dispatch dispatch, Event event, List<Comment> notes) throws IOException {
            var input = JsonParser.parseString(dispatch.input()).getAsJsonObject();
            Comment parent = event.target == null ? null : notes.stream().filter(note -> note.id().equals(event.target))
                    .findFirst().orElseThrow();
            var expected = new LinkedHashMap<String, Object>();
            expected.put("replyingMaidId", scope.maidId());
            expected.put("characterSetting", SETTING);
            expected.put("postAuthor", maidSubject);
            expected.put("postText", FARM_POST);
            // Production Gson omits the parent field for a top-level comment.
            if (parent != null) expected.put("parentComment", parent);
            expected.put("commentToAnswer", event.incoming);
            JsonElement serialized = new Gson().toJsonTree(expected);
            require(input.equals(serialized), "public_model_context_mismatch_" + event.id);
            require(!todo(PRIVATE_CONTROL_ITEM).notified(), "pending_private_todo_changed_in_public_flow");
            eventEvidence(event.id).put("privateContextExcluded", true);
        }

        void replay(Event event, String label) {
            var baseline = new ArrayList<Request>();
            var before = new ArrayList<Comment>();
            add("before-" + label, () -> {
                baseline.addAll(readRequests(root));
                before.addAll(space.comments(ownerSubject, post.id(), 0, 40).orElseThrow().entries());
            });
            prepareComment(event, () -> event.target, true, label);
            waitFor("verify-" + label, () -> {
                if (emptyPolls++ < 5) return false;
                require(new HashSet<>(baseline).equals(new HashSet<>(readRequests(root)))
                        && before.equals(space.comments(ownerSubject, post.id(), 0, 40).orElseThrow().entries()),
                        "replayed_event_dispatched_or_changed_thread_" + label);
                eventEvidence(label).put("actualModelDispatches", 0);
                eventEvidence(label).put("providerAccess", false);
                return true;
            });
        }

        void verifyFinal() throws IOException {
            var notes = space.comments(ownerSubject, post.id(), 0, 40).orElseThrow().entries();
            var before = new HashSet<>(readRequests(root));
            for (Comment note : notes) {
                if (!maidSubject.equals(note.author()) || note.equals(maidParent) && note.replyTo() == null) continue;
                require(before.stream().anyMatch(request -> note.replyTo() != null
                        && (request.stage() == Stage.SPACE_REPLY || request.stage() == Stage.REQUESTED_SPACE_REPLY)
                        && request.reference().equals(note.replyTo().id().toString())), "untracked_maid_discussion_reply");
            }
            var proof = eventEvidence("direct-reply-to-maid");
            thread.put("directReply", proof.get("persistedReplies"));
            thread.put("questionReplied", hasThreadReply);
            thread.put("directReplyDelivered", hasDirectReply);
            thread.put("threadEvents", List.of("owner-question", "peer-ordinary", "direct-reply-to-maid"));
            for (int i = 0; i < 5; i++) sample();
            require(before.equals(new HashSet<>(readRequests(root))) && lifeInputs.size() <= 1
                    && notes.equals(space.comments(ownerSubject, post.id(), 0, 40).orElseThrow().entries()),
                    "sampling_repeated_a_request_or_delivery");
            budget.put("repeatedLifeSamples", 5);
            budget.put("cap", CAP);
            isolation.put("pendingPrivateControlAfter", todo(PRIVATE_CONTROL_ITEM));
            var requested = before.stream().filter(request -> request.stage() == Stage.REQUESTED_SPACE_REPLY).count();
            long automatic = before.stream().filter(request -> request.stage() == Stage.SPACE_REPLY).count();
            checks.put("thread-reply", (hasThreadReply || hasDirectReply) && allAutomaticSettled());
            checks.put("target-isolation", pendingControl && !todo(PRIVATE_CONTROL_ITEM).notified()
                    && dispatches.size() == 3 && allAutomaticSettled());
            checks.put("comment-budget", automatic == 3 && requested == (requestedAt == 0 ? 0 : 1)
                    && before.size() == 4 + requested
                    && policy.usedToday(clock) == 4 && usageComplete(before));
        }

        boolean allAutomaticSettled() {
            return responses.size() == 3 && responses.values().stream()
                    .allMatch(response -> response != null && response.status() == Status.SUCCEEDED);
        }

        boolean usageComplete(Iterable<Request> requests) {
            for (Request request : requests) {
                if (request.status() != Status.SUCCEEDED || request.usage() == null) return false;
            }
            return true;
        }

        Request find(Stage stage, String reference) throws IOException {
            var matches = readRequests(root).stream().filter(request -> request.stage() == stage
                    && request.reference().equals(reference)).toList();
            require(matches.size() <= 1 && matches.stream().allMatch(request -> request.scope().equals(scope)),
                    "duplicate_or_foreign_admission");
            return matches.isEmpty() ? null : matches.getFirst();
        }

        void recordTransfer(String item) {
            SpaceService.recordStorageTransfer(server, maid, scope.owner(), scope.maidId(), privateTarget,
                    Map.of(item, new Transfer(0, 4)));
        }

        Todo todo(String item) throws IOException {
            var file = root.resolve("huhutalk_social/maid-life.json");
            var profile = JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("profiles")
                    .getAsJsonObject(scope.owner() + "/" + scope.maidId());
            return profile.getAsJsonObject("storage").getAsJsonObject("active").asMap().values().stream()
                    .map(value -> JSON.fromJson(value, Todo.class)).filter(value -> item.equals(value.item()))
                    .findFirst().orElseThrow();
        }

        void sample() {
            long now = level.getGameTime();
            server.getWorldData().overworldData().setGameTime(now - now % POLL + POLL);
            if (privatePending) recordTransfer(PRIVATE_ITEM);
            if (pendingControl) recordTransfer(PRIVATE_CONTROL_ITEM);
            SpaceService.tickMaidLife(server);
        }

        void limit(int amount) throws IOException {
            policy.setWorld(new WorldPolicy(Activity.ACTIVE, amount, policy.world().blockPrivateChat(),
                    policy.world().blockSpacePost(), policy.world().interaction()));
        }

        void add(String name, Action action) {
            waitFor(name, () -> {
                action.run();
                return true;
            });
        }

        void waitFor(String name, Poll action) {
            steps.addLast(new Step(name, action));
        }

        <T> void client(String name, Supplier<CompletableFuture<T>> submit, Consumer<T> accept) {
            var response = new CompletableFuture<T>();
            add("send-" + name, () -> job = new ClientJob<>(submit, response));
            waitFor(name, () -> {
                if (!response.isDone()) return false;
                accept.accept(response.join());
                return true;
            });
        }

        final Map<String, Map<String, Object>> eventDetails = new LinkedHashMap<>();

        Map<String, Object> eventEvidence(String name) {
            var details = eventDetails.computeIfAbsent(name, ignored -> new LinkedHashMap<>());
            events.put(name, details);
            return details;
        }

        void tick() throws IOException, ReflectiveOperationException {
            require(epochDay() == day, "budget_day_changed");
            var step = steps.peekFirst();
            if (step == null) {
                finish(null);
                return;
            }
            require(System.nanoTime() < deadline, "timeout_" + step.name());
            if (step.poll().ready()) {
                steps.removeFirst();
                emptyPolls = 0;
                deadline = System.nanoTime() + STEP_TIMEOUT;
                save(step.name());
            } else if (server.getTickCount() % 20 == 0) {
                save(step.name());
            }
        }

        void save(String step) throws IOException {
            var receipts = readRequests(root);
            budget.put("latestStep", step);
            budget.put("admissions", receipts);
            budget.put("publicDispatches", dispatches);
            budget.put("firstPublicResponses", responses);
            budget.put("privateDispatches", lifeInputs.size());
            write("active-message.json", active);
            write("thread-reply.json", thread);
            write("target-isolation.json", isolation);
            write("comment-budget.json", budget);
            write("events.json", events);
        }

        void finish(String failure) throws IOException {
            try {
                limit(0);
                save(failure == null ? "completed" : failure);
                report(checks, failure, ledger(readRequests(root)));
            } finally {
                if (peer != null) peer.close();
                finished = true;
                stop = true;
            }
        }

        Map<String, BudgetLine> ledger(List<Request> receipts) {
            var totals = new LinkedHashMap<String, BudgetLine>();
            totals.put("private_message", line(receipts, (long) lifeInputs.size(), Stage.STORAGE_NOTICE));
            totals.put("automatic_comment", line(receipts, (long) dispatches.size(), Stage.SPACE_COMMENT, Stage.SPACE_REPLY));
            totals.put("player_instruction", line(receipts, requestedAt == 0 ? 0L : null, Stage.REQUESTED_SPACE_REPLY));
            totals.put("persona", line(receipts, 0L, Stage.PERSONA));
            return totals;
        }

        BudgetLine line(List<Request> requests, Long dispatchCount, Stage... stages) {
            var selected = requests.stream().filter(request -> List.of(stages).contains(request.stage())).toList();
            var usage = selected.stream().map(Request::usage).filter(Objects::nonNull).toList();
            return new BudgetLine(selected.size(), dispatchCount, usage.size(),
                    usage.stream().mapToLong(SocialPolicyStore.Usage::totalTokens).sum());
        }
    }

    private static final class Participant implements AutoCloseable {
        final ServerPlayer player;
        final EmbeddedChannel channel;
        final Map<?, ?> playerIndex;

        Participant(MinecraftServer server, ServerLevel level) throws ReflectiveOperationException {
            var profile = new GameProfile(UUID.randomUUID(), "SocialPeer");
            var settings = ClientInformation.createDefault();
            player = new ServerPlayer(server, level, profile, settings);
            var connection = new Connection(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel(connection);
            NetworkRegistry.configureMockConnection(connection);
            new ServerGamePacketListenerImpl(server, connection, player,
                    new CommonListenerCookie(profile, 0, settings, false, ConnectionType.NEOFORGE));
            // Register only this fixture identity. The normal payload and SpaceService identity checks still run.
            Object index = field(PlayerList.class, "playersByUUID").get(server.getPlayerList());
            if (!(index instanceof Map<?, ?> map)) throw new FixtureFailure("participant_index_missing");
            playerIndex = map;
            require(Map.class.getMethod("putIfAbsent", Object.class, Object.class)
                    .invoke(map, player.getUUID(), player) == null, "participant_identity_collision");
            require(server.getPlayerList().getPlayer(player.getUUID()) == player, "participant_identity_not_registered");
        }

        S2CSpacePacket.Result ask(C2SSpacePacket.Operation operation) {
            var exchange = UUID.randomUUID();
            var packet = new C2SSpacePacket(exchange, player.level().dimension().location(), operation);
            player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(packet));
            channel.runPendingTasks();
            for (Object outbound; (outbound = channel.readOutbound()) != null; ) {
                if (outbound instanceof ClientboundCustomPayloadPacket wrapper
                        && wrapper.payload() instanceof S2CSpacePacket response && exchange.equals(response.exchange())) {
                    return response.result();
                }
            }
            throw new FixtureFailure("controlled_participant_receipt_missing");
        }

        @Override
        public void close() {
            playerIndex.remove(player.getUUID(), player);
            channel.finishAndReleaseAll();
        }
    }

    private static java.lang.reflect.Field field(Class<?> owner, String name) throws NoSuchFieldException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void report(Map<String, Boolean> results, String failure, Map<String, BudgetLine> ledger) throws IOException {
        var checks = new LinkedHashMap<String, Object>();
        for (String id : CHECKS) {
            String file = id + ".json";
            Path output = Path.of(System.getProperty("huhutalk.acceptanceOutput")).resolve(file);
            if (!Files.isRegularFile(output)) write(file, Map.of("status", "not_run", "reason", failure == null ? "missing" : failure));
            var evidence = new ArrayList<>(List.of(file));
            if (Files.isRegularFile(output.resolveSibling("events.json"))) evidence.add("events.json");
            checks.put(id, Map.of("status", Boolean.TRUE.equals(results.get(id)) ? "passed" : "failed", "evidence", evidence));
        }
        var report = new LinkedHashMap<String, Object>();
        report.put("schema", 1);
        report.put("completed", true);
        report.put("profile", PROFILE);
        report.put("model", MODEL);
        report.put("checks", checks);
        report.put("usage", ledger);
        report.put("usageSource", "provider total_tokens when available, admissions and dispatches counted separately");
        report.put("failure", failure);
        write("acceptance.json", report);
    }

    private static void write(String file, Object value) throws IOException {
        Path output = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
        Files.createDirectories(output);
        Files.writeString(output.resolve(file), JSON.toJson(value));
    }

    private static void require(boolean condition, String code) {
        if (!condition) throw new FixtureFailure(code);
    }

    private static final class FixtureFailure extends IllegalStateException {
        FixtureFailure(String code) {
            super(code);
        }
    }
}
