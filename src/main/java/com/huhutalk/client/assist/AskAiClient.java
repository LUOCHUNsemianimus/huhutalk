package com.huhutalk.client.assist;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.vision.VisionSites;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** The player-funded DeepSeek connection. Credentials live only in this client process. */
public final class AskAiClient {
    public enum Status {
        OK, NO_KEY, AUTH, BALANCE, RATE, SERVICE, NETWORK, INVALID_RESPONSE
    }

    public record Source(String title, String body) {}

    public record Turn(String question, String answer) {}

    /**
     * A provider reply. {@code question} is the exact redacted question that was sent, so callers
     * can store the same text for history; it stays empty for failed replies.
     */
    public record Reply(Status status, String answer, String question) {
        /** Retains the two-argument shape used by existing callers and tests. */
        public Reply(Status status, String answer) {
            this(status, answer, "");
        }

        Reply(Status status) {
            this(status, "");
        }
    }

    private static final URI ENDPOINT = URI.create("https://api.deepseek.com/chat/completions");
    private static final String MODEL = "deepseek-flash";
    private static final int MAX_ANSWER_LENGTH = 3600;
    /** Provider context is limited independently of how many turns the local history keeps. */
    private static final int CONTEXT_TURNS = 4;
    private static final Pattern API_KEY_IN_TEXT = Pattern.compile("(?i)\\bsk-[a-z0-9_-]{12,}");
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private static String key = "";

    private AskAiClient() {}

    public static boolean hasKey() {
        return !key.isEmpty();
    }

    public static boolean setKey(String input) {
        String candidate = input.strip();
        if (candidate.length() > 256 || !candidate.chars().allMatch(c -> c > 32 && c < 127)) {
            return false;
        }
        key = candidate;
        return true;
    }

    public static String redact(String text) {
        return redact(text, key);
    }

    private static String redact(String text, String secret) {
        String safe = secret.isEmpty() ? text : text.replace(secret, "[redacted]");
        return API_KEY_IN_TEXT.matcher(safe).replaceAll("[redacted]");
    }

    public static CompletableFuture<Reply> ask(String question, Turn prior, List<Source> sources,
                                                String version, String language, boolean maidInstalled) {
        return askWithHistory(question, historyOf(prior), sources, version, language, maidInstalled);
    }

    /** Follow-up call that keeps the most recent completed exchanges as bounded context. */
    public static CompletableFuture<Reply> askWithHistory(String question, List<Turn> history,
                                                           List<Source> sources, String version,
                                                           String language, boolean maidInstalled) {
        return askWithHistory(question, history, sources, version, language, maidInstalled, null);
    }

    public static CompletableFuture<Reply> askWithHistory(String question, List<Turn> history,
                                                           List<Source> sources, String version,
                                                           String language, boolean maidInstalled, AskAiTools.Lookup lookup) {
        return askWithKey(key, question, history, sources, version, language, maidInstalled, lookup);
    }

    public static boolean canUseLocalSite() {
        var client = Minecraft.getInstance();
        return client.player != null && client.getSingleplayerServer() != null
                && client.getSingleplayerServer().isSingleplayerOwner(client.player.getGameProfile());
    }

    public static CompletableFuture<Reply> askUsingLocalSite(String question, Turn prior, List<Source> sources,
                                                              String version, String language) {
        return askUsingLocalSiteWithHistory(question, historyOf(prior), sources, version, language);
    }

    public static CompletableFuture<Reply> askUsingLocalSiteWithHistory(String question, List<Turn> history,
                                                                         List<Source> sources, String version,
                                                                         String language) {
        return askUsingLocalSiteWithHistory(question, history, sources, version, language, null);
    }

