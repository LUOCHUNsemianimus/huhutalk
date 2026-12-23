package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.GsonBuilder;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;

final class SpaceDirectorAcceptance {
    static boolean enabled() { return Boolean.getBoolean("huhutalk.acceptanceSpaceDirector"); }

    private static final String PLAYER_POST = "我的小麦和胡萝卜都收好了。今天野餐的话，熟悉农田的和擅长准备午餐的可以说说不同想法，大家也可以相互接话。";
    private static final String MAID_POST = "我把试验田的小麦整理好了，想拿来做野餐点心。酒狐、铃兰，你们有人愿意先说说自己想带什么，再问问另一位喜欢甜的还是咸的吗？";
    private static final String SILENCE = "这只是自动生成的存档占位符，没有内容，也无需讨论或回复。";
    private static final String REVOKED = "撤权测试动态，讨论试验田适合种什么菜。";
    private static final ConcurrentLinkedQueue<Runnable> CLIENT = new ConcurrentLinkedQueue<>();
    private static volatile SpaceDirectorAcceptance active;

    private final MinecraftServer server;
    private final ServerPlayer owner;
    private final Path output;
    private final SocialPolicyStore policy;
    private final SocialPolicyStore.WorldPolicy enabledWorld;
    private final Map<String, UUID> posts = new ConcurrentHashMap<>();
    private final Map<String, List<SpaceModels.Comment>> comments = new ConcurrentHashMap<>();
    private final Map<String, SpaceModels.PostView> views = new ConcurrentHashMap<>();
    private final List<Map<String, Object>> trace = new java.util.ArrayList<>();
    private final long started = System.currentTimeMillis();
    private long nextFetch;
    private int fetchIndex;
    private long participantAt;
    private long revokeAt;
    private volatile boolean permitRevoke;
    private boolean silenceRequested;
    private volatile boolean imageRequested;
    private volatile String fixtureFailure;
    private final String reminder;

