package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeDecision.Decision;
import com.huhutalk.core.social.MaidLifeDecision.Options;
import com.huhutalk.core.social.MaidLifeDecision.Outlet;
import com.huhutalk.core.social.MaidLifeFacts.Batch;
import com.huhutalk.core.social.MaidLifeFacts.ItemCount;
import com.huhutalk.core.social.MaidLifeFacts.Output;
import com.huhutalk.core.social.MaidLifeFacts.Reason;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class LifePostHintTest {
    private static Batch batch(List<Output> outputs, boolean truncated) {
        return new Batch(UUID.randomUUID(), 1, 1, Set.of(Reason.VERIFIED_OUTPUT), null, outputs, truncated,
                null, null, null, null, List.of(), List.of(), null, null);
    }

    private static Output output(Kind kind, String id) {
        return new Output(kind, new ItemCount(id, 1), 0, 1);
    }

    @Test public void rejectsFreeTextAndPrivateIdentifiers() {
        for (String topic : List.of("owner secret", "harvest_output|other:wheat", "harvest_output|minecraft:not_a_real_item_123", "minecraft:wheat", "arrival|owner")) {
            assertThrows(IllegalArgumentException.class, () -> new LifePostHint(topic, "unknown", false));
        }
        assertThrows(IllegalArgumentException.class, () -> new LifePostHint("unknown", "secret", false));
        assertThrows(IllegalArgumentException.class, () -> new LifePostHint.Recent(new LifePostHint("work", "unknown", false), "yesterday"));
        assertThrows(IllegalArgumentException.class, () -> new LifePostHint.Recent(null, "today"));
    }

    @Test public void projectsOnlySingleVerifiedOutputAndSpace() {
        var decision = new Decision(Outlet.SPACE, "private body never saved", null, "space_photo", "feeling");
        var one = batch(List.of(output(Kind.HARVEST_OUTPUT, "minecraft:wheat")), false);
        var hint = LifePostHint.from(one, new Decision(Outlet.SPACE, "body", null, null, "feeling"));
        assertEquals("harvest_output|minecraft:wheat", hint.topic());
        assertEquals("feeling", hint.angle());
        assertEquals("mixed", LifePostHint.from(one, decision).topic());
        assertEquals("mixed", LifePostHint.from(batch(one.outputs(), true), decision).topic());
        assertEquals("mixed", LifePostHint.from(batch(List.of(one.outputs().getFirst(), output(Kind.CRAFT_OUTPUT, "minecraft:stick")), false), decision).topic());
        assertEquals("unknown", LifePostHint.from(batch(List.of(output(Kind.HARVEST_OUTPUT, "mod:secret")), false), new Decision(Outlet.SPACE, "body", null, null)).topic());
        assertEquals("unknown", LifePostHint.from(batch(List.of(output(Kind.HARVEST_OUTPUT, "minecraft:not_a_real_item_123")), false), new Decision(Outlet.SPACE, "body", null, null)).topic());
        assertNull(LifePostHint.from(one, new Decision(Outlet.PRIVATE, "body", null, null)));
    }

    @Test public void parsesAngleOnlyForSpaceAndKeepsOldConstructor() {
        var both = new Options(true, true, false, false);
        assertEquals("unknown", new Decision(Outlet.SPACE, "body", null, null).angle());
        assertEquals("achievement", MaidLifeDecision.parse("{\"outlet\":\"space\",\"body\":\"ok\",\"angle\":\"achievement\"}", both).angle());
        assertEquals("unknown", MaidLifeDecision.parse("{\"outlet\":\"space\",\"body\":\"ok\",\"angle\":{}}", both).angle());
        assertEquals("unknown", MaidLifeDecision.parse("{\"outlet\":\"private\",\"body\":\"ok\",\"angle\":\"feeling\"}", both).angle());
        assertNull(MaidLifeDecision.parse("{\"outlet\":\"space\",\"body\":\"ok\",\"secret\":1}", both));
        assertNull(MaidLifeDecision.parse("{\"outlet\":\"private\",\"body\":\"ok\",\"angle\":\"feeling\"}", new Options(true, false, false, false)));
        assertEquals(Outlet.SILENT, MaidLifeDecision.parse("{\"outlet\":\"silent\"}", both).outlet());
    }
    @Test public void projectsAtMostThreeOnlyWhenSpaceAvailable() {
        var recent = List.of(new LifePostHint.Recent(new LifePostHint("arrival", "humor", false), "today"),
                new LifePostHint.Recent(new LifePostHint("work", "plan", false), "earlier"),
                new LifePostHint.Recent(new LifePostHint("photo", "feeling", true), "just_now"),
                new LifePostHint.Recent(new LifePostHint("mixed", "reflection", false), "today"));
        var persona = new SocialPersona(.1, .5, .3, .9, 0, .8, .5);
        var prefs = SocialPolicyStore.Preferences.DEFAULT;
        String space = MaidLifeDecision.input(new Options(true, true, false, false), "setting", persona, "en", java.util.Map.of(), prefs, recent);
        assertTrue(space.contains("recent_space_posts"));
        assertTrue(space.contains("arrival"));
        assertFalse(space.contains("reflection"));
        String privateOnly = MaidLifeDecision.input(new Options(true, false, false, false), "setting", persona, "en", java.util.Map.of(), prefs, recent);
        assertFalse(privateOnly.contains("recent_space_posts"));
    }
}
