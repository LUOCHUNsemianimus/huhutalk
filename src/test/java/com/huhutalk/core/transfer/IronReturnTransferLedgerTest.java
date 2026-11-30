package com.huhutalk.core.transfer;

import net.minecraft.nbt.CompoundTag;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.util.UUID;

import static org.junit.Assert.*;

public final class IronReturnTransferLedgerTest {
    @Rule
    public final TemporaryFolder directory = new TemporaryFolder();

    @Test
    public void eachCheckpointSurvivesReloadAndCannotReopenAConsumedAttachment() throws IOException {
        var file = directory.getRoot().toPath().resolve("transfers.nbt");
        var key = new IronReturnTransferLedger.Key("goal", UUID.randomUUID(), UUID.randomUUID());
        var item = new CompoundTag();
        item.putString("id", "minecraft:iron_ingot");
        item.putInt("count", 1);
        var entry = new IronReturnTransferLedger.Entry(key, "stable", item, IronReturnTransferLedger.Stage.PREPARED);
        var ledger = new IronReturnTransferLedger(file);
        ledger.record(entry);
        for (var stage : IronReturnTransferLedger.Stage.values()) {
            ledger = new IronReturnTransferLedger(file);
            var checkpoint = ledger.get(key.id());
            assertEquals(stage, checkpoint.stage());
            assertEquals(item, checkpoint.stack());
            assertEquals(key, checkpoint.key());
            assertEquals(0, ledger.reserved("other"));
            if (stage == IronReturnTransferLedger.Stage.CLAIMED) {
                assertEquals(0, ledger.reserved("stable"));
                assertTrue(ledger.forOwner(key.owner()).isEmpty());
                var reloaded = ledger;
                assertThrows(IOException.class, () -> reloaded.record(entry));
            } else {
                assertEquals(1, ledger.reserved("stable"));
                assertEquals(1, ledger.forOwner(key.owner()).size());
                assertTrue(ledger.forOwner(UUID.randomUUID()).isEmpty());
                ledger.record(checkpoint.advance(IronReturnTransferLedger.Stage.values()[stage.ordinal() + 1]));
            }
        }
    }

    @Test
    public void identitySeparatesTripMaidAndOwnerAndPrecommitCannotSkipDebitProof() {
        var maid = UUID.randomUUID();
        var owner = UUID.randomUUID();
        var key = new IronReturnTransferLedger.Key("goal", maid, owner);
        assertNotEquals(key.id(), new IronReturnTransferLedger.Key("other", maid, owner).id());
        assertNotEquals(key.id(), new IronReturnTransferLedger.Key("goal", owner, owner).id());
        assertNotEquals(key.id(), new IronReturnTransferLedger.Key("goal", maid, maid).id());
        var ledger = new IronReturnTransferLedger(directory.getRoot().toPath().resolve("transfers.nbt"));
        var queued = new IronReturnTransferLedger.Entry(key, "stable", new CompoundTag(), IronReturnTransferLedger.Stage.QUEUED);
        assertThrows(IOException.class, () -> ledger.record(queued));
    }
}
