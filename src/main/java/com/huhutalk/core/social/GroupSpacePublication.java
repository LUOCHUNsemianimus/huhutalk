package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

final class GroupSpacePublication {
    private static final Pattern COMMAND = Pattern.compile("^(?:(?:请|麻烦)?帮我|请|麻烦)?(?:发|发布)(?:一条|个)?空间动态(?:(?:[：:]|[，,]\\s*内容(?:是|为)[：:]?)\\s*(.*))?$", Pattern.DOTALL);
    private GroupSpacePublication() {}

    static String body(String text, String label) {
        if (!text.startsWith(label)) return null;
        var match = COMMAND.matcher(text.substring(label.length()).strip());
        return match.matches() ? (match.group(1) == null ? "" : match.group(1).strip()) : null;
    }

    static boolean handle(ServerPlayer player, Group group, Message message, List<Mention> mentions,
                          Set<Actor> targets, GroupChatStore store) throws IOException {
        if (message.quote() != null || mentions.size() != 1 || mentions.getFirst().start() != 0
                || targets.size() != 1) return false;
        Actor target = mentions.getFirst().target();
        if (target.kind() != Kind.MAID || !targets.contains(target)) return false;
        var member = group.member(target);
        if (member == null) return false;
        String text = body(message.text(), GroupChat.mentionText(member));
        if (text == null) return false;
        UUID receipt = UUID.nameUUIDFromBytes(("group-space/" + group.id() + "/" + message.sequence() + "/" + target.id()).getBytes(StandardCharsets.UTF_8));
        if (store.hasMessageRequest(group.id(), Actor.player(player.getUUID()), target, receipt)) return true;
        if (!player.getUUID().equals(member.owner())) {
            player.sendSystemMessage(Component.literal("只有女仆的主人可以要求她发布空间动态。"));
            return true;
        }
        if (!MaidModPresence.isLoaded()) {
            player.sendSystemMessage(Component.literal("女仆不可用，未发布空间动态。"));
            return true;
        }
        var server = player.getServer();
        var maid = MaidGroupChatMembers.replyContact(server, member).maid();
        if (maid == null || MaidGroupChatMembers.busy(server, member, maid)) {
            player.sendSystemMessage(Component.literal("女仆当前不可用，未发布空间动态。"));
            return true;
        }
        String reply;
        if (text.isBlank()) {
            reply = "请补充正文，例如：@" + member.name() + " 帮我发一条空间动态：今天收成不错。";
        } else {
            try {
                var settings = GroupChatSchedulingSettings.load(server.getWorldPath(LevelResource.ROOT), false);
                if (settings.disabledMaids().contains(target.id())) throw new SecurityException("Maid disabled");
                var post = SpaceService.publishGroupText(player, maid, target.id().toString(), receipt, text);
                reply = "空间动态已保存（编号 " + post.id() + "）。";
            } catch (SecurityException | IllegalArgumentException denied) {
                reply = "未能发布空间动态，请检查权限和正文。";
            }
        }
        GroupChatService.sendAsMaid(server, maid, group.id(), receipt, reply, message);
        return true;
    }
}
