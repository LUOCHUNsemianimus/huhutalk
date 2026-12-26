package com.huhutalk.integration.maid;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;

/** Request-local sampling for supported DeepSeek free-thought creation. */
final class SpaceSampling {
    private SpaceSampling() {}

    static String apply(String body, boolean freeThought, String siteId, String deepSeekId,
                        String url, String model, boolean reasoning) {
        if (!freeThought || !deepSeekId.equals(siteId) || reasoning
                || !("deepseek-flash".equals(model) || "deepseek-chat".equals(model))) return body;
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || !"api.deepseek.com".equalsIgnoreCase(uri.getHost())
                || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) return body;
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        if (json.has("temperature")) return body;
        json.addProperty("temperature", 1.25);
        return json.toString();
    }
}
