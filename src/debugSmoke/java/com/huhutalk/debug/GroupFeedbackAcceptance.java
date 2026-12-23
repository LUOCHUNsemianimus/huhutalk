package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.client.PhoneChatSourceCache;
import com.huhutalk.client.animation.PhoneAnimation;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
final class GroupFeedbackAcceptance {
    private static volatile GroupFeedbackAcceptance active;
    private final Group group;
    private final Actor actor;
    private final Path output;
    private final List<Map<String, Object>> soundEvents = new CopyOnWriteArrayList<>();
    private final List<String> poses = new ArrayList<>();
    private volatile boolean finished;
    private volatile String failure;
    private volatile int stage;
    private long sentAt;
    private boolean sawWindow;
    private boolean closedWindow;
    private boolean queueVerified;
    private boolean typingAfterReply;
    private Map<?, ?> animationPhases;

    static boolean enabled() { return Boolean.getBoolean("huhutalk.acceptanceGroupFeedback"); }

    GroupFeedbackAcceptance(Group group, Actor actor, Path output) {
        this.group = group;
        this.actor = actor;
        this.output = output;
        active = this;
    }

    static void tickClient(Minecraft mc) {
        var run = active;
        if (run == null || run.finished || run.failure != null) return;
        try {
            run.advance(mc);
        } catch (ReflectiveOperationException | IOException | RuntimeException error) {
            run.failure = error.toString();
        }
    }

    @SubscribeEvent
    public static void sound(PlaySoundEvent event) {
        var run = active;
        var sound = event.getSound();
        if (run == null || sound == null) return;
        String key = sound.getLocation().toString();
        if (key.equals("huhutalk:msg_receive_ui") || key.equals("huhutalk:msg_receive_outer")) {
            run.soundEvents.add(Map.of("id", key, "stage", run.stage, "at", System.currentTimeMillis()));
        }
    }

