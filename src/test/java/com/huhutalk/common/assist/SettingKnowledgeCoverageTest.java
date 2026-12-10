package com.huhutalk.common.assist;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 随包动画设置知识的覆盖测试（无游戏、无网络、无模型请求）。
 *
 * <h2>证据来源</h2>
 * 直接读取 jar 内 {@code assets/huhutalk/ask_ai/settings-animation.json} 当外部真值，再与随包
 * {@code zh_cn.json / en_us.json} 的现有标签键交叉核对；数值档位和默认值同时对照
 * {@code SettingsPage.CHAR_TYPING_STEPS / MAX_TYPING_STEPS} 的已核对事实。若只比较知识与自身，
 * 同一处错误会在两边一致地出现而测不出来。
 *
 * <h2>无游戏能测 / 只能实机验证</h2>
 * 无游戏可测：四条稳定 ID、覆盖边界声明、双语说明非空且确实翻译、标签键在两种语言里存在且
 * 步进器标签各有一个 {@code %s} 占位符、数值档位/默认值/设置下限、源码引用格式与去重。
 * 只能实机验证：设置抽屉的实际入口与滚动位置、拨动开关/点步进器后 Next 帧的显示、写盘失败时
 * 的日志行为，以及聊天与界面动画在真实分辨率下的观感。
 */
public class SettingKnowledgeCoverageTest {

    private static final String KNOWLEDGE = "/assets/huhutalk/ask_ai/settings-animation.json";
    private static final String ZH_CN = "/assets/huhutalk/lang/zh_cn.json";
    private static final String EN_US = "/assets/huhutalk/lang/en_us.json";
    private static final String SECTION_KEY = "gui.huhutalk.phone_settings.section.animation";

    /** 已核对的四项：稳定状态 ID → 现有界面标签键（顺序即验收顺序）。 */
    private static final Map<String, String> EXPECTED_LABELS = new LinkedHashMap<>();

    static {
        EXPECTED_LABELS.put("settings.animation.message_animation",
                "gui.huhutalk.phone_settings.row.message_anim");
        EXPECTED_LABELS.put("settings.animation.char_typing",
                "gui.huhutalk.phone_settings.row.char_typing");
        EXPECTED_LABELS.put("settings.animation.max_typing",
                "gui.huhutalk.phone_settings.row.max_typing");
        EXPECTED_LABELS.put("settings.animation.ui_animation",
                "gui.huhutalk.phone_settings.row.ui_anim");
    }

    /** 每项知识必须能定位到的源码锚点（文件#符号）。 */
    private static final Map<String, Set<String>> EXPECTED_SOURCES = Map.of(
            "settings.animation.message_animation", Set.of(
                    "src/main/java/com/huhutalk/phone/pages/SettingsPage.java#buildSections",
                    "src/main/java/com/huhutalk/phone/pages/SettingsPage.java#buildWidgets",
                    "src/main/java/com/huhutalk/client/settings/HuhuTalkClientSettings.java#setMessageAnimation",
                    "src/main/java/com/huhutalk/client/settings/HuhuTalkClientSettings.java#load",
                    "src/main/java/com/huhutalk/phone/pages/ChatPage.java#messageSegments",
                    "src/main/java/com/huhutalk/phone/pages/ChatPage.java#onReceiveMessage",
                    "src/main/java/com/huhutalk/phone/pages/ChatPage.java#advanceSplitting",
                    "src/main/java/com/huhutalk/phone/pages/ChatPage.java#notifySplitDone",
                    "src/main/java/com/huhutalk/phone/pages/GroupChatPage.java#mergeMessages",
                    "src/main/java/com/huhutalk/network/C2SPhoneTypingDonePacket.java#handle"),
            "settings.animation.char_typing", Set.of(
                    "src/main/java/com/huhutalk/phone/pages/SettingsPage.java#CHAR_TYPING_STEPS",
                    "src/main/java/com/huhutalk/phone/pages/SettingsPage.java#buildSections",
                    "src/main/java/com/huhutalk/client/settings/HuhuTalkClientSettings.java#setCharTypingMs",
                    "src/main/java/com/huhutalk/client/settings/HuhuTalkClientSettings.java#load",
                    "src/main/java/com/huhutalk/phone/pages/ChatPage.java#typingMillis",
                    "src/main/java/com/huhutalk/phone/pages/ChatPage.java#typingSchedule"),
            "settings.animation.max_typing", Set.of(
                    "src/main/java/com/huhutalk/phone/pages/SettingsPage.java#MAX_TYPING_STEPS",
                    "src/main/java/com/huhutalk/phone/pages/SettingsPage.java#buildSections",
                    "src/main/java/com/huhutalk/client/settings/HuhuTalkClientSettings.java#setMaxTypingMs",
                    "src/main/java/com/huhutalk/client/settings/HuhuTalkClientSettings.java#load",
                    "src/main/java/com/huhutalk/phone/pages/ChatPage.java#typingMillis",
                    "src/main/java/com/huhutalk/phone/pages/GroupChatPage.java#mergeMessages"),
            "settings.animation.ui_animation", Set.of(
                    "src/main/java/com/huhutalk/phone/pages/SettingsPage.java#buildSections",
                    "src/main/java/com/huhutalk/phone/pages/SettingsPage.java#buildWidgets",
                    "src/main/java/com/huhutalk/client/settings/HuhuTalkClientSettings.java#setUiAnimation",
                    "src/main/java/com/huhutalk/client/settings/HuhuTalkClientSettings.java#load",
                    "src/main/java/com/huhutalk/phone/PhoneOverlay.java#uiAnimEnabled",
                    "src/main/java/com/huhutalk/api/phone/ui/PhoneDropdownAnimation.java#animationsEnabled"));

