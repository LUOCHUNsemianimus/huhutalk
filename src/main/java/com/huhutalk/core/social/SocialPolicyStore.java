package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** World-local social policy and model request journal. Every accepted reservation costs one call. */
public final class SocialPolicyStore {
    private static final Gson GSON = new Gson();
    private static final int SCHEMA = 1;
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final long SPACE_REPLY_COOLDOWN = Duration.ofSeconds(20).toMillis();
    private static final long WORLD_EVENT_COOLDOWN = Duration.ofMinutes(5).toMillis();
    static final long RETRY_DELAY = Duration.ofMinutes(15).toMillis();

    public enum Activity {
        OFF(0), QUIET(2 * DAY), DAILY(DAY), ACTIVE(DAY / 4);

        private final long outingInterval;

        Activity(long outingInterval) {
            this.outingInterval = outingInterval;
        }
    }

    public enum Channel { PRIVATE_CHAT, SPACE_POST, SPACE_INTERACTION }
    public enum WorldContact { GREETING, VOICE, VIDEO }
    public enum Interaction { OFF, COMMENT, COMMENT_AND_REPLY }
    public enum Stage {
        PERSONA, OUTING, LIFE_FACTS, STORAGE_NOTICE, AGREEMENT_PROGRESS, SPACE_COMMENT, SPACE_REPLY,
        REQUESTED_SPACE_REPLY, GROUP_PLAYER, GROUP_OPENING, GROUP_AUTONOMOUS_REPLY, WORLD_EVENT, GROUP_REMINDER;

        boolean group() {
            return this == GROUP_PLAYER || this == GROUP_OPENING || this == GROUP_AUTONOMOUS_REPLY;
        }
    }
    public enum Status { RESERVED, SUCCEEDED, FAILED, UNKNOWN }
    public enum UsageStatus { REPORTED, UNKNOWN }
    public enum Admission { RESERVED, DISABLED, LIMIT, DUPLICATE, COOLDOWN }

    public record ActivityPermissions(boolean autonomousOuting, boolean pauseWork) {
        public static final ActivityPermissions DISABLED = new ActivityPermissions(false, false);

        public ActivityPermissions withOuting(boolean allowed) {
            return new ActivityPermissions(allowed, pauseWork);
        }

        public ActivityPermissions withPauseWork(boolean allowed) {
            return new ActivityPermissions(autonomousOuting, allowed);
        }
    }

    public record WorldPolicy(Activity activity, int dailyLimit, boolean blockPrivateChat, boolean blockSpacePost,
                              Interaction interaction, boolean freeWorld, ActivityPermissions activities) {
        public WorldPolicy(Activity activity, int dailyLimit, boolean blockPrivateChat, boolean blockSpacePost,
                           Interaction interaction) {
            this(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction, false, ActivityPermissions.DISABLED);
        }

        public WorldPolicy(Activity activity, int dailyLimit) {
            this(activity, dailyLimit, false, false, Interaction.COMMENT_AND_REPLY);
        }

        public WorldPolicy withActivity(Activity value) {
            return new WorldPolicy(value, dailyLimit, blockPrivateChat, blockSpacePost, interaction, freeWorld, activities);
        }

        public WorldPolicy withDailyLimit(int value) {
            return new WorldPolicy(activity, value, blockPrivateChat, blockSpacePost, interaction, freeWorld, activities);
        }

        public WorldPolicy withChannels(boolean blockPrivate, boolean blockPost, Interaction value) {
            return new WorldPolicy(activity, dailyLimit, blockPrivate, blockPost, value, freeWorld, activities);
        }

        public WorldPolicy withFreeWorld(boolean enabled) {
            return new WorldPolicy(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction, enabled, activities);
        }

        public WorldPolicy withActivityPermissions(ActivityPermissions permissions) {
            return new WorldPolicy(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction, freeWorld, permissions);
        }

        public boolean freeWorldActive() {
            return activity == Activity.ACTIVE && freeWorld;
        }

        public static final WorldPolicy DEFAULT = new WorldPolicy(Activity.DAILY, 12);

        public WorldPolicy {
            Objects.requireNonNull(activity);
            if (interaction == null) interaction = Interaction.COMMENT_AND_REPLY;
            if (activities == null) activities = ActivityPermissions.DISABLED;
            if (dailyLimit < 0) throw new IllegalArgumentException("Negative social daily limit");
        }
    }

