package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.Assert.*;

public class SpaceLifeMaterialTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private MaidLifeFacts.Batch batch(Set<MaidLifeFacts.Reason> reasons, List<MaidLifeFacts.Photo> photos) {
        return new MaidLifeFacts.Batch(UUID.randomUUID(), 1, 1, reasons, null, List.of(), false,
                null, null, null, null, photos, List.of(), null, null);
    }

    @Test public void projectionExpiresAndIsNotPersisted() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var batch = batch(Set.of(MaidLifeFacts.Reason.ARRIVAL), List.of());
        store.projectSpaceMaterial(scope, batch, null, 1000);
        assertEquals(new LifePostHint("arrival", "unknown", false), store.spaceMaterial(scope, 1000).orElseThrow().hint());
        assertTrue(new MaidLifeStore(world).spaceMaterial(scope, 1000).isEmpty());
        assertTrue(store.spaceMaterial(scope, 1000 + 86_400_000L).isEmpty());
        store.projectSpaceMaterial(scope, batch, null, 1000);
        store.forgetOwner(scope.owner());
        assertTrue(store.spaceMaterial(scope, 1000).isEmpty());
        store.projectSpaceMaterial(scope, batch, null, 1000);
        store.forget(scope.maidId());
        assertTrue(store.spaceMaterial(scope, 1000).isEmpty());
    }

    @Test public void rejectsPrivatePhotosAndPreservesMixedClassification() throws Exception {
        var store = new MaidLifeStore(temporary.newFolder().toPath());
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var photo = new MaidLifeFacts.Photo(MaidLifeProfile.Source.SPACE, MaidLifeProfile.Audience.OWNER_ONLY,
                UUID.randomUUID().toString(), "0".repeat(64), 1);
        var mixed = batch(Set.of(MaidLifeFacts.Reason.ARRIVAL, MaidLifeFacts.Reason.RELATIONSHIP), List.of(photo));
        assertFalse(MaidLifeStore.purelyPublic(mixed));
        assertThrows(IllegalArgumentException.class, () -> store.projectSpaceMaterial(scope, mixed, photo, 1000));
        store.projectSpaceMaterial(scope, mixed, null, 1000);
        assertEquals("arrival", store.spaceMaterial(scope, 1000).orElseThrow().hint().topic());
        assertNull(store.spaceMaterial(scope, 1000).orElseThrow().photo());
        store.clearSpaceMaterial(scope);
        assertTrue(store.spaceMaterial(scope, 1000).isEmpty());
    }
    @Test public void repeatedBatchCannotRenewExpiredProjection() throws Exception {
        var store = new MaidLifeStore(temporary.newFolder().toPath());
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var batch = batch(Set.of(MaidLifeFacts.Reason.ARRIVAL), List.of());
        store.projectSpaceMaterial(scope, batch, null, 1000);
        store.projectSpaceMaterial(scope, batch, null, 2000);
        assertEquals  (1000, store.spaceMaterial(scope, 2000).orElseThrow().time());
        assertTrue(store.spaceMaterial(scope, 1000 + 86_400_000L).isEmpty());
        store.projectSpaceMaterial(scope, batch, null, 1000 + 86_400_001L);
        assertTrue(store.spaceMaterial(scope, 1000 + 86_400_001L).isEmpty());
        store.projectSpaceMaterial(scope, batch(Set.of(MaidLifeFacts.Reason.ARRIVAL), List.of()), null, 1000 + 86_400_001L);
        assertTrue(store.spaceMaterial(scope, 1000 + 86_400_001L).isPresent());
    }

    @Test public void invalidPhotoBatchIsRememberedWithoutBorrowingOldMaterial() throws Exception {
        var store = new MaidLifeStore(temporary.newFolder().toPath());
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var photo = new MaidLifeFacts.Photo(MaidLifeProfile.Source.SPACE, MaidLifeProfile.Audience.SPACE_POLICY,
                UUID.randomUUID().toString(), "0".repeat(64), 1);
        var old = batch(Set.of(MaidLifeFacts.Reason.ARCHIVED_PHOTO), List.of(photo));
        var invalid = batch(Set.of(MaidLifeFacts.Reason.ARCHIVED_PHOTO), List.of(photo));
        store.projectSpaceMaterial(scope, old, photo, 1000);
        store.projectSpaceMaterial(scope, invalid, null, 2000);
        assertTrue(store.alreadyProjectedSpaceMaterial(scope, invalid));
        assertTrue(store.spaceMaterial(scope, 2000).isEmpty());
        store.projectSpaceMaterial(scope, invalid, photo, 3000);
        assertTrue(store.spaceMaterial(scope, 3000).isEmpty());
        store.clearSpaceMaterial(scope);
        assertFalse(store.alreadyProjectedSpaceMaterial(scope, invalid));
        store.projectSpaceMaterial(scope, invalid, null, 4000);
        store.forget(scope.maidId());
        assertFalse(store.alreadyProjectedSpaceMaterial(scope, invalid));
        store.projectSpaceMaterial(scope, invalid, null, 5000);
        store.forgetOwner(scope.owner());
        assertFalse(store.alreadyProjectedSpaceMaterial(scope, invalid));
        var mixed = batch(Set.of(MaidLifeFacts.Reason.ARCHIVED_PHOTO, MaidLifeFacts.Reason.RELATIONSHIP), List.of(photo));
        assertTrue(MaidLifeStore.purelyPublic(invalid));
        assertFalse(MaidLifeStore.purelyPublic(mixed));
    }
}
