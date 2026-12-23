package com.huhutalk.phone.pages;

import com.huhutalk.client.assist.AskAiClient.Turn;
import com.huhutalk.client.assist.AskAiGroupSettingsRead;
import com.huhutalk.client.assist.AskAiMaidSettingsRead;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** One client session. Only completed turns and topic identifiers, never receipts or live settings. */
final class AskAiSession {
    private static final AskAiSession CLIENT = new AskAiSession();
    private static Session owner;
    private final LinkedHashMap<String,Topic> topics = new LinkedHashMap<>(16,.75f,true);
    private String recent;
    private long generation;

    static final class Topic {
        private final List<Turn> turns = new ArrayList<>();
        List<AskAiMaidSettingsRead.Fact> maid = List.of();
        List<AskAiGroupSettingsRead.Fact> group = List.of();
        boolean voice;
        SettingsGuide setting;
        List<Turn> display = List.of();
        boolean fresh;

        List<Turn> context() { return List.copyOf(turns); }
        void add(Turn turn) {
            turns.add(turn);
            if (turns.size()>4) turns.removeFirst();
        }
        void forget() {
            turns.clear();
            maid = List.of();
            group = List.of();
            voice = false;
            setting = null;
        }
    }

    static void tick() {
        if (owner != null && (!owner.equals(Session.current()) || !owner.connection().getConnection().isConnected())) {
            CLIENT.clear();
            CLIENT.topics.clear();
            owner = null;
        }
    }

    static AskAiSession client() {
        tick();
        var s = Session.current();
        if (owner == null && s.connection()!=null && s.player()!=null && s.level()!=null) owner = s;
        return CLIENT;
    }

    Topic topic(String scope) {
        var result = topics.computeIfAbsent(scope, ignored -> new Topic());
        if (topics.size()>24) topics.pollFirstEntry();
        return result;
    }
    void select(String scope) { recent = scope; }
    String recent() { return recent != null && topics.containsKey(recent) ? recent : null; }
    long generation() { return generation; }
    void clear() {
        topics.values().forEach(Topic::forget);
        recent = null;
        generation++;
    }
    void start(String scope) {
        var topic = topic(scope);
        topic.forget();
        topic.display = List.of();
        topic.fresh = true;
        recent = null;
        generation++;
    }
}
