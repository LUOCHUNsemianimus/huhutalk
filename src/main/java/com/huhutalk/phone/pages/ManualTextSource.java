package com.huhutalk.phone.pages;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.event.ClientModEvents;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Shared built-in chapter definitions and packaged public text. */
public final class ManualTextSource {
    record Section(String titleKey, List<Entry> entries) {}

    record Entry(String titleKey, String imageKey) {
        String bodyKey() {
            return titleKey.substring(0, titleKey.length() - ".title".length()) + ".body";
        }
    }

    public record Text(String sectionKey, String entryKey, String sectionTitle, String title, String body) {}

    private static final Map<String, JsonObject> LANGUAGES = new ConcurrentHashMap<>();
    private static final Map<String, List<Text>> BUNDLED = new ConcurrentHashMap<>();
    private static final List<Section> SECTIONS = List.of(
        section("gui.huhutalk.manual.sec.huhutalk",
                entry("gui.huhutalk.manual.huhutalk.what.title"),
                entry("gui.huhutalk.manual.server.setup.title"),
                entry("gui.huhutalk.manual.huhutalk.loading.title"),
                entry("gui.huhutalk.manual.huhutalk.extra_cmd.title")),
        section("gui.huhutalk.manual.sec.phone",
                entry("gui.huhutalk.manual.phone.draw_font.title"),
                entry("gui.huhutalk.manual.phone.keys.title"),
                entry("gui.huhutalk.manual.phone.emg_close.title",
                        fig(1))),
        section("gui.huhutalk.manual.sec.settings",
                entry("gui.huhutalk.manual.settings.entry.title"),
                entry("gui.huhutalk.manual.settings.alt_screen.title",
                        fig(11)),
                entry("gui.huhutalk.manual.settings.chat.title", fig(2)),
                entry("gui.huhutalk.manual.settings.potion.title", fig(3)),
                entry("gui.huhutalk.manual.settings.supply.title", fig(3)),
                entry("gui.huhutalk.manual.settings.sos.title"),
                entry("gui.huhutalk.manual.settings.anim.title", fig(4))),
        section("gui.huhutalk.manual.sec.chat",
                entry("gui.huhutalk.manual.chat.input.title"),
                entry("gui.huhutalk.manual.chat.toolbar.title", fig(5)),
                entry("gui.huhutalk.manual.chat.voice.title", fig(6)),
                entry("gui.huhutalk.manual.chat.sticker.title", fig(7)),
                entry("gui.huhutalk.manual.chat.gallery.title", fig(8)),
                entry("gui.huhutalk.manual.chat.camera.title", fig(9)),
                entry("gui.huhutalk.manual.chat.file.title", fig(10))),
        section("gui.huhutalk.manual.sec.contacts",
                entry("gui.huhutalk.manual.contacts.online.title"),
                entry("gui.huhutalk.manual.contacts.offline.title"),
                entry("gui.huhutalk.manual.contacts.shutdown.title",
                        fig(13)),
                entry("gui.huhutalk.manual.contacts.settings.title",
                        fig(12))),
        section("gui.huhutalk.manual.sec.social",
                entry("gui.huhutalk.manual.social.players.title"),
                entry("gui.huhutalk.manual.social.groups.title"),
                entry("gui.huhutalk.manual.social.profile.title")),
        section("gui.huhutalk.manual.sec.calls",
                entry("gui.huhutalk.manual.calls.controls.title"),
                entry("gui.huhutalk.manual.calls.maid.title"),
                entry("gui.huhutalk.manual.calls.history.title")),
        section("gui.huhutalk.manual.sec.maid_social",
                entry("gui.huhutalk.manual.maid_social.budget.title"),
                entry("gui.huhutalk.manual.maid_social.groups.title"),
                entry("gui.huhutalk.manual.maid_social.tasks.title")),
        section("gui.huhutalk.manual.sec.navbar",
                entry("gui.huhutalk.manual.navbar.signal.title"),
                entry("gui.huhutalk.manual.navbar.battery.title", fig(14))),
        section("gui.huhutalk.manual.sec.commands",
                entry("gui.huhutalk.manual.commands.move.title"),
                entry("gui.huhutalk.manual.commands.come.title"),
                entry("gui.huhutalk.manual.commands.stay.title")),
        section("gui.huhutalk.manual.sec.compat",
                entry("gui.huhutalk.manual.compat.journeymap.title")),
        section("gui.huhutalk.manual.sec.items",
                entry("gui.huhutalk.manual.items.watch.title", fig(15)),
                entry("gui.huhutalk.manual.items.wifi_block.title",
                        fig(16)),
                entry("gui.huhutalk.manual.items.pro_phone.title",
                        fig(17))),
        section("gui.huhutalk.manual.sec.outro",
                entry("gui.huhutalk.manual.outro.final.title")));

