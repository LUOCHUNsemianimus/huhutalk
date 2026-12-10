package com.huhutalk.client.assist;

import com.huhutalk.common.assist.HelpCatalog;
import com.huhutalk.common.assist.ManualSearchIndex;
import com.huhutalk.phone.pages.ManualTextSource;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * 问问 AI 的随包帮助来源组装：内置手册本地检索 + 既有主题资料。
 *
 * <h2>两套手册文本</h2>
 * 当前 UI 文本（{@link ManualTextSource#readAll()}，含资源包覆盖与真实绑定名）只用于<b>本地匹配</b>；
 * 发往模型的正文始终取自随包文本（{@link ManualTextSource#readShipped(String)}）。两者按稳定章节与
 * 小节标识关联：本地覆盖命中时，发送同一个小节的随包有界摘录和随包来源。
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>所有进入请求的手册正文统一走 {@link ManualSearchIndex} 的裁剪与预算：
 *       最多 {@link #MAX_MANUAL_SOURCES} 个片段、单片段 {@link ManualSearchIndex#MAX_SNIPPET_CHARS}
 *       字符、手册正文累计 {@link ManualSearchIndex#MAX_TOTAL_CHARS} 字符，同一小节只出现一次；</li>
 *   <li>匹配主题与宽泛回退指向内置手册小节时，同样走上述有界片段，不再发送整段手册正文；</li>
 *   <li>只有非手册的既有帮助主题（{@code gui.huhutalk.ask_ai.topic.*}）才使用主题原文，
 *       并继续受 {@link #MAX_FALLBACK_TOPICS} 与 {@link #MAX_FALLBACK_CHARS} 约束；</li>
 *   <li>已确认设置快照仍由调用方追加在最后，保持"当前设置覆盖旧回答"的既有优先级。</li>
 * </ul>
 */
public final class AskAiManualSources {

    /** 手册片段数量上限（与检索一致）。 */
    public static final int MAX_MANUAL_SOURCES = ManualSearchIndex.MAX_HITS;
    /** 宽泛问题回退时最多携带的既有主题数。 */
    public static final int MAX_FALLBACK_TOPICS = 10;
    /** 宽泛问题回退时所有主题标题+正文的累计字符上限。 */
    public static final int MAX_FALLBACK_CHARS = 2400;
    /** 本地化来源标签里章节与小节之间的分隔。 */
    private static final String SOURCE_SEPARATOR = " / ";

    private AskAiManualSources() {
    }

    /**
     * 组装本次问题要发给模型的帮助来源；这是实际请求组装使用的入口。
     *
     * @param question      当前问题
     * @param uiTexts       当前 UI 手册文本（见 {@link ManualTextSource#readAll()}）；只用于本地匹配
     * @param shippedTexts  随包手册文本（见 {@link ManualTextSource#readShipped(String)}）；片段与来源只取它
     * @param matchedTopics 当前诊断分支已匹配的主题（可为空）
     * @param translate     主题语言键解析器；实际调用方传 {@code ManualTextSource.shippedText(language, key)}，
     *                      保证发给模型的主题资料同样只来自随包语言文本（不读资源包覆盖）
     */
    public static List<AskAiClient.Source> sourcesFor(String question,
                                                      List<ManualTextSource.Text> uiTexts,
                                                      List<ManualTextSource.Text> shippedTexts,
                                                      List<HelpCatalog.Topic> matchedTopics,
                                                      Function<String, String> translate) {
        Objects.requireNonNull(translate, "translate");
        ManualCorpus corpus = new ManualCorpus(uiTexts, shippedTexts);
        List<HelpCatalog.Topic> topics = matchedTopics == null ? List.of() : matchedTopics;

        List<AskAiClient.Source> sources = new ArrayList<>();
        ManualBudget budget = new ManualBudget();

        // 手册命中：本地匹配可以看 UI 覆盖文本，但片段与来源始终来自随包文本。
        for (ManualSearchIndex.Hit hit : corpus.search(question)) {
            budget.add(hit.document(), hit.snippet(), sources);
        }

        boolean matchedTopicAdded = false;
        for (HelpCatalog.Topic topic : topics) {
            Optional<String> manualEntryId = manualEntryId(topic);
            if (manualEntryId.isPresent()) {
                // 指向内置手册的主题不再发送整段主题原文，避免绕开片段预算。
                ManualTextSource.Text entry = corpus.shipped(manualEntryId.get());
                if (entry != null && budget.addExcerpt(question, corpus, entry, sources)) {
                    matchedTopicAdded = true;
                }
                continue;
            }
            AskAiClient.Source source = topicSource(topic, translate);
            if (source != null) {
                sources.add(source);
                matchedTopicAdded = true;
            }
        }

        if (!matchedTopicAdded && sources.isEmpty()) {
            addBroadFallback(question, sources, corpus, budget, translate);
        }
        return List.copyOf(sources);
    }

    /** 匹配为空时的既有宽泛帮助回退；手册小节走共享片段预算，普通主题保持有界回退。 */
    private static void addBroadFallback(String question, List<AskAiClient.Source> sources,
                                         ManualCorpus corpus, ManualBudget budget,
                                         Function<String, String> translate) {
        int chars = 0;
        int count = 0;
        for (HelpCatalog.Topic topic : HelpCatalog.referenceTopics()) {
            if (count >= MAX_FALLBACK_TOPICS) {
                return;
            }
            Optional<String> manualEntryId = manualEntryId(topic);
            if (manualEntryId.isPresent()) {
                ManualTextSource.Text entry = corpus.shipped(manualEntryId.get());
                if (entry != null && budget.addExcerpt(question, corpus, entry, sources)) {
                    count++;
                }
                continue;
            }
            AskAiClient.Source source = topicSource(topic, translate);
            if (source == null) {
                continue;
            }
            int length = source.title().length() + source.body().length();
            if (chars + length > MAX_FALLBACK_CHARS) {
                continue;
            }
            sources.add(source);
            chars += length;
            count++;
        }
    }

    private static AskAiClient.Source topicSource(HelpCatalog.Topic topic, Function<String, String> translate) {
        String title = translate.apply(topic.titleKey());
        String body = translate.apply(topic.bodyKey());
        if (title == null || title.isBlank() || body == null || body.isBlank()) {
            return null;
        }
        return new AskAiClient.Source(title, body);
    }

    /**
     * 主题若指向内置手册小节，返回该小节在 {@link ManualTextSource} 里的稳定标识；
     * 用于把主题资料并入共享的随包片段预算，避免同一小节既作为检索片段又作为整段主题重复发送。
     */
    private static Optional<String> manualEntryId(HelpCatalog.Topic topic) {
        String titleKey = topic.titleKey();
        if (titleKey == null || !titleKey.startsWith(ManualTextSource.KEY_PREFIX)
                || !titleKey.endsWith(".title")) {
            return Optional.empty();
        }
        String id = titleKey.substring(ManualTextSource.KEY_PREFIX.length(),
                titleKey.length() - ".title".length());
        return id.isEmpty() ? Optional.empty() : Optional.of(id);
    }

    /**
     * 手册语料：随包文本是片段与来源的唯一出处，当前 UI 文本只按稳定章节+小节标识关联后参与匹配。
     */
    private static final class ManualCorpus {
        private final Map<String, ManualTextSource.Text> shipped = new LinkedHashMap<>();
        private final List<ManualSearchIndex.LocalizedDocument> documents = new ArrayList<>();

        ManualCorpus(List<ManualTextSource.Text> uiTexts, List<ManualTextSource.Text> shippedTexts) {
            Map<String, ManualTextSource.Text> ui = new LinkedHashMap<>();
            if (uiTexts != null) {
                for (ManualTextSource.Text text : uiTexts) {
                    if (text != null) {
                        ui.put(text.entryId(), text);
                    }
                }
            }
            if (shippedTexts == null) {
                return;
            }
            for (ManualTextSource.Text text : shippedTexts) {
                if (text == null) {
                    continue;
                }
                shipped.put(text.entryId(), text);
                ManualTextSource.Text local = ui.get(text.entryId());
                // 只有稳定章节与小节标识都一致时才把 UI 文本当作同一小节的本地匹配语料。
                String localText = local != null && Objects.equals(local.sectionId(), text.sectionId())
                        ? local.sectionTitle() + "\n" + local.title() + "\n" + local.body()
                        : "";
                documents.add(new ManualSearchIndex.LocalizedDocument(
                        new ManualSearchIndex.Document(text.sectionId(), text.sectionTitle(),
                                text.entryId(), text.title(), text.body()),
                        localText));
            }
        }

        List<ManualSearchIndex.Hit> search(String question) {
            return ManualSearchIndex.searchLocalized(question, documents);
        }

        ManualTextSource.Text shipped(String entryId) {
            return entryId == null ? null : shipped.get(entryId);
        }

        String excerpt(String question, ManualTextSource.Text entry) {
            return ManualSearchIndex.boundedSnippet(question, new ManualSearchIndex.Document(
                    entry.sectionId(), entry.sectionTitle(), entry.entryId(), entry.title(), entry.body()));
        }
    }

    /** 单次请求内所有手册片段的共享预算与去重：条数、单片段、累计字符都由检索常量约束。 */
    private static final class ManualBudget {
        private final Set<String> sentEntryIds = new HashSet<>();
        private int count;
        private int chars;

        boolean add(ManualSearchIndex.Document document, String snippet, List<AskAiClient.Source> out) {
            if (document == null || snippet == null || snippet.isBlank()) {
                return false;
            }
            if (sentEntryIds.contains(document.entryId())) {
                return false;
            }
            if (count >= MAX_MANUAL_SOURCES
                    || snippet.length() > ManualSearchIndex.MAX_SNIPPET_CHARS
                    || chars + snippet.length() > ManualSearchIndex.MAX_TOTAL_CHARS) {
                return false;
            }
            sentEntryIds.add(document.entryId());
            count++;
            chars += snippet.length();
            out.add(new AskAiClient.Source(
                    document.sectionTitle() + SOURCE_SEPARATOR + document.entryTitle(), snippet));
            return true;
        }

        boolean addExcerpt(String question, ManualCorpus corpus, ManualTextSource.Text entry,
                           List<AskAiClient.Source> out) {
            if (entry == null || sentEntryIds.contains(entry.entryId())) {
                return false;
            }
            String snippet = corpus.excerpt(question, entry);
            return add(new ManualSearchIndex.Document(entry.sectionId(), entry.sectionTitle(),
                    entry.entryId(), entry.title(), entry.body()), snippet, out);
        }
    }
}
