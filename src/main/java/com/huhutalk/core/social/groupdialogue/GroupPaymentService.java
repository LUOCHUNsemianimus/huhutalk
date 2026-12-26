package com.huhutalk.core.social.groupdialogue;

import com.google.gson.Gson;
import com.huhutalk.core.social.GroupDialogueScheduler.Event;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Request;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Server-only authorization and accounting. Connections, requests and execution gates are supplied by the server adapter. */
public final class GroupPaymentService implements AutoCloseable {
    public enum Slot { LLM, TTS }
    public enum Stage { JUDGMENT, REPLY, SYNTHESIS, RECOGNITION, SUMMARY }
    public enum Status { RESERVED, UNKNOWN, SUCCEEDED, FAILED, RELEASED }
    public enum Failure { NONE, OUTCOME_UNKNOWN, PROVIDER_FAILURE, REVOKED, NOT_SENT, DAILY_LIMIT }
    public enum PayerType { PERSONAL, SPONSOR }

    public interface Authority {
        /** Resolves a current authenticated connection after checking the credential-management channel. */
        Optional<UUID> credentialOwner(Object connection);
        /** Resolves a current connection allowed to use its own provisioned credentials. */
        default Optional<UUID> paymentOwner(Object connection) {
            return credentialOwner(connection);
        }
        /** Whether this identity is currently a group owner or server owner for this group. */
        boolean maySponsor(UUID group, UUID player);
        default Optional<UUID> soleGroupPayer(UUID group) { return Optional.empty(); }
        /** Rechecks live scope, membership, target, source, permissions and the stage's execution hold. */
        boolean maySend(Request request, Stage stage, UUID maid);
        /** Whether production group text requires the official DeepSeek provider over any stored legacy credential. */
        default boolean requiresDeepSeekText() {
            return false;
        }
        /** Server-side platform key an authorized identity may reuse for this slot, or null when unavailable. */
        default String inheritedGroupKey(UUID identity, Slot slot) {
            return null;
        }
    }

    public static boolean trustedManagementTransport(boolean integrated, boolean dedicated, boolean owner,
                                                     boolean memory, boolean online, boolean encrypted) {
        if (memory) return integrated && owner;
        // Integrated LAN login can fall back to an offline profile even after enabling encryption.
        return dedicated && !integrated && online && encrypted;
    }

    public enum Provider {
        DASHSCOPE_LLM(Slot.LLM, "dashscope-llm", "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
                "qwen-plus"),
        DEEPSEEK_LLM(Slot.LLM, "deepseek-llm", "https://api.deepseek.com/chat/completions", "deepseek-flash"),
        DASHSCOPE_TTS(Slot.TTS, "dashscope-tts", com.huhutalk.core.voice.QwenTtsClient.DEFAULT_ENDPOINT_TEXT,
                com.huhutalk.common.voice.VoiceIds.COSYVOICE_MODEL);

        private final Slot slot;
        private final String id;
        private final String endpoint;
        private final String model;

        Provider(Slot slot, String id, String endpoint, String model) {
            this.slot = slot;
            this.id = id;
            this.endpoint = endpoint;
            this.model = model;
        }

        public String id() { return id; }
        public String endpoint() { return endpoint; }
        public String model() { return model; }
    }

    public enum TextState { READY, MISSING_CREDENTIAL, SPONSOR_DISABLED, SPONSOR_REVOKED, DAILY_LIMIT }

    public record TextSource(TextState state, String provider, String model) {}

    private TextSource textSource(UUID group, UUID personal, Binding binding, String day) {
        Sponsor sponsor = personal == null ? effectiveSponsor(group) : null;
        if (personal == null && (sponsor == null || !sponsor.active()))
            return new TextSource(TextState.SPONSOR_DISABLED, null, null);
        if (sponsor != null && !authority.maySponsor(group, sponsor.owner()))
            return new TextSource(TextState.SPONSOR_REVOKED, null, null);
        Credential llm = credential(personal == null ? sponsor.owner() : personal, Slot.LLM);
        if (llm == null) return new TextSource(TextState.MISSING_CREDENTIAL, null, null);
        if (personal == null && binding == null)
            return new TextSource(TextState.SPONSOR_REVOKED, null, null);
        var status = quotaReached(group, binding, day) ? TextState.DAILY_LIMIT : TextState.READY;
        return new TextSource(status, llm.provider().id(), llm.provider().model());
    }

    private boolean quotaReached(UUID group, Binding binding, String day) {
        return binding != null && binding.type() == PayerType.SPONSOR && binding.limit() >= 0 && used(group, day) >= binding.limit();
    }

    private String utcDay() {
        return clock.instant().atOffset(ZoneOffset.UTC).toLocalDate().toString();
    }

    public synchronized String quotaDay() { return utcDay(); }

    public synchronized TextSource personalTextSource(Object connection) throws IOException {
        checkAvailable();
        return textSource(null, authenticate(connection), null, utcDay());
    }

    /** Server-side scheduling view for callers that have already verified group membership. */
    public synchronized TextState sponsoredTextState(UUID group) throws IOException {
        checkAvailable();
        activatePreparedSponsor(group);
        return textSource(group, null, bindingForSponsor(group), utcDay()).state();
    }

    public synchronized TextState ordinaryTextState(UUID group) throws IOException {
        TextState state = sponsoredTextState(group);
        Binding payer = bindingForSponsor(group);
        return state == TextState.DAILY_LIMIT && implicitPersonal(payer) ? TextState.READY : state;
    }

    /** A smart player turn needs both a decision and an actor. Do not spend the last
     * shared unit on the decision alone. Actual sends still recheck the live binding. */
    public synchronized TextState playerDirectorState(UUID group) throws IOException {
        TextState state = ordinaryTextState(group);
        if (state != TextState.READY) return state;
        Binding payer = bindingForSponsor(group);
        if (payer == null) return TextState.SPONSOR_REVOKED;
        if (implicitPersonal(payer) || payer.limit() < 0) return TextState.READY;
        return used(group, utcDay()) + 2 <= payer.limit() ? TextState.READY : TextState.DAILY_LIMIT;
    }

    public synchronized long openingAllowance(UUID group) throws IOException {
        checkAvailable();
        Binding payer=bindingForSponsor(group);
        if (payer==null) return 0;
        return payer.limit()<0 ? Long.MAX_VALUE :
                com.huhutalk.common.chat.PaceProfile.target(payer.limit())-used(group,utcDay());
    }

    public synchronized boolean canJudgeAutonomously(UUID group, boolean opening) throws IOException {
        checkAvailable();
        Binding payer = bindingForSponsor(group);
        return payer != null && com.huhutalk.common.chat.PaceProfile.canJudge(
                used(group, utcDay()), payer.limit(), opening);
    }

    private static boolean implicitPersonal(Binding payer) {
        return payer != null && payer.type() == PayerType.SPONSOR
                && payer.authorization() == 0 && payer.limit() != 0;
    }

    // Only the sole member's own text. Keep the binding for credential and membership rechecks.
    private static boolean personalText(Request request, Binding payer, Stage stage) {
        return implicitPersonal(payer) && request.trigger() == Trigger.CONTEXT
                && payer.owner().equals(request.player()) && request.scope().call().isEmpty()
                && request.event().source() == Source.GROUP_MESSAGE
                && (stage == Stage.JUDGMENT || stage == Stage.REPLY);
    }

    /** Read-only, non-sensitive status for an already authorized group. */
    public synchronized boolean autonomyPaymentEnabled(UUID group) throws IOException {
        checkAvailable();
        Binding payer = bindingForSponsor(group);
        return payer != null && payer.limit() != 0;
    }

    public enum Funding { SOLE, SELF, SHARED, PAUSED, REQUIRED, UNAVAILABLE }
    public record Diagnostic(Funding funding, TextState state) {}

