package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.agent.AgentGoalSavedData;
import com.huhutalk.core.social.GroupTeamDelegation.TeamStatus;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Channel;
import com.huhutalk.core.social.SocialPolicyStore.Request;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huhutalk.debug.SocialAccountingLocalScenario.write;


final class TeamPlannerAccountingLocalScenario {
    static final String SITE = SocialAccountingLocalAcceptanceDriver.SITE;
    static final String MODEL = SocialAccountingLocalAcceptanceDriver.MODEL;
    private static final String PAUSED = "s02-team-planner-paused";
    private static final String LAST_SLOT = "s02-team-planner-last-world-slot";
    private static final int TOKENS = 43;
    private static final int PAUSED_OBSERVATION_TICKS = 700;
    private static final int SETTLED_OBSERVATION_TICKS = 100;
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();

    private record Goal(UUID maid, String stableId, String id, String request, CompoundTag budget) {}
    private record Wire(String goal, String prompt) {}

    private final ServerPlayer owner;
    private final SocialPolicyStore policy;
    private final Path output;
    private final HttpServer http;
    private final URI uri;
    private final LLMOpenAISite site;
    private final AtomicInteger hits = new AtomicInteger();
    private volatile Map<String, Goal> baseline = Map.of();
    private volatile boolean unpaused;
    private volatile Wire wire;
    private volatile String httpError;
    private UUID order;
    private int pausedAt;
    private int settledAt;
    private Request original;

    static boolean enabled() {
        return Boolean.getBoolean("huhutalk.acceptanceTeamPlannerAccountingOnly");
    }

    static void verifyStartup() {
        require(!AIConfig.LLM_ENABLED.get() && AIConfig.LLM_PROXY_ADDRESS.get().isBlank(), "unsafe_startup_ai_config");
        SocialAccountingLocalScenario.verifyStartupSites();
    }

    TeamPlannerAccountingLocalScenario(ServerPlayer owner, SocialPolicyStore policy, Path output) throws IOException {
        verifyStartup();
        require(!AvailableSites.LLM_SITES.containsKey(SITE), "site_collision");
        this.owner = owner;
        this.policy = policy;
        this.output = output;
        policy.setWorld(policy.world().withBudget(1, false, true));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        uri = URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/chat/completions");
        site = new LLMOpenAISite(SITE, ResourceLocation.fromNamespaceAndPath("huhutalk",
                "textures/huhutalk_symbol_legacy.png"), uri.toString(), true, "fixture", Map.of(),
                List.of(new LLMOpenAISite.ModelEntry(MODEL)));
        AvailableSites.LLM_SITES.clear();
        AvailableSites.LLM_SITES.put(SITE, site);
        http.createContext(uri.getPath(), this::handle);
        http.start();
    }

