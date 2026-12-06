package com.huhutalk.core.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.core.social.GroupVideoMaidSpeech.TaskFacts;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.*;

public class GroupVideoTaskFactsTest {
    private final UUID order = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID worker = UUID.randomUUID();

    @Test public void actionChangesPreserveInFlightAndPlayedFacts() {
        var moving = snapshot("moving", true, 2);
        var original = capture(moving);
        assertFalse(original.projection().memberFacts().has("action"));
        assertEquals("moving", moving.memberFacts().get("action").getAsString());
        assertEquals(original, capture(snapshot("mine", true, 2)));
        assertEquals(original, capture(snapshot(null, true, 2)));
    }

    @Test public void verificationAndProgressChangesRejectPriorFacts() {
        var original = capture(snapshot("moving", true, 2));
        assertNotEquals(original, capture(snapshot("mine", false, 2)));
        assertNotEquals(original, capture(snapshot("mine", true, 3)));
    }

    @Test public void missingAuthorityAndReplacementBindingsRejectPriorFacts() {
        var task = snapshot("moving", true, 2);
        var original = capture(task);
        assertNull(capture(null));
        assertNotEquals(original, TaskFacts.capture(UUID.randomUUID(), owner, worker, "goal", task));
        assertNotEquals(original, TaskFacts.capture(order, UUID.randomUUID(), worker, "goal", task));
        assertNotEquals(original, TaskFacts.capture(order, owner, UUID.randomUUID(), "goal", task));
        assertNotEquals(original, TaskFacts.capture(order, owner, worker, "other-goal", task));
        assertNotEquals(original, TaskFacts.capture(order, owner, worker, null, task));
    }

    private TaskFacts capture(GroupTaskSnapshot task) {
        return TaskFacts.capture(order, owner, worker, "goal", task);
    }

    private static GroupTaskSnapshot snapshot(String action, boolean verified, int confirmed) {
        var facts = new JsonObject();
        facts.addProperty("status", "running");
        facts.addProperty("progress_stage", "acquiring");
        facts.addProperty("counts_verified", verified);
        if (action != null) facts.addProperty("action", action);
        var counts = new JsonObject();
        counts.addProperty("item", "minecraft:oak_log");
        counts.addProperty("required", 8);
        if (verified) counts.addProperty("confirmed_for_goal", confirmed);
        var requirements = new JsonArray();
        requirements.add(counts);
        facts.add("requirements", requirements);
        return new GroupTaskSnapshot(null, "minecraft:oak_log", facts);
    }
}