    /** No activation, identity disclosure, credential values, ledger writes or model calls. */
    public synchronized Diagnostic diagnostic(UUID group, UUID viewer, boolean solo) throws IOException {
        checkAvailable();
        var sponsor = effectiveSponsor(group);
        Funding funding = sponsor == null ? (solo ? Funding.UNAVAILABLE : Funding.REQUIRED)
                : !sponsor.active() ? Funding.PAUSED
                : sponsor.owner().equals(viewer) ? (sponsor.version() == 0 ? Funding.SOLE : Funding.SELF) : Funding.SHARED;
        return new Diagnostic(funding, textSource(group, null, bindingForSponsor(group), utcDay()).state());
    }

    public record CredentialStatus(boolean present, String provider, long version) {
        /** Whether this status advertises a reused server-side platform key instead of a stored one. */
        public boolean inherited() {
            return present && (version & INHERITED_VERSION_TAG) != 0;
        }
    }
    public record Usage(Long inputTokens, Long outputTokens, Long totalTokens,
                        Long billedVoiceCharacters, Long requestedCharacters, Long audioBytes, Long audioMillis) {
        public Usage(Long inputTokens, Long outputTokens, Long totalTokens, Long billedVoiceCharacters,
                     Long requestedCharacters, Long audioBytes) {
            this(inputTokens, outputTokens, totalTokens, billedVoiceCharacters, requestedCharacters, audioBytes, null);
        }

        public Usage {
            for (Long value : new Long[]{inputTokens, outputTokens, totalTokens, billedVoiceCharacters,
                    requestedCharacters, audioBytes, audioMillis}) {
                if (value != null && value < 0) throw new IllegalArgumentException("Negative usage");
            }
        }
    }
    public record Entry(UUID requestId, UUID operationId, UUID group, UUID call, Trigger trigger,
                        UUID requester, Event event, UUID maid, PayerType payerType, UUID payer, long authorizationVersion,
                        long llmVersion, long ttsVersion, String provider, Stage stage, String utcDay,
                        int dailyLimit, int units, Status status, Failure failure, long reservedAt,
                        Long submittedAt, Long settledAt, Usage usage) {
        /** The platform voice library belongs to the owner of this inherited TTS credential. */
        public boolean usesInheritedTtsOf(UUID owner) {
            return payer.equals(owner) && (ttsVersion & INHERITED_VERSION_TAG) != 0;
        }

        private Entry transition(Status next, Failure code, long now, Usage measured) {
            return transition(next, code, now, measured, utcDay);
        }

        private Entry transition(Status next, Failure code, long now, Usage measured, String day) {
            return new Entry(requestId, operationId, group, call, trigger, requester, event, maid, payerType, payer,
                    authorizationVersion, llmVersion, ttsVersion, provider, stage, day, dailyLimit,
                    next == Status.RELEASED ? 0 : units, next, code, reservedAt,
                    status == Status.RESERVED && next == Status.UNKNOWN ? Long.valueOf(now) : submittedAt,
                    next == Status.UNKNOWN ? null : now, measured);
        }
    }

    // In-flight grants do not survive an invite followed by a leave, even if the final payer is identical.
    private final Map<UUID, Object> audiences = new HashMap<>();

    public synchronized void membershipChanged(UUID group) {
        audiences.remove(group);
    }

    public static final class Reservation {
        private final Object audience;
        private final GroupPaymentService service;
        private final Request request;
        private final UUID operation;

        private final boolean textParent;
        private final Reservation retrievalParent;
        private final Object connection;

        private Reservation(GroupPaymentService service, Request request, UUID operation,
                            boolean textParent, Reservation retrievalParent, Object connection) {
            this.service = service;
            this.audience = service.audiences.computeIfAbsent(request.scope().group(), ignored -> new Object());
            this.request = request;
            this.operation = operation;
            this.textParent = textParent;
            this.retrievalParent = retrievalParent;
            this.connection = connection;
        }

        public UUID operationId() { return operation; }
    }

    @FunctionalInterface
    public interface Transport {
        /** Called once at the send boundary. Implementations must disallow redirects and sanitize their own telemetry. */
        void start(Provider provider, String secret) throws Exception;
    }

    private record Credential(Provider provider, long version, String encrypted) {}
    private record Sponsor(UUID owner, long version, int dailyLimit, long llmVersion, long ttsVersion,
                           Boolean enabled, boolean unlimited, boolean awaitingKey) {
        boolean active() {
            return enabled == null ? dailyLimit > 0 : enabled;
        }

        boolean configured() {
            return enabled != null || dailyLimit > 0;
        }
    }
    private record Binding(PayerType type, UUID owner, long authorization, long llm, long tts, int limit) {}
    private record RecognitionConsent(String workspace, long llmVersion, long version) {}
    // This is a ceiling only, never a grant. It only applies while the same player qualifies as sole payer.
    private record SoloLimit(UUID owner, int limit) {}
    private record Renewal(UUID owner, long grant, long llm, long tts, String day, long credit, Integer savedLimit) {}
    private record State(int format, Map<String, Credential> credentials, Map<UUID, Sponsor> sponsors,
                          Map<UUID, Entry> entries, Map<UUID, RecognitionConsent> recognition, Map<UUID, SoloLimit> soloLimits,
                          Map<UUID, Renewal> renewals) {}
    private static final Gson GSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String KEY_FILE = "key.bin";
    private static final String STATE_FILE = "state.json";
    /** Marks a computed inherited-key version. Stored records never carry this bit. */
    private static final long INHERITED_VERSION_TAG = 1L << 62;

    private final Authority authority;
    private final Clock clock;
    private final PaymentFiles files;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private final byte[] key;
    private final String recognitionWorkspace;
    private State state;
    private boolean unavailable;

    public static GroupPaymentService open(Path isolatedDirectory, Authority authority, Clock clock) throws IOException {
        try {
            return open(isolatedDirectory, authority, clock, System.getProperty("huhutalk.groupSttWorkspaceId"));
        } catch (IOException | RuntimeException failure) {
            throw new IOException("Group payment storage unavailable");
        }
    }

    static GroupPaymentService open(Path directory, Authority authority, Clock clock, String workspace) throws IOException {
        return new GroupPaymentService(directory, authority, clock, workspace);
    }

    private GroupPaymentService(Path directory, Authority authority, Clock clock, String workspace) throws IOException {
        recognitionWorkspace = recognitionWorkspace(workspace);
        this.authority = Objects.requireNonNull(authority);
        this.clock = Objects.requireNonNull(clock);
        files = new PaymentFiles(directory);
        lockChannel = files.lockChannel();
        try {
            lock = lockChannel.tryLock();
            if (lock == null) throw new IOException("Payment storage already open");
            byte[] rawState = files.read(STATE_FILE);
            byte[] rawKey = files.read(KEY_FILE);
            if (rawKey == null) {
                if (rawState != null) throw new IOException("Missing payment key");
                rawKey = RANDOM.generateSeed(32);
                files.write(KEY_FILE, rawKey);
            }
            if (rawKey.length != 32) throw new IOException("Invalid payment key");
            key = rawKey;
            state = rawState == null ? new State(1, new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>())
                    : GSON.fromJson(new String(rawState, StandardCharsets.UTF_8), State.class);
            if (state.format() != 1 || state.credentials() == null || state.sponsors() == null
                    || state.entries() == null) throw new IOException("Invalid payment state");
            if (state.recognition() == null || state.soloLimits() == null || state.renewals() == null) state = copy();
            var recovered = copy();
            recovered.entries().replaceAll((id, entry) -> entry.status() == Status.RESERVED
                    ? entry.transition(Status.RELEASED, Failure.NOT_SENT, clock.millis(), null) : entry);
            if (!recovered.equals(state)) persist(recovered);
        } catch (IOException | RuntimeException failure) {
            lockChannel.close();
            throw failure;
        }
    }

    static String recognitionWorkspace(String value) {
        if (value == null || !value.matches("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")) return null;
        return value.toLowerCase(java.util.Locale.ROOT);
    }

    public record RecognitionStatus(boolean enabled, boolean mayEnable, long version, String destination) {}

    public synchronized RecognitionStatus recognitionStatus(Object connection) throws IOException {
        checkAvailable();
        return recognitionStatus(authenticate(connection));
    }

