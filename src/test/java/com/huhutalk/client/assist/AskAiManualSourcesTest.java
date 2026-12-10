package com.huhutalk.client.assist;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.assist.HelpCatalog;
import com.huhutalk.common.assist.ManualSearchIndex;
import com.huhutalk.phone.pages.ManualTextSource;
import org.junit.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 帮助来源组装与真实请求组装路径的无网络检查。
 *
 * <p>本测试不启动客户端、不发模型请求：随包手册文本取自 jar 内语言文件（与运行期
 * {@link ManualTextSource#readShipped(String)} 同一入口），当前 UI 文本按同一份语言 JSON
 * 模拟资源包覆盖与真实绑定名，主题文本用同一份语言 JSON 解析，再调用
 * {@link AskAiClient#requestBodyWithHistory} 组装出实际会 POST 的 JSON 并检查内容边界。</p>
 */
public class AskAiManualSourcesTest {

    private static final String ZH_CN = "/assets/huhutalk/lang/zh_cn.json";
    private static final String EN_US = "/assets/huhutalk/lang/en_us.json";
    private static final String LONG_MARKER = "票据";

    @Test
    public void relevantManualSnippetsReachTheRealRequestWithLocalizedSources() {
        JsonObject zh = lang(ZH_CN);
        Function<String, String> translate = key -> ManualTextSource.shippedText("zh_cn", key);
        List<ManualTextSource.Text> ui = uiTexts("zh_cn", Map.of(), arg -> "<" + arg + ">");
        List<ManualTextSource.Text> shipped = ManualTextSource.readShipped("zh_cn");

        List<AskAiClient.Source> sources = AskAiManualSources.sourcesFor(
                "请女仆给我打视频电话", ui, shipped, List.of(), translate);

        assertFalse("相关问题必须带入手册片段", sources.isEmpty());
        assertTrue("手册片段数不得超过上限",
                sources.size() <= AskAiManualSources.MAX_MANUAL_SOURCES);
        assertTrue("来源标签必须带本地化章节与小节",
                sources.stream().anyMatch(source ->
                        source.title().equals("语音和视频通话 / 请女仆给你打视频")));
        assertTrue("片段应包含命中的正文内容",
                sources.stream().anyMatch(source -> source.body().contains("视频电话")));
        assertFalse("无关手册小节不得进入请求",
                joined(sources).contains("旅行地图") || joined(sources).contains("是核能的"));

        var settings = new AskAiClient.Source("当前设置", "免打扰：关闭");
        var all = new ArrayList<>(sources);
        all.add(settings);
        var request = AskAiClient.requestBodyWithHistory(
                "请女仆给我打视频电话",
                List.of(new AskAiClient.Turn("之前的问题", "之前的回答")),
                all, "1.2.3", "zh_cn", true, "");

        var messages = request.getAsJsonArray("messages");
        assertEquals("请求必须保留最近一轮历史与当前问题", 4, messages.size());
        String system = messages.get(0).getAsJsonObject().get("content").getAsString();
        assertTrue("真实请求必须包含本地化手册来源", system.contains("语音和视频通话 / 请女仆给你打视频"));
        assertTrue("已确认设置事实必须保留", system.contains("免打扰：关闭"));
        assertTrue("设置事实必须排在帮助之后，保持当前设置优先的既有语义",
                system.indexOf("免打扰：关闭") > system.indexOf("语音和视频通话 / 请女仆给你打视频"));
        assertFalse("无关手册正文不得进入真实请求", system.contains("旅行地图"));
    }

    @Test
    public void onlyMatchedTopicsAreAddedAndUnmatchedOnesStayOut() {
        JsonObject zh = lang(ZH_CN);
        Function<String, String> translate = key -> ManualTextSource.shippedText("zh_cn", key);
        List<ManualTextSource.Text> ui = uiTexts("zh_cn", Map.of(), arg -> "<" + arg + ">");
        List<ManualTextSource.Text> shipped = ManualTextSource.readShipped("zh_cn");
        HelpCatalog.Topic matched = HelpCatalog.search("语音平台怎么配置").getFirst();
        HelpCatalog.Topic unmatched = HelpCatalog.search("自由世界").getFirst();

        List<AskAiClient.Source> sources = AskAiManualSources.sourcesFor(
                "语音平台怎么配置", ui, shipped, List.of(matched), translate);

        assertTrue("匹配到的主题必须进入来源",
                sources.stream().anyMatch(source -> source.title().equals(text(zh, matched.titleKey()))));
        assertFalse("未匹配主题不得进入来源",
                sources.stream().anyMatch(source -> source.title().equals(text(zh, unmatched.titleKey()))));
    }

    @Test
    public void broadQuestionFallsBackToBoundedShippedTopicsWithoutManualSnippets() {
        JsonObject zh = lang(ZH_CN);
        Function<String, String> translate = key -> ManualTextSource.shippedText("zh_cn", key);
        List<ManualTextSource.Text> ui = uiTexts("zh_cn", Map.of(), arg -> "<" + arg + ">");
        List<ManualTextSource.Text> shipped = ManualTextSource.readShipped("zh_cn");

        List<AskAiClient.Source> sources = AskAiManualSources.sourcesFor(
                "天气预报", ui, shipped, List.of(), translate);

        assertFalse("宽泛/无匹配问题仍保留既有帮助回退", sources.isEmpty());
        assertTrue("回退主题数必须受限", sources.size() <= AskAiManualSources.MAX_FALLBACK_TOPICS);
        int chars = sources.stream()
                .mapToInt(source -> source.title().length() + source.body().length())
                .sum();
        assertTrue("回退主题累计长度必须受限", chars <= AskAiManualSources.MAX_FALLBACK_CHARS);
        assertTrue("回退仍是随包主题文本",
                sources.stream().anyMatch(source ->
                        source.title().equals(text(zh, HelpCatalog.referenceTopics().getFirst().titleKey()))));
        assertTrue("无匹配时不得把手册片段伪装成命中",
                sources.stream().noneMatch(source -> source.title().contains(" / ")));
    }

    @Test
    public void uiOnlyCoverageMatchesTheShippedEntryButNeverEntersTheRequest() {
        String bodyKey = "gui.huhutalk.manual.items.pro_phone.body";
        String sectionKey = "gui.huhutalk.manual.sec.items";
        String marker = "界面覆盖独有标记";
        String sectionMarker = "资源包章节独有词";
        Map<String, String> overrides = Map.of(
                bodyKey, text(lang(ZH_CN), bodyKey) + " " + marker,
                sectionKey, sectionMarker);
        List<ManualTextSource.Text> ui = uiTexts("zh_cn", overrides, arg -> "<" + arg + ">");
        List<ManualTextSource.Text> shipped = ManualTextSource.readShipped("zh_cn");
        Function<String, String> translate = key -> ManualTextSource.shippedText("zh_cn", key);

        List<AskAiClient.Source> bodySources = AskAiManualSources.sourcesFor(
                marker, ui, shipped, List.of(), translate);
        assertEquals("仅本地覆盖命中也必须关联到同一个小节",
                "物品与方块 / Pro版手机", bodySources.getFirst().title());
        assertFalse("覆盖原文不得进入来源", joined(bodySources).contains(marker));
        assertTrue("发送的是随包正文摘录", joined(bodySources).contains("闪电侠"));

        List<AskAiClient.Source> sectionSources = AskAiManualSources.sourcesFor(
                sectionMarker, ui, shipped, List.of(), translate);
        assertFalse("仅覆盖章节标题命中时也要给出随包小节来源", sectionSources.isEmpty());
        assertTrue("来源标签必须使用随包章节名",
                sectionSources.stream().allMatch(source -> source.title().startsWith("物品与方块 / ")));
        assertFalse("覆盖章节名不得进入来源", joined(sectionSources).contains(sectionMarker));

        var request = AskAiClient.requestBodyWithHistory(
                marker, List.of(), bodySources, "1.2.3", "zh_cn", true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();
        assertTrue("真实请求必须包含随包小节来源", system.contains("物品与方块 / Pro版手机"));
        assertFalse("本地覆盖标记不得进入真实请求", system.contains(marker));
        assertFalse("本地覆盖章节名不得进入真实请求", system.contains(sectionMarker));

        // 随包读取结果仍等于 jar 原文，与 UI 覆盖无关。
        assertEquals("随包读取必须取 jar 内正文",
                text(lang(ZH_CN), bodyKey), shippedBody(shipped, "items.pro_phone"));
        assertNotEquals("模拟的覆盖确实改写了 UI 文案",
                shippedBody(shipped, "items.pro_phone"), uiBody(ui, "items.pro_phone"));
    }

    @Test
    public void uiBindingNamesAreLocalMatchOnlyAndShippedKeyDescriptionsEnterTheModel() {
        String bindingMarker = "真实绑定名标记";
        List<ManualTextSource.Text> ui = uiTexts("zh_cn", Map.of(), arg -> bindingMarker + "-" + arg);
        List<ManualTextSource.Text> shipped = ManualTextSource.readShipped("zh_cn");
        Function<String, String> translate = key -> ManualTextSource.shippedText("zh_cn", key);

        assertTrue("随包正文使用随包功能键说明",
                shippedBody(shipped, "phone.keys").contains("手机左键（手机内点击/确认）"));
        assertTrue("随包英文正文使用英文功能键说明",
                shippedBody(ManualTextSource.readShipped("en_us"), "phone.keys")
                        .contains("Phone left click (tap/confirm in phone)"));

        List<AskAiClient.Source> sources = AskAiManualSources.sourcesFor(
                bindingMarker, ui, shipped, List.of(), translate);
        assertFalse("真实绑定名应能在本地命中手册", sources.isEmpty());
        assertTrue("来源仍带随包章节与小节标签",
                sources.stream().anyMatch(source -> source.title().startsWith("关于手机 / ")));
        assertFalse("真实绑定名不得进入来源", joined(sources).contains(bindingMarker));

        var request = AskAiClient.requestBodyWithHistory(
                bindingMarker, List.of(), sources, "1.2.3", "zh_cn", true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();
        assertFalse("真实绑定名不得进入真实请求", system.contains(bindingMarker));
        assertTrue("真实请求必须带随包功能键说明", system.contains("手机左键（手机内点击/确认）"));
    }

    @Test
    public void manualTopicsShareTheBoundedSnippetBudgetAndNeverDuplicateASection() {
        List<ManualTextSource.Text> corpus = longEntries(4);
        List<HelpCatalog.Topic> topics = new ArrayList<>();
        for (ManualTextSource.Text text : corpus) {
            // 同一小节重复给出两次，验证去重与共享预算而不是靠调用方去重。
            topics.add(manualTopic(text.entryId()));
            topics.add(manualTopic(text.entryId()));
        }

        List<AskAiClient.Source> sources = AskAiManualSources.sourcesFor(
                "没有词面命中的问题", corpus, corpus, topics, key -> null);

        assertBoundedManualSources(sources);
        assertFalse("匹配主题必须仍给出有界手册片段", sources.isEmpty());
        assertTrue("共享预算必须阻止第四个长小节片段", sources.size() < corpus.size());
        Set<String> titles = new LinkedHashSet<>();
        for (AskAiClient.Source source : sources) {
            assertTrue("同一小节只能出现一次: " + source.title(), titles.add(source.title()));
            assertTrue("主题来源也必须带章节与小节", source.title().contains(" / "));
        }
    }

    @Test
    public void broadFallbackManualTopicsUseTheSameBoundedSnippetBudget() {
        List<ManualTextSource.Text> corpus = longReferenceEntries();
        // 普通主题解析失败时回退会遍历到内置手册主题；手册正文仍必须走共享片段预算。
        List<AskAiClient.Source> sources = AskAiManualSources.sourcesFor(
                "没有词面命中的问题", corpus, corpus, List.of(),
                key -> key.startsWith("gui.huhutalk.ask_ai.") ? null : ManualTextSource.shippedText("zh_cn", key));

        assertBoundedManualSources(sources);
        assertFalse("宽泛回退仍应给出有界手册摘录", sources.isEmpty());
        assertTrue("宽泛回退的手册来源必须带章节与小节",
                sources.stream().allMatch(source -> source.title().contains(" / ")));
        assertTrue("共享预算限制宽泛回退的手册片段数",
                sources.size() < AskAiManualSources.MAX_FALLBACK_TOPICS);
        Set<String> titles = new LinkedHashSet<>();
        for (AskAiClient.Source source : sources) {
            assertTrue("宽泛回退同一小节只能出现一次: " + source.title(), titles.add(source.title()));
        }
    }

    @Test
    public void externalAndResourcePackTextCannotEnterThroughTheNewEntry() {
        JsonObject zh = lang(ZH_CN);
        List<ManualTextSource.Text> shipped = ManualTextSource.readShipped("zh_cn");
        List<ManualTextSource.Text> ui = uiTexts("zh_cn", Map.of(), arg -> "<" + arg + ">");

        // 合成"附属注册/未知来源"文本：匹配器本身能命中它……
        var external = new ManualSearchIndex.Document(
                "ext", "附属章节", "ext.entry", "附属小节", "附属模组独有标记 云鲸协议");
        var corpus = new ArrayList<ManualSearchIndex.Document>();
        for (ManualTextSource.Text text : shipped) {
            corpus.add(new ManualSearchIndex.Document(
                    text.sectionId(), text.sectionTitle(), text.entryId(), text.title(), text.body()));
        }
        corpus.add(external);
        assertTrue("合成外部文本应能被匹配器命中，才能证明边界在来源而非关键词",
                ManualSearchIndex.search("云鲸协议", corpus).stream()
                        .anyMatch(hit -> hit.document().entryId().equals("ext.entry")));

        // ……但实际来源组装只接收随包手册，外部文本不会进入请求。
        List<AskAiClient.Source> sources = AskAiManualSources.sourcesFor(
                "云鲸协议", ui, shipped, List.of(), key -> ManualTextSource.shippedText("zh_cn", key));
        assertFalse("附属/未知来源文本不得通过新增入口进入请求",
                joined(sources).contains("云鲸协议"));

        // 资源包覆盖同样进不了随包读取：读取结果必须等于 jar 内原文。
        String shippedBody = shippedBody(shipped, "items.pro_phone");
        assertEquals("随包读取必须取 jar 内正文", text(zh, "gui.huhutalk.manual.items.pro_phone.body"),
                shippedBody);
        JsonObject overridden = zh.deepCopy();
        overridden.addProperty("gui.huhutalk.manual.items.pro_phone.body", "资源包覆盖标记");
        assertNotEquals("模拟的资源包覆盖确实改写了原文",
                text(overridden, "gui.huhutalk.manual.items.pro_phone.body"), shippedBody);
        assertEquals("随包读取仍返回 jar 内原文",
                shippedBody, ManualTextSource.shippedText("zh_cn", "gui.huhutalk.manual.items.pro_phone.body"));
        assertFalse("组装结果不得出现资源包覆盖文本", joined(sources).contains("资源包覆盖标记"));
    }

    @Test
    public void unsupportedClientLanguageUsesShippedEnglish() {
        List<ManualTextSource.Text> manual = ManualTextSource.readShipped("fr_fr");
        assertEquals("未随包语言回退英文", "en_us", ManualTextSource.shippedLocale("fr_fr"));
        List<AskAiClient.Source> sources = AskAiManualSources.sourcesFor(
                "emergency close button", manual, manual, List.of(),
                key -> ManualTextSource.shippedText("en_us", key));
        assertTrue("回退英文手册仍可检索",
                sources.stream().anyMatch(source -> source.title().contains("Emergency Close")));
        assertTrue("来源标签使用回退语言章节名",
                sources.stream().anyMatch(source -> source.title().startsWith("About the Phone / ")));
    }

    // ==================== 辅助 ====================

    private static void assertBoundedManualSources(List<AskAiClient.Source> sources) {
        assertTrue("手册片段数不得超过上限",
                sources.size() <= AskAiManualSources.MAX_MANUAL_SOURCES);
        int total = 0;
        for (AskAiClient.Source source : sources) {
            assertTrue("单片段不得超过上限", source.body().length() <= ManualSearchIndex.MAX_SNIPPET_CHARS);
            total += source.body().length();
        }
        assertTrue("手册正文累计不得超过上限", total <= ManualSearchIndex.MAX_TOTAL_CHARS);
    }

    private static List<ManualTextSource.Text> longEntries(int count) {
        List<ManualTextSource.Text> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(new ManualTextSource.Text(
                    "sec", "测试章节", "long-" + i, "长小节 " + i,
                    LONG_MARKER.repeat(300)));
        }
        return out;
    }

    private static List<ManualTextSource.Text> longReferenceEntries() {
        List<ManualTextSource.Text> out = new ArrayList<>();
        for (HelpCatalog.Topic topic : HelpCatalog.referenceTopics()) {
            String titleKey = topic.titleKey();
            if (!titleKey.startsWith(ManualTextSource.KEY_PREFIX) || !titleKey.endsWith(".title")) {
                continue;
            }
            String id = titleKey.substring(ManualTextSource.KEY_PREFIX.length(),
                    titleKey.length() - ".title".length());
            out.add(new ManualTextSource.Text(
                    "ref", "回退章节", id, "回退小节 " + id, LONG_MARKER.repeat(300)));
        }
        return out;
    }

    private static HelpCatalog.Topic manualTopic(String entryId) {
        return new HelpCatalog.Topic(ManualTextSource.KEY_PREFIX + entryId + ".title",
                ManualTextSource.KEY_PREFIX + entryId + ".body", HelpCatalog.Destination.NONE);
    }

    private static String shippedBody(List<ManualTextSource.Text> texts, String entryId) {
        return texts.stream().filter(text -> text.entryId().equals(entryId))
                .findFirst().orElseThrow().body();
    }

    private static String uiBody(List<ManualTextSource.Text> texts, String entryId) {
        return texts.stream().filter(text -> text.entryId().equals(entryId))
                .findFirst().orElseThrow().body();
    }

    /**
     * 模拟当前 UI 文本：同一份 jar 语言 JSON，可叠加资源包覆盖，动态按键填入调用方给的“真实绑定名”。
     */
    private static List<ManualTextSource.Text> uiTexts(String locale, Map<String, String> overrides,
                                                       Function<ManualTextSource.KeyArg, String> bindingNames) {
        JsonObject json = lang("/assets/huhutalk/lang/" + locale + ".json");
        return ManualTextSource.readAll((key, args) -> {
            String raw = overrides.getOrDefault(key, text(json, key));
            for (int i = 0; i < args.size(); i++) {
                raw = raw.replace("%" + (i + 1) + "$s", bindingNames.apply(args.get(i)));
            }
            return raw;
        });
    }

    private static String joined(List<AskAiClient.Source> sources) {
        StringBuilder joined = new StringBuilder();
        for (AskAiClient.Source source : sources) {
            joined.append(source.title()).append('\n').append(source.body()).append('\n');
        }
        return joined.toString();
    }

    private static JsonObject lang(String resource) {
        InputStream in = AskAiManualSourcesTest.class.getResourceAsStream(resource);
        assertNotNull("缺少随包语言资源: " + resource, in);
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (java.io.IOException failure) {
            throw new AssertionError("读取语言资源失败: " + resource, failure);
        }
    }

    private static String text(JsonObject json, String key) {
        var value = json.get(key);
        return value == null || value.isJsonNull() ? key : value.getAsString();
    }
}