    @Test
    public void scopeDeclaresOnlySettingsAnimationGroupAndStaysOutOfTheRuntime() {
        JsonObject root = knowledge();
        assertEquals("知识数据格式版本", 1, root.get("schemaVersion").getAsInt());

        JsonObject scope = object(root, "scope");
        assertEquals("settings.animation", string(scope, "id"));
        assertEquals("本卡已把静态设置知识接入问问 AI 本地匹配", "shipped_local_match",
                string(scope, "status"));
        assertEquals(SECTION_KEY, string(scope, "sectionKey"));
        assertBilingual(scope, "sectionTitle");
        assertBilingual(scope, "entryPath");
        assertBilingual(scope, "boundary");

        JsonObject zh = lang(ZH_CN);
        JsonObject en = lang(EN_US);
        assertEquals("分组标题必须与现有中文语言资源一致",
                langValue(zh, SECTION_KEY), text(scope.getAsJsonObject("sectionTitle"), "zh_cn"));
        assertEquals("分组标题必须与现有英文语言资源一致",
                langValue(en, SECTION_KEY), text(scope.getAsJsonObject("sectionTitle"), "en_us"));

        String zhBoundary = text(scope.getAsJsonObject("boundary"), "zh_cn");
        String enBoundary = text(scope.getAsJsonObject("boundary"), "en_us");
        assertTrue("中文边界必须说明只覆盖本分组: " + zhBoundary, zhBoundary.contains("其他分组"));
        assertTrue("中文边界必须说明参与本地匹配: " + zhBoundary, zhBoundary.contains("本地匹配"));
        assertTrue("中文边界必须说明不读取配置状态: " + zhBoundary, zhBoundary.contains("不读取"));
        assertTrue("英文边界必须说明只覆盖本分组: " + enBoundary, enBoundary.contains("Other groups"));
        assertTrue("英文边界必须说明参与本地匹配: " + enBoundary, enBoundary.contains("local matching"));
        assertTrue("英文边界必须说明不读取配置状态: " + enBoundary, enBoundary.contains("no in-game configuration"));

        List<JsonObject> records = records(root);
        assertEquals("资源只允许四条已核对记录", EXPECTED_LABELS.size(), records.size());
        System.out.println("[SettingKnowledge] 覆盖 " + records.size() + " 条动画设置记录，边界="
                + string(scope, "id"));
    }

    @Test
    public void recordsUseStableIdsAndExistingBilingualLabels() {
        JsonObject zh = lang(ZH_CN);
        JsonObject en = lang(EN_US);
        List<JsonObject> records = records(knowledge());

        Set<String> ids = new LinkedHashSet<>();
        for (JsonObject record : records) {
            String id = string(record, "id");
            assertTrue("记录 ID 重复或未登记: " + id, ids.add(id));
            assertTrue("记录 ID 不在已核对清单里: " + id, EXPECTED_LABELS.containsKey(id));
            assertEquals("标签键必须沿用现有界面资源: " + id,
                    EXPECTED_LABELS.get(id), string(record, "labelKey"));
            assertEquals("每条记录的所属分组必须是动画分组: " + id,
                    SECTION_KEY, string(record, "sectionKey"));

            String labelKey = string(record, "labelKey");
            String zhLabel = langValue(zh, labelKey);
            String enLabel = langValue(en, labelKey);
            assertFalse("中文标签不能为空: " + labelKey, zhLabel.isBlank());
            assertFalse("英文标签不能为空: " + labelKey, enLabel.isBlank());

            String control = string(record, "control");
            int expectedPlaceholders = switch (control) {
                case "stepper" -> 1;
                case "switch" -> 0;
                default -> throw new AssertionError("未知控件类型: " + control + " (" + id + ")");
            };
            assertEquals("中文标签占位符数量与控件不符: " + labelKey,
                    expectedPlaceholders, countPlaceholders(zhLabel));
            assertEquals("英文标签占位符数量与控件不符: " + labelKey,
                    expectedPlaceholders, countPlaceholders(enLabel));
        }
        assertEquals("必须恰好覆盖四项已核对设置", EXPECTED_LABELS.keySet(), ids);
    }