    private void advance(Minecraft mc) throws ReflectiveOperationException, IOException {
        String maid = actor.id().toString();
        long now = System.currentTimeMillis();
        if (stage >= 2) {
            boolean window = PhoneChatSourceCache.isActive(maid);
            sawWindow |= window;
            closedWindow |= sawWindow && !window;
            Object pose = animationPhases.get(maid);
            if (stage == 2 && window && "HOLD".equals(String.valueOf(pose))
                    && count("huhutalk:msg_receive_ui", 2) > 0) typingAfterReply = true;
            if (pose != null && !poses.contains(pose.toString())) {
                poses.add(pose.toString());
                if ("HOLD".equals(pose.toString())) screenshot(mc, "group-typing.png");
            }
        }
        if (stage == 0) {
            HuhuTalkClientSettings.setDndEnabled(false);
            HuhuTalkClientSettings.setMessageAnimation(true);
            if (mc.player != null) {
                mc.player.setYRot(40);
                mc.player.setXRot(8);
            }
            var field = PhoneAnimation.class.getDeclaredField("PHASE");
            field.setAccessible(true);
            animationPhases = (Map<?, ?>) field.get(null);
            if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
            if (!PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
            var method = GroupChatPage.class.getDeclaredMethod("chat", Group.class);
            method.setAccessible(true);
            verifyQueue((GroupChatPage) method.invoke(null, group), mc.player.getUUID());
            PhoneOverlay.pushPage((IPhonePage) method.invoke(null, group));
            stage = 1;
            sentAt = now;
        } else if (stage == 1 && now - sentAt >= 1000) {
            stage = 2;
            send("请马上回答：一加一是多少？");
            sentAt = now;
        } else if (stage == 2 && count("huhutalk:msg_receive_ui", 2) > 0 && closedWindow
                && now - sentAt >= 2200) {
            screenshot(mc, "group-feedback-chat.png");
            PhoneOverlay.openSettingsDrawer();
            stage = 3;
            sentAt = now;
        } else if (stage == 3 && now - sentAt >= 1100) {
            stage = 4;
            send("请回答新问题：三加三是多少？");
            sentAt = now;
        } else if (stage == 4 && count("huhutalk:msg_receive_outer", 4) > 0 && now - sentAt >= 2200) {
            finish();
        } else if ((stage == 2 || stage == 4) && now - sentAt > 35000) {
            finish();
        }
    }

    private void verifyQueue(GroupChatPage page, UUID player) throws ReflectiveOperationException, IOException {
        var history = GroupChatPage.class.getDeclaredField("historyLoaded");
        history.setAccessible(true);
        history.setBoolean(page, true);
        var merge = GroupChatPage.class.getDeclaredMethod("mergeMessages", List.class,
                boolean.class, boolean.class, boolean.class);
        merge.setAccessible(true);
        var field = GroupChatPage.class.getDeclaredField("playback");
        field.setAccessible(true);
        Object playback = field.get(page);
        var visible = playback.getClass().getDeclaredMethod("visible", long.class);
        visible.setAccessible(true);
        String text = "用于核对同一群聊连续到达的气泡是否依序显示。";
        var another = group.members().stream().map(member -> member.actor())
                .filter(candidate -> candidate.kind() == actor.kind() && !candidate.equals(actor)).findFirst().orElseThrow();
        long now = System.currentTimeMillis();
        long sequence = 1;
        for (var source : List.of(actor, another)) {
            UUID turn = UUID.randomUUID();
            var rows = List.of(
                    new Message(sequence++, source, text, now, MessageType.TEXT, null, null, turn),
                    new Message(sequence++, source, text, now, MessageType.TEXT, null, null, turn));
            merge.invoke(page, rows, false, false, true);
        }
        for (long row = 1; row < sequence; row++) {
            if (Boolean.TRUE.equals(visible.invoke(playback, row))) throw new IOException("Incoming actor flushed earlier bubbles");
        }
        var pendingField = playback.getClass().getDeclaredField("pending");
        pendingField.setAccessible(true);
        var pending = (Map<?, ?>) pendingField.get(playback);
        var first = pending.get(1L);
        var schedule = first.getClass().getDeclaredMethod("schedule");
        schedule.setAccessible(true);
        long firstDue = (Long) ((List<?>) schedule.invoke(first)).getLast();
        var advance = playback.getClass().getDeclaredMethod("advance", long.class);
        advance.setAccessible(true);
        advance.invoke(playback, firstDue);
        if (!Boolean.TRUE.equals(visible.invoke(playback, 1L)) || Boolean.TRUE.equals(visible.invoke(playback, 2L))) {
            throw new IOException("Bubbles were not revealed individually");
        }
        merge.invoke(page, List.of(new Message(sequence, Actor.player(player), "我来插句话。", now)),
                false, false, true);
        for (long row = 1; row < sequence; row++) {
            if (!Boolean.TRUE.equals(visible.invoke(playback, row))) throw new IOException("Player did not flush the bubble queue");
        }
        queueVerified = true;
    }

    private void send(String text) {
        PacketDistributor.sendToServer(new Request(UUID.randomUUID(), Action.SEND_MENTIONS,
                group.id(), 0, "@酒狐 " + text, List.of(), null, null, List.of(new Mention(actor, 0))).payload());
    }

    private long count(String key, int phase) {
        return soundEvents.stream().filter(x -> key.equals(x.get("id")) && Integer.valueOf(phase).equals(x.get("stage"))).count();
    }

    private void screenshot(Minecraft mc, String name) throws IOException {
        try (var screenshot = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            screenshot.writeToFile(output.resolve(name));
        }
    }

    private void finish() throws IOException {
        boolean ui = count("huhutalk:msg_receive_ui", 2) == 1 && count("huhutalk:msg_receive_outer", 2) == 0;
        boolean outer = count("huhutalk:msg_receive_outer", 4) == 1 && count("huhutalk:msg_receive_ui", 4) == 0;
        boolean typing = sawWindow && closedWindow && poses.contains("HOLD") && typingAfterReply;
        Files.writeString(output.resolve("group-feedback.json"), new GsonBuilder().setPrettyPrinting().create().toJson(
                Map.of("foregroundSound", ui, "outsideSound", outer, "typingAnimation", typing,
                        "sounds", soundEvents, "poses", poses, "maid", actor.id(),
                        "queueVerified", queueVerified, "typingAfterReply", typingAfterReply)));
        if (ui && outer && typing && queueVerified) finished = true;
        else failure = "Feedback proof did not meet acceptance: foreground=" + ui + ", outside=" + outer + ", typing=" + typing;
    }

    boolean sample() throws IOException {
        if (failure != null) throw new IOException(failure);
        return finished;
    }
}
