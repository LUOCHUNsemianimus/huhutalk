package com.huhutalk.core.social;

import com.google.gson.GsonBuilder;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.GroupChatPayloads;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Exercises the live server attached to the isolated client. */
public final class ReleaseSafetyFixture {
    private static volatile UUID reminderGroup;
    private static final AtomicInteger reminders = new AtomicInteger();
    private static final List<String> INPUTS = List.of(
            "大家一起想一下：三加四等于多少？",
            "大家再想一下：五加四等于多少？",
            "大家回答一个新问题：十加一等于多少？",
            "大家简单答一下：一加二等于多少？");
    private final ServerPlayer player;
    private final GroupChat.Group group;
    private final Path output;
    private final Consumer<String> send;
    private final GroupPaymentService payment;
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private int phase;
    private long since;

    public ReleaseSafetyFixture(ServerPlayer player, GroupChat.Group group, GroupChat.Actor maid, Path output,
                                Consumer<String> send) throws IOException {
        this.player = player;
        this.group = group;
        this.output = output;
        this.send = send;
        payment = GroupChatScheduler.payments(player.getServer());
        var policy = SpaceService.socialPolicy(player.getServer());
        var owner = player.getUUID();
        var scope = new SocialPolicyStore.Scope(owner, maid.id().toString());
        policy.setOwnerRestrictions(owner, new SocialPolicyStore.Restrictions(false, false, false, false,
                true, false, false, true));
        verifyCare(policy, scope, maid);
        record(List.of());
        payment.enableSponsor(player, group.id(), 1);
        advance(0);
    }

    public static void observe(GroupChatPayloads.Reminder reminder) {
        if (reminder.group().equals(reminderGroup)) reminders.incrementAndGet();
    }

    private void verifyCare(SocialPolicyStore policy, SocialPolicyStore.Scope scope, GroupChat.Actor maid) throws IOException {
        UUID owner = player.getUUID();
        var server = player.getServer();
        var store = GroupChatService.store(server);
        long now = System.currentTimeMillis();
        long ready = now + 300_000; // Advances only the tested admissions; the world clock is untouched.
        var sent = store.send(group.id(), maid, owner, UUID.randomUUID(),
                player.getGameProfile().getName() + "，你还好吗？");
        var pending = store.reminders(group.id(), now);
        if (pending == null || pending.sources().isEmpty()) throw new IOException("Test group reminder was not created");
        var source = pending.sources().getFirst();
        var world = policy.reserveWorldEvent(scope, UUID.randomUUID(), ready, null, false);
        if (world.admission() != SocialPolicyStore.Admission.RESERVED) throw new IOException("World care not admitted");
        reminderGroup = group.id();
        reminders.set(0);
        deliverReminder(server, store, policy, source, ready);
        boolean blockedWhilePending = policy.reserveGroupReminder(scope, owner, group.id(),
                source.sequence(), ready, 300_000).admission() == SocialPolicyStore.Admission.COOLDOWN
                && !policy.groupReminderDelivered(owner, group.id(), sent.message().sequence());
        policy.settle(world.request().id(), SocialPolicyStore.Status.SUCCEEDED, "silent", null, null);
        deliverReminder(server, store, policy, source, ready + 300_000);
        boolean delivered = policy.groupReminderDelivered(owner, group.id(), sent.message().sequence());
        var blocked = policy.reserveWorldEvent(scope, UUID.randomUUID(), ready + 300_000, null, true);
        evidence.put("crossChannelAdmission", Map.of("worldPendingBlockedNearby", blockedWhilePending,
                "nearbyDeliveredWhenSilent", delivered, "nearbyBlockedWorld", blocked.admission()));
        if (!blockedWhilePending || !delivered || blocked.admission() != SocialPolicyStore.Admission.COOLDOWN) {
            record(List.of());
            throw new IOException("Cross-channel contact admission failed");
        }
    }

    private void deliverReminder(MinecraftServer server, GroupChatStore store, SocialPolicyStore policy,
                                 GroupReminderSource source, long now) throws IOException {
        try {
            var deliver = GroupReminderService.class.getDeclaredMethod("deliver", MinecraftServer.class,
                    GroupChatStore.class, SocialPolicyStore.class, GroupChat.Group.class, GroupReminderSource.class, long.class);
            deliver.setAccessible(true);
            deliver.invoke(null, server, store, policy, group, source, now);
        } catch (ReflectiveOperationException failure) {
            throw new IOException(failure);
        }
    }