    public record Restrictions(boolean blockSocial, boolean blockPrivateChat, boolean blockSpacePost,
                               boolean blockSpaceInteraction, boolean worldGreeting, boolean worldVoice,
                               boolean worldVideo, boolean groupReminder, ActivityPermissions activities) {
        public Restrictions {
            if (activities == null) activities = ActivityPermissions.DISABLED;
        }

        public Restrictions(boolean blockSocial, boolean blockPrivateChat, boolean blockSpacePost,
                            boolean blockSpaceInteraction, boolean worldGreeting, boolean worldVoice,
                            boolean worldVideo, boolean groupReminder) {
            this(blockSocial, blockPrivateChat, blockSpacePost, blockSpaceInteraction, worldGreeting, worldVoice,
                    worldVideo, groupReminder, ActivityPermissions.DISABLED);
        }

        public Restrictions(boolean blockSocial, boolean blockPrivateChat, boolean blockSpacePost,
                            boolean blockSpaceInteraction, boolean worldGreeting, boolean worldVoice,
                            boolean worldVideo) {
            this(blockSocial, blockPrivateChat, blockSpacePost, blockSpaceInteraction, worldGreeting, worldVoice,
                    worldVideo, false);
        }
        public Restrictions(boolean blockSocial, boolean blockPrivateChat, boolean blockSpacePost,
                            boolean blockSpaceInteraction) {
            this(blockSocial, blockPrivateChat, blockSpacePost, blockSpaceInteraction, false, false, false);
        }

        public Restrictions(boolean blockSocial, boolean blockPrivateChat) {
            this(blockSocial, blockPrivateChat, false, false);
        }

        public Restrictions withSocialBlocked(boolean block) {
            return new Restrictions(block, blockPrivateChat, blockSpacePost, blockSpaceInteraction,
                    worldGreeting, worldVoice, worldVideo, groupReminder, activities);
        }

        public Restrictions withBlocked(Channel channel, boolean block) {
            return switch (channel) {
                case PRIVATE_CHAT -> new Restrictions(blockSocial, block, blockSpacePost, blockSpaceInteraction,
                        worldGreeting, worldVoice, worldVideo, groupReminder, activities);
                case SPACE_POST -> new Restrictions(blockSocial, blockPrivateChat, block, blockSpaceInteraction,
                        worldGreeting, worldVoice, worldVideo, groupReminder, activities);
                case SPACE_INTERACTION -> new Restrictions(blockSocial, blockPrivateChat, blockSpacePost, block,
                        worldGreeting, worldVoice, worldVideo, groupReminder, activities);
            };
        }

        public Restrictions withWorldContact(WorldContact contact, boolean enabled) {
            return new Restrictions(blockSocial, blockPrivateChat, blockSpacePost, blockSpaceInteraction,
                    contact == WorldContact.GREETING ? enabled : worldGreeting,
                    contact == WorldContact.VOICE ? enabled : worldVoice,
                    contact == WorldContact.VIDEO ? enabled : worldVideo, groupReminder, activities);
        }

        public Restrictions withGroupReminder(boolean enabled) {
            return new Restrictions(blockSocial, blockPrivateChat, blockSpacePost, blockSpaceInteraction,
                    worldGreeting, worldVoice, worldVideo, enabled, activities);
        }

        public Restrictions withActivityPermissions(ActivityPermissions permissions) {
            return new Restrictions(blockSocial, blockPrivateChat, blockSpacePost, blockSpaceInteraction,
                    worldGreeting, worldVoice, worldVideo, groupReminder, Objects.requireNonNull(permissions));
        }

        public boolean blocks(Channel channel) {
            return switch (channel) {
                case PRIVATE_CHAT -> blockPrivateChat;
                case SPACE_POST -> blockSpacePost;
                case SPACE_INTERACTION -> blockSpaceInteraction;
            };
        }

        public static final Restrictions INHERIT = new Restrictions(false, false);
    }

    public record Preferences(int sharing, int outlet) {
        public static final Preferences DEFAULT = new Preferences(0, 0);

        public Preferences {
            if (sharing < -1 || sharing > 1 || outlet < -1 || outlet > 1) {
                throw new IllegalArgumentException("Invalid maid social preference");
            }
        }

        public int workThreshold() { return 1_200 - 600 * sharing; }
        public int outputThreshold() { return 8 - 4 * sharing; }
    }

