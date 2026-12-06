package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.chat.AutonomousChatAccounting;
import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.core.supply.RemoteSupplyNarrative;
import com.huhutalk.core.supply.RemoteSupplySettings;
import com.mojang.serialization.Codec;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huhutalk.debug.SocialAccountingLocalAcceptanceDriver.*;
import static com.huhutalk.debug.SocialAccountingLocalScenario.write;

final class NarrationAccountingLocalScenario {
    static final String NARRATION = "s02-narration-pause-resume-http";
    static final String MESSAGE = "Synthetic supply narration confirmed";
    private static final String CHILD = "s02-narration-tool-child-http";
    private static final String TOOL = "huhutalk_fixture_read";
    private static final String CALL = "call_s02_fixture_read";
    private static final String RESULT = "Synthetic read-only fixture result";
    private static final String CHILD_BODY = "Synthetic child response confirmed";
    private static final List<Integer> TOKENS = List.of(41, 53, 67);

    private enum Phase { PAUSED, RESUMED, TOOL, DONE }

    private record Wire(int ordinal, String model, boolean authorized, int status, int tokens) {}

    private final SocialAccountingLocalScenario fixture;
    private final Path output;
    private final Map<String, Object> checks = new LinkedHashMap<>();
    private final Map<String, Object> paused = new LinkedHashMap<>();
    private final AtomicInteger hits = new AtomicInteger();
    private final List<Wire> wire = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile Phase phase = Phase.PAUSED;
    private volatile String httpError;
    private volatile String childBody;
    private URI uri;
    private long submitted;
    private Field toolsField;
    private Map<String, ITool<?>> originalTools;
    private Boolean originalReply;
    private LLMCallback parent;
    private LLMCallback child;
    private Request narrationReceipt;

    NarrationAccountingLocalScenario(SocialAccountingLocalScenario fixture, Path output) {
        this.fixture = fixture;
        this.output = output;
    }

    void start(URI uri) throws IOException {
        this.uri = uri;
        originalReply = RemoteSupplySettings.isReplyEnabled(fixture.scope.owner());
        RemoteSupplySettings.setReplyEnabled(fixture.scope.owner(), true);
        var policy = fixture.policy();
        policy.setWorld(policy.world().withBudget(3, false, true));
        var effective = policy.effective(fixture.scope);
        require(effective.privateChat() && effective.social(), "narration_scope_not_ready");
        submit();
    }

    private void submit() {
        fixture.verifyLoopback();
        submitted = fixture.server.overworld().getGameTime();
        RemoteSupplyNarrative.injectOutOfSupplies(fixture.owner, fixture.maid);
    }

