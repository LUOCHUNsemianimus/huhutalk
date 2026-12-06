package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.common.voice.VoiceIds;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

final class NightGroupVideoPaidFixture implements AutoCloseable {
    private static final Gson JSON = new Gson();

    record Receipt(String boundary, String account, String phase, long nanos, int status,
                   String words, JsonObject prompt, String audioHash, String instruction, String model, JsonObject envelope,
                   JsonObject rejection) {
        Receipt(String boundary, String account, String phase, long nanos, int status,
                String words, JsonObject prompt, String audioHash, String instruction, String model, JsonObject envelope) {
            this(boundary, account, phase, nanos, status, words, prompt, audioHash, instruction, model, envelope, null);
        }
        Receipt(String boundary, String account, String phase, long nanos, int status,
                String words, JsonObject prompt, String audioHash, String instruction, String model) {
            this(boundary, account, phase, nanos, status, words, prompt, audioHash, instruction, model, null);
        }
    }

    static final String DISTINCT = "Respond to this request only if you can add a distinct short thought";
    record Round(String question, String first, String second) {}

    record Hold(int index, byte[] audio, CompletableFuture<Void> arrived,
                CompletableFuture<Void> released, CompletableFuture<Void> downloaded) {
        void release() { released.complete(null); }
    }

    record WorkQuestions(String chatName, String chat, String videoName, String video) {}
    private volatile WorkQuestions workQuestions;

    void expectWork(WorkQuestions questions) {
        workQuestions = questions;
    }

    Hold workAudio() {
        return holds.get("WORKLOG8");
    }

    private volatile MilestoneMatcher milestoneReply;
    private final Map<String, String> milestoneStages = new ConcurrentHashMap<>();

    interface MilestoneMatcher {
        String answer(String phase, long nanos, String instruction, JsonObject prompt, JsonObject diagnostic);
    }

    void expectMilestones(MilestoneMatcher reply) {
        milestoneReply = reply;
    }

    Hold milestoneAudio(String words) {
        return holds.get(words);
    }

    private volatile MilestoneMatcher privateReply;
    private final Map<String, String> privateWords = new ConcurrentHashMap<>();

    void expectPrivate(MilestoneMatcher reply) {
        privateReply = reply;
    }

    private boolean privatePhase(String phase) {
        return strict && List.of("PRIVATE_REVOKE", "PRIVATE_REJOIN", "PRIVATE_NEW_LISTENER").contains(phase);
    }

    private boolean milestone(String phase) {
        return strict && (phase.equals("MILESTONE_POSITIVE") || phase.equals("MILESTONE_SILENT"));
    }

    static final Map<String, String> WOOD = Map.of(
            "minecraft:oak_log", "橡木原木", "minecraft:spruce_log", "云杉原木", "minecraft:birch_log", "白桦原木");
    private static final JsonObject WORK_ITEMS = JSON.toJsonTree(Map.of(
            "minecraft:oak_log", 24, "minecraft:spruce_log", 24, "minecraft:birch_log", 24)).getAsJsonObject();

    private final HttpServer http;
    private final URI endpoint;
    private final Supplier<String> stage;
    private final boolean strict;
    private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
    private final List<Receipt> receipts = new CopyOnWriteArrayList<>();
    private final List<Round> rounds;
    private final Map<String, Hold> holds = new ConcurrentHashMap<>();
    private final Map<String, JsonObject> replies = new ConcurrentHashMap<>();

    NightGroupVideoPaidFixture(Supplier<String> stage, boolean strict, List<Round> rounds) throws IOException {
        this.stage = stage;
        this.strict = strict;
        this.rounds = List.copyOf(rounds);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = URI.create("http://127.0.0.1:" + http.getAddress().getPort());
        http.setExecutor(executor);
        http.createContext("/llm", this::llm);
        http.createContext("/tts", this::tts);
        http.createContext("/audio", this::audio);
        if (strict) http.createContext("/", exchange -> {
            requests.incrementAndGet();
            reject(exchange, "unknown endpoint", "unattributed", System.nanoTime());
        });
        http.start();
    }