    SpaceDirectorAcceptance(MinecraftServer server, ServerPlayer owner, List<EntityMaid> maids, Path output)
            throws IOException {
        this.server = server;
        this.owner = owner;
        this.output = output;
        policy = SpaceService.socialPolicy(server);
        enabledWorld = policy.world().withChannels(true, false, SocialPolicyStore.Interaction.COMMENT_AND_REPLY);
        policy.setWorld(enabledWorld);
        try {
            var state = SpaceService.class.getDeclaredMethod("state", MinecraftServer.class);
            state.setAccessible(true);
            var stateObject = state.invoke(null, server);
            install(stateObject, "spaceRequestTrace", (request, value) -> trace.add(Map.of("stage", "request",
                    "at", System.currentTimeMillis(), "request", request, "input", value)));
            install(stateObject, "spaceResponseTrace", (request, value) -> trace.add(Map.of("stage", "reply",
                    "at", System.currentTimeMillis(), "request", request, "result", value)));
        } catch (ReflectiveOperationException failure) {
            throw new IOException("Space fixture trace unavailable", failure);
        }
        var dimension = owner.level().dimension().location();
        SpaceService.interactionTiming(owner, new SpaceInteractionTimingPayloads.Request(UUID.randomUUID(),
                owner.getUUID(), dimension, true, 4, 2));
        SpaceService.randomLikeSettings(owner, new SpaceLikeSettingsPayloads.Request(UUID.randomUUID(),
                owner.getUUID(), dimension, true, true, 100, 0, SpaceLikeSettingsPayloads.ALL));
        reminder = com.huhutalk.common.MaidStableIdHelper.getOrCreateStableId(maids.getLast());
        owner.getInventory().setItem(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        owner.getInventory().selected = 0;
        active = this;
        var post = SpaceService.publishMaid(server, maids.get(1), UUID.randomUUID(),
                SpaceModels.MaidSource.AGENT, MAID_POST, null);
        posts.put("maid", post.id());
        CLIENT.add(() -> publish("player", PLAYER_POST, List.of(reminder)));
    }

    private static void install(Object state, String name, BiConsumer<SocialPolicyStore.Request, Object> callback)
            throws ReflectiveOperationException {
        var field = state.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(state, callback);
    }

    private void publish(String name, String text, List<String> reminders) {
        SpaceClient.publishMedia(SpaceClient.newDraft(), SpaceModels.PlayerVisibility.PUBLIC, text,
                SpaceModels.MediaKind.IMAGE, List.of(), reminders).thenAccept(result -> {
            if (result instanceof S2CSpacePacket.Published published) {
                posts.put(name, published.post().id());
                if ("revoked".equals(name)) permitRevoke = true;
            } else fixtureFailure = "Could not publish " + name + " through the client: " + result;
        });
    }

    boolean sample() throws IOException {
        if (fixtureFailure != null) throw new IOException(fixtureFailure);
        long now = System.currentTimeMillis();
        if (!silenceRequested && posts.containsKey("player") && now - started >= 2500) {
            silenceRequested = true;
            CLIENT.add(() -> publish("silent", SILENCE, List.of()));
        }
        if (now >= nextFetch) {
            nextFetch = now + 1000;
            var tags = posts.keySet().stream().sorted().toList();
            String tag = tags.get(fetchIndex++ % tags.size());
            UUID id = posts.get(tag);
            CLIENT.add(() -> {
                SpaceClient.comments(id, 0, 24).thenAccept(result -> {
                    if (result instanceof S2CSpacePacket.Comments page) comments.put(tag, page.page().entries());
                });
                SpaceClient.detail(id).thenAccept(result -> {
                    if (result instanceof S2CSpacePacket.Details detail) views.put(tag, detail.view());
                });
            });
        }
        var maidComments = comments.getOrDefault("maid", List.of());
        if (participantAt == 0 && (maidComments.size() >= 2 || now - started > 42000)) {
            participantAt = now;
            UUID parent = maidComments.isEmpty() ? null : maidComments.getFirst().id();
            CLIENT.add(() -> SpaceClient.comment(posts.get("maid"), SpaceClient.newDraft(),
                    "我也加入一下。上面这条真有意思，点心之外，你们觉得什么饮料最合适？", parent));
        }
        if (!imageRequested && now - started > 42000 && !maidComments.isEmpty()) {
            imageRequested = true;
            CLIENT.add(() -> {
                try {
                    var pageType = Class.forName("com.huhutalk.phone.pages.SpacePostPage");
                    var constructor = pageType.getDeclaredConstructor(UUID.class);
                    constructor.setAccessible(true);
                    if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                    if (!PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
                    PhoneOverlay.pushPage((IPhonePage) constructor.newInstance(posts.get("maid")));
                } catch (ReflectiveOperationException error) {
                    fixtureFailure = "Could not open real space post page";
                }
            });
        }
        if (revokeAt == 0 && now - started >= 76000) {
            revokeAt = now;
            CLIENT.add(() -> publish("revoked", REVOKED, List.of()));
        }
        if (permitRevoke) {
            permitRevoke = false;
            policy.setWorld(enabledWorld.withChannels(true, false, SocialPolicyStore.Interaction.OFF));
        }
        return now - started >= 95000 && posts.size() == 4 && comments.size() == 4;
    }

    void finish() throws IOException {
        var json = new GsonBuilder().setPrettyPrinting().create();
        Files.writeString(output.resolve("space-smart-client.json"), json.toJson(Map.of("posts", posts,
                "comments", comments, "views", views, "playerCommentAt", participantAt,
                "revocationStarted", revokeAt, "explicitReminder", reminder,
                "fixtureFailure", fixtureFailure == null ? "" : fixtureFailure)));
        Files.writeString(output.resolve("space-smart-model.json"), json.toJson(trace));
    }

    static void tickClient(Minecraft minecraft) {
        if (!enabled()) return;
        for (Runnable next; (next = CLIENT.poll()) != null;) next.run();
        var run = active;
        if (run == null || !run.imageRequested || System.currentTimeMillis() - run.started < 85000) return;
        var page = PhoneOverlay.getCurrentPage();
        if (page == null || !"SpacePostPage".equals(page.getClass().getSimpleName())) return;
        var file = run.output.resolve("space-smart-comments.png");
        if (Files.exists(file)) return;
        try (var screenshot = Screenshot.takeScreenshot(minecraft.getMainRenderTarget())) {
            screenshot.writeToFile(file);
        } catch (IOException ignored) {
            // Full client readback remains available if the screen capture fails.
        }
    }
}