    public static CompletableFuture<Reply> askUsingLocalSiteWithHistory(String question, List<Turn> history,
                                                                         List<Source> sources, String version,
                                                                         String language, AskAiTools.Lookup lookup) {
        var client = Minecraft.getInstance();
        IntegratedServer server = client.getSingleplayerServer();
        if (server == null || !canUseLocalSite()) {
            return CompletableFuture.completedFuture(new Reply(Status.NO_KEY));
        }
        var reply = new CompletableFuture<Reply>();
        server.execute(() -> {
            if (reply.isDone()) return;
            try {
                if (!VisionSites.hasKey("deepseek")) {
                    reply.complete(new Reply(Status.NO_KEY));
                    return;
                }
                var site = VisionSites.resolve("deepseek");
                URI uri = URI.create(site.url());
                if (!"https".equalsIgnoreCase(uri.getScheme()) || !"api.deepseek.com".equalsIgnoreCase(uri.getHost())
                        || uri.getRawUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) {
                    reply.complete(new Reply(Status.NO_KEY));
                    return;
                }
                var exchange = askWithKey(site.apiKey(), question, history, sources, version, language, true, lookup);
                reply.whenComplete((result, error) -> {
                    if (reply.isCancelled() || error != null) exchange.cancel(true);
                });
                exchange.whenComplete((result, error) -> {
                    if (error == null) reply.complete(result);
                    else reply.complete(new Reply(Status.NETWORK));
                });
            } catch (RuntimeException unavailable) {
                reply.complete(new Reply(Status.NO_KEY));
            }
        });
        return reply.orTimeout(lookup == null ? 32 : 60, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static CompletableFuture<Reply> askWithKey(String secret, String question, List<Turn> history,
                                                       List<Source> sources, String version, String language,
                                                       boolean maidInstalled, AskAiTools.Lookup lookup) {
        if (secret.isBlank()) {
            return CompletableFuture.completedFuture(new Reply(Status.NO_KEY));
        }
        // Redact once and send that exact text, so the stored history question matches the provider.
        String askedQuestion = redact(question, secret);
        JsonObject input = requestBodyWithHistory(askedQuestion, history, sources, version, language, maidInstalled,
                secret);
        return AskAiTools.run(input, lookup, Minecraft.getInstance(), payload -> {
            HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
                    .timeout(Duration.ofSeconds(28))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + secret)
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8)).build();
            var exchange = HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            var response = exchange.thenApply(r -> new AskAiTools.Result(r.statusCode(), r.body()));
            response.whenComplete((result, failure) -> {
                if (response.isCancelled()) exchange.cancel(true);
            });
            return response;
        }, result -> {
            Reply decoded = parseReply(result.code(), result.body());
            return decoded.status() == Status.OK
                    ? new Reply(Status.OK, redact(redact(decoded.answer(), secret)), askedQuestion) : decoded;
        });
    }

    static JsonObject requestBody(String question, Turn prior, List<Source> sources, String version,
                                  String language, boolean maidInstalled, String secret) {
        return requestBodyWithHistory(question, historyOf(prior), sources, version, language, maidInstalled, secret);
    }

    static JsonObject requestBodyWithHistory(String question, List<Turn> history, List<Source> sources,
                                             String version, String language, boolean maidInstalled,
                                             String secret) {
        JsonObject request = new JsonObject();
        request.addProperty("model", MODEL);
        request.addProperty("max_tokens", 700);
        JsonObject thinking = new JsonObject();
        thinking.addProperty("type", "disabled");
        request.add("thinking", thinking);

        StringBuilder context = new StringBuilder("""
                Your name is Null, the in-game assistant in HuhuTalk's Ask AI app.
                Introduce yourself as Null when asked who you are or when an introduction fits the conversation.
                Keep the name Null unchanged in every language. Write a short, plain-text reply
                in the player's language. Ground claims about HuhuTalk features and settings in the supplied help
                and current settings. For a broad question, briefly explain the relevant areas with documented examples.
                For a vague question, share what you can establish and ask one focused follow-up with concrete options.
                If the help does not cover a detail, ask which screen, action, or error the player means, or give a
                safe next check. Keep the exchange going without rejecting questions as outside the app's scope.
                Use the previous exchange to understand short follow-ups. Only the current settings supplied
                with this request can establish how the game is configured now; the current help and
                settings facts override any older answer from an earlier exchange, which may be out of date.
                Distinguish microphone input, speech synthesis, and the model connection.
                Do not ask for API keys. Use a current settings snapshot only if supplied; distinguish configured
                switches from effective permissions. Never claim you changed a setting. Explain general features
                from the help, and only report a group's or maid's current settings from data scoped to that group
                or maid. Explain unfamiliar
                options by describing what the player would see in the game. For a troubleshooting question, lead
                with a verified blocker from the snapshot if present, then identify the relevant setting and what
                to change. Do not treat a possible blocker as an observed fact. If the settings allow the feature,
                say that and explain the next condition to check.
                """);
        context.append("\nGame language: ").append(language).append("\nHuhuTalk version: ")
                .append(version).append("\nTouhou Little Maid installed: ").append(maidInstalled).append('\n');
        for (Source source : sources) {
            context.append("\n").append(source.title()).append("\n").append(source.body()).append('\n');
        }
        JsonArray messages = new JsonArray();
        messages.add(message("system", context.toString()));
        List<Turn> recent = history == null ? List.of() : history;
        int first = Math.max(0, recent.size() - CONTEXT_TURNS);
        for (int i = first; i < recent.size(); i++) {
            Turn turn = recent.get(i);
            if (turn == null) continue;
            messages.add(message("user", redact(turn.question(), secret)));
            messages.add(message("assistant", redact(turn.answer(), secret)));
        }
        messages.add(message("user", redact(question, secret)));
        request.add("messages", messages);
        return request;
    }

    private static List<Turn> historyOf(Turn prior) {
        return prior == null ? List.of() : List.of(prior);
    }

    private static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }

    static Reply parseReply(int httpStatus, String body) {
        Status status = switch (httpStatus) {
            case 200 -> Status.OK;
            case 401, 403 -> Status.AUTH;
            case 402 -> Status.BALANCE;
            case 429 -> Status.RATE;
            default -> Status.SERVICE;
        };
        if (status != Status.OK) {
            return new Reply(status);
        }
        try {
            JsonObject choice = JsonParser.parseString(body).getAsJsonObject()
                    .getAsJsonArray("choices").get(0).getAsJsonObject();
            var finish = choice.get("finish_reason");
            if (finish == null || !finish.isJsonPrimitive()
                    || !List.of("stop", "length").contains(finish.getAsString())) {
                return new Reply(Status.INVALID_RESPONSE);
            }
            var content = choice.getAsJsonObject("message").get("content");
            if (content == null || !content.isJsonPrimitive() || !content.getAsJsonPrimitive().isString()) {
                return new Reply(Status.INVALID_RESPONSE);
            }
            String answer = content.getAsString().strip();
            if (answer.isEmpty()) {
                return new Reply(Status.INVALID_RESPONSE);
            }
            int cutoff = answer.offsetByCodePoints(0,
                    Math.min(MAX_ANSWER_LENGTH, answer.codePointCount(0, answer.length())));
            return new Reply(Status.OK, answer.substring(0, cutoff));
        } catch (RuntimeException malformed) {
            return new Reply(Status.INVALID_RESPONSE);
        }
    }
}