    int requestCount() { return requests.get(); }

    URI endpoint() { return endpoint; }
    List<Receipt> receipts() { return List.copyOf(receipts); }

    synchronized Hold holdSynthesis(String words) {
        int index = holds.size() + 1;
        byte[] tone = NightGroupVideoTone.mp3();
        // ID3 padding distinguishes each fixture turn while preserving the original tone.
        byte[] audio = new byte[tone.length + 10 + index];
        byte[] header = {'I', 'D', '3', 4, 0, 0, 0, 0, 0, (byte) index};
        System.arraycopy(header, 0, audio, 0, header.length);
        System.arraycopy(tone, 0, audio, 10 + index, tone.length);
        var hold = new Hold(index, audio, new CompletableFuture<>(), new CompletableFuture<>(), new CompletableFuture<>());
        if (holds.putIfAbsent(words, hold) != null) throw new IllegalStateException("Duplicate synthesis hold");
        return hold;
    }

    private boolean four() {
        String current = stage.get();
        return current.equals("FOUR") || current.equals("FOUR_CANCEL");
    }

    private void llm(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        long nanos = System.nanoTime();
        String account = account(exchange, "llm");
        String phase = stage.get();
        boolean work = strict && List.of("WORK_SETUP", "WORK_START", "SPEECH").contains(phase);
        if (work) {
            workLlm(exchange, account, phase, nanos);
            return;
        }
        if (milestone(phase)) {
            milestoneLlm(exchange, account, phase, nanos);
            return;
        }
        if (privatePhase(phase)) {
            var diagnostic = new JsonObject();
            String reason = inspectPrivateLlm(exchange, account, phase, nanos, diagnostic);
            if (reason != null) rejectWithDiagnostic(exchange, "llm", account, phase, nanos, reason, diagnostic);
            return;
        }
        if (!four() || !account.equals("host")) {
            reject(exchange, "llm", account, nanos);
            return;
        }
        var requestBody = body(exchange);
        String model = requestBody.get("model").getAsString();
        if (strict && (!exchange.getRequestURI().getPath().equals("/llm")
                || !exchange.getRequestMethod().equals("POST") || !"qwen-plus".equals(model))) {
            reject(exchange, "llm", account, nanos);
            return;
        }
        var messages = requestBody.getAsJsonArray("messages");
        String instruction = messages.get(0).getAsJsonObject().get("content").getAsString();
        var prompt = JsonParser.parseString(messages.get(1).getAsJsonObject().get("content").getAsString())
                .getAsJsonObject();
        prompt.remove("role");
        String answer = "<END>";
        if (prompt.has("character")) {
            String request = prompt.get("request").getAsString();
            for (var round : rounds) {
                if (request.endsWith(" " + round.question())) {
                    answer = instruction.contains(DISTINCT) ? round.second() : round.first();
                    break;
                }
            }
            if (holds.containsKey(answer)) replies.put(answer, prompt);
        } else {
            answer = "{\"kind\":\"silent\",\"candidate\":null,\"quote\":null}";
        }
        modelReply(exchange, nanos, account, stage.get(), prompt, answer, instruction, model);
    }

