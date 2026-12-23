package com.huhutalk.phone.pages;

import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceModels.Image;
import com.huhutalk.common.space.SpaceSubject;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class SpaceCoverTest {
    private final SpaceSubject author = SpaceSubject.player(new UUID(0, 1));
    private final ProfileAlbum.Photo other = photo(2);
    private final ProfileAlbum.Photo cover = photo(3);

    @Test
    public void selectsOnlyTheRequestedPhotoFromTheSameAuthor() {
        var profile = profile(List.of(other, cover));
        assertSame(cover, ProfileMediaPage.selectedCover(profile, author));
        var stranger = SpaceSubject.player(new UUID(0, 4));
        assertNull(ProfileMediaPage.selectedCover(profile, stranger));
    }

    @Test
    public void fallsBackWhenCoverIsMissingFromTheVisibleAlbum() {
        assertNull(ProfileMediaPage.selectedCover(profile(List.of(other)), author));
        assertNull(ProfileMediaPage.selectedCover(null, author));
        var unset = new ProfileAlbum.View(author, ProfileAlbum.Details.EMPTY, List.of(cover), false, false);
        assertNull(ProfileMediaPage.selectedCover(unset, author));
    }

    @Test
    public void revokedAlbumPhotoIsNotSelectedEvenWhenCoverIdRemains() {
        var authorized = profile(List.of(cover));
        var revoked = new ProfileAlbum.View(author, authorized.details(), List.of(), false, false);
        assertSame(cover, ProfileMediaPage.selectedCover(authorized, author));
        assertNull(ProfileMediaPage.selectedCover(revoked, author));
    }

    @Test
    public void sameUuidWithDifferentSubjectKindCannotShareCover() {
        var maid = SpaceSubject.maid(author.id());
        assertNull(ProfileMediaPage.selectedCover(profile(List.of(cover)), maid));
    }

    private ProfileAlbum.View profile(List<ProfileAlbum.Photo> visible) {
        return new ProfileAlbum.View(author, new ProfileAlbum.Details("", "", cover.id(), List.of()),
                visible, false, false);
    }

    private static ProfileAlbum.Photo photo(int id) {
        return new ProfileAlbum.Photo(new UUID(0, id), new Image("0".repeat(64), 32));
    }
}
