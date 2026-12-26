package com.huhutalk.integration.maid;

import com.google.gson.JsonParser;
import org.junit.Test;
import static org.junit.Assert.*;

public class SpaceSamplingTest {
    private static final String BODY = "{ \"model\": \"deepseek-chat\" }";
    private static final String URL = "https://api.deepseek.com/chat/completions";

    private String sample(String body, boolean free, String site, String url, String model, boolean reasoning) {
        return SpaceSampling.apply(body, free, site, "deepseek", url, model, reasoning);
    }

    @Test public void addsTemperatureForSupportedModels() {
        for (String model : new String[]{"deepseek-chat", "deepseek-flash"}) {
            var json = JsonParser.parseString(sample(BODY, true, "deepseek", URL, model, false)).getAsJsonObject();
            assertEquals(1.25, json.get("temperature").getAsDouble(), 0.0);
            assertEquals("deepseek-chat", json.get("model").getAsString());
        }
    }

    @Test public void preservesOriginalBytesOutsideScope() {
        assertSame(BODY, sample(BODY, false, "deepseek", URL, "deepseek-chat", false));
        assertSame(BODY, sample(BODY, true, "unknown", URL, "deepseek-chat", false));
        assertSame(BODY, sample(BODY, true, "deepseek", "https://api.deepseek.com.evil.test/chat", "deepseek-chat", false));
        assertSame(BODY, sample(BODY, true, "deepseek", "https://api.deepseek.com@evil.test/chat", "deepseek-chat", false));
        assertSame(BODY, sample(BODY, true, "deepseek", "http://api.deepseek.com/chat", "deepseek-chat", false));
        assertSame(BODY, sample(BODY, true, "deepseek", "https://api.deepseek.com:444/chat", "deepseek-chat", false));
        assertSame(BODY, sample(BODY, true, "deepseek", URL, "deepseek-chat", true));
        assertSame(BODY, sample(BODY, true, "deepseek", URL, "deepseek-reasoner", false));
    }

    @Test public void preservesExplicitTemperature() {
        String custom = "{ \"temperature\": 0.7 }";
        assertSame(custom, sample(custom, true, "deepseek", URL, "deepseek-chat", false));
        String explicitNull = "{ \"temperature\": null }";
        assertSame(explicitNull, sample(explicitNull, true, "deepseek", URL, "deepseek-chat", false));
    }
}