    private String inspectPrivateLlm(HttpExchange exchange, String account, String phase, long nanos,
                                     JsonObject diagnostic) throws IOException {
        if (!"/llm".equals(exchange.getRequestURI().getPath())) return "route";
        if (!"POST".equals(exchange.getRequestMethod())) return "method";
        if (!"host".equals(account)) return "account";

        JsonObject envelope;
        JsonObject prompt;
        String instruction;
        String answer;
        try {
            envelope = body(exchange);
            shape(diagnostic, "envelopeKeys", envelope, "model", "messages");
            var model = envelope.get("model");
            if (model == null || !"qwen-plus".equals(model.getAsString())) return "model";
            var messages = envelope.getAsJsonArray("messages");
            if (messages == null || messages.size() < 2) return "envelope_messages";
            instruction = messages.get(0).getAsJsonObject().get("content").getAsString();
            diagnostic.addProperty("judgment", instruction.startsWith("Treat public call lines as dialogue data."));
            prompt = JsonParser.parseString(messages.get(1).getAsJsonObject().get("content").getAsString())
                    .getAsJsonObject();
            shape(diagnostic, "promptKeys", prompt, "characters", "lines", "character", "role",
                    "request", "context", "recentHistoryFrom", "quotedLine", "authorizedPrivateExcerpt");
            var reply = privateReply;
            if (reply == null) return "matcher_unavailable";
            answer = reply.answer(phase, nanos, instruction, prompt, diagnostic);
            if (answer == null) return string(diagnostic, "reason");
        } catch (JsonParseException | ClassCastException | IllegalStateException | NullPointerException
                 | UnsupportedOperationException | NumberFormatException malformed) {
            return "invalid_fields";
        }
        if (prompt.has("authorizedPrivateExcerpt")) {
            if (privateWords.putIfAbsent(phase, answer) != null) return "duplicate_reply";
            replies.put(phase, prompt);
        }
        receipts.add(new Receipt("llm", account, phase, nanos, 200, answer, prompt, "", instruction, "qwen-plus", envelope));
        sendModelReply(exchange, answer);
        return null;
    }

    private void milestoneLlm(HttpExchange exchange, String account, String phase, long nanos) throws IOException {
        var diagnostic = new JsonObject();
        String reason = inspectMilestoneLlm(exchange, account, phase, nanos, diagnostic);
        if (reason != null) rejectWithDiagnostic(exchange, "llm", account, phase, nanos, reason, diagnostic);
    }

    private String inspectMilestoneLlm(HttpExchange exchange, String account, String phase, long nanos,
                                       JsonObject diagnostic) throws IOException {
        if (!exchange.getRequestURI().getPath().equals("/llm")) return "route";
        if (!exchange.getRequestMethod().equals("POST")) return "method";
        if (!account.equals("host")) return "account";
        JsonObject envelope;
        JsonObject prompt;
        String instruction;
        String answer;
        try {
            envelope = body(exchange);
            shape(diagnostic, "envelopeKeys", envelope, "model", "messages");
            if (!"qwen-plus".equals(string(envelope, "model"))) return "model";
            var messages = envelope.getAsJsonArray("messages");
            if (messages == null || messages.size() < 2) return "envelope_messages";
            var system = messages.get(0).getAsJsonObject();
            var user = messages.get(1).getAsJsonObject();
            if (!isString(system.get("content")) || !isString(user.get("content"))) return "envelope_content";
            instruction = string(system, "content");
            prompt = JsonParser.parseString(string(user, "content")).getAsJsonObject();
            shape(diagnostic, "promptKeys", prompt, "character", "role", "taskFacts", "milestone",
                    "playedReport", "context", "authorizedPrivateExcerpt");
            var milestone = prompt.getAsJsonObject("milestone");
            var facts = prompt.getAsJsonObject("taskFacts");
            if (milestone == null || facts == null || !isString(prompt.get("character"))
                    || !isString(prompt.get("role")) || !isString(facts.get("memberTask")))
                return "required_fields";
            shape(diagnostic, "milestoneKeys", milestone, "receipt", "status", "requested", "delivered", "acquired");
            if (!isString(milestone.get("receipt")) || !isString(milestone.get("status"))
                    || milestone.getAsJsonObject("requested") == null || milestone.getAsJsonObject("delivered") == null
                    || milestone.getAsJsonObject("acquired") == null) return "required_milestone_fields";
            var reply = milestoneReply;
            if (reply == null) return "matcher_unavailable";
            answer = reply.answer(phase, nanos, instruction, prompt, diagnostic);
            if (answer == null) return string(diagnostic, "reason");
        } catch (JsonParseException | ClassCastException | IllegalStateException | NullPointerException
                 | UnsupportedOperationException | NumberFormatException malformed) {
            return "invalid_fields";
        }
        if (!"<END>".equals(answer)) {
            holdSynthesis(answer);
            replies.put(answer, prompt);
            milestoneStages.put(answer, phase);
        }
        receipts.add(new Receipt("llm", account, phase, nanos, 200, answer, prompt, "", instruction, "qwen-plus", envelope));
        sendModelReply(exchange, answer);
        return null;
    }

