package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Group;
import com.huhutalk.api.phone.demo.DemoPhoneHost.IncomingCall;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.voice.DemoCallOverlay;
import com.huhutalk.client.voice.DemoCallSource;
import com.huhutalk.phone.PhoneOverlay;
import java.util.List;

public final class DemoCallPages {
    private DemoCallPages() {}

    public static void show(DemoSpacePages owner, DemoCallSource calls, IncomingCall call, Group group) {
        var caller = owner.source.subject(call.callerId());
        String name = owner.name(caller);
        String detail = group == null ? PhoneText.tr("gui.huhutalk.chat.tool_video_call") : group.title();
        var members = group == null ? List.of(name)
                : group.memberIds().stream().map(id -> owner.name(owner.source.subject(id))).toList();
        PhoneOverlay.showDemoCall(new DemoCallOverlay(owner, call.display(), name, detail,
                (g, x, y, size) -> owner.avatar(g, caller, x, y, size, 0xFF765783),
                () -> {
                    if (calls.answer(call)) {
                        PhoneOverlay.openDemoVideo(new VideoCallPage(owner, members, () -> calls.hangUp(call)));
                        PhoneOverlay.clearDemoCall(owner);
                    }
                },
                () -> {
                    if (calls.reject(call)) PhoneOverlay.clearDemoCall(owner);
                }));
    }
}
