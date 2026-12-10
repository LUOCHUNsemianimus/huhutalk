package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Preferences;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import net.minecraft.resources.ResourceLocation;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import com.huhutalk.core.social.SocialPolicyStore.Channel;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.Assert.*;

public class SocialSettingsServiceTest {
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final long NOW = 12 * DAY;
    private final UUID actor = UUID.randomUUID();
    private final Scope maid = new Scope(actor, "fixture-maid");
    private final Function<String, Optional<Scope>> owned = id ->
            maid.maidId().equals(id) ? Optional.of(maid) : Optional.empty();

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void extendedBudgetPersistsAndRejectsLegacyOverwrite() throws IOException {
        var folder = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(folder);
        assertEquals(Status.FORBIDDEN, budget(store, false, "", Field.WORLD_UNLIMITED, 0).status());
        assertEquals(Status.FORBIDDEN, budget(store, true, maid.maidId(), Field.WORLD_BUDGET_PAUSED, 1).status());
        var original = apply(store, true, "", Field.DAILY_LIMIT, 23).snapshot().world();
        budget(store, true, "", Field.WORLD_BUDGET_PAUSED, 1);
        assertEquals(original.withBudget(23, true, true),
                budget(store, true, "", Field.WORLD_UNLIMITED, 0).snapshot().world());
        assertEquals(Status.UNAVAILABLE, apply(store, true, "", Field.DAILY_LIMIT, 19).status());
        assertEquals(Status.OK, apply(store, true, "", Field.WORLD_VOICE, 1).status());

        var reopened = new SocialPolicyStore(folder);
        assertEquals(original.withBudget(23, true, true), reopened.world());
        assertTrue(reopened.ownerRestrictions(actor).worldVoice());
        assertEquals(original.withBudget(23, true, false),
                budget(reopened, true, "", Field.WORLD_BUDGET_PAUSED, 0).snapshot().world());
        budget(reopened, true, "", Field.WORLD_BUDGET_PAUSED, 1);
        assertEquals(original.withBudget(0, false, true),
                budget(reopened, true, "", Field.DAILY_LIMIT, 0).snapshot().world());
        assertEquals(original.withBudget(0, false, false),
                budget(reopened, true, "", Field.WORLD_BUDGET_PAUSED, 0).snapshot().world());
        assertEquals(Admission.LIMIT, reopened.reserveOuting(maid, UUID.randomUUID(), NOW).admission());
    }

    private Receipt budget(SocialPolicyStore store, boolean admin, String maidId, Field field, int value)
            throws IOException {
        return SocialSettingsService.apply(store, actor, admin, owned,
                new Request(UUID.randomUUID(), ResourceLocation.withDefaultNamespace("overworld"), maidId, field, value),
                NOW, true);
    }

    @Test public void worldChangesNeedAdminAndZeroPreservesUsageAndDeduplication() throws IOException {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        var episode = UUID.randomUUID();
        assertEquals(Admission.RESERVED, store.reserveOuting(maid, episode, NOW).admission());

        var read = apply(store, false, "", Field.READ, 0);
        assertFalse(read.snapshot().canEditWorld());
        assertEquals(1, read.snapshot().usedToday());
        assertEquals(Status.FORBIDDEN, apply(store, false, "", Field.DAILY_LIMIT, 0).status());
        assertEquals(Status.FORBIDDEN, apply(store, true, maid.maidId(), Field.ACTIVITY, Activity.OFF.ordinal()).status());
        assertEquals(Status.INVALID, apply(store, true, "", Field.DAILY_LIMIT, -1).status());
        assertEquals(Status.INVALID, apply(store, true, "", Field.ACTIVITY, Activity.values().length).status());
        assertEquals(WorldPolicy.DEFAULT, store.world());

        assertEquals(Status.OK, apply(store, true, "", Field.ACTIVITY, Activity.ACTIVE.ordinal()).status());
        var zero = apply(store, true, "", Field.DAILY_LIMIT, 0);
        assertEquals(Status.OK, zero.status());
        assertTrue(zero.snapshot().canEditWorld());
        assertEquals(new WorldPolicy(Activity.ACTIVE, 0), zero.snapshot().world());
        assertEquals(1, zero.snapshot().usedToday());

        var reopened = new SocialPolicyStore(world);
        assertEquals(zero.snapshot().world(), reopened.world());
        assertEquals(0, reopened.usedToday(NOW + DAY));
        assertEquals(Admission.DUPLICATE, reopened.reserveOuting(maid, episode, NOW + DAY).admission());
        assertEquals(Admission.LIMIT, reopened.reserveOuting(maid, UUID.randomUUID(), NOW + DAY).admission());
    }