    boolean tick() throws IOException, ReflectiveOperationException {
        require(httpError == null, httpError);
        var receipts = fixture.requests();
        var sample = fixture.clientSample;
        if (phase == Phase.PAUSED) {
            require(hits.get() == 0 && receipts.isEmpty() && fixture.used() == 0
                    && (sample == null || sample.matches() == 0), "narration_output_while_paused");
            if (fixture.server.overworld().getGameTime() >= submitted + RemoteSupplyNarrative.USED_UP_DELAY_TICKS + 40
                    && sample != null) {
                paused.putAll(Map.of("submittedTick", submitted, "observedTick", fixture.server.overworld().getGameTime(),
                        "httpHits", hits.get(), "used", fixture.used(), "client", sample));
                fixture.policy().setWorld(fixture.policy().world().withBudget(3, false, false));
                phase = Phase.RESUMED;
                submit();
            }
        } else if (phase == Phase.RESUMED) {
            require(receipts.size() <= 1 && hits.get() <= 1 && (sample == null || sample.matches() <= 1),
                    "duplicate_resumed_narration");
            if (receipts.size() == 1 && wire.size() == 1 && sample != null && sample.matches() == 1
                    && settled(receipts.getFirst())) {
                narrationReceipt = verifyReceipt(receipts, 0);
                require(fixture.used() == 1, "resumed_narration_budget_mismatch");
                save(NARRATION, "passed", Map.of("paused", paused, "resumeTick", submitted,
                        "receipt", narrationReceipt, "wire", wire.getFirst(), "client", sample));
                installTool();
                phase = Phase.TOOL;
                submit();
            }
        } else if (phase == Phase.TOOL) {
            require(receipts.size() <= 3 && hits.get() <= 3, "duplicate_tool_dispatch");
            if (receipts.size() == 3 && wire.size() == 3 && childBody != null
                    && receipts.stream().allMatch(NarrationAccountingLocalScenario::settled)) {
                var first = verifyReceipt(receipts, 1);
                var second = verifyReceipt(receipts, 2);
                var parentMark = AutonomousChatAccounting.of(parent);
                var childMark = AutonomousChatAccounting.of(child);
                require(parent != child && parent.getMaid() == child.getMaid() && child.getMaid() == fixture.maid
                        && parentMark != null && childMark != null && parentMark != childMark
                        && parentMark.sameChain(childMark) && !first.id().equals(second.id())
                        && receipts.contains(narrationReceipt) && fixture.used() == 3
                        && CHILD_BODY.equals(childBody), "tool_child_inheritance_or_receipt_mismatch");
                save(CHILD, "passed", Map.of("scope", fixture.scope, "parent", first, "child", second,
                        "wire", List.copyOf(wire.subList(1, 3)), "submittedTick", submitted,
                        "differentCallbacks", true, "sameChain", true, "childResponse", childBody));
                phase = Phase.DONE;
                return true;
            }
        }
        return false;
    }

    private static boolean settled(Request receipt) {
        return receipt.status() != Status.RESERVED && receipt.usage() != null;
    }

    private Request verifyReceipt(List<Request> receipts, int index) {
        var receipt = receipts.stream().filter(row -> row.usage() != null
                && row.usage().totalTokens() == TOKENS.get(index)).findFirst().orElseThrow();
        require(receipt.stage() == Stage.AUTONOMOUS_NARRATION && receipt.scope().equals(fixture.scope)
                && receipt.reference().equals(receipt.id().toString()) && receipt.status() == Status.UNKNOWN
                && "transport_finished".equals(receipt.result())
                && receipt.dispatch().state() == DispatchState.RESPONDED
                && Integer.valueOf(200).equals(receipt.dispatch().httpStatus())
                && SITE.equals(receipt.dispatch().provider()) && MODEL.equals(receipt.dispatch().model()),
                "narration_receipt_mismatch");
        return receipt;
    }

    private void installTool() throws ReflectiveOperationException {
        require(!ToolRegister.getAllTools().isEmpty() && ToolRegister.getTool(TOOL) == null,
                "tool_registry_not_ready_or_collision");
        toolsField = ToolRegister.class.getDeclaredField("TOOLS");
        toolsField.setAccessible(true);
        originalTools = ToolRegister.getAllTools();
        toolsField.set(null, new LinkedHashMap<>(originalTools));
        var tool = new ReadTool();
        new ToolRegister().register(tool);
        require(ToolRegister.getTool(TOOL) == tool, "tool_registration_missing");
    }

    private final class ReadTool implements ITool<Boolean> {
        @Override public String id() { return TOOL; }
        @Override public String summary(EntityMaid maid) { return RESULT; }
        @Override public Parameter parameters(ObjectParameter root, EntityMaid maid) { return root; }
        @Override public Codec<Boolean> codec() { return Codec.unit(true); }

        @Override
        public LLMCallback onCall(String toolCallId, Boolean result, LLMCallback callback) {
            require(phase == Phase.TOOL && CALL.equals(toolCallId) && parent == null
                    && callback.isOnServerThread() && callback.getMaid() == fixture.maid
                    && AutonomousChatAccounting.of(callback) != null, "unexpected_fixture_tool_invocation");
            parent = callback;
            var messages = new ArrayList<>(callback.getMessages());
            messages.add(LLMMessage.toolChat(fixture.maid, RESULT, toolCallId));
            child = new LLMCallback(callback.getChatManager(), messages, true) {
                @Override public void onSuccess(ResponseChat response) { childBody = response.getChatText(); }
            };
            child.needAddTools = false;
            require(AutonomousChatAccounting.of(child) == null, "child_already_marked");
            return child;
        }
    }

