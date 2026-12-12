package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.DefaultLLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.huhutalk.core.space.SpaceService.SourceStatus;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class MaidSocialModelTest {
    @Test public void automaticSelectionUsesCurrentPrivateDefaultOrStrictExplicitSite() {
        var privateSite = site("private", true, "fixture-key");
        var explicit = site(DefaultLLMSite.DEEPSEEK.id(), true, "fixture-key");
        var inherited = MaidSocialModel.selectAutomaticModel(true, "", "ignored",
                () -> privateSite, () -> "fixture-model", id -> { throw new AssertionError(id); });
        assertEquals(SourceStatus.AVAILABLE, inherited.status());
        assertSame(privateSite, inherited.site());
        assertEquals("fixture-model", inherited.model());

        var selected = MaidSocialModel.selectAutomaticModel(true, explicit.id(), "fixture-model",
                () -> { throw new AssertionError(); }, () -> { throw new AssertionError(); }, id -> explicit);
        assertEquals(SourceStatus.AVAILABLE, selected.status());
        assertSame(explicit, selected.site());
        assertEquals(SourceStatus.SITE_MISSING, MaidSocialModel.selectAutomaticModel(true, "unknown", "",
                () -> { throw new AssertionError(); }, () -> { throw new AssertionError(); }, id -> null).status());
        assertEquals(SourceStatus.MODEL_MISSING, MaidSocialModel.selectAutomaticModel(true, explicit.id(), "unknown",
                () -> privateSite, () -> "fixture-model", id -> explicit).status());
        assertEquals(SourceStatus.LLM_DISABLED, MaidSocialModel.selectAutomaticModel(false, "", "",
                () -> { throw new AssertionError(); }, () -> { throw new AssertionError(); }, id -> null).status());

        explicit.setEnabled(false);
        assertEquals(SourceStatus.SITE_DISABLED, MaidSocialModel.selectAutomaticModel(true, explicit.id(), "",
                () -> privateSite, () -> "fixture-model", id -> explicit).status());
        explicit.setEnabled(true);
        explicit.setSecretKey("");
        var missing = MaidSocialModel.selectAutomaticModel(true, explicit.id(), "fixture-model",
                () -> privateSite, () -> "fixture-model", id -> explicit);
        assertEquals(SourceStatus.CREDENTIAL_MISSING, missing.status());
        assertNull(missing.site());
    }

    @Test public void staleDecisionStopsBeforeAccessingTransport() {
        var decision = MaidSocialModel.trackedDecision(null, "fixture-model", () -> false);
        assertEquals("model_source_changed", decision.request("instruction", "input", null).join().result());
    }

    private static LLMOpenAISite site(String id, boolean enabled, String key) {
        return new LLMOpenAISite(id, null, "unused", enabled, key, Map.of(),
                List.of(new LLMOpenAISite.ModelEntry("fixture-model")));
    }
}