    @Test public void friendlyResourcesDefaultOnAndOnlyWorldAdminCanDisable() throws IOException {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        assertTrue(apply(store, false, "", Field.READ, 0).snapshot().world().friendlyResources());
        assertEquals(Status.FORBIDDEN, apply(store, false, "", Field.WORLD_FRIENDLY_RESOURCES, 0).status());
        assertEquals(Status.FORBIDDEN, apply(store, true, maid.maidId(), Field.WORLD_FRIENDLY_RESOURCES, 0).status());
        assertEquals(Status.INVALID, apply(store, true, "", Field.WORLD_FRIENDLY_RESOURCES, 2).status());
        var disabled = apply(store, true, "", Field.WORLD_FRIENDLY_RESOURCES, 0);
        assertEquals(Status.OK, disabled.status());
        assertFalse(disabled.snapshot().world().friendlyResources());
        var restored = new SocialPolicyStore(world);
        assertFalse(apply(restored, false, "", Field.READ, 0).snapshot().world().friendlyResources());
        assertFalse(apply(restored, true, "", Field.DAILY_LIMIT, 8).snapshot().world().friendlyResources());
    }

    @Test public void maidReadAndWriteRecheckOwnerAndOnlyUpdateOneField() throws IOException {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        var foreign = new Scope(UUID.randomUUID(), maid.maidId());
        for (Field field : new Field[]{Field.READ, Field.SOCIAL}) {
            var request = request(maid.maidId(), field, 0);
            assertEquals(Status.UNAVAILABLE,
                    SocialSettingsService.apply(store, actor, true, id -> Optional.of(foreign), request, NOW).status());
            assertEquals(Status.UNAVAILABLE,
                    SocialSettingsService.apply(store, actor, true, id -> Optional.empty(), request, NOW).status());
        }
        assertEquals(Restrictions.INHERIT, store.maidRestrictions(foreign));
        assertEquals(Restrictions.INHERIT, store.maidRestrictions(maid));
        assertEquals(Status.INVALID, apply(store, false, maid.maidId(), Field.SOCIAL, 2).status());
        assertEquals(Status.OK, apply(store, false, "", Field.PRIVATE_CHAT, 0).status());
        var write = request(maid.maidId(), Field.SOCIAL, 0);
        var blocked = SocialSettingsService.apply(store, actor, false, owned, write, NOW);
        assertEquals(write.exchange(), blocked.exchange());
        var revision = store.outingPermission(maid);
        assertEquals(blocked, SocialSettingsService.apply(store, actor, false, owned, write, NOW));
        assertEquals(revision, store.outingPermission(maid));
        assertEquals(new Restrictions(true, false), blocked.snapshot().restrictions());

        var reopened = new SocialPolicyStore(world);
        var inherited = apply(reopened, false, maid.maidId(), Field.SOCIAL, 1);
        assertEquals(Restrictions.INHERIT, inherited.snapshot().restrictions());
        assertTrue(inherited.snapshot().effective().social());
        assertFalse(inherited.snapshot().effective().privateChat());
        assertEquals(new Restrictions(false, true), reopened.ownerRestrictions(actor));
    }

    @Test public void maidPreferencesAreIndependentAndOwnerScoped() throws IOException {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        var neutral = SocialPolicyStore.Preferences.DEFAULT;
        assertEquals(neutral, apply(store, false, maid.maidId(), Field.READ, 0).snapshot().preferences());
        assertEquals(Status.FORBIDDEN, apply(store, true, "", Field.SHARING, 1).status());
        assertEquals(Status.INVALID, apply(store, false, maid.maidId(), Field.OUTLET, -2).status());
        var foreign = new Scope(UUID.randomUUID(), maid.maidId());
        assertEquals(Status.UNAVAILABLE, SocialSettingsService.apply(store, actor, true, id -> Optional.of(foreign),
                request(maid.maidId(), Field.OUTLET, 1), NOW).status());
        assertEquals(Status.OK, apply(store, false, maid.maidId(), Field.SHARING, 1).status());
        assertEquals(Status.OK, apply(store, false, maid.maidId(), Field.OUTLET, -1).status());
        var reopened = new SocialPolicyStore(world);
        assertEquals(new SocialPolicyStore.Preferences(1, -1), reopened.preferences(maid));
        assertEquals(neutral, reopened.preferences(foreign));
    }