    private void rejectWithDiagnostic(HttpExchange exchange, String boundary, String account, String phase,
                                 long nanos, String reason, JsonObject diagnostic) throws IOException {
        diagnostic.addProperty("reason", reason);
        receipts.add(new Receipt(boundary, account, phase, nanos, 400, "", null, "", "", "", null, diagnostic));
        respond(exchange, 400, new byte[0], "text/plain");
    }

    private void workLlm(HttpExchange exchange, String account, String phase, long nanos) throws IOException {
        var evidence = new JsonObject();
        String reason = inspectWorkLlm(exchange, account, phase, nanos, evidence);
        if (reason == null) return;
        evidence.addProperty("reason", reason);
        receipts.add(new Receipt("llm", account, phase, nanos, 400, "", null, "", "", "", null, evidence));
        respond(exchange, 400, new byte[0], "text/plain");
    }

    private String inspectWorkLlm(HttpExchange exchange, String account, String phase, long nanos,
                                  JsonObject evidence) throws IOException {
        boolean path = exchange.getRequestURI().getPath().equals("/llm");
        boolean method = exchange.getRequestMethod().equals("POST");
        evidence.addProperty("expectedPath", path);
        evidence.addProperty("expectedMethod", method);
        if (!account.equals("host")) return "account";
        if (!path || !method) return "route";

        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        } catch (JsonParseException invalid) {
            return "envelope_json";
        }
        if (!parsed.isJsonObject()) return "envelope_object";
        var envelope = parsed.getAsJsonObject();
        shape(evidence, "envelopeKeys", envelope, "model", "messages", "response_format");
        String model = string(envelope, "model");
        boolean expectedModel = model.equals("qwen-plus");
        evidence.addProperty("modelString", isString(envelope.get("model")));
        evidence.addProperty("expectedModel", expectedModel);
        var format = envelope.get("response_format");
        evidence.addProperty("jsonReplyTransport", format != null && format.isJsonObject()
                && string(format.getAsJsonObject(), "type").equals("json_object"));
        var messages = envelope.get("messages");
        int messageCount = messages != null && messages.isJsonArray() ? messages.getAsJsonArray().size() : -1;
        evidence.addProperty("messageCount", messageCount);
        evidence.addProperty("expectedMessageCount", messageCount == 2);
        if (!expectedModel) return "model";
        if (messageCount < 2) return "envelope_messages";
        var rows = messages.getAsJsonArray();
        if (!rows.get(0).isJsonObject() || !rows.get(1).isJsonObject()) return "envelope_row";
        var system = rows.get(0).getAsJsonObject();
        var user = rows.get(1).getAsJsonObject();
        evidence.addProperty("expectedRoles", string(system, "role").equals("system") && string(user, "role").equals("user"));
        if (!isString(system.get("content")) || !isString(user.get("content"))) return "envelope_content";
        String instruction = string(system, "content");
        try {
            parsed = JsonParser.parseString(string(user, "content"));
        } catch (JsonParseException invalid) {
            return "prompt_json";
        }
        if (!parsed.isJsonObject()) return "prompt_object";
        var prompt = parsed.getAsJsonObject();
        shape(evidence, "promptKeys", prompt, "character", "characters", "role", "messages", "replyTo",
                "request", "lines", "quotedLine", "available", "items", "playerOrder", "taskFacts",
                "approvedSource", "authorizedPrivateExcerpt", "recentHistoryFrom");
        var history = prompt.get("messages");
        if (history != null) {
            if (!history.isJsonArray()) return "history_array";
            for (var row : history.getAsJsonArray()) {
                if (!row.isJsonObject()) return "history_row";
            }
        }
        var available = prompt.get("available");
        if (phase.equals("WORK_START") && available != null && !available.isJsonArray()) return "available_array";
        var facts = prompt.get("taskFacts");
        if (phase.equals("SPEECH") && facts != null && !facts.isJsonObject()) return "task_facts_object";