    @Test
    public void everyRecordExplainsPathMeaningRequirementsSaveDefaultsAndEffectInBothLanguages() {
        for (JsonObject record : records(knowledge())) {
            String id = string(record, "id");
            for (String field : List.of("path", "meaning", "requirements", "save", "defaultBehavior", "effect")) {
                assertBilingual(record, field);
                JsonObject localized = record.getAsJsonObject(field);
                assertFalse(id + " 的 " + field + " 中文说明疑似空泛", text(localized, "zh_cn").isBlank());
                assertFalse(id + " 的 " + field + " 英文说明疑似空泛", text(localized, "en_us").isBlank());
            }
            assertTrue(id + " 必须声明值域", record.get("value") != null
                    && record.get("value").isJsonObject());
            assertFalse(id + " 必须声明控件类型", string(record, "control").isBlank());
        }
    }

    @Test
    public void numericTiersAndDefaultsMatchTheShippedSteppers() {
        JsonObject root = knowledge();

        // 每字耗时：50ms 起、50ms 一档、上限 3000ms，初始 500ms；setter 下限 50ms。
        assertMillisecondTier(byId(root, "settings.animation.char_typing"), 50, 3000, 50, 500, 50);
        // 单句上限：100ms 起、100ms 一档、上限 10000ms，初始 2400ms；setter 下限 100ms。
        assertMillisecondTier(byId(root, "settings.animation.max_typing"), 100, 10000, 100, 2400, 100);
        // 两个开关初始为开启，且只允许布尔值。
        assertSwitchTier(byId(root, "settings.animation.message_animation"), true);
        assertSwitchTier(byId(root, "settings.animation.ui_animation"), true);
    }

    @Test
    public void sourceReferencesAreUniqueAndLocatable() {
        for (JsonObject record : records(knowledge())) {
            String id = string(record, "id");
            JsonArray sources = record.getAsJsonArray("sources");
            assertNotNull(id + " 缺少源码引用", sources);
            assertFalse(id + " 的源码引用为空", sources.isEmpty());

            Set<String> actual = new TreeSet<>();
            for (JsonElement element : sources) {
                assertTrue(id + " 的源码引用必须是对象", element.isJsonObject());
                JsonObject source = element.getAsJsonObject();
                String file = string(source, "file");
                String symbol = string(source, "symbol");
                assertTrue(id + " 的源码文件路径不合法: " + file,
                        file.matches("src/main/java/.+\\.java"));
                assertTrue(id + " 的源码符号不合法: " + symbol,
                        symbol.matches("[A-Za-z_$][A-Za-z0-9_$]*"));
                assertTrue(id + " 的源码引用重复: " + file + "#" + symbol,
                        actual.add(file + "#" + symbol));
            }
            assertEquals(id + " 的源码锚点与已核对清单不符", EXPECTED_SOURCES.get(id), actual);
        }
    }

    // ==================== 辅助 ====================

    private static void assertMillisecondTier(JsonObject record, long min, long max, long step,
                                              long defaultValue, long setterFloor) {
        String id = string(record, "id");
        JsonObject value = object(record, "value");
        assertEquals(id + " 的值类型", "milliseconds", string(value, "type"));
        assertEquals(id + " 的最小档位", min, value.get("min").getAsLong());
        assertEquals(id + " 的最大档位", max, value.get("max").getAsLong());
        assertEquals(id + " 的档位步长", step, value.get("step").getAsLong());
        assertEquals(id + " 的默认值", defaultValue, value.get("default").getAsLong());
        assertEquals(id + " 的设置下限", setterFloor, value.get("setterFloor").getAsLong());

        assertTrue(id + " 的档位区间必须是正数", min > 0 && max > min && step > 0);
        assertEquals(id + " 的默认值必须落在档位网格上", 0, (defaultValue - min) % step);
        assertTrue(id + " 的默认值必须在 UI 值域内", defaultValue >= min && defaultValue <= max);
        assertEquals(id + " 的最大档位必须正好落在步长网格上", 0, (max - min) % step);
        assertTrue(id + " 的 setter 下限不能高于 UI 最小档位", setterFloor <= min);
    }

