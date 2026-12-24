package com.huhutalk.core.space;

import com.huhutalk.core.social.LifePostHint;
import com.huhutalk.core.social.MaidLifeDecision;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Game-independent coordinator. Call start on the server thread; validity must also be safe at the transport boundary.
 * Candidates must already be eligible and their material must contain only facts authorized for this audience.
 * Delivery owns final visibility, photo, ownership and persistence checks and returns true only after persistence. */
public final class SpaceRound {
    public record Material(String setting, String language, List<LifePostHint.Recent> recent,
                           List<LifePostHint> facts, boolean photo) {
        public Material { Objects.requireNonNull(setting); Objects.requireNonNull(language);
            recent = List.copyOf(recent); facts = List.copyOf(facts); }
    }
    public record Candidate(Scope scope, SpaceDirector.Candidate anonymous, String provider, String modelName,
                            SocialModel.Tracked model, Supplier<Material> material, BooleanSupplier valid) {
        public Candidate { Objects.requireNonNull(scope); Objects.requireNonNull(anonymous);
            if (provider == null || provider.isBlank() || modelName == null || modelName.isBlank())
                throw new IllegalArgumentException("model identity");
            Objects.requireNonNull(model); Objects.requireNonNull(material); Objects.requireNonNull(valid); }
    }
    @FunctionalInterface public interface Delivery {
        boolean deliver(Candidate author, List<String> suggestedCommenters, UUID postId,
                        MaidLifeDecision.Decision decision) throws Exception;
    }
    /** The hints are already normalized by LifePostHint's concrete output whitelist. */
    public static boolean freeThought(List<LifePostHint.Recent> recent, LifePostHint next) {
        if (next == null || next.photo() || !next.topic().contains("|") || recent.size() < 3) return false;
        return recent.subList(0, 3).stream().allMatch(r -> !r.hint().photo() && r.hint().topic().equals(next.topic()));
    }
    static boolean repeatMaterial(List<LifePostHint.Recent> recent, LifePostHint next) {
        return next != null && !next.photo() && next.topic().contains("|") && recent.size() >= 2
                && recent.subList(0, 2).stream().allMatch(r -> !r.hint().photo() && r.hint().topic().equals(next.topic()));
    }
    private final SpaceDirector director;
    private final SocialPolicyStore policy;
    public SpaceRound(SpaceDirector director, SocialPolicyStore policy) {
        this.director = Objects.requireNonNull(director); this.policy = Objects.requireNonNull(policy);
    }

    /** Returns eventual publication success. No model call is retried. */
    public CompletableFuture<Boolean> start(List<Candidate> input, SpaceDirector.Pace pace, Executor server,
                                             LongSupplier clock, BooleanSupplier valid, Delivery delivery) {
        List<Candidate> candidates = List.copyOf(input);
        if (candidates.isEmpty()) throw new IllegalArgumentException("empty candidates");
        Objects.requireNonNull(server); Objects.requireNonNull(clock); Objects.requireNonNull(valid); Objects.requireNonNull(delivery);
        Candidate first = candidates.getFirst(); Set<Scope> seen = new HashSet<>();
        for (Candidate c : candidates) if (!seen.add(c.scope()) || !c.scope().owner().equals(first.scope().owner())
                || !c.provider().equals(first.provider()) || !c.modelName().equals(first.modelName()))
            throw new IllegalArgumentException("duplicate, owner or model mismatch");
        int cost = candidates.size() == 1 ? 1 : 2;
        SpaceDirector.Due due = director.begin(pace, policy.controls().spaceMinutes(), true, policy.remainingAutomatic(clock.getAsLong()), cost);
        if (due == SpaceDirector.Due.NONE) return CompletableFuture.completedFuture(false);
        var result = new CompletableFuture<Boolean>();
        try {
            var run = new Run(candidates, due == SpaceDirector.Due.ORDINARY, server, clock, valid, delivery, result);
            try { run.begin(); } catch (Exception e) { run.finish(false); }
        } catch (RuntimeException e) { director.finish(false); result.complete(false); }
        return result;
    }

