package com.huhutalk.core.social;

import org.junit.Test;

import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;

public class MaidAgreementDecisionTest {
    @Test
    public void fallbackClaimsOneDecisionAndRequiresLiteralOwnerTerms() {
        String message = "With 12 wheat, we will bake bread.";
        String json = """
                {"action":"confirm","evidence":"With 12 wheat, we will bake bread.",
                 "threshold":12,"commitment":"we will bake bread"}
                """;
        var decision = new MaidAgreementDecision();
        var pending = new CompletableFuture<SocialModel.Reply>();
        var first = decision.recover((prompt, input) -> {
            assertTrue(prompt.contains("minecraft:wheat"));
            assertEquals(message, input);
            return pending;
        }, "minecraft:wheat", message);
        assertSame(pending, first.orElseThrow());
        assertFalse(decision.claim());
        assertEquals(12, MaidAgreementDecision.confirmation(reply(json), message).orElseThrow().threshold());
        assertTrue(MaidAgreementDecision.confirmation(reply(json), "How much wheat do we have?").isEmpty());
        assertTrue(MaidAgreementDecision.confirmation(reply(json.replace("12,", "12.5,")), message).isEmpty());
        assertTrue(MaidAgreementDecision.confirmation(reply(json.replace("\"threshold\":12", "\"threshold\":\"12\"")),
                message).isEmpty());
        assertTrue(MaidAgreementDecision.confirmation(reply("{\"action\":\"noop\"}"), message).isEmpty());
    }

    private static SocialModel.Reply reply(String json) {
        return new SocialModel.Reply(SocialPolicyStore.Status.SUCCEEDED, json, "response", null);
    }
}
