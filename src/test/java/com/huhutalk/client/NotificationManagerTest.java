package com.huhutalk.client;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class NotificationManagerTest {
    private final List<NotificationManager.NewNotification> events = new ArrayList<>();
    private final Consumer<NotificationManager.NewNotification> listener = events::add;
    private Field dnd;
    private boolean originalDnd;
    private int sounds;
    private final Runnable sound = () -> sounds++;

    @Before public void setUp() throws Exception {
        dnd = HuhuTalkClientSettings.class.getDeclaredField("dndEnabled");
        dnd.setAccessible(true);
        originalDnd = dnd.getBoolean(null);
        dnd.setBoolean(null, false);
        NotificationManager.onWorldChanged("notification-test-a");
        NotificationManager.clearAll();
        NotificationManager.onWorldChanged("notification-test-b");
        NotificationManager.clearAll();
        NotificationManager.onWorldChanged("notification-test-a");
        NotificationManager.addNotificationListener(listener);
    }

    @After public void tearDown() throws Exception {
        NotificationManager.removeNotificationListener(listener);
        NotificationManager.clearAll();
        dnd.setBoolean(null, originalDnd);
    }

    @Test public void typesWorldsAndEventsAreIndependent() {
        UUID id = UUID.randomUUID();
        NotificationManager.addUnread(id.toString(), 2, sound);
        NotificationManager.addPlayerUnread(id, 3, sound);
        assertEquals(2, NotificationManager.getUnread(id.toString()));
        assertEquals(3, NotificationManager.getPlayerUnread(id));
        assertEquals(5, NotificationManager.getTotalUnread());
        assertEquals(2, sounds);
        assertEquals(2, events.size());
        assertEquals(new NotificationManager.NewNotification(NotificationManager.ContactType.MAID, id.toString()), events.get(0));
        assertEquals(new NotificationManager.NewNotification(NotificationManager.ContactType.PLAYER, id.toString()), events.get(1));
        NotificationManager.clear(id.toString());
        assertEquals(3, NotificationManager.getPlayerUnread(id));
        NotificationManager.onWorldChanged("notification-test-b");
        assertEquals(0, NotificationManager.getTotalUnread());
        NotificationManager.addPlayerUnread(id, 1, sound);
        NotificationManager.clearPlayerUnread(id);
        assertEquals(0, NotificationManager.getTotalUnread());
        NotificationManager.onWorldChanged("notification-test-a");
        assertEquals(3, NotificationManager.getPlayerUnread(id));
        assertEquals(3, sounds);
        assertEquals(3, events.size());
        NotificationManager.clearAll();
        assertEquals(0, NotificationManager.getTotalUnread());
    }

    @Test public void invalidAndDndDoNotNotifyAndTotalsSaturate() throws Exception {
        UUID id = UUID.randomUUID();
        NotificationManager.addUnread(null, 1, sound);
        NotificationManager.addUnread(" ", 1, sound);
        NotificationManager.addUnread("maid", 0, sound);
        NotificationManager.addPlayerUnread(null, 1, sound);
        NotificationManager.addPlayerUnread(id, 0, sound);
        NotificationManager.addPlayerUnread(id, -1, sound);
        dnd.setBoolean(null, true);
        NotificationManager.addUnread("maid", 1, sound);
        NotificationManager.addPlayerUnread(id, 2, sound);
        assertTrue(events.isEmpty());
        assertEquals(0, sounds);
        assertEquals(0, NotificationManager.getTotalUnread());
        dnd.setBoolean(null, false);
        NotificationManager.addUnread("maid", Integer.MAX_VALUE, sound);
        NotificationManager.addUnread("maid", 1, sound);
        NotificationManager.addPlayerUnread(id, Integer.MAX_VALUE, sound);
        NotificationManager.addPlayerUnread(id, 1, sound);
        assertEquals(Integer.MAX_VALUE, NotificationManager.getUnread("maid"));
        assertEquals(Integer.MAX_VALUE, NotificationManager.getPlayerUnread(id));
        assertEquals(Integer.MAX_VALUE, NotificationManager.getTotalUnread());
        assertEquals(4, events.size());
        assertEquals(4, sounds);
    }
}
