package com.huhutalk.phone.pages;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import org.junit.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class LocalSettingChangeTest {
    @Test
    public void previewDoesNotApplyAndUndoWorksOnlyOnce() {
        var value = new AtomicBoolean(false);
        var change = new LocalSettingChange(value::get, value::set, true);
        assertFalse(value.get());
        assertFalse(change.undo(0));
        assertTrue(change.confirm(0));
        assertFalse(change.confirm(1));
        assertTrue(value.get());
        assertTrue(change.undo(TimeUnit.SECONDS.toNanos(89)));
        assertFalse(value.get());
        assertFalse(change.undo(TimeUnit.SECONDS.toNanos(89)));
    }

    @Test
    public void cancellingLeavesSettingUntouched() {
        var value = new AtomicBoolean(false);
        var change = new LocalSettingChange(value::get, value::set, true);
        change.cancel();
        assertEquals(LocalSettingChange.State.CANCELLED, change.state());
        assertFalse(change.confirm(0));
        assertFalse(change.undo(0));
        assertFalse(value.get());
    }

    @Test
    public void expiresAtNinetySeconds() {
        var value = new AtomicBoolean(false);
        var change = new LocalSettingChange(value::get, value::set, true);
        assertTrue(change.confirm(0));
        assertFalse(change.undo(TimeUnit.SECONDS.toNanos(90)));
        assertTrue(value.get());
    }

    @Test
    public void interveningChangePreventsWrites() {
        var value = new AtomicBoolean(false);
        var stalePreview = new LocalSettingChange(value::get, value::set, true);
        value.set(true);
        assertFalse(stalePreview.confirm(0));

        var confirmed = new LocalSettingChange(value::get, value::set, false);
        assertTrue(confirmed.confirm(0));
        value.set(true);
        assertFalse(confirmed.undo(1));
        value.set(false);
        assertFalse(confirmed.undo(2));
    }

    @Test
    public void onlyRecognizesExplicitAllowlistedCommands() {
        assertTrue(LocalSettingChange.eligible(SettingsGuide.parse("开启免打扰")));
        assertTrue(SettingsGuide.parse("Disable immersive chat.").value() == 0);
        assertNull(SettingsGuide.parse("change my API key"));
        assertNull(SettingsGuide.parse("turn off group sponsorship"));
        assertNull(SettingsGuide.parse("can you explain how to turn on do not disturb"));
    }

    @Test
    public void typingPreviewRequiresAnExactlyRestorableLoadedValue() throws ReflectiveOperationException {
        assertTypingPreview("charTypingMs", SettingsGuide.TYPING, 50);
        assertTypingPreview("maxTypingMs", SettingsGuide.MAX, 100);
    }

    private void assertTypingPreview(String fieldName, SettingsGuide item, long minimum)
            throws ReflectiveOperationException {
        // Loading accepts positive durations below the setter minimum.
        var field = HuhuTalkClientSettings.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        long original = field.getLong(null);
        var request = new SettingsGuide.Request(item, 200, null);
        try {
            field.setLong(null, minimum - 1);
            assertNull(LocalSettingChange.offer(request));
            assertEquals(minimum - 1, field.getLong(null));
            field.setLong(null, minimum + 1);
            assertNotNull(LocalSettingChange.offer(request));
            assertEquals(minimum + 1, field.getLong(null));
        } finally {
            field.setLong(null, original);
        }
    }
}