    void handle(HttpExchange exchange) {
        int ordinal = hits.incrementAndGet();
        try (exchange) {
            require(((phase == Phase.RESUMED && ordinal == 1) || (phase == Phase.TOOL && ordinal >= 2 && ordinal <= 3))
                    && "POST".equals(exchange.getRequestMethod()) && uri.getPath().equals(exchange.getRequestURI().toString()),
                    "unexpected_narration_loopback_request");
            require("Bearer fixture".equals(exchange.getRequestHeaders().getFirst("Authorization")),
                    "unexpected_narration_authorization");
            byte[] bytes = exchange.getRequestBody().readNBytes(65_537);
            require(bytes.length <= 65_536, "narration_request_too_large");
            var request = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            require(MODEL.equals(request.get("model").getAsString()), "unexpected_narration_model");
            var messages = request.getAsJsonArray("messages");
            if (ordinal == 3) {
                require(messages.asList().stream().map(value -> value.getAsJsonObject()).anyMatch(message ->
                        field(message, "role", "tool") && field(message, "tool_call_id", CALL)
                                && field(message, "content", RESULT)), "child_tool_result_missing_on_wire");
            } else {
                require(messages.asList().stream().map(value -> value.getAsJsonObject()).anyMatch(message ->
                        field(message, "role", "system") && message.has("content")
                                && message.get("content").toString().contains("没有能用的补给品")), "supply_event_missing_on_wire");
            }
            Object message = ordinal == 2 ? Map.of("role", "assistant", "content", "", "tool_calls",
                    List.of(Map.of("id", CALL, "type", "function", "function", Map.of("name", TOOL, "arguments", "{}"))))
                    : Map.of("role", "assistant", "content", ordinal == 1 ? MESSAGE : CHILD_BODY);
            int tokens = TOKENS.get(ordinal - 1);
            byte[] response = new Gson().toJson(Map.of("choices", List.of(Map.of("message", message,
                    "finish_reason", ordinal == 2 ? "tool_calls" : "stop")), "usage",
                    Map.of("prompt_tokens", tokens - 1, "completion_tokens", 1, "total_tokens", tokens)))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            wire.add(new Wire(ordinal, MODEL, true, 200, tokens));
        } catch (IOException | RuntimeException error) {
            httpError = error instanceof FixtureFailure ? error.getMessage() : "narration_loopback_handler_failed";
        }
    }

    private static boolean field(JsonObject message, String name, String expected) {
        return message.has(name) && message.get(name).isJsonPrimitive()
                && expected.equals(message.get(name).getAsString());
    }

    void close() throws IllegalAccessException {
        if (originalTools != null) toolsField.set(null, originalTools);
        if (originalReply != null) RemoteSupplySettings.setReplyEnabled(fixture.scope.owner(), originalReply);
    }

    void report(String failure) throws IOException {
        for (String key : List.of(NARRATION, CHILD)) {
            if (checks.containsKey(key)) continue;
            save(key, "failed", Map.of("failure", failure == null ? "incomplete" : failure,
                    "phase", phase, "paused", paused, "httpHits", hits.get(), "wire", List.copyOf(wire),
                    "toolInvoked", parent != null, "childCreated", child != null, "childResponded", childBody != null));
        }
        write(output, "acceptance.json", Map.of("schema", 1, "profile", PROFILE,
                "completed", failure == null && phase == Phase.DONE, "checks", checks));
    }

    private void save(String key, String status, Map<String, Object> sample) throws IOException {
        String file = key + ".json";
        write(output, file, sample);
        checks.put(key, Map.of("status", status, "evidence", List.of(file)));
    }
}
