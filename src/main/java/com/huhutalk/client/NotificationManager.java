package com.huhutalk.client;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.init.HuhuTalkSounds;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 未读消息管理器（按世界隔离）。
 * 键为女仆 stableId（死亡/复活不变）。
 * 切换世界时调用 onWorldChanged，数据互不干扰。
 * <p>
 * 开启「消息免打扰」后，新增未读会被抑制（桌面红点/通知不再出现）。
 */
public class NotificationManager {
    public enum ContactType { MAID, PLAYER }

    private static String preferencesOwner = "default";

    static void setPreferencesOwner(String owner) { preferencesOwner = owner; }
    public static HuhuTalkClientSettings.ContactPreferences preferences(ContactType type, String id) {
        return HuhuTalkClientSettings.getContactPreferences(preferencesOwner, type.name(), id);
    }
    public static void setPreferences(ContactType type, String id, HuhuTalkClientSettings.ContactPreferences value) {
        HuhuTalkClientSettings.setContactPreferences(preferencesOwner, type.name(), id, value);
    }
    public static boolean isPinned(ContactType type, String id) { return preferences(type, id).pinned(); }
    public static void setPinned(ContactType type, String id, boolean value) {
        setPreferences(type, id, new HuhuTalkClientSettings.ContactPreferences(preferences(type, id).muted(), value));
    }
    public static String playerNickname(String id) { return HuhuTalkClientSettings.getPlayerNickname(preferencesOwner, id); }
    public static String playerDisplayName(UUID id, String fallback) {
        String nickname = playerNickname(id.toString());
        return nickname.isBlank() ? fallback : nickname;
    }
    public static void setPlayerNickname(String id, String nickname) {
        HuhuTalkClientSettings.setPlayerNickname(preferencesOwner, id, nickname);
    }
    static void resetContactPreferences() { preferencesOwner = "default"; }

    private static final Map<String, Map<UUID, Integer>> PLAYER_UNREAD = new HashMap<>();

    private static String currentWorldKey = "default";
    private static final Map<String, Map<String, Integer>> UNREAD_BY_WORLD = new HashMap<>();

    /** 切换世界：保留各世界数据，只切换当前指向 */
    public static void onWorldChanged(String newKey) {
        currentWorldKey = newKey;
        UNREAD_BY_WORLD.putIfAbsent(newKey, new HashMap<>());
    }

    /** 当前世界未读表 */
    private static Map<String, Integer> current() {
        return UNREAD_BY_WORLD.computeIfAbsent(currentWorldKey, k -> new HashMap<>());
    }

    public static void addUnread(String stableId) {
        if (HuhuTalkClientSettings.isDndEnabled() || preferences(ContactType.MAID, stableId).muted()) return; // 消息免打扰
        current().merge(stableId, 1, NotificationManager::saturatingAdd);
        // 界面外通知音（受 DND 影响，带 1.5s 限频）：产生未读红点时播放
        HuhuTalkSounds.playMsgReceiveOuter();
    }

    /** 按指定条数累加未读（用于按断句分段计数的女仆回复） */
    public static void addUnread(String stableId, int count) {
        if (count <= 0) return;
        if (HuhuTalkClientSettings.isDndEnabled() || preferences(ContactType.MAID, stableId).muted()) return; // 消息免打扰
        current().merge(stableId, count, NotificationManager::saturatingAdd);
        // 界面外通知音（受 DND 影响，带 1.5s 限频）：产生未读红点时播放
        HuhuTalkSounds.playMsgReceiveOuter();
    }

    /** 防溢出的饱和加法（未读计数不越 int 上限，避免翻转为负数） */
    private static int saturatingAdd(int a, int b) {
        long s = (long) a + b;
        return s > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) s;
    }

    public static int getUnread(String stableId) {
        return current().getOrDefault(stableId, 0);
    }

    public static void clear(String stableId) {
        current().put(stableId, 0);
    }

    private static Map<UUID, Integer> currentPlayers() {
        return PLAYER_UNREAD.computeIfAbsent(currentWorldKey, k -> new HashMap<>());
    }

    public static void addPlayerUnread(UUID playerId, int count) {
        if (playerId == null || count <= 0 || HuhuTalkClientSettings.isDndEnabled() || preferences(ContactType.PLAYER, playerId.toString()).muted()) return;
        currentPlayers().merge(playerId, count, NotificationManager::saturatingAdd);
    }

    public static int getPlayerUnread(UUID playerId) { return currentPlayers().getOrDefault(playerId, 0); }
    public static void clearPlayerUnread(UUID playerId) { currentPlayers().remove(playerId); }
    public static void clearPlayerUnreadAll() { PLAYER_UNREAD.clear(); }

    /** 当前世界所有未读总和 */
    public static int getTotalUnread() {
        int total = 0;
        for (int count : current().values()) total = saturatingAdd(total, count);
        for (int count : currentPlayers().values()) total = saturatingAdd(total, count);
        return total;
    }

    /** 清空当前世界所有未读 */
    public static void clearAll() {
        current().clear();
        currentPlayers().clear();
    }
}