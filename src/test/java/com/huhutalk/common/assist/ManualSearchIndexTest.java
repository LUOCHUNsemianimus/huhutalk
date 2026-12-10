package com.huhutalk.common.assist;

import com.huhutalk.phone.pages.ManualTextSource;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 内存内手册检索的覆盖、双语、边界与稳定性检查（无网络、无客户端）。 */
public class ManualSearchIndexTest {

    @Test
    public void indexesEveryBuiltinEntryInBothBundledLanguages() {
        List<ManualSearchIndex.Document> zh = documents("zh_cn");
        List<ManualSearchIndex.Document> en = documents("en_us");
        int expected = ManualTextSource.entries().size();
        assertEquals("中文语料必须包含全部内置小节", expected, zh.size());
        assertEquals("英文语料必须包含全部内置小节", expected, en.size());
        assertEquals(entryIds(), ids(zh));
        assertEquals(entryIds(), ids(en));

        // 全量确认每个小节的标题都能把它检索出来（两类语言分别验证）。
        for (ManualSearchIndex.Document document : zh) {
            assertTitleFindsEntry(document, zh);
        }
        for (ManualSearchIndex.Document document : en) {
            assertTitleFindsEntry(document, en);
        }
        System.out.println("[ManualSearchIndex] 中英语料各索引 " + expected + " 条内置小节");
    }

    @Test
    public void findsSectionTitlesEntryTitlesAndBodyUniqueWordsInChineseAndEnglish() {
        List<ManualSearchIndex.Document> zh = documents("zh_cn");
        List<ManualSearchIndex.Document> en = documents("en_us");

        // 正文独有词：电池正文的“核能” / “nuclear”，标题里没有这两个词。
        assertEquals("navbar.battery", first(ManualSearchIndex.search("电池是核能的吗", zh)).entryId());
        assertEquals("navbar.battery", first(ManualSearchIndex.search("is the battery nuclear", en)).entryId());

        // 章节标题可检索。
        assertTrue("中文章节标题应命中 compat 章节",
                ManualSearchIndex.search("模组兼容", zh).stream()
                        .anyMatch(hit -> hit.document().sectionId().equals("compat")));
        assertTrue("英文章节标题应命中 compat 章节",
                ManualSearchIndex.search("Mod Compatibility", en).stream()
                        .anyMatch(hit -> hit.document().sectionId().equals("compat")));

        // 小节标题可检索。
        assertEquals("phone.emg_close", first(ManualSearchIndex.search("紧急关闭", zh)).entryId());
        assertEquals("phone.emg_close", first(ManualSearchIndex.search("Emergency Close", en)).entryId());

        // 非首页章节：物品与方块里的 Pro 手机正文独有词。
        assertEquals("items.pro_phone", first(ManualSearchIndex.search("闪电侠", zh)).entryId());
        assertEquals("items.pro_phone", first(ManualSearchIndex.search("flash", en)).entryId());
    }

    @Test
    public void returnsNothingForUnrelatedQuestions() {
        List<ManualSearchIndex.Document> zh = documents("zh_cn");
        List<ManualSearchIndex.Document> en = documents("en_us");
        assertTrue(ManualSearchIndex.search("天气预报", zh).isEmpty());
        assertTrue(ManualSearchIndex.search("weather forecast", en).isEmpty());
        assertTrue(ManualSearchIndex.search("   ", zh).isEmpty());
        assertTrue(ManualSearchIndex.search(null, zh).isEmpty());
        assertTrue(ManualSearchIndex.search("怎么", zh).isEmpty());
    }

    @Test
    public void keepsTheHitWhenItFallsInTheMiddleOrAtTheEndOfALongBody() {
        String filler = "这是一段与问题无关的说明文字，用来把正文拉长。";
        String body = filler.repeat(30) + "中段这里才提到票据的用法。" + filler.repeat(30);
        ManualSearchIndex.Document document = new ManualSearchIndex.Document(
                "test", "测试章节", "test.entry", "测试条目", body);
        ManualSearchIndex.Hit hit = ManualSearchIndex.search("票据", List.of(document)).getFirst();
        assertTrue("中段命中必须保留命中附近句段", hit.snippet().contains("票据"));
        assertTrue("片段不得超过单独上限", hit.snippet().length() <= ManualSearchIndex.MAX_SNIPPET_CHARS);

        String tailBody = filler.repeat(60) + "最后一句才提到票据加载。";
        ManualSearchIndex.Document tail = new ManualSearchIndex.Document(
                "test", "测试章节", "test.tail", "测试尾条", tailBody);
        ManualSearchIndex.Hit tailHit = ManualSearchIndex.search("票据", List.of(tail)).getFirst();
        assertTrue("末段命中必须保留命中附近句段", tailHit.snippet().contains("票据"));
        assertTrue("末段片段不得超过单独上限", tailHit.snippet().length() <= ManualSearchIndex.MAX_SNIPPET_CHARS);
    }

