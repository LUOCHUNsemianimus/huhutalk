package com.huhutalk.core.social.groupdialogue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.core.voice.QwenTtsClient;
import com.huhutalk.core.voice.QwenTtsClient.VoiceSynthesis;
import com.huhutalk.core.voice.VoiceException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Server adapter for group text and video. Call during the room's execution hold on the server thread.
 * Consume results on the server executor and recheck the room's execution hold before delivering them.
 * Keep one instance per payment service. Voice authorization must consult current server-side permissions.
 */
public final class GroupProviderTransport {
    public enum Outcome { NOT_SENT, UNKNOWN, FAILED, SUCCEEDED }

    public record Result<T>(Outcome outcome, T value) {
        @Override public String toString() { return outcome.name(); }
    }

    @FunctionalInterface
    public interface VoiceAuthority {
        /** Resolves the currently authorized voice for this maid and the bound payer. */
        Optional<String> authorizedVoice(Entry entry);
    }

    private record Receipt<T>(Outcome outcome, T value, Usage usage) {}

    private static final Gson GSON = new Gson();
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final int MAX_PROMPT = 65_536;
    private static final int MAX_RESPONSE = 256 * 1024;
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    private static final QwenTtsClient VOICE = QwenTtsClient.production(() -> null);
    private static final Semaphore LLM_SLOTS = new Semaphore(4);
    private static final Semaphore VOICE_SLOTS = new Semaphore(QwenTtsClient.MAX_CONCURRENT_TASKS);

    private final GroupPaymentService payments;
    private final VoiceAuthority voices;
    private final URI llmEndpoint;
    private final QwenTtsClient tts;

    public GroupProviderTransport(GroupPaymentService payments, VoiceAuthority voices) {
        this(payments, voices, null, VOICE);
    }

    GroupProviderTransport(GroupPaymentService payments, VoiceAuthority voices, URI llmEndpoint, QwenTtsClient tts) {
        this(payments, voices, llmEndpoint, tts, payments.recognitionWorkspace() == null ? null :
                URI.create("https://" + payments.recognitionWorkspace()
                        + ".cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions"));
    }

    GroupProviderTransport(GroupPaymentService payments, VoiceAuthority voices, URI llmEndpoint,
                           QwenTtsClient tts, URI recognitionEndpoint) {
        this.recognitionEndpoint = recognitionEndpoint;
        this.payments = payments;
        this.voices = voices;
        this.llmEndpoint = llmEndpoint;
        this.tts = tts;
    }

    private static final Semaphore RECOGNITION_SLOTS = new Semaphore(4);
    private final java.util.Set<UUID> recognizing = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final URI recognitionEndpoint;

    /** Production uses the credential's own provider endpoint; fixtures inject an explicit loopback endpoint. */
    private URI llmEndpointFor(Provider provider) {
        return llmEndpoint != null ? llmEndpoint : URI.create(provider.endpoint());
    }

