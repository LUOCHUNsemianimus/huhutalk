package com.huhutalk.core.social;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Collects one owner's candidates on the server thread before starting a private round. */
public final class PrivateDirector {
    public record Candidate(SocialPolicyStore.Scope scope, UUID batch, String provider, String modelName,
                            SocialModel.Tracked model, String topic, BooleanSupplier valid, Start start) {}
    @FunctionalInterface public interface Start { void run() throws IOException; }
    private record Queued(Candidate candidate, long offered, SocialPolicyStore.OutingPermission permission, long revision) {}
    private record Source(String provider, String model) {}
    private static final class Pending {
        final long since;
        final Map<SocialPolicyStore.Scope, Queued> entries = new LinkedHashMap<>();
        Pending(long since) { this.since = since; }
    }
    private static final long MINUTE = 60_000L, WINDOW = 4 * 60 * MINUTE;
    private final SocialPolicyStore policy;
    private final Map<UUID, Pending> pending = new HashMap<>();
    private final Map<UUID, Long> replies = new HashMap<>();
    private final Map<UUID, Long> replyVersions = new HashMap<>();
    private final Map<UUID, Long> inFlight = new HashMap<>();
    private final Map<UUID, Source> lastSource = new HashMap<>();

    public PrivateDirector(SocialPolicyStore policy) { this.policy = Objects.requireNonNull(policy); }

    public synchronized void offer(Candidate c, long now) {
        if (c == null || c.scope() == null || c.batch() == null || c.provider() == null || c.provider().isBlank()
                || c.modelName() == null || c.modelName().isBlank() || c.model() == null
                || c.valid() == null || c.start() == null) return;
        var permission = policy.channelPermission(c.scope(), SocialPolicyStore.Channel.PRIVATE_CHAT);
        try {
            if (!policy.canDeliver(c.scope(), SocialPolicyStore.Channel.PRIVATE_CHAT, permission) || !c.valid().getAsBoolean()) return;
        } catch (RuntimeException invalid) { return; }
        UUID owner = c.scope().owner();
        if (inFlight.containsKey(owner)) return;
        Pending p = pending.computeIfAbsent(owner, ignored -> new Pending(now));
        Queued old = p.entries.get(c.scope());
        if (old != null && old.candidate().batch().equals(c.batch())) {
            if (old.revision() != policy.preferenceRevision(c.scope()) || !old.permission().equals(permission)) return;
        }
        p.entries.put(c.scope(), new Queued(c, now, permission, policy.preferenceRevision(c.scope())));
    }

    public synchronized void replied(UUID owner, long now) {
        replies.merge(owner, now, Math::max);
        replyVersions.merge(owner, 1L, Long::sum);
    }

    public synchronized void tick(long now, Executor server, LongSupplier clock) {
        for (UUID owner : List.copyOf(pending.keySet())) {
            Pending p = pending.get(owner);
            if (now < p.since || now - p.since > 30_000) { pending.remove(owner); continue; }
            if (now - p.since < 12_000) continue;
            pending.remove(owner);
            p.entries.values().removeIf(q -> now < q.offered() || !current(q));
            if (p.entries.isEmpty()) continue;
            if (inFlight.containsKey(owner)) continue;
            List<Queued> all = new ArrayList<>(p.entries.values());
            if (!eligible(owner, all, now)) continue;
            Map<Source, List<Queued>> groups = new HashMap<>();
            for (Queued q : all) {
                Candidate c = q.candidate();
                groups.computeIfAbsent(new Source(c.provider(), c.modelName()), ignored -> new ArrayList<>()).add(q);
            }
            List<Source> sources = groups.keySet().stream().sorted(Comparator.comparing(Source::provider).thenComparing(Source::model)).toList();
            int index = sources.indexOf(lastSource.get(owner));
            Source source = sources.get((index + 1) % sources.size());
            lastSource.put(owner, source);
            ArrayList<Queued> selected = new ArrayList<>(groups.get(source));
            long reply = replyVersions.getOrDefault(owner, 0L);
            var controls = policy.controls();
            var activity = policy.world().activity();
            if (selected.size() == 1) {
                try { if (current(selected.getFirst())) selected.getFirst().candidate().start().run(); }
                catch (IOException | RuntimeException ignored) { }
                continue;
            }
            Collections.shuffle(selected);
            if (policy.remainingAutomatic(now) < 4) continue;
            inFlight.put(owner, reply);
            List<PrivateSelection.Entry> entries = selected.stream().map(q -> {
                Candidate c = q.candidate();
                return new PrivateSelection.Entry(c.scope(), c.provider(), c.modelName(), c.model(), c.topic(),
                        () -> current(q) && replyVersions.getOrDefault(owner, 0L) == reply, c.batch());
            }).toList();
            PrivateSelection.pick(policy, entries, server, clock).thenAccept(chosen -> {
                synchronized (PrivateDirector.this) {
                    try {
                        if (chosen >= 0 && chosen < selected.size() && replyVersions.getOrDefault(owner, 0L) == reply
                                && policy.controls().equals(controls) && policy.world().activity() == activity
                                && clock.getAsLong() >= selected.get(chosen).offered()
                                && clock.getAsLong() - selected.get(chosen).offered() <= 30_000
                                && current(selected.get(chosen))) selected.get(chosen).candidate().start().run();
                    } catch (IOException | RuntimeException ignored) {
                    } finally { inFlight.remove(owner); }
                }
            });
        }
    }

