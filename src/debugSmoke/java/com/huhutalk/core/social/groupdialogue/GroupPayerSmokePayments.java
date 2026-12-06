package com.huhutalk.core.social.groupdialogue;

import com.huhutalk.core.social.GroupDialogueScheduler;
import com.huhutalk.core.voice.QwenTtsClient;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

public final class GroupPayerSmokePayments {
    private final Path storage;
    private final ServerPlayer peer;
    private final URI endpoint;
    private GroupPaymentService service;
    private GroupProviderTransport selected;
    private boolean displaced;

    public GroupPayerSmokePayments(Path storage, ServerPlayer peer, URI endpoint) {
        this.storage = storage;
        this.peer = peer;
        this.endpoint = requireLoopback(endpoint);
    }

    public GroupPaymentService open(GroupPaymentService.Authority production) throws IOException {
        var authority = new GroupPaymentService.Authority() {
            @Override public Optional<UUID> credentialOwner(Object connection) {
                return production.credentialOwner(connection);
            }

            @Override public Optional<UUID> paymentOwner(Object connection) {
                if (connection == peer && peer.server.isSameThread()
                        && peer.server.getPlayerList().getPlayer(peer.getUUID()) == peer
                        && peer.connection.getConnection().isConnected()) return Optional.of(peer.getUUID());
                return production.paymentOwner(connection);
            }

            @Override public boolean maySponsor(UUID group, UUID player) {
                return production.maySponsor(group, player);
            }

            @Override public boolean maySend(GroupDialogueScheduler.Request request,
                                             GroupPaymentService.Stage stage, UUID maid) {
                return production.maySend(request, stage, maid);
            }
        };
        // Bootstrap on disk with a private fixture token, then reopen with normal management authority.
        Object seed = new Object();
        var bootstrap = new GroupPaymentService.Authority() {
            @Override public Optional<UUID> credentialOwner(Object connection) {
                return connection == seed ? Optional.of(peer.getUUID()) : Optional.empty();
            }
            @Override public boolean maySponsor(UUID group, UUID player) { return false; }
            @Override public boolean maySend(GroupDialogueScheduler.Request request,
                                             GroupPaymentService.Stage stage, UUID maid) { return false; }
        };
        try (var payments = GroupPaymentService.open(storage, bootstrap, Clock.systemUTC(), null)) {
            if (!payments.status(seed, GroupPaymentService.Slot.LLM).present()) {
                payments.set(seed, GroupPaymentService.Slot.LLM, "dashscope-llm", key("peer", "llm"));
            }
            if (!payments.status(seed, GroupPaymentService.Slot.TTS).present()) {
                payments.set(seed, GroupPaymentService.Slot.TTS, "dashscope-tts", key("peer", "tts"));
            }
        }
        service = GroupPaymentService.open(storage, authority, Clock.systemUTC(), null);
        return service;
    }

    public static void seed(GroupPaymentService service, Object owner, String label) throws IOException {
        service.set(owner, GroupPaymentService.Slot.LLM, "dashscope-llm", key(label, "llm"));
        service.set(owner, GroupPaymentService.Slot.TTS, "dashscope-tts", key(label, "tts"));
    }

    public static String key(String label, String service) {
        return "fixture-only-group-payer-" + label + "-" + service;
    }

    public GroupProviderTransport transport(GroupProviderTransport.VoiceAuthority voices) {
        var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        var tts = new QwenTtsClient(http, endpoint.resolve("/tts"),
                GroupPayerSmokePayments::requireLoopback, () -> null);
        selected = new GroupProviderTransport(service, voices, endpoint.resolve("/llm"), tts, null);
        return selected;
    }

    public void isolateReplyEndpoint(boolean block) throws IOException {
        if (!"group-dialogue-payer".equals(System.getProperty("huhutalk.acceptanceProfile"))
                || !Boolean.getBoolean("huhutalk.acceptanceVideoReplyAccountingOnly")
                || !peer.server.isSameThread() || selected == null) {
            throw new IllegalStateException("Unexpected video accounting transport");
        }
        if (block == displaced) return;
        if (block && (peer.server.getPlayerList().getPlayer(peer.getUUID()) != peer
                || !peer.connection.getConnection().isConnected()
                || !peer.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                    .toAbsolutePath().normalize().equals(
                        Path.of(System.getProperty("huhutalk.voiceBubbleSmokeWorld")).toAbsolutePath().normalize()))) {
            throw new IllegalStateException("Unexpected video accounting world or peer");
        }
        URI original = endpoint.resolve("/llm");
        URI invalid = URI.create("http:/fixture-reply-not-sent");
        try {
            var field = GroupProviderTransport.class.getDeclaredField("llmEndpoint");
            field.setAccessible(true);
            if (!(block ? original : invalid).equals(field.get(selected))) {
                throw new IllegalStateException("Unexpected fixture endpoint");
            }
            if (block) {
                try {
                    java.net.http.HttpRequest.newBuilder(invalid).build();
                    throw new IllegalStateException("Negative URI can build an HTTP request");
                } catch (IllegalArgumentException expected) {
                    // The production builder rejects this URI before any network dispatch.
                }
            }
            URI replacement = block ? invalid : original;
            field.set(selected, replacement);
            displaced = block;
            if (!replacement.equals(field.get(selected))) {
                throw new IllegalStateException("Fixture endpoint readback failed");
            }
        } catch (ReflectiveOperationException failure) {
            throw new IOException("Cannot isolate fixture reply endpoint", failure);
        }
    }

    private static URI requireLoopback(URI uri) {
        if (!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost())) {
            throw new IllegalArgumentException("Fixture requires an IPv4 loopback HTTP endpoint");
        }
        return uri;
    }
}
