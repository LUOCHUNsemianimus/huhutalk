package com.huhutalk.client.assist;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 随包语音操作知识（生成 / 复刻 / 女仆绑定）的本地匹配与真实请求组装检查。
 *
 * <p>本测试不启动客户端、不读设置或凭据、不发语音请求：数据来自 jar 内
 * {@code voice-workflows.json}，请求体用 {@link AskAiClient#requestBodyWithHistory} 按实际
 * 组装路径生成后核对内容边界与预算。</p>
 */
public class AskAiVoiceWorkflowTest {

    private static final String WORKFLOW = "/assets/huhutalk/ask_ai/voice-workflows.json";
    private static final String ZH = "zh_cn";
    private static final String EN = "en_us";

    @Test
    public void chineseOriginalQuestionsHitExactlyTheirOwnWorkflow() {
        assertOnlyWorkflow("如何生成音色", ZH, "→ 音色设计", "生成（设计）音色",
                "1–10", "500 字符", "15–200", "创建音色", "复制 ID", "Flash", "不等于绑定");
        assertOnlyWorkflow("如何复刻音色", ZH, "→ 音色克隆", "复刻（克隆）音色",
                "HTTPS URL", "本地文件", "5–60 秒", "2 MiB", "16-bit", "只在客户端读取",
                "开始克隆", "Flash");
        assertOnlyWorkflow("如何绑定女仆音色", ZH, "→ 音色设置", "绑定女仆音色",
                "该女仆的独立 voice ID", "保存", "当前有效音色", "继承全局默认",
                "设为默认", "主人");
    }

    @Test
    public void checkedChineseAliasesMatchOnlyTheirOwnWorkflow() {
        assertOnlyWorkflow("音色设计", ZH, "→ 音色设计", "生成（设计）音色", "1–10");
        assertOnlyWorkflow("创建音色", ZH, "→ 音色设计", "生成（设计）音色", "15–200");
        assertOnlyWorkflow("音色克隆", ZH, "→ 音色克隆", "复刻（克隆）音色", "2 MiB");
        assertOnlyWorkflow("音色复刻", ZH, "→ 音色克隆", "复刻（克隆）音色", "5–60 秒");
        assertOnlyWorkflow("女仆音色", ZH, "→ 音色设置", "绑定女仆音色", "当前有效音色");
        assertOnlyWorkflow("给女仆换音色", ZH, "→ 音色设置", "绑定女仆音色", "恢复默认");
    }

    @Test
    public void englishQuestionsAndAliasesHitOnlyTheirOwnWorkflow() {
        assertOnlyWorkflow("how to generate a voice", EN, "→ Voice design",
                "Generate (design) a voice", "1–10", "500 characters", "15–200", "Flash");
        assertOnlyWorkflow("how to clone a voice", EN, "→ Voice clone",
                "Clone a voice", "HTTPS URL", "Local file", "5–60 seconds", "2 MiB",
                "16-bit", "Flash");
        assertOnlyWorkflow("how to bind a maid's voice", EN, "→ Voice settings",
                "Bind a maid voice", "This maid's own voice ID", "does not verify",
                "global default", "Set as default");

        assertOnlyWorkflow("voice design", EN, "→ Voice design", "Generate (design) a voice");
        assertOnlyWorkflow("voice clone", EN, "→ Voice clone", "Clone a voice");
        assertOnlyWorkflow("maid voice", EN, "→ Voice settings", "Bind a maid voice");
    }

    @Test
    public void materialsAndPermissionsNeverLeakBetweenWorkflows() {
        String design = joined(AskAiSettingKnowledge.sourcesFor("如何生成音色", ZH));
        assertFalse("设计流程不应带复刻的本地音频限制: " + design, design.contains("5–60 秒"));
        assertFalse("设计流程不应带女仆绑定入口: " + design, design.contains("该女仆的独立 voice ID"));

        String clone = joined(AskAiSettingKnowledge.sourcesFor("如何复刻音色", ZH));
        assertFalse("复刻流程不应带设计的试听文本要求: " + clone,
                clone.contains("15–200 字符的试听文本"));
        assertFalse("复刻流程不应带平台设为默认: " + clone, clone.contains("设为默认"));

        String bind = joined(AskAiSettingKnowledge.sourcesFor("如何绑定女仆音色", ZH));
        assertFalse("绑定流程不需要 Prefix: " + bind, bind.contains("Prefix"));
        assertFalse("绑定流程不涉及音频大小: " + bind, bind.contains("2 MiB"));
        assertFalse("绑定流程不涉及克隆入口: " + bind, bind.contains("开始克隆"));
        assertTrue("绑定只要求主人权限: " + bind, bind.contains("只有该女仆的主人"));

        String designEn = joined(AskAiSettingKnowledge.sourcesFor("how to generate a voice", EN));
        assertFalse("英文设计流程也不得带克隆限制", designEn.contains("5–60 seconds"));
        String cloneEn = joined(AskAiSettingKnowledge.sourcesFor("how to clone a voice", EN));
        assertFalse("英文复刻流程不得带女仆绑定入口", cloneEn.contains("This maid's own voice ID"));
    }

    @Test
    public void broadVoiceQuestionsKeepTheExistingOverviewFallback() {
        assertTrue("宽泛的“音色”不由本知识猜测具体操作",
                AskAiSettingKnowledge.sourcesFor("音色", ZH).isEmpty());
        assertTrue("只问怎么用音色也不命中具体操作",
                AskAiSettingKnowledge.sourcesFor("怎么用音色", ZH).isEmpty());
        assertTrue("英文宽泛 voice 不命中具体操作",
                AskAiSettingKnowledge.sourcesFor("voice", EN).isEmpty());
        assertTrue("无关问题不得带语音操作说明",
                AskAiSettingKnowledge.sourcesFor("怎么开视频通话", ZH).isEmpty());
    }

    @Test
    public void everyWorkflowShipsCompleteBilingualGuideWithinBudget() {
        JsonObject knowledge = knowledge();
        List<AskAiSettingKnowledge.Workflow> workflows =
                AskAiSettingKnowledge.parseWorkflows(knowledge);
        assertEquals("三条流程都应从随包资源解析", 3, workflows.size());

        for (AskAiSettingKnowledge.Workflow workflow : workflows) {
            for (String locale : List.of(ZH, EN)) {
                AskAiSettingKnowledge.WorkflowLocalized localized = workflow.localized(locale);
                assertNotNull("每条流程必须有两种语言: " + workflow.id() + "/" + locale, localized);
                assertTrue("入口必须非空: " + workflow.id(), !localized.path().isBlank());
                assertTrue("前置必须非空: " + workflow.id(), !localized.requirements().isBlank());
                assertFalse("步骤必须非空: " + workflow.id(), localized.steps().isEmpty());
                assertTrue("成功结果必须非空: " + workflow.id(), !localized.success().isBlank());
                assertFalse("常见失败必须非空: " + workflow.id(), localized.failures().isEmpty());

                List<String> aliases = aliases(knowledge, workflow.id(), locale);
                assertFalse("每条流程必须有核对过的别名: " + workflow.id() + "/" + locale,
                        aliases.isEmpty());
                for (String alias : aliases) {
                    List<AskAiClient.Source> sources =
                            AskAiSettingKnowledge.sourcesFor(alias, locale);
                    assertEquals("别名必须只命中自己的流程: " + alias, 1, sources.size());
                    AskAiClient.Source source = sources.getFirst();
                    assertTrue("来源标题必须带可见入口: " + alias,
                            source.title().startsWith(localized.path()));
                    assertTrue("来源标题必须带流程名: " + alias,
                            source.title().endsWith(localized.title()));

                    String body = source.body();
                    boolean zh = ZH.equals(locale);
                    assertTrue("正文必须从入口开始: " + alias,
                            body.startsWith(zh ? "入口：" : "Entry: "));
                    assertTrue("必须携带前置/权限或材料: " + alias,
                            body.contains(localized.requirements()));
                    assertTrue("必须携带每个操作步骤: " + alias,
                            localized.steps().stream().allMatch(body::contains));
                    assertTrue("必须携带成功结果: " + alias, body.contains(localized.success()));
                    assertTrue("必须携带全部常见失败: " + alias,
                            localized.failures().stream().allMatch(body::contains));
                    assertTrue("失败说明必须完整收尾，不能被截断: " + alias,
                            body.endsWith(localized.failures()
                                    .get(localized.failures().size() - 1)));
                    assertTrue("单条完整操作说明必须落在共用正文预算内: " + alias,
                            body.length() <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
                }
            }
        }
    }

    @Test
    public void twoWorkflowsFitTogetherOnlyWithinTheCumulativeBudget() {
        List<AskAiClient.Source> both = AskAiSettingKnowledge.sourcesFor(
                "如何生成音色和如何复刻音色", ZH);
        assertEquals("中文同问生成与复刻应保留两条独立流程", 2, both.size());
        int total = 0;
        for (AskAiClient.Source source : both) {
            total += source.body().length();
        }
        assertTrue("累计正文必须保持既有上限", total <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
        String titles = both.get(0).title() + "\n" + both.get(1).title();
        assertTrue("必须保留生成流程: " + titles, titles.contains("→ 音色设计"));
        assertTrue("必须保留复刻流程: " + titles, titles.contains("→ 音色克隆"));

        // 英文单条已较长：放不下的第二条整条跳过，绝不截断步骤或失败说明。
        List<AskAiClient.Source> english = AskAiSettingKnowledge.sourcesFor(
                "how to generate a voice and how to clone a voice", EN);
        assertFalse(english.isEmpty());
        int englishTotal = 0;
        for (AskAiClient.Source source : english) {
            englishTotal += source.body().length();
            assertFalse("英文正文必须非空", source.body().isBlank());
        }
        assertTrue("英文累计正文也必须保持既有上限",
                englishTotal <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
    }

    @Test
    public void settingAndWorkflowShareTheSameCumulativeBudget() {
        // 中文真实设置 + 真实复刻流程：两条都能进入同一次请求的预算。
        assertSettingAndWorkflowShareBudget(
                "每次耗时", "复刻音色", "每次耗时和复刻音色", ZH);
        // 英文真实设置 + 真实克隆流程：累计超限时只保留整条，绝不截断。
        assertSettingAndWorkflowShareBudget(
                "per character delay", "how to clone a voice",
                "per character delay and how to clone a voice", EN);
    }

    @Test
    public void cloneAndBindingExplainActualPermissions() {
        String clone = joined(AskAiSettingKnowledge.sourcesFor("如何复刻音色", ZH));
        assertTrue("克隆应说明样本使用权是使用前提: " + clone,
                clone.contains("请使用你有权使用的干净人声样本"));
        assertFalse("程序并不自动查验样本权利，不得声称拒绝该原因: " + clone,
                clone.contains("无权使用该样本"));
        assertTrue("克隆的实际拒绝原因包含平台编辑权限: " + clone,
                clone.contains("没有平台编辑权限：请求被拒绝"));

        String bind = joined(AskAiSettingKnowledge.sourcesFor("如何绑定女仆音色", ZH));
        assertTrue("已加载时检查当前主人: " + bind, bind.contains("已加载时只有该女仆的主人能保存"));
        assertTrue("未加载时沿用联系人簿归属: " + bind,
                bind.contains("未加载时沿用联系人簿归属判断"));
        assertTrue("已有完整有效外部 voice ID 可直接使用: " + bind,
                bind.contains("已有完整有效的 voice ID 可直接粘贴"));
        assertTrue("无需从本模组列表复制: " + bind,
                bind.contains("无需从本模组生成或复制"));
        assertTrue("保留可见保存语义: " + bind, bind.contains("已保存"));
        assertTrue("保留继承语义: " + bind, bind.contains("继承全局默认"));
        assertTrue("保留恢复默认语义: " + bind, bind.contains("恢复默认"));
    }

    @Test
    public void matchedWorkflowReachesTheRealRequestWithoutRawInternals() {
        List<AskAiClient.Source> sources = new ArrayList<>(
                AskAiSettingKnowledge.sourcesFor("如何复刻音色", ZH));
        assertFalse("复刻问题必须命中随包流程", sources.isEmpty());

        var request = AskAiClient.requestBodyWithHistory(
                "如何复刻音色", List.of(), sources, "1.2.3", ZH, true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();

        assertTrue("请求必须带可见入口",
                system.contains("手机桌面 → 设置 App → AI → 语音平台 → 音色克隆"));
        assertTrue("请求必须带本地文件规则", system.contains("5–60 秒"));
        assertTrue("请求必须带实际提交说明", system.contains("提交给语音生成服务"));
        assertTrue("请求必须带成功结果", system.contains("复制 ID"));
        assertTrue("请求必须带常见失败", system.contains("校验失败"));
        assertFalse("不得发送原始资源文件名", system.contains("voice-workflows.json"));
        assertFalse("不得发送内部记录 ID", system.contains("voice.clone"));
        assertFalse("不得发送原始 JSON 字段", system.contains("schemaVersion")
                || system.contains("aliases"));
    }

    // ==================== 辅助 ====================

    /**
     * 真实设置与真实语音流程同问：两条候选共用最多两条、正文累计 1600 字符的预算；
     * 放不下的那条整条跳过，序列化请求也不得出现它的标题或截断正文。
     */
    private static void assertSettingAndWorkflowShareBudget(String settingQuestion,
                                                            String workflowQuestion,
                                                            String combinedQuestion,
                                                            String language) {
        List<AskAiClient.Source> setting =
                AskAiSettingKnowledge.sourcesFor(settingQuestion, language);
        assertEquals("单项设置应可独立完整发送: " + settingQuestion, 1, setting.size());
        List<AskAiClient.Source> workflow =
                AskAiSettingKnowledge.sourcesFor(workflowQuestion, language);
        assertEquals("单项流程应可独立完整发送: " + workflowQuestion, 1, workflow.size());

        String settingTitle = setting.getFirst().title();
        String workflowTitle = workflow.getFirst().title();
        int expected = setting.getFirst().body().length() + workflow.getFirst().body().length()
                <= AskAiSettingKnowledge.MAX_TOTAL_CHARS ? 2 : 1;

        List<AskAiClient.Source> combined =
                AskAiSettingKnowledge.sourcesFor(combinedQuestion, language);
        assertEquals("设置与流程共用同一记录数和字符预算: " + combinedQuestion,
                expected, combined.size());
        int total = 0;
        StringBuilder titles = new StringBuilder();
        for (AskAiClient.Source source : combined) {
            total += source.body().length();
            titles.append(source.title()).append('\n');
            assertTrue("共用预算内的正文必须完整: " + source.title(),
                    source.body().length() <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
        }
        assertTrue("设置与流程正文累计必须保持既有上限: " + combinedQuestion,
                total <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);

        var request = AskAiClient.requestBodyWithHistory(
                combinedQuestion, List.of(), combined, "1.2.3", language, true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();
        if (expected == 1) {
            String kept = combined.getFirst().title();
            String skipped = kept.equals(settingTitle) ? workflowTitle : settingTitle;
            assertFalse("超限记录必须整条跳过: " + skipped,
                    titles.toString().contains(skipped));
            assertTrue("请求必须带入选的那条完整来源: " + kept, system.contains(kept));
            assertFalse("请求不得出现被跳过记录的标题: " + skipped,
                    system.contains(skipped));
        } else {
            assertTrue("共同预算应同时保留设置来源: " + titles,
                    titles.toString().contains(settingTitle));
            assertTrue("共同预算应同时保留流程来源: " + titles,
                    titles.toString().contains(workflowTitle));
            assertTrue("请求必须同时带两条完整来源",
                    system.contains(settingTitle) && system.contains(workflowTitle));
        }
    }

    private static void assertOnlyWorkflow(String question, String language,
                                           String pathFragment, String titleFragment,
                                           String... bodyFragments) {
        List<AskAiClient.Source> sources =
                AskAiSettingKnowledge.sourcesFor(question, language);
        assertEquals("问题应命中且只命中一条语音操作: " + question, 1, sources.size());
        AskAiClient.Source source = sources.getFirst();
        assertTrue("来源标题必须带可见入口: " + question,
                source.title().contains(pathFragment));
        assertTrue("来源标题必须带流程名: " + question, source.title().contains(titleFragment));
        for (String fragment : bodyFragments) {
            assertTrue("正文必须带已核对的公开事实: " + fragment + "（问题：" + question + "）",
                    source.body().contains(fragment));
        }
        assertTrue("正文必须从入口开始: " + question,
                source.body().startsWith(ZH.equals(language) ? "入口：" : "Entry: "));
        assertTrue("单条正文必须落在共用预算内: " + question,
                source.body().length() <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
    }

    private static List<String> aliases(JsonObject knowledge, String id, String locale) {
        for (var element : knowledge.getAsJsonArray("records")) {
            JsonObject record = element.getAsJsonObject();
            if (!id.equals(record.get("id").getAsString())) {
                continue;
            }
            List<String> out = new ArrayList<>();
            for (var alias : record.getAsJsonObject("aliases").getAsJsonArray(locale)) {
                out.add(alias.getAsString());
            }
            return out;
        }
        return List.of();
    }

    private static String joined(List<AskAiClient.Source> sources) {
        StringBuilder joined = new StringBuilder();
        for (AskAiClient.Source source : sources) {
            joined.append(source.title()).append('\n').append(source.body()).append('\n');
        }
        return joined.toString();
    }

    private static JsonObject knowledge() {
        InputStream in = AskAiVoiceWorkflowTest.class.getResourceAsStream(WORKFLOW);
        assertNotNull("缺少随包语音操作知识资源", in);
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (java.io.IOException failure) {
            throw new AssertionError("读取语音操作知识资源失败", failure);
        }
    }
}
