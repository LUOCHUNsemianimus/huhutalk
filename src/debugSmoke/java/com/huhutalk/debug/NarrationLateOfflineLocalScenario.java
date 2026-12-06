package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.MaidStatus;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.chat.OfflineMessageQueue;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.core.supply.RemoteSupplyNarrative;
import com.huhutalk.core.supply.RemoteSupplySettings;
import com.huhutalk.network.C2SMaidChatPacket;
import com.sun.net.httpserver.HttpExchange;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huhutalk.debug.SocialAccountingLocalAcceptanceDriver.*;
import static com.huhutalk.debug.SocialAccountingLocalScenario.write;

final class NarrationLateOfflineLocalScenario {
    private static final String LATE = "s02-narration-late-no-delivery";
    private static final String OFFLINE = "s02-offline-player-redelivery";
    private static final String LATE_BODY = "Synthetic held supply narration s02";
    private static final String PLAYER_BODY = "Synthetic offline player request s02";
    private static final String REPLY = "Synthetic offline player redelivery s02";
    private static final int LATE_TOKENS = 71;
    private static final int PLAYER_TOKENS = 79;

    private enum Phase { LATE_HELD, LATE_SETTLING, WAIT_ONLINE, WAIT_OFFLINE, QUEUED, RETURNING }
    private record Wire(int ordinal, String peer, String model, String matchedText) {}
    private record ClientView(long lateBodies, long replies) {}

    private final SocialAccountingLocalScenario fixture;
    private final Path output;
    private final Map<String, Object> checks = new LinkedHashMap<>();
    private final UUID playerRequest = UUID.randomUUID();
    private final AtomicInteger hits = new AtomicInteger();
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile Phase phase = Phase.LATE_HELD;
    private volatile String httpError;
    private volatile Wire lateWire;
    private volatile Wire playerWire;
    private volatile int responses;
    private volatile ClientView clientView;
    private boolean packetSent;
    private volatile URI uri;
    private Restrictions originalPolicy;
    private Boolean originalReply;
    private Request held;
    private Request settled;
    private long observeUntil = -1;
    private int used;
    private CompoundTag savedMaid;
    private CompoundTag queuedEntry;
    private String archiveId;

    NarrationLateOfflineLocalScenario(SocialAccountingLocalScenario fixture, Path output) {
        this.fixture = fixture;
        this.output = output;
    }

    void start(URI endpoint) throws IOException {
        uri = endpoint;
        var owner = fixture.scope.owner();
        originalReply = RemoteSupplySettings.isReplyEnabled(owner);
        RemoteSupplySettings.setReplyEnabled(owner, true);
        var policy = fixture.policy();
        originalPolicy = policy.ownerRestrictions(owner);
        policy.setWorld(policy.world().withBudget(3, false, false));
        require(policy.effective(fixture.scope).privateChat() && policy.effective(fixture.scope).social(),
                "late_scope_not_ready");
        fixture.verifyLoopback();
        RemoteSupplyNarrative.injectOutOfSupplies(fixture.owner, fixture.maid);
    }

    boolean maidAbsent() {
        return phase == Phase.WAIT_OFFLINE || phase == Phase.QUEUED;
    }

    void clientTick(Minecraft minecraft) {
        String stableId = fixture.scope.maidId();
        var messages = ChatHistoryStorage.getMessages(stableId);
        clientView = new ClientView(messages.stream().filter(row -> !row.isPlayer() && LATE_BODY.equals(row.text())).count(),
                messages.stream().filter(row -> !row.isPlayer() && REPLY.equals(row.text())).count());
        if (phase == Phase.QUEUED && !packetSent && minecraft.getConnection() != null
                && NetworkRegistry.hasChannel(minecraft.getConnection(), C2SMaidChatPacket.TYPE.id())) {
            PacketDistributor.sendToServer(new C2SMaidChatPacket(stableId, PLAYER_BODY, false, false, null, playerRequest));
            packetSent = true;
        }
    }

