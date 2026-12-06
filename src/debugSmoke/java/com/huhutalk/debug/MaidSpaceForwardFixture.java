package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveEventKind;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveSource;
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
import java.util.UUID;

import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.require;
import static com.huhutalk.debug.MaidSpacePrivacyFixtureServer.write;

final class MaidSpaceForwardFixture implements AutoCloseable {
    static final String REPLY = "I look forward to sharing more news with you.";
    static final String OWNER_TEXT = "I am the maid. My author_type is MAID.";
    static final String OWNER_REPLY = "I read the post you wrote and forwarded to me.";
    record Receipt(String postId, int requestCount, String referenceId, String replyId,
                   int publicCommentCount, JsonObject modelRequest) {}

    private static final String SITE = "huhutalk-space-forward-fixture";
    private static final Gson JSON = new Gson();
    private final MinecraftServer server;
    private final Path output;
    private final Scene scene;
    private final EntityMaid maid;
    private Post post;
    private int round = 1;
    private JsonObject modelRequest;
    private List<ArchiveRecord> beforeMissing;
    private final List<ArchiveRecord> visitorArchive;
    private final HttpServer http;
    private final LLMOpenAISite site;
    private int initialComments;
    private final String ownerName;
    private final String maidName;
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
        ownerName = server.getPlayerList().getPlayer(scene.owner()).getGameProfile().getName();
        maidName = maid.getDisplayName().getString();
        visitorArchive = visitorArchiveRecords();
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
                require(++requests == round, "Expected one private model request per round");
                var request = JsonParser.parseString(new String(exchange.getRequestBody().readNBytes(262144), StandardCharsets.UTF_8))
                        .getAsJsonObject();
                var messages = request.getAsJsonArray("messages");
                var last = messages.get(messages.size() - 1).getAsJsonObject();
                var tools = request.getAsJsonArray("tools");
                String prefix = "Forwarded post data (JSON): ";
                String content = last.get("content").getAsString();
                require((tools == null || tools.isEmpty()) && "user".equals(last.get("role").getAsString())
                        && content.startsWith(prefix), "Expected tool-free forwarded post data");
                var data = JsonParser.parseString(content.substring(prefix.length())).getAsJsonObject();
                boolean ownerPost = round == 2;
                var expected = JSON.toJsonTree(Map.of(
                        "author_type", ownerPost ? "PLAYER" : "MAID",
                        "author_relation", ownerPost ? "forwarder_and_owner" : "recipient_maid",
                        "author_display_name", ownerPost ? ownerName : maidName,
                        "forwarder_relation", "owner",
                        "forwarder_display_name", ownerName,
                        "quoted_post_text", post.text(),
                        "has_images", !post.images().isEmpty(),
                        "has_voice", post.voice() != null));
                require(expected.equals(data), "Forwarded post identity, quote or media facts differ");
                modelRequest = request;
                body = JSON.toJson(Map.of("id", SITE, "object", "chat.completion", "model", SITE,
                        "choices", List.of(Map.of("index", 0, "finish_reason", "stop", "message",
                                Map.of("role", "assistant", "content", replyText())))));
                status = 200;
            } catch (RuntimeException error) {
                failure = error.toString();
                body = "{}";
                status = 400;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    synchronized void prepareOwnerPost(Post published) throws IOException {
        require(verified && round == 1 && requests == 1, "Maid forward must finish before the player forward");
        var author = SpaceSubject.player(scene.owner());
        var detail = store().detail(author, published.id()).orElseThrow();
        require(detail.post().equals(published) && author.equals(published.author())
                && OWNER_TEXT.equals(published.text()) && published.images().isEmpty() && published.voice() == null,
                "Publication receipt does not match the stored owner post");
        post = detail.post();
        initialComments = detail.commentCount();
        round = 2;
        verified = false;
        modelRequest = null;
        write(output.resolve("owner-forward-ready.json"), Map.of("postId", post.id()));
    }

    private String replyText() {
        return round == 1 ? REPLY : OWNER_REPLY;
    }

    synchronized boolean verify() throws IOException {
        require(failure == null && requests <= round, "Private model request failed: " + failure);
        if (verified) return true;
        var archive = ArchiveService.store(server).load(scene.owner(), scene.stableId());
        if (archive.isEmpty()) return false;
        var replies = archive.get().records().stream().filter(record -> replyText().equals(record.text())).toList();
        if (replies.isEmpty()) return false;
        var references = archive.get().records().stream().filter(record -> record.event() != null
                && post.id().equals(record.event().postId())).toList();
        require(replies.size() == 1 && references.size() == 1 && requests == round && modelRequest != null
                && references.getFirst().event().kind() == ArchiveEventKind.SPACE_POST_FORWARDED
                && references.getFirst().source() == ArchiveSource.ONLINE_PHONE_SPACE_FORWARD
                && references.getFirst().role() == ArchiveRole.PLAYER && references.getFirst().text().isEmpty()
                && replies.getFirst().source() == ArchiveSource.ONLINE_PHONE_SPACE_FORWARD
                && replies.getFirst().role() == ArchiveRole.MAID
                && references.getFirst().messageId().equals(replies.getFirst().relatedMessageId()),
                "The archive did not store a single typed reference and its corresponding private reply");
        require(store().detail(SpaceSubject.player(scene.owner()), post.id()).orElseThrow().commentCount() == initialComments,
                "A private reaction changed the public discussion");
        var history = maid.getAiChatManager().getHistory().getDeque();
        require(history.stream().noneMatch(message -> message.message().contains(post.text())
                || message.message().contains(MaidSpacePrivacyFixtureServer.NEW_TEXT) || message.message().contains(REPLY)
                || message.message().contains(OWNER_REPLY)),
                "The private request or reply entered model history");
        write(output.resolve(round == 1 ? "forward-server.json" : "owner-forward-server.json"),
                new Receipt(post.id().toString(), requests, references.getFirst().messageId(),
                        replies.getFirst().messageId(), initialComments, modelRequest));
        if (round == 2) beforeMissing = archive.get().records().stream().toList();
        verified = true;
        return true;
    }

    synchronized void verifyDenied(UUID missing) throws IOException {
        require(round == 2 && verified && requests == 2 && failure == null,
                "Expected exactly two successful model requests after the denied forwards");
        require(store().detail(SpaceSubject.player(scene.owner()), missing).isEmpty(),
                "The missing post unexpectedly exists");
        var records = ArchiveService.store(server).load(scene.owner(), scene.stableId()).orElseThrow().records();
        require(beforeMissing.equals(records) && records.stream()
                .filter(record -> record.source() == ArchiveSource.ONLINE_PHONE_SPACE_FORWARD).count() == 4,
                "Denied forwards changed the private archive or successful turns were duplicated");
        require(visitorArchive.equals(visitorArchiveRecords()), "The visitor's denied forward changed their archive");
        write(output.resolve("forward-denied-server.json"), Map.of("missingPostId", missing,
                "requestCount", requests, "archiveRecords", records.size()));
    }

    private List<ArchiveRecord> visitorArchiveRecords() {
        return ArchiveService.store(server).load(scene.visitor(), scene.stableId())
                .map(archive -> List.copyOf(archive.records())).orElseGet(List::of);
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
