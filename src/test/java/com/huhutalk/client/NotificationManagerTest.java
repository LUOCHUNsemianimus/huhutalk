package com.huhutalk.client;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import org.junit.Test;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import static org.junit.Assert.*;

public class NotificationManagerTest {
    @Test public void playerCountsAreIsolatedClearedAndSaturating() throws Exception {
        Field dnd = HuhuTalkClientSettings.class.getDeclaredField("dndEnabled");
        Field currentWorld = NotificationManager.class.getDeclaredField("currentWorldKey");
        Field playersField = NotificationManager.class.getDeclaredField("PLAYER_UNREAD");
        Field maidsField = NotificationManager.class.getDeclaredField("UNREAD_BY_WORLD");
        dnd.setAccessible(true);
        currentWorld.setAccessible(true);
        playersField.setAccessible(true);
        maidsField.setAccessible(true);
        boolean oldDnd = dnd.getBoolean(null);
        Object oldWorld = currentWorld.get(null);
        Map<?, ?> players = (Map<?, ?>) playersField.get(null);
        Map<?, ?> maids = (Map<?, ?>) maidsField.get(null);
        Map<?, ?> oldPlayers = new HashMap<>(players);
        Map<?, ?> oldMaids = new HashMap<>(maids);
        try {
        dnd.setBoolean(null, false);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        String world = UUID.randomUUID().toString();
        NotificationManager.onWorldChanged(world);
        NotificationManager.clearAll();
        NotificationManager.addPlayerUnread(a, 2);
        NotificationManager.addPlayerUnread(b, 3);
        assertEquals(5, NotificationManager.getTotalUnread());
        NotificationManager.clearPlayerUnread(a);
        assertEquals(0, NotificationManager.getPlayerUnread(a));
        assertEquals(3, NotificationManager.getPlayerUnread(b));
        NotificationManager.onWorldChanged(world + "other");
        assertEquals(0, NotificationManager.getTotalUnread());
        NotificationManager.onWorldChanged(world);
        NotificationManager.addPlayerUnread(b, Integer.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, NotificationManager.getTotalUnread());
        NotificationManager.clearPlayerUnreadAll();
        assertEquals(0, NotificationManager.getTotalUnread());
        NotificationManager.addPlayerUnread(null, 1);
        NotificationManager.addPlayerUnread(a, 0);
        NotificationManager.addPlayerUnread(a, -1);
        assertEquals(0, NotificationManager.getTotalUnread());
        dnd.setBoolean(null, true);
        NotificationManager.addPlayerUnread(a, 1);
        assertEquals(0, NotificationManager.getPlayerUnread(a));
        } finally {
            restoreMap(playersField, oldPlayers);
            restoreMap(maidsField, oldMaids);
            currentWorld.set(null, oldWorld);
            dnd.setBoolean(null, oldDnd);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void restoreMap(Field field, Map<?, ?> snapshot) throws IllegalAccessException {
        Map map = (Map) field.get(null);
        map.clear();
        map.putAll(snapshot);
    }
}
