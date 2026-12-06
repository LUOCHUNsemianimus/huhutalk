package com.huhutalk.client;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.init.HuhuTalkSounds;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** 未读消息管理器：各世界及联系人类型分别保存。 */
public class NotificationManager {
    public enum ContactType { MAID, PLAYER }

    /** contactId 为女仆 stableId 或玩家 UUID 字符串。 */
    public record NewNotification(ContactType type, String contactId, String preview) {
        public NewNotification(ContactType type, String contactId) {
            this(type, contactId, "");
        }
    }

    private static String currentWorldKey = "default";
    private static String preferencesOwner = "default";
    private static final Map<String, Map<String, Integer>> UNREAD_BY_WORLD = new HashMap<>();
    private static final Map<String, Map<UUID, Integer>> PLAYER_UNREAD_BY_WORLD = new HashMap<>();
    private static final CopyOnWriteArrayList<Consumer<NewNotification>> LISTENERS = new CopyOnWriteArrayList<>();

    /** 切换世界：保留各世界数据，只切换当前指向。 */
    public static void onWorldChanged(String newKey) {
        currentWorldKey = newKey;
    }

    static void setPreferencesOwner(String owner) {
        preferencesOwner = owner;
    }

    public static HuhuTalkClientSettings.ContactPreferences preferences(ContactType type, String contactId) {
        return HuhuTalkClientSettings.getContactPreferences(preferencesOwner, type.name(), contactId);
    }

    public static void setPreferences(ContactType type, String contactId, HuhuTalkClientSettings.ContactPreferences preferences) {
        HuhuTalkClientSettings.setContactPreferences(preferencesOwner, type.name(), contactId, preferences);
    }

    public static String playerNickname(String id) {
        return HuhuTalkClientSettings.getPlayerNickname(preferencesOwner, id);
    }

    public static String playerDisplayName(UUID id, String fallback) {
        String nickname = playerNickname(id.toString());
        return nickname.isBlank() ? fallback : nickname;
    }

    public static void setPlayerNickname(String id, String nickname) {
        HuhuTalkClientSettings.setPlayerNickname(preferencesOwner, id, nickname);
    }

    private static Map<String, Integer> current() {
        return UNREAD_BY_WORLD.computeIfAbsent(currentWorldKey, k -> new HashMap<>());
    }

    private static Map<UUID, Integer> currentPlayers() {
        return PLAYER_UNREAD_BY_WORLD.computeIfAbsent(currentWorldKey, k -> new HashMap<>());
    }

    /** 注册或移除新通知监听器；回调在调用线程执行。 */
    public static void addNotificationListener(Consumer<NewNotification> listener) {
        LISTENERS.addIfAbsent(java.util.Objects.requireNonNull(listener));
    }

    public static void removeNotificationListener(Consumer<NewNotification> listener) {
        LISTENERS.remove(listener);
    }

    public static void addUnread(String stableId) {
        addUnread(stableId, 1);
    }

    /** 按指定条数累加女仆未读。 */
    public static void addUnread(String stableId, int count) {
        addUnread(stableId, count, HuhuTalkSounds::playMsgReceiveOuter);
    }

    static void addUnread(String stableId, int count, Runnable sound) {
        addUnread(stableId, count, "", sound);
    }

    public static void addUnread(String stableId, int count, String preview) {
        addUnread(stableId, count, preview, HuhuTalkSounds::playMsgReceiveOuter);
    }

    private static void addUnread(String stableId, int count, String preview, Runnable sound) {
        if (stableId == null || stableId.isBlank() || count <= 0 || HuhuTalkClientSettings.isDndEnabled()) return;
        current().merge(stableId, count, NotificationManager::saturatingAdd);
        notifyNew(ContactType.MAID, stableId, preview, sound);
    }

    public static void addPlayerUnread(UUID playerId) {
        addPlayerUnread(playerId, 1);
    }

    public static void addPlayerUnread(UUID playerId, int count) {
        addPlayerUnread(playerId, count, HuhuTalkSounds::playMsgReceiveOuter);
    }

    static void addPlayerUnread(UUID playerId, int count, Runnable sound) {
        addPlayerUnread(playerId, count, "", sound);
    }

    public static void addPlayerUnread(UUID playerId, int count, String preview) {
        addPlayerUnread(playerId, count, preview, HuhuTalkSounds::playMsgReceiveOuter);
    }

    private static void addPlayerUnread(UUID playerId, int count, String preview, Runnable sound) {
        if (playerId == null || count <= 0 || HuhuTalkClientSettings.isDndEnabled()) return;
        currentPlayers().merge(playerId, count, NotificationManager::saturatingAdd);
        notifyNew(ContactType.PLAYER, playerId.toString(), preview, sound);
    }

    private static void notifyNew(ContactType type, String contactId, String preview, Runnable sound) {
        if (preferences(type, contactId).muted()) return;
        sound.run();
        NewNotification notification = new NewNotification(type, contactId, preview);
        for (Consumer<NewNotification> listener : LISTENERS) listener.accept(notification);
    }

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

    public static int getPlayerUnread(UUID playerId) {
        return currentPlayers().getOrDefault(playerId, 0);
    }

    public static void clearPlayerUnread(UUID playerId) {
        currentPlayers().remove(playerId);
    }

    /** 当前世界两类未读总和，饱和于 int 上限。 */
    public static int getTotalUnread() {
        int total = 0;
        for (int count : current().values()) total = saturatingAdd(total, count);
        for (int count : currentPlayers().values()) total = saturatingAdd(total, count);
        return total;
    }

    public static void clearAll() {
        current().clear();
        currentPlayers().clear();
    }
}