    private static void assertSwitchTier(JsonObject record, boolean defaultValue) {
        String id = string(record, "id");
        JsonObject value = object(record, "value");
        assertEquals(id + " 的值类型", "boolean", string(value, "type"));
        JsonArray allowed = value.getAsJsonArray("allowed");
        assertNotNull(id + " 缺少允许值", allowed);
        Set<Boolean> allowedValues = new LinkedHashSet<>();
        for (JsonElement element : allowed) {
            assertTrue(id + " 的允许值必须是布尔", element.isJsonPrimitive()
                    && element.getAsJsonPrimitive().isBoolean());
            allowedValues.add(element.getAsBoolean());
        }
        assertEquals(id + " 的布尔值域", Set.of(true, false), allowedValues);
        JsonElement fallback = value.get("default");
        assertNotNull(id + " 缺少默认值", fallback);
        assertTrue(id + " 的默认值必须是布尔", fallback.isJsonPrimitive()
                && fallback.getAsJsonPrimitive().isBoolean());
        assertEquals(id + " 的默认值", defaultValue, fallback.getAsBoolean());
        assertTrue(id + " 的默认值必须在值域内", allowedValues.contains(defaultValue));
    }

    private static void assertBilingual(JsonObject owner, String field) {
        JsonElement element = owner.get(field);
        assertNotNull("缺少双语字段: " + field, element);
        assertTrue("双语字段必须是对象: " + field, element.isJsonObject());
        JsonObject localized = element.getAsJsonObject();
        List<String> values = new ArrayList<>();
        for (String locale : List.of("zh_cn", "en_us")) {
            String value = text(localized, locale);
            assertFalse(field + " 的 " + locale + " 说明不能为空", value.isBlank());
            assertFalse(field + " 的 " + locale + " 说明不能仍是字段名", value.equals(field));
            values.add(value);
        }
        assertFalse("中英文说明必须真的翻译，不能逐字相同: " + field, values.get(0).equals(values.get(1)));
    }

    private static List<JsonObject> records(JsonObject root) {
        JsonArray array = root.getAsJsonArray("records");
        assertNotNull("知识资源缺少 records", array);
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement element : array) {
            assertTrue("records 里的每条记录必须是对象", element.isJsonObject());
            out.add(element.getAsJsonObject());
        }
        return List.copyOf(out);
    }

    private static JsonObject byId(JsonObject root, String id) {
        for (JsonObject record : records(root)) {
            if (id.equals(record.get("id").getAsString())) {
                return record;
            }
        }
        throw new AssertionError("缺少已核对的记录: " + id);
    }

    private static JsonObject knowledge() {
        return json(KNOWLEDGE);
    }

    private static JsonObject lang(String resource) {
        return json(resource);
    }

    private static JsonObject json(String resource) {
        InputStream in = SettingKnowledgeCoverageTest.class.getResourceAsStream(resource);
        assertNotNull("缺少随包资源: " + resource, in);
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            assertTrue("资源不是 JSON 对象: " + resource, parsed.isJsonObject());
            return parsed.getAsJsonObject();
        } catch (java.io.IOException e) {
            throw new AssertionError("读取随包资源失败: " + resource, e);
        }
    }

    private static JsonObject object(JsonObject owner, String field) {
        JsonElement element = owner.get(field);
        assertNotNull("缺少字段: " + field, element);
        assertTrue("字段必须是对象: " + field, element.isJsonObject());
        return element.getAsJsonObject();
    }

    private static String string(JsonObject owner, String field) {
        JsonElement element = owner.get(field);
        assertNotNull("缺少字段: " + field, element);
        assertTrue("字段必须是字符串: " + field, element.isJsonPrimitive());
        return element.getAsString();
    }

    private static String text(JsonObject localized, String locale) {
        JsonElement element = localized.get(locale);
        assertNotNull("缺少语言字段: " + locale, element);
        assertTrue("语言字段必须是字符串: " + locale, element.isJsonPrimitive());
        return element.getAsString();
    }

    private static String langValue(JsonObject lang, String key) {
        JsonElement element = lang.get(key);
        assertNotNull("语言资源缺少键: " + key, element);
        assertTrue("语言资源的键不是字符串: " + key, element.isJsonPrimitive());
        String value = element.getAsString();
        assertFalse("语言资源的键内容为空: " + key, value.isBlank());
        assertFalse("语言资源的键仍是原始键名: " + key, value.equals(key));
        return value;
    }

    private static int countPlaceholders(String text) {
        int count = 0;
        int index = text.indexOf("%s");
        while (index >= 0) {
            count++;
            index = text.indexOf("%s", index + 2);
        }
        return count;
    }
}
