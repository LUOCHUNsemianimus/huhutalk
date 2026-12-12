package com.huhutalk.phone.pages;

import com.huhutalk.client.space.DemoGroupSource;
import com.huhutalk.phone.PhoneOverlay;

public final class DemoGroupPages {
    private DemoGroupPages() {}

    public static void open(DemoSpacePages owner, DemoGroupSource.View group) {
        var current = PhoneOverlay.getCurrentPage();
        var page = current instanceof GroupChatPage chat && chat.showsDemo(owner, group)
                ? chat : new GroupChatPage(owner, group);
        PhoneOverlay.openDemoGroupPage(page, owner);
    }
}