    public record Effective(Activity activity, boolean social, boolean privateChat, boolean spacePost,
                            boolean spaceComment, boolean spaceReply) {
        public Effective(Activity activity, boolean social, boolean privateChat) {
            this(activity, social, privateChat, social, social, false);
        }

        public boolean allows(Channel channel) {
            return switch (channel) {
                case PRIVATE_CHAT -> privateChat;
                case SPACE_POST -> spacePost;
                case SPACE_INTERACTION -> spaceComment;
            };
        }

        boolean allows(Stage stage) {
            return switch (stage) {
                case PERSONA, LIFE_FACTS -> privateChat || spacePost;
                case OUTING, STORAGE_NOTICE, AGREEMENT_PROGRESS -> privateChat;
                case SPACE_COMMENT -> spaceComment;
                case SPACE_REPLY -> spaceReply;
                case REQUESTED_SPACE_REPLY -> true;
                case GROUP_PLAYER, GROUP_OPENING, GROUP_AUTONOMOUS_REPLY -> social;
                case WORLD_EVENT, GROUP_REMINDER -> social;
            };
        }
    }

    public record Scope(UUID owner, String maidId) {
        public Scope {
            Objects.requireNonNull(owner);
            if (maidId == null || maidId.isBlank() || maidId.contains("/")) {
                throw new IllegalArgumentException("Invalid maid stable ID");
            }
        }

        String key() {
            return owner + "/" + maidId;
        }
    }

    /** Tokens come from a response receipt. Total already includes any cached input. */
    public record Usage(int totalTokens) {
        public Usage {
            if (totalTokens <= 0) throw new IllegalArgumentException("Invalid token receipt");
        }
    }

    public record Request(UUID id, Scope scope, Stage stage, String reference, long day, long startedAt,
                          Status status, String result, Usage usage, UsageStatus usageStatus, LifeResult lifeResult) {
        public Request {
            usageStatus = usage == null ? UsageStatus.UNKNOWN : UsageStatus.REPORTED;
        }
    }

    public record LifeResult(String modelResponse, String outlet, String body, String reason, String photo,
                             UUID deliveredId, String modelInput) {
        public LifeResult(String modelResponse, String outlet, String body, String reason, String photo,
                          UUID deliveredId) {
            this(modelResponse, outlet, body, reason, photo, deliveredId, null);
        }
    }

    public record Reservation(Admission admission, Request request) {}

    private record PersonaAttempt(int count, long startedAt, UUID requestId, SocialPersona persona) {}
    private record Snapshot(int schema, WorldPolicy world, Map<String, Restrictions> restrictions,
                            Map<UUID, Request> requests, Map<String, PersonaAttempt> personas,
                            Map<String, Long> lastOuting, Map<String, UUID> outings,
                            Map<String, Long> lastLifeFacts, Map<String, Preferences> preferences,
                            Map<String, Long> lastStorageNotice, long day, int used) {
        private Snapshot {
            if (schema != SCHEMA || used < 0) throw new IllegalArgumentException("Invalid social state schema");
            Objects.requireNonNull(world);
            Objects.requireNonNull(restrictions);
            Objects.requireNonNull(requests);
            Objects.requireNonNull(personas);
            Objects.requireNonNull(lastOuting);
            Objects.requireNonNull(outings);
            if (lastLifeFacts == null) lastLifeFacts = new HashMap<>();
            if (lastStorageNotice == null) lastStorageNotice = new HashMap<>();
            if (preferences == null) preferences = new HashMap<>();
        }

        Snapshot copy() {
            return new Snapshot(schema, world, new HashMap<>(restrictions), new HashMap<>(requests),
                    new HashMap<>(personas), new HashMap<>(lastOuting), new HashMap<>(outings),
                    new HashMap<>(lastLifeFacts), new HashMap<>(preferences), new HashMap<>(lastStorageNotice), day, used);
        }
    }

    private final Path file;
    private Snapshot state;
    private final Map<Channel, Long> worldRevisions = new EnumMap<>(Channel.class);
    private final Map<String, Map<Channel, Long>> restrictionRevisions = new HashMap<>();

    public record OutingPermission(long world, long owner, long maid) {}

    public synchronized OutingPermission outingPermission(Scope scope) {
        return channelPermission(scope, Channel.PRIVATE_CHAT);
    }

    public synchronized OutingPermission channelPermission(Scope scope, Channel channel) {
        return new OutingPermission(worldRevisions.getOrDefault(channel, 0L),
                restrictionRevisions.getOrDefault(scope.owner().toString(), Map.of()).getOrDefault(channel, 0L),
                restrictionRevisions.getOrDefault(scope.key(), Map.of()).getOrDefault(channel, 0L));
    }

    public synchronized boolean canDeliver(Scope scope, Channel channel, OutingPermission permission) {
        return effective(scope).allows(channel) && state.world().dailyLimit() > 0
                && channelPermission(scope, channel).equals(permission);
    }

    public synchronized boolean canDeliver(Scope scope, OutingPermission permission) {
        return canDeliver(scope, Channel.PRIVATE_CHAT, permission);
    }

