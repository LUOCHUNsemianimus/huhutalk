package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Two real clients, with fixed synthetic microphone input; no hardware recording is exercised. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidPlayerVoiceAcceptanceDriver {
    private static final String PROFILE = "no-maid-player-voice";
    private static final long TIMEOUT = 180_000_000_000L, RETRY = 500_000_000L;
    private static final List<String> trace = new ArrayList<>();
    private static long started, nextRequest;
    private static String role;
    private static UUID self, peer, request;
    private static Object connection;
    private static byte[] wav, downloaded;
    private static String hash;
    private static PlayerVoiceMessage message;
    private static CompletableFuture<PlayerVoiceMessageClient.HistoryResult> history;
    private static CompletableFuture<byte[]> read;
    private static PhoneVoicePlayer player;
    private static VoiceMessageRef ref;
    private static int phase;
    private static boolean finished, uploadOk, historyOk, readOk, playbackOk;

    private NoMaidPlayerVoiceAcceptanceDriver() {}

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void tick(ClientTickEvent.Post event) {
        if (!PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            require(System.nanoTime() - started < TIMEOUT, "timeout phase=" + phase);
            if (role == null) {
                role = System.getProperty("huhutalk.playerChatSmokeRole");
                require("Alice".equals(role) || "Bob".equals(role), "invalid role=" + role);
                require(System.getProperty("huhutalk.playerChatSmokeOutput") != null && !System.getProperty("huhutalk.playerChatSmokeOutput").isBlank(), "missing output");
                require(ModList.get().isLoaded("huhutalk") && !ModList.get().isLoaded("touhou_little_maid"), "mod precondition");
                wav = syntheticWav();
                var info = VoiceAudioInfo.parseWav(wav);
                hash = VoiceUploadProtocol.sha256Hex(wav);
                require(info.durationMillis() == 2000 && info.byteSize() == wav.length && VoiceUploadProtocol.chunkCount(wav.length) > 1, "fixture audio invalid");
                trace.add("fixed synthetic microphone input: 2 s, 16 kHz mono 16-bit PCM, 440 Hz; bytes=" + wav.length + " sha256=" + hash + " chunks=" + VoiceUploadProtocol.chunkCount(wav.length));
            }
            if (mc.player == null || mc.level == null || mc.getConnection() == null) {
                require(connection == null, "connection lost");
                return;
            }
            if (self == null) {
                require(mc.player.getGameProfile().getName().equals("Huhu" + role), "identity mismatch");
                self = mc.player.getUUID(); connection = mc.getConnection();
                trace.add("connected Huhu" + role + " UUID=" + self + "; HuhuTalk loaded; maid absent");
                if (role.equals("Bob")) PlayerConversationClient.addVoiceDeliveryListener(NoMaidPlayerVoiceAcceptanceDriver::delivery);
            }
            require(connection == mc.getConnection() && self.equals(mc.player.getUUID()), "connection or identity changed");
            if (peer == null) {
                String peerName = role.equals("Alice") ? "HuhuBob" : "HuhuAlice";
                var found = mc.getConnection().getOnlinePlayers().stream().filter(p -> p.getProfile().getName().equals(peerName)).findFirst();
                if (found.isEmpty()) return;
                peer = found.get().getProfile().getId();
                require(!peer.equals(self), "peer is self");
                trace.add("online peer=" + peerName + " UUID=" + peer);
                if (role.equals("Bob")) {
                    Files.createDirectories(signal().getParent());
                    Files.writeString(signal(), "Bob connected and delivery listener installed\n");
                }
            }
            if (role.equals("Alice")) alice(mc); else bob(mc);
        } catch (Throwable e) {
            trace.add("failure phase=" + phase + ": " + e);
            finish(mc, e.toString());
        }
    }

    private static Path signal() {
        return Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")).getParent().resolve("bob").resolve("voice-ready.signal");
    }
    private static void delivery(PlayerVoiceMessageClient.NewVoice event) {
        if (peer == null || !peer.equals(event.peer())) return;
        require(message == null, "duplicate online delivery");
        message = event.message();
        validate(message, peer);
        trace.add("actual online delivery peer=" + event.peer() + " metadata=" + message);
    }
    private static void alice(Minecraft mc) {
        if (phase == 0 && Files.exists(signal())) {
            request = UUID.randomUUID();
            require(PlayerVoiceMessageClient.upload(request, peer, wav), "upload unavailable");
            trace.add("upload request=" + request + " peer=" + peer); phase = 1;
        }
        for (var result : PlayerVoiceMessageClient.drainResults()) {
            if (!result.requestId().equals(request)) continue;
            require(phase == 1 && result.peer().equals(peer) && result.status() == PlayerVoiceMessageClient.Status.SUCCESS && result.message() != null, "upload failed: " + result);
            validate(result.message(), self);
            trace.add("server commit receipt=" + result);
            uploadOk = true; finish(mc, "server commit verified");
        }
    }
    private static boolean phoneReady() throws ReflectiveOperationException {
        for (String name : List.of("transTween", "launchActive", "containerAnim")) {
            var field = PhoneOverlay.class.getDeclaredField(name);
            field.setAccessible(true);
            Object value = field.get(null);
            if (name.equals("transTween") && value != null || name.equals("launchActive") && (boolean) value
                    || name.equals("containerAnim") && !value.toString().equals("IDLE")) return false;
        }
        return true;
    }

    private static void bob(Minecraft mc) throws Exception {
        if (phase == 0 && message != null) { phase = 1; nextRequest = 0; }
        if (phase == 1 && history == null && System.nanoTime() >= nextRequest) {
            history = PlayerVoiceMessageClient.history(peer, 0, 1);
            trace.add("history request peer=" + peer + " cursor=0 limit=1");
        }
        if (phase == 1 && history != null && history.isDone()) {
            try {
                var page = history.join();
                require(!page.end() && page.nextCursor() == message.sequence() && message.sequence() == 1, "history cursor mismatch: " + page);
                require(PlayerVoiceMessageClient.messages(peer).equals(List.of(message)), "history metadata mismatch");
                trace.add("actual history page=" + page + " metadata=" + message);
                historyOk = true; phase = 2;
            } catch (java.util.concurrent.CompletionException e) {
                trace.add("history request retry: " + e.getCause()); nextRequest = System.nanoTime() + RETRY;
            }
            history = null;
        }
        if (phase == 2) { read = PlayerVoiceMessageClient.read(peer, message.messageId()); phase = 3; }
        if (phase == 3 && read.isDone()) {
            downloaded = read.join();
            require(Arrays.equals(wav, downloaded) && VoiceUploadProtocol.sha256Hex(downloaded).equals(message.contentHash()), "download bytes differ");
            trace.add("participant read bytes=" + downloaded.length + " sha256=" + VoiceUploadProtocol.sha256Hex(downloaded));
            readOk = true; phase = 4;
        }
        if (phase == 4 && mc.screen == null) {
            if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
            if (!PhoneOverlay.isVisible()) return;
            var page = new ChatPage(peer, "HuhuAlice");
            PhoneOverlay.pushPage(page);
            require(PhoneOverlay.getCurrentPage() == page, "phone page not current");
            ref = new VoiceMessageRef(message.messageId().toString(), message.contentHash(), message.byteSize(), message.durationMillis(), "player");
            var f = ChatPage.class.getDeclaredField("voicePlayer"); f.setAccessible(true);
            player = (PhoneVoicePlayer) f.get(page); phase = 5;
        }
        if (phase == 5 && phoneReady()) {
            ChatPage page = (ChatPage) PhoneOverlay.getCurrentPage();
            var messagesField = ChatPage.class.getDeclaredField("messages"); messagesField.setAccessible(true);
            var messages = (List<?>) messagesField.get(page);
            if (messages.isEmpty()) return;
            Object last = messages.get(messages.size() - 1);
            var voiceMethod = last.getClass().getDeclaredMethod("voice"); voiceMethod.setAccessible(true);
            if (!ref.equals(voiceMethod.invoke(last))) return;
            var inputTop = ChatPage.class.getDeclaredMethod("inputTop", int.class); inputTop.setAccessible(true);
            var metrics = ChatPage.class.getDeclaredMethod("voiceBubbleMetrics", net.minecraft.client.gui.Font.class, int.class, int.class, int.class, last.getClass()); metrics.setAccessible(true);
            Object box = metrics.invoke(page, mc.font, 0, (int) inputTop.invoke(page, 0) - 6, PhoneOverlay.getPhoneWidth(), last);
            int[] values = new int[4]; int i = 0;
            for (String name : List.of("left", "top", "width", "height")) { var f = box.getClass().getDeclaredField(name); f.setAccessible(true); values[i++] = (int) f.get(box); }
            double x = values[0] + values[2] / 2.0, y = values[1] + values[3] / 2.0 + PhoneOverlay.getStatusBarHeight();
            PhoneOverlay.handlePhoneLocalMouse(x, y, 0, org.lwjgl.glfw.GLFW.GLFW_PRESS);
            PhoneOverlay.handlePhoneLocalMouse(x, y, 0, org.lwjgl.glfw.GLFW.GLFW_RELEASE);
            trace.add("clicked shared voice bubble"); phase = 6;
        }
        if (phase == 6) {
            var state = player.stateFor(ref);
            if (state == VoicePlaybackSession.State.FAILED) throw new IllegalStateException("shared player FAILED while decoding/opening audio device; inspect client log for device details");
            if (state == VoicePlaybackSession.State.PLAYING) {
                trace.add("shared player PLAYING positionMillis=" + player.positionMillis());
                PhoneOverlay.popPage();
                PhoneVoicePlayer.tickActive();
                require(PhoneOverlay.getCurrentPage() != null && player.stateFor(ref) == VoicePlaybackSession.State.IDLE, "player not released on leaving page");
                trace.add("left phone page; shared player IDLE and released");
                playbackOk = true; finish(mc, "playback and page release verified");
            }
        }
    }
    private static void validate(PlayerVoiceMessage m, UUID sender) {
        require(m.sender().equals(sender) && m.sequence() == 1 && m.timestampMillis() > 0 && m.byteSize() == wav.length
                && m.durationMillis() == 2000 && m.contentHash().equals(hash), "voice metadata mismatch: " + m);
    }
    private static byte[] syntheticWav() {
        int samples = 32000, bytes = samples * 2;
        ByteBuffer b = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + bytes).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        b.putInt(16).putShort((short) 1).putShort((short) 1).putInt(16000).putInt(32000).putShort((short) 2).putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
        for (int i = 0; i < samples; i++) b.putShort((short) Math.round(3000 * Math.sin(2 * Math.PI * 440 * i / 16000)));
        return b.array();
    }
    private static void require(boolean ok, String reason) { if (!ok) throw new IllegalStateException(reason); }
    private static void finish(Minecraft mc, String reason) {
        if (finished) return;
        finished = true;
        try {
            Path dir = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); Files.createDirectories(dir);
            var gson = new GsonBuilder().setPrettyPrinting().create();
            Map<String, Boolean> outcomes = "Alice".equals(role) ? Map.of("alice-voice-upload", uploadOk)
                    : Map.of("bob-voice-history", historyOk, "bob-voice-read", readOk, "bob-voice-playback", playbackOk);
            Map<String, Object> checks = new LinkedHashMap<>();
            for (var entry : outcomes.entrySet()) {
                String file = entry.getKey() + ".json";
                Files.writeString(dir.resolve(file), gson.toJson(Map.of("ok", entry.getValue(), "reason", reason, "trace", trace)));
                checks.put(entry.getKey(), Map.of("status", entry.getValue() ? "passed" : "failed", "evidence", List.of(file)));
            }
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks)));
        } catch (Throwable e) { System.err.println("Voice acceptance receipt failed: " + e); }
        finally { mc.stop(); }
    }
}
