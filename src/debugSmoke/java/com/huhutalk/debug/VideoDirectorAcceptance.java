package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.GroupVideoPayloads;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;

final class VideoDirectorAcceptance {
    private static final long INITIAL_QUIET_MS = 5500;
    private static final List<String> QUESTIONS = List.of(
            "你们都在干嘛呢？",
            "酒狐，你觉得小麦香还是面包香？",
            "酒狐，一加一等于几？",
            "酒狐，刚才那题要是再加一呢？",
            "我们来聊聊野餐。你们能现在自己出去吗？说说各自的打算。",
            "我刚挖到钻石啦！给这第一颗钻石取个名字，你们也可以接着聊。",
            "用轻快的语气笑一下，再跟我说声晚安。",
            "你们讨论下什么时候野餐吧。先问我哪天有空，等我回答后再商量。");
    private static final ConcurrentLinkedQueue<Map<String, Object>> NETWORK = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<Runnable> CLIENT = new ConcurrentLinkedQueue<>();
    private static final Map<String, TreeMap<Integer, byte[]>> AUDIO = new LinkedHashMap<>();
    private static volatile Path capture;
    private volatile long lastPacket;
    private volatile long lastAudio;
    private volatile long interruptSince;
    private volatile long followUpAt;
    private final MinecraftServer server;
    private final ServerPlayer owner;
    private final GroupChat.Group group;
    private final Path directory;
    private final List<Map<String, Object>> inputs = new ArrayList<>();
    private final long started = System.currentTimeMillis();
    private volatile boolean joined;
    private volatile boolean reopen;
    private volatile boolean interrupted;
    private volatile long nextAttempt;
    private int index;
    private final boolean clientSttOnly = Boolean.getBoolean("huhutalk.acceptanceClientStt");
    private final boolean inviteFocused = Boolean.getBoolean("huhutalk.acceptanceInviteFocused");
    private final List<String> questions = inviteFocused ? List.of(
            "请用[好奇]的语气问候我一声，然后轻笑一下。",
            "你们讨论下什么时候野餐吧。先问我哪天有空，等我回答后再商量。",
            "周六有空。你们觉得中午合适吗？") : QUESTIONS;
    private final List<Map<String, Object>> sttTest = new ArrayList<>();
    private volatile RuntimeException sttFailure;
    private java.util.UUID oldCall;
    private final boolean hangupOnly = "1".equals(System.getenv("HUHUTALK_TASK07_HANGUP"));
    private UUIDMarker hangup;
    private record UUIDMarker(java.util.UUID call, java.util.UUID operation) {}
    private volatile boolean allowInterrupt;

    static boolean enabled() { return Boolean.getBoolean("huhutalk.acceptanceVideoDirector"); }

