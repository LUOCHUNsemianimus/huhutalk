package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.network.GroupPlanPayloads.Plan;

import java.util.function.Supplier;

record GroupPlanHost(Supplier<GroupChat.Group> roster, Runnable resetScroll, Supplier<Plan> initialPlan) {
    static GroupPlanPanel currentPanel() {
        var page = com.huhutalk.phone.PhoneOverlay.getCurrentPage();
        if (page instanceof GroupPlanPage standalone) return standalone.rhythmPanel();
        if (page instanceof GroupChatPage detail) return detail.inlineRhythmPanel();
        return null;
    }
}
