package com.huhutalk.client.assist;

import com.huhutalk.network.AskAiMaidDirectoryPayloads.Contact;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class AskAiMaidDirectoryTest {
    @Test
    public void selectsLocalCandidatesByNormalizedName() {
        var first = new Contact("first", "Alice");
        var second = new Contact("second", "ＡＬＩＣＥ");
        var contacts = List.of(first, second, new Contact("third", "Alicia"));
        var sameName = AskAiMaidDirectory.match(" alice ", contacts);
        assertEquals(AskAiMaidDirectory.MatchState.AMBIGUOUS, sameName.state());
        assertEquals(List.of(first, second), sameName.candidates());
        assertEquals(AskAiMaidDirectory.MatchState.UNIQUE, AskAiMaidDirectory.match("Alicia", contacts).state());
        assertEquals(AskAiMaidDirectory.MatchState.NO_MATCH, AskAiMaidDirectory.match("Ali", contacts).state());
    }

    @Test
    public void matchesUnquotedNamesWithBoundariesAndPrefersNestedLongerName() {
        var shortName = new Contact("first", "Alice");
        var longName = new Contact("second", "Alice Rose");
        var duplicate = new Contact("third", "ＡＬＩＣＥ Rose");
        var contacts = List.of(shortName, longName, duplicate);
        assertEquals(List.of(longName, duplicate),
                AskAiMaidDirectory.matchQuestion("What is Alice Rose's current voice?", contacts).candidates());
        assertEquals(AskAiMaidDirectory.MatchState.NO_MATCH,
                AskAiMaidDirectory.matchQuestion("What is Alicetown's current voice?", contacts).state());
        assertEquals("whats  current voice?", AskAiMaidDirectory.stripName("Whats ＡＬＩＣＥ Rose current voice?", "Alice Rose"));
    }
}
