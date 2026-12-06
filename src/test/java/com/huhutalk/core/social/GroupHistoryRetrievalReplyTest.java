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
        assertEquals(frozen.messages().getLast().timestampMillis(), latest.get("timestampMillis").getAsLong());

        store.clear(group, player.actor(), frozen.committedThrough());
        var revoked = store.searchPublicHistory(group, maid, ignored -> true, query.topic(), query.sender(),
                0, frozen.committedThrough());
        var empty = JsonParser.parseString(GroupHistoryRetrievalReply.payload(original,
                GroupHistoryRetrievalReply.FINAL, frozen, revoked)).getAsJsonObject();
        assertEquals(0, empty.getAsJsonArray("retrievedHistory").size());
        assertNull(GroupHistoryRetrievalReply.payload("{\"role\":\"" + "x".repeat(65_536) + "\"}",
                GroupHistoryRetrievalReply.FINAL, frozen, matches));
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
        assertNull(GroupChatScheduler.parseReply("{\"sequence\":1}"));
    }
}