    private RecognitionStatus recognitionStatus(UUID owner) {
        var consent = state.recognition().get(owner);
        var llm = legacyCredential(owner);
        boolean mayEnable = recognitionWorkspace != null && llm != null && llm.provider() == Provider.DASHSCOPE_LLM;
        boolean enabled = mayEnable && consent != null && recognitionWorkspace.equals(consent.workspace())
                && llm.version() == consent.llmVersion();
        return new RecognitionStatus(enabled, mayEnable, consent == null ? 0 : consent.version(),
                recognitionWorkspace == null ? null : "*.cn-beijing.maas.aliyuncs.com");
    }

    public synchronized boolean changeRecognition(Object connection, long expectedVersion, boolean enabled)
            throws IOException {
        checkAvailable();
        UUID owner = authenticate(connection);
        var status = recognitionStatus(owner);
        if (status.version() != expectedVersion) return false;
        if (enabled && !status.mayEnable()) throw new SecurityException("Recognition configuration unavailable");
        var next = copy();
        next.recognition().put(owner, new RecognitionConsent(enabled ? recognitionWorkspace : null,
                enabled ? legacyVersion(owner, Slot.LLM) : 0, Math.incrementExact(status.version())));
        persist(next);
        return true;
    }

    String recognitionWorkspace() {
        return recognitionWorkspace;
    }

    UUID recognitionOwner(Object connection) {
        return authority.credentialOwner(connection).orElse(null);
    }

    synchronized boolean startRecognition(Object connection, UUID group, UUID call, long sequence,
            long consentVersion, Usage usage, Transport transport, UUID operation) throws IOException {
        checkAvailable();
        UUID owner = authority.credentialOwner(connection).orElse(null);
        if (owner == null || sequence <= 0 || group == null || call == null) return false;
        var consent = recognitionStatus(owner);
        if (!consent.enabled() || consent.version() != consentVersion) return false;
        long now = clock.millis();
        for (Entry entry : state.entries().values()) {
            if (entry.stage() != Stage.RECOGNITION || !owner.equals(entry.payer())) continue;
            if (now - entry.reservedAt() < 1_000 || (call.equals(entry.call())
                    && sequence <= entry.event().sequence())) return false;
        }
        var credential = legacyCredential(owner);
        String secret = unseal(slotKey(owner, Slot.LLM), credential);
        var next = copy();
        var instant = clock.instant();
        next.entries().put(operation, new Entry(operation, operation, group, call, Trigger.EXPLICIT, owner,
                new Event(Source.VIDEO_TRANSCRIPT, sequence), null, PayerType.PERSONAL, owner, consentVersion,
                credential.version(), 0, "dashscope-asr", Stage.RECOGNITION,
                instant.atOffset(ZoneOffset.UTC).toLocalDate().toString(), 0, 0,
                Status.UNKNOWN, Failure.OUTCOME_UNKNOWN, now, now, null, usage));
        persist(next);
        try {
            transport.start(credential.provider(), secret);
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IOException("Recognition transport outcome unknown");
        }
        return true;
    }

    public synchronized CredentialStatus status(Object connection, Slot slot) throws IOException {
        checkAvailable();
        return effectiveStatus(authenticate(connection), slot);
    }

    public synchronized CredentialStatus set(Object connection, Slot slot, String providerId, String secret)
            throws IOException {
        checkAvailable();
        String id = slotKey(authenticate(connection), slot);
        Provider provider = Arrays.stream(Provider.values())
                .filter(candidate -> candidate.slot == slot && candidate.id.equals(providerId))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unsupported payment provider"));
        if (secret == null || secret.isBlank() || secret.length() > 4096
                || secret.chars().anyMatch(character -> character < 33 || character > 126)) {
            throw new IllegalArgumentException("Invalid payment credential");
        }
        long version = Math.incrementExact(statusOf(state.credentials().get(id)).version());
        String encrypted = seal(id, provider, version, secret);
        var next = copy();
        var credential = new Credential(provider, version, encrypted);
        next.credentials().put(id, credential);
        persist(next);
        return statusOf(credential);
    }

    public synchronized CredentialStatus clear(Object connection, Slot slot) throws IOException {
        checkAvailable();
        String id = slotKey(authenticate(connection), slot);
        long version = Math.incrementExact(statusOf(state.credentials().get(id)).version());
        var next = copy();
        var credential = new Credential(null, version, null);
        next.credentials().put(id, credential);
        persist(next);
        return statusOf(credential);
    }

    public enum StarterSponsor { READY, NEEDS_KEY, OTHER_SPONSOR, UNAVAILABLE }

    public synchronized StarterSponsor prepareStarterSponsor(Object connection, UUID group) throws IOException {
        return prepareStarterSponsor(connection, group, 50);
    }

    public synchronized StarterSponsor prepareStarterSponsor(Object connection, UUID group, int dailyLimit) throws IOException {
        checkAvailable();
        UUID owner = authenticate(connection);
        if (!authority.maySponsor(group, owner)) throw new SecurityException("Sponsor permission denied");
        if (dailyLimit <= 0) throw new IllegalArgumentException("Positive daily limit required");
        Sponsor previous = state.sponsors().get(group);
        if (previous == null && authority.soleGroupPayer(group).filter(owner::equals).isPresent())
            return credential(owner, Slot.LLM) == null ? StarterSponsor.NEEDS_KEY : StarterSponsor.READY;
        if (previous != null && previous.configured() && !previous.owner().equals(owner)) {
            return StarterSponsor.OTHER_SPONSOR;
        }
        if (previous != null && previous.configured() && !previous.active()) return StarterSponsor.UNAVAILABLE;
        int limit = previous != null && previous.configured()
                ? previous.dailyLimit() : dailyLimit;
        boolean unlimited = previous != null && previous.unlimited();
        if (credential(owner, Slot.LLM) != null) {
            if (bindingForSponsor(group) == null) {
                saveSponsor(group, previous, owner, limit, unlimited, true, version(owner, Slot.LLM), version(owner, Slot.TTS));
            }
            return StarterSponsor.READY;
        }
        if (previous == null || !previous.awaitingKey()) {
            var next = copy();
            long version = previous == null ? 1 : Math.incrementExact(previous.version());
            next.sponsors().put(group, new Sponsor(owner, version, limit, version(owner, Slot.LLM),
                    version(owner, Slot.TTS), true, unlimited, true));
            persist(next);
        }
        return StarterSponsor.NEEDS_KEY;
    }

    private void activatePreparedSponsor(UUID group) throws IOException {
        var sponsor = state.sponsors().get(group);
        if (sponsor != null && sponsor.awaitingKey() && sponsor.active()
                && authority.maySponsor(group, sponsor.owner()) && credential(sponsor.owner(), Slot.LLM) != null) {
            saveSponsor(group, sponsor, sponsor.owner(), sponsor.dailyLimit(), sponsor.unlimited(), true,
                    version(sponsor.owner(), Slot.LLM), version(sponsor.owner(), Slot.TTS));
        }
    }

    public synchronized long enableSponsor(Object connection, UUID group, int dailyLimit) throws IOException {
        if (dailyLimit < 1) throw new IllegalArgumentException("Positive daily limit required");
        return configureSponsor(connection, group, dailyLimit, false);
    }

    public synchronized long disableSponsor(Object connection, UUID group) throws IOException {
        checkAvailable();
        UUID player = authenticate(connection);
        Sponsor previous = effectiveSponsor(group);
        if (!authority.maySponsor(group, player) && (previous == null || !previous.owner().equals(player)))
            throw new IllegalStateException("Sponsor permission denied");
        if (previous == null) return 0;
        if (!previous.configured()) return previous.version();
        return saveSponsor(group, previous, previous.owner(), previous.dailyLimit(), previous.unlimited(), false,
                previous.llmVersion(), previous.ttsVersion());
    }