    @Test public void maidReadReturnsTheOwnerScopedSnapshotForThatTargetOnly() throws IOException {
        var store = new SocialPolicyStore(temporary.newFolder().toPath());
        assertEquals(Status.OK, apply(store, false, maid.maidId(), Field.SHARING, 1).status());
        assertEquals(Status.OK, apply(store, false, maid.maidId(), Field.OUTLET, -1).status());
        assertEquals(Status.OK, apply(store, true, maid.maidId(), Field.MAID_PAUSE_WORK, 1).status());

        var read = apply(store, false, maid.maidId(), Field.READ, 0);
        assertEquals(Status.OK, read.status());
        assertEquals(new Preferences(1, -1), read.snapshot().preferences());
        // 只开启女仆自身的暂停工作开关：女仆限制里为 true，但世界未开放自由活动/外出，
        // 生效的活动权限仍为 false。
        assertTrue(read.snapshot().restrictions().activities().pauseWork());
        assertFalse(read.snapshot().activityPermissions().pauseWork());

        var foreign = new Scope(UUID.randomUUID(), maid.maidId());
        assertEquals(Status.UNAVAILABLE, SocialSettingsService.apply(store, actor, true, id -> Optional.of(foreign),
                request(maid.maidId(), Field.READ, 0), NOW).status());
    }

    @Test public void freeWorldSettingsRequireWorldAdminAndTheLiveMaidOwner() throws IOException {
        var root = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(root);
        assertEquals(Status.FORBIDDEN, apply(store, false, "", Field.FREE_WORLD, 1).status());
        assertEquals(Status.FORBIDDEN, apply(store, true, maid.maidId(), Field.WORLD_PAUSE_WORK, 1).status());
        assertEquals(Status.FORBIDDEN, apply(store, true, "", Field.MAID_AUTONOMOUS_OUTING, 1).status());
        assertEquals(Status.UNAVAILABLE, apply(store, true, "foreign", Field.MAID_PAUSE_WORK, 1).status());
        assertEquals(Status.INVALID, apply(store, false, maid.maidId(), Field.MAID_PAUSE_WORK, 2).status());

        assertEquals(Status.OK, apply(store, true, "", Field.FREE_WORLD, 1).status());
        assertEquals(Status.OK, apply(store, true, "", Field.WORLD_AUTONOMOUS_OUTING, 1).status());
        assertEquals(Status.OK, apply(store, true, "", Field.WORLD_PAUSE_WORK, 1).status());
        assertEquals(Status.OK, apply(store, false, maid.maidId(), Field.MAID_AUTONOMOUS_OUTING, 1).status());
        assertFalse(apply(store, false, maid.maidId(), Field.MAID_PAUSE_WORK, 1).snapshot()
                .activityPermissions().autonomousOuting());
        assertEquals(Status.OK, apply(store, true, "", Field.ACTIVITY, Activity.ACTIVE.ordinal()).status());
        assertEquals(Status.OK, apply(store, true, "", Field.WORLD_PRIVATE_CHAT, 0).status());
        assertEquals(Status.OK, apply(store, false, maid.maidId(), Field.PRIVATE_CHAT, 0).status());

        var reopened = new SocialPolicyStore(root);
        var permissions = apply(reopened, false, maid.maidId(), Field.READ, 0).snapshot().activityPermissions();
        assertTrue(permissions.autonomousOuting());
        assertTrue(permissions.pauseWork());
        assertFalse(reopened.activityPermissions(new Scope(actor, "another-maid")).autonomousOuting());
        assertFalse(apply(reopened, false, "", Field.SOCIAL, 0).snapshot().effective().social());
        assertFalse(reopened.activityPermissions(maid).pauseWork());
    }