    boolean tick() throws IOException {
        require(httpError == null, httpError);
        var rows = fixture.requests();
        var client = clientView;
        require(rows.size() <= 1 && hits.get() <= (phase == Phase.RETURNING ? 2 : 1)
                && (client == null || (client.lateBodies() == 0
                && client.replies() <= (phase == Phase.RETURNING ? 1 : 0))), "unexpected_duplicate_or_delivery");
        if (phase == Phase.LATE_HELD && lateWire != null && rows.size() == 1) {
            held = rows.getFirst();
            require(held.scope().equals(fixture.scope) && held.stage() == Stage.AUTONOMOUS_NARRATION
                    && held.reference().equals(held.id().toString()) && held.status() == Status.RESERVED
                    && held.dispatch().state() == DispatchState.UNKNOWN && held.dispatch().httpStatus() == null
                    && SITE.equals(held.dispatch().provider()) && MODEL.equals(held.dispatch().model())
                    && held.usage() == null && responses == 0 && fixture.used() == 1, "late_dispatch_not_held");
            fixture.policy().setOwnerRestrictions(fixture.scope.owner(), originalPolicy.withBlocked(Channel.PRIVATE_CHAT, true));
            require(!fixture.policy().effective(fixture.scope).privateChat(), "late_policy_not_revoked");
            phase = Phase.LATE_SETTLING;
            release.countDown();
        } else if (phase == Phase.LATE_SETTLING && responses == 1 && rows.size() == 1) {
            var row = rows.getFirst();
            if (row.usage() == null || row.status() == Status.RESERVED) return false;
            require(row.id().equals(held.id()) && row.scope().equals(held.scope()) && row.stage() == held.stage()
                    && row.reference().equals(held.reference()) && row.status() == Status.UNKNOWN
                    && "transport_finished".equals(row.result()) && row.dispatch().state() == DispatchState.RESPONDED
                    && Integer.valueOf(200).equals(row.dispatch().httpStatus())
                    && SITE.equals(row.dispatch().provider()) && MODEL.equals(row.dispatch().model())
                    && row.usage().totalTokens() == LATE_TOKENS && fixture.used() == 1
                    && !fixture.policy().effective(fixture.scope).privateChat(), "late_receipt_mismatch");
            if (observeUntil < 0) observeUntil = fixture.server.getTickCount() + 40;
            if (fixture.server.getTickCount() < observeUntil || client == null) return false;
            settled = row;
            used = fixture.used();
            save(LATE, "passed", Map.of("held", held, "settled", settled, "wire", lateWire,
                    "ownerPrivateChatRevoked", true, "client", client));
            fixture.policy().setOwnerRestrictions(fixture.scope.owner(), originalPolicy);
            require(fixture.policy().effective(fixture.scope).privateChat(), "late_policy_not_restored");
            fixture.policy().setWorld(fixture.policy().world().withBudget(3, false, true));
            phase = Phase.WAIT_ONLINE;
        }

        if (settled == null) return false;
        require(rows.equals(List.of(settled)) && fixture.used() == used
                && fixture.policy().world().budgetPaused(), "offline_changed_world_accounting");
        String id = fixture.scope.maidId();
        var queue = OfflineMessageQueue.get(fixture.server);
        var contact = MaidContactBook.get(fixture.server).getEntry(id);
        if (contact == null) return false;
        require(contact.getOwnerUuid().equals(fixture.scope.owner().toString()), "contact_owner_changed");
        if (phase == Phase.WAIT_ONLINE && contact.getStatus() == MaidStatus.ONLINE) {
            require(queue.count(id) == 0, "existing_offline_queue");
            savedMaid = fixture.maid.saveWithoutId(new CompoundTag());
            phase = Phase.WAIT_OFFLINE;
            fixture.maid.discard();
        } else if (phase == Phase.WAIT_OFFLINE && contact.getStatus() == MaidStatus.OFFLINE) {
            phase = Phase.QUEUED;
        } else if (phase == Phase.QUEUED && queue.count(id) > 0) {
            require(contact.getStatus() == MaidStatus.OFFLINE && queue.count(id) == 1, "offline_queue_count_or_contact");
            queuedEntry = queue.save(new CompoundTag(), fixture.server.registryAccess())
                    .getCompound("queues").getCompound(id).getCompound("0");
            require(PLAYER_BODY.equals(queuedEntry.getString("message"))
                    && fixture.scope.owner().toString().equals(queuedEntry.getString("playerUuid"))
                    && fixture.owner.getName().getString().equals(queuedEntry.getString("playerName")), "offline_queue_entry_mismatch");
            var archived = ArchiveService.store(fixture.server).load(fixture.scope.owner(), id).orElseThrow()
                    .records().stream().filter(row -> row.role() == ArchiveRole.PLAYER && PLAYER_BODY.equals(row.text())).toList();
            require(archived.size() == 1, "offline_archive_entry_mismatch");
            archiveId = archived.getFirst().messageId();

            var maid = new EntityMaid(fixture.server.overworld());
            maid.load(savedMaid);
            require(id.equals(MaidStableIdHelper.getOrCreateStableId(maid)) && maid.isOwnedBy(fixture.owner)
                    && maid.getUUID().equals(fixture.maid.getUUID()), "restored_maid_identity_mismatch");
            fixture.maid = maid;
            fixture.verifyLoopback();
            phase = Phase.RETURNING;
            require(fixture.server.overworld().addFreshEntity(maid), "restored_maid_join_failed");
            observeUntil = -1;
        } else if (phase == Phase.RETURNING && contact.getStatus() == MaidStatus.ONLINE
                && queue.count(id) == 0 && responses == 2 && client != null && client.replies() == 1) {
            if (observeUntil < 0) observeUntil = fixture.server.getTickCount() + 100;
            if (fixture.server.getTickCount() < observeUntil) return false;
            save(OFFLINE, "passed", Map.of("requestId", playerRequest, "scope", fixture.scope,
                    "queuedEntry", queuedEntry.toString(), "archiveId", archiveId, "wire", playerWire,
                    "client", client, "usedBeforeAndAfter", used, "receipt", settled,
                    "worldPaused", true, "queueAfter", queue.count(id)));
            return true;
        }
        return false;
    }