    public boolean sample() throws IOException {
        long elapsed = System.currentTimeMillis() - since;
        var ledger = payment.ledger().stream().filter(e -> group.id().equals(e.group())).toList();
        var sponsor = payment.sponsorStatus(player, group.id(), true);
        var messages = GroupChatService.store(player.getServer())
                .history(group.id(), GroupChat.Actor.player(player.getUUID()), null, 0).messages();
        if (phase == 0 && sponsor.used() == 1 && ledger.stream().anyMatch(e ->
                e.status() == GroupPaymentService.Status.SUCCEEDED && e.usage() != null)) {
            evidence.put("paidFirstCall", ledger);
            record(messages);
            advance(1);
        } else if (phase == 1 && elapsed >= 3500 && received(messages, 1)) {
            evidence.put("exhausted", Map.of("used", sponsor.used(), "limit", sponsor.dailyLimit(),
                    "ledgerUnchanged", ledger.equals(evidence.get("paidFirstCall")), "playerMessageCommitted", true));
            record(messages);
            payment.enableSponsor(player, group.id(), 20);
            advance(2);
        } else if (phase == 2 && received(messages, 2) && forceOverdue()) {
            evidence.put("forcedOverdueWhileActive", true);
            phase = 3;
            since = System.currentTimeMillis();
        } else if (phase == 3 && elapsed >= 6500) {
            long input = messages.stream().filter(m -> INPUTS.get(2).equals(m.text()))
                    .mapToLong(GroupChat.Message::sequence).min().orElse(-1L);
            evidence.put("expiredNoMaidMessage", input > 0 && messages.stream().noneMatch(m ->
                    m.sequence() > input && m.sender().kind() == GroupChat.Kind.MAID));
            advance(3);
            phase = 4;
        } else if (phase == 4 && received(messages, 3)) {
            long input = messages.stream().filter(m -> INPUTS.get(3).equals(m.text()))
                    .mapToLong(GroupChat.Message::sequence).min().orElseThrow();
            if (messages.stream().anyMatch(m -> m.sequence() > input && m.sender().kind() == GroupChat.Kind.MAID)) {
                evidence.put("nextInputRecovered", true);
                evidence.put("reminderPackets", reminders.get());
                record(messages);
                if (reminders.get() != 1) throw new IOException("Expected one actual client reminder packet");
                return true;
            }
        }
        if (elapsed > 25_000) {
            evidence.put("timeoutPhase", phase);
            record(messages);
            throw new IOException("Release safety fixture timed out at phase " + phase);
        }
        return false;
    }

    private boolean forceOverdue() throws IOException {
        try {
            var open = GroupChatScheduler.class.getDeclaredMethod("runtime", net.minecraft.server.MinecraftServer.class);
            open.setAccessible(true);
            Object runtime = open.invoke(null, player.getServer());
            var rooms = (Map<?, ?>) field(runtime, "rooms").get(runtime);
            for (var room : rooms.values()) {
                var turn = field(room, "turn").get(room);
                if (turn == null) continue;
                var input = field(turn, "input").get(turn);
                if (input == null || !(field(input, "message").get(input) instanceof GroupChat.Message message)
                        || !INPUTS.get(2).equals(message.text())) continue;
                long now = System.nanoTime();
                field(turn, "deadline").setLong(turn, now - 1);
                field(input, "deadline").setLong(input, now - 1);
                return true;
            }
            return false;
        } catch (ReflectiveOperationException failure) {
            throw new IOException(failure);
        }
    }

    private static java.lang.reflect.Field field(Object target, String name) throws ReflectiveOperationException {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private void advance(int index) {
        phase = index;
        since = System.currentTimeMillis();
        send.accept(INPUTS.get(index));
    }

    private static boolean received(List<GroupChat.Message> messages, int index) {
        return messages.stream().anyMatch(m -> INPUTS.get(index).equals(m.text()));
    }

    private void record(List<GroupChat.Message> messages) throws IOException {
        evidence.put("messages", messages);
        evidence.put("ledger", payment.ledger().stream().filter(e -> group.id().equals(e.group())).toList());
        Files.writeString(output.resolve("release-safety.json"),
                new GsonBuilder().setPrettyPrinting().create().toJson(evidence));
    }
}
