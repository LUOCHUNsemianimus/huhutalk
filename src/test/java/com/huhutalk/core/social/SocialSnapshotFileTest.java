package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.core.social.GroupActivity.*;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.Assert.*;

public class SocialSnapshotFileTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final UUID owner = UUID.randomUUID();
    private final Scope scope = new Scope(owner, "女仆<&>\"A");
    private final MaidLifeProfile.Sample sample = new MaidLifeProfile.Sample(true, "家", false,
            "fixture:work", true, false, true);

    @Test public void failedWriterKeepsPreviousSnapshotAndCleansTemp() throws Exception {
        var root = temporary.newFolder().toPath();
        var file = root.resolve("saved.json");
        Files.writeString(file, "{\"old\":true}");
        assertThrows(IOException.class, () -> SocialSnapshotFile.replace(file, ".partial-", out -> {
            out.write(new byte[131072]);
            throw new IOException("injected write failure");
        }));
        assertEquals("{\"old\":true}", Files.readString(file));
        try (var files = Files.list(root)) { assertEquals(1, files.count()); }
    }

    @Test public void failedReplacementKeepsLifeDirtyForRetry() throws Exception {
        var root = temporary.newFolder().toPath();
        var file = root.resolve("huhutalk_social/maid-life.json");
        var store = new MaidLifeStore(root);
        store.observe(owner, scope.maidId(), 5999, sample, 200);
        Files.createDirectories(file);
        assertThrows(IOException.class, store::flush);
        Files.delete(file);
        store.flush();
        var reloaded = new MaidLifeStore(root);
        assertEquals(5999, reloaded.profile(owner, scope.maidId(), 6000, 200).orElseThrow().lastObserved().at());
    }

    @Test public void changesAfterPreparationAreIncludedInTheNextCommit() throws Exception {
        var root = temporary.newFolder().toPath();
        var file = root.resolve("huhutalk_social/maid-life.json");
        var store = new MaidLifeStore(root);
        store.observe(owner, scope.maidId(), 5982, sample, 200);
        var event = new MaidLifeProfile.Event(MaidLifeProfile.Kind.MAID_REPLY,
                MaidLifeProfile.Audience.OWNER_ONLY, "多行\n\"消息", 5990);
        store.record(owner, scope.maidId(), event);
        store.checkpoint(6000);
        var profile = new MaidLifeStore(root).profile(owner, scope.maidId(), 6000, 200).orElseThrow();
        assertEquals(List.of(event), profile.recentEvents());
        var target = new MaidStorageTasks.Target("minecraft:overworld", 1, 2, 3);
        var failure = Map.of("minecraft:bread", new MaidStorageTasks.Transfer(0, 4));
        store.observeStorage(scope, target, failure, 6010);
        var todo = store.storageTodos(scope, 6010).get(0);
        store.acknowledgeStorage(scope, todo);
        var reopened = new MaidLifeStore(root);
        reopened.observeStorage(scope, target, failure, 6020);
        assertTrue(reopened.storageTodos(scope, 6020).isEmpty());
        assertTrue(Files.readString(file).contains(todo.id().toString()));
        reopened.observeStorage(scope, target, Map.of("minecraft:bread", new MaidStorageTasks.Transfer(4, 0)), 6021);
        assertFalse(Files.readString(file).contains(todo.id().toString()));
    }

    @Test public void failedGroupCommitDoesNotPublishOrPoisonNextAttempt() throws Exception {
        var root = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        var file = root.resolve("huhutalk_social/group_activities.json");
        Files.createDirectories(file.getParent());
        var guest = new Scope(owner, "guest");
        var plan = new Plan(UUID.randomUUID(), Source.SIMULATED, UUID.randomUUID(), scope,
                List.of(scope, guest), new Place("minecraft:overworld", new Block(1, 2, 3)), 5, 20);
        var members = plan.invitees().stream()
                .map(s -> new Member(s, Consent.PENDING, Participation.NONE, null, End.NONE)).toList();
        var activity = new GroupActivity(plan, Phase.PLANNED, End.NONE, members);
        Files.writeString(file, new Gson().toJson(Map.of("schema", 1, "activities", Map.of(plan.id(), activity))));
        var groups = new GroupActivityService(root, policy, () -> 1L, s -> Optional.empty());
        var saved = file.resolveSibling("old.json");
        Files.move(file, saved);
        Files.createDirectory(file);
        assertThrows(IOException.class, () -> groups.consent(plan.id(), guest, Consent.DECLINED));
        assertEquals(activity, groups.find(plan.id()).orElseThrow());
        Files.delete(file);
        Files.move(saved, file);
        assertTrue(groups.consent(plan.id(), scope, Consent.DECLINED));
        var restored = new GroupActivityService(root, policy, () -> 1L, s -> Optional.empty());
        var actual = restored.find(plan.id()).orElseThrow().members();
        assertEquals(Consent.DECLINED, actual.get(0).consent());
        assertEquals(Consent.PENDING, actual.get(actual.size() - 1).consent());
        assertEquals(3, JsonParser.parseString(Files.readString(file)).getAsJsonObject().get("schema").getAsInt());
    }
}