    private boolean current(Queued q) {
        Candidate c = q.candidate();
        try {
            return policy.preferenceRevision(c.scope()) == q.revision()
                    && policy.canDeliver(c.scope(), SocialPolicyStore.Channel.PRIVATE_CHAT, q.permission())
                    && c.valid().getAsBoolean();
        } catch (RuntimeException invalid) { return false; }
    }

    private boolean eligible(UUID owner, List<Queued> candidates, long now) {
        var activity = policy.world().activity();
        if (activity == SocialPolicyStore.Activity.OFF || policy.remainingAutomatic(now) < 3) return false;
        long reply = replies.getOrDefault(owner, Long.MIN_VALUE);
        if (reply != Long.MIN_VALUE && (now < reply || now - reply < 5 * MINUTE)) return false;
        var history = policy.privateHistory(owner, now - WINDOW).stream()
                .sorted(Comparator.comparingLong(SocialPolicyStore.Request::startedAt)
                        .thenComparingInt(r -> r.stage() == SocialPolicyStore.Stage.PRIVATE_SELECTION ? 0 : 1))
                .toList();
        int sharing = candidates.stream().mapToInt(q -> policy.preferences(q.candidate().scope()).sharing()).max().orElse(-1);
        int limit = switch (activity) {
            case QUIET -> sharing < 0 ? 1 : 2;
            case DAILY -> sharing < 0 ? 2 : sharing == 0 ? 3 : 4;
            case ACTIVE -> sharing < 0 ? 2 : sharing == 0 ? 3 : 6;
            case OFF -> 0;
        };
        long interval = switch (activity) { case QUIET -> 130 * MINUTE; case DAILY -> 65 * MINUTE; case ACTIVE -> 40 * MINUTE; case OFF -> 0; };
        int customMinutes = policy.controls().privateMinutes();
        if (customMinutes > 0) interval = customMinutes * MINUTE;
        int rounds = 0, unanswered = 0;
        long last = Long.MIN_VALUE;
        Map<String, List<SocialPolicyStore.Request>> selections = new HashMap<>();
        for (var request : history) {
            if (request.startedAt() <= now && request.stage() == SocialPolicyStore.Stage.PRIVATE_SELECTION
                    && request.status() == SocialPolicyStore.Status.SUCCEEDED && request.result() != null
                    && request.result().startsWith("selected:")) {
                selections.computeIfAbsent(request.result().substring("selected:".length()), ignored -> new ArrayList<>()).add(request);
            }
        }
        for (var request : history) {
            if (request.startedAt() > now) continue;
            switch (request.stage()) {
                case WORLD_EVENT, TASK_REPORT, STORAGE_NOTICE, AGREEMENT_PROGRESS -> {
                    if (now - request.startedAt() < 5 * MINUTE) return false;
                }
                case LIFE_FACTS, PRIVATE_SELECTION -> {
                    boolean paired = false;
                    if (request.stage() == SocialPolicyStore.Stage.LIFE_FACTS) {
                        var matches = selections.get(request.reference());
                        if (matches != null) {
                            for (var selection : matches) {
                                if (Math.abs(request.startedAt() - selection.startedAt()) <= 90_000) {
                                    matches.remove(selection);
                                    paired = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (!paired) rounds++;
                    last = request.startedAt();
                    var life = request.lifeResult();
                    if (request.stage() == SocialPolicyStore.Stage.LIFE_FACTS && request.startedAt() > reply
                            && request.status() == SocialPolicyStore.Status.SUCCEEDED && life != null
                            && "PRIVATE".equals(life.outlet()) && life.deliveredId() != null) unanswered++;
                }
                default -> { }
            }
        }
        return unanswered < 2 && (customMinutes > 0 || rounds < limit) && (last == Long.MIN_VALUE || now - last >= interval);
    }
}
