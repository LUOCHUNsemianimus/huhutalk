package com.huhutalk.core.chat;

import java.util.Locale;
import java.util.regex.Pattern;

/** Validates untrusted language codes before they enter a prompt. */
public final class MaidLanguage {
    private static final Pattern CODE = Pattern.compile("[a-z]{2,8}(?:_[a-z0-9]{2,8}){0,3}");

    private MaidLanguage() {}

    public static boolean isValid(String value) {
        if (value == null || value.length() > 35) return false;
        return CODE.matcher(value.strip().toLowerCase(Locale.ROOT).replace('-', '_')).matches();
    }

    public static String resolve(String configured, String ownerLanguage) {
        String value = isValid(configured) ? configured : isValid(ownerLanguage) ? ownerLanguage : "en_us";
        return value.strip().toLowerCase(Locale.ROOT).replace('-', '_');
    }

    public static String autonomousInstruction(String language) {
        return "Write the visible message in " + resolve(language, null)
                + ". This language takes priority over the character setting, director purpose and older history. "
                + "Honor an explicit language request in a current player message.";
    }
}
