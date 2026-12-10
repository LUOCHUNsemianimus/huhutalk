package com.huhutalk.client.assist;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 随包设置知识匹配与真实请求组装的无网络检查。
 *
 * <p>本测试不启动客户端、不读当前设置值、不发模型请求：数据来自 jar 内
 * {@code settings-animation.json} 与随包语言文件；请求体用
 * {@link AskAiClient#requestBodyWithHistory} 按实际组装路径生成后核对内容边界。</p>
 */
public class AskAiSettingKnowledgeTest {
    @Test
    public void asksAboutNewCallAndSpaceSettingsInPlayerLanguage() {
        var microphone = AskAiSettingKnowledge.sourcesFor("我的麦克风触发阈值是多少", "zh_cn",
                id -> "settings.call.microphone".equals(id) ? "按键说话，−45 dB" : null);
        assertEquals(1, microphone.size());
        assertTrue(microphone.getFirst().body().contains("当前设置：按键说话，−45 dB"));
        assertTrue(microphone.getFirst().body().contains("无需另配群视频 ASR Key 或百炼工作空间 ID"));
        assertTrue(AskAiSettingKnowledge.sourcesFor("群聊能不渲染女仆光影吗", "zh_cn").getFirst().body()
                .contains("群聊女仆镜头"));
        assertTrue(AskAiSettingKnowledge.sourcesFor("What is the best performance tier?", "en_us")
                .getFirst().body().contains("fixed background"));
        assertTrue(AskAiSettingKnowledge.sourcesFor("互动节奏的后续间隔怎么改", "zh_cn").getFirst().body()
                .contains("0–60 秒"));
        assertTrue(com.huhutalk.common.assist.HelpCatalog.search("后续间隔是多少").stream()
                .anyMatch(topic -> topic.destination() == com.huhutalk.common.assist.HelpCatalog.Destination.SPACE));
    }


    private static final String KNOWLEDGE = "/assets/huhutalk/ask_ai/settings-animation.json";
    private static final String VIDEO_KNOWLEDGE = "/assets/huhutalk/ask_ai/settings-video.json";
    private static final String ZH = "zh_cn";
    private static final String EN = "en_us";

    @Test
    public void chineseLabelsAndCheckedAliasesMatchOnlyTheirOwnSetting() {
        assertMatchedOnly("消息动画是什么", ZH, "消息动画", "布尔（开启/关闭）");
        assertMatchedOnly("每字耗时怎么调", ZH, "每次耗时", "50–3000ms");
        assertMatchedOnly("单句上限在哪", ZH, "单句上限", "100–10000ms");
        assertMatchedOnly("切屏动画关掉会怎样", ZH, "切屏动画", "布尔（开启/关闭）");

        // 核对过的同义问法：只触发对应字段。
        assertMatchedOnly("打字动画太慢了", ZH, "消息动画", "布尔（开启/关闭）");
        assertMatchedOnly("打字速度能改吗", ZH, "每次耗时", "50–3000ms");
        assertMatchedOnly("过渡动画在哪设置", ZH, "切屏动画", "布尔（开启/关闭）");
    }

    @Test
    public void englishLabelsAndAliasesMatchOnlyTheirOwnSetting() {
        assertMatchedOnly("message animation is off", EN, "Message Animation", "boolean (on/off)");
        assertMatchedOnly("per character delay", EN, "Per character", "50–3000 ms");
        assertMatchedOnly("what is max sentence", EN, "Max sentence", "100–10000 ms");
        assertMatchedOnly("screen transition disabled", EN, "Screen Animation", "boolean (on/off)");
        assertMatchedOnly("typing animation please", EN, "Message Animation", "boolean (on/off)");
        assertMatchedOnly("character delay?", EN, "Per character", "50–3000 ms");
    }

    @Test
    public void adjacentFieldsAreNeverAnsweredWithAnotherSettingsFacts() {
        List<AskAiClient.Source> charTyping = AskAiSettingKnowledge.sourcesFor("每字耗时", ZH);
        assertEquals("只命中当前字段", 1, charTyping.size());
        assertFalse("不得把单句上限的值域当答案", joined(charTyping).contains("100–10000ms"));
        assertFalse("不得把消息动画的生效说明当答案", joined(charTyping).contains("MessageSplitter"));

        List<AskAiClient.Source> maxTyping = AskAiSettingKnowledge.sourcesFor("单句上限", ZH);
        assertEquals("只命中当前字段", 1, maxTyping.size());
        assertFalse("不得把每字耗时的值域当答案", joined(maxTyping).contains("50–3000ms"));

        List<AskAiClient.Source> uiAnimation = AskAiSettingKnowledge.sourcesFor("屏幕动画", ZH);
        assertTrue("未核对的泛称不应触发", uiAnimation.isEmpty());
    }

    @Test
    public void unsupportedClientLanguageFallsBackToEnglishFacts() {
        assertEquals("未随包语言回退英文", "en_us",
                com.huhutalk.phone.pages.ManualTextSource.shippedLocale("fr_fr"));

        List<AskAiClient.Source> sources = AskAiSettingKnowledge.sourcesFor("max sentence", "fr_fr");
        assertEquals("匹配仍按随包标签生效", 1, sources.size());
        assertTrue("来源标题使用英文路径与设置名",
                sources.getFirst().title().contains("Max sentence (ms)"));
        assertTrue("正文必须回退英文", sources.getFirst().body().startsWith("Meaning: "));

        // 中文问题在未随包语言下也命中，但事实回退英文。
        List<AskAiClient.Source> chineseQuestion = AskAiSettingKnowledge.sourcesFor("单句上限", "fr_fr");
        assertEquals(1, chineseQuestion.size());
        assertTrue(chineseQuestion.getFirst().body().contains("Default: 2400 ms"));
    }

    @Test
    public void unrelatedAndBroadQuestionsSendNoSettingRecords() {
        assertTrue("无关问题不得发送设置记录",
                AskAiSettingKnowledge.sourcesFor("怎么开视频通话", ZH).isEmpty());
        assertTrue("无关问题不得发送设置记录",
                AskAiSettingKnowledge.sourcesFor("给我讲个故事", ZH).isEmpty());
        assertTrue("泛词不得触发设置记录",
                AskAiSettingKnowledge.sourcesFor("动画", ZH).isEmpty());
        assertTrue("英文泛词不得触发设置记录",
                AskAiSettingKnowledge.sourcesFor("animation", EN).isEmpty());
    }

    @Test
    public void atMostTwoCompleteRecordsAndCumulativeBodyCap() {
        JsonObject knowledge = knowledge();
        Map<String, String> effects = zhEffects(knowledge);
        List<AskAiClient.Source> sources = AskAiSettingKnowledge.sourcesFor(
                "消息动画 每次耗时 单句上限 切屏动画", ZH);

        assertEquals("每次最多两条完整记录", AskAiSettingKnowledge.MAX_SETTING_SOURCES, sources.size());
        int total = 0;
        for (AskAiClient.Source source : sources) {
            total += source.body().length();
            assertTrue("每条必须含完整字段",
                    source.body().startsWith("含义：") && source.body().contains("值域：")
                            && source.body().contains("默认：") && source.body().contains("默认条件：")
                            && source.body().contains("前置：") && source.body().contains("保存：")
                            && source.body().contains("生效："));
            assertTrue("生效说明必须整段出现，不能被截断",
                    effects.values().stream().anyMatch(effect -> source.body().endsWith("生效：" + effect)));
        }
        assertTrue("累计正文字符必须受限", total <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
    }

    @Test
    public void recordThatDoesNotFitIsSkippedInsteadOfTruncated() {
        String oversized = "长".repeat(AskAiSettingKnowledge.MAX_TOTAL_CHARS);
        AskAiSettingKnowledge.Entry tooLong = entry("long.one", "长记录甲", oversized);
        AskAiSettingKnowledge.Entry shortOne = entry("short.two", "短记录乙", "末尾生效标记");

        List<AskAiClient.Source> sources = AskAiSettingKnowledge.sourcesFor(
                "长记录甲 短记录乙", ZH, List.of(tooLong, shortOne));

        assertEquals("放不下的记录整条跳过，后面的记录仍可入选", 1, sources.size());
        assertTrue("来源必须是短记录", sources.getFirst().title().endsWith("短记录乙"));
        assertTrue("生效说明必须完整", sources.getFirst().body().endsWith("生效：末尾生效标记"));
        assertFalse("超长记录内容不得被截断进入请求", joined(sources).contains("长记录甲"));
    }

    @Test
    public void matchedFactsReachTheRealRequestAfterHelpAndBeforeCurrentSettings() {
        List<AskAiClient.Source> sources = new ArrayList<>(
                AskAiSettingKnowledge.sourcesFor("消息动画", ZH));
        sources.add(new AskAiClient.Source("当前设置", "免打扰：关闭"));

        var request = AskAiClient.requestBodyWithHistory(
                "消息动画", List.of(), sources, "1.2.3", ZH, true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();

        assertTrue("来源必须带界面路径与设置名",
                system.contains("手机 → 我的资料 → 设置按钮 → 设置抽屉 → 动画 → 消息动画"));
        assertTrue("完整公开事实必须进入请求", system.contains("生效："));
        assertTrue("当前设置快照仍排在最后", system.indexOf("免打扰：关闭") > system.indexOf("生效："));
        assertFalse("不得发送原始 JSON 或内部标识", system.contains("schemaVersion")
                || system.contains("inventory_only") || system.contains("settings.animation."));
        assertFalse("不得发送源码路径或注释", system.contains("src/main/java"));
        assertFalse("不得发送资源文件名", system.contains("settings-animation.json"));
    }

    @Test
    public void unrelatedQuestionKeepsSettingsFactsOutOfTheRealRequest() {
        List<AskAiClient.Source> sources =
                new ArrayList<>(AskAiSettingKnowledge.sourcesFor("怎么开视频通话", ZH));
        assertEquals("无关问题不发送设置记录", 0, sources.size());

        var request = AskAiClient.requestBodyWithHistory(
                "怎么开视频通话", List.of(), sources, "1.2.3", ZH, true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();
        assertFalse("无关请求不得包含设置字段标题", system.contains("值域："));
        assertFalse("无关请求不得包含设置生效说明", system.contains("生效："));
    }

    @Test
    public void everyRecordShipsCompleteMeaningAndDefaultRuleInBothLanguages() {
        List<AskAiSettingKnowledge.Entry> entries = AskAiSettingKnowledge.parse(knowledge());
        assertEquals("四个动画设置都应从随包资源解析", 4, entries.size());
        for (AskAiSettingKnowledge.Entry entry : entries) {
            for (String locale : List.of(ZH, EN)) {
                AskAiSettingKnowledge.Localized localized = entry.localized(locale);
                assertNotNull("每条记录必须有两种语言", localized);
                List<AskAiClient.Source> sources = AskAiSettingKnowledge.sourcesFor(
                        localized.label(), locale, entries);
                assertEquals("单条记录在 " + locale + " 下应可独立发送: " + entry.id(),
                        1, sources.size());

                String body = sources.getFirst().body();
                assertTrue("必须携带已审核的含义: " + entry.id() + "/" + locale,
                        body.contains(localized.meaning()));
                assertTrue("必须携带默认条件（新安装与旧配置缺字段）: " + entry.id() + "/" + locale,
                        body.contains(localized.defaultBehavior()));
                assertTrue("必须携带前置说明: " + entry.id() + "/" + locale,
                        body.contains(localized.requirements()));
                assertTrue("必须携带保存说明: " + entry.id() + "/" + locale,
                        body.contains(localized.save()));
                String effectLabel = ZH.equals(locale) ? "生效：" : "Effect: ";
                assertTrue("生效说明必须完整收尾: " + entry.id() + "/" + locale,
                        body.endsWith(effectLabel + localized.effect()));
                assertTrue("单条完整记录必须落在累计正文预算内: " + entry.id() + "/" + locale,
                        body.length() <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
            }
        }
    }

    @Test
    public void realRequestsCarryDefaultRulesAndPlaybackConditionsInBothLanguages() {
        assertRequestCarries("消息动画", ZH, "含义：", "默认条件：",
                "无设置文件时为进程初始值「开启」",
                "旧配置缺少 messageAnimation 字段时 Gson 读成 false",
                "实际表现为关闭",
                "这条默认规则不代表读取了玩家当前设置",
                "私聊正常回复拆成多段，或只有一段但附有待显示表情",
                "群聊只在实时新消息尾部",
                "C2SPhoneTypingDonePacket",
                "约 30 秒");
        assertRequestCarries("message animation", EN, "Meaning: ", "Default rule:",
                "Without a settings file the process initial value is on",
                "old config lacking messageAnimation is read by Gson as false",
                "actually behaves as off",
                "This default rule does not read the player's current setting",
                "one segment with a pending emote",
                "live new-message tail",
                "C2SPhoneTypingDonePacket",
                "about 30 seconds");

        assertRequestCarries("每字耗时", ZH,
                "大于 0 的 charTypingMs", "缺失或非正数时保留当前值");
        assertRequestCarries("per character delay", EN,
                "supplies charTypingMs when greater than zero",
                "when missing or non-positive the current value is kept");

        assertRequestCarries("切屏动画", ZH,
                "旧配置缺少 uiAnimation 字段时 Gson 读成 false", "实际表现为关闭");
        assertRequestCarries("screen animation", EN,
                "old config lacking uiAnimation is read by Gson as false",
                "actually behaves as off");
    }

    @Test
    public void videoLabelsMatchOnlyTheirOwnControlAndBothFieldsResolveIndependently() {
        assertMatchedOnly("视频帧率", ZH, "视频帧率", "不限 / 60 / 30 / 15 FPS");
        assertMatchedOnly("群视频帧率", ZH, "群视频帧率", "不限 / 60 / 30 / 15 FPS");
        assertMatchedOnly("群视频默认使用我的游戏视角", ZH,
                "群视频默认使用我的游戏视角", "布尔（开启/关闭）");

        assertMatchedOnly("video frame rate", EN, "Video frame rate",
                "unlimited / 60 / 30 / 15 FPS");
        // 英文群标签含私聊标签的短串，问群字段时不得把私聊记录一起发出去。
        assertMatchedOnly("group video frame rate", EN, "Group video frame rate",
                "unlimited / 60 / 30 / 15 FPS");
        assertMatchedOnly("group video defaults to my game view", EN,
                "Group video defaults to my game view", "boolean (on/off)");

        // 明确同问两个字段时，两个独立控件都能命中，而不是被短串规则合并。
        List<AskAiClient.Source> both = AskAiSettingKnowledge.sourcesFor("视频帧率 群视频帧率", ZH);
        assertEquals("同问两个帧率字段应得到两条独立记录", 2, both.size());
        String titles = both.get(0).title() + "\n" + both.get(1).title();
        assertTrue("必须独立保留私聊帧率: " + titles,
                titles.contains("→ 视频帧率"));
        assertTrue("必须独立保留群帧率: " + titles,
                titles.contains("→ 群视频帧率"));
        assertFalse("两条记录不得是同一控件", both.get(0).title().equals(both.get(1).title()));

        // 英文标签同样按“仅问群字段只命中群、同问两个字段各自保留”解析；
        // 这里用随包真实记录与完整正文，不换用短合成正文来回避 1600 字符预算。
        List<AskAiSettingKnowledge.Entry> videoEntries =
                AskAiSettingKnowledge.parse(videoKnowledge());
        List<AskAiClient.Source> bothEnglish = AskAiSettingKnowledge.sourcesFor(
                "video frame rate group video frame rate", EN, videoEntries);
        assertEquals("英文同问两个帧率字段应各自命中", 2, bothEnglish.size());
        assertFalse("英文两条记录不得是同一控件",
                bothEnglish.get(0).title().equals(bothEnglish.get(1).title()));
        int totalEnglish = 0;
        for (AskAiClient.Source source : bothEnglish) {
            totalEnglish += source.body().length();
        }
        assertTrue("英文双字段真实正文必须落在累计预算内",
                totalEnglish <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
    }

    @Test
    public void repeatedGroupMentionNeverBringsThePrivateRecord() {
        List<AskAiClient.Source> zh = AskAiSettingKnowledge.sourcesFor(
                "群视频帧率 群视频帧率", ZH);
        assertEquals("中文重复提及群帧率只保留群记录", 1, zh.size());
        assertTrue("必须是群帧率记录: " + zh.getFirst().title(),
                zh.getFirst().title().contains("设置抽屉 → 群视频 → 群视频帧率"));
        assertFalse("中文重复群帧率不得附带私聊记录: " + zh.getFirst().title(),
                zh.getFirst().title().contains("设置抽屉 → 消息 → 视频帧率"));

        List<AskAiClient.Source> en = AskAiSettingKnowledge.sourcesFor(
                "Group video frame rate Group video frame rate", EN);
        assertEquals("英文重复提及群帧率只保留群记录", 1, en.size());
        assertTrue("必须是群帧率记录: " + en.getFirst().title(),
                en.getFirst().title().contains("Group video → Group video frame rate"));
        assertFalse("英文重复群帧率不得附带私聊记录: " + en.getFirst().title(),
                en.getFirst().title().contains("Messages → Video frame rate"));
    }

    @Test
    public void mixedAliasesOfTheSameGroupFieldCoverEveryOwnMentionInBothOrders() {
        assertOnlyGroupFps("Group chat video frame rate and group video frame rate", EN,
                "Group video frame rate", "Messages → Video frame rate", "maid preview");
        assertOnlyGroupFps("Group video frame rate and Group chat video frame rate", EN,
                "Group video frame rate", "Messages → Video frame rate", "maid preview");
        assertOnlyGroupFps("群聊视频帧率和群视频帧率", ZH,
                "群视频帧率", "消息 → 视频帧率", "私聊女仆预览");
        assertOnlyGroupFps("群视频帧率和群聊视频帧率", ZH,
                "群视频帧率", "消息 → 视频帧率", "私聊女仆预览");
    }

    @Test
    public void independentPrivateMentionNextToGroupAliasesIsStillKept() {
        List<AskAiClient.Source> both = AskAiSettingKnowledge.sourcesFor(
                "Group chat video frame rate and private video frame rate", EN);
        assertEquals("群别名与私聊独立提及应各自保留", 2, both.size());
        String titles = both.get(0).title() + "\n" + both.get(1).title();
        assertTrue("必须保留群帧率: " + titles, titles.contains("Group video frame rate"));
        assertTrue("必须保留私聊帧率独立出现: " + titles,
                titles.contains("Messages → Video frame rate"));
    }

    @Test
    public void bothRealFpsRecordsFitTogetherAndReachTheRealRequest() {
        assertBothRealFpsRecordsFit("视频帧率 群视频帧率", ZH,
                "→ 视频帧率 /", "→ 群视频帧率 /",
                "sendFps(0)", "私聊女仆预览", "群女仆镜头抓取");
        assertBothRealFpsRecordsFit("video frame rate group video frame rate", EN,
                "Messages → Video frame rate /", "Group video → Group video frame rate /",
                "sendFps(0)", "maid preview", "group maid camera capture");
    }

    @Test
    public void videoRecordsShipCompleteBilingualFactsAndDefaults() {
        List<AskAiSettingKnowledge.Entry> entries = AskAiSettingKnowledge.parse(videoKnowledge());
        assertEquals("三个视频控件都应从随包资源解析", 3, entries.size());
        for (AskAiSettingKnowledge.Entry entry : entries) {
            for (String locale : List.of(ZH, EN)) {
                AskAiSettingKnowledge.Localized localized = entry.localized(locale);
                assertNotNull("每条视频记录必须有两种语言", localized);
                List<AskAiClient.Source> sources = AskAiSettingKnowledge.sourcesFor(
                        localized.label(), locale, entries);
                assertEquals("单条视频记录在 " + locale + " 下应可独立发送: " + entry.id(),
                        1, sources.size());

                String body = sources.getFirst().body();
                assertTrue("必须携带已审核的含义: " + entry.id() + "/" + locale,
                        body.contains(localized.meaning()));
                assertTrue("必须携带默认条件: " + entry.id() + "/" + locale,
                        body.contains(localized.defaultBehavior()));
                assertTrue("必须携带前置说明: " + entry.id() + "/" + locale,
                        body.contains(localized.requirements()));
                assertTrue("必须携带保存说明: " + entry.id() + "/" + locale,
                        body.contains(localized.save()));
                String effectLabel = ZH.equals(locale) ? "生效：" : "Effect: ";
                assertTrue("生效说明必须完整收尾: " + entry.id() + "/" + locale,
                        body.endsWith(effectLabel + localized.effect()));
                assertTrue("单条完整记录必须落在累计正文预算内: " + entry.id() + "/" + locale,
                        body.length() <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
            }
        }
    }

    @Test
    public void videoFactsReachTheRealRequestInBothLanguages() {
        assertRequestCarries("视频帧率", ZH,
                "默认条件：", "无设置文件时为进程初始值 15 FPS",
                "已有 JSON 读取 videoCallFps", "回退 15",
                "sendFps(0)", "60 FPS",
                "本地接收刷新与私聊女仆预览没有该应用档位上限",
                "可用帧和实际运行条件", "不承诺对端实际帧率");
        assertRequestCarries("video frame rate", EN,
                "Default rule:", "No settings file: 15 FPS",
                "videoCallFps", "falls back to 15",
                "sendFps(0)", "60 FPS",
                "no app cap at 0", "available frames and runtime",
                "not the sender's rate");

        assertRequestCarries("群视频帧率", ZH,
                "旧配置缺少 groupVideoCallFps 字段时继承已读出的私聊 videoCallFps",
                "字段存在但值非法时回退 15", "群女仆镜头抓取",
                "sendFps(0)", "群成员视频的本地接收刷新");
        assertRequestCarries("group video frame rate", EN,
                "old config lacking groupVideoCallFps inherits the private rate just read",
                "invalid present value falls back to 15",
                "group maid camera capture", "no app cap at 0");

        assertRequestCarries("群视频默认使用我的游戏视角", ZH,
                "无设置文件时为进程初始值「关闭」", "旧配置缺少 groupVideoDefaultRear 字段时也按关闭处理",
                "新的活动群视频 UUID 初始化本机视角", "通话中手动翻转只改本机",
                "同一通话 UUID 不会因刷新被强制重置");
        assertRequestCarries("group video defaults to my game view", EN,
                "Without a settings file the process initial value is off",
                "old config lacking groupVideoDefaultRear is also treated as off",
                "new active group-call UUID initializes your local facing",
                "manual flip during the call changes only your client",
                "not force-reset for the same call UUID");
    }

    // ==================== 辅助 ====================

    private static void assertMatchedOnly(String question, String language,
                                          String titleFragment, String bodyFragment) {
        List<AskAiClient.Source> sources = AskAiSettingKnowledge.sourcesFor(question, language);
        assertEquals("问题应命中且只命中一条设置: " + question, 1, sources.size());
        assertTrue("来源标题必须带设置名: " + question,
                sources.getFirst().title().contains(titleFragment));
        assertTrue("正文必须带该字段的值域事实: " + question,
                sources.getFirst().body().contains(bodyFragment));
        assertTrue("来源标题必须带界面路径: " + question,
                sources.getFirst().title().contains(" → "));
    }

    /**
     * 从真实随包资源匹配后走实际请求组装路径，核对序列化后的系统消息包含这些公开事实。
     */
    private static void assertRequestCarries(String question, String language, String... fragments) {
        List<AskAiClient.Source> sources =
                new ArrayList<>(AskAiSettingKnowledge.sourcesFor(question, language));
        assertFalse("问题应命中真实设置记录: " + question, sources.isEmpty());
        for (AskAiClient.Source source : sources) {
            assertTrue("单条记录不得超出正文预算: " + source.title(),
                    source.body().length() <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);
        }

        var request = AskAiClient.requestBodyWithHistory(
                question, List.of(), sources, "1.2.3", language, true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();
        for (String fragment : fragments) {
            assertTrue("请求 JSON 必须包含已审核事实: " + fragment + "（问题：" + question + "）",
                    system.contains(fragment));
        }
    }

    /**
     * 同一群帧率字段的多种中英说法只得到一条群记录；序列化后的请求 JSON 也不得带私聊事实。
     */
    private static void assertOnlyGroupFps(String question, String language,
                                           String groupTitle, String privateTitle,
                                           String privateFact) {
        List<AskAiClient.Source> sources = AskAiSettingKnowledge.sourcesFor(question, language);
        assertEquals("同一群字段的多种说法只应得到一条记录: " + question, 1, sources.size());
        assertTrue("必须是群帧率记录: " + sources.getFirst().title(),
                sources.getFirst().title().contains(groupTitle));
        assertFalse("不得附带私聊帧率记录: " + sources.getFirst().title(),
                sources.getFirst().title().contains(privateTitle));
        assertFalse("正文不得出现私聊帧率事实: " + question,
                sources.getFirst().body().contains(privateFact));

        var request = AskAiClient.requestBodyWithHistory(
                question, List.of(), new ArrayList<>(sources), "1.2.3", language, true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();
        assertTrue("请求 JSON 必须带群帧率来源", system.contains(groupTitle));
        assertFalse("请求 JSON 不得出现私聊帧率来源", system.contains(privateTitle));
        assertFalse("请求 JSON 不得出现私聊帧率事实", system.contains(privateFact));
    }

    /**
     * 用真实随包中英文资料同问两个帧率字段，核对两条完整来源、累计预算和实际请求 JSON，
     * 不使用短合成正文代替真实资源。
     */
    private static void assertBothRealFpsRecordsFit(String question, String language,
                                                    String privateTitle, String groupTitle,
                                                    String sendFact, String privateReceiveFact,
                                                    String groupReceiveFact) {
        List<AskAiClient.Source> sources = AskAiSettingKnowledge.sourcesFor(question, language);
        assertEquals("真实资源同问两个帧率字段应得到两条完整来源: " + question,
                2, sources.size());
        int total = 0;
        StringBuilder titles = new StringBuilder();
        for (AskAiClient.Source source : sources) {
            total += source.body().length();
            titles.append(source.title()).append('\n');
            assertTrue("每条都必须携带含义: " + source.title(),
                    source.body().startsWith("含义：") || source.body().startsWith("Meaning: "));
            assertTrue("每条都必须携带值域: " + source.title(),
                    source.body().contains("值域：") || source.body().contains("Value range: "));
            assertTrue("每条都必须携带默认条件: " + source.title(),
                    source.body().contains("默认条件：") || source.body().contains("Default rule: "));
            assertTrue("每条都必须携带前置: " + source.title(),
                    source.body().contains("前置：") || source.body().contains("Requires: "));
            assertTrue("每条都必须携带保存: " + source.title(),
                    source.body().contains("保存：") || source.body().contains("Save: "));
            assertTrue("每条都必须携带完整生效说明: " + source.title(),
                    source.body().contains("生效：") || source.body().contains("Effect: "));
            assertTrue("不限档发送侧抓取事实: " + source.title(),
                    source.body().contains(sendFact));
        }
        assertTrue("必须保留私聊帧率独立来源: " + titles,
                titles.toString().contains(privateTitle));
        assertTrue("必须保留群帧率独立来源: " + titles,
                titles.toString().contains(groupTitle));
        assertTrue("累计正文字符必须保持既有上限",
                total <= AskAiSettingKnowledge.MAX_TOTAL_CHARS);

        String joined = joined(sources);
        assertTrue("私聊接收刷新说明必须存在", joined.contains(privateReceiveFact));
        assertTrue("群接收刷新说明必须存在", joined.contains(groupReceiveFact));

        var request = AskAiClient.requestBodyWithHistory(
                question, List.of(), sources, "1.2.3", language, true, "");
        String system = request.getAsJsonArray("messages").get(0).getAsJsonObject()
                .get("content").getAsString();
        assertTrue("请求 JSON 同时包含两条完整来源",
                system.contains(privateTitle) && system.contains(groupTitle));
        assertTrue("请求 JSON 保留发送侧 60 FPS 事实", system.contains(sendFact));
        assertTrue("请求 JSON 同时保留两种接收刷新说明",
                system.contains(privateReceiveFact) && system.contains(groupReceiveFact));
    }

    private static AskAiSettingKnowledge.Entry entry(String id, String label, String effect) {
        var zh = new AskAiSettingKnowledge.Localized(label, "路径/" + label,
                "布尔（开启/关闭）", "开启", "含义说明", "前置说明", "保存说明", "默认条件说明", effect);
        var en = new AskAiSettingKnowledge.Localized(label, "Path/" + label,
                "boolean (on/off)", "on", "meaning", "requires", "save", "default rule", effect);
        Map<String, AskAiSettingKnowledge.Localized> localized = new LinkedHashMap<>();
        localized.put(ZH, zh);
        localized.put(EN, en);
        return new AskAiSettingKnowledge.Entry(id, localized, List.of(label));
    }

    private static Map<String, String> zhEffects(JsonObject knowledge) {
        Map<String, String> effects = new LinkedHashMap<>();
        for (var element : knowledge.getAsJsonArray("records")) {
            JsonObject record = element.getAsJsonObject();
            effects.put(record.get("id").getAsString(),
                    record.getAsJsonObject("effect").get("zh_cn").getAsString());
        }
        return effects;
    }

    private static String joined(List<AskAiClient.Source> sources) {
        StringBuilder joined = new StringBuilder();
        for (AskAiClient.Source source : sources) {
            joined.append(source.title()).append('\n').append(source.body()).append('\n');
        }
        return joined.toString();
    }

    private static JsonObject knowledge() {
        return knowledge(KNOWLEDGE);
    }

    private static JsonObject videoKnowledge() {
        return knowledge(VIDEO_KNOWLEDGE);
    }

    private static JsonObject knowledge(String resource) {
        InputStream in = AskAiSettingKnowledgeTest.class.getResourceAsStream(resource);
        assertNotNull("缺少随包设置知识资源", in);
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (java.io.IOException failure) {
            throw new AssertionError("读取设置知识资源失败", failure);
        }
    }
}