    @Test public void teamRecruitmentDefaultsOffAndRequiresWorldAdmin() throws IOException {
        var root = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(root);
        assertFalse(store.world().teamRecruitment());
        assertEquals(Status.FORBIDDEN, apply(store, false, "", Field.WORLD_TEAM_RECRUITMENT, 1).status());
        assertEquals(Status.FORBIDDEN, apply(store, true, maid.maidId(), Field.WORLD_TEAM_RECRUITMENT, 1).status());
        assertEquals(Status.INVALID, apply(store, true, "", Field.WORLD_TEAM_RECRUITMENT, 2).status());
        assertTrue(apply(store, true, "", Field.WORLD_TEAM_RECRUITMENT, 1).snapshot().world().teamRecruitment());
        assertFalse(store.world().freeWorld());
        assertEquals(Status.OK, apply(store, true, "", Field.FREE_WORLD, 1).status());
        assertTrue(new SocialPolicyStore(root).world().teamRecruitment());
        assertFalse(apply(store, true, "", Field.WORLD_TEAM_RECRUITMENT, 0).snapshot().world().teamRecruitment());
        assertTrue(new SocialPolicyStore(root).world().freeWorld());
    }

    @Test public void worldOwnerAndMaidChannelControlsAreIndependent() throws IOException {
        var store = new SocialPolicyStore(temporary.newFolder().toPath());
        assertEquals(Status.FORBIDDEN, apply(store, false, "", Field.WORLD_PRIVATE_CHAT, 0).status());
        assertEquals(Status.FORBIDDEN, apply(store, true, maid.maidId(), Field.WORLD_SPACE_INTERACTION, 2).status());
        assertEquals(Status.OK, apply(store, true, "", Field.WORLD_PRIVATE_CHAT, 0).status());
        assertEquals(Status.OK, apply(store, true, "", Field.WORLD_SPACE_INTERACTION, 2).status());
        assertEquals(Status.OK, apply(store, false, "", Field.SPACE_INTERACTION, 0).status());
        var onlyPosts = apply(store, false, maid.maidId(), Field.READ, 0).snapshot().effective();
        assertFalse(onlyPosts.privateChat());
        assertTrue(onlyPosts.spacePost());
        assertFalse(onlyPosts.spaceComment());
        assertFalse(onlyPosts.spaceReply());

        assertEquals(Status.OK, apply(store, false, "", Field.SPACE_INTERACTION, 1).status());
        assertEquals(Status.OK, apply(store, true, "", Field.WORLD_PRIVATE_CHAT, 1).status());
        var withoutPost = apply(store, false, maid.maidId(), Field.SPACE_POST, 0).snapshot().effective();
        assertTrue(withoutPost.privateChat());
        assertFalse(withoutPost.spacePost());
        assertTrue(withoutPost.spaceReply());
        assertTrue(store.effective(new Scope(actor, "other-maid")).spacePost());
    }

    @Test public void failedCommitLeavesThePreviousPolicyInMemory() throws IOException {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        Files.writeString(world.resolve("huhutalk_social"), "path occupied");
        assertThrows(IOException.class, () -> apply(store, true, "", Field.DAILY_LIMIT, 0));
        assertEquals(WorldPolicy.DEFAULT, apply(store, true, "", Field.READ, 0).snapshot().world());
    }

    @Test public void oldPolicyWithoutInteractionGetsTheDefaultAndPreservesPrivateChatBlock() throws IOException {
        var world = temporary.newFolder().toPath();
        var directory = Files.createDirectories(world.resolve("huhutalk_social"));
        Files.writeString(directory.resolve("policy.json"), """
                {"schema":1,"world":{"activity":"DAILY","dailyLimit":12},
                 "restrictions":{"%s":{"blockSocial":false,"blockPrivateChat":true}},
                 "requests":{},"personas":{},"lastOuting":{},"outings":{},"day":0,"used":0}
                """.formatted(actor));
        var store = new SocialPolicyStore(world);
        var effective = store.effective(maid);
        assertFalse(effective.privateChat());
        assertTrue(effective.spacePost());
        assertTrue(effective.spaceComment());
        assertTrue(effective.spaceReply());
        assertEquals(Interaction.COMMENT_AND_REPLY, store.world().interaction());
        assertFalse(store.world().freeWorld());
        assertFalse(store.activityPermissions(maid).autonomousOuting());
        for (Interaction explicit : java.util.List.of(Interaction.OFF, Interaction.COMMENT)) {
            store.setWorld(new WorldPolicy(Activity.ACTIVE, 12, false, false, explicit));
            var reopened = new SocialPolicyStore(world);
            assertEquals(explicit, reopened.world().interaction());
            assertFalse(reopened.effective(maid).spaceReply());
        }
    }