    private long configureSponsor(Object connection, UUID group, int limit, boolean preservePause) throws IOException {
        checkAvailable();
        UUID owner = authenticate(connection);
        Objects.requireNonNull(group);
        if (!authority.maySponsor(group, owner))
            throw new IllegalStateException("Sponsor permission denied");
        if (credential(owner, Slot.LLM) == null) throw new IllegalStateException("Sponsor credential missing");
        Sponsor previous = state.sponsors().get(group);
        return saveSponsor(group, previous, owner, Math.max(limit, 0), limit == -1,
                !preservePause || previous == null || !previous.configured() || previous.active(),
                version(owner, Slot.LLM), version(owner, Slot.TTS));
    }

    private long saveSponsor(UUID group, Sponsor previous, UUID owner, int limit, boolean unlimited,
                             Boolean enabled, long llm, long tts) throws IOException {
        long version = previous == null ? 1 : Math.incrementExact(previous.version());
        var next = copy();
        next.sponsors().put(group, new Sponsor(owner, version, limit, llm, tts, enabled, unlimited, false));
        persist(next);
        return version;
    }

    /** Server-only compare token. Neither the payer nor credential versions are sent to clients. */
    public record LimitKey(UUID owner, long grant, long llm, long tts, int limit, boolean paused) {}
    public record LimitView(LimitKey key, Funding funding, TextState source, long used, boolean editable) {}

    public synchronized boolean hasPending(UUID group) throws IOException {
        checkAvailable();
        return state.entries().values().stream().anyMatch(e -> e.group().equals(group) && e.status() == Status.RESERVED);
    }

    public synchronized LimitView inspectLimit(Object connection, UUID group, boolean member) throws IOException {
        checkAvailable();
        UUID viewer = authenticate(connection);
        if (!member) throw new SecurityException("Membership required");
        Sponsor sponsor = effectiveSponsor(group);
        var source = textSource(group, null, bindingForSponsor(group), utcDay()).state();
        long total = used(group, utcDay());
        if (sponsor == null || !sponsor.configured())
            return new LimitView(null, Funding.REQUIRED, source, total, false);
        boolean own = viewer.equals(sponsor.owner());
        boolean solo = sponsor.version() == 0;
        Funding funding = solo ? Funding.SOLE : own ? Funding.SELF : Funding.SHARED;
        var key = new LimitKey(sponsor.owner(), sponsor.version(), sponsor.llmVersion(), sponsor.ttsVersion(),
                sponsor.unlimited() ? -1 : sponsor.dailyLimit(), !sponsor.active());
        // A paused grant must stay paused and a revoked credential must not be rebound.
        boolean editable = own && authority.maySponsor(group, viewer) && !sponsor.awaitingKey()
                && (solo || source == TextState.READY || source == TextState.DAILY_LIMIT || !sponsor.active());
        return new LimitView(key, funding, source, total, editable);
    }

    public synchronized boolean updateLimit(Object connection, UUID group, boolean member, LimitKey expected,
                                            int limit) throws IOException {
        if (expected == null || limit < -1) throw new IllegalArgumentException("Invalid budget change");
        var view = inspectLimit(connection, group, member);
        if (!view.editable()) throw new SecurityException("Only the authorized payer may edit the limit");
        if (!expected.equals(view.key())) return false;
        if (expected.limit() == limit) return true;
        if (view.funding() == Funding.SOLE) {
            var next = copy();
            next.soloLimits().put(group, new SoloLimit(expected.owner(), limit));
            persist(next);
        } else {
            Sponsor previous = state.sponsors().get(group);
            saveSponsor(group, previous, previous.owner(), Math.max(0, limit), limit == -1,
                    previous.active(), previous.llmVersion(), previous.ttsVersion());
        }
        return true;
    }

    public synchronized boolean renewLimit(Object connection, UUID group, boolean member, LimitKey expected,
                                           long expectedUsed, String expectedDay, boolean unlimited) throws IOException {
        return changeRenewal(connection, group, member, expected, expectedUsed, expectedDay, unlimited, false);
    }

    public synchronized boolean restoreLimit(Object connection, UUID group, boolean member, LimitKey expected,
                                             long expectedUsed, String expectedDay) throws IOException {
        return changeRenewal(connection, group, member, expected, expectedUsed, expectedDay, false, true);
    }

    private boolean changeRenewal(Object connection, UUID group, boolean member, LimitKey expected,
                                  long expectedUsed, String expectedDay, boolean unlimited, boolean restore) throws IOException {
        if (expected == null || expectedDay == null) throw new IllegalArgumentException("Invalid budget change");
        var view = inspectLimit(connection, group, member);
        if (!view.editable()) throw new SecurityException("Only the authorized payer may edit the limit");
        String day = utcDay();
        if (!expected.equals(view.key()) || !day.equals(expectedDay) || view.used() != expectedUsed) return false;
        if (bindingForSponsor(group) == null || expected.paused()
                || state.entries().values().stream().anyMatch(e -> e.group().equals(group) && e.status() == Status.RESERVED)) return false;
        if (!restore && !unlimited && (expected.limit() <= 0 || expectedUsed <= 0)) return false;
        if (restore && expected.limit() != -1) return false;
        Renewal old = state.renewals().get(group);
        boolean matches = matchesRenewal(old, expected);
        long credit = matches && day.equals(old.day()) ? old.credit() : 0;
        Integer saved = matches ? old.savedLimit() : null;
        int limit = expected.limit();
        if (unlimited && limit >= 0) { saved = limit; limit = -1; }
        if (restore) limit = saved == null ? 50 : saved;
        if (!restore && !unlimited) credit = Math.addExact(credit, expectedUsed);
        var next = copy();
        long grant = expected.grant();
        if (limit != expected.limit()) {
            if (view.funding() == Funding.SOLE) next.soloLimits().put(group, new SoloLimit(expected.owner(), limit));
            else {
                Sponsor previous = state.sponsors().get(group);
                grant = Math.incrementExact(previous.version());
                next.sponsors().put(group, new Sponsor(previous.owner(), grant,
                        limit == -1 ? previous.dailyLimit() : limit, previous.llmVersion(), previous.ttsVersion(),
                        previous.enabled(), limit == -1, false));
            }
        }
        next.renewals().put(group, new Renewal(expected.owner(), grant, expected.llm(), expected.tts(), day, credit, saved));
        persist(next);
        return true;
    }

    private boolean matchesRenewal(Renewal renewal, LimitKey key) {
        return renewal != null && renewal.owner().equals(key.owner()) && renewal.grant() == key.grant()
                && renewal.llm() == key.llm() && renewal.tts() == key.tts();
    }

    public record SponsorStatus(boolean enabled, int dailyLimit, long used, long version,
                                boolean mayEnable, boolean mayDisable, boolean own, TextSource textSource,
                                boolean paused, boolean unlimited, boolean mayResume,
                                long confirmed, long unknown, long reserved) {
        public SponsorStatus(boolean enabled, int dailyLimit, long used, long version,
                             boolean mayEnable, boolean mayDisable, boolean own, TextSource textSource) {
            this(enabled, dailyLimit, used, version, mayEnable, mayDisable, own, textSource,
                    false, false, false, 0, 0, 0);
        }
    }

    public synchronized SponsorStatus sponsorStatus(Object connection, UUID group, boolean member) throws IOException {
        return sponsorStatus(connection, group, member, true);
    }

    public synchronized SponsorStatus readSponsorStatus(Object connection, UUID group, boolean member) throws IOException {
        return sponsorStatus(connection, group, member, false);
    }

