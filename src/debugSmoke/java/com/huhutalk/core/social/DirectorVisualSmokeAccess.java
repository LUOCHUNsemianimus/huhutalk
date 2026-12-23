package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Debug-only entry through the same persisted dialogue and public send path used by the director. */
public final class DirectorVisualSmokeAccess {
    private DirectorVisualSmokeAccess() {}

    public record Scene(Group replayGroup, List<Message> replay, Group stickerGroup, Message sticker,
                        long usedEvents) {}

    public static Scene prepare(ServerPlayer owner, List<Entity> maids, List<String> transcript, byte[] png)
            throws IOException {
        var server = owner.getServer();
        if (!server.isSameThread() || maids.size() != 2 || transcript.size() != 3) {
            throw new IllegalArgumentException("Expected the two-maid replay on the server thread");
        }
        var first = MaidGroupChatMembers.authenticated(server, maids.getFirst());
        var second = MaidGroupChatMembers.authenticated(server, maids.getLast());
        var player = new Member(Actor.player(owner.getUUID()), owner.getGameProfile().getName(), null);
        var store = GroupChatService.store(server);
        List<Actor> roster = List.of(first.actor(), second.actor());
        Map<Actor, Member> members = List.of(first, second).stream()
                .collect(Collectors.toMap(Member::actor, Function.identity()));
        var replay = store.create(player, UUID.randomUUID(), "旧风车 · 真实群聊回放", roster, members::get).group();
        var question = store.send(replay.id(), player.actor(), null, UUID.randomUUID(), transcript.getFirst()).message();
        var firstReply = GroupChatService.sendAsMaid(server, maids.getFirst(), replay.id(), UUID.randomUUID(), transcript.get(1));
        var secondReply = GroupChatService.sendAsMaid(server, maids.getLast(), replay.id(), UUID.randomUUID(), transcript.getLast());

        var group = store.create(player, UUID.randomUUID(), "女仆表情包验收", roster, members::get).group();
        var source = store.sendMedia(group.id(), player.actor(), UUID.randomUUID(), MessageType.STICKER, "", png).message();
        var budget = SpaceService.socialPolicy(server).groupEvents();
        long now = System.currentTimeMillis();
        long before = budget.balance(now).used();
        var ticket = budget.reserve(UUID.randomUUID(), group.id(), now);
        var request = UUID.randomUUID();
        if (ticket == null || !budget.bind(ticket, request)) throw new IllegalStateException("Could not bind event ticket");
        var bound = store.bindIdleText(store.dialogueSnapshot(group.id()), roster,
                GroupDialogueCycle.Quota.withoutLimits(), first.actor(), request, UUID.randomUUID());
        var opener = GroupChatService.sendAsMaid(server, maids.getFirst(), group.id(), request,
                "风车的检查记录整理好啦，大家辛苦了。", null, bound, false, null, null);
        budget.reconcile(ticket, store, false);

        var current = store.dialogueSnapshot(group.id());
        var stickerRequest = current.cycle().idleStep();
        var stickerCycle = store.bindIdleText(current, roster, null, second.actor(), stickerRequest, UUID.randomUUID());
        var sticker = GroupChatService.sendAsMaid(server, maids.getLast(), group.id(), stickerRequest,
                "辛苦啦！", null, stickerCycle, false, opener, source.attachment());
        budget.reconcile(ticket, store, true);
        long used = budget.balance(now).used() - before;
        if (!sticker.sender().equals(second.actor()) || sticker.type() != MessageType.STICKER
                || sticker.attachment().equals(source.attachment()) || used != 1
                || !Arrays.equals(png, store.readMedia(group.id(), player.actor(), sticker.sequence(), sticker.attachment()).bytes())) {
            throw new IllegalStateException("Directed sticker or event accounting did not match");
        }
        return new Scene(replay, List.of(question, firstReply, secondReply), group, sticker, used);
    }
}