    @Test public void interactionBudgetAndReceiptsSurviveRevocationAndReplay() throws IOException {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        store.setWorld(new WorldPolicy(Activity.DAILY, 2, false, false, Interaction.COMMENT_AND_REPLY));
        var event = UUID.randomUUID();
        var permission = store.channelPermission(maid, Channel.SPACE_INTERACTION);
        var comment = store.reserveSpaceInteraction(maid, Stage.SPACE_COMMENT, event, 1, NOW).request();
        apply(store, false, maid.maidId(), Field.PRIVATE_CHAT, 0);
        assertTrue(store.canDeliver(maid, Channel.SPACE_INTERACTION, permission));
        assertTrue(store.canDeliverRequest(comment, NOW));
        assertTrue(store.settle(comment.id(), SocialPolicyStore.Status.SUCCEEDED, "silent",
                new SocialPolicyStore.Usage(42), null));

        var reply = store.reserveSpaceInteraction(maid, Stage.SPACE_REPLY, event, 1, NOW).request();
        apply(store, false, "", Field.SPACE_INTERACTION, 0);
        apply(store, false, "", Field.SPACE_INTERACTION, 1);
        assertFalse(store.canDeliver(maid, Channel.SPACE_INTERACTION, permission));
        assertFalse(store.settle(reply.id(), SocialPolicyStore.Status.FAILED, "eligibility_changed", null, null));

        var reopened = new SocialPolicyStore(world);
        assertEquals(2, reopened.usedToday(NOW));
        assertEquals(1, reopened.usedToday(Stage.SPACE_COMMENT, NOW));
        assertEquals(1, reopened.usedToday(Stage.SPACE_REPLY, NOW));
        assertEquals(42, reopened.receipt(comment.id()).orElseThrow().usage().totalTokens());
        assertEquals("eligibility_changed", reopened.receipt(reply.id()).orElseThrow().result());
        assertFalse(reopened.spaceInteractionReady(maid, Stage.SPACE_REPLY, event, 1, NOW + DAY));
        assertFalse(reopened.spaceInteractionReady(maid, Stage.SPACE_COMMENT, UUID.randomUUID(), 1, NOW));
    }

    @Test public void replyCooldownAndRestartUseMaidIdentityAndManualCallsHaveSeparateReceipts() throws IOException {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        var event = UUID.randomUUID();
        var first = store.reserveSpaceInteraction(maid, Stage.SPACE_REPLY, event, 1, NOW).request();
        assertNotNull(first);
        assertTrue(store.spaceReplyCoolingDown(maid, NOW + 1_000));
        assertFalse(store.spaceInteractionReady(maid, Stage.SPACE_REPLY, UUID.randomUUID(), 1, NOW + 1_000));
        assertTrue(store.spaceInteractionReady(maid, Stage.SPACE_REPLY, UUID.randomUUID(), 1, NOW + 21_000));
        var reopened = new SocialPolicyStore(world);
        var transferred = new SocialPolicyStore.Scope(UUID.randomUUID(), maid.maidId());
        assertEquals(SocialPolicyStore.Status.UNKNOWN, reopened.receipt(first.id()).orElseThrow().status());
        assertFalse(reopened.spaceInteractionReady(transferred, Stage.SPACE_REPLY, event, 1, NOW + DAY));

        reopened.setWorld(new WorldPolicy(Activity.OFF, 0, false, false, Interaction.OFF));
        var manual = reopened.reserveRequestedSpaceReply(maid, event, NOW + DAY);
        assertTrue(reopened.settle(manual.id(), SocialPolicyStore.Status.SUCCEEDED, "published",
                new SocialPolicyStore.Usage(25), null));
        assertEquals(0, reopened.usedToday(NOW + DAY));
        assertEquals(1, reopened.usedToday(Stage.REQUESTED_SPACE_REPLY, NOW + DAY));
    }

    private Receipt apply(SocialPolicyStore store, boolean admin, String id, Field field, int value) throws IOException {
        return SocialSettingsService.apply(store, actor, admin, owned, request(id, field, value), NOW);
    }

    private static Request request(String maid, Field field, int value) {
        return new Request(UUID.randomUUID(), ResourceLocation.withDefaultNamespace("overworld"), maid, field, value);
    }
}
