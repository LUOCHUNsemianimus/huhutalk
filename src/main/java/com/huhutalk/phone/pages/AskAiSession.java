package com.huhutalk.phone.pages;

import com.huhutalk.client.assist.AskAiClient.Turn;

import java.util.ArrayList;
import java.util.List;

final class AskAiSession {
    private static final int MAX_CONTEXT = 4;
    private final List<Turn> context = new ArrayList<>();
    private List<Turn> display;
    private boolean fresh;
    SettingsGuide setting;

    AskAiSession(List<Turn> display, boolean useStoredContext) {
        this.display = List.copyOf(display);
        if (useStoredContext) {
            context.addAll(display.subList(Math.max(0, display.size() - MAX_CONTEXT), display.size()));
        }
    }

    List<Turn> context() { return List.copyOf(context); }

    List<Turn> display() { return display; }

    void completed(Turn turn, List<Turn> stored, boolean reusable) {
        if (reusable) {
            context.add(turn);
            if (context.size() > MAX_CONTEXT) context.remove(0);
        }
        if (stored != null && !fresh) {
            display = List.copyOf(stored);
            return;
        }
        var recent = new ArrayList<>(display);
        recent.add(turn);
        if (recent.size() > com.huhutalk.client.assist.AskAiConversationStore.MAX_TURNS) recent.remove(0);
        display = List.copyOf(recent);
    }

    void reset(boolean newConversation) {
        context.clear();
        setting = null;
        if (newConversation) {
            display = List.of();
            fresh = true;
        }
    }
}