    public CompletionStage<Result<String>> recognize(Object connection, UUID group, UUID call, long sequence,
            long consentVersion, byte[] pcm) throws IOException {
        // Little-endian, 16 kHz, mono, signed 16-bit PCM. Bound the request to 250 ms through 8 seconds.
        if (recognitionEndpoint == null || pcm.length < 8_000 || pcm.length > 256_000 || pcm.length % 2 != 0) {
            return CompletableFuture.completedStage(new Result<>(Outcome.NOT_SENT, null));
        }
        UUID owner = payments.recognitionOwner(connection);
        if (owner == null || !recognizing.add(owner)) {
            return CompletableFuture.completedStage(new Result<>(Outcome.NOT_SENT, null));
        }
        if (!RECOGNITION_SLOTS.tryAcquire()) {
            recognizing.remove(owner);
            return CompletableFuture.completedStage(new Result<>(Outcome.NOT_SENT, null));
        }
        UUID operation = UUID.randomUUID();
        var pending = new CompletableFuture<Receipt<String>>();
        var audio = new Usage(null, null, null, null, null, (long) pcm.length, pcm.length / 32L);
        boolean submitted = false;
        try {
            submitted = payments.startRecognition(connection, group, call, sequence, consentVersion, audio,
                    (provider, key) -> sendRecognition(key, pcm).whenComplete((receipt, error) -> pending.complete(
                            error == null ? receipt : new Receipt<>(Outcome.UNKNOWN, null, audio))), operation);
        } finally {
            if (!submitted) releaseRecognition(owner);
        }
        if (!submitted) return CompletableFuture.completedStage(new Result<>(Outcome.NOT_SENT, null));
        return pending.thenApplyAsync(receipt -> {
            try {
                if (receipt.outcome() == Outcome.UNKNOWN) return new Result<String>(Outcome.UNKNOWN, null);
                var counts = receipt.usage();
                var usage = new Usage(counts == null ? null : counts.inputTokens(),
                        counts == null ? null : counts.outputTokens(), counts == null ? null : counts.totalTokens(),
                        null, null, audio.audioBytes(), audio.audioMillis());
                var status = receipt.outcome() == Outcome.SUCCEEDED ? Status.SUCCEEDED : Status.FAILED;
                return payments.settle(operation, status, usage) ? new Result<>(receipt.outcome(), receipt.value())
                        : new Result<String>(Outcome.UNKNOWN, null);
            } catch (IOException failure) {
                return new Result<String>(Outcome.UNKNOWN, null);
            } finally {
                releaseRecognition(owner);
            }
        }).minimalCompletionStage();
    }

    private void releaseRecognition(UUID owner) {
        recognizing.remove(owner);
        RECOGNITION_SLOTS.release();
    }

    private CompletableFuture<Receipt<String>> sendRecognition(String key, byte[] pcm) {
        var wav = ByteBuffer.allocate(44 + pcm.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        wav.putInt(0x46464952).putInt(36 + pcm.length).putInt(0x45564157);
        wav.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1);
        wav.putInt(16_000).putInt(32_000).putShort((short) 2).putShort((short) 16);
        wav.putInt(0x61746164).putInt(pcm.length).put(pcm);
        String data = "data:audio/wav;base64," + java.util.Base64.getEncoder().encodeToString(wav.array());
        String body = GSON.toJson(Map.of("model", "qwen3-asr-flash", "stream", false,
                "messages", List.of(Map.of("role", "user", "content",
                        List.of(Map.of("type", "input_audio", "input_audio", Map.of("data", data)))))));
        var request = HttpRequest.newBuilder(recognitionEndpoint).timeout(TIMEOUT)
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HTTP.sendAsync(request, response -> new LimitedBody())
                .thenApply(response -> readReply(response, answer -> answer.length() <= 1024));
    }

    /** Validate the decision grammar and permitted result against the submitted context. */
    public CompletionStage<Result<String>> judgment(Reservation reservation, String instruction, String prompt,
                                                     Predicate<String> validDecision) throws IOException {
        return judgment(reservation, instruction, prompt, validDecision, null);
    }

    public CompletionStage<Result<String>> judgment(Reservation reservation, String instruction, String prompt,
            Predicate<String> validDecision,
            com.huhutalk.core.social.SocialModel.DispatchObserver observer) throws IOException {
        return llm(reservation, Stage.JUDGMENT, instruction, prompt, validDecision, true, observer);
    }

    /** Request a JSON object and validate it against the caller's summary output contract. */
    public CompletionStage<Result<String>> summary(Reservation reservation, String instruction, String prompt,
                                                    Predicate<String> validSummary) throws IOException {
        return summary(reservation, instruction, prompt, validSummary, null);
    }

    public CompletionStage<Result<String>> summary(Reservation reservation, String instruction, String prompt,
            Predicate<String> validSummary,
            com.huhutalk.core.social.SocialModel.DispatchObserver observer) throws IOException {
        return llm(reservation, Stage.SUMMARY, instruction, prompt, java.util.Objects.requireNonNull(validSummary), true, observer);
    }

