package com.huhutalk.client.assist;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.phone.pages.ManualTextSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 问问 AI 的随包设置知识：把已审核的设置事实按问题做本地匹配，再组装成有界帮助来源。
 *
 * <h2>数据来源</h2>
 * 只读 jar 内可信随包的 {@code assets/huhutalk/ask_ai/settings-animation.json}、
 * {@code settings-video.json}（公开事实）、{@code voice-workflows.json}（音色生成、
 * 复刻和女仆绑定的操作说明）和随包语言文件里的设置标签
 * （{@link ManualTextSource#shippedText(String, String)}）。不读当前客户端的设置值、
 * 资源包覆盖、配置或账号状态，也不发送原始 JSON、源码路径或注释。
 *
 * <h2>匹配</h2>
 * 设置项与语音操作共用同一候选过程。设置项使用随包设置标签（中英各一份，忽略当前所选语言，
 * 便于中英混问）和每个设置少量核对过的别名；语音操作使用其核对过的别名。先摊平每个匹配词的
 * 全部出现区间，只丢弃被其他记录更长命中完整包含的位置，再按记录去重（每条最多一条，取仍有效
 * 命中里最具体的词）；最后按“最长命中词优先，其次出现位置”排序。最多携带
 * {@link #MAX_SETTING_SOURCES} 条完整记录。宽泛问题/无关问题由调用方保留原有帮助或反问路径，
 * 本入口返回空列表，不猜测设置。
 *
 * <h2>预算</h2>
 * 每条设置记录整段渲染（含义、值域、默认、默认条件、前置、保存、生效），每条语音操作记录整段
 * 渲染（入口、前置、步骤、成功、常见失败）；两类正文累计不超过 {@link #MAX_TOTAL_CHARS} 字符，
 * 放不下的记录整条跳过，绝不截断。该预算独立于手册片段预算。
 */
public final class AskAiSettingKnowledge {

    /** 单次请求最多携带的完整知识记录数；设置项与语音操作共用。 */
    public static final int MAX_SETTING_SOURCES = 2;
    /** 所有知识记录正文（不含来源标题）的累计字符上限；设置项与语音操作共用。 */
    public static final int MAX_TOTAL_CHARS = 1600;
    /** 旧名称兼容：语音操作与设置项共用同一条记录数上限。 */
    public static final int MAX_WORKFLOW_SOURCES = MAX_SETTING_SOURCES;
    /** 旧名称兼容：语音操作与设置项共用同一条正文字符上限。 */
    public static final int MAX_WORKFLOW_CHARS = MAX_TOTAL_CHARS;

    private static final List<String> RESOURCES = List.of(
            "/assets/huhutalk/ask_ai/settings-animation.json",
            "/assets/huhutalk/ask_ai/settings-video.json",
            "/assets/huhutalk/ask_ai/settings-extra.json");
    private static final String WORKFLOW_RESOURCE =
            "/assets/huhutalk/ask_ai/voice-workflows.json";
    private static final String ZH_CN = "zh_cn";
    private static final String EN_US = "en_us";
    private static final List<String> LOCALES = List.of(ZH_CN, EN_US);
    private static final String SOURCE_SEPARATOR = " / ";
    private static final Comparator<Candidate> MATCH_ORDER = Comparator
            .comparingInt((Candidate candidate) -> candidate.termLength()).reversed()
            .thenComparingInt(candidate -> candidate.occurrences().get(0))
            .thenComparingInt(Candidate::order);
    /** 单个命中词的一次出现：长命中先处理，同长按位置与资源顺序稳定排序。 */
    private static final Comparator<Occurrence> HIT_ORDER = Comparator
            .comparingInt(Occurrence::termLength).reversed()
            .thenComparingInt(Occurrence::at)
            .thenComparingInt(Occurrence::order);

    /**
     * 每个设置的少量核对过的常见同义问法。只收录不会与相邻字段混淆的具体说法，
     * 不把“动画”“延迟”这类泛词当触发条件。
     */
    private static final Map<String, List<String>> ALIASES = Map.of(
            "settings.animation.message_animation", List.of(
                    "逐段显示", "分段显示", "打字动画", "消息分段", "回复动画",
                    "staged reply", "segmented reply", "typing animation", "reply animation"),
            "settings.animation.char_typing", List.of(
                    "每字耗时", "每次耗时", "每字延迟", "字符延迟", "打字速度",
                    "per character", "per-character", "character delay", "typing speed", "char typing"),
            "settings.animation.max_typing", List.of(
                    "单句上限", "句子上限", "单句延迟", "每句上限", "最大延迟",
                    "max sentence", "sentence cap", "sentence limit", "max typing", "maximum delay"),
            "settings.animation.ui_animation", List.of(
                    "切屏动画", "界面动画", "过渡动画",
                    "screen animation", "ui animation", "screen transition", "transition animation"),
            "settings.video.private_fps", List.of(
                    "私聊视频帧率", "私聊帧率", "玩家视频帧率",
                    "private video frame rate", "player video frame rate", "private call frame rate"),
            "settings.video.group_fps", List.of(
                    "群通话帧率", "群聊视频帧率", "群视频的帧率",
                    "group call frame rate", "group chat video frame rate"),
            "settings.video.group_default_rear", List.of(
                    "群视频默认视角", "群视频初始视角", "初始游戏视角", "默认后摄", "群视频后摄",
                    "default rear", "initial game view", "group call default view", "default back camera"));

    private static volatile List<Entry> shippedEntries;
    private static volatile List<Workflow> shippedWorkflows;

    private AskAiSettingKnowledge() {
    }

    /**
     * 本次问题命中的随包知识（设置事实或语音操作）；无可信命中时返回空列表。
     * 两类记录共用同一候选匹配和同一请求预算。
     *
     * @param question 玩家问题
     * @param language 客户端所选语言；未随包语言按既有规则回退英文
     */
    public static List<AskAiClient.Source> sourcesFor(String question, String language) {
        return sourcesFor(question, language, id -> null);
    }

    public static List<AskAiClient.Source> sourcesFor(String question, String language,
                                                      java.util.function.Function<String, String> currentValue) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        List<Entry> entries = shippedEntries();
        List<Workflow> workflows = shippedWorkflows();
        // 设置项和语音操作进入同一候选池；操作流程排在前面，只影响匹配具体度与出现位置
        // 完全相同时的稳定顺序。
        List<KnowledgeRecord> records = new ArrayList<>(entries.size() + workflows.size());
        records.addAll(workflows);
        records.addAll(entries);
        return match(question, ManualTextSource.shippedLocale(language), records, currentValue);
    }

    /** 无游戏 JUnit 使用的重载：可注入解析后的设置记录，验证匹配与预算。 */
    static List<AskAiClient.Source> sourcesFor(String question, String language, List<Entry> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        return match(question, ManualTextSource.shippedLocale(language), entries, id -> null);
    }

    /**
     * 设置项与语音操作共用的候选匹配和选择过程：摊平出现区间、跨记录包含去重、
     * 每条记录取最具体命中，再按具体度排序，最后在同一记录数与正文字符预算内整条选取。
     */
    private static List<AskAiClient.Source> match(String question, String locale,
                                                  List<? extends KnowledgeRecord> records,
                                                  java.util.function.Function<String, String> currentValue) {
        if (question == null || question.isBlank() || records == null || records.isEmpty()) {
            return List.of();
        }
        String normalized = normalize(question);
        if (normalized.isBlank()) {
            return List.of();
        }

        // 先把每条记录所有命中词的全部出现位置摊平成区间。长标签和它包含的短别名各自
        // 记录，覆盖判定才不会因为“只保留最长的一个词”而漏掉同一条记录的另一种说法。
        List<Occurrence> hits = new ArrayList<>();
        for (int order = 0; order < records.size(); order++) {
            KnowledgeRecord record = records.get(order);
            for (String term : record.terms()) {
                for (int at : occurrences(normalized, term)) {
                    hits.add(new Occurrence(record, term.length(), order, term, at));
                }
            }
        }
        hits.sort(HIT_ORDER);

        // 群视频帧率等标签包含私聊标签的短串：只有当一个出现位置被“其他记录”的
        // 更长命中完整包含时才丢弃（如问群帧率时群标签里的 video frame rate）。
        // 问题里另有独立出现（如同问两个字段）时保留，避免把两个控件合并成一个答案。
        List<Occurrence> kept = new ArrayList<>();
        for (Occurrence hit : hits) {
            boolean insideLonger = false;
            for (Occurrence longer : kept) {
                if (longer.record() != hit.record()
                        && longer.termLength() > hit.termLength()
                        && contains(longer, hit)) {
                    insideLonger = true;
                    break;
                }
            }
            if (!insideLonger) {
                kept.add(hit);
            }
        }

        // 每条记录最多一条来源：保留其仍有效命中里最具体的词与全部有效出现位置。
        Map<KnowledgeRecord, Occurrence> representative = new LinkedHashMap<>();
        Map<KnowledgeRecord, List<Integer>> positions = new LinkedHashMap<>();
        for (Occurrence hit : kept) {
            representative.putIfAbsent(hit.record(), hit);
            positions.computeIfAbsent(hit.record(), key -> new ArrayList<>()).add(hit.at());
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Map.Entry<KnowledgeRecord, Occurrence> group : representative.entrySet()) {
            List<Integer> starts = positions.get(group.getKey());
            starts.sort(null);
            Occurrence best = group.getValue();
            candidates.add(new Candidate(group.getKey(), best.termLength(), best.order(),
                    best.term(), List.copyOf(starts)));
        }
        // 最具体的仍有效匹配优先；同长按问题里的首个有效出现位置，再按资源顺序稳定排序。
        candidates.sort(MATCH_ORDER);

        List<AskAiClient.Source> out = new ArrayList<>(MAX_SETTING_SOURCES);
        int chars = 0;
        for (Candidate candidate : candidates) {
            if (out.size() >= MAX_SETTING_SOURCES) {
                break;
            }
            AskAiClient.Source source = candidate.record().render(locale);
            if (source == null) {
                continue;
            }
            if (candidate.record() instanceof Entry entry) {
                String value = currentValue.apply(entry.id());
                if (value != null && !value.isBlank()) {
                    String label = ZH_CN.equals(locale) ? "当前设置：" : "Current setting: ";
                    source = new AskAiClient.Source(source.title(), label + value + "\n" + source.body());
                }
            }
            if (chars + source.body().length() > MAX_TOTAL_CHARS) {
                // 整条记录放不下就跳过，绝不截断，避免模型读到半截生效说明或操作步骤。
                continue;
            }
            out.add(source);
            chars += source.body().length();
        }
        return List.copyOf(out);
    }

    private static String formatBody(Localized localized, String locale) {
        boolean zh = ZH_CN.equals(locale);
        String meaning = localized.meaning();
        String requirements = localized.requirements();
        String save = localized.save();
        String defaultBehavior = localized.defaultBehavior();
        String effect = localized.effect();
        if (meaning == null || requirements == null || save == null
                || defaultBehavior == null || effect == null) {
            return null;
        }
        StringBuilder body = new StringBuilder();
        body.append(zh ? "含义：" : "Meaning: ").append(meaning).append('\n');
        body.append(zh ? "值域：" : "Value range: ").append(localized.range()).append('\n');
        body.append(zh ? "默认：" : "Default: ").append(localized.defaultText()).append('\n');
        // 默认条件只说明无设置文件与旧配置缺字段时的规则，不代表读到了玩家当前设置。
        body.append(zh ? "默认条件：" : "Default rule: ").append(defaultBehavior).append('\n');
        body.append(zh ? "前置：" : "Requires: ").append(requirements).append('\n');
        body.append(zh ? "保存：" : "Save: ").append(save).append('\n');
        body.append(zh ? "生效：" : "Effect: ").append(effect);
        return body.toString();
    }

    // ==================== 语音操作记录 ====================

    /** 整段渲染一条语音操作的入口、前置、步骤、成功和常见失败；字段不完整时返回 null。 */
    private static String formatWorkflowBody(WorkflowLocalized localized, String locale) {
        if (localized.path() == null || localized.requirements() == null
                || localized.steps().isEmpty() || localized.success() == null
                || localized.failures().isEmpty()) {
            return null;
        }
        boolean zh = ZH_CN.equals(locale);
        StringBuilder body = new StringBuilder();
        body.append(zh ? "入口：" : "Entry: ").append(localized.path()).append('\n');
        body.append(zh ? "前置：" : "Requires: ").append(localized.requirements()).append('\n');
        body.append(zh ? "步骤：\n" : "Steps:\n");
        for (int index = 0; index < localized.steps().size(); index++) {
            body.append(index + 1).append(". ").append(localized.steps().get(index)).append('\n');
        }
        body.append(zh ? "成功：" : "Success: ").append(localized.success()).append('\n');
        body.append(zh ? "常见失败：" : "Common failures: ");
        for (int index = 0; index < localized.failures().size(); index++) {
            if (index > 0) {
                body.append(zh ? "；" : "; ");
            }
            body.append(localized.failures().get(index));
        }
        return body.toString();
    }

    // ==================== 随包资源解析 ====================

    private static List<Entry> shippedEntries() {
        List<Entry> cached = shippedEntries;
        if (cached != null) {
            return cached;
        }
        synchronized (AskAiSettingKnowledge.class) {
            if (shippedEntries == null) {
                List<Entry> combined = new ArrayList<>();
                for (String resource : RESOURCES) {
                    combined.addAll(parse(loadResource(resource)));
                }
                shippedEntries = List.copyOf(combined);
            }
            return shippedEntries;
        }
    }

    private static List<Workflow> shippedWorkflows() {
        List<Workflow> cached = shippedWorkflows;
        if (cached != null) {
            return cached;
        }
        synchronized (AskAiSettingKnowledge.class) {
            if (shippedWorkflows == null) {
                shippedWorkflows = parseWorkflows(loadResource(WORKFLOW_RESOURCE));
            }
            return shippedWorkflows;
        }
    }

    private static JsonObject loadResource(String resource) {
        try (InputStream in = AskAiSettingKnowledge.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("缺少随包设置知识资源: " + resource);
            }
            JsonElement parsed = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new IllegalStateException("随包设置知识资源不是 JSON 对象: " + resource);
            }
            return parsed.getAsJsonObject();
        } catch (IOException failure) {
            throw new IllegalStateException("读取随包设置知识资源失败: " + resource, failure);
        }
    }

    /** 解析语音操作记录；每条都必须是入口、前置、步骤、成功与失败俱全的双语记录。 */
    static List<Workflow> parseWorkflows(JsonObject root) {
        JsonElement recordsElement = root.get("records");
        if (recordsElement == null || !recordsElement.isJsonArray()) {
            throw new IllegalStateException("随包语音操作知识缺少 records 数组");
        }
        List<Workflow> workflows = new ArrayList<>();
        for (JsonElement element : recordsElement.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject record = element.getAsJsonObject();
            String id = text(record, "id");
            JsonObject title = object(record, "title");
            JsonObject path = object(record, "path");
            JsonObject requirements = object(record, "requirements");
            JsonObject steps = object(record, "steps");
            JsonObject success = object(record, "success");
            JsonObject failures = object(record, "failures");
            JsonObject aliases = object(record, "aliases");
            if (id == null || title == null || path == null || requirements == null
                    || steps == null || success == null || failures == null || aliases == null) {
                continue;
            }
            Map<String, WorkflowLocalized> localized = new LinkedHashMap<>();
            for (String locale : LOCALES) {
                String localizedTitle = localized(title, locale);
                String localizedPath = localized(path, locale);
                String localizedRequirements = localized(requirements, locale);
                List<String> localizedSteps = localizedList(steps, locale);
                String localizedSuccess = localized(success, locale);
                List<String> localizedFailures = localizedList(failures, locale);
                if (localizedTitle == null || localizedPath == null
                        || localizedRequirements == null || localizedSteps == null
                        || localizedSuccess == null || localizedFailures == null) {
                    continue;
                }
                localized.put(locale, new WorkflowLocalized(localizedTitle, localizedPath,
                        localizedRequirements, localizedSteps, localizedSuccess,
                        localizedFailures));
            }
            if (localized.isEmpty()) {
                continue;
            }
            Set<String> aliasTerms = new LinkedHashSet<>();
            for (String locale : LOCALES) {
                List<String> values = localizedList(aliases, locale);
                if (values == null) {
                    continue;
                }
                for (String value : values) {
                    addTerm(aliasTerms, value);
                }
            }
            workflows.add(new Workflow(id, localized, List.copyOf(aliasTerms)));
        }
        return List.copyOf(workflows);
    }


    /** 解析记录；标签取随包语言文件，正文取资源内的双语公开事实。 */
    static List<Entry> parse(JsonObject root) {
        JsonElement recordsElement = root.get("records");
        if (recordsElement == null || !recordsElement.isJsonArray()) {
            throw new IllegalStateException("随包设置知识缺少 records 数组");
        }
        List<Entry> entries = new ArrayList<>();
        for (JsonElement element : recordsElement.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject record = element.getAsJsonObject();
            String id = text(record, "id");
            String labelKey = text(record, "labelKey");
            JsonObject path = object(record, "path");
            JsonObject meaning = object(record, "meaning");
            JsonObject requirements = object(record, "requirements");
            JsonObject save = object(record, "save");
            JsonObject defaultBehavior = object(record, "defaultBehavior");
            JsonObject effect = object(record, "effect");
            JsonObject value = object(record, "value");
            if (id == null || labelKey == null || path == null || meaning == null
                    || requirements == null || save == null || defaultBehavior == null
                    || effect == null || value == null) {
                continue;
            }
            Map<String, Localized> localized = new LinkedHashMap<>();
            for (String locale : LOCALES) {
                String label = ManualTextSource.shippedText(locale, labelKey);
                String localizedPath = localized(path, locale);
                String localizedMeaning = localized(meaning, locale);
                String localizedRequirements = localized(requirements, locale);
                String localizedSave = localized(save, locale);
                String localizedDefaultBehavior = localized(defaultBehavior, locale);
                String localizedEffect = localized(effect, locale);
                if (label == null || localizedPath == null || localizedMeaning == null
                        || localizedRequirements == null || localizedSave == null
                        || localizedDefaultBehavior == null || localizedEffect == null) {
                    continue;
                }
                localized.put(locale, new Localized(
                        stripPlaceholder(label), localizedPath, formatRange(value, locale),
                        formatDefault(value, locale), localizedMeaning, localizedRequirements,
                        localizedSave, localizedDefaultBehavior, localizedEffect));
            }
            if (localized.isEmpty()) {
                continue;
            }
            var aliases = new LinkedHashSet<>(ALIASES.getOrDefault(id, List.of()));
            JsonObject explicitAliases = object(record, "aliases");
            if (explicitAliases != null) {
                for (String locale : LOCALES) {
                    var terms = localizedList(explicitAliases, locale);
                    if (terms != null) aliases.addAll(terms);
                }
            }
            entries.add(new Entry(id, localized, List.copyOf(aliases)));
        }
        return List.copyOf(entries);
    }

    private static String formatRange(JsonObject value, String locale) {
        JsonObject custom = object(value, "range");
        if (custom != null && localized(custom, locale) != null) return localized(custom, locale);
        String type = text(value, "type");
        boolean zh = ZH_CN.equals(locale);
        if ("boolean".equals(type)) {
            return zh ? "布尔（开启/关闭）" : "boolean (on/off)";
        }
        if ("milliseconds".equals(type)) {
            long min = number(value, "min");
            long max = number(value, "max");
            long step = number(value, "step");
            long floor = number(value, "setterFloor");
            return zh
                    ? min + "–" + max + "ms（步长 " + step + "ms，设置下限 " + floor + "ms）"
                    : min + "–" + max + " ms (step " + step + " ms, setter floor " + floor + " ms)";
        }
        if ("fps".equals(type)) {
            return zh ? "不限 / 60 / 30 / 15 FPS（0 表示不限）"
                    : "unlimited / 60 / 30 / 15 FPS (0 means unlimited)";
        }
        String raw = text(value, "type");
        return raw == null ? "" : raw;
    }

    private static String formatDefault(JsonObject value, String locale) {
        JsonObject custom = object(value, "defaultText");
        if (custom != null && localized(custom, locale) != null) return localized(custom, locale);
        boolean zh = ZH_CN.equals(locale);
        String type = text(value, "type");
        JsonElement fallback = value.get("default");
        if (fallback == null || fallback.isJsonNull()) {
            return zh ? "未声明" : "not declared";
        }
        if (fallback.isJsonPrimitive() && fallback.getAsJsonPrimitive().isBoolean()) {
            boolean on = fallback.getAsBoolean();
            return zh ? (on ? "开启" : "关闭") : (on ? "on" : "off");
        }
        if (fallback.isJsonPrimitive() && fallback.getAsJsonPrimitive().isNumber()) {
            long number = fallback.getAsLong();
            if ("fps".equals(type)) {
                if (number == 0L) {
                    return zh ? "不限" : "unlimited";
                }
                return zh ? number + " FPS" : number + " FPS";
            }
            return zh ? number + "ms" : number + " ms";
        }
        return fallback.getAsString();
    }

    // ==================== 匹配词与文本工具 ====================

    /** 记录词在归一化问题里的全部出现位置，供长标签覆盖判定使用。 */
    private static List<Integer> occurrences(String normalized, String term) {
        List<Integer> out = new ArrayList<>();
        int at = normalized.indexOf(term);
        while (at >= 0) {
            out.add(at);
            at = normalized.indexOf(term, at + 1);
        }
        return out;
    }

    /** 较短的命中区间是否被另一个更长的命中区间完整包含。 */
    private static boolean contains(Occurrence longer, Occurrence shorter) {
        return shorter.at() >= longer.at()
                && shorter.at() + shorter.termLength()
                <= longer.at() + longer.termLength();
    }

    /** 匹配用归一化：小写、去占位符、去尾部标点。 */
    static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.toLowerCase(Locale.ROOT).strip()
                .replace("%1$s", "").replace("%s", "");
        while (!text.isEmpty() && "：:;；,，。.、" .indexOf(text.charAt(text.length() - 1)) >= 0) {
            text = text.substring(0, text.length() - 1).strip();
        }
        return text;
    }

    /** 去掉标签里的单位后缀，让“每次耗时(ms)”也能按“每次耗时”命中。 */
    private static String withoutUnit(String term) {
        return term.replace("(ms)", "").replace("（ms）", "").strip();
    }

    /** 加入一个已归一化的匹配词；过短或纯 ASCII 泛词不参与匹配。 */
    private static void addTerm(Set<String> out, String raw) {
        String term = normalize(raw);
        if (term.isBlank() || term.length() < 2) {
            return;
        }
        // 纯 ASCII 的单词过短时容易误触发（如 "ui"），要求至少 4 字符。
        if (term.chars().allMatch(c -> c < 128) && term.length() < 4) {
            return;
        }
        out.add(term);
        String unitless = withoutUnit(term);
        if (!unitless.isBlank() && !unitless.equals(term)
                && (!unitless.chars().allMatch(c -> c < 128) || unitless.length() >= 4)) {
            out.add(unitless);
        }
    }

    private static String stripPlaceholder(String label) {
        String text = label.replace("%1$s", "").replace("%s", "").strip();
        while (!text.isEmpty() && "：: 　" .indexOf(text.charAt(text.length() - 1)) >= 0) {
            text = text.substring(0, text.length() - 1).strip();
        }
        return text;
    }

    private static String text(JsonObject owner, String field) {
        JsonElement element = owner.get(field);
        return element == null || element.isJsonNull() || !element.isJsonPrimitive()
                ? null : element.getAsString();
    }

    private static long number(JsonObject owner, String field) {
        JsonElement element = owner.get(field);
        return element == null || element.isJsonNull() || !element.isJsonPrimitive()
                ? 0L : element.getAsLong();
    }

    private static JsonObject object(JsonObject owner, String field) {
        JsonElement element = owner.get(field);
        return element == null || !element.isJsonObject() ? null : element.getAsJsonObject();
    }

    private static String localized(JsonObject owner, String locale) {
        String value = text(owner, locale);
        return value == null || value.isBlank() ? null : value;
    }

    /** 读取某语言的字符串数组；缺失、空数组或含空项都视为不完整。 */
    private static List<String> localizedList(JsonObject owner, String locale) {
        JsonElement element = owner.get(locale);
        if (element == null || !element.isJsonArray()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (JsonElement value : element.getAsJsonArray()) {
            if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
                return null;
            }
            String item = value.getAsString();
            if (item.isBlank()) {
                return null;
            }
            out.add(item);
        }
        return out.isEmpty() ? null : List.copyOf(out);
    }

    // ==================== 数据模型 ====================

    /**
     * 可参与同一候选匹配与预算的随包知识记录。设置项只提供事实渲染，语音操作只提供
     * 操作说明渲染；匹配、去重、排序和预算全部由 {@link #match} 共用。
     */
    private interface KnowledgeRecord {
        List<String> terms();

        /** 完整渲染来源标题与正文；字段不完整时返回 null，由选取过程整条跳过。 */
        AskAiClient.Source render(String locale);
    }

    /** 单条设置的本地化公开事实；字段全部来自随包资源。 */
    record Localized(String label, String path, String range, String defaultText,
                     String meaning, String requirements, String save, String defaultBehavior,
                     String effect) {
    }

    /** 一条设置记录；terms 由中英标签与核对过的别名组成。 */
    static final class Entry implements KnowledgeRecord {
        private final String id;
        private final Map<String, Localized> localized;
        private final List<String> aliases;
        private List<String> terms;

        Entry(String id, Map<String, Localized> localized, List<String> aliases) {
            this.id = id;
            this.localized = Map.copyOf(localized);
            this.aliases = List.copyOf(aliases);
        }

        String id() {
            return id;
        }

        Localized localized(String locale) {
            Localized direct = localized.get(locale);
            return direct != null ? direct : localized.get(EN_US);
        }

        @Override
        public AskAiClient.Source render(String locale) {
            Localized value = localized(locale);
            if (value == null) {
                return null;
            }
            String body = formatBody(value, locale);
            return body == null ? null
                    : new AskAiClient.Source(
                            value.path() + SOURCE_SEPARATOR + value.label(), body);
        }

        @Override
        public List<String> terms() {
            List<String> cached = terms;
            if (cached != null) {
                return cached;
            }
            Set<String> out = new LinkedHashSet<>();
            for (Localized value : localized.values()) {
                addTerm(out, value.label());
            }
            for (String alias : aliases) {
                addTerm(out, alias);
            }
            terms = List.copyOf(out);
            return terms;
        }
    }

    private record Candidate(KnowledgeRecord record, int termLength, int order, String term,
                             List<Integer> occurrences) {
    }

    /** 某条记录的一个匹配词在归一化问题里的一次出现区间。 */
    private record Occurrence(KnowledgeRecord record, int termLength, int order, String term,
                              int at) {
    }

    /** 一条语音操作说明的本地化公开事实；字段全部来自随包资源。 */
    record WorkflowLocalized(String title, String path, String requirements,
                             List<String> steps, String success, List<String> failures) {
    }

    /** 一条语音操作记录：入口、前置、步骤、成功与常见失败，外加核对过的同义问法。 */
    static final class Workflow implements KnowledgeRecord {
        private final String id;
        private final Map<String, WorkflowLocalized> localized;
        private final List<String> aliases;
        private List<String> terms;

        Workflow(String id, Map<String, WorkflowLocalized> localized, List<String> aliases) {
            this.id = id;
            this.localized = Map.copyOf(localized);
            this.aliases = List.copyOf(aliases);
        }

        String id() {
            return id;
        }

        WorkflowLocalized localized(String locale) {
            WorkflowLocalized direct = localized.get(locale);
            return direct != null ? direct : localized.get(EN_US);
        }

        @Override
        public AskAiClient.Source render(String locale) {
            WorkflowLocalized value = localized(locale);
            if (value == null) {
                return null;
            }
            String body = formatWorkflowBody(value, locale);
            return body == null ? null
                    : new AskAiClient.Source(
                            value.path() + SOURCE_SEPARATOR + value.title(), body);
        }

        @Override
        public List<String> terms() {
            List<String> cached = terms;
            if (cached != null) {
                return cached;
            }
            Set<String> out = new LinkedHashSet<>(aliases);
            terms = List.copyOf(out);
            return terms;
        }
    }
}