    private SponsorStatus sponsorStatus(Object connection, UUID group, boolean member, boolean activate) throws IOException {
        checkAvailable();
        UUID player = authenticate(connection);
        Sponsor sponsor = effectiveSponsor(group);
        boolean own = sponsor != null && sponsor.owner().equals(player);
        if (!member && !own) throw new SecurityException("Group membership required");
        if (activate) {
            activatePreparedSponsor(group);
            sponsor = effectiveSponsor(group);
        }
        boolean manager = authority.maySponsor(group, player);
        boolean canConfigure = manager && credential(player, Slot.LLM) != null;
        boolean active = sponsor != null && sponsor.active();
        boolean paused = sponsor != null && sponsor.configured() && !active;
        var binding = bindingForSponsor(group);
        String day = utcDay();
        long confirmed = 0;
        long unknown = 0;
        long reserved = 0;
        for (Entry entry : state.entries().values()) {
            if (!entry.group().equals(group) || !entry.utcDay().equals(day)) continue;
            switch (entry.status()) {
                case SUCCEEDED, FAILED -> confirmed += entry.units();
                case UNKNOWN -> unknown += entry.units();
                case RESERVED -> reserved += entry.units();
                case RELEASED -> { }
            }
        }
        return new SponsorStatus(binding != null, sponsor == null ? 0 : sponsor.dailyLimit(),
                used(group, day), sponsor == null ? 0 : sponsor.version(), canConfigure,
                active && (manager || own), own, textSource(group, null, binding, day), paused,
                sponsor != null && sponsor.unlimited(), paused && own && canConfigure, confirmed, unknown, reserved);
    }

    public synchronized boolean changeCredential(Object connection, Slot slot, long expectedVersion,
                                                 String provider, String secret) throws IOException {
        if (status(connection, slot).version() != expectedVersion) return false;
        if (secret == null) clear(connection, slot);
        else set(connection, slot, provider, secret);
        return true;
    }

    public synchronized boolean changeSponsor(Object connection, UUID group, boolean member,
                                              long expectedVersion, int limit) throws IOException {
        var status = sponsorStatus(connection, group, member);
        if (status.version() != expectedVersion) return false;
        if (limit < 0) throw new IllegalArgumentException("Invalid daily limit");
        if (limit == 0 ? !status.mayDisable() : !status.mayEnable())
            throw new SecurityException("Sponsor permission denied");
        if (limit == 0) disableSponsor(connection, group);
        else configureSponsor(connection, group, limit, false);
        return true;
    }

    public synchronized SponsorStatus legacySponsorStatus(Object connection, UUID group, boolean member)
            throws IOException {
        var status = sponsorStatus(connection, group, member);
        var sponsor = state.sponsors().get(group);
        return sponsor != null && sponsor.configured()
                && (status.paused() || status.unlimited() || status.dailyLimit() == 0) ? null : status;
    }

    public synchronized boolean changeLegacySponsor(Object connection, UUID group, boolean member,
                                                     long expectedVersion, int limit) throws IOException {
        var status = legacySponsorStatus(connection, group, member);
        if (status == null || status.version() != expectedVersion) return false;
        if (limit > 0) return changeSponsor(connection, group, member, expectedVersion, limit);
        if (limit != 0) throw new IllegalArgumentException("Invalid daily limit");
        if (!status.mayDisable()) throw new SecurityException("Sponsor permission denied");
        var previous = effectiveSponsor(group);
        saveSponsor(group, previous, previous.owner(), 0, false, null,
                previous.llmVersion(), previous.ttsVersion());
        return true;
    }

    public synchronized boolean configureSponsor(Object connection, UUID group, boolean member,
                                                 long expectedVersion, int limit) throws IOException {
        var status = sponsorStatus(connection, group, member);
        if (status.version() != expectedVersion) return false;
        if (limit < -1) throw new IllegalArgumentException("Invalid daily limit");
        if (!status.mayEnable()) throw new SecurityException("Sponsor permission denied");
        configureSponsor(connection, group, limit, true);
        return true;
    }

    public synchronized boolean resumeSponsor(Object connection, UUID group, boolean member,
                                              long expectedVersion) throws IOException {
        var status = sponsorStatus(connection, group, member);
        if (status.version() != expectedVersion) return false;
        if (!status.mayResume()) throw new SecurityException("Sponsor permission denied");
        Sponsor previous = state.sponsors().get(group);
        UUID owner = previous.owner();
        saveSponsor(group, previous, owner, previous.dailyLimit(), previous.unlimited(), true,
                version(owner, Slot.LLM), version(owner, Slot.TTS));
        return true;
    }

    /** Checks the authenticated connection and personal model slot for the current requester. */
    public synchronized boolean hasPersonalDialoguePath(Object connection, UUID requester) throws IOException {
        checkAvailable();
        return authority.paymentOwner(connection).filter(requester::equals).isPresent()
                && credential(requester, Slot.LLM) != null;
    }

    public synchronized boolean hasSpeechPath(Request request) throws IOException {
        checkAvailable();
        Binding binding = binding(request);
        return binding != null && credential(binding.owner(), Slot.LLM) != null
                && credential(binding.owner(), Slot.TTS) != null;
    }

    /** Reserves a unique stage and its quota, with a fresh live execution and permission check. */
    public synchronized Optional<Reservation> reserve(Request request, Stage stage, UUID maid) throws IOException {
        if (stage == Stage.SUMMARY) return Optional.empty();
        return reserve(request, stage, maid, null, null);
    }

    public synchronized Optional<Reservation> reserveVideoJudgment(Request request, UUID operation)
            throws IOException {
        Objects.requireNonNull(operation);
        if (request.scope().call().isEmpty()) throw new IllegalArgumentException("Group video call required");
        return reserve(request, Stage.JUDGMENT, null, null, operation);
    }

    public synchronized Optional<Reservation> reserveVideoReply(Request request, UUID maid, UUID operation)
            throws IOException {
        Objects.requireNonNull(operation);
        if (request.scope().call().isEmpty()) throw new IllegalArgumentException("Group video call required");
        return reserve(request, Stage.REPLY, maid, null, operation);
    }

    public synchronized Optional<Reservation> reserveText(Request request, Stage stage, UUID maid,
            Object connection, java.util.function.Consumer<TextState> unavailable) throws IOException {
        return reserveTextWithOperation(request, stage, maid, connection, unavailable, null);
    }

    public synchronized Optional<Reservation> reserveText(Request request, Stage stage, UUID maid,
            Object connection, java.util.function.Consumer<TextState> unavailable, UUID operation) throws IOException {
        return reserveTextWithOperation(request, stage, maid, connection, unavailable, Objects.requireNonNull(operation));
    }

    private Optional<Reservation> reserveTextWithOperation(Request request, Stage stage, UUID maid,
            Object connection, java.util.function.Consumer<TextState> unavailable, UUID operation) throws IOException {
        if (request.scope().call().isPresent() || (stage != Stage.JUDGMENT
                && stage != Stage.REPLY && stage != Stage.SUMMARY))
            throw new IllegalArgumentException("Group text stage required");
        if (!matchesTextConnection(request, connection)) return Optional.empty();
        return reserve(request, stage, maid, Objects.requireNonNull(unavailable), operation, null, null);
    }

    public synchronized boolean currentVideoIdleSponsor(Request request, UUID judgmentOperation) throws IOException {
        checkAvailable();
        Entry judgment = state.entries().get(judgmentOperation);
        Binding current = bindingForSponsor(request.scope().group());
        return request.scope().call().isPresent() && request.trigger() == Trigger.IDLE
                && judgment != null && judgment.stage() == Stage.JUDGMENT && judgment.status() == Status.SUCCEEDED
                && sameRequest(judgment, request) && current != null && sameBinding(judgment, current);
    }

    public synchronized Optional<Reservation> reserveTextFollowup(Request request, UUID maid,
            Object connection, UUID firstReply) throws IOException {
        checkAvailable();
        var parent = state.entries().get(firstReply);
        if (parent == null || parent.status() != Status.SUCCEEDED || parent.stage() != Stage.REPLY
                || parent.call() != null || request.trigger() != Trigger.CONTEXT || parent.trigger() != Trigger.CONTEXT
                || !parent.group().equals(request.scope().group())
                || !parent.requester().equals(request.player()) || !parent.event().equals(request.event())
                || authority.paymentOwner(connection).filter(request.player()::equals).isEmpty()) {
            return Optional.empty();
        }
        var reserved = reserveText(request, Stage.REPLY, maid, connection, ignored -> {}, request.id());
        if (reserved.isEmpty()) return reserved;
        var entry = state.entries().get(reserved.get().operationId());
        if (parent.payerType() == entry.payerType() && parent.payer().equals(entry.payer())
                && parent.authorizationVersion() == entry.authorizationVersion()
                && parent.llmVersion() == entry.llmVersion()) return reserved;
        revoke(reserved.get());
        return Optional.empty();
    }

