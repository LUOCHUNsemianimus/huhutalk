package com.huhutalk.common.assist;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内置手册的本地检索：只用当前问题对随包手册条目做词面匹配，不联网、不读玩家数据。
 *
 * <h2>为什么是词面匹配而不是向量检索</h2>
 * 手册只有几十条、篇幅固定，问题又多是游戏内具体功能。一个确定性的本地词面匹配就能在
 * 中文/英文下命中标题或正文独有词，还能把"为什么是这个片段"讲清楚；引入模型或向量运行时
 * 依赖会扩大本卡的边界。术语排序、片段裁剪和上限都集中在 {@link #search(String, List)}。
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>最多 {@link #MAX_HITS} 个片段，单片段最多 {@link #MAX_SNIPPET_CHARS} 字符，
 *       所有片段累计最多 {@link #MAX_TOTAL_CHARS} 字符；无匹配返回空列表，绝不回退成整本手册。</li>
 *   <li>长正文按句取命中附近窗口，命中在中段或末段时同样保留命中句及邻近句。</li>
 *   <li>相同问题与语料：按得分降序、同分按语料顺序，输出稳定。</li>
 * </ul>
 */
public final class ManualSearchIndex {

    /** 每次检索最多返回的片段数。 */
    public static final int MAX_HITS = 3;
    /** 单个片段的字符上限（含省略号）。 */
    public static final int MAX_SNIPPET_CHARS = 480;
    /** 一次检索所有片段的累计字符上限。 */
    public static final int MAX_TOTAL_CHARS = 1200;

    /** 检索语料：一条内置手册小节的当前语言文本。 */
    public record Document(String sectionId, String sectionTitle, String entryId, String entryTitle, String body) {
    }

    /**
     * 检索语料条目：{@code document} 是发往模型的随包文本，{@code localText} 是只用于本地匹配的额外文本
     * （当前 UI 文案，可能含资源包覆盖或真实绑定名）。
     * <p>{@code localText} 只参与打分，片段始终取自 {@code document.body()}，因此本地覆盖命中不会把
     * 覆盖原文带进请求。
     */
    public record LocalizedDocument(Document document, String localText) {
        public LocalizedDocument {
            Objects.requireNonNull(document, "document");
            localText = localText == null ? "" : localText;
        }
    }

    /** 一条命中：来源文档 + 命中附近的片段 + 得分。 */
    public record Hit(Document document, String snippet, int score) {
    }

    private static final int MAX_TERM_LENGTH = 4;
    private static final int MAX_OCCURRENCES = 3;
    private static final int OMITTED_MARKER_CHARS = 2;
    private static final Pattern LATIN_WORD = Pattern.compile("[a-z0-9][a-z0-9_]{1,}");

    /** 英文里几乎每条正文都会出现的词，留在检索词里只会把排序带偏。 */
    private static final Set<String> LATIN_STOP_WORDS = Set.copyOf(List.of(
            "the", "and", "for", "you", "your", "with", "how", "what", "why", "does", "can", "are",
            "this", "that", "from", "not", "but", "have", "has", "was", "were", "will", "would",
            "should", "could", "about", "into", "when", "where", "which", "there", "their", "them",
            "then", "than", "use", "using", "get", "got", "please", "help", "huhutalk", "minecraft",
            "mod", "tell", "want", "need", "like", "just", "also"));

    /** 中文问句里的高频虚词/设问组合，不作为检索词。 */
    private static final Set<String> CJK_STOP_GRAMS = Set.copyOf(List.of(
            "怎么", "如何", "什么", "可以", "请问", "一下", "我的", "为什", "哪里", "在哪", "怎样",
            "能不", "不能", "是否", "现在", "这个", "那个", "一个", "没有", "有没", "是不", "不是",
            "问题", "帮我", "告诉", "想要", "需要", "应该", "然后", "就是", "还是", "一下", "么办",
            "怎么弄", "怎么办"));

    private ManualSearchIndex() {
    }

    /**
     * 按问题检索手册语料。
     *
     * @param question  玩家当前问题（可含中英文）
     * @param documents 随包手册条目，顺序即同分时的稳定次序
     * @return 有界、按相关度排序的片段；无匹配时为空列表
     */
    public static List<Hit> search(String question, List<Document> documents) {
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        List<LocalizedDocument> localized = new ArrayList<>(documents.size());
        for (Document document : documents) {
            localized.add(new LocalizedDocument(document, ""));
        }
        return searchLocalized(question, localized);
    }

    /**
     * 同 {@link #search(String, List)}，但每条语料可带只有本地匹配才使用的额外文本。
     * <p>命中判据同时看随包字段与本地文本；返回的片段仍只从随包正文裁剪，章节/小节来源也来自随包字段。
     */
    public static List<Hit> searchLocalized(String question, List<LocalizedDocument> documents) {
        List<String> terms = terms(question);
        if (terms.isEmpty() || documents == null || documents.isEmpty()) {
            return List.of();
        }
        List<Scored> scored = new ArrayList<>();
        for (int i = 0; i < documents.size(); i++) {
            LocalizedDocument candidate = documents.get(i);
            int score = score(terms, candidate.document(), candidate.localText());
            if (score > 0) {
                scored.add(new Scored(candidate.document(), score, i));
            }
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed()
                .thenComparingInt(Scored::index));
        List<Hit> hits = new ArrayList<>(MAX_HITS);
        int totalChars = 0;
        for (Scored candidate : scored) {
            if (hits.size() >= MAX_HITS) {
                break;
            }
            String snippet = snippet(candidate.document(), terms);
            if (totalChars + snippet.length() > MAX_TOTAL_CHARS) {
                break;
            }
            hits.add(new Hit(candidate.document(), snippet, candidate.score()));
            totalChars += snippet.length();
        }
        return List.copyOf(hits);
    }

    /**
     * 取一份随包正文的有界片段；即使问题没有词面命中，也返回正文开头附近的上限内摘录。
     * <p>匹配主题与宽泛回退共用这里的裁剪和上限，避免把整段手册正文塞进请求。
     */
    public static String boundedSnippet(String question, Document document) {
        if (document == null) {
            return "";
        }
        return snippet(document, terms(question));
    }

    /**
     * 把问题拆成检索词：英文按词（去停用词），中文按 2 至 4 字连续片段（去高频问句组合）。
     * <p>包级可见，便于测试直接核对拆词边界。
     */
    static List<String> terms(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String normalized = question.toLowerCase(Locale.ROOT);
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        Matcher latin = LATIN_WORD.matcher(normalized);
        while (latin.find()) {
            if (!LATIN_STOP_WORDS.contains(latin.group())) {
                terms.add(latin.group());
            }
        }
        for (String run : cjkRuns(normalized)) {
            int maxLength = Math.min(MAX_TERM_LENGTH, run.length());
            for (int length = 2; length <= maxLength; length++) {
                for (int start = 0; start + length <= run.length(); start++) {
                    String gram = run.substring(start, start + length);
                    if (!CJK_STOP_GRAMS.contains(gram)) {
                        terms.add(gram);
                    }
                }
            }
        }
        return List.copyOf(terms);
    }

    private static int score(List<String> terms, Document document, String localText) {
        String section = lower(document.sectionTitle());
        String entry = lower(document.entryTitle());
        String body = lower(document.body());
        String local = lower(localText);
        int score = 0;
        for (String term : terms) {
            int weight = term.codePointCount(0, term.length());
            score += weight * (6 * occurrences(entry, term)
                    + 3 * occurrences(section, term)
                    + occurrences(body, term)
                    + occurrences(local, term));
        }
        return score;
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        int from = 0;
        while (count < MAX_OCCURRENCES) {
            int at = haystack.indexOf(needle, from);
            if (at < 0) {
                break;
            }
            count++;
            from = at + needle.length();
        }
        return count;
    }

    /**
     * 取命中附近的片段。正文不超过上限时返回全文；否则按句挑选得分最高的一段，
     * 再向前/后扩展到上限，避免长正文的命中落在中段或末段时被开头的无关句挤掉。
     */
    private static String snippet(Document document, List<String> terms) {
        String body = document.body();
        if (body == null || body.isEmpty()) {
            return "";
        }
        if (body.length() <= MAX_SNIPPET_CHARS) {
            return body;
        }
        List<int[]> sentences = sentenceSpans(body);
        int best = 0;
        int bestScore = -1;
        for (int i = 0; i < sentences.size(); i++) {
            int score = spanScore(body, sentences.get(i)[0], sentences.get(i)[1], terms);
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        int budget = MAX_SNIPPET_CHARS - OMITTED_MARKER_CHARS;
        int start = sentences.get(best)[0];
        int end = sentences.get(best)[1];
        int from = best;
        int to = best;
        while (from > 0 && end - sentences.get(from - 1)[0] <= budget) {
            from--;
            start = sentences.get(from)[0];
        }
        while (to + 1 < sentences.size() && sentences.get(to + 1)[1] - start <= budget) {
            to++;
            end = sentences.get(to)[1];
        }
        if (end - start > budget) {
            int hit = firstTermHit(body, start, end, terms);
            int begin = hit < 0 ? start : Math.max(start, hit - budget / 3);
            int finish = Math.min(body.length(), begin + budget);
            if (finish - begin < budget) {
                begin = Math.max(0, finish - budget);
            }
            start = begin;
            end = finish;
        }
        boolean cutStart = start > 0;
        boolean cutEnd = end < body.length();
        return (cutStart ? "…" : "") + body.substring(start, end) + (cutEnd ? "…" : "");
    }

    private static int spanScore(String body, int start, int end, List<String> terms) {
        String span = lower(body.substring(start, end));
        int score = 0;
        for (String term : terms) {
            score += term.codePointCount(0, term.length()) * occurrences(span, term);
        }
        return score;
    }

    private static int firstTermHit(String body, int start, int end, List<String> terms) {
        String span = lower(body.substring(start, end));
        int best = -1;
        for (String term : terms) {
            int at = span.indexOf(term);
            if (at >= 0 && (best < 0 || at < best)) {
                best = at;
            }
        }
        return best < 0 ? -1 : start + best;
    }

    private static List<int[]> sentenceSpans(String body) {
        List<int[]> spans = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            boolean end = c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '\n'
                    || c == ';' || c == '；';
            if (!end && c == '.' && i + 1 < body.length() && Character.isWhitespace(body.charAt(i + 1))) {
                end = true;
            }
            if (end) {
                int next = i + 1;
                while (next < body.length() && Character.isWhitespace(body.charAt(next))) {
                    next++;
                }
                spans.add(new int[]{start, next});
                start = next;
                i = next - 1;
            }
        }
        if (start < body.length()) {
            spans.add(new int[]{start, body.length()});
        }
        if (spans.isEmpty()) {
            spans.add(new int[]{0, body.length()});
        }
        return spans;
    }

    private static List<String> cjkRuns(String text) {
        List<String> runs = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            if (isCjk(codePoint)) {
                run.appendCodePoint(codePoint);
            } else if (run.length() > 0) {
                runs.add(run.toString());
                run.setLength(0);
            }
            i += Character.charCount(codePoint);
        }
        if (run.length() > 0) {
            runs.add(run.toString());
        }
        return runs;
    }

    private static boolean isCjk(int codePoint) {
        return (codePoint >= 0x4E00 && codePoint <= 0x9FFF)
                || (codePoint >= 0x3400 && codePoint <= 0x4DBF)
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF);
    }

    private static String lower(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT);
    }

    private record Scored(Document document, int score, int index) {
    }
}