    void handle(HttpExchange exchange) {
        int ordinal = hits.incrementAndGet();
        try (exchange) {
            require(((ordinal == 1 && phase == Phase.LATE_HELD) || (ordinal == 2 && phase == Phase.RETURNING))
                    && "127.0.0.1".equals(exchange.getRemoteAddress().getAddress().getHostAddress())
                    && "POST".equals(exchange.getRequestMethod()) && uri.getPath().equals(exchange.getRequestURI().toString())
                    && "Bearer fixture".equals(exchange.getRequestHeaders().getFirst("Authorization")), "unexpected_loopback_request");
            byte[] bytes = exchange.getRequestBody().readNBytes(65_537);
            require(bytes.length <= 65_536, "loopback_request_too_large");
            var request = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            require(MODEL.equals(request.get("model").getAsString()), "loopback_model_mismatch");
            String expected = ordinal == 1 ? "没有能用的补给品"
                    : fixture.owner.getName().getString() + ": " + PLAYER_BODY;
            require(request.getAsJsonArray("messages").asList().stream().map(value -> value.getAsJsonObject())
                    .anyMatch(message -> "system".equals(message.get("role").getAsString())
                            && message.has("content") && message.get("content").toString().contains(expected)),
                    "fixture_body_missing_on_wire");
            var wire = new Wire(ordinal, "127.0.0.1", MODEL, expected);
            if (ordinal == 1) {
                lateWire = wire;
                require(release.await(15, TimeUnit.SECONDS) && phase == Phase.LATE_SETTLING, "late_release_timeout");
            } else {
                playerWire = wire;
            }
            int tokens = ordinal == 1 ? LATE_TOKENS : PLAYER_TOKENS;
            String content = ordinal == 1 ? LATE_BODY : REPLY;
            byte[] body = new Gson().toJson(Map.of("choices", List.of(Map.of("message",
                    Map.of("role", "assistant", "content", content), "finish_reason", "stop")), "usage",
                    Map.of("prompt_tokens", tokens - 1, "completion_tokens", 1, "total_tokens", tokens)))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.getResponseBody().close();
            responses = ordinal;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            httpError = "loopback_interrupted";
        } catch (IOException | RuntimeException error) {
            httpError = error instanceof FixtureFailure ? error.getMessage() : "loopback_handler_failed";
        }
    }

    void close() {
        if (originalReply != null) RemoteSupplySettings.setReplyEnabled(fixture.scope.owner(), originalReply);
        release.countDown();
    }

    void report(String failure) throws IOException {
        for (String key : List.of(LATE, OFFLINE)) {
            if (checks.containsKey(key)) continue;
            save(key, "failed", Map.of("failure", Objects.toString(failure, "incomplete"),
                    "phase", phase.name(), "httpHits", hits.get(), "responses", responses));
        }
        write(output, "acceptance.json", Map.of("schema", 1, "profile", PROFILE,
                "completed", failure == null, "checks", checks));
    }

    private void save(String key, String status, Map<String, Object> sample) throws IOException {
        write(output, key + ".json", sample);
        checks.put(key, Map.of("status", status, "evidence", List.of(key + ".json")));
    }
}