    VideoDirectorAcceptance(MinecraftServer server, ServerPlayer owner, GroupChat.Group group, Path directory)
            throws IOException {
        this.server = server;
        this.owner = owner;
        this.group = group;
        this.directory = directory;
        capture = directory;
        instance = this;
        var key = System.getenv("HUHUTALK_TASK07_TTS_KEY");
        if (key == null || key.isBlank()) throw new IOException("Isolated speech provider credential unavailable");
        GroupChatScheduler.payments(server).set(owner, GroupPaymentService.Slot.TTS, "dashscope-tts", key);
        owner.getInventory().setItem(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        owner.getInventory().selected = 0;
        open();
    }

    private void open() {
        CLIENT.add(() -> {
            GroupVideoClient.openSelected(group.id(), false, group.members().stream()
                    .filter(member -> member.actor().kind() == GroupChat.Kind.MAID)
                    .map(member -> member.actor().id()).toList());
            PhoneOverlay.pushPage(VideoCallPage.forGroup(group.id(), group.name(), false));
        });
    }

    boolean sample() throws IOException {
        long now = System.currentTimeMillis();
        if (clientSttOnly) return sampleClientStt(now);
        if (hangupOnly) return sampleHangup(now);
        if (!joined && now - started > 25_000 && GroupVideoClient.callId() == null) {
            throw new IOException("Video fixture did not join the call");
        }
        if (followUpAt > 0 && now >= followUpAt) {
            followUpAt = 0;
            String text = "先停一下，黄金和钻石颜色有何不同？";
            inputs.add(Map.of("at", now, "text", text, "call", GroupVideoClient.callId().toString()));
            CLIENT.add(() -> GroupVideoClient.submitText(group.id(), text));
        }
        if (!joined || now < nextAttempt || now - lastPacket < INITIAL_QUIET_MS) return false;
        if (index < questions.size()) {
            String text = questions.get(index++);
            allowInterrupt = index == 6;
            if (allowInterrupt) interruptSince = now;
            nextAttempt = now + 19_000;
            inputs.add(Map.of("at", now, "text", text, "call", GroupVideoClient.callId().toString()));
            CLIENT.add(() -> GroupVideoClient.submitText(group.id(), text));
            return false;
        }
        if (inviteFocused && index == questions.size()) {
            if (AUDIO.isEmpty()) throw new IOException("No audio received from the invitation run");
            return true;
        }
        if (index == questions.size()) {
            index++;
            nextAttempt = now + 45_000;
            CLIENT.add(() -> GroupVideoClient.idleSettings(true, 1));
            return false;
        }
        if (!reopen) {
            reopen = true;
            index++;
            nextAttempt = now + 12_000;
            CLIENT.add(() -> GroupVideoClient.action(group.id(), GroupVideoPayloads.Action.HANGUP));
            return false;
        }
        if (index == questions.size() + 2) {
            index++;
            joined = false;
            nextAttempt = now + 12_000;
            open();
            return false;
        }
        var ledger = GroupChatScheduler.payments(server).ledger();
        boolean synthesized = ledger.stream().anyMatch(row -> row.call() != null
                && row.stage() == GroupPaymentService.Stage.SYNTHESIS
                && row.status() == GroupPaymentService.Status.SUCCEEDED);
        if (!synthesized || AUDIO.isEmpty()) throw new IOException("No genuine synthesized audio reached the client");
        return true;
    }

    private boolean sampleClientStt(long now) throws IOException {
        if (sttFailure != null) throw new IOException("Client STT fixture failed", sttFailure);
        if (!joined || now < nextAttempt) return false;
        long genuine = NETWORK.stream().map(row -> row.get("line"))
                .filter(GroupVideoPayloads.VisibleLine.class::isInstance)
                .map(GroupVideoPayloads.VisibleLine.class::cast)
                .filter(line -> line.text().toLowerCase(java.util.Locale.ROOT).contains("tell me what"))
                .count();
        if (index == 0 || index == 1 && genuine == 1 || index == 2 && genuine == 2) {
            var step = index++;
            oldCall = GroupVideoClient.callId();
            nextAttempt = now + 3500;
            CLIENT.add(() -> injectClientSpeech(step));
            return false;
        }
        if (index == 3) {
            if (GroupVideoClient.callId() != null) return false;
            joined = false;
            open();
            index = 4;
            return false;
        }
        return index == 4 && genuine == 2 && GroupVideoClient.callId() != null
                && !GroupVideoClient.callId().equals(oldCall)
                && GroupChatScheduler.payments(server).ledger().stream().noneMatch(
                        row -> row.stage() == GroupPaymentService.Stage.RECOGNITION);
    }

    private void injectClientSpeech(int step) {
        try {
            com.huhutalk.client.settings.HuhuTalkClientSettings.setCallMicrophone(
                    new com.huhutalk.client.settings.HuhuTalkClientSettings.CallMicrophone(step != 1, -42, 600));
            var key = com.huhutalk.event.ClientModEvents.QUICK_VOICE;
            var method = GroupVideoClient.class.getDeclaredMethod("observeMicrophoneActivity", byte[].class, boolean.class);
            method.setAccessible(true);
            if (step == 1) key.setDown(true);
            GroupVideoClient.tick();
            var file = Path.of(System.getProperty("huhutalk.acceptanceClientSttPcm"));
            byte[] audio = Files.readAllBytes(file);
            byte[] silence = new byte[640];
            // Send one short impulse to exercise rejection, then a real speech sample.
            if (step == 0) {
                for (int i = 0; i < 2; i++) method.invoke(null, java.util.Arrays.copyOfRange(audio, 12000, 12640), true);
                for (int i = 0; i < 40; i++) method.invoke(null, silence, true);
            }
            for (int i = 0; i < audio.length; i += 640) {
                method.invoke(null, java.util.Arrays.copyOfRange(audio, i, i + 640), true);
            }
            if (step == 1) key.setDown(false);
            else for (int i = 0; i < 40; i++) method.invoke(null, silence, true);
            GroupVideoClient.tick();
            synchronized (sttTest) {
                sttTest.add(Map.of("at", System.currentTimeMillis(), "step", step,
                        "method", step == 1 ? "pushToTalk" : "automatic", "pcmBytes", audio.length,
                        "hangupAfterRecognitionStarted", step == 2));
            }
            if (step == 2) GroupVideoClient.action(group.id(), GroupVideoPayloads.Action.HANGUP);
            if (step == 1) {
                PhoneOverlay.pushPage(new com.huhutalk.phone.pages.SettingsPage());
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException failure) {
            sttFailure = new IllegalStateException("Client speech fixture error", failure);
        }
    }

    private boolean sampleHangup(long now) throws IOException {
        if (!joined || now < nextAttempt) return false;
        var payments = GroupChatScheduler.payments(server);
        if (index == 0) {
            index = 1;
            String text = "酒狐，请说一小段你最喜欢的野餐食物。";
            inputs.add(Map.of("at", now, "text", text, "call", GroupVideoClient.callId().toString()));
            CLIENT.add(() -> GroupVideoClient.submitText(group.id(), text));
            return false;
        }
        if (index == 1) {
            var active = payments.ledger().stream().filter(row -> group.id().equals(row.group())
                    && row.stage() == GroupPaymentService.Stage.SYNTHESIS
                    && row.status() == GroupPaymentService.Status.UNKNOWN).findFirst().orElse(null);
            if (active == null) return false;
            hangup = new UUIDMarker(active.call(), active.operationId());
            inputs.add(Map.of("at", now, "text", "test hangup while TTS outstanding", "call", active.call().toString()));
            CLIENT.add(() -> GroupVideoClient.action(group.id(), GroupVideoPayloads.Action.HANGUP));
            index = 2;
            nextAttempt = now + 10_000;
            return false;
        }
        if (index == 2) {
            joined = false;
            open();
            index = 3;
            return false;
        }
        if (GroupVideoClient.callId() == null || GroupVideoClient.callId().equals(hangup.call())) return false;
        var old = payments.ledger().stream().filter(row -> hangup.operation().equals(row.operationId()))
                .findFirst().orElseThrow();
        if (old.status() == GroupPaymentService.Status.UNKNOWN) return false;
        if (NETWORK.stream().anyMatch(row -> row.get("event").equals("audio") && hangup.call().equals(row.get("call")))) {
            throw new IOException("Audio from the canceled call reached the client");
        }
        return true;
    }

    void finish() throws IOException {
        var payments = GroupChatScheduler.payments(server);
        try {
            Files.writeString(directory.resolve("video-director-ledger.json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(Map.of("inputs", inputs,
                            "group", group, "ledger", payments.ledger(),
                            "recognition", payments.recognitionStatus(owner), "actualInterrupt", interrupted,
                            "hangup", hangup == null ? Map.of() : hangup, "clientSttFixture", sttTest)));
            Files.writeString(directory.resolve("video-director-client.json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(List.copyOf(NETWORK)));
            synchronized (AUDIO) {
                for (var item : AUDIO.entrySet()) {
                    try (var out = Files.newOutputStream(directory.resolve(item.getKey() + ".mp3"))) {
                        for (byte[] chunk : item.getValue().values()) out.write(chunk);
                    }
                }
            }
        } finally {
            payments.clear(owner, GroupPaymentService.Slot.TTS);
        }
    }

    static void tickClient(Minecraft minecraft) {
        if (!enabled()) return;
        for (Runnable next; (next = CLIENT.poll()) != null;) next.run();
        var active = instance;
        if (active != null) active.sampleClient(minecraft);
    }

    void sampleClient(Minecraft mc) {
        if (GroupVideoClient.callId() != null && GroupVideoClient.floorState() != null) {
            if (!joined) {
                if (clientSttOnly) {
                    try {
                        var device = GroupVideoClient.class.getDeclaredField("DEVICE");
                        device.setAccessible(true);
                        ((com.huhutalk.client.voice.PlayerCallPcmDevice) device.get(null)).setMuted(true);
                    } catch (ReflectiveOperationException failure) {
                        sttFailure = new IllegalStateException("Could not silence the host microphone", failure);
                    }
                } else if (!GroupVideoClient.isMuted()) GroupVideoClient.toggleMute();
                joined = true;
                nextAttempt = System.currentTimeMillis() + 2500;
            }
            if (allowInterrupt && !interrupted && lastAudio >= interruptSince && System.currentTimeMillis() - lastAudio < 250) {
                interrupted = true;
                GroupVideoClient.interruptMaids();
                followUpAt = System.currentTimeMillis() + 2300;
            }
            if (clientSttOnly && PhoneOverlay.getCurrentPage() instanceof com.huhutalk.phone.pages.SettingsPage
                    && !Files.isRegularFile(directory.resolve("client-stt-settings.png"))) {
                try (var screenshot = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    screenshot.writeToFile(directory.resolve("client-stt-settings.png"));
                } catch (IOException ignored) {
                    // The packet trace is still available if this environment cannot capture the settings screen.
                }
            }
            if (!Files.isRegularFile(directory.resolve("video-director.png")) && !GroupVideoClient.visibleLines(group.id()).isEmpty()) {
                try (var screenshot = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    screenshot.writeToFile(directory.resolve("video-director.png"));
                } catch (IOException ignored) {
                    // The packet and audio captures remain available if the screenshot is unavailable.
                }
            }
        }
    }

    static void inbound(Object data) {
        if (!enabled() || capture == null || !(data instanceof ClientboundCustomPayloadPacket packet)) return;
        long now = System.currentTimeMillis();
        if (packet.payload() instanceof GroupVideoPayloads.TrackedSpeech speech) {
            var active = instance;
            if (active != null) active.lastAudio = now;
            var body = speech.speech();
            String file = "video-" + body.call() + "-" + body.turn();
            synchronized (AUDIO) {
                AUDIO.computeIfAbsent(file, ignored -> new TreeMap<>()).putIfAbsent(body.index(), body.data());
            }
            NETWORK.add(Map.of("event", "audio", "at", now, "call", body.call(), "turn", body.turn(),
                    "maid", body.maid(), "bytes", body.data().length, "part", body.index(), "file", file + ".mp3"));
        } else if (packet.payload() instanceof GroupVideoPayloads.VisibleLine line) {
            NETWORK.add(Map.of("event", "line", "at", now, "line", line));
        } else if (packet.payload() instanceof GroupVideoPayloads.FloorState floor) {
            NETWORK.add(Map.of("event", "floor", "at", now, "floor", floor));
        } else if (packet.payload() instanceof GroupVideoPayloads.Snapshot snapshot) {
            NETWORK.add(Map.of("event", "call", "at", now, "snapshot", snapshot));
        }
        if (packet.payload() instanceof GroupVideoPayloads.TrackedSpeech
                || packet.payload() instanceof GroupVideoPayloads.VisibleLine) {
            VideoDirectorAcceptance active = instance;
            if (active != null) active.lastPacket = now;
        }
    }

    static volatile VideoDirectorAcceptance instance;
}