    public CompletionStage<Result<String>> reply(Reservation reservation, String instruction, String prompt)
            throws IOException {
        return llm(reservation, Stage.REPLY, instruction, prompt, text -> true, false);
    }

    public CompletionStage<Result<String>> reply(Reservation reservation, String instruction, String prompt,
            com.huhutalk.core.social.SocialModel.DispatchObserver observer) throws IOException {
        return llm(reservation, Stage.REPLY, instruction, prompt, text -> true, false, observer);
    }

    public CompletionStage<Result<String>> jsonReply(Reservation reservation, String instruction, String prompt)
            throws IOException {
        return jsonReply(reservation, instruction, prompt, null);
    }

    public CompletionStage<Result<String>> jsonReply(Reservation reservation, String instruction, String prompt,
            com.huhutalk.core.social.SocialModel.DispatchObserver observer) throws IOException {
        return llm(reservation, Stage.REPLY, instruction, prompt, text -> true, true, observer);
    }

    public CompletionStage<Result<VoiceSynthesis>> synthesize(Reservation reservation, String replyText)
            throws IOException {
        if (replyText == null || replyText.isBlank() || replyText.length() > QwenTtsClient.MAX_TEXT_CHARS) {
            return notSent(reservation, Stage.SYNTHESIS);
        }
        var voice = new String[1];
        return dispatch(reservation, Stage.SYNTHESIS, VOICE_SLOTS, entry -> {
            voice[0] = voices.authorizedVoice(entry).orElse(null);
            try {
                VoiceIds.validate(voice[0]);
                return true;
            } catch (VoiceException invalid) {
                return false;
            }
        }, (provider, key) -> tts.synthesizeExplicit(replyText, voice[0], key, VoiceIds.modelForVoice(voice[0]))
                .handle((audio, error) -> {
                    if (audio != null) {
                        return new Receipt<>(Outcome.SUCCEEDED, audio, new Usage(null, null, null,
                                audio.billedCharacters(), audio.requestedCharacters(), (long) audio.byteSize()));
                    }
                    Throwable cause = error instanceof java.util.concurrent.CompletionException ? error.getCause() : error;
                    var local = new Usage(null, null, null, null,
                            (long) replyText.codePointCount(0, replyText.length()), null);
                    return new Receipt<>(cause instanceof VoiceException failure
                            && failure.code() == VoiceException.Code.HTTP ? Outcome.FAILED : Outcome.UNKNOWN,
                            null, local);
                }));
    }

    public static boolean fitsLlmInput(String instruction, String prompt) {
        return prompt != null && fitsLlmInputLength(instruction, prompt.length());
    }

    public static boolean fitsLlmInputLength(String instruction, int promptLength) {
        return instruction != null && instruction.length() <= MAX_PROMPT && promptLength <= MAX_PROMPT;
    }

    /** Uses the transport's Java character limit. */
    public static boolean shouldCompressHistory(String prompt) {
        return prompt.length() >= (MAX_PROMPT * 7 + 9) / 10;
    }

    private CompletionStage<Result<String>> llm(Reservation reservation, Stage stage, String instruction,
                                                String prompt, Predicate<String> valid, boolean json) throws IOException {
        return llm(reservation, stage, instruction, prompt, valid, json, null);
    }