    public synchronized Optional<Reservation> reserveIdleTextFollowup(Request request, UUID maid,
            UUID firstReply) throws IOException {
        checkAvailable();
        var parent = state.entries().get(firstReply);
        if (parent == null || parent.status() != Status.SUCCEEDED
                || (parent.stage() != Stage.REPLY && parent.stage() != Stage.JUDGMENT)
                || parent.call() != null || request.scope().call().isPresent()
                || request.trigger() != Trigger.IDLE || parent.trigger() != Trigger.IDLE
                || request.event().source() != Source.IDLE_EPOCH || parent.payerType() != PayerType.SPONSOR
                || !parent.group().equals(request.scope().group())
                || !parent.requester().equals(request.player()) || !parent.event().equals(request.event())) {
            return Optional.empty();
        }
        var reserved = reserveText(request, Stage.REPLY, maid, null, ignored -> {}, request.id());
        if (reserved.isEmpty()) return reserved;
        var entry = state.entries().get(reserved.get().operationId());
        if (parent.payerType() == entry.payerType() && parent.payer().equals(entry.payer())
                && parent.authorizationVersion() == entry.authorizationVersion()
                && parent.llmVersion() == entry.llmVersion()) return reserved;
        revoke(reserved.get());
        return Optional.empty();
    }


    private boolean matchesTextConnection(Request request, Object connection) {
        return request.trigger() != Trigger.EXPLICIT
                || authority.paymentOwner(connection).filter(request.player()::equals).isPresent();
    }

    /** Checks room for one retrieval reply using the original text reply receipt. */
    public synchronized boolean canReserveRetrievalReply(Reservation parent, Object connection) throws IOException {
        checkAvailable();
        Entry entry = retrievalParentEntry(parent, connection);
        if (entry == null || !authority.maySend(parent.request, Stage.REPLY, entry.maid())) return false;
        String day = utcDay();
        // An outstanding first reply will consume quota on its submission day.
        int pending = entry.status() == Status.RESERVED && !entry.utcDay().equals(day) ? entry.units() : 0;
        Binding current = binding(parent.request);
        return matchesRetrievalBinding(entry, current, credential(entry.payer(), Slot.LLM))
                && (current.type() != PayerType.SPONSOR || current.limit() < 0
                    || personalText(parent.request, current, Stage.REPLY)
                    || used(entry.group(), day) + pending < current.limit())
                && !hasRetrievalReply(parent);
    }

    /** Reserves the sole follow-up after the first reply has reached a definite success. */
    public synchronized Optional<Reservation> reserveRetrievalReply(Reservation parent, Object connection) throws IOException {
        return reserveRetrievalReplyForOperation(parent, connection, null);
    }

    public synchronized Optional<Reservation> reserveRetrievalReply(Reservation parent, Object connection, UUID operation)
            throws IOException {
        return reserveRetrievalReplyForOperation(parent, connection, Objects.requireNonNull(operation));
    }

    private Optional<Reservation> reserveRetrievalReplyForOperation(Reservation parent, Object connection,
            UUID requestedOperation) throws IOException {
        checkAvailable();
        Entry entry = retrievalParentEntry(parent, connection);
        if (entry == null || entry.status() != Status.SUCCEEDED || hasRetrievalReply(parent)) return Optional.empty();
        return reserve(retrievalRequest(parent), Stage.REPLY, entry.maid(), null, requestedOperation, parent, connection);
    }

    public boolean isRetrievalReply(Reservation parent, Request request) {
        return parent != null && parent.service == this && parent.textParent
                && retrievalRequest(parent).equals(request);
    }

    public synchronized boolean mayDeliverRetrievalReply(Reservation parent, Reservation reply, UUID maid) {
        return reply != null && reply.service == this && reply.retrievalParent == parent
                && isRetrievalReply(parent, reply.request)
                && mayDeliver(reply.operation, reply.request, Stage.REPLY, maid);
    }

    private static Request retrievalRequest(Reservation parent) {
        Request first = parent.request;
        return new Request(retrievalReplyId(first), first.scope(), first.player(), first.event(),
                first.trigger(), first.targetMaid());
    }

    private Entry retrievalParentEntry(Reservation parent, Object connection) {
        if (parent == null || parent.service != this || !parent.textParent
                || !matchesTextConnection(parent.request, connection)) return null;
        Entry entry = state.entries().get(parent.operation);
        if (entry == null || (entry.status() != Status.RESERVED
                && (entry.status() != Status.SUCCEEDED || entry.submittedAt() == null))) return null;
        return entry;
    }

    private boolean hasRetrievalReply(Reservation parent) {
        UUID id = retrievalReplyId(parent.request);
        return state.entries().values().stream().anyMatch(entry -> entry.requestId().equals(id));
    }

