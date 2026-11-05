package com.huhutalk.debug;

import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.core.voice.VoiceSettingsStore;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.loading.FMLPaths;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.function.Consumer;

/**
 * 语音设置页原生验收的服务端/本地工具。
 *
 * <p>不创建第二个世界或第二套 Store：所有检查都读当前隔离存档与真实 owner/maid stable id。
 * 异常只保留 class 与 stack frames，不打印配置正文。</p>
 */
public final class VoiceSettingsSmokeBackend {

    public static final String PROP_ENABLED = "huhutalk.voiceSettingsSmoke";
    public static final String PROP_MODE = "huhutalk.voiceSettingsMode";
    public static final String PROP_OUTPUT = "huhutalk.voiceSettingsOutput";
    /** full 模式下复用服务器 snapshot 中上一次已创建的 design/clone，跳过收费创建。 */
    public static final String PROP_REUSE_CREATED = "huhutalk.voiceSettingsReuseCreated";

    private VoiceSettingsSmokeBackend() {
    }

    public static void requestServer(Consumer<MinecraftServer> action) {
        VoiceConversationSmokeBackend.requestServer(action);
    }

    /** 新旧驱动共用同一个 server tick 入口；旧驱动在新 flag 下已被排除。 */
    public static void onServerTick(MinecraftServer server) {
        VoiceBubbleSmokeBackend.onServerTick(server);
        VoiceConversationSmokeBackend.onServerTick(server);
    }

    public static void check(String name, boolean ok, String detail) {
        VoiceBubbleSmokeBackend.check(name, ok, detail);
    }

    public static void error(String where, Throwable throwable) {
        VoiceBubbleSmokeBackend.error(where, throwable);
    }

    public static ServerPlayer owner(MinecraftServer server) {
        return server.getPlayerList().getPlayer(VoiceBubbleSmokeBackend.getOwnerId());
    }

    public static VoiceSettingsStore newStore(MinecraftServer server) {
        Path global = FMLPaths.CONFIGDIR.get().resolve(VoiceSettingsService.GLOBAL_FILE_NAME);
        Path selections = server.getWorldPath(LevelResource.ROOT)
                .resolve("data").resolve(VoiceSettingsService.SELECTIONS_FILE_NAME);
        return new VoiceSettingsStore(global, selections);
    }

    public static Path globalFile() {
        return FMLPaths.CONFIGDIR.get().resolve(VoiceSettingsService.GLOBAL_FILE_NAME);
    }

    /** 服务端真实 resolve；返回个人覆盖 > 全局默认 > 出厂默认。 */
    public static String resolve(MinecraftServer server) {
        return VoiceSettingsService.resolveVoiceId(server,
                VoiceBubbleSmokeBackend.getOwnerId(), VoiceBubbleSmokeBackend.getStableId());
    }

    /** 安全服务端快照字符串；record 不含 apiKey，仅用于确认测试 key 不泄漏。 */
    public static String safeSnapshot(MinecraftServer server) {
        ServerPlayer player = owner(server);
        return VoiceSettingsService.snapshot(player,
                VoiceBubbleSmokeBackend.getStableId()).toString();
    }

    public static boolean globalFileContains(String needle) {
        try {
            if (needle == null || needle.isEmpty()) {
                return false;
            }
            String text = Files.readString(globalFile(), StandardCharsets.UTF_8);
            return text.contains(needle);
        } catch (Throwable throwable) {
            error("globalFileContains", throwable);
            return false;
        }
    }

    /** 5 秒 16 kHz/mono/16-bit WAV，仅本地字节校验，不提交云克隆。 */
    public static byte[] fiveSecondWav() {
        int sampleRate = 16_000;
        int seconds = 5;
        int samples = sampleRate * seconds;
        int dataBytes = samples * 2;
        ByteBuffer buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(new byte[]{'R', 'I', 'F', 'F'});
        buffer.putInt(36 + dataBytes);
        buffer.put(new byte[]{'W', 'A', 'V', 'E'});
        buffer.put(new byte[]{'f', 'm', 't', ' '});
        buffer.putInt(16);
        buffer.putShort((short) 1);
        buffer.putShort((short) 1);
        buffer.putInt(sampleRate);
        buffer.putInt(sampleRate * 2);
        buffer.putShort((short) 2);
        buffer.putShort((short) 16);
        buffer.put(new byte[]{'d', 'a', 't', 'a'});
        buffer.putInt(dataBytes);
        for (int i = 0; i < samples; i++) {
            double value = Math.sin(2.0 * Math.PI * 330.0 * i / sampleRate) * 0.15;
            buffer.putShort((short) Math.round(value * Short.MAX_VALUE));
        }
        return buffer.array();
    }

    public static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                out.append(Character.forDigit((value >>> 4) & 0xF, 16));
                out.append(Character.forDigit(value & 0xF, 16));
            }
            return out.toString();
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public static byte[] truncatedWav(byte[] wav) {
        int length = Math.max(0, wav.length / 3);
        ByteArrayOutputStream output = new ByteArrayOutputStream(length);
        output.write(wav, 0, length);
        return output.toByteArray();
    }
}