    @Test
    public void boundsSnippetCountAndTotalLengthAndKeepsOrderStable() {
        List<ManualSearchIndex.Document> documents = new ArrayList<>();
        String body = "票据".repeat(225); // 450 字符，正好小于单片段上限
        for (int i = 0; i < 6; i++) {
            documents.add(new ManualSearchIndex.Document(
                    "s", "测试章节", "entry-" + i, "测试条目 " + i, body));
        }
        List<ManualSearchIndex.Hit> first = ManualSearchIndex.search("票据", documents);
        List<ManualSearchIndex.Hit> second = ManualSearchIndex.search("票据", documents);
        assertEquals("相同输入必须产生相同顺序与片段", first, second);
        assertEquals("累计上限只允许两个 450 字符片段", 2, first.size());
        assertTrue("片段总数不得超过上限", first.size() <= ManualSearchIndex.MAX_HITS);
        int total = 0;
        for (ManualSearchIndex.Hit hit : first) {
            assertTrue("单片段不得超过上限", hit.snippet().length() <= ManualSearchIndex.MAX_SNIPPET_CHARS);
            total += hit.snippet().length();
        }
        assertTrue("累计长度不得超过上限", total <= ManualSearchIndex.MAX_TOTAL_CHARS);
        assertEquals("同分时必须按语料顺序", "entry-0", first.get(0).document().entryId());
        assertEquals("同分时必须按语料顺序", "entry-1", first.get(1).document().entryId());
    }

    @Test
    public void localOnlyMatchTextFindsTheShippedEntryButSnippetStaysShipped() {
        ManualSearchIndex.Document document = new ManualSearchIndex.Document(
                "s", "随包章节", "e.entry", "随包小节", "随包正文提到通话。");
        var localized = new ManualSearchIndex.LocalizedDocument(document, "界面覆盖词 蜗牛协议");

        assertTrue("仅本地文本不应被普通检索命中",
                ManualSearchIndex.search("蜗牛协议", List.of(document)).isEmpty());
        List<ManualSearchIndex.Hit> hits = ManualSearchIndex.searchLocalized("蜗牛协议", List.of(localized));
        assertEquals("本地覆盖命中应关联到随包小节", 1, hits.size());
        assertEquals("片段必须取自随包正文", "随包正文提到通话。", hits.getFirst().snippet());
        assertFalse("本地覆盖原文不得进入片段", hits.getFirst().snippet().contains("蜗牛协议"));
        assertEquals("来源标签来自随包字段", "e.entry", hits.getFirst().document().entryId());
    }

    @Test
    public void boundedSnippetKeepsTheSingleSnippetLimitWithoutALexicalHit() {
        ManualSearchIndex.Document document = new ManualSearchIndex.Document(
                "s", "章节", "e", "小节", "票据".repeat(300));
        String snippet = ManualSearchIndex.boundedSnippet("无关问题", document);
        assertTrue("回退摘录不得超过单片段上限",
                snippet.length() <= ManualSearchIndex.MAX_SNIPPET_CHARS);
        assertTrue("回退摘录应取自正文开头", snippet.startsWith("票据"));
        assertTrue("长正文摘录应标记截断", snippet.endsWith("…"));
        assertEquals("空文档返回空片段", "", ManualSearchIndex.boundedSnippet("无关问题", null));
    }

    private static void assertTitleFindsEntry(ManualSearchIndex.Document document,
                                              List<ManualSearchIndex.Document> documents) {
        List<ManualSearchIndex.Hit> hits = ManualSearchIndex.search(document.entryTitle(), documents);
        assertFalse("小节标题必须可检索: " + document.entryId(), hits.isEmpty());
        assertTrue("小节标题应命中它自己: " + document.entryId(),
                hits.stream().anyMatch(hit -> hit.document().entryId().equals(document.entryId())));
        assertTrue("片段不得为空: " + document.entryId(),
                hits.stream().allMatch(hit -> !hit.snippet().isBlank()));
        assertTrue("片段长度必须受限: " + document.entryId(),
                hits.stream().allMatch(hit -> hit.snippet().length() <= ManualSearchIndex.MAX_SNIPPET_CHARS));
    }

    private static ManualSearchIndex.Document first(List<ManualSearchIndex.Hit> hits) {
        assertFalse("检索不应为空", hits.isEmpty());
        return hits.getFirst().document();
    }

    private static List<ManualSearchIndex.Document> documents(String locale) {
        List<ManualSearchIndex.Document> documents = new ArrayList<>();
        for (ManualTextSource.Text text : ManualTextSource.readShipped(locale, arg -> "<" + arg + ">")) {
            documents.add(new ManualSearchIndex.Document(
                    text.sectionId(), text.sectionTitle(), text.entryId(), text.title(), text.body()));
        }
        return documents;
    }

    private static List<String> entryIds() {
        return ManualTextSource.entries().stream().map(ManualTextSource.Entry::entryId).toList();
    }

    private static List<String> ids(List<ManualSearchIndex.Document> documents) {
        return documents.stream().map(ManualSearchIndex.Document::entryId).toList();
    }
}