    private ManualTextSource() {}

    static List<Section> sections() {
        return SECTIONS;
    }

    private static Section section(String title, Entry... entries) {
        return new Section(title, List.of(entries));
    }

    private static Entry entry(String title) {
        return new Entry(title, null);
    }

    private static Entry entry(String title, String image) {
        return new Entry(title, image);
    }

    private static String fig(int number) {
        return "manual_fig_" + number;
    }

    enum Key {
        CLICK("phone_click"), BACK("phone_back"), TOGGLE("toggle_phone"), VOICE("quick_voice");

        final String translation;

        Key(String name) {
            translation = "key.huhutalk." + name;
        }
    }

    static List<Key> keyArgs(String translation) {
        return switch (translation) {
            case "gui.huhutalk.manual.phone.keys.title",
                 "gui.huhutalk.manual.phone.keys.body",
                 "gui.huhutalk.manual.chat.camera.body" -> List.of(Key.CLICK, Key.BACK);
            case "gui.huhutalk.manual.settings.alt_screen.body" -> List.of(Key.TOGGLE);
            case "gui.huhutalk.manual.chat.voice.body" -> List.of(Key.VOICE);
            default -> List.of();
        };
    }

    private static Object[] names(String translation, Function<Key, String> display) {
        return keyArgs(translation).stream().map(display).toArray();
    }

    static String resolve(String translation) {
        return PhoneText.tr(translation, names(translation, key -> switch (key) {
            case CLICK -> ClientModEvents.PHONE_CLICK.getTranslatedKeyMessage().getString();
            case BACK -> ClientModEvents.PHONE_BACK.getTranslatedKeyMessage().getString();
            case TOGGLE -> ClientModEvents.TOGGLE_PHONE.getTranslatedKeyMessage().getString();
            case VOICE -> ClientModEvents.QUICK_VOICE.getTranslatedKeyMessage().getString();
        }));
    }

    public static List<Text> readAll() {
        return read(ManualTextSource::resolve);
    }

    public static String shippedLocale(String language) {
        String locale = language == null ? "" : language.strip().toLowerCase(Locale.ROOT).replace('-', '_');
        return locale.equals("zh_cn") ? "zh_cn" : "en_us";
    }

    public static List<Text> readShipped(String language) {
        return BUNDLED.computeIfAbsent(shippedLocale(language), locale -> {
            JsonObject json = LANGUAGES.computeIfAbsent(locale, ManualTextSource::load);
            return read(key -> format(json, key));
        });
    }

    public static String shippedText(String language, String key) {
        var value = LANGUAGES.computeIfAbsent(shippedLocale(language), ManualTextSource::load).get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                && !value.getAsString().isBlank() ? value.getAsString() : null;
    }

    private static List<Text> read(Function<String, String> resolve) {
        List<Text> result = new ArrayList<>();
        for (Section section : SECTIONS) {
            String sectionTitle = resolve.apply(section.titleKey());
            for (Entry entry : section.entries()) {
                result.add(new Text(section.titleKey(), entry.titleKey(), sectionTitle,
                        resolve.apply(entry.titleKey()), resolve.apply(entry.bodyKey())));
            }
        }
        return List.copyOf(result);
    }

    private static JsonObject load(String locale) {
        String path = "/assets/huhutalk/lang/" + locale + ".json";
        try (var stream = ManualTextSource.class.getResourceAsStream(path)) {
            if (stream == null) {
                throw new IllegalStateException("Missing bundled manual language: " + path);
            }
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read bundled manual language: " + path, failure);
        }
    }

    private static String format(JsonObject json, String key) {
        String raw = requiredText(json, key);
        Object[] args = names(key, action -> requiredText(json, action.translation));
        return args.length == 0 ? raw : String.format(Locale.ROOT, raw, args);
    }

    private static String requiredText(JsonObject json, String key) {
        var value = json.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank()) {
            throw new IllegalStateException("Missing bundled manual text: " + key);
        }
        return value.getAsString();
    }
}
