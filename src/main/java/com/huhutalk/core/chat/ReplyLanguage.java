package com.huhutalk.core.chat;

import java.util.Locale;
import java.util.regex.Pattern;

/** Language hints come from the current player turn and the maid's configured preference. */
public record ReplyLanguage(String code, boolean allowLanguageInference) {
    private static final Pattern QUOTED_TEXT = Pattern.compile("“[^”]*”|「[^」]*」|\"[^\"]*\"");
    private static final Pattern MENTION = Pattern.compile("(?:^|\\s)[@＠][^\\s]+");
    private static final Pattern LANGUAGE_REQUEST = Pattern.compile(
            "(?:^|[.!?。！？,，;；]\\s*)(?:请\\s*)?(?:用|使用|改用)(?<chinese>中文|汉语|汉文|普通话|英语|英文|日语|日文|日本語)(?:来)?(?:回复|回答|说|写)"
                    + "|(?:^|[.!?。！？,，;；]\\s*)(?:please\\s+)?(?:reply|answer|respond|write)\\s+in\\s+(?<english>Chinese|Mandarin|English|Japanese)\\b"
                    + "|(?:^|[.!?。！？,，;；]\\s*)(?<japanese>日本語|中国語|英語)で(?:答え|返信|返事)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ENGLISH_WORD = Pattern.compile(
            "\\b(?:the|what|which|where|when|why|how|does|did|is|are|was|were|you|your|please|yes|no|hello|thanks)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CHINESE_WORD = Pattern.compile("[吗呢么这请]|哪[个半边里]|今天|什么|怎么|有没有");

    public static ReplyLanguage effective(String playerText, String preference) {
        String text = MENTION.matcher(QUOTED_TEXT.matcher(playerText).replaceAll(" ")).replaceAll(" ").strip();
        var requested = LANGUAGE_REQUEST.matcher(text);
        String explicit = null;
        while (requested.find()) {
            String language = requested.group("chinese");
            if (language == null) language = requested.group("english");
            if (language == null) language = requested.group("japanese");
            explicit = switch (language.toLowerCase(Locale.ROOT)) {
                case "中文", "汉语", "汉文", "普通话", "chinese", "mandarin", "中国語" -> "zh_cn";
                case "英语", "英文", "english", "英語" -> "en_us";
                default -> "ja_jp";
            };
        }
        if (explicit != null) return detected(explicit, preference);

        long han = text.codePoints().filter(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN).count();
        if (text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HIRAGANA
                || Character.UnicodeScript.of(cp) == Character.UnicodeScript.KATAKANA)) {
            return detected("ja_jp", preference);
        }
        if (CHINESE_WORD.matcher(text).find() || (han >= 4 && !preference.startsWith("ja_"))) {
            return detected("zh_cn", preference);
        }
        if (han == 0 && ENGLISH_WORD.matcher(text).find()) return detected("en_us", preference);
        return new ReplyLanguage(preference, text.codePoints().anyMatch(Character::isLetter));
    }

    private static ReplyLanguage detected(String detected, String preference) {
        String base = detected.substring(0, 2);
        var locale = Locale.forLanguageTag(preference.replace('_', '-'));
        return new ReplyLanguage(base.equals(locale.getLanguage()) ? preference : detected, false);
    }

    public String instruction() {
        var locale = Locale.forLanguageTag(code.replace('_', '-'));
        String instruction = """
                Effective reply language: %s (%s). Use it for the visible reply, ahead of language defaults
                in the persona or history. A clear reply-language request in the current player message takes
                priority, including a request for a language outside the configured preferences.
                """.formatted(locale.getDisplayName(Locale.ENGLISH), locale.toLanguageTag());
        return allowLanguageInference ? instruction + """
                If the current player's own prose clearly identifies a language, use that language.
                For ambiguous player text, use the effective language above.
                """ : instruction;
    }
}
