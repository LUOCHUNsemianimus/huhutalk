package com.huhutalk.integration.gazette;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.ModList;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Optional read-only access to VillageGazette's published lookup v1. */
public final class PublicGazetteIssues {
    private PublicGazetteIssues() {}

    public static boolean isAvailable() {
        return ModList.get().isLoaded("villagegazette") && Binding.LOOKUP != null;
    }

    public static List<Issue> read(MinecraftServer server) throws IOException {
        if (!server.isSameThread() || !isAvailable()) {
            throw new IllegalStateException("Gazette lookup requires an available API on the server thread");
        }
        return readBound(Binding.LOOKUP, server);
    }

    static List<Issue> readBound(Method lookup, MinecraftServer server) throws IOException {
        return parseIssues(invokePublished(lookup, server, "", false));
    }

    public static String lookupPublished(MinecraftServer server, String keyword, boolean breakingOnly) throws IOException {
        if (!server.isSameThread() || !isAvailable()) {
            throw new IllegalStateException("Gazette lookup requires an available API on the server thread");
        }
        return invokePublished(Binding.LOOKUP, server, keyword, breakingOnly);
    }

    private static String invokePublished(Method lookup, MinecraftServer server, String keyword, boolean breakingOnly)
            throws IOException {
        Object result;
        try {
            result = lookup.invoke(null, server, keyword, breakingOnly);
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new IOException("Could not read published gazette issues", failure);
        }
        if (!(result instanceof String json)) throw new IOException("Invalid gazette lookup response");
        return json;
    }

    private static List<Issue> parseIssues(String json) throws IOException {
        JsonElement response;
        try {
            response = JsonParser.parseString(json);
        } catch (JsonParseException failure) {
            throw new IOException("Unreadable gazette lookup response", failure);
        }
        if (!(response instanceof JsonObject root)
                || !"villagegazette.published.lookup/v1".equals(string(root, "schema"))
                || !root.has("issues") || !root.get("issues").isJsonArray()) {
            throw new IOException("Invalid gazette lookup response");
        }
        var rows = root.getAsJsonArray("issues");
        String status = string(root, "status");
        if ("no_matching_issues".equals(status) && rows.isEmpty()) return List.of();
        if (!"ok".equals(status)) throw new IOException("Gazette lookup did not complete");

        List<Issue> issues = new ArrayList<>(rows.size());
        for (JsonElement row : rows) {
            if (!(row instanceof JsonObject issue)) throw new IOException("Invalid gazette issue");
            issues.add(new Issue(string(issue, "title"), string(issue, "excerpt")));
        }
        return issues;
    }

    private static String string(JsonObject object, String field) throws IOException {
        JsonElement value = object.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IOException("Invalid gazette lookup field: " + field);
        }
        return value.getAsString();
    }

    private static final class Binding {
        private static final Method LOOKUP = bind();

        private static Method bind() {
            try {
                return Class.forName("com.villagegazette.GazetteCommand")
                        .getMethod("lookupPublishedV1", MinecraftServer.class, String.class, boolean.class);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                HuhuTalk.LOGGER.warn("VillageGazette published lookup v1 is unavailable", unavailable);
                return null;
            }
        }
    }

    public record Issue(String title, String excerpt) {}
}
