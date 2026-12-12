package com.huhutalk.common.assist;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class AskAiNamedTarget {
    private static final Pattern SETUP_COMMAND = Pattern.compile(
            "^(?:(?:please )?help me (?:configure|set up)\\b|(?:请)?帮我(?:配置|设置))\\s*(.*)$");
    private static final Set<String> GENERIC_SETUP = Set.of("", "group", "the group", "this group",
            "the current group", "my group", "群", "群聊", "这个群", "当前群", "当前群聊");
    private static final Pattern QUOTED = Pattern.compile("\"([^\"\\r\\n]+)\"");
    private static final String GROUP = "(?:群聊|群组|群|\\bgroups?\\b)";
    private static final String SETTINGS = "(?:设置|配置|设定)";
    private static final Pattern EXPLICIT_BARE = Pattern.compile(
            "\\bgroups?\\s+([\\p{L}\\p{N}_-]+)\\s+(?:settings?|config(?:uration)?)\\b"
            + "|(\\p{IsHan}+)群(?:聊|组)?\\s*的\\s*" + SETTINGS);
    private static final Set<String> GENERIC = Set.of("chat", "text", "the", "a", "an", "this", "that",
            "my", "your", "our", "their", "all", "each", "every", "当前", "这个", "那个", "我的", "所有", "每个");

    public record Span(int start, int end) {
        public boolean overlaps(Span other) {
            return start < other.end && other.start < end;
        }

        public boolean strictlyCovers(Span other) {
            return start <= other.start && end >= other.end && !equals(other);
        }
    }

    private AskAiNamedTarget() {}

    public static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[“”「」『』‘’]", "\"").strip().replaceAll("\\s+", " ");
    }

    public static boolean quickSetupCommand(String text) {
        return setupTarget(text) != null;
    }

    public static boolean genericQuickSetup(String text) {
        String target = setupTarget(text);
        return target != null && GENERIC_SETUP.contains(target);
    }

    public static boolean matchesQuickSetupTarget(String text, String displayName) {
        String target = setupTarget(text);
        if (target == null || GENERIC_SETUP.contains(target)) return false;
        String name = normalize(displayName);
        return target.equals(name) || target.equals("group " + name)
                || target.equals("the " + name + " group") || target.equals("\"" + name + "\"")
                || target.equals("group \"" + name + "\"") || target.equals("\"" + name + "\"群")
                || target.equals(name + "群");
    }

    private static String setupTarget(String text) {
        var command = SETUP_COMMAND.matcher(normalize(text).replaceFirst("[.!?。！？]+$", "").strip());
        return command.matches() ? command.group(1) : null;
    }

    public static List<Span> mentions(String question, String displayName) {
        String name = normalize(displayName);
        if (name.isEmpty()) return List.of();
        var hits = new ArrayList<Span>();
        var quotes = QUOTED.matcher(question);
        var bare = new StringBuilder(question);
        while (quotes.find()) {
            if (name.equals(quotes.group(1).strip())) hits.add(new Span(quotes.start(1), quotes.end(1)));
            bare.replace(quotes.start(), quotes.end(), " ".repeat(quotes.end() - quotes.start()));
        }
        String literal = Pattern.quote(name);
        String bounded = "(?<![a-z0-9_])(" + literal + ")(?![a-z0-9_])";
        for (String expression : List.of(GROUP + "\\s*" + bounded, bounded + "\\s*" + GROUP)) {
            var adjacent = Pattern.compile(expression).matcher(bare);
            while (adjacent.find()) hits.add(new Span(adjacent.start(1), adjacent.end(1)));
        }
        if (name.matches(".*(?:群|群聊|群组)$")) {
            var suffixed = Pattern.compile(bounded + "(?=\\s*的\\s*" + SETTINGS + ")").matcher(bare);
            while (suffixed.find()) hits.add(new Span(suffixed.start(1), suffixed.end(1)));
        }
        return List.copyOf(hits);
    }

    public static boolean explicitlyNamed(String question) {
        return explicitReferences(question).size() > 0;
    }

    public static List<Span> explicitReferences(String question) {
        var references = new ArrayList<Span>();
        var quoted = QUOTED.matcher(question);
        var bare = new StringBuilder(question);
        while (quoted.find()) {
            String before = question.substring(0, quoted.start()).strip();
            String after = question.substring(quoted.end()).strip();
            if (before.matches("(?:请问|帮我|查一下|please|tell me about)?")
                    || before.matches(".*" + GROUP + "$")
                    || after.matches("^(?:" + GROUP + "|的\\s*" + SETTINGS + ").*")) {
                references.add(new Span(quoted.start(1), quoted.end(1)));
            }
            bare.replace(quoted.start(), quoted.end(), " ".repeat(quoted.end() - quoted.start()));
        }
        var plain = EXPLICIT_BARE.matcher(bare);
        while (plain.find()) {
            int name = plain.group(1) == null ? 2 : 1;
            if (!GENERIC.contains(plain.group(name))) references.add(new Span(plain.start(name), plain.end(name)));
        }
        return List.copyOf(references);
    }
}
