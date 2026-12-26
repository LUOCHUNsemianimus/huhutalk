package com.huhutalk.client.assist;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.vision.VisionSites;
import net.minecraft.client.Minecraft;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class AskAiClient {
    public enum Status { OK, NO_KEY, AUTH, BALANCE, RATE, SERVICE, NETWORK, INVALID_RESPONSE }
    public record Source(String title, String body) {}
    public record Turn(String question, String answer) {}
    public record Reply(Status status, String answer, String question) {
        public Reply(Status status, String answer) {
            this(status, answer, "");
        }
    }

    private static final URI ENDPOINT = URI.create("https://api.deepseek.com/chat/completions");
    private static final Pattern KEY_PATTERN = Pattern.compile("(?i)\\bsk-[a-z0-9_-]{12,}");
    private static final String INSTRUCTIONS = """
            Your name is Null, the in-game assistant for HuhuTalk. Keep your name unchanged in every language.
            Reply briefly in plain text using the player's language. Use the supplied public help for feature
            claims. If the help leaves a detail unclear, offer a safe check or ask a focused follow-up.
            Distinguish speech input, speech synthesis, and the model connection. Never request API keys,
            claim to have changed settings, or infer current settings from an earlier reply.
            """;
    private static volatile String personalKey = "";

    private AskAiClient() {}

    public static boolean hasKey() {
        return !personalKey.isEmpty();
    }

    public static boolean setKey(String input) {
        String key = input.strip();
        if (key.length() > 256 || !key.chars().allMatch(c -> c >= 33 && c <= 126)) return false;
        personalKey = key;
        return true;
    }

    public static String redact(String text) {
        return redact(text, personalKey);
    }

    private static String redact(String text, String secret) {
        String value = secret.isEmpty() ? text : text.replace(secret, "[redacted]");
        return KEY_PATTERN.matcher(value).replaceAll("[redacted]");
    }

    public static boolean canUseLocalSite() {
        Minecraft client = Minecraft.getInstance();
        var server = client.getSingleplayerServer();
        return client.player != null && server != null && server.isSingleplayerOwner(client.player.getGameProfile());
    }

    public static CompletableFuture<Reply> ask(String question, Turn prior, List<Source> sources,
                                                String version, String language, boolean maidInstalled) {
        return askWithHistory(question, historyOf(prior), sources, version, language, maidInstalled);
    }

    public static CompletableFuture<Reply> askWithHistory(String question, List<Turn> history, List<Source> sources,
                                                           String version, String language, boolean maidInstalled) {
        return askWithHistory(question, history, sources, version, language, maidInstalled, null);
    }

    public static CompletableFuture<Reply> askWithHistory(String question, List<Turn> history, List<Source> sources,
                                                           String version, String language, boolean maidInstalled, AskAiTools.Lookup lookup) {
        return send(personalKey, question, history, sources, version, language, maidInstalled, lookup);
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
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null || !canUseLocalSite()) return CompletableFuture.completedFuture(failure(Status.NO_KEY));
        var reply = new CompletableFuture<Reply>();
        server.execute(() -> {
            if (reply.isDone()) return;
            String secret = localSiteKey();
            if (secret.isBlank()) {
                reply.complete(failure(Status.NO_KEY));
                return;
            }
            var request = send(secret, question, history, sources, version, language, true, lookup);
            reply.whenComplete((result, error) -> {
                if (reply.isCancelled() || error != null) request.cancel(true);
            });
            request.whenComplete((result, error) -> reply.complete(error == null ? result : failure(Status.NETWORK)));
        });
        return reply.orTimeout(lookup == null ? 32 : 60, TimeUnit.SECONDS);
    }

    private static String localSiteKey() {
        try {
            if (!VisionSites.hasKey("deepseek")) return "";
            var site = VisionSites.resolve("deepseek");
            URI uri = URI.create(site.url());
            return "https".equalsIgnoreCase(uri.getScheme()) && ENDPOINT.getHost().equalsIgnoreCase(uri.getHost())
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                    ? site.apiKey() : "";
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    private static CompletableFuture<Reply> send(String key, String question, List<Turn> history,
                                                  List<Source> sources, String version, String language,
                                                  boolean maidInstalled, AskAiTools.Lookup lookup) {
        if (key.isBlank()) return CompletableFuture.completedFuture(failure(Status.NO_KEY));
        JsonObject body = requestBodyWithHistory(question, history, sources, version, language, maidInstalled, key);
        JsonArray messages = body.getAsJsonArray("messages");
        String sent = messages.get(messages.size() - 1).getAsJsonObject().get("content").getAsString();
        return AskAiTools.run(body, lookup, Minecraft.getInstance(), payload -> {
            HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
                    .timeout(Duration.ofSeconds(28))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8)).build();
            var exchange = Connection.HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            var response = exchange.thenApply(r -> new AskAiTools.Result(r.statusCode(), r.body()));
            response.whenComplete((result, failure) -> {
                if (response.isCancelled()) exchange.cancel(true);
            });
            return response;
        }, result -> {
            Reply decoded = parseReply(result.code(), result.body());
            return decoded.status() == Status.OK
                    ? new Reply(Status.OK, redact(redact(decoded.answer(), key)), sent) : decoded;
        });
    }

    private static final class Connection {
        private static final HttpClient HTTP = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private static List<Turn> historyOf(Turn prior) {
        return prior == null ? List.of() : List.of(prior);
    }

    static JsonObject requestBody(String question, Turn prior, List<Source> sources, String version,
                                  String language, boolean maidInstalled, String secret) {
        return requestBodyWithHistory(question, historyOf(prior), sources, version, language, maidInstalled, secret);
    }

    static JsonObject requestBodyWithHistory(String question, List<Turn> history, List<Source> sources,
                                             String version, String language, boolean maidInstalled, String secret) {
        JsonObject input = new JsonObject();
        input.addProperty("model", "deepseek-flash");
        input.addProperty("max_tokens", 700);
        JsonObject thinking = new JsonObject();
        thinking.addProperty("type", "disabled");
        input.add("thinking", thinking);

        StringBuilder context = new StringBuilder(INSTRUCTIONS)
                .append("\nGame language: ").append(language).append("\nHuhuTalk version: ").append(version)
                .append("\nTouhou Little Maid installed: ").append(maidInstalled);
        for (Source source : sources) {
            context.append("\n\n").append(source.title()).append('\n').append(source.body());
        }
        JsonArray messages = new JsonArray();
        add(messages, "system", context.toString(), secret);
        List<Turn> recent = history == null ? List.of() : history;
        for (Turn turn : recent.subList(Math.max(0, recent.size() - 4), recent.size())) {
            if (turn == null) continue;
            add(messages, "user", turn.question(), secret);
            add(messages, "assistant", turn.answer(), secret);
        }
        add(messages, "user", question, secret);
        input.add("messages", messages);
        return input;
    }

    private static void add(JsonArray messages, String role, String text, String secret) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", redact(redact(text, secret)));
        messages.add(message);
    }

    private static Reply failure(Status status) {
        return new Reply(status, "");
    }

    static Reply parseReply(int code, String body) {
        if (code != 200) {
            return failure(switch (code) {
                case 401, 403 -> Status.AUTH;
                case 402 -> Status.BALANCE;
                case 429 -> Status.RATE;
                default -> Status.SERVICE;
            });
        }
        try {
            JsonObject choice = JsonParser.parseString(body).getAsJsonObject()
                    .getAsJsonArray("choices").get(0).getAsJsonObject();
            if (!List.of("stop", "length").contains(choice.get("finish_reason").getAsString())) {
                return failure(Status.INVALID_RESPONSE);
            }
            var content = choice.getAsJsonObject("message").get("content");
            if (!content.isJsonPrimitive() || !content.getAsJsonPrimitive().isString()) {
                return failure(Status.INVALID_RESPONSE);
            }
            String answer = content.getAsString().strip();
            if (answer.isEmpty()) return failure(Status.INVALID_RESPONSE);
            int length = Math.min(3600, answer.codePointCount(0, answer.length()));
            return new Reply(Status.OK, answer.substring(0, answer.offsetByCodePoints(0, length)));
        } catch (RuntimeException malformed) {
            return failure(Status.INVALID_RESPONSE);
        }
    }
}
