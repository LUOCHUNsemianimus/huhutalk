package com.huhutalk.phone.pages;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.event.ClientModEvents;
import net.minecraft.client.KeyMapping;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 手机内置手册的<b>共享静态定义</b>与<b>文本读取入口</b>。
 *
 * <h2>为什么单独抽出来</h2>
 * 手册 UI（{@link ManualPage}）和后续的本地检索都需要"当前游戏里这本手册到底有哪些章、哪些节"。
 * 若各自再抄一份章节表，标题、顺序或正文键迟早会对不上。所以这里只存<b>可共享的静态定义</b>：
 * 章节 / 小节的稳定来源标识、语言键、配图键；<b>不缓存</b>任何已解析的标题或正文，
 * 读取时再按客户端当前语言与当前按键绑定解析（切语言、重绑按键下一帧/下一次读取即生效）。
 *
 * <h2>内置与附属模组</h2>
 * 本类只描述随模组打包的内置手册。附属模组通过
 * {@link ManualPage#registerSection(String, String, List)} 追加的章节仍只在手册 UI 里显示，
 * <b>不会</b>进入本类的 {@link #readAll()}；两者混用会让"内置来源"这个信任边界失效。
 * 内置与否继续按 {@link ManualPage} 记录的对象身份区分，不靠语言键前缀推断。
 *
 * <h2>不复制正文</h2>
 * 这里只有语言键，正文仍只存在于随包语言 JSON。{@link #readAll()} 返回的是读取那一刻解析出的
 * 当前语言文本，因此不会出现"手册正文改了一处、索引里还是旧副本"。
 *
 * <h2>问问 AI 为什么不用 {@link #readAll()} 的翻译结果</h2>
 * {@code I18n} 会受资源包覆盖影响，而发给模型的内容必须只来自随模组打包的公开语言文本。
 * 所以 {@link #readShipped(String)} 直接读 jar 内的
 * {@code assets/huhutalk/lang/<locale>.json}，按同一份静态定义取值；未随包支持的语言回退
 * {@value #FALLBACK_LOCALE}。手册 UI 仍走 {@link #readAll()} 的运行时翻译，两者共用同一套
 * 章节/小节定义与动态按键占位符语义。
 */
public final class ManualTextSource {

    /** 内置手册语言键的统一前缀。 */
    public static final String KEY_PREFIX = "gui.huhutalk.manual.";
    /** 一级章节语言键的前缀。 */
    public static final String SECTION_KEY_PREFIX = KEY_PREFIX + "sec.";
    /** 条目标题语言键的后缀（正文键由它换成 {@code .body}）。 */
    private static final String TITLE_SUFFIX = ".title";
    /** 随包支持的语言（其余客户端语言回退英文）。 */
    public static final Set<String> SHIPPED_LOCALES = Set.of("zh_cn", "en_us");
    /** 未随包支持的语言使用的回退语言。 */
    public static final String FALLBACK_LOCALE = "en_us";
    private static final String LANG_RESOURCE_ROOT = "/assets/huhutalk/lang/";

    /**
     * 手册正文里随玩家当前按键绑定变化的占位符来源。
     * <p>键名（如 {@code %1$s}）只声明"这里要填哪个功能键"，实际显示名在读取时从
     * {@link ClientModEvents} 的当前绑定取，不在静态定义里写死「鼠标按键4/5」。
     */
    public enum KeyArg {
        PHONE_CLICK,
        PHONE_BACK,
        TOGGLE_PHONE,
        QUICK_VOICE
    }

    /**
     * 一条内置小节的静态定义。
     *
     * @param sectionId 所属章节的稳定来源标识（章节语言键去掉 {@code sec.} 前缀）
     * @param entryId   小节稳定来源标识（标题语言键去掉手册前缀与 {@code .title}）
     * @param titleKey  标题语言键
     * @param bodyKey   完整正文语言键
     * @param imageKey  配图资源键，见 {@code ManualPage#fig(int)}；无配图为 {@code null}
     */
    public record Entry(String sectionId, String entryId, String titleKey, String bodyKey, String imageKey) {
    }

    /** 一个内置章节的静态定义：章节来源标识 + 标题语言键 + 按显示顺序排列的小节。 */
    public record Section(String id, String titleKey, List<Entry> entries) {
    }

    /**
     * 读取结果的一条手册文本。
     *
     * @param sectionId    稳定章节标识
     * @param sectionTitle 当前语言下的章节标题
     * @param entryId      稳定小节标识
     * @param title        当前语言下的显示标题（动态按键已替换为当前绑定）
     * @param body         当前语言下的完整正文（动态按键已替换为当前绑定）
     */
    public record Text(String sectionId, String sectionTitle, String entryId, String title, String body) {
    }

    /**
     * 语言键解析器：把语言键解析成当前语言文案，并接收该键需要的动态按键占位符。
     * <p>无游戏 JUnit 可以传入直接读取随包语言 JSON 的实现，避免测试依赖客户端启动。
     */
    @FunctionalInterface
    public interface Translator {
        String translate(String key, List<KeyArg> args);
    }

    /** 内置章节，按手册首页的显示顺序排列（与 {@link ManualPage} 原构造器逐项一致）。 */
    private static final List<Section> SECTIONS = buildSections();
    /** 全部内置小节，按章节顺序展开；{@link #readAll()} 的读取顺序就是它。 */
    private static final List<Entry> ENTRIES = flatten(SECTIONS);

    private ManualTextSource() {
    }

    /** 内置章节静态定义（不可变，按显示顺序）。 */
    public static List<Section> sections() {
        return SECTIONS;
    }

    /** 全部内置小节静态定义（不可变，按章节与显示顺序展开）。 */
    public static List<Entry> entries() {
        return ENTRIES;
    }

    /**
     * 按<b>客户端当前语言</b>与<b>当前按键绑定</b>读取整本内置手册文本。
     * <p>每次调用都重新解析，因此切语言、重绑功能键后无需刷新缓存即可取到新文案；
     * 只读取内置定义，附属模组注册的章节不在其中。
     */
    public static List<Text> readAll() {
        return readAll(ManualTextSource::resolveRuntime);
    }

    /**
     * 用调用方提供的解析器读取整本内置手册文本；供无游戏 JUnit 以随包语言 JSON 核对。
     * <p>解析器拿到的 {@code args} 就是该语言键声明的动态按键占位符，顺序与 {@code %1$s...} 对应。
     */
    public static List<Text> readAll(Translator translator) {
        Objects.requireNonNull(translator, "translator");
        List<Text> out = new ArrayList<>(ENTRIES.size());
        for (Section section : SECTIONS) {
            String sectionTitle = translator.translate(section.titleKey(), keyArgs(section.titleKey()));
            for (Entry entry : section.entries()) {
                out.add(new Text(
                        section.id(),
                        sectionTitle,
                        entry.entryId(),
                        translator.translate(entry.titleKey(), keyArgs(entry.titleKey())),
                        translator.translate(entry.bodyKey(), keyArgs(entry.bodyKey()))));
            }
        }
        return List.copyOf(out);
    }

    /**
     * 客户端语言 → 随包语言。未随包支持的语言一律回退 {@link #FALLBACK_LOCALE}（英文）。
     */
    public static String shippedLocale(String selected) {
        if (selected == null) {
            return FALLBACK_LOCALE;
        }
        String normalized = selected.strip().toLowerCase(Locale.ROOT).replace('-', '_');
        return SHIPPED_LOCALES.contains(normalized) ? normalized : FALLBACK_LOCALE;
    }

    /**
     * 读取<b>随包</b>语言文本（不含资源包覆盖、不含附属模组注册章节）。
     * <p>这是发给问问 AI 的手册数据源：只认 {@link #sections()} 的定义和 jar 内语言文件，
     * 资源包改写的文案不会进入这里。动态按键填入的是<b>随包功能键说明</b>
     * （见 {@link #shippedKeyName(String, KeyArg)}），不是客户端当前绑定的显示名，
     * 因此玩家改绑或资源包改键名都不会影响发给模型的文本；手册 UI 仍走
     * {@link #readAll()} 显示真实绑定名。
     */
    public static List<Text> readShipped(String selectedLanguage) {
        String locale = shippedLocale(selectedLanguage);
        return readShipped(locale, arg -> shippedKeyName(locale, arg));
    }

    /**
     * 同 {@link #readShipped(String)}，但由调用方给出动态按键的显示名；供无游戏 JUnit 使用。
     * <p>缺少标题/正文/章节标题的随包键会被跳过，绝不把原始键名当作正文发送。
     */
    public static List<Text> readShipped(String selectedLanguage, Function<KeyArg, String> keyNames) {
        Objects.requireNonNull(keyNames, "keyNames");
        JsonObject json = shippedJson(shippedLocale(selectedLanguage));
        List<Text> out = new ArrayList<>(ENTRIES.size());
        for (Section section : SECTIONS) {
            String rawSectionTitle = shippedText(json, section.titleKey());
            if (rawSectionTitle == null) {
                continue;
            }
            String sectionTitle = formatShipped(rawSectionTitle, keyArgs(section.titleKey()), keyNames);
            for (Entry entry : section.entries()) {
                String rawTitle = shippedText(json, entry.titleKey());
                String rawBody = shippedText(json, entry.bodyKey());
                if (rawTitle == null || rawBody == null) {
                    continue;
                }
                out.add(new Text(
                        section.id(),
                        sectionTitle,
                        entry.entryId(),
                        formatShipped(rawTitle, keyArgs(entry.titleKey()), keyNames),
                        formatShipped(rawBody, keyArgs(entry.bodyKey()), keyNames)));
            }
        }
        return List.copyOf(out);
    }

    /** 解析后的随包语言 JSON；随包资源在进程内不变，按语言缓存对象本身（不缓存按键显示名）。 */
    private static final Map<String, JsonObject> SHIPPED_JSON = new ConcurrentHashMap<>();

    /**
     * 动态按键占位符在随包语言里的功能说明键。这些键与玩家当前绑定无关，随 jar 打包，
     * 因此可以安全地发给模型；{@link #boundName(KeyArg)} 的运行时翻译只服务于手册 UI。
     */
    private static String shippedKeyTranslationKey(KeyArg arg) {
        return switch (arg) {
            case PHONE_CLICK -> "key.huhutalk.phone_click";
            case PHONE_BACK -> "key.huhutalk.phone_back";
            case TOGGLE_PHONE -> "key.huhutalk.toggle_phone";
            case QUICK_VOICE -> "key.huhutalk.quick_voice";
        };
    }

    /**
     * 随包功能键说明（当前随包语言），供发往模型的动态按键参数使用。
     * <p>只读 jar 内语言文件，不含玩家改绑或资源包覆盖；键缺失时退回稳定的语言键本身，
     * 不把运行时翻译结果当作可信随包文本。
     */
    public static String shippedKeyName(String selectedLanguage, KeyArg arg) {
        String key = shippedKeyTranslationKey(arg);
        String text = shippedText(shippedLocale(selectedLanguage), key);
        return text == null ? key : text;
    }

    /**
     * 读取任意随包公开语言键（例如问问 AI 的既有主题资料），供发给模型的帮助文本使用。
     * <p>与 {@link #readShipped(String)} 同源：只认 jar 内语言文件，不读资源包覆盖；
     * 未随包支持的语言回退英文；键缺失或为空返回 {@code null}，调用方应跳过而不是发送键名。
     * <p>本方法不填动态按键占位符，只用于没有占位符的帮助主题键；手册正文里的动态按键由
     * {@link #readShipped(String)} 按共享的 {@link KeyArg} 语义填入当前绑定。
     */
    public static String shippedText(String selectedLanguage, String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return shippedText(shippedJson(shippedLocale(selectedLanguage)), key);
    }

    private static JsonObject shippedJson(String locale) {
        JsonObject cached = SHIPPED_JSON.get(locale);
        if (cached != null) {
            return cached;
        }
        String resource = LANG_RESOURCE_ROOT + locale + ".json";
        try (InputStream in = ManualTextSource.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("缺少随包手册语言资源: " + resource);
            }
            JsonElement parsed = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new IllegalStateException("随包手册语言资源不是 JSON 对象: " + resource);
            }
            JsonObject fresh = parsed.getAsJsonObject();
            JsonObject prior = SHIPPED_JSON.putIfAbsent(locale, fresh);
            return prior == null ? fresh : prior;
        } catch (IOException failure) {
            throw new IllegalStateException("读取随包手册语言资源失败: " + resource, failure);
        }
    }

    private static String shippedText(JsonObject json, String key) {
        JsonElement value = json.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        String text = value.getAsString();
        return text.isBlank() ? null : text;
    }

    private static String formatShipped(String raw, List<KeyArg> args, Function<KeyArg, String> keyNames) {
        if (args.isEmpty()) {
            return raw;
        }
        Object[] values = new Object[args.size()];
        for (int i = 0; i < args.size(); i++) {
            values[i] = keyNames.apply(args.get(i));
        }
        return String.format(Locale.ROOT, raw, values);
    }

    /**
     * 把一个内置手册语言键解析成当前语言文案；含占位符的键填入当前按键绑定。
     * <p>手册 UI 与文本读取走同一条解析，避免两处按键文案不一致。
     */
    public static String resolve(String key) {
        return resolveRuntime(key, keyArgs(key));
    }

    /**
     * 某语言键需要的动态按键占位符（按 {@code %1$s...} 顺序）；无占位符返回空列表。
     * <p>声明与解析同处一处，便于覆盖测试核对两套语言资源里的占位符数量。
     */
    public static List<KeyArg> keyArgs(String key) {
        return switch (key) {
            case "gui.huhutalk.manual.phone.keys.title",
                 "gui.huhutalk.manual.phone.keys.body",
                 "gui.huhutalk.manual.chat.camera.body" -> List.of(KeyArg.PHONE_CLICK, KeyArg.PHONE_BACK);
            case "gui.huhutalk.manual.settings.alt_screen.body" -> List.of(KeyArg.TOGGLE_PHONE);
            case "gui.huhutalk.manual.chat.voice.body" -> List.of(KeyArg.QUICK_VOICE);
            default -> List.of();
        };
    }

    private static String resolveRuntime(String key, List<KeyArg> args) {
        if (args.isEmpty()) {
            return PhoneText.tr(key);
        }
        Object[] names = new Object[args.size()];
        for (int i = 0; i < args.size(); i++) {
            names[i] = boundName(args.get(i));
        }
        return PhoneText.tr(key, names);
    }

    /** 当前实际绑定名；玩家改绑后下一次解析立即反映。 */
    private static String boundName(KeyArg arg) {
        return switch (arg) {
            case PHONE_CLICK -> keyDisplayName(ClientModEvents.PHONE_CLICK);
            case PHONE_BACK -> keyDisplayName(ClientModEvents.PHONE_BACK);
            case TOGGLE_PHONE -> keyDisplayName(ClientModEvents.TOGGLE_PHONE);
            case QUICK_VOICE -> keyDisplayName(ClientModEvents.QUICK_VOICE);
        };
    }

    private static String keyDisplayName(KeyMapping mapping) {
        return mapping.getTranslatedKeyMessage().getString();
    }

    // ==================== 静态定义（顺序与手册 UI 完全一致，改这里即改两处） ====================

    private static List<Section> buildSections() {
        List<Section> out = new ArrayList<>();
        out.add(section("gui.huhutalk.manual.sec.huhutalk",
                entry("gui.huhutalk.manual.huhutalk.what.title"),
                entry("gui.huhutalk.manual.server.setup.title"),
                entry("gui.huhutalk.manual.huhutalk.loading.title"),
                entry("gui.huhutalk.manual.huhutalk.extra_cmd.title")));
        out.add(section("gui.huhutalk.manual.sec.phone",
                entry("gui.huhutalk.manual.phone.draw_font.title"),
                entry("gui.huhutalk.manual.phone.keys.title"),
                entry("gui.huhutalk.manual.phone.emg_close.title", fig(1))));
        out.add(section("gui.huhutalk.manual.sec.settings",
                entry("gui.huhutalk.manual.settings.entry.title"),
                entry("gui.huhutalk.manual.settings.alt_screen.title", fig(11)),
                entry("gui.huhutalk.manual.settings.chat.title", fig(2)),
                entry("gui.huhutalk.manual.settings.potion.title", fig(3)),
                entry("gui.huhutalk.manual.settings.supply.title", fig(3)),
                entry("gui.huhutalk.manual.settings.sos.title"),
                entry("gui.huhutalk.manual.settings.anim.title", fig(4))));
        out.add(section("gui.huhutalk.manual.sec.chat",
                entry("gui.huhutalk.manual.chat.input.title"),
                entry("gui.huhutalk.manual.chat.toolbar.title", fig(5)),
                entry("gui.huhutalk.manual.chat.voice.title", fig(6)),
                entry("gui.huhutalk.manual.chat.sticker.title", fig(7)),
                entry("gui.huhutalk.manual.chat.gallery.title", fig(8)),
                entry("gui.huhutalk.manual.chat.camera.title", fig(9)),
                entry("gui.huhutalk.manual.chat.file.title", fig(10))));
        out.add(section("gui.huhutalk.manual.sec.contacts",
                entry("gui.huhutalk.manual.contacts.online.title"),
                entry("gui.huhutalk.manual.contacts.offline.title"),
                entry("gui.huhutalk.manual.contacts.shutdown.title", fig(13)),
                entry("gui.huhutalk.manual.contacts.settings.title", fig(12))));
        out.add(section("gui.huhutalk.manual.sec.social",
                entry("gui.huhutalk.manual.social.players.title"),
                entry("gui.huhutalk.manual.social.groups.title"),
                entry("gui.huhutalk.manual.social.profile.title")));
        out.add(section("gui.huhutalk.manual.sec.calls",
                entry("gui.huhutalk.manual.calls.controls.title"),
                entry("gui.huhutalk.manual.calls.maid.title"),
                entry("gui.huhutalk.manual.calls.history.title")));
        out.add(section("gui.huhutalk.manual.sec.maid_social",
                entry("gui.huhutalk.manual.maid_social.budget.title"),
                entry("gui.huhutalk.manual.maid_social.groups.title"),
                entry("gui.huhutalk.manual.maid_social.tasks.title")));
        out.add(section("gui.huhutalk.manual.sec.navbar",
                entry("gui.huhutalk.manual.navbar.signal.title"),
                entry("gui.huhutalk.manual.navbar.battery.title", fig(14))));
        out.add(section("gui.huhutalk.manual.sec.commands",
                entry("gui.huhutalk.manual.commands.move.title"),
                entry("gui.huhutalk.manual.commands.come.title"),
                entry("gui.huhutalk.manual.commands.stay.title")));
        out.add(section("gui.huhutalk.manual.sec.compat",
                entry("gui.huhutalk.manual.compat.journeymap.title")));
        out.add(section("gui.huhutalk.manual.sec.items",
                entry("gui.huhutalk.manual.items.watch.title", fig(15)),
                entry("gui.huhutalk.manual.items.wifi_block.title", fig(16)),
                entry("gui.huhutalk.manual.items.pro_phone.title", fig(17))));
        out.add(section("gui.huhutalk.manual.sec.outro",
                entry("gui.huhutalk.manual.outro.final.title")));
        return List.copyOf(out);
    }

    /** 章节定义；条目的 {@code sectionId} 在加入章节时统一补上，避免逐条手写重复字符串。 */
    private static Section section(String titleKey, Entry... entries) {
        String id = titleKey.substring(SECTION_KEY_PREFIX.length());
        Entry[] filled = new Entry[entries.length];
        for (int i = 0; i < entries.length; i++) {
            Entry e = entries[i];
            filled[i] = new Entry(id, e.entryId(), e.titleKey(), e.bodyKey(), e.imageKey());
        }
        return new Section(id, titleKey, List.of(filled));
    }

    /** 无配图条目；正文键由标题键派生（{@code .title} → {@code .body}），保证标题/正文成对。 */
    private static Entry entry(String titleKey) {
        return entry(titleKey, null);
    }

    private static Entry entry(String titleKey, String imageKey) {
        String entryId = titleKey.substring(KEY_PREFIX.length(),
                titleKey.length() - TITLE_SUFFIX.length());
        String bodyKey = titleKey.substring(0, titleKey.length() - TITLE_SUFFIX.length()) + ".body";
        return new Entry("", entryId, titleKey, bodyKey, imageKey);
    }

    /**
     * 手册配图的资源键：{@code assets/huhutalk/manual/manual_fig_N.png}。
     * <p>图片随模组打包，由 {@code PhotoLibrary.readBytes} 的"jar 内兜底"读取；
     * 玩家把同名文件放进 {@code gameDir/huhutalk/manual/} 即可覆盖（磁盘优先）。
     */
    private static String fig(int n) {
        return "manual_fig_" + n;
    }

    private static List<Entry> flatten(List<Section> sections) {
        List<Entry> out = new ArrayList<>();
        for (Section section : sections) {
            out.addAll(section.entries());
        }
        return List.copyOf(out);
    }
}
