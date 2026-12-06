package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.DefaultLLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.space.SpaceStore;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.require;

final class GroupPhoneSpaceParticipationFixtureServer implements AutoCloseable {
    record Call(String model, String maid, String body, long receivedAt) {}
    record Receipt(Post post, Set<String> plan, List<Comment> comments, Set<String> likes,
                   Map<String, Long> likePlan, Map<String, Long> reminderPlan, long observedAt) {}
    String excludeLast(List<EntityMaid> maids) {
        var excluded = maids.getLast();
        excluded.getMaidBauble().setStackInSlot(0, net.minecraft.world.item.ItemStack.EMPTY);
        require(!MaidSpacePublishing.hasPhone(excluded), "D03 excluded maid still has a phone");
        return MaidStableIdHelper.getOrCreateStableId(excluded);
    }

    private final MaidAutoCommentFixtureServer.Loopback loopback;
    private final Map<String, LLMOpenAISite> sites = new LinkedHashMap<>();
    private final Map<String, EntityMaid> entities = new LinkedHashMap<>();
    private final Map<String, String> maidsByModel = new LinkedHashMap<>();
    private final List<Call> calls = new ArrayList<>();
    private String smartBody;
    private String sourceBody;
    private LLMOpenAISite disabledSite;
    private String disabledModel;
    private LLMSite originalDefault;
    private LLMOpenAISite defaultSentinel;
    private boolean sourceRemoved;

    EntityMaid firstMaid() { return entities.values().iterator().next(); }

    synchronized void armSource(String body) { sourceBody = body; }

    synchronized void disableSource(String model) {
        var original = java.util.Objects.requireNonNull(sites.get(model));
        require(disabledSite == null, "S03 fixture site already disabled");
        String defaultId = DefaultLLMSite.DEEPSEEK.id();
        var sentinel = loopback.site(defaultId);
        originalDefault = AvailableSites.LLM_SITES.put(defaultId, sentinel);
        defaultSentinel = sentinel;
        var replacement = loopback.site(model, false);
        require(AvailableSites.LLM_SITES.replace(model, original, replacement), "S03 original site mismatch");
        disabledSite = replacement;
        disabledModel = model;
        requireFallbackSentinel();
    }

    synchronized void removeSource() {
        require(disabledSite != null && !sourceRemoved
                        && AvailableSites.LLM_SITES.remove(disabledModel, disabledSite),
                "S03 disabled site could not be removed");
        sourceRemoved = true;
        requireFallbackSentinel();
    }

    private void requireFallbackSentinel() {
        var manager = firstMaid().getAiChatManager();
        require(manager.getLLMSite() == defaultSentinel && defaultSentinel.enabled()
                        && defaultSentinel.id().equals(manager.getLLMModel()),
                "S03 fallback did not resolve to the enabled synthetic loopback");
    }

    synchronized void restoreSource() {
        boolean restoredSource = true;
        if (disabledSite != null) {
            var original = sites.get(disabledModel);
            restoredSource = sourceRemoved
                    ? AvailableSites.LLM_SITES.putIfAbsent(disabledModel, original) == null
                    : AvailableSites.LLM_SITES.replace(disabledModel, disabledSite, original);
            disabledSite = null;
            sourceRemoved = false;
        }
        boolean restoredDefault = true;
        if (defaultSentinel != null) {
            String defaultId = defaultSentinel.id();
            restoredDefault = originalDefault == null
                    ? AvailableSites.LLM_SITES.remove(defaultId, defaultSentinel)
                    : AvailableSites.LLM_SITES.replace(defaultId, defaultSentinel, originalDefault);
            defaultSentinel = null;
            originalDefault = null;
        }
        require(restoredSource && restoredDefault, "S03 fixture site changed before restoration");
    }
    private int smartCalls;
    private final Path world;
    private final UUID owner;

