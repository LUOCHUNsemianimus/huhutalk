package com.huhutalk.common.assist;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 问问 AI 桌面入口的本地确定性名称定位：从问题里找出玩家明确点名的群或女仆。
 *
 * <h2>输入与输出</h2>
 * 输入只有玩家问题，以及当前可见的授权名称记录（精确显示名、稳定 ID、类别）。输出只有
 * {@link Result}：普通知识问题为 {@link State#GENERAL}；明确点名但本地无法对应为
 * {@link State#NO_MATCH}；对应到唯一稳定 ID 为 {@link State#UNIQUE}；对应到多个不同稳定 ID
 * 为 {@link State#AMBIGUOUS}。{@code AMBIGUOUS} 不携带任何候选，绝不模糊猜测，也不自动挑选
 * 同名记录中的一条。本类不做网络请求、权限判断或模型调用，名称始终留在本地，不转成正则或提示词。
 *
 * <h2>何为“明确点名”</h2>
 * 引号内的完整短语必须是某条名称本身，不能用它包含的短名去命中；命中已知名称时位置不限。
 * 引号内容不是已知名称时，只有窄锚定意图才算点名：紧挨类别词（群/女仆/group/maid）、位于
 * 问句主语位置（句首或“请问/帮我/查一下”等少量引导语之后），或紧跟“的设置/的配置/的设定”。
 * 其余引号内容只是普通引用，例如“怎么开启「消息免打扰」？”或
 * “What does the group setting \"reply limit\" do?”，即使名称为空目录也保持
 * {@link State#GENERAL}。无引号时名称必须紧挨类别词；未知名称另有窄锚定结构（中文
 * “X群的设置”、英文“group X settings”）才算点名。没有地名意图的普通句子（包括教育性问答）
 * 一律为 {@link State#GENERAL}。
 *
 * <h2>未知目标与澄清</h2>
 * 明确引用未知名称（本地无对应记录）且没有其他已知目标时为 {@link State#NO_MATCH}。同一问题里
 * 既有已知目标又有明确未知名称时不静默选择已知目标，返回 {@link State#AMBIGUOUS} 要求澄清。
 *
 * <h2>重叠、去重与类别</h2>
 * 同一处出现里较长的多词名称优先于它包含的较短名称；但较短名称在问题里另有一处独立出现时
 * 保留为独立目标，因此仍可能是 {@link State#AMBIGUOUS}。匹配按“类别 + 稳定 ID”去重，重复
 * 提及同一个目标不会变成歧义；同一稳定 ID 文本若分属不同类别且问题没有明确类别，则保留歧义。
 * 仅当多个命中的显示名完全相同且问题里恰有一个类别词时，才用该类别进一步收窄。名称比较做
 * NFKC Unicode 归一化与大小写折叠，并避免在英文单词内部命中。
 */
public final class AskAiNamedTarget {

    /** 目标类别；群与女仆是当前唯二可被桌面问答读取的目标种类。 */
    public enum Category {
        GROUP,
        MAID
    }

    /** 定位结论。只有 {@link State#UNIQUE} 携带目标，其余状态都不携带候选。 */
    public enum State {
        /** 普通知识问题，没有可识别的点名意图。 */
        GENERAL,
        /** 明确点名了目标，但本地授权名单无法对应。 */
        NO_MATCH,
        /** 唯一稳定目标。 */
        UNIQUE,
        /** 多个不同稳定 ID 都成立，必须先澄清。 */
        AMBIGUOUS
    }

    /** 一条当前可见的授权名称记录；{@code displayName} 保留精确显示名。 */
    public record Target(String stableId, String displayName, Category category) {
        public Target {
            stableId = requireText(stableId, "stableId");
            displayName = requireText(displayName, "displayName");
            Objects.requireNonNull(category, "category");
        }
    }

    /** 定位结果；非唯一状态不携带目标，避免向调用方泄漏模糊候选。 */
    public record Result(State state, Target target) {
        public Result {
            Objects.requireNonNull(state, "state");
            if (state == State.UNIQUE) {
                Objects.requireNonNull(target, "target");
            } else if (target != null) {
                throw new IllegalArgumentException("只有 UNIQUE 结果可以携带目标");
            }
        }

        /** 是否定位到唯一目标。 */
        public boolean hasTarget() {
            return state == State.UNIQUE;
        }
    }

    /** 类别词；英文词按整词匹配，避免 subgroup 之类的词尾误触发。 */
    private record Marker(String text, Category category) {
    }

    private record Named(Target target, String normalizedName) {
    }

    /** 问题里一处引号内容；记录内容区间与两侧引号位置，供相邻类别词判定。 */
    private record QuotedSpan(int contentStart, int contentEnd, int quoteStart, int quoteEnd) {
    }

    /** 一处明确的名称出现。 */
    private record Hit(Target target, int start, int end) {
        int length() {
            return end - start;
        }
    }

    /** 去重键：类别与稳定 ID 一起区分，同一 ID 文本跨类别时不会互相吞并。 */
    private record TargetKey(Category category, String stableId) {
    }

    /** 问题里一处明确点名但本地未知的文本区间。 */
    private record ExplicitRef(int start, int end) {
    }

    private static final List<Marker> MARKERS = List.of(
            new Marker("群聊", Category.GROUP),
            new Marker("群组", Category.GROUP),
            new Marker("群", Category.GROUP),
            new Marker("女仆", Category.MAID),
            new Marker("groups", Category.GROUP),
            new Marker("group", Category.GROUP),
            new Marker("maids", Category.MAID),
            new Marker("maid", Category.MAID));

    private static final String QUOTE_CHARS = "\"“”「」『』‘’";
    /** 问句主语位置前允许的少量固定引导语；只做整段相等判定，不按关键词泛化。 */
    private static final List<String> LEAD_INS = List.of(
            "请问", "请", "帮我", "帮忙", "查一下", "查询", "问一下", "问下", "我想问", "我想知道", "麻烦");
    /** 只有紧跟在“的”之后的设置类名词才把未知引号内容锚定为目标点名。 */
    private static final List<String> SETTING_WORDS_CN = List.of("设置", "配置", "设定");
    /** 英文未知名称后必须紧跟的设置类词，按整词匹配。 */
    private static final List<String> SETTING_WORDS_EN = List.of("settings", "setting", "configuration", "config");
    /** 避免把“我的群/这个群”等泛指结构当成未知目标。 */
    private static final List<String> STOPWORDS_CN = List.of(
            "我", "你", "他", "她", "它", "我的", "你的", "他的", "这个", "那个", "该",
            "所有", "每个", "当前", "这些", "那些");
    private static final List<String> STOPWORDS_EN = List.of(
            "the", "a", "an", "this", "that", "these", "those", "my", "your", "our", "their",
            "all", "any", "each", "every", "chat", "group", "maid", "settings", "setting",
            "config", "configuration");
    private static final int MAX_CONNECTOR_CHARS = 2;
    private static final Result GENERAL = new Result(State.GENERAL, null);
    private static final Result NO_MATCH = new Result(State.NO_MATCH, null);
    private static final Result AMBIGUOUS = new Result(State.AMBIGUOUS, null);

    private AskAiNamedTarget() {
    }

    /**
     * 在玩家问题中定位明确点名的群或女仆。
     *
     * @param question 玩家原始问题；空问题视为普通知识问题
     * @param targets  当前可见的授权名称记录；允许为空或含空项
     */
    public static Result resolve(String question, List<Target> targets) {
        if (question == null || question.isBlank()) {
            return GENERAL;
        }
        String text = normalize(question);
        if (text.isEmpty()) {
            return GENERAL;
        }
        List<Named> names = names(targets);
        List<QuotedSpan> quoted = quotedSpans(text);

        List<Hit> hits = new ArrayList<>();
        List<ExplicitRef> unknownRefs = new ArrayList<>();
        // 引号内容是一个完整名称短语，必须整体等于某条名称，不拆出其中的短名。
        // 未知引号内容只有落在窄锚定意图里才算点名，普通引用保持 GENERAL。
        for (QuotedSpan span : quoted) {
            String content = text.substring(span.contentStart(), span.contentEnd());
            Category category = categoryAround(text, span);
            int before = hits.size();
            for (Named named : names) {
                if (!named.normalizedName().equals(content)) {
                    continue;
                }
                if (category != null && category != named.target().category()) {
                    continue;
                }
                hits.add(new Hit(named.target(), span.contentStart(), span.contentEnd()));
            }
            if (hits.size() == before && quotedIsExplicit(text, span)) {
                unknownRefs.add(new ExplicitRef(span.contentStart(), span.contentEnd()));
            }
        }
        // 无引号时，名称必须紧挨类别词才算点名；否则可能是普通名词或知识问题。
        for (Named named : names) {
            int from = 0;
            int length = named.normalizedName().length();
            while (from <= text.length() - length) {
                int start = text.indexOf(named.normalizedName(), from);
                if (start < 0) {
                    break;
                }
                int end = start + length;
                from = start + 1;
                if (insideQuoted(quoted, start, end) || !hasWordBoundaries(text, named.normalizedName(), start, end)) {
                    continue;
                }
                Category before = categoryImmediatelyBefore(text, start);
                Category after = categoryImmediatelyAfter(text, end);
                Category category = before != null ? before : after;
                if (category != null) {
                    if (category != named.target().category()) {
                        continue;
                    }
                } else if (!trailingGroupNameSetting(text, end, named)) {
                    continue;
                }
                hits.add(new Hit(named.target(), start, end));
            }
        }
        // 未知的“群/group + 设置结构”只在没有已知名称占住该位置时才记为明确未知目标。
        unknownRefs.addAll(unknownUnquotedRefs(text, hits));

        // 同一处较长的多词名称覆盖它包含的短名；独立出现的短名不受影响。
        List<Hit> kept = new ArrayList<>(hits.size());
        for (Hit hit : hits) {
            if (!coveredByLonger(hit, hits)) {
                kept.add(hit);
            }
        }

        Map<TargetKey, Target> distinct = new LinkedHashMap<>();
        for (Hit hit : kept) {
            Target target = hit.target();
            distinct.putIfAbsent(new TargetKey(target.category(), target.stableId()), target);
        }
        // 同名跨类别且问题里恰有一个类别词时，用整句类别收窄引号命名的歧义。
        if (distinct.size() > 1 && sameDisplayName(distinct.values())) {
            Category questionCategory = questionCategory(text);
            if (questionCategory != null) {
                Map<TargetKey, Target> narrowed = new LinkedHashMap<>();
                for (Target target : distinct.values()) {
                    if (target.category() == questionCategory) {
                        narrowed.put(new TargetKey(target.category(), target.stableId()), target);
                    }
                }
                if (!narrowed.isEmpty()) {
                    distinct = narrowed;
                }
            }
        }

        if (distinct.size() > 1) {
            return AMBIGUOUS;
        }
        // 已知目标与明确未知目标同时出现时必须澄清，不能静默挑选已知的那一个。
        if (!unknownRefs.isEmpty()) {
            return distinct.isEmpty() ? NO_MATCH : AMBIGUOUS;
        }
        if (distinct.size() == 1) {
            return new Result(State.UNIQUE, distinct.values().iterator().next());
        }
        return GENERAL;
    }

    private static List<Named> names(List<Target> targets) {
        if (targets == null || targets.isEmpty()) {
            return List.of();
        }
        List<Named> out = new ArrayList<>(targets.size());
        for (Target target : targets) {
            if (target == null) {
                continue;
            }
            String normalized = normalize(target.displayName());
            if (normalized.isEmpty()) {
                continue;
            }
            out.add(new Named(target, normalized));
        }
        return out;
    }

    /**
     * 无引号时，显示名本身以群类词结尾（如“周末群”）也可以构成点名：名称后面必须紧跟
     * “的 + 设置类词”，且名称两侧没有紧挨类别词（有类别词时上方已按常规命中）。这样
     * “查一下周末群的设置”能定位到整名“周末群”，而“周末群怎么加入”等无关问题保持普通问答。
     */
    private static boolean trailingGroupNameSetting(String text, int nameEnd, Named named) {
        if (named.target().category() != Category.GROUP || !endsWithGroupMarker(named.normalizedName())) {
            return false;
        }
        int at = skipSpaces(text, nameEnd);
        if (at >= text.length() || text.charAt(at) != '的') {
            return false;
        }
        return isSettingWordCn(text, skipSpaces(text, at + 1));
    }

    private static boolean endsWithGroupMarker(String name) {
        for (Marker marker : MARKERS) {
            if (marker.category() == Category.GROUP && name.endsWith(marker.text())) {
                return true;
            }
        }
        return false;
    }

    /** 一处命中是否被同一处（区间完全包含）更长的其他目标覆盖。 */
    private static boolean coveredByLonger(Hit hit, List<Hit> hits) {
        for (Hit longer : hits) {
            if (longer == hit || longer.length() <= hit.length()) {
                continue;
            }
            if (longer.target().stableId().equals(hit.target().stableId())) {
                continue;
            }
            if (longer.start() <= hit.start() && longer.end() >= hit.end()) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameDisplayName(Iterable<Target> targets) {
        String first = null;
        for (Target target : targets) {
            String normalized = normalize(target.displayName());
            if (first == null) {
                first = normalized;
            } else if (!first.equals(normalized)) {
                return false;
            }
        }
        return true;
    }

    private static boolean insideQuoted(List<QuotedSpan> quoted, int start, int end) {
        for (QuotedSpan span : quoted) {
            if (start >= span.contentStart() && end <= span.contentEnd()) {
                return true;
            }
        }
        return false;
    }

    // ==================== 未知目标的窄锚定意图 ====================

    /**
     * 未知引号内容是否仍算明确点名。锚点只有三类：紧挨类别词、位于问句主语位置（句首或少量
     * 引导语之后）、紧跟“的 + 设置类词”。普通引用（尤其问句中间引用的功能名）不算。
     */
    private static boolean quotedIsExplicit(String text, QuotedSpan span) {
        if (categoryAround(text, span) != null) {
            return true;
        }
        if (isLeadInPrefix(text.substring(0, span.quoteStart()))) {
            return true;
        }
        int at = skipSpaces(text, span.quoteEnd() + 1);
        if (at < text.length() && text.charAt(at) == '的') {
            return isSettingWordCn(text, skipSpaces(text, at + 1));
        }
        return false;
    }

    private static boolean isLeadInPrefix(String prefix) {
        String trimmed = prefix.strip();
        if (trimmed.isEmpty()) {
            return true;
        }
        for (String leadIn : LEAD_INS) {
            if (trimmed.equals(leadIn)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 无引号未知目标只认两类窄结构：中文“X群/女仆的 + 设置类词”，英文“group/maid X + 设置类词”。
     * 已知名称占住同一位置时由调用方按命中区间排除。返回的区间用于判断是否与其他已知目标并存。
     */
    private static List<ExplicitRef> unknownUnquotedRefs(String text, List<Hit> hits) {
        List<ExplicitRef> refs = new ArrayList<>();
        for (int index = 0; index < text.length(); index++) {
            for (Marker marker : MARKERS) {
                int end = index + marker.text().length();
                if (end > text.length() || !text.regionMatches(index, marker.text(), 0, marker.text().length())) {
                    continue;
                }
                if (isLatinMarker(marker)) {
                    if (index > 0 && isLatinWordChar(text.charAt(index - 1))) {
                        continue;
                    }
                    if (end < text.length() && isLatinWordChar(text.charAt(end))) {
                        continue;
                    }
                }
                ExplicitRef ref = isLatinMarker(marker)
                        ? englishUnknownRef(text, end)
                        : chineseUnknownRef(text, index, end);
                if (ref == null || overlapsKnown(ref, hits)) {
                    continue;
                }
                String token = text.substring(ref.start(), ref.end());
                List<String> stopwords = isLatinMarker(marker) ? STOPWORDS_EN : STOPWORDS_CN;
                if (!stopwords.contains(token)) {
                    refs.add(ref);
                }
            }
        }
        return refs;
    }

    /** 中文：类别词紧跟“的 + 设置类词”时，取紧邻其前的连续中文串作为未知名称槽。 */
    private static ExplicitRef chineseUnknownRef(String text, int markerStart, int markerEnd) {
        int at = skipSpaces(text, markerEnd);
        if (at >= text.length() || text.charAt(at) != '的') {
            return null;
        }
        if (!isSettingWordCn(text, skipSpaces(text, at + 1))) {
            return null;
        }
        int tokenEnd = markerStart;
        while (tokenEnd > 0 && text.charAt(tokenEnd - 1) == ' ') {
            tokenEnd--;
        }
        int tokenStart = tokenEnd;
        while (tokenStart > 0 && isCjkLetter(text.charAt(tokenStart - 1))) {
            tokenStart--;
        }
        return tokenStart == tokenEnd ? null : new ExplicitRef(tokenStart, tokenEnd);
    }

    /** 英文：类别词后接一个未知词，再接一个设置类词，例如 “group Missing settings”。 */
    private static ExplicitRef englishUnknownRef(String text, int markerEnd) {
        if (markerEnd >= text.length() || text.charAt(markerEnd) != ' ') {
            return null;
        }
        int tokenStart = skipSpaces(text, markerEnd);
        int tokenEnd = tokenStart;
        while (tokenEnd < text.length() && isLatinWordChar(text.charAt(tokenEnd))) {
            tokenEnd++;
        }
        if (tokenStart == tokenEnd || tokenEnd >= text.length() || text.charAt(tokenEnd) != ' ') {
            return null;
        }
        return isSettingWordEn(text, skipSpaces(text, tokenEnd))
                ? new ExplicitRef(tokenStart, tokenEnd)
                : null;
    }

    private static boolean overlapsKnown(ExplicitRef ref, List<Hit> hits) {
        for (Hit hit : hits) {
            if (hit.start() < ref.end() && hit.end() > ref.start()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSettingWordCn(String text, int at) {
        for (String word : SETTING_WORDS_CN) {
            if (text.startsWith(word, at)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSettingWordEn(String text, int at) {
        for (String word : SETTING_WORDS_EN) {
            if (!text.startsWith(word, at)) {
                continue;
            }
            int end = at + word.length();
            if (at > 0 && isLatinWordChar(text.charAt(at - 1))) {
                continue;
            }
            if (end < text.length() && isLatinWordChar(text.charAt(end))) {
                continue;
            }
            return true;
        }
        return false;
    }

    private static int skipSpaces(String text, int at) {
        while (at < text.length() && text.charAt(at) == ' ') {
            at++;
        }
        return at;
    }

    // ==================== 类别词判定 ====================

    private static Category categoryAround(String text, QuotedSpan span) {
        Category before = categoryImmediatelyBefore(text, span.quoteStart());
        return before != null ? before : categoryImmediatelyAfter(text, span.quoteEnd() + 1);
    }

    private static Category categoryImmediatelyBefore(String text, int boundary) {
        int at = skipBackwardConnectors(text, boundary);
        for (Marker marker : MARKERS) {
            int start = at - marker.text().length();
            if (start < 0 || !text.regionMatches(start, marker.text(), 0, marker.text().length())) {
                continue;
            }
            if (isLatinMarker(marker) && start > 0 && isLatinWordChar(text.charAt(start - 1))) {
                continue;
            }
            return marker.category();
        }
        return null;
    }

    private static Category categoryImmediatelyAfter(String text, int boundary) {
        int at = skipForwardConnectors(text, boundary);
        for (Marker marker : MARKERS) {
            int end = at + marker.text().length();
            if (end > text.length() || !text.regionMatches(at, marker.text(), 0, marker.text().length())) {
                continue;
            }
            if (isLatinMarker(marker) && end < text.length() && isLatinWordChar(text.charAt(end))) {
                continue;
            }
            return marker.category();
        }
        return null;
    }

    /** 整句里是否恰好只出现一种类别词；用于引号命名在跨类别同名时的收窄。 */
    private static Category questionCategory(String text) {
        boolean group = false;
        boolean maid = false;
        for (int index = 0; index < text.length(); index++) {
            for (Marker marker : MARKERS) {
                int end = index + marker.text().length();
                if (end > text.length() || !text.regionMatches(index, marker.text(), 0, marker.text().length())) {
                    continue;
                }
                if (isLatinMarker(marker) && index > 0 && isLatinWordChar(text.charAt(index - 1))) {
                    continue;
                }
                if (isLatinMarker(marker) && end < text.length() && isLatinWordChar(text.charAt(end))) {
                    continue;
                }
                if (marker.category() == Category.GROUP) {
                    group = true;
                } else {
                    maid = true;
                }
            }
        }
        if (group && !maid) {
            return Category.GROUP;
        }
        if (maid && !group) {
            return Category.MAID;
        }
        return null;
    }

    // ==================== 文本归一化与词边界 ====================

    /** NFKC 归一化、统一引号、大小写折叠，并把连续空白折叠成单个空格。 */
    static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String canonical = canonicalQuotes(raw);
        String folded = Normalizer.normalize(canonical, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(folded.length());
        boolean pendingSpace = false;
        for (int index = 0; index < folded.length(); index++) {
            char current = folded.charAt(index);
            if (Character.isWhitespace(current)) {
                pendingSpace = out.length() > 0;
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(current);
        }
        return out.toString();
    }

    private static String canonicalQuotes(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int index = 0; index < raw.length(); index++) {
            char current = raw.charAt(index);
            out.append(QUOTE_CHARS.indexOf(current) >= 0 ? '"' : current);
        }
        return out.toString();
    }

    private static List<QuotedSpan> quotedSpans(String text) {
        List<QuotedSpan> spans = new ArrayList<>();
        int from = 0;
        while (from < text.length()) {
            int open = text.indexOf('"', from);
            if (open < 0) {
                break;
            }
            int close = text.indexOf('"', open + 1);
            if (close < 0) {
                break;
            }
            int contentStart = open + 1;
            int contentEnd = close;
            while (contentStart < contentEnd && text.charAt(contentStart) == ' ') {
                contentStart++;
            }
            while (contentEnd > contentStart && text.charAt(contentEnd - 1) == ' ') {
                contentEnd--;
            }
            if (contentStart < contentEnd) {
                spans.add(new QuotedSpan(contentStart, contentEnd, open, close));
            }
            from = close + 1;
        }
        return spans;
    }

    private static int skipBackwardConnectors(String text, int boundary) {
        int at = boundary;
        int connectors = 0;
        while (at > 0) {
            char previous = text.charAt(at - 1);
            if (Character.isWhitespace(previous)) {
                at--;
                continue;
            }
            if (connectors < MAX_CONNECTOR_CHARS && "的之里中".indexOf(previous) >= 0) {
                at--;
                connectors++;
                continue;
            }
            if (connectors < MAX_CONNECTOR_CHARS && at >= 2
                    && text.charAt(at - 1) == 's' && (text.charAt(at - 2) == '\'' || text.charAt(at - 2) == '’')) {
                at -= 2;
                connectors++;
                continue;
            }
            break;
        }
        return at;
    }

    private static int skipForwardConnectors(String text, int boundary) {
        int at = boundary;
        int connectors = 0;
        while (at < text.length()) {
            char current = text.charAt(at);
            if (Character.isWhitespace(current)) {
                at++;
                continue;
            }
            if (connectors < MAX_CONNECTOR_CHARS && "的之里中".indexOf(current) >= 0) {
                at++;
                connectors++;
                continue;
            }
            if (connectors < MAX_CONNECTOR_CHARS && at + 1 < text.length()
                    && (current == '\'' || current == '’') && text.charAt(at + 1) == 's') {
                at += 2;
                connectors++;
                continue;
            }
            break;
        }
        return at;
    }

    /** 英文/数字名称不得命中单词内部；中文等不含词间空格的名称允许直接相邻。 */
    private static boolean hasWordBoundaries(String text, String name, int start, int end) {
        if (isLatinWordChar(name.charAt(0))
                && start > 0 && isLatinWordChar(text.charAt(start - 1))) {
            return false;
        }
        return !isLatinWordChar(name.charAt(name.length() - 1))
                || end >= text.length() || !isLatinWordChar(text.charAt(end));
    }

    private static boolean isLatinMarker(Marker marker) {
        char first = marker.text().charAt(0);
        return first < 128 && Character.isLetter(first);
    }

    private static boolean isLatinWordChar(char value) {
        return Character.isLetterOrDigit(value) && !isCjkLetter(value);
    }

    private static boolean isCjkLetter(char value) {
        if (!Character.isLetter(value)) {
            return false;
        }
        Character.UnicodeScript script = Character.UnicodeScript.of(value);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL
                || script == Character.UnicodeScript.BOPOMOFO;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
