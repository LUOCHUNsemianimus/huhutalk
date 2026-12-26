package com.huhutalk.network;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Provider;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Slot;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Action;
import com.huhutalk.network.GroupDialoguePaymentPayloads.DeepSeekRequest;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Request;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class GroupDialoguePaymentPayloadsTest {
    @Test
    public void mapsDedicatedAndLegacyCredentials() {
        assertEquals(Provider.DEEPSEEK_LLM, GroupDialoguePaymentPayloads.credentialProvider(
                Slot.LLM, packet(null, Action.SET_LLM)));
        assertEquals(Provider.DASHSCOPE_LLM, GroupDialoguePaymentPayloads.credentialProvider(Slot.LLM, null));
        assertEquals(Provider.DASHSCOPE_TTS, GroupDialoguePaymentPayloads.credentialProvider(Slot.TTS, null));
    }

    @Test
    public void onlyAcceptsPersonalLlmSave() {
        for (Action action : Action.values()) {
            assertEquals(action == Action.SET_LLM, packet(null, action).isPersonalLlmSave());
            assertFalse(packet(UUID.randomUUID(), action).isPersonalLlmSave());
        }
    }

    @Test
    public void dedicatedRequestRoundTripsWithCredentialVersion() {
        var expected = packet(null, Action.SET_LLM);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            DeepSeekRequest.CODEC.encode(buffer, expected);
            assertEquals(expected, DeepSeekRequest.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    private static DeepSeekRequest packet(UUID group, Action action) {
        return new DeepSeekRequest(new Request(UUID.randomUUID(), UUID.randomUUID(), 3, group, action, 4, 0,
                "synthetic-test-value"));
    }
}
