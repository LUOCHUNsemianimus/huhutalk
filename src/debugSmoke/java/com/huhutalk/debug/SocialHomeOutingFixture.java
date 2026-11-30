package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.MaidSchedule;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.social.SocialPersona;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.*;

/** Uses the existing host hook to exercise live storage and work observations with a tool-free loopback model. */
final class SocialHomeOutingFixture implements AutoCloseable {
    static final boolean ENABLED = Boolean.getBoolean("huhutalk.socialHomeOutingFixture");
    static final String NAME = "Meadow Bell";
    static final String PRIVATE_BODY = "我把这点麦子收好了。";
    static final String SPACE_BODY = "今天又在田里忙了一阵。";
    static final String SCREENSHOT = "social-life-phone.png";
    private static final String SETTING = "Meadow Bell shares her own observations in Chinese.";
    private static final SocialPersona PERSONA = new SocialPersona(0.2, 0.7, 0.7, 0.5, 0.0, 0.9, 0.4);
    private static final int POLL = 200;
    private static final String SITE = "huhutalk-life-decision-fixture";
    private static final Gson JSON = new Gson();

    record Subject(String stableId, UUID entity, UUID owner, UUID visitor) {}
    record Delivered(UUID id) {}

    private enum Step { COLD, ENABLE, PRIVATE, SPACE, CLIENTS }

    private final MinecraftServer server;
    private final Path output;
    private final Path world;
    private final EntityMaid privateMaid;
    private final EntityMaid spaceMaid;
    private final Subject subject;
    private final SocialPolicyStore policy;
    private final SocialPolicyStore.Scope privateScope;
    private final SocialPolicyStore.Scope spaceScope;
    private final HttpServer http;
    private final LLMOpenAISite site;
    private final Map<String, Integer> modelRequests = new LinkedHashMap<>();
    private volatile String modelFailure;
    private Step step = Step.COLD;
    private long privateTick;
    private long spaceTick;
    private boolean closed;