    public synchronized Optional<Request> outingReceipt(Scope scope, UUID episode) {
        UUID id = state.outings().get(scope.key() + "/" + episode);
        return id == null ? Optional.empty() : receipt(id);
    }

    public SocialPolicyStore(Path worldRoot) throws IOException {
        file = worldRoot.resolve("huhutalk_social/policy.json");
        try {
            state = Objects.requireNonNull(GSON.fromJson(Files.readString(file), Snapshot.class));
        } catch (NoSuchFileException absent) {
            state = new Snapshot(SCHEMA, WorldPolicy.DEFAULT, new HashMap<>(), new HashMap<>(), new HashMap<>(),
                    new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), Long.MIN_VALUE, 0);
        } catch (JsonParseException | IllegalArgumentException | NullPointerException invalid) {
            throw new IOException("Unreadable social policy state", invalid);
        }
        if (state.requests().values().stream().anyMatch(request -> request.status() == Status.RESERVED)) {
            Snapshot recovered = state.copy();
            recovered.requests().replaceAll((id, request) -> request.status() == Status.RESERVED
                    ? finished(request, Status.UNKNOWN, "interrupted", null) : request);
            commit(recovered);
        }
    }

    public synchronized WorldPolicy world() {
        return state.world();
    }

    public synchronized int usedToday(long now) {
        return Math.floorDiv(now, DAY) > state.day() ? 0 : state.used();
    }

    public synchronized long usedToday(Stage stage, long now) {
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        return state.requests().values().stream()
                .filter(request -> request.day() == day && request.stage() == stage).count();
    }

    public synchronized void setWorld(WorldPolicy world) throws IOException {
        WorldPolicy previous = state.world();
        if (previous.equals(world)) return;
        commit(new Snapshot(SCHEMA, world, state.restrictions(), state.requests(), state.personas(),
                state.lastOuting(), state.outings(), state.lastLifeFacts(), state.preferences(), state.lastStorageNotice(), state.day(), state.used()));
        boolean all = previous.activity() != world.activity() || previous.dailyLimit() != world.dailyLimit();
        for (Channel channel : Channel.values()) {
            boolean changed = switch (channel) {
                case PRIVATE_CHAT -> previous.blockPrivateChat() != world.blockPrivateChat();
                case SPACE_POST -> previous.blockSpacePost() != world.blockSpacePost();
                case SPACE_INTERACTION -> previous.interaction() != world.interaction();
            };
            if (all || changed) worldRevisions.merge(channel, 1L, Long::sum);
        }
    }

    public synchronized Restrictions ownerRestrictions(UUID owner) {
        return restrictions(owner.toString());
    }

    public synchronized Restrictions maidRestrictions(Scope scope) {
        return restrictions(scope.key());
    }

    public synchronized void setOwnerRestrictions(UUID owner, Restrictions restrictions) throws IOException {
        setRestrictions(owner.toString(), restrictions);
    }

    public synchronized void setMaidRestrictions(Scope scope, Restrictions restrictions) throws IOException {
        setRestrictions(scope.key(), restrictions);
    }

    private Restrictions restrictions(String key) {
        return state.restrictions().getOrDefault(key, Restrictions.INHERIT);
    }

    private void setRestrictions(String key, Restrictions restrictions) throws IOException {
        Restrictions previous = restrictions(key);
        if (previous.equals(restrictions)) return;
        Snapshot next = state.copy();
        if (Restrictions.INHERIT.equals(restrictions)) next.restrictions().remove(key);
        else next.restrictions().put(key, Objects.requireNonNull(restrictions));
        commit(next);
        var revisions = restrictionRevisions.computeIfAbsent(key, ignored -> new EnumMap<>(Channel.class));
        for (Channel channel : Channel.values()) {
            if (previous.blockSocial() != restrictions.blockSocial()
                    || previous.blocks(channel) != restrictions.blocks(channel)) revisions.merge(channel, 1L, Long::sum);
        }
    }

    public synchronized Preferences preferences(Scope scope) {
        return state.preferences().getOrDefault(scope.key(), Preferences.DEFAULT);
    }

    public synchronized void setPreferences(Scope scope, Preferences preferences) throws IOException {
        if (preferences(scope).equals(preferences)) return;
        Snapshot next = state.copy();
        if (preferences.equals(Preferences.DEFAULT)) next.preferences().remove(scope.key());
        else next.preferences().put(scope.key(), preferences);
        commit(next);
    }

    public synchronized Effective effective(Scope scope) {
        return effective(ownerRestrictions(scope.owner()), maidRestrictions(scope));
    }

    public synchronized Effective effectiveOwner(UUID owner) {
        return effective(ownerRestrictions(owner), Restrictions.INHERIT);
    }

    public synchronized ActivityPermissions activityPermissions(Scope scope) {
        var world = state.world();
        var maid = maidRestrictions(scope).activities();
        boolean outing = world.freeWorldActive() && effective(scope).social()
                && world.activities().autonomousOuting() && maid.autonomousOuting();
        return new ActivityPermissions(outing, outing && world.activities().pauseWork() && maid.pauseWork());
    }

    public synchronized boolean allowsWorldContact(Scope scope, WorldContact contact) {
        var rules = ownerRestrictions(scope.owner());
        var effective = effective(scope);
        if (!rules.worldGreeting() || !effective.social() || state.world().dailyLimit() == 0) return false;
        return switch (contact) {
            case GREETING -> effective.privateChat();
            case VOICE -> rules.worldVoice();
            case VIDEO -> rules.worldVideo();
        };
    }

    private Effective effective(Restrictions owner, Restrictions maid) {
        Activity activity = state.world().activity();
        boolean social = activity != Activity.OFF && !owner.blockSocial() && !maid.blockSocial();
        WorldPolicy world = state.world();
        boolean comment = social && world.interaction() != Interaction.OFF
                && !owner.blockSpaceInteraction() && !maid.blockSpaceInteraction();
        return new Effective(activity, social,
                social && !world.blockPrivateChat() && !owner.blockPrivateChat() && !maid.blockPrivateChat(),
                social && !world.blockSpacePost() && !owner.blockSpacePost() && !maid.blockSpacePost(),
                comment, comment && world.interaction() == Interaction.COMMENT_AND_REPLY);
    }

    public synchronized Optional<SocialPersona> persona(Scope scope, String fingerprint) {
        PersonaAttempt attempt = state.personas().get(personaKey(scope, fingerprint));
        return attempt == null ? Optional.empty() : Optional.ofNullable(attempt.persona());
    }

    public synchronized boolean personaDue(Scope scope, String fingerprint, long now) {
        PersonaAttempt attempt = state.personas().get(personaKey(scope, fingerprint));
        return attempt == null || (attempt.persona() == null && now - attempt.startedAt() >= RETRY_DELAY
                && state.requests().get(attempt.requestId()).status() != Status.RESERVED);
    }

    public synchronized Reservation reservePersona(Scope scope, String fingerprint, long now) throws IOException {
        if (!effective(scope).allows(Stage.PERSONA)) return new Reservation(Admission.DISABLED, null);
        String key = personaKey(scope, fingerprint);
        var previous = state.personas().get(key);
        if (!personaDue(scope, fingerprint, now)) {
            Admission reason = previous.persona() != null ? Admission.DUPLICATE : Admission.COOLDOWN;
            return new Reservation(reason, null);
        }
        return reserve(scope, Stage.PERSONA, fingerprint, now, key, previous == null ? 1 : previous.count() + 1);
    }

    /** One body generation per episode. Changing dates or restarting cannot reopen it. */
    public synchronized Reservation reserveOuting(Scope scope, UUID episode, long now) throws IOException {
        if (!effective(scope).allows(Stage.OUTING)) return new Reservation(Admission.DISABLED, null);
        String key = scope.key() + "/" + Objects.requireNonNull(episode);
        if (state.outings().containsKey(key)) return new Reservation(Admission.DUPLICATE, null);
        Long previous = state.lastOuting().get(scope.maidId());
        if (previous != null && now - previous < state.world().activity().outingInterval) {
            return new Reservation(Admission.COOLDOWN, null);
        }
        return reserve(scope, Stage.OUTING, episode.toString(), now, key, 1);
    }

    synchronized Admission lifeFactsAdmission(Scope scope, UUID batch, long now) {
        String key = scope.key() + "/" + Objects.requireNonNull(batch);
        if (state.requests().containsKey(requestId(Stage.LIFE_FACTS, key, 1))) return Admission.DUPLICATE;
        if (!effective(scope).allows(Stage.LIFE_FACTS)) return Admission.DISABLED;
        if (usedToday(now) >= state.world().dailyLimit()) return Admission.LIMIT;
        Long previous = state.lastLifeFacts().get(scope.key());
        if (previous != null && now - previous < state.world().activity().outingInterval) return Admission.COOLDOWN;
        return Admission.RESERVED;
    }

    synchronized Reservation reserveLifeFacts(Scope scope, UUID batch, long now) throws IOException {
        Admission admission = lifeFactsAdmission(scope, batch, now);
        return admission == Admission.RESERVED
                ? reserve(scope, Stage.LIFE_FACTS, batch.toString(), now, scope.key() + "/" + batch, 1)
                : new Reservation(admission, null);
    }

    synchronized int storageNoticeAttempt(Scope scope, UUID todo, long now) {
        if (!effective(scope).allows(Stage.STORAGE_NOTICE) || usedToday(now) >= state.world().dailyLimit()) {
            return 0;
        }
        Long last = state.lastStorageNotice().get(scope.key());
        if (last != null && now - last < RETRY_DELAY) return 0;

        String key = scope.key() + "/" + todo;
        Request first = state.requests().get(requestId(Stage.STORAGE_NOTICE, key, 1));
        if (first == null) return 1;
        if (first.status() == Status.SUCCEEDED || first.status() == Status.RESERVED
                || now - first.startedAt() < RETRY_DELAY
                || state.requests().containsKey(requestId(Stage.STORAGE_NOTICE, key, 2))) return 0;
        return 2;
    }

    synchronized Reservation reserveStorageNotice(Scope scope, UUID todo, long now) throws IOException {
        int attempt = storageNoticeAttempt(scope, todo, now);
        if (attempt == 0) return new Reservation(Admission.COOLDOWN, null);
        return reserve(scope, Stage.STORAGE_NOTICE, todo.toString(), now, scope.key() + "/" + todo, attempt);
    }

    synchronized Reservation reserveAgreementProgress(Scope scope, UUID agreement, UUID milestone,
                                                       String input, long now) throws IOException {
        String reference = agreement + "/" + milestone;
        UUID id = requestId(Stage.AGREEMENT_PROGRESS, scope.key() + "/" + reference, 1);
        if (state.requests().containsKey(id)) return new Reservation(Admission.DUPLICATE, null);
        if (!effective(scope).allows(Stage.AGREEMENT_PROGRESS)) return new Reservation(Admission.DISABLED, null);
        int used = usedToday(now);
        if (used >= state.world().dailyLimit()) return new Reservation(Admission.LIMIT, null);
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        var request = new Request(id, scope, Stage.AGREEMENT_PROGRESS, reference, day, now, Status.RESERVED,
                "reserved", null, null, new LifeResult(null, null, null, null, null, null, input));
        Snapshot next = state.copy();
        next.requests().values().removeIf(previous -> previous.stage() == Stage.AGREEMENT_PROGRESS
                && previous.scope().maidId().equals(scope.maidId())
                && !previous.reference().startsWith(agreement + "/"));
        next.requests().put(id, request);
        commit(new Snapshot(SCHEMA, next.world(), next.restrictions(), next.requests(), next.personas(),
                next.lastOuting(), next.outings(), next.lastLifeFacts(), next.preferences(), next.lastStorageNotice(),
                day, used + 1));
        return new Reservation(Admission.RESERVED, request);
    }

    synchronized Reservation reserveWorldEvent(Scope scope, UUID fact, long now, LifeResult input) throws IOException {
        String key = scope.owner() + "/" + fact;
        if (state.requests().containsKey(requestId(Stage.WORLD_EVENT, key, 1))) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        if (!effective(scope).social() || !ownerRestrictions(scope.owner()).worldGreeting()) {
            return new Reservation(Admission.DISABLED, null);
        }
        boolean coolingDown = state.requests().values().stream()
                .anyMatch(request -> request.stage() == Stage.WORLD_EVENT && request.scope().owner().equals(scope.owner())
                        && now - request.startedAt() < WORLD_EVENT_COOLDOWN);
        if (coolingDown) return new Reservation(Admission.COOLDOWN, null);
        return reserve(scope, Stage.WORLD_EVENT, fact.toString(), now, key, 1, input);
    }

    public synchronized Optional<Request> worldEventReceipt(UUID owner, UUID fact) {
        return receipt(requestId(Stage.WORLD_EVENT, owner + "/" + fact, 1));
    }

    /** Checks the shared budget and the stable event key before acquiring a model. */
    public synchronized boolean spaceInteractionReady(Scope scope, Stage stage, UUID event, int attempt, long now) {
        return spaceInteractionAdmission(scope, stage, event, attempt, now) == Admission.RESERVED;
    }

    private Admission spaceInteractionAdmission(Scope scope, Stage stage, UUID event, int attempt, long now) {
        if ((stage != Stage.SPACE_COMMENT && stage != Stage.SPACE_REPLY) || !effective(scope).allows(stage)) {
            return Admission.DISABLED;
        }
        if (stage == Stage.SPACE_REPLY) {
            if (state.requests().values().stream().anyMatch(request -> request.stage() == Stage.SPACE_REPLY
                    && request.scope().maidId().equals(scope.maidId()) && request.reference().equals(event.toString()))) {
                return Admission.DUPLICATE;
            }
            if (spaceReplyCoolingDown(scope, now)) return Admission.COOLDOWN;
        } else if (state.requests().containsKey(requestId(stage, scope.key() + "/" + event, attempt))) {
            return Admission.DUPLICATE;
        }
        return usedToday(now) < state.world().dailyLimit() ? Admission.RESERVED : Admission.LIMIT;
    }

    public synchronized boolean spaceReplyCoolingDown(Scope scope, long now) {
        return state.requests().values().stream().anyMatch(request -> request.stage() == Stage.SPACE_REPLY
                && request.scope().maidId().equals(scope.maidId()) && now - request.startedAt() < SPACE_REPLY_COOLDOWN);
    }

    /** A real owner's request uses a separate receipt, outside the autonomous daily budget. */
    public synchronized Request reserveRequestedSpaceReply(Scope scope, UUID comment, long now) throws IOException {
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        var request = new Request(UUID.randomUUID(), scope, Stage.REQUESTED_SPACE_REPLY, comment.toString(),
                day, now, Status.RESERVED, "reserved", null, null, null);
        Snapshot next = state.copy();
        next.requests().put(request.id(), request);
        commit(next);
        return request;
    }

    public synchronized Reservation reserveSpaceInteraction(Scope scope, Stage stage, UUID event, int attempt,
                                                             long now) throws IOException {
        var admission = spaceInteractionAdmission(scope, stage, event, attempt, now);
        return admission == Admission.RESERVED
                ? reserve(scope, stage, event.toString(), now, scope.key() + "/" + event, attempt)
                : new Reservation(admission, null);
    }

    synchronized Reservation reserveGroupReminder(Scope speaker, UUID recipient, UUID group, long sequence,
                                                  long now, long cooldown) throws IOException {
        String key = recipient + "/" + group + "/" + sequence;
        if (state.requests().containsKey(requestId(Stage.GROUP_REMINDER, key, 1))) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        if (!ownerRestrictions(recipient).groupReminder() || !effectiveOwner(recipient).social()
                || !effective(speaker).social()) {
            return new Reservation(Admission.DISABLED, null);
        }
        boolean coolingDown = state.requests().values().stream().anyMatch(request ->
                request.stage() == Stage.GROUP_REMINDER && now - request.startedAt() < cooldown
                        && (request.reference().startsWith(recipient + "/")
                        || request.scope().maidId().equals(speaker.maidId())));
        if (coolingDown) return new Reservation(Admission.COOLDOWN, null);
        return reserve(speaker, Stage.GROUP_REMINDER, key, now, key, 1);
    }

    synchronized boolean groupCoolingDown(Scope scope, long now, long cooldown) {
        return state.requests().values().stream().anyMatch(request -> request.stage().group()
                && request.scope().maidId().equals(scope.maidId())
                && (request.status() == Status.RESERVED || (cooldown > 0 && now - request.startedAt() < cooldown)));
    }

    synchronized boolean groupOpeningCoolingDown(long now, long cooldown) {
        return state.requests().values().stream().anyMatch(request -> request.stage() == Stage.GROUP_OPENING
                && now - request.startedAt() < cooldown);
    }

    synchronized Reservation reserveGroup(Scope scope, Stage stage, UUID group, UUID turn, long now) throws IOException {
        if (!stage.group()) throw new IllegalArgumentException("Expected group stage");
        if (!effective(scope).allows(stage)) return new Reservation(Admission.DISABLED, null);
        if (stage != Stage.GROUP_PLAYER) return reserve(scope, stage, group.toString(), now, turn.toString(), 1);
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        var request = new Request(turn, scope, stage, group.toString(), day, now, Status.RESERVED,
                "reserved", null, null, null);
        Snapshot next = state.copy();
        next.requests().put(turn, request);
        commit(next);
        return new Reservation(Admission.RESERVED, request);
    }

    private Reservation reserve(Scope scope, Stage stage, String reference, long now, String key, int attempt)
            throws IOException {
        return reserve(scope, stage, reference, now, key, attempt, null);
    }

    private Reservation reserve(Scope scope, Stage stage, String reference, long now, String key, int attempt,
                                LifeResult input) throws IOException {
        int used = usedToday(now);
        if (used >= state.world().dailyLimit()) return new Reservation(Admission.LIMIT, null);
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        UUID id = requestId(stage, key, attempt);
        var request = new Request(id, scope, stage, reference, day, now, Status.RESERVED, "reserved", null, null, input);
        Snapshot next = state.copy();
        next.requests().put(id, request);
        switch (stage) {
            case PERSONA -> next.personas().put(key, new PersonaAttempt(attempt, now, id, null));
            case OUTING -> {
                next.lastOuting().put(scope.maidId(), now);
                next.outings().put(key, id);
            }
            case LIFE_FACTS -> next.lastLifeFacts().put(scope.key(), now);
            case STORAGE_NOTICE -> next.lastStorageNotice().put(scope.key(), now);
            case SPACE_COMMENT, SPACE_REPLY, GROUP_OPENING, GROUP_AUTONOMOUS_REPLY, WORLD_EVENT, GROUP_REMINDER -> {}
            case AGREEMENT_PROGRESS, REQUESTED_SPACE_REPLY, GROUP_PLAYER ->
                    throw new IllegalArgumentException("Use the dedicated reservation path");
        }
        commit(new Snapshot(SCHEMA, next.world(), next.restrictions(), next.requests(), next.personas(),
                next.lastOuting(), next.outings(), next.lastLifeFacts(), next.preferences(), next.lastStorageNotice(), day, used + 1));
        return new Reservation(Admission.RESERVED, request);
    }

    private static UUID requestId(Stage stage, String key, int attempt) {
        return UUID.nameUUIDFromBytes((stage + "/" + key + "/" + attempt).getBytes(StandardCharsets.UTF_8));
    }

    public synchronized Optional<Request> receipt(UUID id) {
        return Optional.ofNullable(state.requests().get(id));
    }

    public synchronized Optional<Request> lifeFactsReceipt(Scope scope, UUID batch) {
        return receipt(requestId(Stage.LIFE_FACTS, scope.key() + "/" + batch, 1));
    }

    synchronized boolean canDeliverLifeFacts(Request request, OutingPermission permission, long now) {
        return canDeliverRequest(request, now) && canDeliver(request.scope(), permission);
    }

    public synchronized boolean canDeliverRequest(Request request, long now) {
        return request.status() == Status.RESERVED
                && request.equals(state.requests().get(request.id()))
                && effective(request.scope()).allows(request.stage())
                && (request.stage() == Stage.GROUP_PLAYER || (state.world().dailyLimit() > 0
                && usedToday(now) <= state.world().dailyLimit()));
    }

    /** Settlement never refunds calls. A duplicate callback cannot change a recorded result. */
    public synchronized boolean settle(UUID id, Status status, String result, Usage usage, SocialPersona persona)
            throws IOException {
        return settle(id, status, result, usage, persona, null);
    }

    synchronized boolean settleLifeFacts(Request request, Status status, String result, Usage usage, LifeResult lifeResult)
            throws IOException {
        return settle(request.id(), status, result, usage, null, lifeResult);
    }

    private boolean settle(UUID id, Status status, String result, Usage usage, SocialPersona persona,
                           LifeResult lifeResult) throws IOException {
        Request request = state.requests().get(id);
        if (request == null || request.status() != Status.RESERVED) return false;
        Objects.requireNonNull(status);
        if (status == Status.RESERVED || (persona != null) != (request.stage() == Stage.PERSONA
                && status == Status.SUCCEEDED)) throw new IllegalArgumentException("Invalid social settlement");
        String outcome = Objects.requireNonNull(result);
        if (status == Status.SUCCEEDED && request.stage() != Stage.REQUESTED_SPACE_REPLY
                && (!effective(request.scope()).allows(request.stage())
                || (request.stage() != Stage.GROUP_PLAYER && state.world().dailyLimit() == 0))) {
            status = Status.FAILED;
            outcome = "disabled";
            persona = null;
        }
        boolean accepted = status == Status.SUCCEEDED;
        Snapshot next = state.copy();
        next.requests().put(id, new Request(id, request.scope(), request.stage(), request.reference(), request.day(),
                request.startedAt(), status, outcome, usage, null, lifeResult));
        if (persona != null) {
            String key = personaKey(request.scope(), request.reference());
            PersonaAttempt attempt = next.personas().get(key);
            next.personas().put(key, new PersonaAttempt(attempt.count(), attempt.startedAt(), id, persona));
        }
        commit(next);
        return accepted;
    }

    private static Request finished(Request request, Status status, String result, Usage usage) {
        return new Request(request.id(), request.scope(), request.stage(), request.reference(),
                request.day(), request.startedAt(), status, result, usage, null, request.lifeResult());
    }

    private static String personaKey(Scope scope, String fingerprint) {
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid persona fingerprint");
        }
        return scope.key() + "/" + fingerprint;
    }

    private void commit(Snapshot next) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".policy-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(next));
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            state = next;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