    private static UUID retrievalReplyId(Request first) {
        return UUID.nameUUIDFromBytes(("group-text-retrieval-reply:" + first.id()).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean matchesRetrievalBinding(Entry parent, Binding binding, Credential credential) {
        return parent != null && binding != null && sameBinding(parent, binding)
                && credential != null && parent.provider().equals(credential.provider().id());
    }

    private Optional<Reservation> reserve(Request request, Stage stage, UUID maid,
            java.util.function.Consumer<TextState> unavailable, UUID requestedOperation) throws IOException {
        return reserve(request, stage, maid, unavailable, requestedOperation, null, null);
    }

    private Optional<Reservation> reserve(Request request, Stage stage, UUID maid,
            java.util.function.Consumer<TextState> unavailable, UUID requestedOperation, Reservation retrievalParent,
            Object connection) throws IOException {
        checkAvailable();
        Objects.requireNonNull(request);
        Objects.requireNonNull(stage);
        if (stage == Stage.RECOGNITION || !validTarget(request, stage, maid) || !authority.maySend(request, stage, maid)) return Optional.empty();
        if (request.trigger() != Trigger.EXPLICIT) activatePreparedSponsor(request.scope().group());
        Binding binding = binding(request);
        if (!prerequisites(request, stage, maid)) return Optional.empty();
        for (Entry entry : state.entries().values()) {
            if (!entry.requestId().equals(request.id())) continue;
            if (!sameRequest(entry, request) || binding == null || !sameBinding(entry, binding) || entry.stage() == stage
                    || (entry.maid() != null && maid != null && !entry.maid().equals(maid))) return Optional.empty();
        }
        var instant = clock.instant();
        String day = instant.atOffset(ZoneOffset.UTC).toLocalDate().toString();
        UUID group = request.scope().group();
        boolean personalMessage = personalText(request, binding, stage);
        if (unavailable != null) {
            UUID personal = request.trigger() == Trigger.EXPLICIT ? request.player() : null;
            var source = textSource(group, personal, binding, day);
            if (source.state() != TextState.READY && !(personalMessage && source.state() == TextState.DAILY_LIMIT)) {
                unavailable.accept(source.state());
                return Optional.empty();
            }
        }
        if (binding == null || !personalMessage && quotaReached(group, binding, day)) return Optional.empty();
        if (binding.type() == PayerType.SPONSOR && binding.authorization() == 0 && slot(stage) != Slot.LLM)
            return Optional.empty();
        Credential credential = credential(binding.owner(), slot(stage));
        if (credential == null || (retrievalParent != null && !matchesRetrievalBinding(
                retrievalParentEntry(retrievalParent, connection), binding, credential))) return Optional.empty();
        UUID operation = requestedOperation == null ? UUID.randomUUID() : requestedOperation;
        if (state.entries().containsKey(operation)) return Optional.empty();
        var next = copy();
        next.entries().put(operation, new Entry(request.id(), operation, group, request.scope().call().orElse(null),
                request.trigger(), request.player(), request.event(), maid, binding.type(), binding.owner(), binding.authorization(),
                binding.llm(), binding.tts(), credential.provider().id(), stage, day, binding.limit(),
                binding.type() == PayerType.SPONSOR && !personalMessage ? 1 : 0, Status.RESERVED, Failure.NONE,
                instant.toEpochMilli(), null, null, null));
        persist(next);
        return Optional.of(new Reservation(this, request, operation,
                unavailable != null && stage == Stage.REPLY, retrievalParent, connection));
    }

    /** Rechecks the exact reservation and durably marks possible submission before invoking transport. */
    public synchronized boolean send(Reservation reservation, Transport transport) throws IOException {
        return send(reservation, null, entry -> true, transport);
    }

    synchronized boolean send(Reservation reservation, Stage expectedStage,
            java.util.function.Predicate<Entry> authorized, Transport transport) throws IOException {
        Objects.requireNonNull(transport);
        return submit(reservation, expectedStage, authorized, (provider, secret) -> () -> {
            transport.start(provider, secret);
            return true;
        });
    }

    interface Submission {
        boolean start() throws Exception;
    }

    synchronized boolean submit(Reservation reservation, Stage expectedStage,
            java.util.function.Predicate<Entry> authorized,
            java.util.function.BiFunction<Provider, String, Submission> prepare) throws IOException {
        checkAvailable();
        Entry entry = reserved(reservation);
        if (entry == null || (expectedStage != null && expectedStage != entry.stage())) return false;
        Binding current = binding(reservation.request);
        if (reservation.audience != audiences.get(entry.group()) || current == null || !sameBinding(entry, current)
                || !prerequisites(reservation.request, entry.stage(), entry.maid())
                || !authority.maySend(reservation.request, entry.stage(), entry.maid())
                || !authorized.test(entry)
                || (reservation.retrievalParent != null && !matchesRetrievalBinding(
                    retrievalParentEntry(reservation.retrievalParent, reservation.connection),
                    binding(reservation.request), credential(entry.payer(), Slot.LLM)))) {
            update(entry, Status.RELEASED, Failure.REVOKED, null);
            return false;
        }
        Credential credential = credential(current.owner(), slot(entry.stage()));
        String secret = unseal(current.owner(), slot(entry.stage()), credential);
        var instant = clock.instant();
        String day = instant.atOffset(ZoneOffset.UTC).toLocalDate().toString();
        long ownUnits = day.equals(entry.utcDay()) ? entry.units() : 0;
        boolean full = current.type() == PayerType.SPONSOR && current.limit() >= 0
                && !(entry.units() == 0 && personalText(reservation.request, current, entry.stage()))
                && used(entry.group(), day) - ownUnits >= current.limit();
        var submission = full ? null : prepare.apply(credential.provider(), secret);
        if (!full && submission == null) {
            update(entry, Status.RELEASED, Failure.NOT_SENT, null);
            return false;
        }
        var next = copy();
        next.entries().put(entry.operationId(), entry.transition(full ? Status.RELEASED : Status.UNKNOWN,
                full ? Failure.DAILY_LIMIT : Failure.OUTCOME_UNKNOWN, instant.toEpochMilli(), null, day));
        persist(next);
        if (full) return false;
        boolean sent;
        try {
            sent = submission.start();
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IOException("Group payment transport outcome unknown");
        }
        if (!sent) update(entry, Status.RELEASED, Failure.NOT_SENT, null);
        return sent;
    }

    /** Checks delivery permission without modifying the settled ledger. */
    public synchronized boolean mayDeliver(UUID operation, Request request, Stage stage, UUID maid) {
        if (unavailable || !lock.isValid()) return false;
        Entry entry = state.entries().get(operation);
        if (entry == null || !entry.requestId().equals(request.id()) || entry.stage() != stage
                || entry.status() != Status.SUCCEEDED || !Objects.equals(entry.maid(), maid)
                || !sameRequest(entry, request) || !validTarget(request, stage, maid)) return false;
        Binding current = binding(request);
        return current != null && sameBinding(entry, current) && authority.maySend(request, stage, maid);
    }

    /** Releases only an operation that has never reached the possible-send boundary. */
    public synchronized boolean revoke(Reservation reservation) throws IOException {
        checkAvailable();
        Entry entry = reserved(reservation);
        if (entry == null) return false;
        update(entry, Status.RELEASED, Failure.REVOKED, null);
        return true;
    }

    synchronized void releaseNotSent(Reservation reservation, Stage stage) throws IOException {
        checkAvailable();
        Entry entry = reserved(reservation);
        if (entry != null && entry.stage() == stage) update(entry, Status.RELEASED, Failure.NOT_SENT, null);
    }

    synchronized void recordUnknownUsage(UUID operation, Usage usage) throws IOException {
        checkAvailable();
        Entry entry = state.entries().get(operation);
        if (entry != null && entry.status() == Status.UNKNOWN && entry.usage() == null) {
            update(entry, Status.UNKNOWN, Failure.OUTCOME_UNKNOWN, usage);
        }
    }

    /** Trusted transport callback. Unknown remains charged until a definite result is available. */
    public synchronized boolean settle(UUID operation, Status result, Usage usage) throws IOException {
        checkAvailable();
        if (result != Status.SUCCEEDED && result != Status.FAILED) {
            throw new IllegalArgumentException("A definite transport result is required");
        }
        Entry entry = state.entries().get(operation);
        if (entry == null || entry.status() != Status.UNKNOWN || entry.submittedAt() == null) return false;
        update(entry, result, result == Status.SUCCEEDED ? Failure.NONE : Failure.PROVIDER_FAILURE, usage);
        return true;
    }

    public synchronized List<Entry> ledger() throws IOException {
        checkAvailable();
        return List.copyOf(state.entries().values());
    }

    private Entry reserved(Reservation reservation) {
        if (reservation == null || reservation.service != this) return null;
        Entry entry = state.entries().get(reservation.operation);
        return entry != null && entry.status() == Status.RESERVED ? entry : null;
    }

    private void update(Entry entry, Status result, Failure failure, Usage usage) throws IOException {
        var next = copy();
        next.entries().put(entry.operationId(), entry.transition(result, failure, clock.millis(), usage));
        persist(next);
    }

    private long used(UUID group, String day) {
        long raw = state.entries().values().stream()
                .filter(entry -> entry.group().equals(group) && entry.utcDay().equals(day))
                .mapToLong(Entry::units).sum();
        Binding binding = bindingForSponsor(group);
        if (binding == null) return raw;
        var key = new LimitKey(binding.owner(), binding.authorization(), binding.llm(), binding.tts(), binding.limit(), false);
        Renewal renewal = state.renewals().get(group);
        return matchesRenewal(renewal, key) && day.equals(renewal.day()) ? Math.max(0, raw - renewal.credit()) : raw;
    }

    private Binding binding(Request request) {
        if (request.trigger() == Trigger.EXPLICIT) {
            UUID owner = request.player();
            if (credential(owner, Slot.LLM) == null) return null;
            return new Binding(PayerType.PERSONAL, owner, 0, version(owner, Slot.LLM), version(owner, Slot.TTS), 0);
        }
        Binding payer = bindingForSponsor(request.scope().group());
        if (payer != null && payer.authorization()==0 && request.trigger()==Trigger.CONTEXT
                && request.event().source()==Source.GROUP_MESSAGE && !payer.owner().equals(request.player())) return null;
        return payer;
    }

    // Version zero is transient. Persisted decisions (including pauses) always take precedence.
    private Sponsor effectiveSponsor(UUID group) {
        Sponsor existing = state.sponsors().get(group);
        if (existing != null) return existing;
        UUID owner = authority.soleGroupPayer(group).orElse(null);
        if (owner == null) return null;
        SoloLimit saved = state.soloLimits().get(group);
        int limit = saved != null && owner.equals(saved.owner()) ? saved.limit() : 50;
        if (limit < -1) return null;
        return new Sponsor(owner, 0, Math.max(0, limit), version(owner, Slot.LLM), version(owner, Slot.TTS),
                true, limit == -1, false);
    }

    private Binding bindingForSponsor(UUID group) {
        Sponsor sponsor = effectiveSponsor(group);
        if (sponsor == null || sponsor.awaitingKey() || !sponsor.active() || !authority.maySponsor(group, sponsor.owner())
                || credential(sponsor.owner(), Slot.LLM) == null
                || sponsor.llmVersion() != version(sponsor.owner(), Slot.LLM)
                || sponsor.ttsVersion() != version(sponsor.owner(), Slot.TTS)) return null;
        return new Binding(PayerType.SPONSOR, sponsor.owner(), sponsor.version(), sponsor.llmVersion(),
                sponsor.ttsVersion(), sponsor.unlimited() ? -1 : sponsor.dailyLimit());
    }

    private boolean prerequisites(Request request, Stage stage, UUID maid) {
        if (stage == Stage.JUDGMENT) {
            return state.entries().values().stream().noneMatch(entry ->
                    entry.requestId().equals(request.id()) && entry.stage() != Stage.JUDGMENT);
        }
        boolean replied = false;
        for (Entry entry : state.entries().values()) {
            if (!entry.requestId().equals(request.id())) continue;
            if (entry.stage() == Stage.JUDGMENT && entry.status() != Status.SUCCEEDED) return false;
            if (entry.stage() == Stage.REPLY && entry.status() == Status.SUCCEEDED
                    && Objects.equals(maid, entry.maid())) replied = true;
        }
        return stage != Stage.SYNTHESIS || replied;
    }

    private static boolean sameRequest(Entry entry, Request request) {
        return entry.group().equals(request.scope().group())
                && Objects.equals(entry.call(), request.scope().call().orElse(null))
                && entry.requester().equals(request.player()) && entry.trigger() == request.trigger()
                && entry.event().equals(request.event());
    }

    private static boolean sameBinding(Entry entry, Binding binding) {
        return entry.payerType() == binding.type() && entry.payer().equals(binding.owner())
                && entry.authorizationVersion() == binding.authorization()
                && entry.llmVersion() == binding.llm() && entry.ttsVersion() == binding.tts();
    }

    private static boolean validTarget(Request request, Stage stage, UUID maid) {
        if (stage == Stage.SUMMARY && (maid == null || request.scope().call().isPresent())) return false;
        if (request.trigger() == Trigger.EXPLICIT) return request.targetMaid().orElseThrow().equals(maid);
        return maid != null || stage == Stage.JUDGMENT;
    }

    private UUID authenticate(Object connection) {
        return authority.credentialOwner(connection).orElseThrow(() -> new IllegalStateException("Authentication required"));
    }

    private static Slot slot(Stage stage) {
        return stage == Stage.SYNTHESIS ? Slot.TTS : Slot.LLM;
    }

    private static String slotKey(UUID user, Slot slot) {
        return user + "/" + Objects.requireNonNull(slot).name();
    }

    /** Effective credential: a valid manual override first, then a currently authorized inherited platform key. */
    private Credential credential(UUID user, Slot slot) {
        Credential manual = manual(user, slot);
        if (manual != null && !(slot == Slot.LLM && authority.requiresDeepSeekText()
                && manual.provider() == Provider.DASHSCOPE_LLM)) return manual;
        return inheritedCredential(user, slot);
    }

    /** Effective version for sponsors and status, falling back to the stored tombstone when no key is usable. */
    private long version(UUID user, Slot slot) {
        Credential credential = credential(user, slot);
        return credential != null ? credential.version() : legacyVersion(user, slot);
    }

    private long legacyVersion(UUID user, Slot slot) {
        return statusOf(stored(user, slot)).version();
    }

    private CredentialStatus effectiveStatus(UUID user, Slot slot) {
        Credential credential = credential(user, slot);
        return credential != null ? statusOf(credential)
                : new CredentialStatus(false, null, legacyVersion(user, slot));
    }

    private Credential stored(UUID user, Slot slot) {
        return state.credentials().get(slotKey(user, slot));
    }

    private Credential manual(UUID user, Slot slot) {
        Credential credential = stored(user, slot);
        return credential != null && credential.provider() != null && credential.encrypted() != null
                ? credential : null;
    }

    /** Recognition keeps using an explicitly stored DashScope key and its raw stored version. */
    private Credential legacyCredential(UUID user) {
        Credential credential = manual(user, Slot.LLM);
        return credential != null && credential.provider() == Provider.DASHSCOPE_LLM ? credential : null;
    }

    private Credential inheritedCredential(UUID user, Slot slot) {
        String secret = inheritedSecret(user, slot);
        if (secret == null) return null;
        Provider provider = slot == Slot.LLM ? Provider.DEEPSEEK_LLM : Provider.DASHSCOPE_TTS;
        long version = inheritedVersion(user, slot, provider, secret);
        return version == 0 ? null : new Credential(provider, version, null);
    }

    private String inheritedSecret(UUID user, Slot slot) {
        try {
            String secret = authority.inheritedGroupKey(user, slot);
            return secret == null || secret.isBlank() ? null : secret;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Keyed tag over the current platform key so removal or rotation invalidates prior bindings. */
    private long inheritedVersion(UUID user, Slot slot, Provider provider, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            String domain = "huhutalk-group-inherited/" + user + "/" + slot.name() + "/" + provider.id();
            byte[] digest = mac.doFinal((domain + "/" + secret).getBytes(StandardCharsets.UTF_8));
            long tag = ByteBuffer.wrap(digest).getLong() & (INHERITED_VERSION_TAG - 1);
            return tag | INHERITED_VERSION_TAG;
        } catch (GeneralSecurityException | RuntimeException failure) {
            return 0;
        }
    }

    private static CredentialStatus statusOf(Credential credential) {
        if (credential == null) return new CredentialStatus(false, null, 0);
        Provider provider = credential.provider();
        return new CredentialStatus(provider != null, provider == null ? null : provider.id(), credential.version());
    }

    private State copy() {
        return new State(state.format(), new HashMap<>(state.credentials()), new HashMap<>(state.sponsors()),
                new HashMap<>(state.entries()),
                state.recognition() == null ? new HashMap<>() : new HashMap<>(state.recognition()),
                state.soloLimits() == null ? new HashMap<>() : new HashMap<>(state.soloLimits()),
                state.renewals() == null ? new HashMap<>() : new HashMap<>(state.renewals()));
    }

    private void persist(State next) throws IOException {
        try {
            files.write(STATE_FILE, GSON.toJson(next).getBytes(StandardCharsets.UTF_8));
            state = next;
        } catch (IOException | RuntimeException failure) {
            unavailable = true;
            throw new IOException("Group payment state could not be committed");
        }
    }

    private String seal(String id, Provider provider, long version, String secret) throws IOException {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        byte[] plaintext = secret.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, nonce, id, provider, version).doFinal(plaintext);
            return Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
        } catch (GeneralSecurityException failure) {
            throw new IOException("Group payment encryption failed");
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private String unseal(UUID user, Slot slot, Credential credential) throws IOException {
        if ((credential.version() & INHERITED_VERSION_TAG) != 0) {
            String secret = inheritedSecret(user, slot);
            if (secret == null || inheritedVersion(user, slot, credential.provider(), secret) != credential.version()) {
                throw new IOException("Group payment credential unavailable");
            }
            return secret;
        }
        return unseal(slotKey(user, slot), credential);
    }

    private String unseal(String id, Credential credential) throws IOException {
        try {
            byte[] bytes = Base64.getDecoder().decode(credential.encrypted());
            byte[] plaintext = cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(bytes, 12), id,
                    credential.provider(), credential.version()).doFinal(bytes, 12, bytes.length - 12);
            try {
                return new String(plaintext, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw new IOException("Group payment credential unavailable");
        }
    }

    private Cipher cipher(int mode, byte[] nonce, String id, Provider provider, long version)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD((id + "/" + provider.id() + "/" + version).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private void checkAvailable() throws IOException {
        if (unavailable || !lock.isValid()) throw new IOException("Group payment storage unavailable");
    }

    @Override
    public synchronized void close() throws IOException {
        unavailable = true;
        Arrays.fill(key, (byte) 0);
        lockChannel.close();
    }
}
