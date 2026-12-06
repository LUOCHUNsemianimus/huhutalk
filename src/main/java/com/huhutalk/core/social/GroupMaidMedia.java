package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.core.chat.SendEmoteTool;
import com.huhutalk.core.chat.TakeMaidSelfieTool;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.voice.QwenTtsClient;
import com.huhutalk.core.voice.SendVoiceTool;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.neoforged.fml.ModList;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

enum GroupMaidMedia {
    VOICE("voice", MessageType.VOICE, SendVoiceTool.TOOL_ID),
    SELFIE("selfie", MessageType.IMAGE, TakeMaidSelfieTool.TOOL_ID),
    ALBUM("album_photo", MessageType.IMAGE, TakeMaidSelfieTool.TOOL_ID),
    STICKER("sticker", MessageType.STICKER, SendEmoteTool.TOOL_ID);

    final String choice;
    final MessageType type;
    private final String tool;

    GroupMaidMedia(String choice, MessageType type, String tool) {
        this.choice = choice;
        this.type = type;
        this.tool = tool;
    }

    static GroupMaidMedia fromChoice(String choice) {
        return switch (choice) {
            case "voice" -> VOICE;
            case "selfie" -> SELFIE;
            case "album_photo" -> ALBUM;
            case "sticker" -> STICKER;
            default -> null;
        };
    }

    boolean valid(String argument) {
        return argument != null && switch (this) {
            case VOICE -> !argument.isBlank() && argument.length() <= QwenTtsClient.MAX_TEXT_CHARS;
            case STICKER -> SendEmoteTool.resourceForEmotion(argument) != null;
            case SELFIE, ALBUM -> argument.isEmpty();
        };
    }

    static List<GroupMaidMedia> offered(MinecraftServer server, Entity maid, Member member) {
        return Arrays.stream(values()).filter(media -> media.enabled(server, maid, member)).toList();
    }

    boolean enabled(MinecraftServer server, Entity maid, Member member) {
        return MaidGroupChatMembers.mediaEnabled(tool, this == VOICE) && (this != SELFIE
                || GroupMediaService.canCapture(server.getPlayerList().getPlayer(member.owner()), maid));
    }

    String modelOption() {
        return switch (this) {
            case VOICE -> "voice: use argument for the exact words to speak, up to 500 characters.";
            case SELFIE -> "selfie: take a fresh in-world picture for this group. Use an empty argument.";
            case ALBUM -> "album_photo: share your latest eligible public album photo, if one exists. Use an empty argument.";
            case STICKER -> "sticker: use argument for one of these emotions: " + SendEmoteTool.emotionOptions() + ".";
        };
    }

    CompletableFuture<byte[]> load(MinecraftServer server, Entity maid, Member member, Group group,
                                   UUID request, String argument) throws IOException {
        String maidId = member.actor().id().toString();
        UUID owner = member.owner();
        return switch (this) {
            case VOICE -> VoiceMessageService.synthesizeGroupAudio(server, owner, maidId, argument);
            case SELFIE -> GroupMediaService.capture(server.getPlayerList().getPlayer(owner), maid, maidId, group.id(), request);
            case ALBUM -> {
                var readers = group.members().stream()
                        .map(other -> other.actor().kind() == Kind.PLAYER ? other.actor().id() : other.owner())
                        .collect(Collectors.toUnmodifiableSet());
                yield CompletableFuture.completedFuture(SpaceService.publicMaidAlbumPhoto(server, maidId, owner, readers)
                        .orElseThrow(() -> new IOException("No public photo available to the group")));
            }
            case STICKER -> CompletableFuture.completedFuture(sticker(argument));
        };
    }

    private static byte[] sticker(String emotion) throws IOException {
        var resource = ResourceLocation.parse(SendEmoteTool.resourceForEmotion(emotion));
        var mod = ModList.get().getModFileById(resource.getNamespace());
        if (mod == null) throw new IOException("Maid sticker mod unavailable");
        var file = mod.getFile().findResource("assets", resource.getNamespace(), resource.getPath());
        try (var stream = Files.newInputStream(file)) {
            byte[] bytes = stream.readNBytes(PlayerImageMessageProtocol.MAX_IMAGE_BYTES + 1);
            PlayerImageMessageProtocol.requireSize(bytes.length);
            return bytes;
        }
    }
}
