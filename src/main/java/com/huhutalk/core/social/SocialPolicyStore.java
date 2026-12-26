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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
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

    public enum Rhythm {
        SAVE(60, 130, 60), DAILY(30, 65, 25), ACTIVE(15, 40, 15), CUSTOM(0, 0, 0);

        public final int groupMinutes, privateMinutes, spaceMinutes;
        Rhythm(int groupMinutes, int privateMinutes, int spaceMinutes) {
            this.groupMinutes = groupMinutes;
            this.privateMinutes = privateMinutes;
            this.spaceMinutes = spaceMinutes;
        }
    }

    public enum Channel { PRIVATE_CHAT, SPACE_POST, SPACE_INTERACTION }
    public enum WorldContact { GREETING, VOICE, VIDEO }
    public enum Interaction { OFF, COMMENT, COMMENT_AND_REPLY }
    public enum Stage {
        PERSONA, OUTING, LIFE_FACTS, STORAGE_NOTICE, AGREEMENT_PROGRESS, TASK_REPORT, SPACE_COMMENT, SPACE_REPLY,
        REQUESTED_SPACE_REPLY, GROUP_PLAYER, GROUP_OPENING, GROUP_AUTONOMOUS_REPLY, WORLD_EVENT, GROUP_REMINDER,
        GROUP_JUDGMENT, GROUP_SUMMARY, GROUP_MINING, AUTONOMOUS_NARRATION, TEAM_PLANNER,
        SPACE_SELECTION, SPACE_CREATION, PRIVATE_SELECTION;

        boolean groupOnly() {
            return this == GROUP_JUDGMENT || this == GROUP_SUMMARY;
        }

        boolean groupModel() {
            return groupOnly() || this == GROUP_OPENING || this == GROUP_AUTONOMOUS_REPLY;
        }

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
                              Interaction interaction, boolean freeWorld, ActivityPermissions activities,
                              boolean teamRecruitment, Boolean friendlyResources,
                              boolean unlimited, boolean budgetPaused) {
        public WorldPolicy(Activity activity, int dailyLimit, boolean blockPrivateChat, boolean blockSpacePost,
                           Interaction interaction, boolean freeWorld, ActivityPermissions activities,
                           boolean teamRecruitment, Boolean friendlyResources) {
            this(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction, freeWorld, activities,
                    teamRecruitment, friendlyResources, false, false);
        }

        public WorldPolicy(Activity activity, int dailyLimit, boolean blockPrivateChat, boolean blockSpacePost,
                           Interaction interaction, boolean freeWorld, ActivityPermissions activities,
                           boolean teamRecruitment) {
            this(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction, freeWorld, activities,
                    teamRecruitment, true);
        }
        public WorldPolicy(Activity activity, int dailyLimit, boolean blockPrivateChat, boolean blockSpacePost,
                           Interaction interaction) {
            this(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction, false, ActivityPermissions.DISABLED, false);
        }

        public WorldPolicy(Activity activity, int dailyLimit) {
            this(activity, dailyLimit, false, false, Interaction.COMMENT_AND_REPLY);
        }

        public WorldPolicy withActivity(Activity value) {
            return new WorldPolicy(value, dailyLimit, blockPrivateChat, blockSpacePost, interaction, freeWorld, activities, teamRecruitment, friendlyResources, unlimited, budgetPaused);
        }

        public WorldPolicy withDailyLimit(int value) {
            return new WorldPolicy(activity, value, blockPrivateChat, blockSpacePost, interaction, freeWorld, activities, teamRecruitment, friendlyResources, unlimited, budgetPaused);
        }

        public WorldPolicy withChannels(boolean blockPrivate, boolean blockPost, Interaction value) {
            return new WorldPolicy(activity, dailyLimit, blockPrivate, blockPost, value, freeWorld, activities, teamRecruitment, friendlyResources, unlimited, budgetPaused);
        }

        public WorldPolicy withFreeWorld(boolean enabled) {
            return new WorldPolicy(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction, enabled, activities, teamRecruitment, friendlyResources, unlimited, budgetPaused);
        }

        public WorldPolicy withActivityPermissions(ActivityPermissions permissions) {
            return new WorldPolicy(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction, freeWorld, permissions, teamRecruitment, friendlyResources, unlimited, budgetPaused);
        }

        public WorldPolicy withTeamRecruitment(boolean enabled) {
            return new WorldPolicy(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction,
                    freeWorld, activities, enabled, friendlyResources, unlimited, budgetPaused);
        }

        public WorldPolicy withFriendlyResources(boolean enabled) {
            return new WorldPolicy(activity, dailyLimit, blockPrivateChat, blockSpacePost, interaction,
                    freeWorld, activities, teamRecruitment, enabled, unlimited, budgetPaused);
        }

        public WorldPolicy withBudget(int limit, boolean unlimited, boolean paused) {
            return new WorldPolicy(activity, limit, blockPrivateChat, blockSpacePost, interaction,
                    freeWorld, activities, teamRecruitment, friendlyResources, unlimited, paused);
        }

        private boolean hasBudget() {
            return unlimited || dailyLimit > 0;
        }

        public boolean freeWorldActive() {
            return activity == Activity.ACTIVE && freeWorld;
        }

        public static final WorldPolicy DEFAULT = new WorldPolicy(Activity.DAILY,
                com.huhutalk.common.chat.WorldQuotaRecommendation.DAILY.calls(0));

        public WorldPolicy {
            Objects.requireNonNull(activity);
            if (friendlyResources == null) friendlyResources = true;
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
                case OUTING, STORAGE_NOTICE, AGREEMENT_PROGRESS, TASK_REPORT -> privateChat;
                case AUTONOMOUS_NARRATION, PRIVATE_SELECTION -> privateChat && social;
                case SPACE_COMMENT -> spaceComment;
                case SPACE_REPLY -> spaceReply;
                case SPACE_SELECTION, SPACE_CREATION -> spacePost;
                case REQUESTED_SPACE_REPLY -> true;
                case GROUP_PLAYER, GROUP_OPENING, GROUP_AUTONOMOUS_REPLY -> social;
                case WORLD_EVENT, GROUP_REMINDER, GROUP_JUDGMENT, GROUP_SUMMARY, GROUP_MINING, TEAM_PLANNER -> social;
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

    public enum DispatchState { NOT_ATTEMPTED, UNKNOWN, RESPONDED, RELEASED }

    public record Dispatch(DispatchState state, String provider, String model, Integer httpStatus) {}

    public record GroupScope(UUID groupId, UUID callId) {
        public GroupScope {
            Objects.requireNonNull(groupId);
        }
    }

    public record Request(UUID id, Scope scope, Stage stage, String reference, long day, long startedAt,
                          Status status, String result, Usage usage, UsageStatus usageStatus, LifeResult lifeResult,
                          Dispatch dispatch, GroupScope groupScope) {
        public Request(UUID id, Scope scope, Stage stage, String reference, long day, long startedAt,
                       Status status, String result, Usage usage, UsageStatus usageStatus, LifeResult lifeResult,
                       Dispatch dispatch) {
            this(id, scope, stage, reference, day, startedAt, status, result, usage, usageStatus, lifeResult,
                    dispatch, null);
        }

        public Request(UUID id, Scope scope, Stage stage, String reference, long day, long startedAt,
                       Status status, String result, Usage usage, UsageStatus usageStatus, LifeResult lifeResult) {
            this(id, scope, stage, reference, day, startedAt, status, result, usage, usageStatus, lifeResult, null);
        }

        public Request {
            if (stage.groupOnly() ? scope != null || groupScope == null : scope == null || groupScope != null) {
                throw new IllegalArgumentException("Invalid social request scope");
            }
            if (stage == Stage.GROUP_SUMMARY && groupScope.callId() != null) {
                throw new IllegalArgumentException("Group summary requires text scope");
            }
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

    public record Controls(boolean unlimited, int groupMinutes, int privateMinutes, int spaceMinutes,
                           long resetDay, long generation, long callBase, long eventBase,
                           Rhythm rhythm, int savedGroup, int savedPrivate, int savedSpace, boolean hasSavedCustom) {
        static final Controls DEFAULT = new Controls(false, 0, 0, 0, Long.MIN_VALUE, 0, 0, 0);
        public Controls(boolean unlimited, int groupMinutes, int privateMinutes, int spaceMinutes,
                        long resetDay, long generation, long callBase, long eventBase) {
            this(unlimited, groupMinutes, privateMinutes, spaceMinutes, resetDay, generation, callBase, eventBase,
                    null, 0, 0, 0, false);
        }
        public Controls {
            if (!validInterval(groupMinutes) || !validInterval(privateMinutes) || !validInterval(spaceMinutes)
                    || !validInterval(savedGroup) || !validInterval(savedPrivate) || !validInterval(savedSpace)
                    || generation < 0 || callBase < 0 || eventBase < 0) throw new IllegalArgumentException("Invalid controls");
            // Old snapshots have no rhythm field. Nonzero overrides were custom, including any zero followers.
            if (rhythm == null && (groupMinutes != 0 || privateMinutes != 0 || spaceMinutes != 0)) {
                rhythm = Rhythm.CUSTOM;
                savedGroup = groupMinutes;
                savedPrivate = privateMinutes;
                savedSpace = spaceMinutes;
                hasSavedCustom = true;
            }
        }
    }
    private static boolean validInterval(int n) { return n == 0 || n >= 5 && n <= 240; }

    private record PersonaAttempt(int count, long startedAt, UUID requestId, SocialPersona persona) {}
    private record Snapshot(int schema, WorldPolicy world, Map<String, Restrictions> restrictions,
                            Map<UUID, Request> requests, Map<String, PersonaAttempt> personas,
                            Map<String, Long> lastOuting, Map<String, UUID> outings,
                            Map<String, Long> lastLifeFacts, Map<String, Preferences> preferences,
                            Map<String, Long> lastStorageNotice, long day, int used, Controls controls) {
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
            if (controls == null) controls = Controls.DEFAULT;
        }

        Snapshot copy() {
            return new Snapshot(schema, world, new HashMap<>(restrictions), new HashMap<>(requests),
                    new HashMap<>(personas), new HashMap<>(lastOuting), new HashMap<>(outings),
                    new HashMap<>(lastLifeFacts), new HashMap<>(preferences), new HashMap<>(lastStorageNotice), day, used, controls);
        }
    }

    private final Path file;
    private final GroupEventBudget groupEvents;

    GroupEventBudget groupEvents() {
        return groupEvents;
    }
    private volatile Snapshot state;
    private final Map<Channel, Long> worldRevisions = new EnumMap<>(Channel.class);
    private final Map<String, Map<Channel, Long>> restrictionRevisions = new HashMap<>();
    private final Map<Scope, Long> preferenceRevisions = new HashMap<>();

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
        return effective(scope).allows(channel) && budgetEnabled()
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
        groupEvents = new GroupEventBudget(worldRoot, () -> state.controls());
        file = worldRoot.resolve("huhutalk_social/policy.json");
        try {
            state = Objects.requireNonNull(GSON.fromJson(Files.readString(file), Snapshot.class));
        } catch (NoSuchFileException absent) {
            state = new Snapshot(SCHEMA, legacyDataExists(worldRoot)
                    ? WorldPolicy.DEFAULT.withDailyLimit(com.huhutalk.common.chat.WorldBudgetPreset.DAILY.calls(0))
                    : WorldPolicy.DEFAULT, new HashMap<>(), new HashMap<>(), new HashMap<>(),
                    new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), Long.MIN_VALUE, 0, Controls.DEFAULT);
        } catch (JsonParseException | IllegalArgumentException | NullPointerException invalid) {
            throw new IOException("Unreadable social policy state", invalid);
        }
        if (state.requests().values().stream().anyMatch(request -> request.status() == Status.RESERVED)) {
            Snapshot recovered = state.copy();
            recovered.requests().replaceAll((id, request) -> request.status() == Status.RESERVED
                    ? releasedIfUnattempted(finished(request, Status.UNKNOWN, "interrupted", request.usage())) : request);
            int released = (int) recovered.requests().values().stream()
                    .filter(request -> request.day() == state.day() && released(request)
                            && !released(state.requests().get(request.id()))).count();
            recovered = withUsed(recovered, recovered.used() - released);
            commit(recovered);
        }
    }

    // Existing regular files under root-level huhutalk* paths or data/huhutalk* mark a legacy world.
    private static boolean legacyDataExists(Path root) throws IOException {
        for (Path parent : new Path[]{root, root.resolve("data")}) {
            if (!Files.isDirectory(parent)) continue;
            try (var entries = Files.list(parent)) {
                for (Path entry : entries.filter(p -> p.getFileName().toString().startsWith("huhutalk")).toList()) {
                    if (Files.isRegularFile(entry)) return true;
                    if (Files.isDirectory(entry)) {
                        try (var descendants = Files.walk(entry)) {
                            if (descendants.anyMatch(Files::isRegularFile)) return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    public synchronized WorldPolicy world() {
        return state.world();
    }

    public synchronized int usedToday(long now) {
        long gross = grossToday(now);
        return (int) Math.max(0, gross - (state.controls().resetDay() == Math.floorDiv(now, DAY)
                ? state.controls().callBase() : 0));
    }

    public synchronized Controls controls() { return state.controls(); }

    public synchronized boolean hasPendingAutomation(long now) throws IOException {
        return state.requests().values().stream().anyMatch(r -> r.status() == Status.RESERVED)
                || pendingReplies.values().stream().anyMatch(expiry -> expiry > now)
                || groupEvents.hasPending();
    }

    public synchronized long grossToday(long now) {
        return Math.floorDiv(now, DAY) > state.day() ? 0 : state.used();
    }

    private static Controls changeUnlimited(Controls c, boolean on) {
        return new Controls(on, c.groupMinutes(), c.privateMinutes(), c.spaceMinutes(), c.resetDay(),
                Math.addExact(c.generation(), 1), c.callBase(), c.eventBase(), c.rhythm(),
                c.savedGroup(), c.savedPrivate(), c.savedSpace(), c.hasSavedCustom());
    }

    private void commitControls(Controls c) throws IOException {
        Snapshot s = state;
        commit(new Snapshot(s.schema(), s.world(), s.restrictions(), s.requests(), s.personas(), s.lastOuting(),
                s.outings(), s.lastLifeFacts(), s.preferences(), s.lastStorageNotice(), s.day(), s.used(), c));
    }

    public static int effectiveWorldGroupMinutes(Controls controls, Activity activity) {
        if (controls.groupMinutes() != 0 || controls.rhythm() != null) return controls.groupMinutes();
        return switch (activity) { case OFF -> 0; case QUIET -> 60; case DAILY -> 30; case ACTIVE -> 15; };
    }

    private static Activity rhythmActivity(Rhythm mode) {
        return switch (mode) {
            case SAVE -> Activity.QUIET; case DAILY -> Activity.DAILY; case ACTIVE -> Activity.ACTIVE;
            case CUSTOM -> throw new IllegalArgumentException("Expected preset");
        };
    }

    private void commitRhythm(WorldPolicy world, Controls controls) throws IOException {
        Snapshot s = state;
        if (s.world().equals(world) && s.controls().equals(controls)) return;
        commit(new Snapshot(s.schema(), world, s.restrictions(), s.requests(), s.personas(), s.lastOuting(),
                s.outings(), s.lastLifeFacts(), s.preferences(), s.lastStorageNotice(), s.day(), s.used(), controls));
        if (s.world().activity() != world.activity())
            for (Channel channel : Channel.values()) worldRevisions.merge(channel, 1L, Long::sum);
    }

    public synchronized boolean setUnifiedRhythm(Rhythm mode) throws IOException {
        Objects.requireNonNull(mode);
        Activity activity = rhythmActivity(mode);
        if (state.world().activity() == Activity.OFF) return false;
        Controls c = state.controls();
        boolean changed = c.rhythm() != mode || c.groupMinutes() != mode.groupMinutes
                || c.privateMinutes() != mode.privateMinutes || c.spaceMinutes() != mode.spaceMinutes;
        Controls next = changed ? new Controls(c.unlimited(), mode.groupMinutes, mode.privateMinutes, mode.spaceMinutes,
                c.resetDay(), Math.addExact(c.generation(), 1), c.callBase(), c.eventBase(), mode,
                c.savedGroup(), c.savedPrivate(), c.savedSpace(), c.hasSavedCustom()) : c;
        commitRhythm(state.world().withActivity(activity), next);
        return true;
    }

    public synchronized boolean raiseGroupRhythm(int minutes, Rhythm presetOrCustom) throws IOException {
        Objects.requireNonNull(presetOrCustom);
        if (minutes < 5 || minutes > 240 || (presetOrCustom != Rhythm.CUSTOM && minutes != presetOrCustom.groupMinutes))
            throw new IllegalArgumentException("Invalid group rhythm");
        WorldPolicy world = state.world(); Controls c = state.controls();
        if (world.budgetPaused() || world.activity() == Activity.OFF) return false;
        int current = effectiveWorldGroupMinutes(c, world.activity());
        if (current == 0 || current <= minutes) return false;
        Activity required = presetOrCustom == Rhythm.CUSTOM
                ? (minutes <= 15 ? Activity.ACTIVE : minutes <= 30 ? Activity.DAILY : Activity.QUIET)
                : rhythmActivity(presetOrCustom);
        Activity activity = world.activity().ordinal() >= required.ordinal() ? world.activity() : required;
        Rhythm mode = presetOrCustom;
        int group = minutes, dm = c.privateMinutes(), space = c.spaceMinutes();
        if (c.rhythm() != Rhythm.CUSTOM && presetOrCustom != Rhythm.CUSTOM) {
            mode = switch (activity) { case QUIET -> Rhythm.SAVE; case DAILY -> Rhythm.DAILY; case ACTIVE -> Rhythm.ACTIVE;
                case OFF -> throw new IllegalStateException("Unexpected off activity"); };
            group = Math.min(minutes, mode.groupMinutes);
            dm = c.privateMinutes() == 0 ? mode.privateMinutes : Math.min(c.privateMinutes(), mode.privateMinutes);
            space = c.spaceMinutes() == 0 ? mode.spaceMinutes : Math.min(c.spaceMinutes(), mode.spaceMinutes);
            if (group != mode.groupMinutes || dm != mode.privateMinutes || space != mode.spaceMinutes) mode = Rhythm.CUSTOM;
        } else mode = Rhythm.CUSTOM;
        Controls next = new Controls(c.unlimited(), group, dm, space, c.resetDay(), Math.addExact(c.generation(), 1),
                c.callBase(), c.eventBase(), mode, c.savedGroup(), c.savedPrivate(), c.savedSpace(), c.hasSavedCustom());
        commitRhythm(world.withActivity(activity), next);
        return true;
    }

    public synchronized void setIntervals(int group, int dm, int space) throws IOException {
        setRhythm(Rhythm.CUSTOM, group, dm, space);
    }

    public synchronized void setRhythm(Rhythm mode, int group, int dm, int space) throws IOException {
        Objects.requireNonNull(mode);
        if (mode == Rhythm.CUSTOM) {
            if (!validInterval(group) || !validInterval(dm) || !validInterval(space))
                throw new IllegalArgumentException("Invalid interval");
        } else {
            if (group != 0 || dm != 0 || space != 0) throw new IllegalArgumentException("Preset takes no intervals");
            group = mode.groupMinutes;
            dm = mode.privateMinutes;
            space = mode.spaceMinutes;
        }
        Controls c = controls();
        int sg = mode == Rhythm.CUSTOM ? group : c.savedGroup();
        int sd = mode == Rhythm.CUSTOM ? dm : c.savedPrivate();
        int ss = mode == Rhythm.CUSTOM ? space : c.savedSpace();
        boolean saved = mode == Rhythm.CUSTOM || c.hasSavedCustom();
        if (c.rhythm() == mode && c.groupMinutes() == group && c.privateMinutes() == dm
                && c.spaceMinutes() == space && c.savedGroup() == sg && c.savedPrivate() == sd
                && c.savedSpace() == ss && c.hasSavedCustom() == saved) return;
        commitControls(new Controls(c.unlimited(), group, dm, space, c.resetDay(), Math.addExact(c.generation(), 1),
                c.callBase(), c.eventBase(), mode, sg, sd, ss, saved));
    }

    public synchronized boolean unlimitedAutomation(boolean on) throws IOException {
        Controls c = controls();
        if (c.unlimited() == on) return false;
        if (on && (state.world().budgetPaused() || state.world().dailyLimit() <= 0
                || groupEvents.balance(System.currentTimeMillis()).limit() <= 0)) return false;
        commitControls(changeUnlimited(c, on));
        return true;
    }

    public synchronized boolean resetToday(long now) throws IOException {
        synchronized (groupEvents) {
            long day = Math.floorDiv(now, DAY);
            if (day < state.day() || !budgetEnabled() || state.world().dailyLimit() <= 0
                    || pendingReplies(now) != 0 || state.requests().values().stream().anyMatch(r -> r.status() == Status.RESERVED)
                    || !groupEvents.resetEligible()) return false;
            Controls c = controls();
            long calls = grossToday(now), events = groupEvents.grossUsed(now);
            if (c.resetDay() == day && c.callBase() == calls && c.eventBase() == events) return false;
            commitControls(new Controls(c.unlimited(), c.groupMinutes(), c.privateMinutes(), c.spaceMinutes(), day,
                    Math.addExact(c.generation(), 1), calls, events, c.rhythm(),
                    c.savedGroup(), c.savedPrivate(), c.savedSpace(), c.hasSavedCustom()));
            return true;
        }
    }

    public synchronized boolean budgetEnabled() {
        return !state.world().budgetPaused() && state.world().hasBudget();
    }

    // In-flight director decisions need a matching reply. Never persist or bill these holds.
    private final java.util.Map<UUID, Long> pendingReplies = new java.util.HashMap<>();

    private int pendingReplies(long now) {
        pendingReplies.values().removeIf(expiry -> expiry <= now);
        return pendingReplies.size();
    }

    synchronized boolean canJudge(long now, boolean opening) {
        return budgetEnabled() && ((world().unlimited() || state.controls().unlimited()) ||
                com.huhutalk.common.chat.PaceProfile.canJudge((long)usedToday(now)+pendingReplies(now),
                        world().dailyLimit(),opening));
    }

    synchronized void holdReply(UUID root, long now) {
        pendingReplies.put(root, Math.min((Math.floorDiv(now,DAY)+1)*DAY, now+90_000L));
    }

    synchronized void releaseReply(UUID root) { pendingReplies.remove(root); }

    public synchronized boolean hasBudgetForNewRequest(long now) {
        return budgetEnabled() && ((state.world().unlimited() || state.controls().unlimited()) || (long)usedToday(now)+pendingReplies(now) < state.world().dailyLimit());
    }

    public synchronized int remainingAutomatic(long now) {
        if (!budgetEnabled()) return 0;
        if (state.world().unlimited() || state.controls().unlimited()) return Integer.MAX_VALUE;
        return (int) Math.max(0L, (long) state.world().dailyLimit() - usedToday(now) - pendingReplies(now));
    }

    synchronized Reservation reservePrivateSelection(Scope scope, UUID event, long now) throws IOException {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(event);
        Stage stage = Stage.PRIVATE_SELECTION;
        if (!effective(scope).allows(stage)) return new Reservation(Admission.DISABLED, null);
        UUID id = requestId(stage, event.toString(), 1);
        if (state.requests().containsKey(id)) return new Reservation(Admission.DUPLICATE, null);
        if (remainingAutomatic(now) < 2) return new Reservation(Admission.LIMIT, null);
        Reservation reservation = reserve(scope, stage, event.toString(), now, event.toString(), 1, null,
                lifeDispatch(true), id);
        if (reservation.admission() == Admission.RESERVED) holdReply(event, now);
        return reservation;
    }

    synchronized boolean takePrivateHold(UUID event, long now) {
        pendingReplies(now);
        if (!pendingReplies.containsKey(event)) return false;
        releaseReply(event);
        return true;
    }

    synchronized List<Request> privateHistory(UUID owner, long since) {
        Objects.requireNonNull(owner);
        return state.requests().values().stream()
                .filter(request -> request.scope() != null && request.scope().owner().equals(owner)
                        && request.startedAt() >= since && !released(request))
                .filter(request -> switch (request.stage()) {
                    case LIFE_FACTS, PRIVATE_SELECTION, WORLD_EVENT, STORAGE_NOTICE, TASK_REPORT, AGREEMENT_PROGRESS -> true;
                    default -> false;
                }).sorted(java.util.Comparator.comparingLong(Request::startedAt)).toList();
    }

    public synchronized OptionalLong lastSpaceAttempt(UUID owner) {
        Objects.requireNonNull(owner);
        return state.requests().values().stream()
                .filter(request -> isSpacePostStage(request.stage()) && request.scope().owner().equals(owner)
                        && !released(request))
                .mapToLong(Request::startedAt).max();
    }

    /** Selection scope is the first verified eligible candidate; callers verify all candidates share owner and source. */
    public synchronized Reservation reserveSpacePost(Scope scope, Stage stage, UUID event, long now) throws IOException {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(event);
        if (!isSpacePostStage(stage) || !effective(scope).allows(stage)) return new Reservation(Admission.DISABLED, null);
        UUID id = requestId(stage, event.toString(), 1);
        if (state.requests().containsKey(id)) return new Reservation(Admission.DUPLICATE, null);
        if (remainingAutomatic(now) < (stage == Stage.SPACE_SELECTION ? 2 : 1)) return new Reservation(Admission.LIMIT, null);
        Reservation reservation = reserve(scope, stage, event.toString(), now, event.toString(), 1, null,
                new Dispatch(DispatchState.NOT_ATTEMPTED, null, null, null), id);
        if (stage == Stage.SPACE_SELECTION && reservation.admission() == Admission.RESERVED) holdReply(event, now);
        return reservation;
    }

    /** Transfer the selection's temporary creation hold into a durable creation reservation. */
    public synchronized Reservation reserveSpaceCreationAfterSelection(Scope scope, UUID event, long now) throws IOException {
        pendingReplies(now);
        if (!pendingReplies.containsKey(event)) return new Reservation(Admission.LIMIT, null);
        releaseReply(event);
        return reserveSpacePost(scope, Stage.SPACE_CREATION, event, now);
    }

    public synchronized void releaseSpaceSelectionHold(UUID event) { releaseReply(event); }

    public synchronized boolean beginSpacePostDispatch(Request original, OutingPermission permission, long now,
                                                        String provider, String model) throws IOException {
        return isSpacePostStage(original.stage()) && unattempted(original) && currentLifeDay(original, now)
                && canDeliverRequest(original, now) && canDeliver(original.scope(), Channel.SPACE_POST, permission)
                && beginDispatch(original, dispatchLabel(provider), dispatchLabel(model));
    }

    public synchronized boolean canDeliverSpacePost(Request original, OutingPermission permission, long now) {
        if (!isSpacePostStage(original.stage()) || !unattempted(original)) return false;
        Request current = currentReceipt(original);
        return current != null && current.dispatch() != null
                && (current.dispatch().state() == DispatchState.UNKNOWN || current.dispatch().state() == DispatchState.RESPONDED)
                && currentLifeDay(current, now) && canDeliverRequest(current, now)
                && canDeliver(current.scope(), Channel.SPACE_POST, permission);
    }

    public synchronized void observeSpacePostResponse(Request original, int status, Usage usage) throws IOException {
        if (!isSpacePostStage(original.stage()) || !unattempted(original)) return;
        Request current = currentReceipt(original);
        if (current != null) observeResponse(current, status, usage);
    }

    public synchronized boolean releaseKnownUnsentSpacePost(Request original) throws IOException {
        if (!isSpacePostStage(original.stage()) || !unattempted(original) || original.status() != Status.RESERVED) return false;
        Request current = currentReceipt(original);
        if (current == null || current.status() != Status.RESERVED || !unattempted(current)) return false;
        settle(current.id(), Status.UNKNOWN, "not_dispatched", null, null);
        return true;
    }

    private static boolean isSpacePostStage(Stage stage) {
        return stage == Stage.SPACE_SELECTION || stage == Stage.SPACE_CREATION;
    }

    /** Counts daily stage records. GROUP_REMINDER records are local claims, including interrupted claims. */
    public synchronized long usedToday(Stage stage, long now) {
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        return state.requests().values().stream()
                .filter(request -> request.day() == day && request.stage() == stage && !released(request)).count();
    }

    public synchronized void setWorld(WorldPolicy world) throws IOException {
        WorldPolicy previous = state.world();
        Controls nextControls = state.controls();
        if (nextControls.unlimited() && (previous.dailyLimit() != world.dailyLimit()
                || previous.unlimited() != world.unlimited())) {
            throw new IllegalStateException("Restore world limits before editing them");
        }
        if (previous.activity() != Activity.OFF && world.activity() != Activity.OFF
                && previous.activity() != world.activity() && nextControls.rhythm() != null) {
            Rhythm mode = switch (world.activity()) {
                case QUIET -> Rhythm.SAVE;
                case DAILY -> Rhythm.DAILY;
                case ACTIVE -> Rhythm.ACTIVE;
                case OFF -> throw new IllegalStateException("Unexpected off activity");
            };
            Controls c = nextControls;
            nextControls = new Controls(c.unlimited(), mode.groupMinutes, mode.privateMinutes, mode.spaceMinutes,
                    c.resetDay(), Math.addExact(c.generation(), 1), c.callBase(), c.eventBase(), mode,
                    c.savedGroup(), c.savedPrivate(), c.savedSpace(), c.hasSavedCustom());
        }
        if (previous.equals(world) && nextControls == state.controls()) return;
        commit(new Snapshot(SCHEMA, world, state.restrictions(), state.requests(), state.personas(),
                state.lastOuting(), state.outings(), state.lastLifeFacts(), state.preferences(), state.lastStorageNotice(), state.day(), state.used(), nextControls));
        boolean all = previous.activity() != world.activity() || previous.dailyLimit() != world.dailyLimit()
                || previous.unlimited() != world.unlimited() || previous.budgetPaused() != world.budgetPaused();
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

    public synchronized long preferenceRevision(Scope scope) {
        return preferenceRevisions.getOrDefault(Objects.requireNonNull(scope), 0L);
    }

    public synchronized void setPreferences(Scope scope, Preferences preferences) throws IOException {
        if (preferences(scope).equals(preferences)) return;
        Snapshot next = state.copy();
        if (preferences.equals(Preferences.DEFAULT)) next.preferences().remove(scope.key());
        else next.preferences().put(scope.key(), preferences);
        commit(next);
        preferenceRevisions.merge(scope, 1L, Long::sum);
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
        if (!rules.worldGreeting() || !effective.social() || !budgetEnabled()) return false;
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
        return reservePersona(scope, fingerprint, now, false);
    }

    synchronized Reservation reservePersona(Scope scope, String fingerprint, long now, boolean tracked)
            throws IOException {
        if (!effective(scope).allows(Stage.PERSONA)) return new Reservation(Admission.DISABLED, null);
        String key = personaKey(scope, fingerprint);
        var previous = state.personas().get(key);
        if (!personaDue(scope, fingerprint, now)) {
            Admission reason = previous.persona() != null ? Admission.DUPLICATE : Admission.COOLDOWN;
            return new Reservation(reason, null);
        }
        return reserve(scope, Stage.PERSONA, fingerprint, now, key, previous == null ? 1 : previous.count() + 1,
                null, lifeDispatch(tracked));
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
        return lifeFactsAdmission(scope, batch, now, false);
    }

    synchronized Admission lifeFactsAdmission(Scope scope, UUID batch, long now, boolean spaceEligible) {
        String key = scope.key() + "/" + Objects.requireNonNull(batch);
        if (state.requests().containsKey(requestId(Stage.LIFE_FACTS, key, 1))) return Admission.DUPLICATE;
        if (!effective(scope).allows(Stage.LIFE_FACTS)) return Admission.DISABLED;
        if (!hasBudgetForNewRequest(now)) return Admission.LIMIT;
        Long previous = state.lastLifeFacts().get(scope.key());
        if (previous != null && now - previous < (spaceEligible && effective(scope).spacePost()
                && ((state.world().unlimited() || state.controls().unlimited()) || (long) usedToday(now) + pendingReplies(now)
                < com.huhutalk.common.chat.PaceProfile.target(state.world().dailyLimit()))
                ? LifeSharingSchedule.interval(state.world().activity(), scope, previous)
                : privateLifeInterval(scope))) return Admission.COOLDOWN;
        return Admission.RESERVED;
    }

    private long privateLifeInterval(Scope scope) {
        Preferences preference = preferences(scope);
        Activity activity = state.world().activity();
        if (activity != Activity.OFF && effective(scope).privateChat() && state.controls().privateMinutes() > 0)
            return Duration.ofMinutes(state.controls().privateMinutes()).toMillis();
        if (!effective(scope).privateChat() || preference.outlet() != -1 || activity == Activity.OFF) {
            return activity.outingInterval;
        }
        int minutes = switch (activity) {
            case QUIET -> new int[]{240, 180, 140}[preference.sharing() + 1];
            case DAILY -> new int[]{180, 110, 70}[preference.sharing() + 1];
            case ACTIVE -> new int[]{120, 80, 45}[preference.sharing() + 1];
            case OFF -> 0;
        };
        return Duration.ofMinutes(minutes).toMillis();
    }

    synchronized Reservation reserveLifeFacts(Scope scope, UUID batch, long now) throws IOException {
        return reserveLifeFacts(scope, batch, now, false);
    }

    synchronized Reservation reserveLifeFacts(Scope scope, UUID batch, long now, boolean tracked)
            throws IOException {
        return reserveLifeFacts(scope, batch, now, tracked, false);
    }

    synchronized Reservation reserveLifeFacts(Scope scope, UUID batch, long now, boolean tracked,
                                              boolean spaceEligible) throws IOException {
        Admission admission = lifeFactsAdmission(scope, batch, now, spaceEligible);
        return admission == Admission.RESERVED
                ? reserve(scope, Stage.LIFE_FACTS, batch.toString(), now, scope.key() + "/" + batch, 1, null, lifeDispatch(tracked))
                : new Reservation(admission, null);
    }

    synchronized int storageNoticeAttempt(Scope scope, UUID todo, long now) {
        if (!effective(scope).allows(Stage.STORAGE_NOTICE) || !hasBudgetForNewRequest(now)) {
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
        return reserveStorageNotice(scope, todo, now, false);
    }

    synchronized Reservation reserveStorageNotice(Scope scope, UUID todo, long now, boolean tracked)
            throws IOException {
        int attempt = storageNoticeAttempt(scope, todo, now);
        if (attempt == 0) return new Reservation(Admission.COOLDOWN, null);
        return reserve(scope, Stage.STORAGE_NOTICE, todo.toString(), now, scope.key() + "/" + todo, attempt,
                null, lifeDispatch(tracked));
    }

    synchronized Reservation reserveAgreementProgress(Scope scope, UUID agreement, UUID milestone,
                                                       String input, long now, boolean tracked) throws IOException {
        String reference = agreement + "/" + milestone;
        UUID id = requestId(Stage.AGREEMENT_PROGRESS, scope.key() + "/" + reference, 1);
        if (state.requests().containsKey(id)) return new Reservation(Admission.DUPLICATE, null);
        if (!effective(scope).allows(Stage.AGREEMENT_PROGRESS)) return new Reservation(Admission.DISABLED, null);
        int used = (int) grossToday(now);
        if (!hasBudgetForNewRequest(now)) return new Reservation(Admission.LIMIT, null);
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        var request = new Request(id, scope, Stage.AGREEMENT_PROGRESS, reference, day, now, Status.RESERVED,
                "reserved", null, null, new LifeResult(null, null, null, null, null, null, input),
                lifeDispatch(tracked));
        Snapshot next = state.copy();
        next.requests().replaceAll((key, previous) -> supersededAgreement(previous, scope, agreement)
                ? new Request(previous.id(), previous.scope(), previous.stage(), previous.reference(),
                        previous.day(), previous.startedAt(), previous.status(), previous.result(),
                        previous.usage(), null, null, previous.dispatch())
                : previous);
        next.requests().put(id, request);
        commit(new Snapshot(SCHEMA, next.world(), next.restrictions(), next.requests(), next.personas(),
                next.lastOuting(), next.outings(), next.lastLifeFacts(), next.preferences(), next.lastStorageNotice(),
                day, used + 1, next.controls()));
        return new Reservation(Admission.RESERVED, request);
    }

    synchronized Reservation reserveWorldEvent(Scope scope, UUID fact, long now, LifeResult input,
                                               boolean tracked) throws IOException {
        String key = scope.owner() + "/" + fact;
        if (state.requests().containsKey(requestId(Stage.WORLD_EVENT, key, 1))) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        if (!effective(scope).social() || !ownerRestrictions(scope.owner()).worldGreeting()) {
            return new Reservation(Admission.DISABLED, null);
        }
        if (recentGroupContact(scope.owner(), now)) return new Reservation(Admission.COOLDOWN, null);
        boolean coolingDown = state.requests().values().stream()
                .anyMatch(request -> request.stage() == Stage.WORLD_EVENT && request.scope().owner().equals(scope.owner())
                        && now - request.startedAt() < WORLD_EVENT_COOLDOWN);
        if (coolingDown) return new Reservation(Admission.COOLDOWN, null);
        return reserve(scope, Stage.WORLD_EVENT, fact.toString(), now, key, 1, input, tracked ? new Dispatch(DispatchState.NOT_ATTEMPTED, null, null, null) : null);
    }

    synchronized Reservation reserveTaskReport(Scope scope, UUID event, String input, long now) throws IOException {
        if (!effective(scope).allows(Stage.TASK_REPORT)) return new Reservation(Admission.DISABLED, null);
        String key = scope.key() + "/" + event;
        if (state.requests().containsKey(requestId(Stage.TASK_REPORT, key, 1))) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        if (!hasBudgetForNewRequest(now)) return new Reservation(Admission.LIMIT, null);
        boolean coolingDown = state.requests().values().stream().anyMatch(request -> request.stage() == Stage.TASK_REPORT
                && request.scope().equals(scope) && now - request.startedAt() < 20_000);
        if (coolingDown) return new Reservation(Admission.COOLDOWN, null);
        return reserve(scope, Stage.TASK_REPORT, event.toString(), now, key, 1,
                new LifeResult(null, null, null, null, null, null, input),
                new Dispatch(DispatchState.NOT_ATTEMPTED, null, null, null));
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
        return hasBudgetForNewRequest(now) ? Admission.RESERVED : Admission.LIMIT;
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
        return reserveSpaceInteraction(scope, stage, event, attempt, now, false);
    }

    public synchronized Reservation reserveSpaceInteraction(Scope scope, Stage stage, UUID event, int attempt,
                                                             long now, boolean tracked) throws IOException {
        var admission = spaceInteractionAdmission(scope, stage, event, attempt, now);
        return admission == Admission.RESERVED
                ? reserve(scope, stage, event.toString(), now, scope.key() + "/" + event, attempt, null,
                        tracked ? new Dispatch(DispatchState.NOT_ATTEMPTED, null, null, null) : null)
                : new Reservation(admission, null);
    }

    synchronized boolean groupReminderDelivered(UUID recipient, UUID group, long sequence) {
        return receipt(groupReminderId(recipient, group, sequence))
                .filter(request -> request.status() == Status.SUCCEEDED).isPresent();
    }

    private static UUID groupReminderId(UUID recipient, UUID group, long sequence) {
        return requestId(Stage.GROUP_REMINDER, recipient + "/" + group + "/" + sequence, 1);
    }

    synchronized Reservation reserveGroupReminder(Scope speaker, UUID recipient, UUID group, long sequence,
                                                  long now, long cooldown) throws IOException {
        String key = recipient + "/" + group + "/" + sequence;
        UUID id = groupReminderId(recipient, group, sequence);
        if (state.requests().containsKey(id)) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        if (!allowsGroupReminder(speaker, recipient)) {
            return new Reservation(Admission.DISABLED, null);
        }
        if (recentWorldContact(recipient, now)) return new Reservation(Admission.COOLDOWN, null);
        boolean coolingDown = state.requests().values().stream().anyMatch(request ->
                request.stage() == Stage.GROUP_REMINDER && now - request.startedAt() < cooldown
                        && (request.reference().startsWith(recipient + "/")
                        || request.scope().maidId().equals(speaker.maidId())));
        if (coolingDown) return new Reservation(Admission.COOLDOWN, null);
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        var request = new Request(id, speaker, Stage.GROUP_REMINDER, key, day, now, Status.RESERVED,
                "reserved", null, null, null);
        Snapshot next = state.copy();
        next.requests().put(id, request);
        commit(next);
        return new Reservation(Admission.RESERVED, request);
    }

    private boolean allowsGroupReminder(Scope speaker, UUID recipient) {
        return ownerRestrictions(recipient).groupReminder() && effectiveOwner(recipient).social()
                && effective(speaker).social();
    }

    private boolean recentGroupContact(UUID recipient, long now) {
        String recipientKey = recipient + "/";
        return state.requests().values().stream().anyMatch(request -> request.stage() == Stage.GROUP_REMINDER
                && request.reference().startsWith(recipientKey) && blocksOtherContact(request, now));
    }

    private boolean recentWorldContact(UUID recipient, long now) {
        return state.requests().values().stream().anyMatch(request -> request.stage() == Stage.WORLD_EVENT
                && request.scope().owner().equals(recipient) && blocksOtherContact(request, now)
                && (request.status() != Status.SUCCEEDED || "delivered".equals(request.result())));
    }

    private static boolean blocksOtherContact(Request request, long now) {
        return !released(request) && request.status() != Status.FAILED
                && (request.status() == Status.RESERVED || now - request.startedAt() < WORLD_EVENT_COOLDOWN);
    }

    synchronized boolean groupCoolingDown(Scope scope, long now, long cooldown) {
        return groupCoolingDown(scope, now, cooldown, null);
    }

    public synchronized boolean groupCoolingDown(Scope scope, long now, long cooldown, UUID ownOperation) {
        return state.requests().values().stream().anyMatch(request -> request.stage().group()
                && !(request.stage().groupModel() && released(request))
                && !(request.status() == Status.RESERVED && request.id().equals(ownOperation))
                && request.scope().maidId().equals(scope.maidId())
                && (request.status() == Status.RESERVED || (cooldown > 0 && now - request.startedAt() < cooldown)));
    }

    synchronized boolean groupOpeningCoolingDown(long now, long cooldown) {
        return state.requests().values().stream().anyMatch(request -> request.stage() == Stage.GROUP_OPENING
                && !released(request)
                && now - request.startedAt() < cooldown);
    }

    synchronized Reservation reserveVideoReply(Scope scope, Stage stage, UUID group, UUID turn, long now)
            throws IOException {
        return reserveVideoReply(scope, stage, group, turn, now, null);
    }

    synchronized Reservation reserveVideoReply(Scope scope, Stage stage, UUID group, UUID turn, long now,
                                               UUID paymentOperation) throws IOException {
        if (stage != Stage.GROUP_AUTONOMOUS_REPLY) return reserveGroup(scope, stage, group, turn, now);
        if (!effective(scope).allows(stage)) return new Reservation(Admission.DISABLED, null);
        String key = group + "/" + turn;
        UUID id = paymentOperation == null ? requestId(stage, key, 1) : paymentOperation;
        Request legacy = state.requests().get(requestId(stage, turn.toString(), 1));
        if (state.requests().containsKey(id)
                || legacy != null && group.toString().equals(legacy.reference())
                || state.requests().values().stream().anyMatch(row -> row.stage() == stage && key.equals(row.reference()))) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        return reserve(scope, stage, key, now, key, 1, null,
                new Dispatch(DispatchState.NOT_ATTEMPTED, null, null, null), id);
    }

    synchronized boolean canUseVideoReply(Request original, long now) {
        if (original.dispatch() == null) return canDeliverRequest(original, now);
        Request current = currentReceipt(original);
        return original.stage() == Stage.GROUP_AUTONOMOUS_REPLY && current != null && !released(current)
                && currentLifeDay(current, now) && canDeliverRequest(current, now);
    }

    synchronized boolean canDeliverVideoReply(Request original, long now) {
        if (original.dispatch() == null) return canDeliverRequest(original, now);
        Request current = currentReceipt(original);
        return current != null && !unattempted(current) && !released(current) && canUseVideoReply(original, now);
    }

    synchronized boolean beginVideoReply(Request original, long now, String provider, String model) throws IOException {
        return original.stage() == Stage.GROUP_AUTONOMOUS_REPLY && unattempted(original)
                && canDeliverRequest(original, now) && currentLifeDay(original, now)
                && beginDispatch(original, dispatchLabel(provider), dispatchLabel(model));
    }

    synchronized void observeVideoReply(Request original, int status, Usage usage) throws IOException {
        if (original.stage() != Stage.GROUP_AUTONOMOUS_REPLY || !unattempted(original)) return;
        Request current = currentReceipt(original);
        if (current != null) observeResponse(current, status, usage);
    }

    public synchronized Reservation reserveGroupModel(Scope scope, Stage stage, UUID group, UUID turn,
                                                      UUID operation, long now) throws IOException {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(group);
        Objects.requireNonNull(turn);
        if (stage != Stage.GROUP_OPENING && stage != Stage.GROUP_AUTONOMOUS_REPLY) {
            throw new IllegalArgumentException("Selected group model stage required");
        }
        if (!effective(scope).allows(stage)) return new Reservation(Admission.DISABLED, null);
        Request legacy = state.requests().get(requestId(stage, turn.toString(), 1));
        if (legacy != null && legacy.stage() == stage && group.toString().equals(legacy.reference())) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        return reserveGroupModel(scope, null, stage, group + "/" + turn, operation, now);
    }

    public synchronized Reservation reserveGroupModel(GroupScope scope, Stage stage, UUID turn,
                                                      UUID operation, long now) throws IOException {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(turn);
        if (!stage.groupOnly() || (stage == Stage.GROUP_SUMMARY && scope.callId() != null)) {
            throw new IllegalArgumentException("Group judgment or text summary required");
        }
        if (state.world().activity() == Activity.OFF) return new Reservation(Admission.DISABLED, null);
        return reserveGroupModel(null, scope, stage, scope.groupId() + "/" + turn, operation, now);
    }

    private Reservation reserveGroupModel(Scope scope, GroupScope groupScope, Stage stage, String reference,
                                          UUID operation, long now) throws IOException {
        Objects.requireNonNull(operation);
        if (state.requests().containsKey(operation) || state.requests().values().stream().anyMatch(row ->
                row.stage() == stage && !released(row) && reference.equals(row.reference())
                        && Objects.equals(groupScope, row.groupScope()))) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        return reserve(scope, stage, reference, now, reference, 1, null,
                new Dispatch(DispatchState.NOT_ATTEMPTED, null, null, null), operation, groupScope);
    }

    public synchronized boolean canUseGroupModel(Request original, long now) {
        if (!original.stage().groupModel() || !unattempted(original) || original.status() != Status.RESERVED) {
            return false;
        }
        Request current = currentReceipt(original);
        return current != null && !released(current) && currentLifeDay(current, now)
                && canDeliverRequest(current, now);
    }

    public synchronized boolean beginGroupModelDispatch(Request original, long now, String provider, String model)
            throws IOException {
        return canUseGroupModel(original, now) && unattempted(state.requests().get(original.id()))
                && beginDispatch(original, dispatchLabel(provider), dispatchLabel(model));
    }

    public synchronized boolean canDeliverGroupModel(Request original, long now) {
        return canUseGroupModel(original, now) && !unattempted(state.requests().get(original.id()));
    }

    public synchronized void observeGroupModelResponse(Request original, int status, Usage usage) throws IOException {
        if (!original.stage().groupModel() || !unattempted(original) || original.status() != Status.RESERVED) return;
        Request current = currentReceipt(original);
        if (current != null) observeResponse(current, status, usage);
    }

    public synchronized boolean releaseKnownUnsentGroupModel(Request original) throws IOException {
        if (!original.stage().groupModel() || !unattempted(original) || original.status() != Status.RESERVED) {
            return false;
        }
        Request current = currentReceipt(original);
        if (current == null || current.status() != Status.RESERVED || !unattempted(current)) return false;
        settle(current.id(), Status.UNKNOWN, "not_dispatched", null, null);
        return true;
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
        return reserve(scope, stage, reference, now, key, attempt, input, null);
    }

    private Reservation reserve(Scope scope, Stage stage, String reference, long now, String key, int attempt,
                                LifeResult input, Dispatch dispatch) throws IOException {
        return reserve(scope, stage, reference, now, key, attempt, input, dispatch,
                requestId(stage, key, attempt), null);
    }

    private Reservation reserve(Scope scope, Stage stage, String reference, long now, String key, int attempt,
                                LifeResult input, Dispatch dispatch, UUID id) throws IOException {
        return reserve(scope, stage, reference, now, key, attempt, input, dispatch, id, null);
    }

    private Reservation reserve(Scope scope, Stage stage, String reference, long now, String key, int attempt,
                                LifeResult input, Dispatch dispatch, UUID id, GroupScope groupScope) throws IOException {
        int used = (int) grossToday(now);
        if (!hasBudgetForNewRequest(now)) return new Reservation(Admission.LIMIT, null);
        long day = Math.max(state.day(), Math.floorDiv(now, DAY));
        var request = new Request(id, scope, stage, reference, day, now, Status.RESERVED, "reserved", null, null, input, dispatch, groupScope);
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
            case SPACE_COMMENT, SPACE_REPLY, GROUP_OPENING, GROUP_AUTONOMOUS_REPLY, WORLD_EVENT, GROUP_REMINDER,
                    TASK_REPORT, GROUP_JUDGMENT, GROUP_SUMMARY, GROUP_MINING, AUTONOMOUS_NARRATION, TEAM_PLANNER,
                    SPACE_SELECTION, SPACE_CREATION, PRIVATE_SELECTION -> {}
            case AGREEMENT_PROGRESS, REQUESTED_SPACE_REPLY, GROUP_PLAYER ->
                    throw new IllegalArgumentException("Use the dedicated reservation path");
        }
        commit(new Snapshot(SCHEMA, next.world(), next.restrictions(), next.requests(), next.personas(),
                next.lastOuting(), next.outings(), next.lastLifeFacts(), next.preferences(), next.lastStorageNotice(), day, used + 1, next.controls()));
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

    public synchronized Optional<Request> taskReportReceipt(Scope scope, UUID event) {
        return receipt(requestId(Stage.TASK_REPORT, scope.key() + "/" + event, 1));
    }

    synchronized boolean canDeliverLifeFacts(Request request, OutingPermission permission, long now) {
        return canDeliverRequest(request, now) && canDeliver(request.scope(), permission);
    }

    public synchronized boolean canDeliverRequest(Request request, long now) {
        return request.status() == Status.RESERVED
                && request.equals(state.requests().get(request.id()))
                && allowsRequest(request)
                && (request.stage() == Stage.GROUP_PLAYER || (budgetEnabled()
                && ((state.world().unlimited() || state.controls().unlimited()) || usedToday(now) <= state.world().dailyLimit())));
    }

    private static boolean supersededAgreement(Request previous, Scope scope, UUID agreement) {
        return previous.stage() == Stage.AGREEMENT_PROGRESS && previous.scope().maidId().equals(scope.maidId())
                && !previous.reference().startsWith(agreement + "/");
    }

    private boolean allowsRequest(Request request) {
        return request.groupScope() == null ? effective(request.scope()).allows(request.stage())
                : state.world().activity() != Activity.OFF;
    }

    /** Settlement never refunds calls. A duplicate callback cannot change a recorded result. */
    public synchronized boolean settle(UUID id, Status status, String result, Usage usage, SocialPersona persona)
            throws IOException {
        return settle(id, status, result, usage, persona, null);
    }

    synchronized boolean settleLifeFacts(Request request, Status status, String result, Usage usage, LifeResult lifeResult)
            throws IOException {
        Request current = currentReceipt(request);
        if (isLifeDispatch(request.stage()) && request.dispatch() != null && current == null) return false;
        if (request.stage() == Stage.AGREEMENT_PROGRESS) {
            if (current == null) return false;
            if (current.lifeResult() == null) lifeResult = null;
        }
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
        if (status == Status.SUCCEEDED && !allowsSettlement(request)) {
            status = Status.FAILED;
            outcome = "disabled";
            persona = null;
        }
        Snapshot next = state.copy();
        Request completed = releasedIfUnattempted(new Request(id, request.scope(), request.stage(),
                request.reference(), request.day(), request.startedAt(), status, outcome,
                request.usage() != null || ((isSpaceInteraction(request.stage()) || isSpacePostStage(request.stage()) || isLifeDispatch(request.stage())
                        || request.stage().groupModel() || request.stage() == Stage.GROUP_MINING) && request.dispatch() != null)
                        ? request.usage() : usage, null, lifeResult, request.dispatch(), request.groupScope()));
        next.requests().put(id, completed);
        if (released(completed) && completed.day() == next.day()) next = withUsed(next, next.used() - 1);
        if (persona != null && !released(completed)) {
            String key = personaKey(request.scope(), request.reference());
            PersonaAttempt attempt = next.personas().get(key);
            next.personas().put(key, new PersonaAttempt(attempt.count(), attempt.startedAt(), id, persona));
        }
        commit(next);
        return completed.status() == Status.SUCCEEDED;
    }

    private boolean allowsSettlement(Request request) {
        return switch (request.stage()) {
            case REQUESTED_SPACE_REPLY -> true;
            case GROUP_REMINDER -> allowsGroupReminder(request.scope(),
                    UUID.fromString(request.reference().substring(0, request.reference().indexOf('/'))));
            default -> allowsRequest(request)
                    && (request.stage() == Stage.GROUP_PLAYER || state.world().hasBudget());
        };
    }

    private static Dispatch lifeDispatch(boolean tracked) {
        return tracked ? new Dispatch(DispatchState.NOT_ATTEMPTED, null, null, null) : null;
    }

    private static boolean isLifeDispatch(Stage stage) {
        return stage == Stage.PERSONA || stage == Stage.LIFE_FACTS || stage == Stage.STORAGE_NOTICE || stage == Stage.AGREEMENT_PROGRESS || stage == Stage.PRIVATE_SELECTION;
    }

    synchronized boolean beginLifeDispatch(Request original, long now, String provider, String model)
            throws IOException {
        return isLifeDispatch(original.stage()) && unattempted(original)
                && currentLifeDay(original, now) && canDeliverRequest(original, now)
                && beginDispatch(original, dispatchLabel(provider), dispatchLabel(model));
    }

    private static String dispatchLabel(String value) {
        return value != null && value.length() <= 80 && value.matches("[A-Za-z0-9_.:@/-]+")
                && !value.contains("://") && !value.startsWith("/") ? value : "";
    }

    synchronized boolean canDeliverLifeDispatch(Request original, long now) {
        if (original.dispatch() == null) return canDeliverRequest(original, now);
        Request current = currentLifeDispatch(original);
        return current != null && currentLifeDay(current, now) && canDeliverRequest(current, now)
                && (current.stage() != Stage.AGREEMENT_PROGRESS || current.lifeResult() != null);
    }

    synchronized void observeLifeResponse(Request original, int httpStatus, Usage usage) throws IOException {
        Request current = currentLifeDispatch(original);
        if (current != null) observeResponse(current, httpStatus, usage);
    }

    private Request currentLifeDispatch(Request original) {
        if (!isLifeDispatch(original.stage()) || !unattempted(original)) return null;
        Request current = currentReceipt(original);
        return current != null && current.dispatch() != null
                && (current.dispatch().state() == DispatchState.UNKNOWN
                    || current.dispatch().state() == DispatchState.RESPONDED) ? current : null;
    }

    private boolean currentLifeDay(Request request, long now) {
        return request.day() == Math.max(state.day(), Math.floorDiv(now, DAY));
    }

    synchronized boolean beginWorldDispatch(Request reserved, long now, String provider, String model)
            throws IOException {
        if (!canDeliverRequest(reserved, now) || reserved.day() != Math.max(state.day(), Math.floorDiv(now, DAY))
                || !ownerRestrictions(reserved.scope().owner()).worldGreeting()
                || recentGroupContact(reserved.scope().owner(), now)
                || !unattempted(reserved)) return false;
        return beginDispatch(reserved, provider, model);
    }

    synchronized boolean beginTaskReportDispatch(Request reserved, OutingPermission permission, long now,
                                                 String provider, String model) throws IOException {
        if (reserved.stage() != Stage.TASK_REPORT || !unattempted(reserved)
                || reserved.day() != Math.floorDiv(now, DAY)
                || !canDeliverLifeFacts(reserved, permission, now)) return false;
        return beginDispatch(reserved, provider, model);
    }

    synchronized boolean canDeliverTaskReport(Request original, OutingPermission permission, long now) {
        Request current = currentTaskReport(original);
        return current != null && current.dispatch() != null
                && (current.dispatch().state() == DispatchState.UNKNOWN
                || current.dispatch().state() == DispatchState.RESPONDED)
                && canDeliverLifeFacts(current, permission, now);
    }

    synchronized void observeTaskReportResponse(Request original, int httpStatus, Usage usage) throws IOException {
        Request current = currentTaskReport(original);
        if (current != null) observeResponse(current, httpStatus, usage);
    }

    private Request currentTaskReport(Request original) {
        return original.stage() == Stage.TASK_REPORT ? currentReceipt(original) : null;
    }

    public synchronized boolean beginSpaceDispatch(Request original, OutingPermission permission, long now,
                                                   String provider, String model) throws IOException {
        return isSpaceInteraction(original.stage()) && unattempted(original)
                && canUseSpaceReservation(original, permission, now) && beginDispatch(original, provider, model);
    }

    public synchronized boolean canDeliverSpaceInteraction(Request original, OutingPermission permission, long now) {
        if (!isSpaceInteraction(original.stage())) return false;
        if (original.dispatch() == null) return canDeliverRequest(original, now)
                && canDeliver(original.scope(), Channel.SPACE_INTERACTION, permission);
        Request current = currentReceipt(original);
        return current != null && current.dispatch() != null
                && (current.dispatch().state() == DispatchState.UNKNOWN
                    || current.dispatch().state() == DispatchState.RESPONDED)
                && canUseSpaceReservation(current, permission, now);
    }

    private boolean canUseSpaceReservation(Request request, OutingPermission permission, long now) {
        return request.day() == Math.max(state.day(), Math.floorDiv(now, DAY))
                && canDeliverRequest(request, now)
                && canDeliver(request.scope(), Channel.SPACE_INTERACTION, permission);
    }

    public synchronized void observeSpaceResponse(Request original, int httpStatus, Usage usage) throws IOException {
        if (!isSpaceInteraction(original.stage()) || !unattempted(original)) return;
        Request current = currentReceipt(original);
        if (current != null) observeResponse(current, httpStatus, usage);
    }

    private static boolean isSpaceInteraction(Stage stage) {
        return stage == Stage.SPACE_COMMENT || stage == Stage.SPACE_REPLY;
    }

    public synchronized Reservation beginAutonomousNarration(Scope scope, long now, String provider, String model)
            throws IOException {
        Stage stage = Stage.AUTONOMOUS_NARRATION;
        if (!effective(scope).allows(stage)) return new Reservation(Admission.DISABLED, null);
        UUID operation = UUID.randomUUID();
        // Persist the hold and dispatch intent together at the send boundary.
        return reserve(scope, stage, operation.toString(), now, scope.key(), 1, null,
                new Dispatch(DispatchState.UNKNOWN, dispatchLabel(provider), dispatchLabel(model), null),
                operation, null);
    }

    public synchronized void observeAutonomousNarration(Request original, int status, Usage usage) throws IOException {
        Request current = currentReceipt(original);
        if (current != null && current.stage() == Stage.AUTONOMOUS_NARRATION) observeResponse(current, status, usage);
    }

    synchronized Reservation beginTeamPlan(Scope scope, UUID operation, String reference,
                                           long now, String provider, String model) throws IOException {
        Stage stage = Stage.TEAM_PLANNER;
        if (!effective(scope).allows(stage)) return new Reservation(Admission.DISABLED, null);
        if (state.requests().containsKey(operation)) return new Reservation(Admission.DUPLICATE, null);
        return reserve(scope, stage, reference, now, scope.key(), 1, null,
                new Dispatch(DispatchState.UNKNOWN, dispatchLabel(provider), dispatchLabel(model), null),
                operation, null);
    }

    public synchronized void observeTeamPlan(Request original, int status, Usage usage) throws IOException {
        Request current = currentReceipt(original);
        if (current != null && current.stage() == Stage.TEAM_PLANNER) observeResponse(current, status, usage);
    }

    synchronized Reservation reserveMining(Scope leader, String trigger, long now) throws IOException {
        if (!effective(leader).allows(Stage.GROUP_MINING)) return new Reservation(Admission.DISABLED, null);
        String key = leader.key() + "/" + trigger;
        if (state.requests().containsKey(requestId(Stage.GROUP_MINING, key, 1))) {
            return new Reservation(Admission.DUPLICATE, null);
        }
        return reserve(leader, Stage.GROUP_MINING, trigger, now, key, 1, null,
                new Dispatch(DispatchState.NOT_ATTEMPTED, null, null, null));
    }

    synchronized boolean canBeginMining(Request original, long now) {
        Request current = currentMining(original);
        return current != null && unattempted(current) && currentLifeDay(current, now)
                && canDeliverRequest(current, now);
    }

    synchronized boolean beginMining(Request original, long now, String provider, String model) throws IOException {
        return canBeginMining(original, now)
                && beginDispatch(original, dispatchLabel(provider), dispatchLabel(model));
    }

    synchronized boolean miningUnsent(Request original) {
        Request current = currentMining(original);
        return current != null && unattempted(current) && current.status() == Status.RESERVED;
    }

    synchronized boolean canDeliverMining(Request original, long now) {
        Request current = currentMining(original);
        return current != null && current.dispatch() != null && current.dispatch().state() == DispatchState.RESPONDED
                && current.dispatch().httpStatus() >= 200 && current.dispatch().httpStatus() < 300 && currentLifeDay(current, now)
                && canDeliverRequest(current, now);
    }

    synchronized void observeMining(Request original, int status, Usage usage) throws IOException {
        Request current = currentMining(original);
        if (current != null) observeResponse(current, status, usage);
    }

    synchronized void releaseMining(Request original) throws IOException {
        if (miningUnsent(original)) settle(original.id(), Status.UNKNOWN, "not_dispatched", null, null);
    }

    private Request currentMining(Request original) {
        return original.stage() == Stage.GROUP_MINING ? currentReceipt(original) : null;
    }

    private Request currentReceipt(Request original) {
        Request current = state.requests().get(original.id());
        return current != null && current.stage() == original.stage()
                && Objects.equals(current.scope(), original.scope())
                && Objects.equals(current.groupScope(), original.groupScope())
                && current.reference().equals(original.reference())
                && current.day() == original.day() && current.startedAt() == original.startedAt() ? current : null;
    }

    private boolean beginDispatch(Request reserved, String provider, String model) throws IOException {
        Snapshot next = state.copy();
        next.requests().put(reserved.id(), withDispatch(reserved,
                new Dispatch(DispatchState.UNKNOWN, provider, model, null), null));
        commit(next);
        return true;
    }

    synchronized void observeWorldResponse(UUID id, int httpStatus, Usage usage) throws IOException {
        Request request = state.requests().get(id);
        if (request != null && request.stage() == Stage.WORLD_EVENT) observeResponse(request, httpStatus, usage);
    }

    private void observeResponse(Request request, int httpStatus, Usage usage) throws IOException {
        if (request.dispatch() == null) return;
        UUID id = request.id();
        Dispatch dispatch = request.dispatch();
        if (dispatch.state() != DispatchState.UNKNOWN
                && (dispatch.state() != DispatchState.RESPONDED || dispatch.httpStatus() != httpStatus
                || request.usage() != null || usage == null)) return;
        Snapshot next = state.copy();
        next.requests().put(id, withDispatch(request,
                new Dispatch(DispatchState.RESPONDED, dispatch.provider(), dispatch.model(), httpStatus), usage));
        commit(next);
    }

    private static boolean unattempted(Request request) {
        return request.dispatch() != null && request.dispatch().state() == DispatchState.NOT_ATTEMPTED;
    }

    private static boolean released(Request request) {
        return request.dispatch() != null && request.dispatch().state() == DispatchState.RELEASED;
    }

    private static Request releasedIfUnattempted(Request request) {
        if (!unattempted(request)) return request;
        if (isLifeDispatch(request.stage())) {
            request = new Request(request.id(), request.scope(), request.stage(), request.reference(),
                    request.day(), request.startedAt(), Status.UNKNOWN, "not_dispatched",
                    null, null, null, request.dispatch());
        } else if (request.stage() == Stage.TASK_REPORT || request.stage() == Stage.GROUP_MINING || request.stage() == Stage.GROUP_AUTONOMOUS_REPLY
                || isSpaceInteraction(request.stage()) || isSpacePostStage(request.stage())) {
            request = finished(request, Status.UNKNOWN, "not_dispatched", null);
        }
        return withDispatch(request, new Dispatch(DispatchState.RELEASED, null, null, null), request.usage());
    }

    private static Request withDispatch(Request request, Dispatch dispatch, Usage usage) {
        return new Request(request.id(), request.scope(), request.stage(), request.reference(), request.day(),
                request.startedAt(), request.status(), request.result(), usage, null, request.lifeResult(), dispatch, request.groupScope());
    }

    private static Snapshot withUsed(Snapshot snapshot, int used) {
        return new Snapshot(SCHEMA, snapshot.world(), snapshot.restrictions(), snapshot.requests(), snapshot.personas(),
                snapshot.lastOuting(), snapshot.outings(), snapshot.lastLifeFacts(), snapshot.preferences(),
                snapshot.lastStorageNotice(), snapshot.day(), used, snapshot.controls());
    }

    private static Request finished(Request request, Status status, String result, Usage usage) {
        return new Request(request.id(), request.scope(), request.stage(), request.reference(),
                request.day(), request.startedAt(), status, result, usage, null, request.lifeResult(), request.dispatch(), request.groupScope());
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
