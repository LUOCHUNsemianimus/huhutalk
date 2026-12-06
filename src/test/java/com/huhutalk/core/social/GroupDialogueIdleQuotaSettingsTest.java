package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.network.GroupAutonomyPayloads.IdleRequest;
import com.huhutalk.network.GroupAutonomyPayloads.IdleSource;
import com.huhutalk.network.GroupChatPayloads.Status;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class GroupDialogueIdleQuotaSettingsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void independentOverrideRejectsStaleWritesAndRestoresPublicFallback() throws Exception {
        var root = temporary.newFolder().toPath();
        var store = new GroupChatStore(root);
        var owner = Actor.player(UUID.randomUUID());
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", owner.id());
        var group = store.create(new Member(owner, "Owner", null), UUID.randomUUID(), "Group",
                List.of(maid.actor()), ignored -> maid).group().id();
        var settings = GroupChatSchedulingSettings.load(root, true);
        var read = new IdleRequest(UUID.randomUUID(), group, null, null);
        var legacy = GroupChatService.idleQuota(store, root, owner, read);
        assertEquals(Status.OK, legacy.status());
        assertEquals(IdleSource.LEGACY_SINGLE, legacy.snapshot().source());
        assertFalse(legacy.snapshot().enabled());
        var ordinary = new TextProfile(1, 1);
        GroupChatSchedulingSettings.updateTextOverride(root, group, settings.textSnapshot(group), ordinary);
        var fallback = GroupChatService.idleQuota(store, root, owner, read).snapshot();
        assertEquals(IdleSource.TEXT_FALLBACK, fallback.source());
        var idle = new TextProfile(2, 2);
        var write = new IdleRequest(UUID.randomUUID(), group, fallback, idle);
        assertEquals(Status.DENIED, GroupChatService.idleQuota(store, root,
                Actor.player(UUID.randomUUID()), write).status());
        var saved = GroupChatService.idleQuota(store, root, owner, write);
        assertEquals(Status.OK, saved.status());
        assertEquals(idle, saved.snapshot().profile());
        assertEquals(IdleSource.IDLE_OVERRIDE, saved.snapshot().source());
        assertEquals(Status.CONFLICT, GroupChatService.idleQuota(store, root, owner, write).status());
        assertEquals(saved.snapshot(), GroupChatService.idleQuota(store, root, owner, read).snapshot());
        var restore = new IdleRequest(UUID.randomUUID(), group, saved.snapshot(), null);
        assertEquals(fallback, GroupChatService.idleQuota(store, root, owner, restore).snapshot());
        assertEquals(ordinary, GroupChatSchedulingSettings.load(root, false).textSnapshot(group).profile());
    }
}
