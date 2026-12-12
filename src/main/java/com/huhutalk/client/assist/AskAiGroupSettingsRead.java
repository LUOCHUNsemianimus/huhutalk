package com.huhutalk.client.assist;

import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;

import java.util.ArrayList;
import java.util.List;

public final class AskAiGroupSettingsRead {
    private AskAiGroupSettingsRead() {}

    public static List<AskAiClient.Source> sources(String question, String language, TextProfileSnapshot snapshot) {
        var sources = new ArrayList<AskAiClient.Source>();
        sources.add(new AskAiClient.Source("Verified current group text settings",
                "Manual maid participants: " + snapshot.profile().participants()
                        + "; replies per maid: " + snapshot.profile().repliesPerParticipant()
                        + "; profile source: " + snapshot.source().name()
                        + "; maid text replies disabled: " + snapshot.disabled()));
        sources.addAll(AskAiSettingKnowledge.sourcesFor(question, language));
        sources.addAll(AskAiManualSources.sourcesFor(question, language, List.of()));
        return List.copyOf(sources);
    }

    public static Object[] summary(TextProfileSnapshot snapshot, String source, String state) {
        return new Object[]{snapshot.profile().participants(), snapshot.profile().repliesPerParticipant(),
                source, state};
    }
}
