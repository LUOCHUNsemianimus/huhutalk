package com.huhutalk.client.assist;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AskAiClientTest {
    @Test
    public void decodesAnswerAndRejectsMissingOrMalformedContent() {
        var reply = AskAiClient.parseReply(200, """
                {"choices":[{"finish_reason":"stop","message":{"content":"Open Voice Platform."}}]}
                """);
        assertEquals(AskAiClient.Status.OK, reply.status());
        assertEquals("Open Voice Platform.", reply.answer());
        assertEquals(AskAiClient.Status.INVALID_RESPONSE, AskAiClient.parseReply(200, "{").status());
        assertEquals(AskAiClient.Status.INVALID_RESPONSE, AskAiClient.parseReply(200, """
                {"choices":[{"finish_reason":"stop","message":{"content":" "}}]}
                """).status());
    }

    @Test
    public void reportsProviderErrorsWithoutEchoingTheirResponseBody() {
        assertEquals(new AskAiClient.Reply(AskAiClient.Status.AUTH, ""),
                AskAiClient.parseReply(401, "raw error body"));
        assertEquals(AskAiClient.Status.BALANCE, AskAiClient.parseReply(402, "").status());
        assertEquals(AskAiClient.Status.RATE, AskAiClient.parseReply(429, "").status());
        assertEquals(AskAiClient.Status.SERVICE, AskAiClient.parseReply(503, "").status());
    }

    @Test
    public void buildsPlainAnswerRequestAndStripsKeysFromText() {
        var request = AskAiClient.requestBody("Voice setup sk-example1234567890", null,
                List.of(new AskAiClient.Source("Voice", "Open the settings page.")), "1.2.0", "en_us", true, "");
        var instruction = request.getAsJsonArray("messages").get(0).getAsJsonObject();
        assertEquals("system", instruction.get("role").getAsString());
        assertTrue(instruction.get("content").getAsString().contains("Your name is Null"));
        assertEquals("deepseek-flash", request.get("model").getAsString());
        assertEquals("disabled", request.getAsJsonObject("thinking").get("type").getAsString());
        assertTrue(request.toString().contains("Open the settings page."));
        assertFalse(request.toString().contains("sk-example1234567890"));
        assertFalse(request.has("tools"));
    }

    @Test
    public void includesThePreviousExchangeBeforeTheFollowUpAndRedactsBothTurns() {
        String secret = "local-credential";
        var prior = new AskAiClient.Turn("How do I get started? " + secret, "Voice or groups? " + secret);
        var request = AskAiClient.requestBody("The second one. " + secret, prior, List.of(),
                "1.2.0", "en_us", true, secret);
        var messages = request.getAsJsonArray("messages");
        assertEquals(4, messages.size());
        assertEquals("user", messages.get(1).getAsJsonObject().get("role").getAsString());
        assertEquals("assistant", messages.get(2).getAsJsonObject().get("role").getAsString());
        assertEquals("The second one. [redacted]", messages.get(3).getAsJsonObject().get("content").getAsString());
        assertFalse(messages.toString().contains(secret));
    }
}
