package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.space.SpaceStore;
import com.huhutalk.debug.MaidSpacePrivacyFixtureServer.Scene;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.require;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.write;

final class MaidSpaceForwardFixture implements AutoCloseable {
    static final String REPLY = "I look forward to sharing more news with you.";
    private static final String SITE = "huhutalk-space-forward-fixture";
    private static final Gson JSON = new Gson();
    private final MinecraftServer server;
    private final Path output;
    private final Scene scene;
    private final EntityMaid maid;
    private final Post post;
    private final HttpServer http;
    private final LLMOpenAISite site;
    private final int initialComments;
    private volatile int requests;
    private volatile String failure;
    private boolean verified;
    private boolean closed;

    MaidSpaceForwardFixture(MinecraftServer server, Path output, Scene scene, EntityMaid maid, Post post) throws IOException {
        this.server = server;
        this.output = output;
        this.scene = scene;
        this.maid = maid;
        this.post = post;
        initialComments = store().detail(scene.author(), post.id()).orElseThrow().commentCount();
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        site = new LLMOpenAISite(SITE, ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                "http://127.0.0.1:" + http.getAddress().getPort() + "/chat/completions", true, "synthetic-fixture",
                Map.of(), List.of(new LLMOpenAISite.ModelEntry(SITE)));
        try {
            require(AvailableSites.LLM_SITES.putIfAbsent(SITE, site) == null, "Fixture site already exists");
            var manager = maid.getAiChatManager();
            manager.llmSite = SITE;
            manager.llmModel = SITE;
            manager.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
            http.createContext("/chat/completions", this::respond);
            http.start();
            write(output.resolve("forward-ready.json"), Map.of("postId", post.id()));
        } catch (IOException | RuntimeException error) {
            close();
            throw error;
        }
    }

    private synchronized void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body;
            int status;
            try {
                require(requests++ == 0, "Expected exactly one private model request");
                var request = JsonParser.parseString(new String(exchange.getRequestBody().readNBytes(262144), StandardCharsets.UTF_8))
                        .getAsJsonObject();
                var messages = request.getAsJsonArray("messages");
                var last = messages.get(messages.size() - 1).getAsJsonObject();
                var tools = request.getAsJsonArray("tools");
                require((tools == null || tools.isEmpty()) && "user".equals(last.get("role").getAsString())
                        && last.get("content").getAsString().endsWith(JSON.toJson(post.text())),
                        "The model did not receive the selected post as tool-free quoted data");
                body = JSON.toJson(Map.of("id", SITE, "object", "chat.completion", "model", SITE,
                        "choices", List.of(Map.of("index", 0, "finish_reason", "stop", "message",
                                Map.of("role", "assistant", "content", REPLY)))));
                status = 200;
            } catch (RuntimeException error) {
                failure = error.getMessage();
                body = "{}";
                status = 400;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    boolean verify() throws IOException {
        require(failure == null && requests <= 1, "Private model request failed: " + failure);
        if (verified) return true;
        var archive = ArchiveService.store(server).load(scene.owner(), scene.stableId());
        if (archive.isEmpty()) return false;
        var replies = archive.get().records().stream().filter(record -> REPLY.equals(record.text())).toList();
        if (replies.isEmpty()) return false;
        var references = archive.get().records().stream().filter(record -> record.event() != null
                && post.id().equals(record.event().postId())).toList();
        require(replies.size() == 1 && references.size() == 1 && requests == 1
                && references.getFirst().text().isEmpty() && replies.getFirst().role() == ArchiveRole.MAID
                && references.getFirst().messageId().equals(replies.getFirst().relatedMessageId()),
                "The archive did not store a single typed reference and its corresponding private reply");
        require(store().detail(scene.author(), post.id()).orElseThrow().commentCount() == initialComments,
                "A private reaction changed the public discussion");
        var history = maid.getAiChatManager().getHistory().getDeque();
        require(history.stream().noneMatch(message -> message.message().contains(post.text()) || message.message().contains(REPLY)),
                "The private request or reply entered model history");
        write(output.resolve("forward-server.json"), Map.of("requestCount", requests, "postId", post.id(),
                "referenceId", references.getFirst().messageId(), "replyId", replies.getFirst().messageId()));
        verified = true;
        return true;
    }

    private SpaceStore store() {
        return new SpaceStore(server.getWorldPath(LevelResource.ROOT), id -> scene.owner());
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        http.stop(0);
        AvailableSites.LLM_SITES.remove(SITE, site);
    }
}