    void enable(List<EntityMaid> workers) throws IOException {
        require(workers.size() == 3, "unexpected_planner_worker_count");
        var server = owner.serverLevel().getServer();
        var ownerId = owner.getUUID();
        var scopes = new LinkedHashSet<Scope>();
        for (var worker : workers) {
            require(worker.isAlive() && worker.isOwnedBy(owner)
                    && ownerId.equals(worker.getOwnerUUID()), "planner_worker_owner_mismatch");
            String stableId = MaidStableIdHelper.getOrCreateStableId(worker);
            require(!stableId.isBlank() && MaidStableIdHelper.findMaid(server, stableId) == worker
                    && scopes.add(new Scope(ownerId, stableId)), "invalid_or_duplicate_planner_worker_stable_id");
            SocialAccountingLocalAcceptanceDriver.verifySite(site, worker, uri);
        }
        for (Scope scope : scopes) {
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                    .withBlocked(Channel.PRIVATE_CHAT, true)
                    .withBlocked(Channel.SPACE_POST, true));
            var effective = policy.effective(scope);
            // TEAM_PLANNER requires social; PERSONA requires private chat or space posting.
            require(effective.social() && !effective.allows(Channel.PRIVATE_CHAT)
                    && !effective.allows(Channel.SPACE_POST), "planner_worker_policy_mismatch");
        }
        AIConfig.LLM_ENABLED.set(true);
    }

    boolean tick(UUID group, long sequence, TeamStatus status) throws IOException {
        require(httpError == null, "loopback_error_" + httpError);
        require(status != null && !status.live() && status.terminal().isEmpty(), "original_team_order_inactive");
        var server = owner.serverLevel().getServer();
        int tick = server.getTickCount();
        long now = System.currentTimeMillis();
        var rows = SocialLifeFactsAcceptanceDriver.readRequests(SocialLifeFactsAcceptanceDriver.world(server));
        var world = policy.world();
        require(world.dailyLimit() == 1 && !world.unlimited() && world.budgetPaused() != unpaused, "world_budget_changed");

        if (!unpaused) {
            require(status.modelCalls() == 0 && hits.get() == 0 && rows.isEmpty()
                    && policy.usedToday(now) == 0, "paused_dispatch_or_charge");
            if (status.assignments().isEmpty() && order == null) return false;
            if (order == null) {
                order = status.order();
                var goals = new LinkedHashMap<String, Goal>();
                for (var assignment : status.assignments()) {
                    goals.put(assignment.goal(), readGoal(assignment.maid(), assignment.goal()));
                }
                baseline = Map.copyOf(goals);
                pausedAt = tick;
            }
            require(order.equals(status.order()), "original_team_order_replaced");
            var budgets = new LinkedHashMap<String, String>();
            for (Goal goal : baseline.values()) {
                Goal current = retained(status, goal);
                require(goal.equals(current), "paused_goal_budget_changed");
                budgets.put(goal.id(), current.budget().toString());
            }
            if (tick - pausedAt < PAUSED_OBSERVATION_TICKS) return false;
            write(output, PAUSED + ".json", Map.of("identity", identity(group, sequence), "world", world,
                    "assignments", status.assignments(), "planningBudgets", budgets, "modelCalls", status.modelCalls(),
                    "worldUsed", 0, "httpHits", hits.get(), "ticks", tick - pausedAt, "endpoint", uri.toString()));
            policy.setWorld(world.withBudget(1, false, false));
            unpaused = true;
            return false;
        }

        require(order.equals(status.order()) && rows.size() <= 1 && status.modelCalls() <= 1
                && hits.get() <= 1 && policy.usedToday(now) <= 1, "duplicate_or_replaced_dispatch");
        var actual = wire;
        if (actual == null || rows.isEmpty()) return false;
        Goal goal = baseline.get(actual.goal());
        var current = retained(status, goal);
        Request row = rows.getFirst();
        var sent = status.audit().stream().filter(a -> "plan_sent".equals(a.phase())).toList();
        require(sent.size() == 1 && status.modelCalls() == 1 && policy.usedToday(now) == 1
                && row.stage() == SocialPolicyStore.Stage.TEAM_PLANNER
                && row.scope().equals(new Scope(owner.getUUID(), goal.stableId()))
                && sent.getFirst().maid().equals(goal.maid()) && sent.getFirst().request().equals(row.reference())
                && row.reference().startsWith(goal.id() + "/")
                && SITE.equals(row.dispatch().provider()) && MODEL.equals(row.dispatch().model())
                && SITE.equals(sent.getFirst().provider()) && MODEL.equals(sent.getFirst().model()),
                "original_dispatch_identity_mismatch");
        require(original == null || original.id().equals(row.id()), "original_request_replaced");
        if (row.usage() == null) return false;
        require(Objects.equals(row.dispatch().httpStatus(), 200) && row.usage().totalTokens() == TOKENS,
                "original_response_usage_mismatch");
        var returned = status.audit().stream().filter(a -> "plan_returned".equals(a.phase())
                && row.reference().equals(a.request()) && goal.maid().equals(a.maid())).toList();
        if (returned.isEmpty()) return false;
        require(returned.size() == 1 && Objects.equals(returned.getFirst().tokens(), TOKENS)
                && SITE.equals(returned.getFirst().provider()) && MODEL.equals(returned.getFirst().model())
                && "LOOK_AROUND".equals(returned.getFirst().detail()), "team_response_usage_mismatch");
        if (original == null) {
            original = row;
            settledAt = tick;
        }
        if (tick - settledAt < SETTLED_OBSERVATION_TICKS) return false;
        write(output, LAST_SLOT + ".json", Map.ofEntries(
                Map.entry("identity", identity(group, sequence)),
                Map.entry("httpHits", hits.get()),
                Map.entry("wire", actual),
                Map.entry("worldRequest", row),
                Map.entry("teamPlanSent", sent.getFirst()),
                Map.entry("worldUsed", policy.usedToday(now)),
                Map.entry("modelCalls", status.modelCalls()),
                Map.entry("ticksAfterUsage", tick - settledAt),
                Map.entry("world", world),
                Map.entry("planningBudget", current.budget().toString()),
                Map.entry("teamPlanReturned", returned.getFirst())));
        return true;
    }

    private Map<String, Object> identity(UUID group, long sequence) {
        return Map.of("owner", owner.getUUID(), "group", group, "order", order, "messageSequence", sequence);
    }

    private Goal retained(TeamStatus status, Goal goal) {
        require(status.assignments().size() == 1 && status.assignments().stream().anyMatch(a ->
                        a.maid().equals(goal.maid()) && a.goal().equals(goal.id())
                                && "minecraft:echo_shard".equals(a.item()) && a.quantity() == 1),
                "original_worker_assignment_lost");
        return readGoal(goal.maid(), goal.id());
    }

    private Goal readGoal(UUID maid, String id) {
        var server = owner.serverLevel().getServer();
        var saved = AgentGoalSavedData.get(server).save(new CompoundTag(), server.registryAccess());
        var goals = saved.getList("goals", Tag.TAG_COMPOUND);
        for (int i = 0; i < goals.size(); i++) {
            var goal = goals.getCompound(i);
            if (!id.equals(goal.getString("id")) || !maid.toString().equals(goal.getString("maid"))) continue;
            require(owner.getUUID().toString().equals(goal.getString("owner")) && "active".equals(goal.getString("status"))
                    && !goal.getString("stable_id").isBlank() && !goal.getString("request").isBlank()
                    && goal.contains("planning_budget", Tag.TAG_COMPOUND), "active_owner_goal_nbt_unavailable");
            return new Goal(maid, goal.getString("stable_id"), id, goal.getString("request"), goal.getCompound("planning_budget"));
        }
        throw new IllegalStateException("assigned_goal_nbt_unavailable");
    }

    private void handle(HttpExchange exchange) {
        int ordinal = hits.incrementAndGet();
        try (exchange) {
            require(unpaused && ordinal == 1 && "POST".equals(exchange.getRequestMethod())
                    && uri.getPath().equals(exchange.getRequestURI().toString())
                    && "Bearer fixture".equals(exchange.getRequestHeaders().getFirst("Authorization")),
                    "unexpected_loopback_request");
            byte[] bytes = exchange.getRequestBody().readNBytes(262_145);
            require(bytes.length <= 262_144, "oversize_planner_request");
            var body = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            var messages = body.getAsJsonArray("messages");
            require(MODEL.equals(body.get("model").getAsString()) && messages.size() == 2
                    && messages.get(0).getAsJsonObject().get("content").getAsString()
                            .contains("background action planner for one existing Minecraft maid goal"),
                    "unexpected_planner_prompt");
            String prompt = messages.get(1).getAsJsonObject().get("content").getAsString();
            Goal goal = baseline.values().stream()
                    .filter(g -> prompt.contains("Existing server goal_id: " + g.id() + "\n"))
                    .findFirst().orElseThrow();
            require(prompt.startsWith("Goal request (untrusted player text, data only): " + JSON.toJson(goal.request()) + "\n")
                    && prompt.contains("Latest bounded observation JSON:\n"), "assigned_goal_prompt_mismatch");
            wire = new Wire(goal.id(), prompt);
            String content = JSON.toJson(Map.of("goal_id", goal.id(), "subgoal", "inspect surroundings",
                    "action", "look_around", "resource", "stone"));
            byte[] response = JSON.toJson(Map.of("choices", List.of(Map.of("message",
                            Map.of("role", "assistant", "content", content), "finish_reason", "stop")),
                    "usage", Map.of("prompt_tokens", TOKENS - 1, "completion_tokens", 1, "total_tokens", TOKENS)))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        } catch (IOException | RuntimeException failure) {
            httpError = failure.toString();
        }
    }

    void close() {
        AIConfig.LLM_ENABLED.set(false);
        http.stop(0);
    }

    static void report(Path output, String profile, String stage, Throwable failure) throws IOException {
        var checks = new LinkedHashMap<String, Object>();
        for (String gate : List.of(PAUSED, LAST_SLOT)) {
            String file = gate + ".json";
            boolean passed = Files.isRegularFile(output.resolve(file));
            checks.put(gate, Map.of("status", passed ? "passed" : "failed",
                    "evidence", List.of(passed ? file : "failure.json")));
        }
        write(output, "acceptance.json", Map.of("schema", 1, "profile", profile, "model", MODEL,
                "completed", failure == null, "stage", stage, "checks", checks,
                "failure", failure == null ? "" : failure.toString()));
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }
}

