package com.huhutalk.common.assist;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class ManualSearchIndex {
    public static final int MAX_HITS = 3;
    public static final int MAX_SNIPPET_CHARS = 480;
    public static final int MAX_TOTAL_CHARS = 1200;

    public record Document(String sectionId, String sectionTitle, String entryId, String entryTitle, String body) {}
    public record LocalizedDocument(Document document, String localText) {}
    public record Hit(Document document, String snippet, int score) {}

    private static final Pattern WORD = Pattern.compile("[a-z0-9_]{2,}");
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}{2,}");
    private static final Set<String> STOP = Set.of("how", "what", "where", "can", "the", "is", "do", "to",
            "of", "in", "does", "and", "it", "for", "with", "huhutalk", "怎么", "如何", "什么", "可以", "请问", "我的");

    private ManualSearchIndex() {}

    public static List<Hit> search(String question, List<Document> documents) {
        return searchLocalized(question, documents.stream().map(doc -> new LocalizedDocument(doc, "")).toList());
    }

    public static List<Hit> searchLocalized(String question, List<LocalizedDocument> documents) {
        Set<String> terms = terms(question);
        List<Hit> hits = new ArrayList<>();
        for (LocalizedDocument local : documents) {
            Document doc = local.document();
            int shipped = score(doc.entryTitle(), terms) * 4 + score(doc.sectionTitle(), terms) * 2
                    + score(doc.body(), terms);
            int rank = Math.max(shipped, score(local.localText(), terms));
            if (rank > 0) {
                hits.add(new Hit(doc, snippet(doc.body(), terms), rank));
            }
        }
        hits.sort(Comparator.comparingInt(Hit::score).reversed());
        Set<String> seen = new HashSet<>();
        List<Hit> result = new ArrayList<>();
        int chars = 0;
        for (Hit hit : hits) {
            if (result.size() == MAX_HITS) break;
            if (!hit.snippet().isBlank() && chars + hit.snippet().length() <= MAX_TOTAL_CHARS
                    && seen.add(hit.document().entryId())) {
                result.add(hit);
                chars += hit.snippet().length();
            }
        }
        return List.copyOf(result);
    }

    public static String boundedSnippet(String question, Document document) {
        return document == null ? "" : snippet(document.body(), terms(question));
    }

    private static Set<String> terms(String question) {
        String query = normalize(question);
        Set<String> terms = new LinkedHashSet<>();
        WORD.matcher(query).results().forEach(match -> terms.add(match.group()));
        HAN.matcher(query).results().forEach(match -> {
            String run = match.group();
            for (int start = 0; start + 2 <= run.length(); start++) {
                for (int end = start + 2; end <= Math.min(run.length(), start + 4); end++) {
                    terms.add(run.substring(start, end));
                }
            }
        });
        terms.removeAll(STOP);
        return terms;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT);
    }

    private static int score(String text, Set<String> terms) {
        String normalized = normalize(text);
        return terms.stream().filter(term -> position(normalized, term) >= 0)
                .mapToInt(term -> term.length() * term.length()).sum();
    }

    private static int position(String text, String term) {
        if (term.charAt(0) > 127) return text.indexOf(term);
        var words = WORD.matcher(text);
        while (words.find()) {
            if (term.equals(words.group())) return words.start();
        }
        return -1;
    }

    private static String snippet(String body, Set<String> terms) {
        body = body.strip();
        if (body.length() <= MAX_SNIPPET_CHARS) return body;
        String normalized = normalize(body);
        int anchor = terms.stream().filter(term -> position(normalized, term) >= 0)
                .max(Comparator.comparingInt(String::length)).map(term -> position(normalized, term)).orElse(0);
        int width = MAX_SNIPPET_CHARS - 2;
        int start = Math.min(Math.max(0, anchor - width / 3), body.length() - width);
        int end = start + width;
        if (Character.isLowSurrogate(body.charAt(start))) start++;
        if (end < body.length() && Character.isLowSurrogate(body.charAt(end))) end--;
        return (start == 0 ? "" : "…") + body.substring(start, end) + (end == body.length() ? "" : "…");
    }
}
