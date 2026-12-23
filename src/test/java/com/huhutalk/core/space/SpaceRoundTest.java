package com.huhutalk.core.space;

import com.huhutalk.core.social.*;
import com.huhutalk.core.social.SocialPolicyStore.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

public class SpaceRoundTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final long NOW = 86_400_000L;
    private SocialPolicyStore store() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withBudget(100, false, false)); return store;
    }
    private SpaceRound.Candidate candidate(UUID owner, String id, SocialModel.Tracked model) {
        return new SpaceRound.Candidate(new Scope(owner, id), new SpaceDirector.Candidate(null, 10, true),
                "p", "m", model, () -> new SpaceRound.Material("setting", "en", List.of(), List.of(), false), () -> true);
    }
    private static final String POST = "{\"outlet\":\"space\",\"body\":\"hello\",\"angle\":\"humor\"}";
    private SocialModel.Tracked responding(String text, AtomicInteger calls) {
        return (prompt, input, observer) -> {
            calls.incrementAndGet();
            try { assertTrue(observer.beforeSend("p", "m")); observer.response(200, new Usage(5)); }
            catch (Exception e) { throw new RuntimeException(e); }
            return CompletableFuture.completedFuture(new SocialModel.Reply(Status.SUCCEEDED, text, "ok", new Usage(5)));
        };
    }
    @Test public void singleOnlyCreates() throws Exception {
        var store = store(); var calls = new AtomicInteger(); var delivered = new AtomicInteger();
        var round = new SpaceRound(new SpaceDirector(() -> NOW), store);
        assertTrue(round.start(List.of(candidate(UUID.randomUUID(), "a", responding(POST, calls))), SpaceDirector.Pace.DAILY,
                Runnable::run, () -> NOW, () -> true, (a, c, id, d) -> { delivered.incrementAndGet(); return true; }).join());
        assertEquals(1, calls.get()); assertEquals(1, delivered.get()); assertEquals(1, store.usedToday(NOW));
    }
    @Test public void multiSelectsAndUsesAuthorsModel() throws Exception {
        var store = store(); var first = new AtomicInteger(); var second = new AtomicInteger(); UUID owner = UUID.randomUUID();
        var round = new SpaceRound(new SpaceDirector(() -> NOW), store);
        var a = candidate(owner, "a", responding("{\"author\":\"c1\",\"angle\":\"humor\",\"commenters\":[\"c0\"]}", first));
        var b = candidate(owner, "b", responding(POST, second));
        assertTrue(round.start(List.of(a, b), SpaceDirector.Pace.DAILY, Runnable::run, () -> NOW, () -> true,
                (author, comments, id, decision) -> author.equals(b) && comments.equals(List.of("a"))).join());
        assertEquals(1, first.get()); assertEquals(1, second.get()); assertEquals(2, store.usedToday(NOW));
    }
    @Test public void rejectsMixedOwners() throws Exception {
        var round = new SpaceRound(new SpaceDirector(() -> NOW), store()); var calls = new AtomicInteger();
        var model = responding(POST, calls);
        assertThrows(IllegalArgumentException.class, () -> round.start(List.of(candidate(UUID.randomUUID(), "a", model),
                candidate(UUID.randomUUID(), "b", model)), SpaceDirector.Pace.DAILY, Runnable::run, () -> NOW, () -> true,
                (a, c, id, d) -> true));
    }
    @Test public void revokedAfterSendCannotDeliver() throws Exception {
        var store = store(); UUID owner = UUID.randomUUID(); var pending = new CompletableFuture<SocialModel.Reply>();
        SocialModel.Tracked model = (p, i, o) -> { try { assertTrue(o.beforeSend("p", "m")); }
            catch (Exception e) { throw new RuntimeException(e); } return pending; };
        var round = new SpaceRound(new SpaceDirector(() -> NOW), store);
        var result = round.start(List.of(candidate(owner, "a", model)), SpaceDirector.Pace.DAILY, Runnable::run, () -> NOW,
                () -> true, (a, c, id, d) -> { fail("revoked"); return true; });
        store.setOwnerRestrictions(owner, new Restrictions(false, false).withBlocked(Channel.SPACE_POST, true));
        pending.complete(new SocialModel.Reply(Status.SUCCEEDED, POST, "ok", null));
        assertFalse(result.join()); assertEquals(1, store.usedToday(NOW));
    }
    @Test public void unknownAndUnsentAreAccountedDifferently() throws Exception {
        var store = store(); UUID owner = UUID.randomUUID();
        SocialModel.Tracked unsent = (p, i, o) -> CompletableFuture.failedFuture(new RuntimeException());
        var round = new SpaceRound(new SpaceDirector(() -> NOW), store);
        assertFalse(round.start(List.of(candidate(owner, "a", unsent)), SpaceDirector.Pace.DAILY, Runnable::run,
                () -> NOW, () -> true, (a,c,id,d) -> true).join());
        assertEquals(0, store.usedToday(NOW));
        SocialModel.Tracked sent = (p, i, o) -> { try { assertTrue(o.beforeSend("p", "m")); }
            catch (Exception e) { throw new RuntimeException(e); } return CompletableFuture.failedFuture(new RuntimeException()); };
        round = new SpaceRound(new SpaceDirector(() -> NOW), store);
        assertFalse(round.start(List.of(candidate(owner, "a", sent)), SpaceDirector.Pace.DAILY, Runnable::run,
                () -> NOW, () -> true, (a,c,id,d) -> true).join());
        assertEquals(1, store.usedToday(NOW));
    }
    @Test public void invalidAndSilentSelectionsDoNotCreate() throws Exception {
        for (String response : List.of("{}", "{\"silent\":true}")) {
            var store = store(); var calls = new AtomicInteger(); UUID owner = UUID.randomUUID();
            var model = responding(response, calls);
            var round = new SpaceRound(new SpaceDirector(() -> NOW), store);
            assertFalse(round.start(List.of(candidate(owner, "a", model), candidate(owner, "b", model)),
                    SpaceDirector.Pace.DAILY, Runnable::run, () -> NOW, () -> true, (a,c,id,d) -> true).join());
            assertEquals(1, calls.get()); assertEquals(1, store.usedToday(NOW));
        }
    }
    @Test public void selectedAuthorCannotBeSilentInCreation() throws Exception {
        var store = store(); var calls = new AtomicInteger(); UUID owner = UUID.randomUUID();
        SocialModel.Tracked model = (prompt, input, observer) -> {
            int call = calls.incrementAndGet();
            if (call == 2) assertTrue(input.contains("\"silence_allowed\":false"));
            try { assertTrue(observer.beforeSend("p", "m")); observer.response(200, new Usage(5)); }
            catch (Exception e) { throw new RuntimeException(e); }
            return CompletableFuture.completedFuture(new SocialModel.Reply(Status.SUCCEEDED,
                    call == 1 ? "{\"author\":\"c1\",\"angle\":\"humor\"}" : "{\"outlet\":\"silent\"}", "ok", new Usage(5)));
        };
        var round = new SpaceRound(new SpaceDirector(() -> NOW), store);
        assertFalse(round.start(List.of(candidate(owner, "a", model), candidate(owner, "b", model)),
                SpaceDirector.Pace.DAILY, Runnable::run, () -> NOW, () -> true, (a,c,id,d) -> { fail(); return true; }).join());
        assertEquals(2, calls.get()); assertEquals(2, store.usedToday(NOW));
    }
    @Test public void queuedReceiptAndCompletionDoNotWriteAfterWorldReplacement() throws Exception {
        var store = store(); UUID owner = UUID.randomUUID(); var alive = new AtomicBoolean(true);
        var queue = new ArrayDeque<Runnable>(); var pending = new CompletableFuture<SocialModel.Reply>();
        var observer = new AtomicReference<SocialModel.DispatchObserver>();
        SocialModel.Tracked model = (p, i, o) -> { observer.set(o); try { assertTrue(o.beforeSend("p", "m")); }
            catch (Exception e) { throw new RuntimeException(e); } return pending; };
        var round = new SpaceRound(new SpaceDirector(() -> NOW), store);
        var result = round.start(List.of(candidate(owner, "a", model)), SpaceDirector.Pace.DAILY,
                queue::add, () -> NOW, alive::get, (a,c,id,d) -> { fail(); return true; });
        observer.get().response(200, new Usage(5));
        pending.complete(new SocialModel.Reply(Status.SUCCEEDED, POST, "ok", new Usage(5)));
        alive.set(false);
        while (!queue.isEmpty()) queue.remove().run();
        assertFalse(result.join()); assertEquals(1, store.usedToday(NOW));
    }
    @Test public void closedExecutorLeavesRecoveryToNextStoreOpen() throws Exception {
        for (boolean sent : List.of(false, true)) {
            var root = temp.newFolder().toPath();
            var store = new SocialPolicyStore(root);
            store.setWorld(store.world().withBudget(100, false, false));
            var alive = new AtomicBoolean(true);
            var pending = new CompletableFuture<SocialModel.Reply>();
            SocialModel.Tracked model = (p, in, observer) -> {
                if (sent) try { assertTrue(observer.beforeSend("p", "m")); }
                catch (Exception e) { throw new RuntimeException(e); }
                return pending;
            };
            Executor closed = command -> { throw new RejectedExecutionException(); };
            var result = new SpaceRound(new SpaceDirector(() -> NOW), store).start(
                    List.of(candidate(UUID.randomUUID(), "a", model)), SpaceDirector.Pace.DAILY,
                    closed, () -> NOW, alive::get, (a,c,id,d) -> { fail(); return true; });
            var policyFile = root.resolve("huhutalk_social/policy.json");
            var before = java.nio.file.Files.readAllBytes(policyFile);
            alive.set(false);
            pending.complete(new SocialModel.Reply(Status.SUCCEEDED, POST, "ok", null));
            assertFalse(result.join());
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(policyFile));
            var reopened = new SocialPolicyStore(root);
            assertEquals(sent ? 1 : 0, reopened.usedToday(NOW));
        }
    }
    @Test public void memoryMapsCurrentCandidatesAndOnlySuccessfulDelivery() throws Exception {
        var store = store(); var now = new AtomicLong(NOW); var calls = new AtomicInteger();
        var selectionInputs = new ArrayList<String>(); UUID owner = UUID.randomUUID();
        SocialModel.Tracked model = (prompt, input, observer) -> {
            int call = calls.incrementAndGet();
            if (prompt.equals(SpaceDirector.SELECTION_PROMPT)) selectionInputs.add(input);
            try { assertTrue(observer.beforeSend("p", "m")); observer.response(200, new Usage(5)); }
            catch (Exception e) { throw new RuntimeException(e); }
            return CompletableFuture.completedFuture(new SocialModel.Reply(Status.SUCCEEDED,
                    prompt.equals(SpaceDirector.SELECTION_PROMPT) ? "{\"author\":\"c0\",\"angle\":\"humor\"}" : POST,
                    "ok", new Usage(5)));
        };
        var a = candidate(owner, "secret-a", model); var b = candidate(owner, "secret-b", model);
        var round = new SpaceRound(new SpaceDirector(now::get), store);
        assertTrue(round.start(List.of(a, b), SpaceDirector.Pace.DAILY, Runnable::run, now::get, () -> true,
                (author, comments, id, decision) -> true).join());
        now.addAndGet(25 * 60_000L);
        assertFalse(round.start(List.of(b, a), SpaceDirector.Pace.DAILY, Runnable::run, now::get, () -> true,
                (author, comments, id, decision) -> false).join());
        String input = selectionInputs.get(1);
        assertTrue(input.contains("\"author\":\"c1\""));
        assertTrue(input.contains("\"angle\":\"humor\""));
        assertFalse(input.contains("secret-")); assertFalse(input.contains(owner.toString()));
        now.addAndGet(25 * 60_000L);
        assertTrue(round.start(List.of(a, b), SpaceDirector.Pace.DAILY, Runnable::run, now::get, () -> true,
                (author, comments, id, decision) -> true).join());
        assertEquals(6, calls.get());
        assertEquals(1, selectionInputs.get(2).split("\"minutes_ago\"", -1).length - 1);
    }
    @Test public void memoryCapacityExpiryAndIdentityIsolation() throws Exception {
        var store = store(); var now = new AtomicLong(NOW); var director = new SpaceDirector(now::get);
        UUID owner = UUID.randomUUID(); var c = candidate(owner, "private", responding(POST, new AtomicInteger()));
        var permission = store.channelPermission(c.scope(), Channel.SPACE_POST);
        for (int i = 0; i < 7; i++) director.remember(c.scope(), "p", "m", permission, null, "humor");
        assertEquals(6, director.recentPosts(List.of(c), List.of(permission)).size());
        var other = candidate(UUID.randomUUID(), "private", c.model());
        assertTrue(director.recentPosts(List.of(other), List.of(permission)).isEmpty());
        store.setOwnerRestrictions(owner, new Restrictions(false, false).withBlocked(Channel.SPACE_POST, true));
        store.setOwnerRestrictions(owner, new Restrictions(false, false).withBlocked(Channel.SPACE_POST, false));
        assertTrue(director.recentPosts(List.of(c), List.of(store.channelPermission(c.scope(), Channel.SPACE_POST))).isEmpty());
        now.addAndGet(24 * 60 * 60_000L);
        assertTrue(director.recentPosts(List.of(c), List.of(permission)).isEmpty());
    }
    @Test public void preferencesFollowAnonymousCandidatesAndSelectedAuthorAcrossRounds() throws Exception {
        var store = store(); var now = new AtomicLong(NOW); UUID owner = UUID.randomUUID();
        var inputs = new ArrayList<String>(); var authors = new ArrayList<String>();
        SocialModel.Tracked model = (prompt, input, observer) -> {
            inputs.add(input);
            try { assertTrue(observer.beforeSend("p", "m")); observer.response(200, new Usage(5)); }
            catch (Exception e) { throw new RuntimeException(e); }
            return CompletableFuture.completedFuture(new SocialModel.Reply(Status.SUCCEEDED,
                    prompt.equals(SpaceDirector.SELECTION_PROMPT) ? "{\"author\":\"c1\",\"angle\":\"humor\"}" : POST, "ok", null));
        };
        var a = candidate(owner, "secret-a", model); var b = candidate(owner, "secret-b", model);
        store.setPreferences(a.scope(), new Preferences(-1, -1));
        store.setPreferences(b.scope(), new Preferences(1, 1));
        var round = new SpaceRound(new SpaceDirector(now::get), store);
        for (int i = 0; i < 2; i++) {
            assertTrue(round.start(List.of(a, b), SpaceDirector.Pace.DAILY, Runnable::run, now::get, () -> true,
                    (author, comments, id, decision) -> { authors.add(author.scope().maidId()); return true; }).join());
            now.addAndGet(25 * 60_000L);
        }
        assertEquals(List.of("secret-b", "secret-b"), authors);
        assertTrue(inputs.get(0).contains("\"sharing_preference\":\"less\""));
        assertTrue(inputs.get(0).contains("\"outlet_preference\":\"space\""));
        assertFalse(inputs.get(0).contains("secret-")); assertFalse(inputs.get(0).contains(owner.toString()));
        assertTrue(inputs.get(1).contains("\"sharing_preference\":\"more\""));
        assertTrue(inputs.get(1).contains("\"outlet_preference\":\"space\""));
        assertTrue(inputs.get(2).contains("\"author\":\"c1\""));
        assertEquals(4, store.usedToday(NOW));
    }
    @Test public void preferenceChangeDuringSelectionPreventsCreation() throws Exception {
        var store = store(); UUID owner = UUID.randomUUID(); var pending = new CompletableFuture<SocialModel.Reply>();
        var calls = new AtomicInteger();
        SocialModel.Tracked model = (prompt, input, observer) -> {
            calls.incrementAndGet();
            try { assertTrue(observer.beforeSend("p", "m")); } catch (Exception e) { throw new RuntimeException(e); }
            return pending;
        };
        var a = candidate(owner, "a", model); var b = candidate(owner, "b", model);
        var result = new SpaceRound(new SpaceDirector(() -> NOW), store).start(List.of(a, b), SpaceDirector.Pace.DAILY,
                Runnable::run, () -> NOW, () -> true, (author, comments, id, decision) -> { fail(); return true; });
        store.setPreferences(b.scope(), new Preferences(1, 1));
        pending.complete(new SocialModel.Reply(Status.SUCCEEDED, "{\"author\":\"c1\",\"angle\":\"humor\"}", "ok", null));
        assertFalse(result.join()); assertEquals(1, calls.get()); assertEquals(1, store.usedToday(NOW));
    }
    @Test public void freeThoughtRequiresThreeMatchingConcreteNonPhotoHints() {
        var bread = new com.huhutalk.core.social.LifePostHint("craft_output|minecraft:bread", "humor", false);
        var other = new com.huhutalk.core.social.LifePostHint("craft_output|minecraft:stick", "humor", false);
        var unknown = new com.huhutalk.core.social.LifePostHint("unknown", "humor", false);
        var photo = new com.huhutalk.core.social.LifePostHint(bread.topic(), "humor", true);
        var b = new com.huhutalk.core.social.LifePostHint.Recent(bread, "today");
        assertTrue(SpaceRound.freeThought(List.of(b, b, b), bread));
        assertFalse(SpaceRound.freeThought(List.of(b, b), bread));
        assertFalse(SpaceRound.freeThought(List.of(b, b, new com.huhutalk.core.social.LifePostHint.Recent(other, "today")), bread));
        assertFalse(SpaceRound.freeThought(List.of(b, b, new com.huhutalk.core.social.LifePostHint.Recent(unknown, "today")), bread));
        assertFalse(SpaceRound.freeThought(List.of(b, b, new com.huhutalk.core.social.LifePostHint.Recent(photo, "today")), bread));
        assertFalse(SpaceRound.freeThought(List.of(b, b, b), photo));
        assertFalse(SpaceRound.freeThought(List.of(b, b, b), unknown));
    }
}
