package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.client.chat.PlayerTextMessageClient;
import com.huhutalk.client.contact.PlayerContactClient;
import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.common.contact.PlayerContactProtocol.Status;
import com.huhutalk.network.S2CPlayerContactPacket;
import com.huhutalk.network.S2CPlayerTextPacket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Isolated, client-thread-only two-player fixture; no phone page consumes its events. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidPlayerChatAcceptanceDriver {
    private static final long TIMEOUT = 180_000_000_000L;
    private static final long THROTTLE = 500_000_000L;
    private static final UUID UNKNOWN = UUID.fromString("dbe58bc2-b5b2-4f1a-90b5-7c813a5d0111");
    private static final String ALICE_TEXT = "fixture-alice-message-03d";
    private static final String BOB_TEXT = "fixture-bob-message-03d";
    private static final List<String> trace = new ArrayList<>();
    private static long started, nextRequest;
    private static int phase;
    private static boolean finished, contactOk, deliveryOk, historyOk, sent, retry, retryAck;
    private static long historyCursor;
    private static String role, peerName;
    private static UUID self, peer, contactRequest, sendRequest, historyRequest;
    private static PlayerTextMessage sentMessage, deliveredMessage;

    private NoMaidPlayerChatAcceptanceDriver() {}

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void tick(ClientTickEvent.Post event) {
        if (System.getProperty("huhutalk.playerChatSmokeRole") == null || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            require(System.nanoTime() - started < TIMEOUT, "timeout at phase " + phase);
            if (role == null) {
                role = System.getProperty("huhutalk.playerChatSmokeRole");
                require(role.equals("Alice") || role.equals("Bob"), "invalid role " + role);
                require(System.getProperty("huhutalk.playerChatSmokeOutput") != null
                        && !System.getProperty("huhutalk.playerChatSmokeOutput").isBlank(), "missing output directory");
                require(ModList.get().isLoaded("huhutalk") && !ModList.get().isLoaded("touhou_little_maid"), "mod precondition failed");
                peerName = role.equals("Alice") ? "HuhuBob" : "HuhuAlice";
                trace.add("role=" + role + ", maid absent, HuhuTalk loaded");
            }
            if (mc.player == null || mc.level == null || mc.getConnection() == null) return;
            if (self == null) {
                require(mc.player.getGameProfile().getName().equals("Huhu" + role), "unexpected player name");
                require(PlayerContactClient.available(), "contact channel unavailable");
                self = mc.player.getUUID();
                trace.add("connected as Huhu" + role + " UUID=" + self);
            }
            for (var p : PlayerContactClient.drainEvents()) contactEvent(p);
            for (var e : PlayerTextMessageClient.drainEvents()) textEvent(e);
            long now = System.nanoTime();
            if (phase <= 7 && contactRequest == null && now >= nextRequest) {
                contactRequest = switch (phase) {
                    case 0 -> PlayerContactClient.online(peerName, 0);
                    case 1, 5 -> PlayerContactClient.add(peer);
                    case 2, 4, 6 -> PlayerContactClient.saved(0);
                    case 3 -> PlayerContactClient.remove(peer);
                    case 7 -> PlayerContactClient.add(self);
                    default -> null;
                };
                require(contactRequest != null, "contact request could not be sent");
                trace.add("contact request phase=" + phase + " id=" + contactRequest);
                nextRequest = now + THROTTLE;
            } else if (phase == 8 && contactRequest == null && now >= nextRequest) {
                contactRequest = PlayerContactClient.add(UNKNOWN);
                require(contactRequest != null, "unknown contact request could not be sent");
                nextRequest = now + THROTTLE;
            }
            if (phase == 9) {
                contactOk = true;
                if (!sent && (role.equals("Alice") || deliveredMessage != null)) {
                    sendRequest = UUID.randomUUID();
                    require(PlayerTextMessageClient.send(sendRequest, peer, ownText()), "text send channel unavailable");
                    trace.add("send request=" + sendRequest + " peer=" + peer + " text=" + ownText());
                    sent = true;
                }
                if (sentMessage != null && deliveredMessage != null && !retry) {
                    validateMessages();
                    require(PlayerTextMessageClient.messages(peer).size() == 2, "local conversation size before retry");
                    require(PlayerTextMessageClient.send(sendRequest, peer, ownText()), "retry could not be sent");
                    trace.add("repeated send request=" + sendRequest);
                    retry = true;
                    nextRequest = now + THROTTLE;
                }
                if (retryAck) {
                    require(PlayerTextMessageClient.messages(peer).equals(expectedMessages()), "retry changed local history");
                    deliveryOk = true;
                    // Clear only client cache so the history event exposes the actual persisted page.
                    PlayerTextMessageClient.onConnectionReset();
                    phase = 10;
                    requestHistoryPage();
                }
            }
            if (phase == 11) {
                historyRequest = UUID.randomUUID();
                require(PlayerTextMessageClient.history(historyRequest, UNKNOWN, 0, 100), "unknown history request failed locally");
                trace.add("unknown history request=" + historyRequest);
                phase = 12;
            }
            if (phase == 13) {
                historyOk = true;
                finish(mc, "all checks passed");
            }
        } catch (Throwable error) {
            trace.add("failure: " + error);
            finish(mc, error.toString());
        }
    }

    private static void contactEvent(S2CPlayerContactPacket p) {
        if (!p.requestId().equals(contactRequest)) return;
        trace.add("contact response phase=" + phase + " " + p);
        contactRequest = null;
        if (p.status() == Status.RATE_LIMITED) { nextRequest = System.nanoTime() + THROTTLE; return; }
        if (phase == 7) require(p.status() == Status.INVALID_REQUEST, "self contact was not rejected");
        else if (phase == 8) require(p.status() == Status.UNKNOWN_PLAYER, "unknown contact was not rejected");
        else require(p.status() == Status.OK, "contact request failed: " + p.status());
        if (phase == 0) {
            var matches = p.entries().stream().filter(e -> e.name().equals(peerName)).toList();
            if (matches.isEmpty()) { nextRequest = System.nanoTime() + THROTTLE; return; }
            require(matches.size() == 1, "ambiguous online peer");
            peer = matches.get(0).id();
            require(!peer.equals(self), "peer is self");
        }
        if (phase == 2 || phase == 4 || phase == 6) {
            boolean found = p.entries().stream().anyMatch(e -> e.id().equals(peer) && e.name().equals(peerName));
            require(found == (phase != 4), "saved contacts did not reflect operation");
        }
        phase++;
    }

    private static void textEvent(PlayerTextMessageClient.Event e) {
        if (e.kind() == S2CPlayerTextPacket.Kind.DELIVERY) {
            if (peer == null || !peer.equals(e.peer())) return;
        } else if (e.kind() == S2CPlayerTextPacket.Kind.SEND) {
            if (!e.requestId().equals(sendRequest)) return;
        } else if (e.kind() == S2CPlayerTextPacket.Kind.HISTORY) {
            if (!e.requestId().equals(historyRequest)) return;
        } else return;
        trace.add("text event " + e);
        require(e.status() == S2CPlayerTextPacket.Status.OK || (phase == 12
                && e.status() == S2CPlayerTextPacket.Status.UNKNOWN_PLAYER), "text error " + e.status());
        if (e.kind() == S2CPlayerTextPacket.Kind.DELIVERY) {
            require(e.messages().size() == 1, "unexpected delivery shape");
            PlayerTextMessage message = e.messages().get(0);
            require(message.sender().equals(peer) && message.text().equals(peerText())
                    && message.sequence() == (role.equals("Alice") ? 2 : 1), "delivery contents mismatch");
            if (deliveredMessage != null) require(deliveredMessage.equals(message), "delivery identity changed");
            deliveredMessage = message;
        } else if (e.kind() == S2CPlayerTextPacket.Kind.SEND) {
            require(e.peer().equals(peer), "send receipt peer mismatch");
            if (!retry) {
                require(sentMessage == null && e.messages().size() == 1, "initial send receipt must contain one new message");
                sentMessage = e.messages().get(0);
                require(sentMessage.sender().equals(self) && sentMessage.text().equals(ownText())
                        && sentMessage.sequence() == (role.equals("Alice") ? 1 : 2), "send contents mismatch");
            } else {
                require(!retryAck && e.messages().isEmpty(), "retry receipt must contain no new message");
                retryAck = true;
            }
        } else if (phase == 10) {
            require(e.peer().equals(peer), "persisted history peer mismatch");
            if (historyCursor < 2) {
                long expectedCursor = historyCursor + 1;
                require(e.nextCursor() == expectedCursor && e.mayHaveMore(), "persisted history page cursor mismatch");
                PlayerTextMessage expected = expectedMessages().get((int) historyCursor);
                require(e.messages().isEmpty() || (e.messages().size() == 1 && e.messages().get(0).equals(expected)),
                        "persisted history new message mismatch");
                var cached = PlayerTextMessageClient.messages(peer);
                require(cached.contains(expected), "persisted history missing from cache");
                require(expectedMessages().containsAll(cached), "unexpected cached history message");
                historyCursor = e.nextCursor();
                requestHistoryPage();
            } else {
                require(e.nextCursor() == historyCursor && !e.mayHaveMore() && e.messages().isEmpty(),
                        "persisted history did not end after two messages");
                require(PlayerTextMessageClient.messages(peer).equals(expectedMessages()), "persisted history identity or order mismatch");
                phase = 11;
            }
        } else {
            require(phase == 12 && e.peer().equals(UNKNOWN) && e.status() == S2CPlayerTextPacket.Status.UNKNOWN_PLAYER
                    && e.messages().isEmpty(), "unknown conversation was not rejected");
            phase = 13;
        }
    }

    private static void requestHistoryPage() {
        historyRequest = UUID.randomUUID();
        require(PlayerTextMessageClient.history(historyRequest, peer, historyCursor, 1), "history channel unavailable");
        trace.add("history request=" + historyRequest + " peer=" + peer + " cursor=" + historyCursor);
    }

    private static List<PlayerTextMessage> expectedMessages() {
        return role.equals("Alice") ? List.of(sentMessage, deliveredMessage) : List.of(deliveredMessage, sentMessage);
    }

    private static void validateMessages() {
        require(deliveredMessage.sender().equals(peer), "delivery peer mismatch");
        require(!sentMessage.messageId().equals(deliveredMessage.messageId()), "message IDs collide");
    }
    private static String ownText() { return role.equals("Alice") ? ALICE_TEXT : BOB_TEXT; }
    private static String peerText() { return role.equals("Alice") ? BOB_TEXT : ALICE_TEXT; }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }

    private static void finish(Minecraft mc, String reason) {
        if (finished) return;
        finished = true;
        try {
            String output = System.getProperty("huhutalk.playerChatSmokeOutput");
            require(output != null && !output.isBlank(), "missing output directory");
            Path dir = Path.of(output); Files.createDirectories(dir);
            String key = role == null ? "invalid" : role.toLowerCase(Locale.ROOT);
            var gson = new GsonBuilder().setPrettyPrinting().create();
            Map<String, Object> checks = new LinkedHashMap<>();
            for (var entry : Map.of("contact", contactOk, "delivery", deliveryOk, "history", historyOk).entrySet()) {
                String id = key + "-" + entry.getKey();
                String file = id + ".json";
                Files.writeString(dir.resolve(file), gson.toJson(Map.of("ok", entry.getValue(), "reason", reason, "trace", trace)));
                checks.put(id, Map.of("status", entry.getValue() ? "passed" : "failed", "evidence", List.of(file)));
            }
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", "no-maid-player-chat", "completed", true, "checks", checks)));
        } catch (Throwable error) {
            System.err.println("Player chat acceptance receipt failed: " + error);
        } finally { mc.stop(); }
    }
}
