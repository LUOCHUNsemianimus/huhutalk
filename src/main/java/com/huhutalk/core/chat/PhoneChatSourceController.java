package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.network.S2CPhoneChatSourcePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import com.huhutalk.network.transport.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 「手机聊天来源」窗口控制器（服务端）。
 * <p>
 * 手机是本模组唯一的聊天通道——所有来自手机的聊天都经
 * {@link MaidChatHandler#handleChat} / {@link MaidChatHandler#handleImageChat} 发起。
 * 本类在这些入口为该女仆开启一个「来源窗口」，并广播 {@link S2CPhoneChatSourcePacket} 给所有客户端，
 * 客户端据此播放「使用手机」附加动画。
 * <p>
 * 与 {@link ImmersiveBubbleController} / {@link ChatBannerMuteController} 同一套
 * "窗口标记 + 每 tick 对账"模式：窗口有固定时长作为兜底，请求成功/失败时提前关闭。
 * <p>
 * <b>为什么必须由服务端判定</b>：动画 predicate 运行在客户端渲染期，而"这条消息是否来自手机"
 * 只有服务端知道。女仆 AI 也可能被其他通道（如对话引导、离线消息播报）触发，
 * 那些不应唤起手机动画。
 */
public final class PhoneChatSourceController {
    private static final Logger LOGGER = LoggerFactory.getLogger("huhutalk.phone_chat_source");

    private static final int PRIVATE_TICKS = 30 * 20;
    private static final int PUBLICATION_TICKS = 2 * 20;
    private static final Object PRIVATE_CHAT = new Object();
    private static final Object PUBLICATION = new Object();
    private static final Map<MinecraftServer, Map<UUID, Window>> OPEN = new IdentityHashMap<>();

    private record Window(String stableId, Map<Object, Long> sources) {}

    private PhoneChatSourceController() {}

    public static void open(EntityMaid maid) {
        open(maid, PRIVATE_CHAT, PRIVATE_TICKS);
    }

    public static void close(EntityMaid maid) {
        if (maid != null) close(maid.level().getServer(), maid.getUUID(), PRIVATE_CHAT);
    }

    public static Runnable openGroupReply(EntityMaid maid, int ticks) {
        var server = maid.level().getServer();
        var maidId = maid.getUUID();
        var source = new Object();
        open(maid, source, ticks);
        return () -> close(server, maidId, source);
    }

    public static void groupReplyPublished(EntityMaid maid) {
        open(maid, PUBLICATION, PUBLICATION_TICKS);
    }

    private static void open(EntityMaid maid, Object source, int ticks) {
        if (maid == null || maid.level().getServer() == null) return;
        if (!(maid instanceof StableIdProvider provider) || provider.getStableId() == null) {
            LOGGER.warn("[PhoneChatSource] Missing stable ID for maid {}", maid.getUUID());
            return;
        }
        var server = maid.level().getServer();
        var windows = OPEN.computeIfAbsent(server, ignored -> new HashMap<>());
        var window = windows.get(maid.getUUID());
        boolean opened = window == null;
        if (opened) {
            window = new Window(provider.getStableId(), new HashMap<>());
            windows.put(maid.getUUID(), window);
        }
        window.sources().put(source, (long) server.getTickCount() + ticks);
        if (opened) broadcast(server, window.stableId(), true);
    }

    private static void close(MinecraftServer server, UUID maid, Object source) {
        var windows = OPEN.get(server);
        if (windows == null) return;
        var window = windows.get(maid);
        if (window == null || window.sources().remove(source) == null || !window.sources().isEmpty()) return;
        windows.remove(maid);
        broadcast(server, window.stableId(), false);
    }

    public static void tick(MinecraftServer server) {
        var windows = OPEN.get(server);
        if (windows == null) return;
        long now = server.getTickCount();
        var iterator = windows.values().iterator();
        while (iterator.hasNext()) {
            var window = iterator.next();
            window.sources().values().removeIf(expiry -> expiry <= now);
            if (window.sources().isEmpty()) {
                iterator.remove();
                broadcast(server, window.stableId(), false);
            }
        }
    }

    public static void sync(ServerPlayer player) {
        var server = player.getServer();
        if (server == null) return;
        long now = server.getTickCount();
        OPEN.getOrDefault(server, Map.of()).forEach((maidId, window) -> {
            if (window.sources().values().stream().anyMatch(expiry -> expiry > now)) {
                for (var level : server.getAllLevels()) {
                    if (level.getEntity(maidId) instanceof EntityMaid maid && maid.isAlive()) {
                        PacketDistributor.sendToPlayer(player, new S2CPhoneChatSourcePacket(window.stableId(), true));
                        break;
                    }
                }
            }
        });
    }

    public static void clearAll(MinecraftServer server) {
        OPEN.remove(server);
    }

    public static boolean isOpen(UUID maidUuid) {
        return maidUuid != null && OPEN.values().stream().anyMatch(windows -> windows.containsKey(maidUuid));
    }

    private static void broadcast(MinecraftServer server, String stableId, boolean active) {
        var packet = new S2CPhoneChatSourcePacket(stableId, active);
        for (var player : server.getPlayerList().getPlayers()) {
            PacketDistributor.sendToPlayer(player, packet);
        }
    }
}