    private CompletionStage<Result<String>> llm(Reservation reservation, Stage stage, String instruction,
            String prompt, Predicate<String> valid, boolean json,
            com.huhutalk.core.social.SocialModel.DispatchObserver observer) throws IOException {
        // JSON mode needs an explicit format instruction, even for plans described by example alone.
        String system = json && instruction != null && !instruction.toLowerCase(java.util.Locale.ROOT).contains("json")
                ? instruction + "\nReturn only a JSON object." : instruction;
        if (!fitsLlmInput(system, prompt)) {
            return notSent(reservation, stage);
        }
        return dispatchPrepared(reservation, stage, LLM_SLOTS, entry -> true, (provider, key, pending) -> {
            HttpRequest request;
            try {
                var body = new java.util.LinkedHashMap<String, Object>();
                body.put("model", provider.model());
                if (provider == Provider.DEEPSEEK_LLM) body.put("thinking", Map.of("type", "disabled"));
                if (json) body.put("response_format", Map.of("type", "json_object"));
                body.put("messages", List.of(
                        Map.of("role", "system", "content", system),
                        Map.of("role", "user", "content", prompt)));
                request = HttpRequest.newBuilder(llmEndpointFor(provider)).timeout(TIMEOUT)
                        .header("Authorization", "Bearer " + key)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body))).build();
            } catch (IllegalArgumentException failure) {
                if (observer == null) throw failure;
                return null;
            }
            return () -> {
                if (observer != null) {
                    try {
                        if (!observer.beforeSend(provider.id(), provider.model())) return false;
                    } catch (IOException failure) {
                        org.slf4j.LoggerFactory.getLogger(GroupProviderTransport.class)
                                .warn("Could not authorize group model before HTTP");
                        return false;
                    }
                }
                var transfer = HTTP.sendAsync(request, info -> {
                    if (observer != null) observe(observer, info.statusCode(), null);
                    return info.statusCode() == 200 ? new LimitedBody()
                            : HttpResponse.BodySubscribers.replacing(new byte[0]);
                });
                transfer.copy().orTimeout(TIMEOUT.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
                    .whenComplete((response, failed) -> {
                        if (failed != null) transfer.cancel(true);
                    }).thenApplyAsync(response -> {
                        var receipt = readReply(response, valid);
                        if (response.statusCode() != 200) {
                            org.slf4j.LoggerFactory.getLogger(GroupProviderTransport.class)
                                    .warn("Group model HTTP request failed: stage={}, provider={}, status={}",
                                            stage, provider.id(), response.statusCode());
                        }
                        if (observer != null && receipt.usage() != null && receipt.usage().totalTokens() != null
                                && receipt.usage().totalTokens() > 0
                                && receipt.usage().totalTokens() <= Integer.MAX_VALUE) {
                            observe(observer, response.statusCode(),
                                    new com.huhutalk.core.social.SocialPolicyStore.Usage(
                                            receipt.usage().totalTokens().intValue()));
                        }
                        return receipt;
                    }).whenComplete((receipt, failure) -> pending.complete(
                            failure == null ? receipt : new Receipt<>(Outcome.UNKNOWN, null, null)));
                return true;
            };
        }, observer != null);
    }

    private static void observe(com.huhutalk.core.social.SocialModel.DispatchObserver observer, int status,
            com.huhutalk.core.social.SocialPolicyStore.Usage usage) {
        try {
            observer.response(status, usage);
        } catch (IOException | RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(GroupProviderTransport.class)
                    .warn("Could not record group model HTTP status {}", status);
        }
    }

    private static Receipt<String> readReply(HttpResponse<byte[]> response, Predicate<String> valid) {
        if (response.statusCode() != 200) return new Receipt<>(Outcome.FAILED, null, null);
        var json = GSON.fromJson(new String(response.body(), java.nio.charset.StandardCharsets.UTF_8), JsonObject.class);
        var usageNode = json.get("usage");
        JsonObject counts = usageNode != null && usageNode.isJsonObject() ? usageNode.getAsJsonObject() : null;
        var usage = new Usage(counter(counts, "prompt_tokens"), counter(counts, "completion_tokens"),
                counter(counts, "total_tokens"), null, null, null);
        var choices = json.getAsJsonArray("choices");
        if (choices == null || choices.isEmpty()) return new Receipt<>(Outcome.FAILED, null, usage);
        var choice = choices.get(0).getAsJsonObject();
        var message = choice.getAsJsonObject("message");
        var content = message == null ? null : message.get("content");
        if (content == null || !content.isJsonPrimitive() || !content.getAsJsonPrimitive().isString()
                || (message.has("tool_calls") && !message.get("tool_calls").isJsonNull())) {
            return new Receipt<>(Outcome.FAILED, null, usage);
        }
        String answer = content.getAsString();
        return !answer.isBlank() && valid.test(answer)
                ? new Receipt<>(Outcome.SUCCEEDED, answer, usage) : new Receipt<>(Outcome.FAILED, null, usage);
    }

    private static Long counter(JsonObject usage, String name) {
        if (usage == null || !usage.has(name)) return null;
        var value = usage.get(name);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return null;
        try {
            long count = value.getAsBigDecimal().longValueExact();
            return count < 0 ? null : count;
        } catch (ArithmeticException | NumberFormatException invalid) {
            return null;
        }
    }

    @FunctionalInterface
    private interface Exchange<T> {
        CompletableFuture<Receipt<T>> start(Provider provider, String key);
    }

    private <T> CompletionStage<Result<T>> dispatch(Reservation reservation, Stage stage, Semaphore slots,
            Predicate<Entry> authorized, Exchange<T> exchange) throws IOException {
        return dispatchPrepared(reservation, stage, slots, authorized, (provider, key, pending) -> () -> {
            exchange.start(provider, key).whenComplete((receipt, failure) ->
                    pending.complete(failure == null ? receipt : new Receipt<>(Outcome.UNKNOWN, null, null)));
            return true;
        }, false);
    }

    private interface PreparedExchange<T> {
        GroupPaymentService.Submission prepare(Provider provider, String key, CompletableFuture<Receipt<T>> pending);
    }

    private <T> CompletionStage<Result<T>> dispatchPrepared(Reservation reservation, Stage stage, Semaphore slots,
            Predicate<Entry> authorized, PreparedExchange<T> exchange, boolean prepareBeforeSubmission) throws IOException {
        if (!slots.tryAcquire()) return notSent(reservation, stage);
        var pending = new CompletableFuture<Receipt<T>>();
        boolean sent = false;
        try {
            sent = payments.submit(reservation, stage, authorized, (provider, key) ->
                    prepareBeforeSubmission ? exchange.prepare(provider, key, pending)
                            : () -> exchange.prepare(provider, key, pending).start());
        } finally {
            if (!sent) slots.release();
        }
        if (!sent) return CompletableFuture.completedFuture(new Result<>(Outcome.NOT_SENT, null));
        return pending.handleAsync((receipt, failure) -> {
            try {
                if (receipt.outcome() == Outcome.UNKNOWN) {
                    if (receipt.usage() != null) payments.recordUnknownUsage(reservation.operationId(), receipt.usage());
                    return new Result<T>(Outcome.UNKNOWN, null);
                }
                var status = receipt.outcome() == Outcome.SUCCEEDED ? Status.SUCCEEDED : Status.FAILED;
                return payments.settle(reservation.operationId(), status, receipt.usage())
                        ? new Result<>(receipt.outcome(), receipt.value()) : new Result<T>(Outcome.UNKNOWN, null);
            } catch (IOException unavailable) {
                return new Result<T>(Outcome.UNKNOWN, null);
            } finally {
                slots.release();
            }
        }).minimalCompletionStage();
    }

    private <T> CompletionStage<Result<T>> notSent(Reservation reservation, Stage stage) throws IOException {
        payments.releaseNotSent(reservation, stage);
        return CompletableFuture.completedStage(new Result<>(Outcome.NOT_SENT, null));
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> downstream = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long received;

        @Override public CompletionStage<byte[]> getBody() { return downstream.getBody(); }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            downstream.onSubscribe(value);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            received += buffers.stream().mapToLong(ByteBuffer::remaining).sum();
            if (received > MAX_RESPONSE) {
                subscription.cancel();
                downstream.onError(new IOException("Provider response too large"));
                return;
            }
            downstream.onNext(buffers);
        }
        @Override public void onError(Throwable failure) { downstream.onError(failure); }
        @Override public void onComplete() { downstream.onComplete(); }
    }
}
