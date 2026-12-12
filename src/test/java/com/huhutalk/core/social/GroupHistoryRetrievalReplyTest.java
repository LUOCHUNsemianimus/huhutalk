// Adapted from https://github.com/LUOCHUNsemianimus/huhutalk at v1.2.2 (57cad05), Apache-2.0.
// Uses Java 17 list operations and the Forge scheduler reply contract.
package com.huhutalk.core.social;

import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class GroupHistoryRetrievalReplyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void replyPayloadKeepsOriginalContextAndOnlyFrozenAuthorizedMatches() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var player = new Member(Actor.player(UUID.randomUUID()), "Original author", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Reader", player.actor().id());
        var group = store.create(player, UUID.randomUUID(), "History", List.of(maid.actor()), actor -> maid)
                .group().id();
        for (int n = 0; n < 10; n++) {
            store.send(group, player.actor(), null, UUID.randomUUID(), "orchard " + n);
        }
        var frozen = store.publicAuthorizedHistory(group, maid, ignored -> true);
        store.send(group, player.actor(), null, UUID.randomUUID(), "orchard newer");
        var query = GroupHistoryRetrievalReply.parse("{\"topic\":\"orchard\"}", frozen.committedThrough());
        var matches = store.searchPublicHistory(group, maid, ignored -> true, query.topic(), query.sender(),
                0, frozen.committedThrough());
        String original = "{\"role\":\"Reader\",\"messages\":[]}";
        var prompt = JsonParser.parseString(GroupHistoryRetrievalReply.payload(original,
                GroupHistoryRetrievalReply.FINAL, frozen, matches)).getAsJsonObject();
        assertEquals("Reader", prompt.get("role").getAsString());
        assertEquals(8, prompt.getAsJsonArray("retrievedHistory").size());
        var latest = prompt.getAsJsonArray("retrievedHistory").get(0).getAsJsonObject();
        assertEquals("orchard 9", latest.get("text").getAsString());
        assertEquals("Original author", latest.get("author").getAsString());
        assertEquals(player.actor().id().toString(), latest.getAsJsonObject("sender").get("id").getAsString());
        assertEquals(frozen.committedThrough(), latest.get("sequence").getAsLong());
        assertEquals(frozen.messages().get(frozen.messages().size() - 1).timestampMillis(), latest.get("timestampMillis").getAsLong());

        store.clear(group, player.actor(), frozen.committedThrough());
        var revoked = store.searchPublicHistory(group, maid, ignored -> true, query.topic(), query.sender(),
                0, frozen.committedThrough());
        var empty = JsonParser.parseString(GroupHistoryRetrievalReply.payload(original,
                GroupHistoryRetrievalReply.FINAL, frozen, revoked)).getAsJsonObject();
        assertEquals(0, empty.getAsJsonArray("retrievedHistory").size());
        assertNull(GroupHistoryRetrievalReply.payload("{\"role\":\"" + "x".repeat(65_536) + "\"}",
                GroupHistoryRetrievalReply.FINAL, frozen, matches));
    }

    @Test public void originalPromptMustStillBeVisibleEvenWhenTriggerAndSearchHitSurvive() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var payer = new Member(Actor.player(UUID.randomUUID()), "Payer", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Reader", payer.actor().id());
        var group = store.create(payer, UUID.randomUUID(), "History", List.of(maid.actor()), actor -> maid)
                .group().id();
        var older = store.send(group, payer.actor(), null, UUID.randomUUID(), "earlier prompt context").message();
        var hit = store.send(group, payer.actor(), null, UUID.randomUUID(), "orchard").message();
        var trigger = store.send(group, payer.actor(), null, UUID.randomUUID(), "what was the location?").message();
        var frozen = store.publicAuthorizedHistory(group, maid, ignored -> true);
        assertTrue(GroupHistoryRetrievalReply.originalHistoryCurrent(store, group, maid, ignored -> true, frozen));
        var matches = store.searchPublicHistory(group, maid, ignored -> true, "orchard", null,
                0, frozen.committedThrough());
        var original = "{\"context\":\"earlier prompt context\"}";
        var dispatched = GroupHistoryRetrievalReply.payload(original, GroupHistoryRetrievalReply.FINAL, frozen, matches);

        store.clear(group, payer.actor(), older.sequence());
        var current = store.publicAuthorizedHistory(group, maid, ignored -> true, frozen.committedThrough());
        assertEquals(List.of(hit.sequence(), trigger.sequence()),
                current.messages().stream().map(GroupChatStore.HistoryLine::sequence).toList());
        var remaining = store.searchPublicHistory(group, maid, ignored -> true, "orchard", null,
                0, frozen.committedThrough());
        assertEquals(dispatched, GroupHistoryRetrievalReply.payload(
                original, GroupHistoryRetrievalReply.FINAL, frozen, remaining));
        assertFalse(GroupHistoryRetrievalReply.originalHistoryCurrent(store, group, maid, ignored -> true, frozen));
    }

    @Test public void newMemberCannotRetrieveEarlierText() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var owner = new Member(Actor.player(UUID.randomUUID()), "Owner", null);
        var reader = new Member(Actor.maid(UUID.randomUUID()), "Reader", owner.actor().id());
        var initial = new Member(Actor.maid(UUID.randomUUID()), "Initial member", owner.actor().id());
        var group = store.create(owner, UUID.randomUUID(), "History", List.of(initial.actor()), actor -> initial)
                .group().id();
        var old = store.send(group, owner.actor(), null, UUID.randomUUID(), "orchard before joining").message();
        store.addMaids(owner.actor().id(), group, List.of(reader.actor()), actor -> reader);
        store.send(group, owner.actor(), null, UUID.randomUUID(), "orchard after joining");
        var frozen = store.publicAuthorizedHistory(group, reader, ignored -> true);
        var matches = store.searchPublicHistory(group, reader, ignored -> true, null, null,
                old.sequence() - 1, old.sequence());
        var payload = JsonParser.parseString(GroupHistoryRetrievalReply.payload("{}", GroupHistoryRetrievalReply.FINAL,
                frozen, matches)).getAsJsonObject();
        assertEquals(0, payload.getAsJsonArray("retrievedHistory").size());
    }

    @Test public void acceptsOneBoundedQuery() {
        UUID player = UUID.randomUUID();
        assertEquals(new GroupHistoryRetrievalReply.Query("orchard", null, 0),
                GroupHistoryRetrievalReply.parse("{\"topic\":\" orchard \"}", 20));
        assertEquals(new GroupHistoryRetrievalReply.Query(null, Actor.player(player), 0),
                GroupHistoryRetrievalReply.parse("{\"sender\":\"PLAYER:" + player + "\"}", 20));
        assertEquals(new GroupHistoryRetrievalReply.Query(null, null, 20),
                GroupHistoryRetrievalReply.parse("{\"sequence\":20}", 20));
    }

    @Test public void rejectsMixedRepeatedAndOutOfRangeQueries() {
        for (String response : new String[] {
                "{\"topic\":\"orchard\",\"mode\":\"public\",\"text\":\"hello\"}",
                "{\"sequence\":1,\"sequence\":2}", "{\"sequence\":21}", "{\"sequence\":0}",
                "{\"sequence\":\"1\"}", "{\"sequence\":1.0}", "{\"sender\":\"display name\"}",
                "{\"topic\":\" \"}", "{\"topic\":\"" + "a".repeat(121) + "\"}", "{\"tool_calls\":[]}"
        }) {
            assertNull(response, GroupHistoryRetrievalReply.parse(response, 20));
        }
    }
}
