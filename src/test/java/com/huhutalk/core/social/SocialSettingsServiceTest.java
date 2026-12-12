package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.network.SocialSettingsPayloads.*;
import com.huhutalk.core.space.SpaceService.AutomaticSource;
import com.huhutalk.core.space.SpaceService.SourceStatus;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.Assert.*;

public class SocialSettingsServiceTest {
    private static final ResourceLocation WORLD = new ResourceLocation("minecraft", "overworld");
    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final String MAID = UUID.randomUUID().toString();
    private static final Function<String, Optional<Scope>> OWNED = id ->
            MAID.equals(id) ? Optional.of(new Scope(PLAYER, id)) : Optional.empty();

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void sourceReadChecksSessionDimensionAndLiveOwnership() {
        var request = new SourceRequest(UUID.randomUUID(), WORLD, MAID);
        assertEquals(Status.UNAVAILABLE, SocialSettingsService.readSource(false, WORLD, request,
                id -> { throw new AssertionError(id); }).status());
        assertEquals(Status.UNAVAILABLE, SocialSettingsService.readSource(true,
                new ResourceLocation("minecraft", "the_nether"), request,
                id -> { throw new AssertionError(id); }).status());
        var invalid = new SourceRequest(request.exchange(), WORLD, "");
        assertEquals(Status.INVALID, SocialSettingsService.readSource(true, WORLD, invalid,
                id -> { throw new AssertionError(id); }).status());
        var denied = SocialSettingsService.readSource(true, WORLD, request,
                id -> AutomaticSource.unavailable(SourceStatus.MAID_UNAVAILABLE));
        assertEquals(Status.UNAVAILABLE, denied.status());
        assertNull(denied.source());

        var missing = AutomaticSource.unavailable(SourceStatus.CREDENTIAL_MISSING);
        var receipt = SocialSettingsService.readSource(true, WORLD, request, id -> {
            assertEquals(MAID, id);
            return missing;
        });
        assertEquals(new SourceReceipt(request.exchange(), Status.OK, missing), receipt);
        assertEquals("", receipt.source().provider());
        assertEquals("", receipt.source().model());
    }

    @Test public void sourceCodecBoundsLabelsAndRejectsInvalidStatus() {
        var exchange = UUID.randomUUID();
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var label = "m".repeat(AutomaticSource.MAX_LABEL);
            var request = new SourceRequest(exchange, WORLD, MAID);
            SourceRequest.CODEC.encode(buffer, request);
            assertEquals(request, SourceRequest.CODEC.decode(buffer));
            for (var status : SourceStatus.values()) {
                var source = status == SourceStatus.AVAILABLE ? new AutomaticSource(status, label, label)
                        : AutomaticSource.unavailable(status);
                var receipt = new SourceReceipt(exchange, Status.OK, source);
                SourceReceipt.CODEC.encode(buffer, receipt);
                assertEquals(receipt, SourceReceipt.CODEC.decode(buffer));
            }
            assertEquals(0, buffer.readableBytes());
            assertEquals("", AutomaticSource.publicLabel("https://fixture.invalid"));
            for (var source : new AutomaticSource[] {
                    new AutomaticSource(SourceStatus.AVAILABLE, label + "x", ""),
                    new AutomaticSource(SourceStatus.AVAILABLE, "", label + "x") }) {
                buffer.clear();
                assertThrows(EncoderException.class,
                        () -> SourceReceipt.CODEC.encode(buffer, new SourceReceipt(exchange, Status.OK, source)));
            }
            buffer.clear();
            buffer.writeUUID(exchange);
            buffer.writeEnum(Status.OK);
            buffer.writeVarInt(SourceStatus.values().length);
            assertThrows(IndexOutOfBoundsException.class, () -> SourceReceipt.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test public void worldWritesRequireAdminAndMergeWithCurrentValues() throws Exception {
        var root = temp.newFolder().toPath();
        var store = new SocialPolicyStore(root);
        assertFalse(settings(store, false, "", Field.READ, 0, OWNED).snapshot().canEditWorld());
        assertEquals(Status.FORBIDDEN, settings(store, false, "", Field.DAILY_LIMIT, 7, OWNED).status());
        assertEquals(Status.INVALID, settings(store, true, "", Field.DAILY_LIMIT, -1, OWNED).status());
        assertEquals(Status.OK, settings(store, true, "", Field.DAILY_LIMIT, 7, OWNED).status());
        var reply = settings(store, true, "", Field.WORLD_SPACE_POST, 0, OWNED);
        assertTrue(reply.snapshot().canEditWorld());
        assertEquals(7, reply.snapshot().world().dailyLimit());
        assertTrue(new SocialPolicyStore(root).world().blockSpacePost());
    }

    @Test public void maidSettingsRequireCurrentOwnerAndRespectOwnerRestrictions() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        var scope = new Scope(PLAYER, MAID);
        assertEquals(Status.UNAVAILABLE, settings(store, true, MAID, Field.READ, 0,
                id -> Optional.of(new Scope(OTHER, id))).status());
        assertEquals(Status.UNAVAILABLE, settings(store, false, MAID, Field.SOCIAL, 0,
                id -> Optional.empty()).status());
        assertEquals(Status.INVALID, settings(store, false, MAID, Field.SHARING, 2, OWNED).status());
        assertEquals(Status.OK, settings(store, false, "", Field.PRIVATE_CHAT, 0, OWNED).status());
        var reply = settings(store, false, MAID, Field.SHARING, 1, OWNED);
        assertEquals(Status.OK, reply.status());
        assertEquals(1, store.preferences(scope).sharing());
        assertFalse(reply.snapshot().effective().privateChat());
        assertFalse(store.ownerRestrictions(OTHER).blockPrivateChat());
    }

    @Test public void eventBudgetReadsAndAuthorizedZeroAreIsolatedByWorld() throws Exception {
        var root = temp.newFolder().toPath();
        var store = new SocialPolicyStore(root);
        var budget = store.groupEvents();
        var chat = new GroupChatStore(root);
        var read = new EventBudgetRequest(UUID.randomUUID(), WORLD, false, 0);
        var write = new EventBudgetRequest(UUID.randomUUID(), WORLD, true, 0);
        assertEquals(50, SocialSettingsService.applyBudget(budget, chat, WORLD, false, read, 0).remaining());
        assertEquals(Status.FORBIDDEN, SocialSettingsService.applyBudget(budget, chat, WORLD, false, write, 0).status());
        assertEquals(Status.UNAVAILABLE, SocialSettingsService.applyBudget(budget, chat,
                new ResourceLocation("minecraft", "the_nether"), true, write, 0).status());
        assertEquals(50, budget.balance(0).limit());
        assertEquals(Status.OK, SocialSettingsService.applyBudget(budget, chat, WORLD, true, write, 0).status());
        assertEquals(0, new SocialPolicyStore(root).groupEvents().balance(0).remaining());
        assertEquals(50, new SocialPolicyStore(temp.newFolder().toPath()).groupEvents().balance(0).limit());
        assertEquals(12, store.world().dailyLimit());
    }

    private Receipt settings(SocialPolicyStore store, boolean admin, String maid, Field field, int value,
                             Function<String, Optional<Scope>> lookup) throws Exception {
        return SocialSettingsService.apply(store, PLAYER, admin, lookup,
                new Request(UUID.randomUUID(), WORLD, maid, field, value), 0);
    }
}
