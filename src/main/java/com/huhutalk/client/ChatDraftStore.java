package com.huhutalk.client;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Drafts owned by the current connection and updated on the client thread. */
public final class ChatDraftStore {
    public record Draft(String text) {}

    private static final Draft EMPTY = new Draft("");
    private static final Map<UUID, Draft> PLAYERS = new HashMap<>();
    private static final Map<String, String> MAIDS = new HashMap<>();

    private ChatDraftStore() {}

    public static Draft player(UUID peer) {
        return PLAYERS.getOrDefault(peer, EMPTY);
    }

    public static void editPlayer(UUID peer, String text) {
        if (player(peer).text().equals(text)) return;
        if (text.isEmpty()) PLAYERS.remove(peer);
        else PLAYERS.put(peer, new Draft(text));
    }

    public static void acknowledge(UUID peer, Draft sent) {
        if (sent != null && PLAYERS.get(peer) == sent) PLAYERS.remove(peer);
    }

    public static String maid(String id) {
        return MAIDS.getOrDefault(id, "");
    }

    public static void editMaid(String id, String text) {
        if (text.isEmpty()) MAIDS.remove(id);
        else MAIDS.put(id, text);
    }

    public static void reset() {
        PLAYERS.clear();
        MAIDS.clear();
    }
}
