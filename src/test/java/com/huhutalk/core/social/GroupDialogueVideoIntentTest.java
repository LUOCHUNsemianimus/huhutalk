package com.huhutalk.core.social;

import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Actor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupDialogueVideoIntentTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final UUID group = UUID.randomUUID();
    private final UUID cycle = UUID.randomUUID();
    private final Actor maid = Actor.maid(UUID.randomUUID());
    private final UUID owner = UUID.randomUUID();

    @Test
    public void acceptsOnlyBooleanTrueAndPreservesPublicReplyAndContinuation() {
        var reply = JsonParser.parseString("""
                {"mode":"public","text":"hello","video_owner":true,"nextActor":"next"}
                """).getAsJsonObject();
        assertTrue(GroupDialogueVideoIntent.takeFlag(reply));
        assertNotNull(GroupChatScheduler.parseReply(reply.toString(), true));
        assertEquals("next", GroupChatScheduler.parseReply(reply.toString(), true).nextActor());
        for (String invalid : new String[]{"false", "\"true\"", "1", "null", "{\"target\":\"other\"}"}) {
            var malformed = JsonParser.parseString("{\"video_owner\":" + invalid + "}").getAsJsonObject();
            assertFalse(GroupDialogueVideoIntent.takeFlag(malformed));
        }
    }

    @Test
    public void requiresSeparateGroupOptIn() throws Exception {
        var root = temporary.getRoot().toPath();
        var settings = root.resolve("huhutalk_group_scheduling.json");
        var base = "{\"playerRounds\":2,\"autonomousRounds\":2,\"autonomousGroups\":[],"
                + "\"disabledGroups\":[],\"disabledMaids\":[],\"highBudgetGroups\":[\"" + group + "\"],"
                + "\"privateOutletGroups\":[\"" + group + "\"]";
        Files.writeString(settings, base + "}");
        assertFalse(GroupChatSchedulingSettings.load(root, false).videoOutlet(group));
        Files.writeString(settings, base + ",\"videoOutletGroups\":[\"" + group + "\"]}");
        assertTrue(GroupChatSchedulingSettings.load(root, false).videoOutlet(group));
        assertFalse(GroupChatSchedulingSettings.load(root, false).videoOutlet(UUID.randomUUID()));
    }

    @Test
    public void recordsUnknownBeforeSubmissionAndDeduplicatesAfterReopeningStore() throws Exception {
        var store = new GroupChatStore(temporary.getRoot().toPath());
        var id = GroupDialogueVideoIntent.key(group, cycle, maid, owner);
        assertNotEquals(GroupDialoguePrivateIntent.key(group, cycle, maid, owner), id);
        assertNotEquals(GroupDialogueVideoIntent.key(group, cycle, maid, UUID.randomUUID()), id);

        assertThrows(IllegalStateException.class, () ->
                GroupDialogueVideoIntent.submitOnce(store, group, cycle, id, maid, 4, () -> {
                    throw new IllegalStateException("delivery outcome unknown");
                }));
        var reopened = new GroupChatStore(temporary.getRoot().toPath());
        GroupDialogueVideoIntent.submitOnce(reopened, group, cycle, id, maid, 5, () -> { throw new AssertionError("duplicate invitation"); });
        assertEquals(new GroupDialogueVideoIntent.Receipt(id, maid, 4, GroupDialogueVideoIntent.State.SUBMISSION_UNKNOWN),
                reopened.videoOutletReceipts(group, cycle).getFirst());
    }

    @Test
    public void recordsSubmissionAndRejectionWithoutClaimingAcceptance() throws Exception {
        var store = new GroupChatStore(temporary.getRoot().toPath());
        var id = GroupDialogueVideoIntent.key(group, cycle, maid, owner);
        GroupDialogueVideoIntent.submitOnce(store, group, cycle, id, maid, 4, () -> true);
        assertEquals(GroupDialogueVideoIntent.State.INVITATION_SUBMITTED,
                store.videoOutletReceipts(group, cycle).getFirst().state());
        var next = UUID.randomUUID();
        GroupDialogueVideoIntent.submitOnce(store, group, next, GroupDialogueVideoIntent.key(group, next, maid, owner),
                maid, 5, () -> false);
        assertEquals(GroupDialogueVideoIntent.State.REJECTED, store.videoOutletReceipts(group, next).getFirst().state());
    }
}