    SocialHomeOutingFixture(MinecraftServer server, Path output, ServerPlayer owner, ServerPlayer visitor)
            throws IOException {
        this.server = server;
        this.output = output;
        world = server.getWorldPath(LevelResource.ROOT);
        policy = SpaceService.socialPolicy(server);
        policy.setOwnerRestrictions(owner.getUUID(), new SocialPolicyStore.Restrictions(false, true));
        privateMaid = spawnMaid(owner, NAME, true);
        spaceMaid = spawnMaid(owner, "Field Bell", true);
        privateScope = scope(owner, privateMaid);
        spaceScope = scope(owner, spaceMaid);
        subject = new Subject(privateScope.maidId(), privateMaid.getUUID(), owner.getUUID(), visitor.getUUID());
        if (!owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))) {
            require(owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())),
                    "Could not equip synthetic owner");
        }
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        site = new LLMOpenAISite(SITE, ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                "http://127.0.0.1:" + http.getAddress().getPort() + "/chat/completions", true, "synthetic-fixture",
                Map.of(), List.of(new LLMOpenAISite.ModelEntry(SITE)));
        try {
            require(AvailableSites.LLM_SITES.putIfAbsent(SITE, site) == null, "Loopback site already installed");
            for (var maid : List.of(privateMaid, spaceMaid)) {
                maid.setHomeModeEnable(false);
                var manager = maid.getAiChatManager();
                manager.customSetting = SETTING;
                manager.llmSite = SITE;
                manager.llmModel = SITE;
                manager.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            }
            http.createContext("/chat/completions", this::respond);
            http.start();
            write(output.resolve("social-outing-subject.json"), subject);
        } catch (IOException | RuntimeException error) {
            close();
            throw error;
        }
    }

    boolean tick(ServerPlayer owner, ServerPlayer visitor) throws IOException {
        require(modelFailure == null, "Life decision loopback rejected request: " + modelFailure);
        require(privateMaid.isAlive() && privateMaid.isOwnedBy(owner) && spaceMaid.isAlive() && spaceMaid.isOwnedBy(owner),
                "Life fixture maids no longer eligible");
        long tick = sample();
        switch (step) {
            case COLD -> {
                require(requestCounts().isEmpty(), "A cold maid requested a model without life facts");
                require(!policy.effective(privateScope).privateChat(), "Initial settings did not block private initiative");
                write(output.resolve("social-outing-candidate.json"), Map.of("tick", tick, "closed", true));
                step = Step.ENABLE;
            }
            case ENABLE -> {
                if (!policy.effective(privateScope).privateChat()) return false;
                require(requestCounts().isEmpty(), "Model called before the storage observation");
                var inventory = privateMaid.getAvailableInv(false);
                var wheat = new ItemStack(Items.WHEAT, 8);
                for (int slot = 0; slot < inventory.getSlots() && !wheat.isEmpty(); slot++) {
                    wheat = inventory.insertItem(slot, wheat, false);
                }
                require(wheat.isEmpty(), "Could not insert fixture wheat into maid storage");
                privateTick = tick;
                step = Step.PRIVATE;
            }
            case PRIVATE -> {
                var receipt = decisionReceipt(privateScope);
                if (receipt == null || receipt.status() == SocialPolicyStore.Status.RESERVED) return false;
                require(receipt.status() == SocialPolicyStore.Status.SUCCEEDED && "PRIVATE".equals(receipt.lifeResult().outlet()),
                        "Private outlet did not complete: " + receipt);
                var id = receipt.lifeResult().deliveredId();
                var archive = ArchiveService.store(server);
                var record = archive.findByMessageId(owner.getUUID(), privateScope.maidId(), id.toString()).orElseThrow();
                require(record.source() == ArchiveSource.MAID_INITIATED_LIFE && PRIVATE_BODY.equals(record.text())
                                && archive.findByMessageId(visitor.getUUID(), privateScope.maidId(), id.toString()).isEmpty(),
                        "Private message archive scope or body is incorrect");
                write(output.resolve("social-outing-delivered.json"), new Delivered(id));
                spaceMaid.setSchedule(MaidSchedule.ALL);
                spaceMaid.setTask(TaskManager.findTask(ResourceLocation.fromNamespaceAndPath("touhou_little_maid", "farm"))
                        .orElseThrow());
                spaceTick = tick;
                step = Step.SPACE;
            }
            case SPACE -> {
                var receipt = decisionReceipt(spaceScope);
                if (receipt == null || receipt.status() == SocialPolicyStore.Status.RESERVED) return false;
                require(receipt.status() == SocialPolicyStore.Status.SUCCEEDED && "SPACE".equals(receipt.lifeResult().outlet())
                                && SPACE_BODY.equals(receipt.lifeResult().body()) && tick - spaceTick >= 1_200,
                        "Space outlet did not complete from sampled work: " + receipt);
                write(output.resolve("social-life-post.json"), new Delivered(receipt.lifeResult().deliveredId()));
                step = Step.CLIENTS;
            }
            case CLIENTS -> {
                if (!signaled("alice", "social-outing-visible") || !signaled("bob", "social-outing-checked")) return false;
                require(requestCounts().equals(Map.of("persona", 2, "private", 1, "space", 1)),
                        "Unexpected model request counts " + requestCounts());
                var reloaded = new SocialPolicyStore(world);
                var privateReceipt = decisionReceipt(privateScope);
                var spaceReceipt = decisionReceipt(spaceScope);
                require(reloaded.receipt(privateReceipt.id()).filter(privateReceipt::equals).isPresent()
                                && reloaded.receipt(spaceReceipt.id()).filter(spaceReceipt::equals).isPresent(),
                        "Reloaded policy lost a decision receipt");
                write(output.resolve("social-outing-server.json"), Map.of("subject", subject, "privateTick", privateTick,
                        "workStart", spaceTick, "modelRequests", requestCounts(), "syntheticUsage", true,
                        "privateReceipt", privateReceipt, "spaceReceipt", spaceReceipt));
                close();
                return true;
            }
        }
        return false;
    }

    private long sample() {
        long now = server.overworld().getGameTime();
        long next = now - now % POLL + POLL;
        server.getWorldData().overworldData().setGameTime(next);
        SpaceService.tickMaidLife(server);
        return next;
    }

    private static SocialPolicyStore.Scope scope(ServerPlayer owner, EntityMaid maid) {
        return new SocialPolicyStore.Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(maid));
    }

    private SocialPolicyStore.Request decisionReceipt(SocialPolicyStore.Scope scope) throws IOException {
        Path file = world.resolve("huhutalk_social/policy.json");
        if (!Files.isRegularFile(file)) return null;
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("requests")
                .asMap().values().stream().map(value -> JSON.fromJson(value, SocialPolicyStore.Request.class))
                .filter(request -> scope.equals(request.scope()) && request.stage() == SocialPolicyStore.Stage.LIFE_FACTS)
                .findFirst().orElse(null);
    }

    Map<String, Object> failureState() {
        var result = new LinkedHashMap<String, Object>();
        result.put("step", step);
        result.put("subject", subject);
        result.put("modelRequests", requestCounts());
        result.put("modelFailure", modelFailure);
        result.put("privateFactsStartedAt", privateTick);
        result.put("workStartedAt", spaceTick);
        return result;
    }

    private boolean signaled(String role, String name) {
        return Files.isRegularFile(output.resolveSibling(role).resolve(name + ".json"));
    }

    private synchronized Map<String, Integer> requestCounts() {
        return Map.copyOf(modelRequests);
    }

    private synchronized void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body;
            int status;
            try {
                var request = JsonParser.parseString(new String(exchange.getRequestBody().readNBytes(262144),
                        StandardCharsets.UTF_8)).getAsJsonObject();
                var messages = request.getAsJsonArray("messages");
                require(messages.size() == 2 && !request.has("tools"), "Autonomous prompt used chat history or tools");
                String input = messages.get(1).getAsJsonObject().get("content").getAsString();
                String instruction = messages.get(0).getAsJsonObject().get("content").getAsString();
                String kind;
                String text;
                if (instruction.contains("seven numeric scores")) {
                    require(SETTING.equals(input), "Unexpected personality setting");
                    kind = "persona";
                    text = JSON.toJson(PERSONA);
                } else {
                    var context = JsonParser.parseString(input).getAsJsonObject();
                    var observations = context.getAsJsonObject("observations");
                    require(context.get("character_setting").getAsString().equals(SETTING)
                            && JSON.fromJson(context.get("personality"), SocialPersona.class).equals(PERSONA),
                            "Life prompt did not include the actual setting and personality");
                    if (observations.has("observed_own_inventory_changes")) {
                        require(!context.getAsJsonArray("available_outlets").toString().contains("space")
                                && observations.toString().contains("minecraft:wheat"),
                                "Private storage observation was eligible for publication or lacked the observed wheat");
                        kind = "private";
                        text = JSON.toJson(Map.of("outlet", kind, "body", PRIVATE_BODY));
                    } else {
                        require(observations.has("observed_own_work")
                                && observations.getAsJsonObject("observed_own_work").get("sampled_ticks").getAsLong() >= 1_200
                                && !observations.has("relationship_elapsed_tick_buckets"),
                                "Shareable work projection lacked measured ticks or exposed relationships");
                        kind = "space";
                        text = JSON.toJson(Map.of("outlet", kind, "body", SPACE_BODY));
                    }
                }
                require(modelRequests.merge(kind, 1, Integer::sum) <= (kind.equals("persona") ? 2 : 1),
                        "Duplicate model request: " + kind);
                body = JSON.toJson(Map.of("id", SITE, "object", "chat.completion", "model", SITE,
                        "usage", Map.of("prompt_tokens", 18, "completion_tokens", 5, "total_tokens", 23),
                        "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                                "message", Map.of("role", "assistant", "content", text)))));
                status = 200;
            } catch (RuntimeException error) {
                modelFailure = error.toString();
                body = "{}";
                status = 400;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        http.stop(0);
        AvailableSites.LLM_SITES.remove(SITE, site);
    }
}
