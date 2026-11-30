package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Status;
import org.junit.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class MaidAgreementDecisionTest {
    private static final String TERMS = "Once the barrel is full of carrots, we'll cook dinner together.";
    private static final String CONFIRM = """
            {"action":"confirm","evidence":"Once the barrel is full of carrots, we'll cook dinner together.",
             "threshold":0,"commitment":"cook dinner together"}
            """;

    @Test
    public void textOnlyReplyCanRecoverOnceFromOwnerTerms() {
        var decision = new MaidAgreementDecision();
        var response = new CompletableFuture<SocialModel.Reply>();
        var calls = new AtomicInteger();
        SocialModel model = (instruction, input) -> {
            calls.incrementAndGet();
            assertTrue(instruction.startsWith(MaidAgreementDecision.FALLBACK_MARKER));
            assertTrue(instruction.contains("minecraft:carrot"));
            assertEquals(TERMS, input);
            return response;
        };
        var recovery = decision.recover(model, "{\"item\":\"minecraft:carrot\"}", TERMS).orElseThrow();
        assertFalse(recovery.isDone());
        assertTrue(decision.recover(model, "draft", TERMS).isEmpty());
        assertFalse(decision.claim());
        response.complete(reply(CONFIRM));
        assertEquals("cook dinner together",
                MaidAgreementDecision.confirmation(recovery.join(), TERMS).orElseThrow().commitment());
        assertEquals(1, calls.get());
    }

    @Test
    public void unrelatedQuestionsAndRefusalsCannotBorrowTermsFromAHistoryMessage() {
        for (String text : new String[]{"How are you?", "Are there 12 carrots in the barrel?",
                "Let's not cook dinner together."}) {
            assertTrue(MaidAgreementDecision.confirmation(reply("{\"action\":\"noop\"}"), text).isEmpty());
            assertTrue(MaidAgreementDecision.confirmation(reply(CONFIRM), text).isEmpty());
        }
    }

    @Test
    public void completedInlineDecisionPreventsFallbackAndDuplicateWrites() {
        var decision = new MaidAgreementDecision();
        assertTrue(decision.claim());
        assertFalse(decision.claim());
        assertTrue(decision.recover((instruction, input) -> {
            throw new AssertionError("An inline decision already settled the draft");
        }, "draft", TERMS).isEmpty());
    }

    @Test
    public void rejectsFreeTextInvalidThresholdsAndTermsOutsideTheEvidence() {
        assertTrue(MaidAgreementDecision.confirmation(reply("Sure, we'll cook dinner."), TERMS).isEmpty());
        assertTrue(MaidAgreementDecision.confirmation(reply(CONFIRM.replace("\"threshold\":0", "\"threshold\":0.5")), TERMS).isEmpty());
        assertTrue(MaidAgreementDecision.confirmation(reply(CONFIRM.replace(TERMS, "the barrel is full of carrots")), TERMS).isEmpty());
        assertTrue(MaidAgreementDecision.confirmation(
                new SocialModel.Reply(Status.UNKNOWN, CONFIRM, "no_callback", null), TERMS).isEmpty());
    }

    private static SocialModel.Reply reply(String body) {
        return new SocialModel.Reply(Status.SUCCEEDED, body, "response", null);
    }
}