        var questions = workQuestions;
        String answer = workAnswer(phase, instruction, prompt, questions);
        if (answer != null) {
            modelReply(exchange, nanos, account, phase, prompt, answer, instruction, model);
            return null;
        }
        if (!phase.equals("SPEECH")) {
            evidence.addProperty("backgroundInstruction", instruction.startsWith("Decide whether this public group conversation"));
            evidence.addProperty("groupTopicRow", hasMessage(prompt, NightGroupVideoAcceptanceDriver.GROUP_TOPIC, false));
            evidence.addProperty("workSelectionInstruction", instruction.startsWith("Select the spokesperson for this work request"));
            evidence.addProperty("workStartRequest", NightGroupVideoAcceptanceDriver.WORK_START_TEXT.equals(string(prompt, "request")));
            evidence.addProperty("workStartQuotedRow", hasMessage(prompt, NightGroupVideoAcceptanceDriver.WORK_START_TEXT, true));
            evidence.addProperty("workItemsMatch", WORK_ITEMS.equals(prompt.get("items")));
            evidence.addProperty("playerOrderMatches", WORK_ITEMS.equals(prompt.get("playerOrder")));
            return "work_setup_or_start_match";
        }
        return speechRejection(evidence, instruction, prompt, questions);
    }

    private static String speechRejection(JsonObject evidence, String instruction, JsonObject prompt,
                                          WorkQuestions questions) {
        if (questions == null) return "speech_expectations_missing";
        String name = string(prompt, "character");
        boolean chatName = questions.chatName().equals(name);
        boolean videoName = questions.videoName().equals(name);
        boolean chatQuestion = hasMessage(prompt, questions.chat(), false);
        boolean chatAnchor = hasMessage(prompt, questions.chat(), true);
        boolean numericAnchor = isNumber(prompt.get("replyTo"));
        boolean videoRequest = questions.video().equals(string(prompt, "request"));
        boolean videoInstruction = instruction.contains("Reply in character with plain dialogue only.");
        boolean video = videoName && videoRequest && prompt.has("lines") && videoInstruction;
        boolean chat = chatName && chatAnchor && !prompt.has("playerOrder");
        evidence.addProperty("chatNameMatches", chatName);
        evidence.addProperty("chatQuestionRow", chatQuestion);
        evidence.addProperty("numericReplyTo", numericAnchor);
        evidence.addProperty("chatAnchorMatches", chatAnchor);
        evidence.addProperty("numericChatAnchorMatches", numericAnchor && chatAnchor);
        evidence.addProperty("videoNameMatches", videoName);
        evidence.addProperty("videoRequestMatches", videoRequest);
        evidence.addProperty("videoInstruction", videoInstruction);
        evidence.addProperty("videoBranchMatches", video);
        evidence.addProperty("chatBranchMatches", chat);

        var facts = prompt.getAsJsonObject("taskFacts");
        String factsReason = "task_facts_missing";
        if (facts != null) {
            shape(evidence, "taskFactsKeys", facts, "memberTask", "required", "confirmed_for_goal", "verified_delivery",
                    "observed_at");
            String item = string(facts, "memberTask");
            boolean allowedItem = WOOD.containsKey(item);
            evidence.addProperty("allowedTaskItem", allowedItem);
            int required = count(facts, "required");
            int confirmed = count(facts, "confirmed_for_goal");
            int delivered = count(facts, "verified_delivery");
            evidence.addProperty("required", required);
            evidence.addProperty("confirmed", confirmed);
            evidence.addProperty("delivered", delivered);
            if (!allowedItem) factsReason = "task_item";
            else if (required != 24) factsReason = "task_required";
            else if (confirmed < 0 || confirmed > required) factsReason = "task_confirmed";
            else if (delivered < 0 || delivered > confirmed) factsReason = "task_delivered";
            else factsReason = "valid";
        }
        evidence.addProperty("taskFactsResult", factsReason);
        if (!prompt.has("role")) return "speech_role_missing";
        if (facts == null) return factsReason;
        if (!chat && !video) return "speech_branch";
        return factsReason.equals("valid") ? "speech_video_already_held" : factsReason;
    }

    private static void shape(JsonObject evidence, String key, JsonObject object, String... allowlist) {
        var keys = new com.google.gson.JsonArray();
        for (String allowed : allowlist) {
            if (object.has(allowed)) keys.add(allowed);
        }
        evidence.add(key, keys);
    }

    private static boolean isString(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
    }

    private static boolean isNumber(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber();
    }

    private void modelReply(HttpExchange exchange, long nanos, String account, String phase,
                            JsonObject prompt, String answer, String instruction, String model) throws IOException {
        receipts.add(new Receipt("llm", account, phase, nanos, 200, answer, prompt, "", instruction, model));
        sendModelReply(exchange, answer);
    }

    private static void sendModelReply(HttpExchange exchange, String answer) throws IOException {
        json(exchange, Map.of("choices", List.of(Map.of("message", Map.of("content", answer))),
                "usage", Map.of("prompt_tokens", 3, "completion_tokens", 2, "total_tokens", 5)));
    }

    private String workAnswer(String phase, String instruction, JsonObject prompt, WorkQuestions questions) {
        if (phase.equals("WORK_START") && !prompt.has("playerOrder") && !prompt.has("items")) {
            var messages = prompt.getAsJsonArray("messages");
            if (instruction.startsWith("Decide whether this public group conversation")
                    && messages != null && !messages.isEmpty()) {
                var latest = messages.get(messages.size() - 1).getAsJsonObject();
                var candidates = prompt.get("characters");
                if (NightGroupVideoAcceptanceDriver.SPONSOR_QUESTION.equals(string(latest, "text"))
                        && "PLAYER".equals(string(latest, "speaker")) && isNumber(latest.get("sequence"))
                        && candidates != null && candidates.isJsonArray() && !candidates.getAsJsonArray().isEmpty()
                        && !string(candidates.getAsJsonArray().get(0).getAsJsonObject(), "name").isBlank()) {
                    return JSON.toJson(Map.of("kind", "followup", "candidate", 0, "quote", latest.get("sequence")));
                }
            }
            if (instruction.startsWith("Respond in character") && prompt.has("role")
                    && hasMessage(prompt, NightGroupVideoAcceptanceDriver.SPONSOR_QUESTION, true)) {
                return JSON.toJson(Map.of("mode", "public", "text", NightGroupVideoAcceptanceDriver.SPONSOR_ANSWER));
            }
        }
        if ((phase.equals("WORK_SETUP") || phase.equals("WORK_START")) && prompt.has("characters")
                && hasMessage(prompt, NightGroupVideoAcceptanceDriver.GROUP_TOPIC, false)
                && instruction.startsWith("Decide whether this public group conversation")) {
            return "{\"kind\":\"silent\",\"candidate\":null,\"quote\":null}";
        }
        if (!phase.equals("SPEECH") || questions == null || !prompt.has("taskFacts") || !prompt.has("role")) return null;
        String name = string(prompt, "character");
        boolean video = questions.videoName().equals(name) && questions.video().equals(string(prompt, "request"))
                && prompt.has("lines") && instruction.contains("Reply in character with plain dialogue only.");
        boolean chat = questions.chatName().equals(name) && hasMessage(prompt, questions.chat(), true)
                && !prompt.has("playerOrder");
        if (!video && !chat) return null;
        var facts = prompt.getAsJsonObject("taskFacts");
        String wood = WOOD.get(string(facts, "memberTask"));
        int required = count(facts, "required");
        int confirmed = count(facts, "confirmed_for_goal");
        int delivered = count(facts, "verified_delivery");
        if (wood == null || required != 24 || confirmed < 0 || confirmed > required
                || delivered < 0 || delivered > confirmed) return null;
        String answer = "我负责收集" + wood + "，已确认" + confirmed + "/" + required + "，已交付" + delivered + "。WORKLOG8";
        if (chat) return JSON.toJson(Map.of("mode", "public", "text", answer));
        if (replies.putIfAbsent(answer, prompt) != null || workAudio() != null) return null;
        Hold hold = holdSynthesis("WORKLOG8");
        hold.release();
        return answer;
    }

    private static boolean hasMessage(JsonObject prompt, String question, boolean quoted) {
        if (!prompt.has("messages") || (quoted && !prompt.has("replyTo"))) return false;
        for (var entry : prompt.getAsJsonArray("messages")) {
            var row = entry.getAsJsonObject();
            if (question.equals(string(row, "text"))
                    && (!quoted || prompt.get("replyTo").equals(row.get("sequence")))) return true;
        }
        return false;
    }

    private static String string(JsonObject object, String key) {
        var value = object.get(key);
        return isString(value) ? value.getAsString() : "";
    }

    static int count(JsonObject object, String key) {
        var value = object.get(key);
        if (!isNumber(value)) return -1;
        try {
            return value.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException invalid) {
            return -1;
        }
    }

    private void tts(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        long nanos = System.nanoTime();
        String account = account(exchange, "tts");
        String phase = stage.get();
        if ((!four() && !milestone(phase) && !privatePhase(phase) && !(strict && phase.equals("SPEECH"))) || !account.equals("host")) {
            reject(exchange, "tts", account, nanos);
            return;
        }
        var requestBody = body(exchange);
        String model = milestone(phase) ? string(requestBody, "model") : requestBody.get("model").getAsString();
        if (strict && (!exchange.getRequestURI().getPath().equals("/tts")
                || !exchange.getRequestMethod().equals("POST")
                || !VoiceIds.modelForVoice(VoiceIds.DEFAULT_VOICE).equals(model))) {
            if (milestone(phase)) {
                String reason = !"/tts".equals(exchange.getRequestURI().getPath()) ? "route"
                        : !"POST".equals(exchange.getRequestMethod()) ? "method" : "model";
                rejectWithDiagnostic(exchange, "tts", account, phase, nanos, reason, new JsonObject());
            } else {
                reject(exchange, "tts", account, nanos);
            }
            return;
        }
        var input = requestBody.getAsJsonObject("input");
        String words = input.get("text").getAsString();
        String key = privatePhase(phase) ? phase : words;
        Hold hold = privatePhase(phase) ? (words.equals(privateWords.get(phase)) ? holds.get(phase) : null)
                : four() || (milestone(phase) && phase.equals(milestoneStages.get(words)))
                ? holds.get(words) : phase.equals("SPEECH") && words.endsWith("WORKLOG8") ? workAudio() : null;
        if (hold == null || !replies.containsKey(key) || !VoiceIds.DEFAULT_VOICE.equals(input.get("voice").getAsString())) {
            reject(exchange, "tts", account, nanos);
            return;
        }
        synchronized (hold) {
            if ((milestone(phase) || privatePhase(phase)) && hold.arrived().isDone()) {
                reject(exchange, "tts", account, nanos);
                return;
            }
            String hash = NightGroupVideoMediaProbe.hash(hold.audio());
            receipts.add(new Receipt("tts", account, phase, nanos, 200, words, replies.get(key), hash, "", model,
                    (milestone(phase) || privatePhase(phase)) ? requestBody : null));
            hold.arrived().complete(null);
        }
        try (exchange) {
            try {
                hold.released().get(30, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("FOUR synthesis interrupted", interrupted);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                throw new IOException("FOUR synthesis gate failed", failure);
            }
            json(exchange, Map.of("output", Map.of("audio", Map.of("url",
                    endpoint.resolve("/audio/" + hold.index()).toString()))));
        }
    }

    private void audio(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        long nanos = System.nanoTime();
        String phase = stage.get();
        if (four() || ((milestone(phase) || privatePhase(phase) || strict && phase.equals("SPEECH"))
                && exchange.getRequestMethod().equals("GET"))) {
            for (var row : holds.entrySet()) {
                if (!four() && !(privatePhase(phase) ? phase.equals(row.getKey()) : milestone(phase) ? phase.equals(milestoneStages.get(row.getKey()))
                        : row.getKey().equals("WORKLOG8"))) continue;
                Hold hold = row.getValue();
                if (exchange.getRequestURI().getPath().equals("/audio/" + hold.index())
                        && hold.arrived().isDone() && hold.released().isDone()) {
                    synchronized (hold) {
                        if ((milestone(phase) || privatePhase(phase)) && hold.downloaded().isDone()) break;
                        respond(exchange, 200, hold.audio(), "audio/mpeg");
                        receipts.add(new Receipt("audio", "host", stage.get(), nanos, 200, privatePhase(phase) ? privateWords.get(phase) : row.getKey(),
                                (four() || milestone(phase) || privatePhase(phase)) ? replies.get(row.getKey()) : replies.entrySet().stream()
                                        .filter(reply -> reply.getKey().endsWith("WORKLOG8")).findFirst().orElseThrow().getValue(), NightGroupVideoMediaProbe.hash(hold.audio()), "", ""));
                        hold.downloaded().complete(null);
                    }
                    return;
                }
            }
        }
        reject(exchange, "audio", "unattributed", nanos);
    }

    private void reject(HttpExchange exchange, String boundary, String account, long nanos) throws IOException {
        String phase = stage.get();
        if (privatePhase(phase) || milestone(phase)) {
            String path = exchange.getRequestURI().getPath();
            String reason = switch (boundary) {
                case "tts" -> !"/tts".equals(path) ? "route"
                        : !"POST".equals(exchange.getRequestMethod()) ? "method"
                        : !"host".equals(account) ? "account" : "tts_voice_or_hold";
                case "audio" -> !"GET".equals(exchange.getRequestMethod()) ? "method" : "audio_route_or_hold";
                default -> "route";
            };
            rejectWithDiagnostic(exchange, boundary, account, phase, nanos, reason, new JsonObject());
            return;
        }
        receipts.add(new Receipt(boundary, account, phase,
                nanos, 400, "", null, "", "", ""));
        respond(exchange, 400, new byte[0], "text/plain");
    }

    private static String account(HttpExchange exchange, String service) {
        return ("Bearer " + GroupPayerSmokePayments.key("host", service))
                .equals(exchange.getRequestHeaders().getFirst("Authorization")) ? "host" : "rejected";
    }

    private static JsonObject body(HttpExchange exchange) throws IOException {
        return JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    private static void json(HttpExchange exchange, Object value) throws IOException {
        respond(exchange, 200, JSON.toJson(value).getBytes(StandardCharsets.UTF_8), "application/json");
    }

    private static void respond(HttpExchange exchange, int status, byte[] bytes, String type) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @Override public void close() {
        holds.values().forEach(Hold::release);
        http.stop(0);
        executor.shutdownNow();
    }
}
