package com.huhutalk.phone.pages;

import com.huhutalk.network.GroupMediaOutletPayloads.Policy;
import com.huhutalk.network.GroupMediaOutletPayloads.Profile;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class GroupMediaOutletPageTest {
    @Test
    public void refreshKeepsOnlyLocallyChangedFieldsAcrossOutletKinds() {
        var before = new Profile(new Policy(false, 30), new Policy(true, 60), new Policy(false, 0));
        var draft = new Profile(new Policy(true, 30), new Policy(true, 120), new Policy(false, 0));
        var server = new Profile(new Policy(false, 90), new Policy(false, 180), new Policy(true, 240));

        assertEquals(new Profile(new Policy(true, 90), new Policy(false, 120), new Policy(true, 240)),
                GroupMediaOutletPage.rebase(before, draft, server));
    }
}
