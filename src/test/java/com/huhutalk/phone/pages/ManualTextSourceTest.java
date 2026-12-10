package com.huhutalk.phone.pages;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 内置手册文本读取入口的覆盖测试（无需启动客户端）。
 *
 * <h2>证据来源为什么是语言 JSON 而不是实现自己的另一个列表</h2>
 * 直接读随包 {@code zh_cn.json / en_us.json} 当外部真值，逐键核对
 * {@link ManualTextSource} 的静态定义、显示标题与完整正文；若只把 {@code sections()}
 * 和 {@code readAll()} 互相比对，同一处错误会在两边一致地出现而测不出来。
 *
 * <h2>无游戏能测 / 只能实机验证</h2>
 * 无游戏可测：两套语言资源里每个内置章节与小节的键、标题、非空完整正文；资源覆盖与重复来源；
 * 动态占位符的声明数量与 {@code %1$s...} 索引对应；{@code readAll(Translator)} 的顺序与来源标识。
 * 只能实机验证：{@link ManualTextSource#readAll()} 用 {@code I18n} 与
 * {@code ClientModEvents} 当前绑定解析真实客户端语言/按键；手册 UI 的章节顺序、配图与
 * 附属模组注册原文的显示。
 */
public class ManualTextSourceTest {

    private static final String ZH_CN = "/assets/huhutalk/lang/zh_cn.json";
    private static final String EN_US = "/assets/huhutalk/lang/en_us.json";
    private static final String ROOT_TITLE_KEY = "gui.huhutalk.manual.root_title";
    /** 动态按键占位符的声明数量：键 → 占位符个数（与 {@link ManualTextSource#keyArgs(String)} 对应）。 */
    private static final Map<String, Integer> DYNAMIC_KEYS = Map.of(
            "gui.huhutalk.manual.phone.keys.title", 2,
            "gui.huhutalk.manual.phone.keys.body", 2,
            "gui.huhutalk.manual.chat.camera.body", 2,
            "gui.huhutalk.manual.settings.alt_screen.body", 1,
            "gui.huhutalk.manual.chat.voice.body", 1);
    private static final Pattern PLACEHOLDER = Pattern.compile("%(\\d+)\\$s");

    @Test
    public void everyBuiltinEntryHasTitleAndFullBodyInBothBundledLanguages() {
        JsonObject zh = lang(ZH_CN);
        JsonObject en = lang(EN_US);
        int sectionCount = ManualTextSource.sections().size();
        int entryCount = ManualTextSource.entries().size();

        assertTrue("内置手册必须至少有一个章节", sectionCount > 0);
        assertTrue("内置手册必须至少有一个小节", entryCount > 0);
        assertEquals("entries() 必须与所有章节的小节总数一致",
                entryCount, countEntries(ManualTextSource.sections()));

        Set<String> usedKeys = new LinkedHashSet<>();
        for (Map.Entry<String, JsonObject> locale : Map.of("zh_cn", zh, "en_us", en).entrySet()) {
            String name = locale.getKey();
            JsonObject json = locale.getValue();
            assertNonBlank(name, json, ROOT_TITLE_KEY, usedKeys);

            for (ManualTextSource.Section section : ManualTextSource.sections()) {
                assertFalse(name + " 章节「" + section.id() + "」没有任何小节", section.entries().isEmpty());
                assertFalse("章节来源标识不能为空", section.id().isBlank());
                assertNonBlank(name, json, section.titleKey(), usedKeys);
                for (ManualTextSource.Entry entry : section.entries()) {
                    assertEquals("小节归属的章节标识必须与所属章节一致",
                            section.id(), entry.sectionId());
                    assertFalse("小节来源标识不能为空", entry.entryId().isBlank());
                    assertNonBlank(name, json, entry.titleKey(), usedKeys);
                    assertNonBlank(name, json, entry.bodyKey(), usedKeys);
                    assertEquals("正文键必须由标题键成对派生",
                            bodyKeyOf(entry.titleKey()), entry.bodyKey());
                    if (entry.imageKey() != null) {
                        assertTrue("配图键格式不正确: " + entry.imageKey(),
                                entry.imageKey().matches("manual_fig_\\d+"));
                    }
                }
            }

            // 资源覆盖：手册命名空间里的每个键，要么是顶部标题，要么被内置定义引用。
            // 反过来能发现"语言文件里有、读取入口却没有"的缺口。
            List<String> orphans = new ArrayList<>();
            for (String key : json.keySet()) {
                if (!key.startsWith(ManualTextSource.KEY_PREFIX) || ROOT_TITLE_KEY.equals(key)) {
                    continue;
                }
                if (!usedKeys.contains(key)) {
                    orphans.add(key);
                }
            }
            assertTrue(name + " 语言资源里有内置文本入口未覆盖的手册键: " + orphans, orphans.isEmpty());

            System.out.println("[ManualTextSource] " + name + " 覆盖 " + sectionCount + " 个章节 / "
                    + entryCount + " 个小节 / " + usedKeys.size() + " 个手册语言键");
        }

        assertEquals("两套随包语言的手册键集合必须一致", manualKeys(zh), manualKeys(en));
        assertNoDuplicateSources();
    }

    @Test
    public void sharedEntryPointReturnsResolvedTitlesAndFullBodiesInSourceOrder() {
        for (String locale : List.of(ZH_CN, EN_US)) {
            JsonObject json = lang(locale);
            List<ManualTextSource.Entry> definitions = ManualTextSource.entries();
            List<ManualTextSource.Text> texts = ManualTextSource.readAll(
                    (key, args) -> render(json, key, args));

            assertEquals("读取入口必须覆盖全部内置小节", definitions.size(), texts.size());
            for (int i = 0; i < definitions.size(); i++) {
                ManualTextSource.Entry definition = definitions.get(i);
                ManualTextSource.Text text = texts.get(i);

                assertEquals("读取顺序必须保持章节顺序", definitions.get(i).sectionId(), text.sectionId());
                assertEquals("读取顺序必须保持章节内顺序", definition.entryId(), text.entryId());
                assertEquals("章节标题必须与语言资源当前文案一致",
                        render(json, sectionTitleKey(definition.sectionId()),
                                ManualTextSource.keyArgs(sectionTitleKey(definition.sectionId()))),
                        text.sectionTitle());
                assertEquals("标题必须与语言资源当前文案一致",
                        render(json, definition.titleKey(), ManualTextSource.keyArgs(definition.titleKey())),
                        text.title());
                assertEquals("正文必须与语言资源当前文案一致",
                        render(json, definition.bodyKey(), ManualTextSource.keyArgs(definition.bodyKey())),
                        text.body());
                assertFalse("显示标题不能为空: " + definition.entryId(), text.title().isBlank());
                assertFalse("完整正文不能为空: " + definition.entryId(), text.body().isBlank());

                if (ManualTextSource.keyArgs(definition.bodyKey()).isEmpty()) {
                    // 非动态正文必须逐字等于资源原文，证明读取没有截断或二次加工。
                    assertEquals("正文必须是完整原文: " + definition.entryId(),
                            json.get(definition.bodyKey()).getAsString(), text.body());
                } else {
                    assertFalse("动态正文不应残留占位符: " + definition.entryId(),
                            text.body().contains("$s"));
                }
                if (!ManualTextSource.keyArgs(definition.titleKey()).isEmpty()) {
                    assertFalse("动态标题不应残留占位符: " + definition.entryId(),
                            text.title().contains("$s"));
                }
            }
        }
    }

    @Test
    public void dynamicKeyPlaceholdersMatchCurrentBindingDeclarations() {
        for (String locale : List.of(ZH_CN, EN_US)) {
            JsonObject json = lang(locale);
            for (Map.Entry<String, Integer> expected : DYNAMIC_KEYS.entrySet()) {
                String key = expected.getKey();
                List<ManualTextSource.KeyArg> args = ManualTextSource.keyArgs(key);
                assertEquals(locale + " 的动态占位符声明数量不符: " + key,
                        expected.getValue().intValue(), args.size());
                assertPlaceholderIndexes(locale, key, json.get(key).getAsString(), args.size());
            }
        }
        // 未声明的语言键不能悄悄带参数，否则运行时会忽略文本里的占位符。
        for (ManualTextSource.Section section : ManualTextSource.sections()) {
            for (ManualTextSource.Entry entry : section.entries()) {
                for (String key : List.of(entry.titleKey(), entry.bodyKey())) {
                    if (!DYNAMIC_KEYS.containsKey(key)) {
                        assertTrue("未声明的键不应有动态参数: " + key,
                                ManualTextSource.keyArgs(key).isEmpty());
                    }
                }
            }
        }
    }

    @Test
    public void shippedLoaderMatchesJarLanguageFilesAndFallsBackToEnglish() {
        for (String locale : List.of("zh_cn", "en_us")) {
            JsonObject json = lang("/assets/huhutalk/lang/" + locale + ".json");
            List<ManualTextSource.Text> texts = ManualTextSource.readShipped(locale, arg -> "<" + arg + ">");
            assertEquals("随包读取必须覆盖全部内置小节",
                    ManualTextSource.entries().size(), texts.size());
            for (int i = 0; i < texts.size(); i++) {
                ManualTextSource.Entry definition = ManualTextSource.entries().get(i);
                ManualTextSource.Text text = texts.get(i);
                assertEquals(definition.sectionId(), text.sectionId());
                assertEquals(definition.entryId(), text.entryId());
                assertEquals("随包标题必须等于 jar 内语言文件",
                        render(json, definition.titleKey(), ManualTextSource.keyArgs(definition.titleKey())),
                        text.title());
                assertEquals("随包正文必须等于 jar 内语言文件（含动态按键替换）",
                        render(json, definition.bodyKey(), ManualTextSource.keyArgs(definition.bodyKey())),
                        text.body());
                String sectionKey = sectionTitleKey(definition.sectionId());
                assertEquals("随包章节标题必须等于 jar 内语言文件",
                        render(json, sectionKey, ManualTextSource.keyArgs(sectionKey)),
                        text.sectionTitle());
            }
        }
        assertEquals("zh_cn", ManualTextSource.shippedLocale("zh_cn"));
        assertEquals("en_us", ManualTextSource.shippedLocale("en_us"));
        assertEquals("未随包支持的语言回退英文", "en_us", ManualTextSource.shippedLocale("fr_fr"));
        assertEquals("未知语言回退英文", "en_us", ManualTextSource.shippedLocale(null));
        assertEquals("zh_tw 未随包支持，按约定回退英文", "en_us", ManualTextSource.shippedLocale("zh_tw"));
        assertEquals("回退语言必须与随包英文逐字一致",
                ManualTextSource.readShipped("en_us", arg -> "<" + arg + ">"),
                ManualTextSource.readShipped("fr_fr", arg -> "<" + arg + ">"));
    }

    @Test
    public void shippedLoaderUsesShippedKeyDescriptionsInsteadOfRuntimeBindings() {
        // 随包默认读取不再取 KeyMapping 的运行时翻译，而是 jar 内功能键说明，避免资源包/改绑进入模型请求。
        List<ManualTextSource.Text> zh = ManualTextSource.readShipped("zh_cn");
        List<ManualTextSource.Text> en = ManualTextSource.readShipped("en_us");
        assertTrue("中文随包正文应使用随包功能键说明",
                body(zh, "phone.keys").contains("手机左键（手机内点击/确认）"));
        assertTrue("中文随包正文应使用随包返回键说明",
                body(zh, "phone.keys").contains("手机右键（手机内返回）"));
        assertTrue("英文随包正文应使用英文功能键说明",
                body(en, "phone.keys").contains("Phone left click (tap/confirm in phone)"));
        assertTrue("英文随包正文应使用英文返回键说明",
                body(en, "phone.keys").contains("Phone right click (back in phone)"));

        for (ManualTextSource.KeyArg arg : ManualTextSource.KeyArg.values()) {
            String zhName = ManualTextSource.shippedKeyName("zh_cn", arg);
            String enName = ManualTextSource.shippedKeyName("en_us", arg);
            assertFalse("随包功能键说明不能为空: " + arg, zhName.isBlank());
            assertFalse("随包功能键说明不能为空: " + arg, enName.isBlank());
            assertFalse("随包功能键说明不应残留语言键: " + arg, zhName.startsWith("key."));
            assertFalse("随包功能键说明不应残留语言键: " + arg, enName.startsWith("key."));
        }
        assertEquals("未随包语言回退英文功能键说明",
                ManualTextSource.shippedKeyName("en_us", ManualTextSource.KeyArg.PHONE_CLICK),
                ManualTextSource.shippedKeyName("fr_fr", ManualTextSource.KeyArg.PHONE_CLICK));
    }

    // ==================== 辅助 ====================

    private static String body(List<ManualTextSource.Text> texts, String entryId) {
        return texts.stream().filter(text -> text.entryId().equals(entryId))
                .findFirst().orElseThrow().body();
    }

    private static JsonObject lang(String resource) {
        InputStream in = ManualTextSourceTest.class.getResourceAsStream(resource);
        assertNotNull("缺少随包语言资源: " + resource, in);
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            assertTrue("语言资源不是 JSON 对象: " + resource, parsed.isJsonObject());
            return parsed.getAsJsonObject();
        } catch (java.io.IOException e) {
            throw new AssertionError("读取语言资源失败: " + resource, e);
        }
    }

    private static void assertNonBlank(String locale, JsonObject json, String key, Set<String> usedKeys) {
        JsonElement value = json.get(key);
        assertNotNull(locale + " 语言资源缺少键: " + key, value);
        assertTrue(locale + " 语言资源的键不是字符串: " + key, value.isJsonPrimitive());
        String text = value.getAsString();
        assertFalse(locale + " 语言资源的键内容为空: " + key, text.isBlank());
        assertFalse(locale + " 语言资源的键仍是原始键名: " + key, text.equals(key));
        usedKeys.add(key);
    }

    private static int countEntries(List<ManualTextSource.Section> sections) {
        int count = 0;
        for (ManualTextSource.Section section : sections) {
            count += section.entries().size();
        }
        return count;
    }

    private static Set<String> manualKeys(JsonObject json) {
        Set<String> keys = new TreeSet<>();
        for (String key : json.keySet()) {
            if (key.startsWith(ManualTextSource.KEY_PREFIX)) {
                keys.add(key);
            }
        }
        return keys;
    }

    private static String bodyKeyOf(String titleKey) {
        return titleKey.substring(0, titleKey.length() - ".title".length()) + ".body";
    }

    private static String sectionTitleKey(String sectionId) {
        return ManualTextSource.SECTION_KEY_PREFIX + sectionId;
    }

    /** 用语言 JSON 解析一条文案；动态按键以参数名占位，验证读取入口确实把声明传了进来。 */
    private static String render(JsonObject json, String key, List<ManualTextSource.KeyArg> args) {
        JsonElement value = json.get(key);
        assertNotNull("语言资源缺少键: " + key, value);
        String out = value.getAsString();
        for (int i = 0; i < args.size(); i++) {
            out = out.replace("%" + (i + 1) + "$s", "<" + args.get(i) + ">");
        }
        return out;
    }

    private static void assertPlaceholderIndexes(String locale, String key, String text, int expectedCount) {
        Matcher matcher = PLACEHOLDER.matcher(text);
        Set<Integer> indexes = new TreeSet<>();
        while (matcher.find()) {
            indexes.add(Integer.parseInt(matcher.group(1)));
        }
        assertEquals(locale + " 的占位符个数与声明不符: " + key, expectedCount, indexes.size());
        int expected = 1;
        for (int index : indexes) {
            assertEquals(locale + " 的占位符索引不连续: " + key, expected++, index);
        }
    }

    private static void assertNoDuplicateSources() {
        Set<String> sectionIds = new LinkedHashSet<>();
        Set<String> entryIds = new LinkedHashSet<>();
        Set<String> entrySources = new LinkedHashSet<>();
        Set<String> titleKeys = new LinkedHashSet<>();
        Set<String> bodyKeys = new LinkedHashSet<>();
        for (ManualTextSource.Section section : ManualTextSource.sections()) {
            assertTrue("章节来源标识重复: " + section.id(), sectionIds.add(section.id()));
            assertTrue("章节标题键重复: " + section.titleKey(), titleKeys.add(section.titleKey()));
            for (ManualTextSource.Entry entry : section.entries()) {
                assertTrue("小节来源标识重复: " + entry.entryId(), entryIds.add(entry.entryId()));
                assertTrue("章节+小节来源重复: " + section.id() + "/" + entry.entryId(),
                        entrySources.add(section.id() + "/" + entry.entryId()));
                assertTrue("小节标题键重复: " + entry.titleKey(), titleKeys.add(entry.titleKey()));
                assertTrue("小节正文键重复: " + entry.bodyKey(), bodyKeys.add(entry.bodyKey()));
            }
        }
    }
}
