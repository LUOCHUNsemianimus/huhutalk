package com.huhutalk.common.voice;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：全局设备槽位容量、第三路拒绝、关闭后可复用与重复 close 幂等。 */
public class VoiceDeviceSlotsTest {

    @Test
    public void twoSlotsFillThirdIsRejectedAndCloseReturnsCapacity() {
        VoiceDeviceSlots slots = new VoiceDeviceSlots(2);
        VoiceDeviceSlots.Lease first = slots.tryAcquireLease();
        VoiceDeviceSlots.Lease second = slots.tryAcquireLease();
        assertNotNull(first);
        assertNotNull(second);
        assertEquals(2, slots.inUse());
        assertNull(slots.tryAcquireLease());

        first.close();
        assertEquals(1, slots.inUse());
        VoiceDeviceSlots.Lease third = slots.tryAcquireLease();
        assertNotNull(third);
        assertEquals(2, slots.inUse());
        assertNull(slots.tryAcquireLease());

        second.close();
        third.close();
        assertEquals(0, slots.inUse());
    }

    @Test
    public void repeatedCloseDoesNotIncreaseCapacity() {
        VoiceDeviceSlots slots = new VoiceDeviceSlots(2);
        VoiceDeviceSlots.Lease first = slots.tryAcquireLease();
        VoiceDeviceSlots.Lease second = slots.tryAcquireLease();
        assertNotNull(first);
        assertNotNull(second);

        first.close();
        first.close();
        first.close();
        assertTrue(first.isClosed());
        assertEquals(1, slots.inUse());

        // 重复 close 不能伪造出第二个空位；此时仍只剩 1 个可用槽位。
        VoiceDeviceSlots.Lease replacement = slots.tryAcquireLease();
        assertNotNull(replacement);
        assertNull(slots.tryAcquireLease());

        second.close();
        second.close();
        replacement.close();
        replacement.close();
        assertEquals(0, slots.inUse());
    }
}
