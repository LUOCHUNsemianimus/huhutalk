package com.huhutalk.client.assist;

import com.huhutalk.common.assist.HelpCatalog;
import com.huhutalk.common.assist.ManualSearchIndex;
import com.huhutalk.common.assist.ManualSearchIndex.Document;
import com.huhutalk.common.assist.ManualSearchIndex.LocalizedDocument;
import com.huhutalk.phone.pages.ManualTextSource;
import com.huhutalk.phone.pages.ManualTextSource.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AskAiManualSources {
    public static final int MAX_MANUAL_SOURCES = ManualSearchIndex.MAX_HITS;
    public static final int MAX_FALLBACK_TOPICS = 10;
    public static final int MAX_FALLBACK_CHARS = 2400;

    private AskAiManualSources() {}

    public static List<AskAiClient.Source> sourcesFor(String question, String language) {
        return sourcesFor(question, language, ManualTextSource.readAll());
    }

    static List<AskAiClient.Source> sourcesFor(String question, String language, List<Text> localTexts) {
        Map<String, Text> local = new HashMap<>();
        localTexts.forEach(text -> local.put(text.entryKey(), text));
        Map<String, Document> shipped = new HashMap<>();
        List<LocalizedDocument> corpus = new ArrayList<>();
        for (Text text : ManualTextSource.readShipped(language)) {
            Document doc = new Document(text.sectionKey(), text.sectionTitle(), text.entryKey(),
                    text.title(), text.body());
            shipped.put(text.entryKey(), doc);
            Text ui = local.get(text.entryKey());
            String matchOnly = ui != null && ui.sectionKey().equals(text.sectionKey())
                    ? ui.sectionTitle() + "\n" + ui.title() + "\n" + ui.body() : "";
            corpus.add(new LocalizedDocument(doc, matchOnly));
        }

        Sources sources = new Sources();
        for (var hit : ManualSearchIndex.searchLocalized(question, corpus)) {
            sources.addManual(hit.document(), hit.snippet());
        }
        for (var topic : HelpCatalog.search(question)) {
            sources.addTopic(question, language, shipped, topic);
        }
        if (sources.result.isEmpty()) {
            for (var topic : HelpCatalog.referenceTopics()) {
                if (sources.result.size() == MAX_FALLBACK_TOPICS) break;
                sources.addTopic(question, language, shipped, topic);
            }
        }
        return List.copyOf(sources.result);
    }

    private static final class Sources {
        private final List<AskAiClient.Source> result = new ArrayList<>();
        private final Set<String> included = new HashSet<>();
        private int manualCount;
        private int manualChars;
        private int topicChars;

        private void addManual(Document document, String excerpt) {
            if (excerpt.isBlank() || manualCount >= MAX_MANUAL_SOURCES
                    || manualChars + excerpt.length() > ManualSearchIndex.MAX_TOTAL_CHARS
                    || !included.add(document.entryId())) return;
            result.add(new AskAiClient.Source(document.sectionTitle() + " / " + document.entryTitle(), excerpt));
            manualCount++;
            manualChars += excerpt.length();
        }

        private void addTopic(String question, String language, Map<String, Document> shipped, HelpCatalog.Topic topic) {
            Document document = shipped.get(topic.titleKey());
            if (document != null) {
                addManual(document, ManualSearchIndex.boundedSnippet(question, document));
                return;
            }
            if (!topic.titleKey().startsWith("gui.huhutalk.ask_ai.topic.")) return;
            String title = ManualTextSource.shippedText(language, topic.titleKey());
            String body = ManualTextSource.shippedText(language, topic.bodyKey());
            if (title != null && body != null && topicChars + title.length() + body.length() <= MAX_FALLBACK_CHARS
                    && included.add(topic.titleKey())) {
                result.add(new AskAiClient.Source(title, body));
                topicChars += title.length() + body.length();
            }
        }
    }
}