    private final class Run {
        final List<Candidate> candidates; final boolean silent; final Executor server; final LongSupplier clock;
        final BooleanSupplier valid; final Delivery delivery; final CompletableFuture<Boolean> result;
        final UUID event = UUID.randomUUID(); final long day; final List<OutingPermission> permissions;
        final List<Preferences> preferences;
        boolean finished; boolean freeCreation; String deliveredAngle;
        Run(List<Candidate> candidates, boolean silent, Executor server, LongSupplier clock, BooleanSupplier valid,
            Delivery delivery, CompletableFuture<Boolean> result) {
            this.candidates = candidates; this.silent = silent; this.server = server; this.clock = clock;
            this.valid = valid; this.delivery = delivery; this.result = result;
            day = Math.floorDiv(clock.getAsLong(), 86_400_000L);
            permissions = candidates.stream().map(c -> policy.channelPermission(c.scope(), Channel.SPACE_POST)).toList();
            preferences = candidates.stream().map(c -> policy.preferences(c.scope())).toList();
        }
        boolean validAll() {
            try {
                if (Math.floorDiv(clock.getAsLong(), 86_400_000L) != day || !valid.getAsBoolean()) return false;
                for (int i = 0; i < candidates.size(); i++) if (!candidates.get(i).valid().getAsBoolean()
                        || !policy.canDeliver(candidates.get(i).scope(), Channel.SPACE_POST, permissions.get(i))
                        || !policy.preferences(candidates.get(i).scope()).equals(preferences.get(i))) return false;
                return true;
            } catch (RuntimeException e) { return false; }
        }
        void begin() throws IOException {
            if (!validAll()) { finish(false); return; }
            if (candidates.size() == 1) { create(0, null, List.of(), false); return; }
            var res = policy.reserveSpacePost(candidates.getFirst().scope(), Stage.SPACE_SELECTION, event, clock.getAsLong());
            if (res.admission() != Admission.RESERVED) { finish(false); return; }
            var anonymous = candidates.stream().map(Candidate::anonymous).toList();
            request(0, res.request(), SpaceDirector.SELECTION_PROMPT, SpaceDirector.selectionInput(anonymous, silent, director.recentPosts(candidates, permissions), preferences), false, null);
        }
        void create(int index, String angle, List<String> commenters, boolean held) throws IOException {
            if (!validAll()) { finish(false); return; }
            Candidate author = candidates.get(index); Material material = author.material().get();
            boolean allowSilent = silent && !held;
            LifePostHint hint = material.facts().size() == 1 ? material.facts().getFirst() : null;
            freeCreation = !material.photo() && freeThought(material.recent(), hint);
            String input = SpaceDirector.creationInput(material.setting(), material.language(), material.recent(),
                    material.facts(), material.photo(), allowSilent, angle, preferences.get(index),
                    freeCreation, repeatMaterial(material.recent(), hint));
            var res = held ? policy.reserveSpaceCreationAfterSelection(author.scope(), event, clock.getAsLong())
                    : policy.reserveSpacePost(author.scope(), Stage.SPACE_CREATION, event, clock.getAsLong());
            if (res.admission() != Admission.RESERVED) { finish(false); return; }
            request(index, res.request(), SpaceDirector.CREATION_PROMPT, input, freeCreation, reply -> {
                var decision = SpaceDirector.parseCreation(reply.text(), allowSilent, material.photo() && !freeCreation);
                if (decision.isEmpty()) return "invalid";
                if (decision.get().outlet() == MaidLifeDecision.Outlet.SILENT) return "silent";
                if (!validAll() || !policy.canDeliverSpacePost(res.request(), permissions.get(index), clock.getAsLong())) return "not_delivered";
                if (!delivery.deliver(author, commenters, event, decision.get())) return "not_delivered";
                deliveredAngle = decision.get().angle();
                return "delivered";
            });
        }
        @FunctionalInterface interface Handler { String apply(SocialModel.Reply reply) throws Exception; }
        void request(int index, Request reservation, String prompt, String input, boolean free, Handler handler) {
            Candidate candidate = candidates.get(index);
            try {
                var future = candidate.model().request(prompt, input, new SocialModel.DispatchObserver() {
                    public boolean freeThought() { return free; }
                    public boolean beforeSend(String provider, String model) throws IOException {
                        return candidate.provider().equals(provider) && candidate.modelName().equals(model) && validAll()
                                && policy.beginSpacePostDispatch(reservation, permissions.get(index), clock.getAsLong(), provider, model);
                    }
                    public void response(int status, Usage usage) {
                        try { server.execute(() -> {
                            if (!worldAlive()) return;
                            try { policy.observeSpacePostResponse(reservation, status, usage); } catch (IOException ignored) { }
                        }); } catch (RuntimeException ignored) { }
                    }
                });
                future.whenComplete((reply, error) -> {
                    Runnable complete = () -> complete(index, reservation, reply, error, handler);
                    try { server.execute(complete); } catch (RuntimeException rejected) { abandon(reservation); }
                });
            } catch (RuntimeException e) { abandon(reservation); }
        }
        boolean worldAlive() {
            try { return valid.getAsBoolean(); } catch (RuntimeException e) { return false; }
        }
        void complete(int index, Request reservation, SocialModel.Reply reply, Throwable error, Handler handler) {
            boolean next = false; boolean success = false;
            try {
                if (!worldAlive()) return;
                String outcome = "not_delivered";
                Status status = error != null || reply == null ? Status.UNKNOWN : Status.FAILED;
                if (error == null && reply != null && reply.status() == Status.SUCCEEDED && validAll()
                        && policy.canDeliverSpacePost(reservation, permissions.get(index), clock.getAsLong())) {
                    if (reservation.stage() == Stage.SPACE_SELECTION) {
                        var anonymous = candidates.stream().map(Candidate::anonymous).toList();
                        var selection = SpaceDirector.parseSelection(reply.text(), anonymous, silent);
                        if (selection.isPresent() && !selection.get().silent()) {
                            var choice = selection.get();
                            if (policy.settle(reservation.id(), Status.SUCCEEDED, "selected", reply.usage(), null)) {
                                var ids = choice.commenters().stream().map(i -> candidates.get(i).scope().maidId()).toList();
                                next = true;
                                create(choice.authorIndex(), choice.angle(), ids, true);
                                return;
                            }
                        } else if (selection.isPresent()) {
                            status = Status.SUCCEEDED; outcome = "silent";
                        } else outcome = "invalid";
                    } else {
                        outcome = handler.apply(reply);
                        status = outcome.equals("delivered") || outcome.equals("silent") ? Status.SUCCEEDED : Status.FAILED;
                        success = outcome.equals("delivered");
                    }
                }
                boolean settled = policy.settle(reservation.id(), status, outcome, reply == null ? null : reply.usage(), null);
                success = success && settled;
                if (success) {
                    Candidate author = candidates.get(index);
                    director.remember(author.scope(), author.provider(), author.modelName(), permissions.get(index),
                            freeCreation ? null : author.anonymous().hint(), deliveredAngle);
                }
            } catch (Exception ignored) {
                success = false;
                next = false;
                if (worldAlive()) try { policy.settle(reservation.id(), Status.UNKNOWN, "completion_error",
                        reply == null ? null : reply.usage(), null); } catch (IOException ignoredAgain) { }
            } finally { if (!next) finish(success); }
        }
        void abandon(Request reservation) {
            if (worldAlive()) try { policy.settle(reservation.id(), Status.UNKNOWN, "dispatch_error", null, null); } catch (IOException ignored) { }
            finish(false);
        }
        synchronized void finish(boolean success) {
            if (finished) return;
            finished = true; policy.releaseSpaceSelectionHold(event); director.finish(success); result.complete(success);
        }
    }
}
