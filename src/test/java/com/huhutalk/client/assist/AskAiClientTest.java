package com.huhutalk.client.assist;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class AskAiClientTest {
    @Test
    public void buildsBoundedRedactedMessages() {
        String secret = "personal-test-secret";
        var history = List.of(new AskAiClient.Turn("discard this turn", "old"),
                new AskAiClient.Turn(secret, "sk-example1234567890"),
                new AskAiClient.Turn("two", "reply"), new AskAiClient.Turn("three", "reply"),
                new AskAiClient.Turn("four", "reply"));
        var request = AskAiClient.requestBodyWithHistory("question " + secret, history,
                List.of(new AskAiClient.Source("Public manual", secret)), "1.2.2", "en_us", true, secret);
        var messages = request.getAsJsonArray("messages");
        assertEquals(10, messages.size());
        assertEquals("question [redacted]", messages.get(9).getAsJsonObject().get("content").getAsString());
        assertFalse(request.toString().contains(secret));
        assertFalse(request.toString().contains("sk-example1234567890"));
        assertFalse(request.toString().contains("discard this turn"));
        assertEquals("deepseek-flash", request.get("model").getAsString());
    }

    @Test
    public void parsesOnlyUsableAssistantAnswers() {
        assertEquals(new AskAiClient.Reply(AskAiClient.Status.OK, "answer"),
                AskAiClient.parseReply(200, """
                        {"choices":[{"finish_reason":"stop","message":{"content":" answer "}}]}
                        """));
        assertEquals(AskAiClient.Status.INVALID_RESPONSE, AskAiClient.parseReply(200, "{").status());
        assertEquals(new AskAiClient.Reply(AskAiClient.Status.AUTH, ""), AskAiClient.parseReply(401, "private"));
        assertEquals(AskAiClient.Status.RATE, AskAiClient.parseReply(429, "").status());
    }
}
