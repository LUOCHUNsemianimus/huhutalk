package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.network.S2CPhoneChatSourcePacket;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Iterator;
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

    /** 窗口兜底时长（tick）：默认 30 秒。覆盖 LLM 思考 + 回复渲染；正常路径会提前关闭。 */
    private static final int WINDOW_TICKS = 30 * 20;
    private static final int GROUP_PRESENTATION_TICKS = 2 * 20;

    private static final Object PRIVATE_CHAT = new Object();
    private static final Object GROUP_PRESENTATION = new Object();
    private static final Map<UUID, Window> OPEN = new HashMap<>();

    private record Window(MinecraftServer server, String stableId, Map<Object, Long> sources) {}

    private PhoneChatSourceController() {
    }

    /**
     * 开启（或刷新）某女仆的手机来源窗口，并通知所有客户端开始播放手机动画。
     * 服务端主线程调用；重复调用只刷新到期时间，不重复广播。
     */
    public static void open(EntityMaid maid) {
        open(maid, PRIVATE_CHAT, WINDOW_TICKS);
    }

    /** Each group reply owns its window independently of private chat or another group reply. */
    public static Runnable openGroupReply(EntityMaid maid) {
        Object source = new Object();
        open(maid, source, WINDOW_TICKS);
        return () -> close(maid, source);
    }

    /** A committed reply remains visible during the transition from generation to message playback. */
    public static void groupReplyPublished(EntityMaid maid) {
        open(maid, GROUP_PRESENTATION, GROUP_PRESENTATION_TICKS);
    }

    private static void open(EntityMaid maid, Object source, int ticks) {
        if (maid == null || maid.level().getServer() == null) {
            return;
        }
        String stableId = stableIdOf(maid);
        if (stableId == null) {
            LOGGER.warn("[PhoneChatSource] open 失败：女仆 {} 尚未生成 stableId", maid.getUUID());
            return;
        }
        var server = maid.level().getServer();
        long expire = server.getTickCount() + ticks;
        var window = OPEN.computeIfAbsent(maid.getUUID(), ignored -> new Window(server, stableId, new HashMap<>()));
        boolean wasOpen = !window.sources().isEmpty();
        window.sources().put(source, expire);
        if (!wasOpen) {
            broadcast(server, stableId, true);
        }
    }

    /**
     * 关闭某女仆的手机来源窗口，通知所有客户端收起手机动画（播放放下段）。
     * 幂等：窗口本未开启时不广播。
     */
    public static void close(EntityMaid maid) {
        close(maid, PRIVATE_CHAT);
    }

    private static void close(EntityMaid maid, Object source) {
        if (maid == null) return;
        var window = OPEN.get(maid.getUUID());
        if (window == null || window.sources().remove(source) == null || !window.sources().isEmpty()) return;
        OPEN.remove(maid.getUUID());
        broadcast(window.server(), window.stableId(), false);
    }

    /** 服务端每 tick：窗口超时兜底关闭（LLM 长时间无响应时的保护）。 */
    public static void tick(MinecraftServer server) {
        if (OPEN.isEmpty()) {
            return;
        }
        long now = server.getTickCount();
        Iterator<Window> it = OPEN.values().iterator();
        while (it.hasNext()) {
            var window = it.next();
            if (window.server() != server) continue;
            window.sources().values().removeIf(expiry -> expiry <= now);
            if (!window.sources().isEmpty()) continue;
            it.remove();
            broadcast(server, window.stableId(), false);
        }
    }

    /** Stop the windows on shutdown or logout, including on clients that remain in the world. */
    public static void clearAll() {
        for (Window window : OPEN.values()) broadcast(window.server(), window.stableId(), false);
        OPEN.clear();
    }

    /** 该女仆当前是否处于手机来源窗口内（供服务端内部判断用）。 */
    public static boolean isOpen(UUID maidUuid) {
        return maidUuid != null && OPEN.containsKey(maidUuid);
    }

    /** 广播状态到所有玩家。 */
    private static void broadcast(MinecraftServer server, String stableId, boolean active) {
        PacketDistributor.sendToAllPlayers(new S2CPhoneChatSourcePacket(stableId, active));
    }

    /** 取女仆稳定 ID；未实现 {@link StableIdProvider} 或尚未生成时返回 null。 */
    private static String stableIdOf(EntityMaid maid) {
        if (maid instanceof StableIdProvider provider) {
            return provider.getStableId();
        }
        return null;
    }

}