    GroupPhoneSpaceParticipationFixtureServer(ServerPlayer player, List<EntityMaid> maids) throws IOException {
        owner = player.getUUID();
        world = SocialLifeFactsAcceptanceDriver.world(player.getServer());
        loopback = new MaidAutoCommentFixtureServer.Loopback(this::reply);
        try {
            for (var maid : maids) {
                String id = MaidStableIdHelper.getOrCreateStableId(maid);
                String model = "d02-" + id;
                MaidSpaceCommentFixtureServer.equip(maid);
                var level = player.serverLevel();
                MaidContactBook.get(player.getServer()).markOnline(id, maid.getName().getString(),
                        level.dimension().location().toString(), level.getGameTime(), owner.toString());
                var site = loopback.site(model);
                require(AvailableSites.LLM_SITES.putIfAbsent(model, site) == null, "Duplicate D02 model " + model);
                sites.put(model, site);
                maidsByModel.put(model, id);
                entities.put(id, maid);
                var manager = maid.getAiChatManager();
                manager.llmSite = model;
                manager.llmModel = model;
                require(manager.getLLMSite() == site && MaidSpacePublishing.automaticCommentModel(player, maid).isPresent(),
                        "D02 maid cannot use the loopback model: " + id);
            }
            loopback.start();
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    Set<String> ids() { return Set.copyOf(maidsByModel.values()); }

    private synchronized String reply(String input) {
        var request = JsonParser.parseString(input).getAsJsonObject();
        String model = request.get("model").getAsString();
        String maid = maidsByModel.get(model);
        boolean fallback = defaultSentinel != null && defaultSentinel.id().equals(model);
        if (fallback) maid = maidsByModel.get(disabledModel);
        require(maid != null, "Unexpected D02 model " + model);
        var messages = request.getAsJsonArray("messages");
        var user = messages.get(1).getAsJsonObject();
        require(messages.size() == 2 && "user".equals(user.get("role").getAsString()), "Unexpected D02 messages");
        var context = JsonParser.parseString(user.get("content").getAsString()).getAsJsonObject();
        String body = context.get("postText").getAsString();
        boolean smart = body.equals(smartBody);
        boolean reply = context.has("commentToAnswer");
        calls.add(new Call(model, maid, body, System.currentTimeMillis()));
        if (smart && reply) {
            require(maid.equals(context.get("replyingMaidId").getAsString()), "D01 reply context maid mismatch");
            replyContext = context;
        }
        String answer = !smart ? response(maid) : reply ? smartBody + " reply"
                : ++smartCalls == 1 ? "SKIP" : smartBody + " comment";
        String completion = MaidAutoCommentFixtureServer.Loopback.completion(model, answer);
        if (!smart && !fallback && !body.equals(sourceBody)) return completion;
        var output = JsonParser.parseString(completion).getAsJsonObject();
        var usage = new com.google.gson.JsonObject();
        usage.addProperty("prompt_tokens", 10);
        usage.addProperty("completion_tokens", 5);
        usage.addProperty("total_tokens", 15);
        output.add("usage", usage);
        return output.toString();
    }

    private com.google.gson.JsonObject replyContext;

    synchronized void armSmart(String body) {
        smartBody = body;
    }

    synchronized com.google.gson.JsonObject replyContext() { return replyContext; }

    boolean replyBusy(net.minecraft.server.MinecraftServer server, String maid) {
        return MaidSpacePublishing.spaceReplyBusy(server, owner, java.util.Objects.requireNonNull(entities.get(maid)), maid);
    }

    List<com.huhutalk.core.social.SocialPolicyStore.Request> requests() throws IOException {
        return SocialLifeFactsAcceptanceDriver.readRequests(world);
    }

    static String response(String maid) { return "D02 fixture reply " + maid; }

    synchronized List<Call> calls() {
        loopback.check();
        return List.copyOf(calls);
    }

    private com.google.gson.JsonArray storedPosts() throws IOException {
        return JsonParser.parseString(Files.readString(world.resolve("huhutalk_space/space.json")))
                .getAsJsonObject().getAsJsonArray("posts");
    }

    void requireAbsent(String... bodies) {
        try {
            var forbidden = Set.of(bodies);
            for (var entry : storedPosts()) {
                var post = entry.getAsJsonObject().getAsJsonObject("post");
                require(!forbidden.contains(post.get("text").getAsString()),
                        "D01 rejected or cancelled draft was persisted: " + post.get("id"));
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    Receipt read(Post post) {
        try {
            for (var entry : storedPosts()) {
                var stored = entry.getAsJsonObject();
                if (!post.id().toString().equals(stored.getAsJsonObject("post").get("id").getAsString())) continue;
                require(post.text().equals(stored.getAsJsonObject("post").get("text").getAsString()),
                        "D02 persisted body differs from phone receipt");
                var plan = new LinkedHashMap<String, Long>();
                stored.getAsJsonObject("reminderDueTimes").entrySet()
                        .forEach(reminder -> plan.put(reminder.getKey(), reminder.getValue().getAsLong()));
                var store = new SpaceStore(world, id -> ids().contains(id) ? owner : null);
                var comments = store.comments(SpaceSubject.player(owner), post.id(), 0, 16).orElseThrow();
                var view = store.detail(SpaceSubject.player(owner), post.id()).orElseThrow();
                require(post.equals(view.post()), "Persisted post differs from publish receipt");
                var likes = new java.util.HashSet<String>();
                stored.getAsJsonArray("likes").forEach(like ->
                        require(likes.add(like.getAsJsonObject().get("id").getAsString()), "Duplicate persisted like"));
                require(view.likeCount() == likes.size(), "Fresh store like count differs from disk");
                var scheduled = new LinkedHashMap<String, Long>();
                var due = stored.getAsJsonObject("randomLikeDueTimes");
                if (due != null) due.entrySet().forEach(schedule -> scheduled.put(schedule.getKey(), schedule.getValue().getAsLong()));
                return new Receipt(post, Set.copyOf(plan.keySet()), comments.entries(), Set.copyOf(likes),
                        Map.copyOf(scheduled), Map.copyOf(plan), System.currentTimeMillis());
            }
            throw new IllegalStateException("D02 publication missing from disk: " + post.id());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override public void close() {
        restoreSource();
        loopback.close();
        sites.forEach((model, site) -> AvailableSites.LLM_SITES.remove(model, site));
    }
}
