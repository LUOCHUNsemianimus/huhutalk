package com.huhutalk.network;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.CredentialStatus;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextSource;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Action;
import com.huhutalk.network.GroupDialoguePaymentPayloads.BudgetRequest;
import com.huhutalk.network.GroupDialoguePaymentPayloads.BudgetReceipt;
import com.huhutalk.network.GroupDialoguePaymentPayloads.PersonalRequest;
import com.huhutalk.network.GroupDialoguePaymentPayloads.PersonalReceipt;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus;
import io.netty.buffer.ByteBufUtil;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Receipt;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Request;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Result;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Session;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupDialoguePaymentPayloadsTest {
    @Test
    public void mutationsAreRateLimitedAndBoundToOneConnection() {
        var alice = new Session();
        var bob = new Session();
        var request = new Request(UUID.randomUUID(), alice.token, 1, null, Action.SET_LLM, 0, 0, "fake-key");
        assertEquals(Result.OK, alice.accept(request, 0));
        var second = new Request(UUID.randomUUID(), alice.token, 2, null, Action.SET_LLM, 0, 0, "fake-key");
        assertEquals(Result.SLOW_DOWN, alice.accept(second, 1));
        assertEquals(Result.STALE, alice.accept(second, 100_000_000L));
        var read = new Request(UUID.randomUUID(), null, 99, null, Action.READ, 0, 0, "");
        assertEquals(Result.OK, alice.accept(read, 100_000_000L));
        var forged = new Request(UUID.randomUUID(), bob.token, 99, null, Action.SET_LLM, 0, 0, "fake-key");
        assertEquals(Result.STALE, alice.accept(forged, 200_000_000L));
        var third = new Request(UUID.randomUUID(), alice.token, 3, null, Action.SET_LLM, 0, 0, "fake-key");
        assertEquals(Result.OK, alice.accept(third, 200_000_000L));
        assertEquals(Result.STALE, bob.accept(request, 0));
    }

    @Test
    public void saveRequestIsRedactedAndReceiptOnlyCarriesStatus() {
        String fake = "fake-key-for-wire-test";
        var request = new Request(UUID.randomUUID(), UUID.randomUUID(), 1, null, Action.SET_TTS, 0, 0, fake);
        assertFalse(request.toString().contains(fake));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            Request.CODEC.encode(buffer, request);
            assertEquals(request, Request.CODEC.decode(buffer));
            buffer.clear();
            var status = new Receipt(request.exchange(), Result.OK, request.token(),
                    new CredentialStatus(false, null, 0),
                    new CredentialStatus(true, "dashscope-tts", 1), null);
            Receipt.CODEC.encode(buffer, status);
            assertFalse(buffer.toString(StandardCharsets.UTF_8).contains(fake));
            assertEquals(status, Receipt.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    public void originalV2WireFixtures() {
        var id = new UUID(0, 0);
        var token = new UUID(0, 1);
        var request = new Request(id, token, 1, null, Action.ENABLE_RECOGNITION, 2, 0, null);
        var status = new SponsorStatus(true, 12, 2, 3, true, true, true, null);
        var receipt = new Receipt(id, Result.OK, token, null, null, status);
        var absent = new CredentialStatus(false, null, 0);
        var personal = new Receipt(id, Result.OK, token, absent, absent, null);
        String exchangeBytes = "00000000000000000000000000000000";
        String tokenBytes = "00000000000000000000000000000001";
        String requestBytes = exchangeBytes + "01" + tokenBytes + "0100070200";
        String receiptPrefix = exchangeBytes + "00" + tokenBytes;
        assertWire(requestBytes, Request.CODEC, request);
        assertWire(requestBytes + "04", PersonalRequest.CODEC, new PersonalRequest(request, 4));
        assertWire(receiptPrefix + "01010c020301010100", Receipt.CODEC, receipt);
        assertWire(receiptPrefix + "00000000000000", PersonalReceipt.CODEC, new PersonalReceipt(personal));
    }

    private static <T> void assertWire(String hex, net.minecraft.network.codec.StreamCodec<FriendlyByteBuf, T> codec,
                                       T value) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buffer, value);
            assertEquals(hex, ByteBufUtil.hexDump(buffer));
            assertEquals(value, codec.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void legacyGroupReadReceiptCarriesOnlyRepresentableSponsorSource() {
        var exchange = UUID.randomUUID();
        var token = UUID.randomUUID();
        var ready = new TextSource(TextState.READY, "dashscope-llm", "qwen-plus");
        var disabled = new TextSource(TextState.SPONSOR_DISABLED, null, null);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var receipt : new Receipt[] {
                    new Receipt(exchange, Result.OK, token, null, null,
                            new SponsorStatus(true, 12, 2, 3, true, true, true, ready)),
                    new Receipt(exchange, Result.OK, token, null, null,
                            new SponsorStatus(false, 0, 0, 0, true, false, false, disabled)),
                    new Receipt(exchange, Result.OK, token, null, null,
                            new SponsorStatus(false, 0, 0, 0, true, false, false, null)),
                    new Receipt(exchange, Result.UNAVAILABLE, null, null, null, null)}) {
                Receipt.CODEC.encode(buffer, receipt);
                assertEquals(receipt, Receipt.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    public void sponsorBudgetActionsAndStatusRoundTrip() {
        var group = UUID.randomUUID();
        var token = UUID.randomUUID();
        var exchange = UUID.randomUUID();
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var request : new Request[] {
                    new Request(exchange, token, 1, group, Action.ENABLE, 5, 0, null),
                    new Request(exchange, token, 2, group, Action.ENABLE, 6, -1, null),
                    new Request(exchange, token, 3, group, Action.DISABLE, 7, 0, null),
                    new Request(exchange, token, 4, group, Action.RESUME, 8, 0, null)}) {
                BudgetRequest.CODEC.encode(buffer, new BudgetRequest(request));
                assertEquals(request, BudgetRequest.CODEC.decode(buffer).request());
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
            var sponsor = new com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus(
                    false, 0, 18, 9, true, false, true, new TextSource(TextState.SPONSOR_DISABLED, null, null),
                    true, true, true, 13, 2, 3);
            var receipt = new Receipt(exchange, Result.OK, token, null, null, sponsor);
            BudgetReceipt.CODEC.encode(buffer, new BudgetReceipt(receipt));
            assertEquals(receipt, BudgetReceipt.CODEC.decode(buffer).receipt());
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void personalRecognitionRoundTripsAndUsesExistingNonceReplayProtection() {
        var session = new Session();
        var request = new Request(UUID.randomUUID(), session.token, 1, null, Action.ENABLE_RECOGNITION, 2, 0, null);
        var personal = new GroupDialoguePaymentPayloads.PersonalRequest(request, 3);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            GroupDialoguePaymentPayloads.PersonalRequest.CODEC.encode(buffer, personal);
            var decoded = GroupDialoguePaymentPayloads.PersonalRequest.CODEC.decode(buffer);
            assertEquals(personal, decoded);
            assertEquals(Result.STALE, new Session().accept(decoded.request(), 0));
            assertEquals(Result.OK, session.accept(decoded.request(), 0));
            assertEquals(Result.STALE, session.accept(decoded.request(), 200_000_000L));
            buffer.clear();
            var status = new com.huhutalk.core.social.groupdialogue.GroupPaymentService.RecognitionStatus(
                    true, true, 3, "*.cn-beijing.maas.aliyuncs.com");
            var llm = new CredentialStatus(true, "dashscope-llm", 3);
            var tts = new CredentialStatus(false, null, 0);
            var reply = new GroupDialoguePaymentPayloads.PersonalReceipt(
                    new Receipt(request.exchange(), Result.OK, session.token, llm, tts, null, status,
                            new TextSource(TextState.READY, "dashscope-llm", "qwen-plus")));
            GroupDialoguePaymentPayloads.PersonalReceipt.CODEC.encode(buffer, reply);
            assertEquals(reply, GroupDialoguePaymentPayloads.PersonalReceipt.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }
}
