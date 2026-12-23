package com.huhutalk.client.theme;

import java.awt.Color;

/** Pure color calculations for the modern interface. */
public final class ModernPalette {
    public static final String[] IDS = {"pearl_pink", "sea_blue", "pine_green", "twilight_purple", "amber_orange", "custom"};
    private static final int[] COLORS = {0xDE7E7E, 0x4D8EBA, 0x568B70, 0x8C72AF, 0xD48A3C};
    private final int rgb;
    private final float hue, saturation;

    public ModernPalette(int rgb) {
        this.rgb = rgb & 0xFFFFFF;
        float[] hsb = Color.RGBtoHSB((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, null);
        hue = hsb[0]; saturation = hsb[1];
    }
    public static boolean validId(String id) {
        for (String item : IDS) if (item.equals(id)) return true;
        return false;
    }
    public static int color(String id, int custom) {
        for (int i = 0; i < COLORS.length; i++) if (IDS[i].equals(id)) return COLORS[i];
        return "custom".equals(id) ? custom & 0xFFFFFF : COLORS[0];
    }
    private int tint(float sat, float brightness) {
        return 0xFF000000 | (Color.HSBtoRGB(hue, Math.min(1, Math.max(0, sat)), brightness) & 0xFFFFFF);
    }
    // Normalize very light colors so white and bright yellow retain visible surface separation.
    private int surface(float amount) {
        float[] hsb = Color.RGBtoHSB(rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255, null);
        int base = Color.HSBtoRGB(hue, saturation, Math.min(.75f, Math.max(.45f, hsb[2])));
        int r = Math.round(255 * (1 - amount) + (base >> 16 & 255) * amount);
        int g = Math.round(255 * (1 - amount) + (base >> 8 & 255) * amount);
        int b = Math.round(255 * (1 - amount) + (base & 255) * amount);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }
    /** Recolor only the decorative pink hue range, retaining original opacity and luminance level. */
    public int map(int original) {
        int surfaceRgb = original & 0xFFFFFF;
        int layer = switch (surfaceRgb) {
            case 0xF7F2F5, 0xF7F3F6, 0xF4EFF2, 0xF2E8EF, 0xEDE1E7 -> surface(.12f);
            case 0xFFFCFD, 0xFCF2F5 -> surface(.02f);
            case 0xF5EDF1, 0xF2EBEF -> surface(.08f);
            default -> 0;
        };
        if (layer != 0) return (original & 0xFF000000) | (layer & 0xFFFFFF);
        int r = original >> 16 & 255, g = original >> 8 & 255, b = original & 255;
        float[] hsb = Color.RGBtoHSB(r, g, b, null);
        if (hsb[1] < 0.005f || !(hsb[0] >= 0.80f || hsb[0] <= 0.035f)) return original;
        int rgb = original & 0xFFFFFF;
        if (rgb == 0xA63058 || rgb == 0xAE395F || rgb == 0xDE7E7E)
            return (original & 0xFF000000) | (accent() & 0xFFFFFF);
        float sat = hsb[1] * saturation;
        return (original & 0xFF000000) | (Color.HSBtoRGB(hue, sat, hsb[2]) & 0xFFFFFF);
    }
    private static double linear(int c) {
        double v = c / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }
    public static double contrast(int a, int b) {
        double x = .2126 * linear(a >> 16 & 255) + .7152 * linear(a >> 8 & 255) + .0722 * linear(a & 255);
        double y = .2126 * linear(b >> 16 & 255) + .7152 * linear(b >> 8 & 255) + .0722 * linear(b & 255);
        return (Math.max(x,y) + .05) / (Math.min(x,y) + .05);
    }
    public int accent() {
        float[] hsb = Color.RGBtoHSB(rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255, null);
        float v = Math.max(.15f, hsb[2]);
        int c = tint(saturation, v);
        while (contrast(c, 0xFFFFFFFF) < 4.5 && v > 0) { v = Math.max(0, v - .01f); c = tint(saturation, v); }
        return c;
    }
    public ColorScheme scheme(String id) {
        ColorScheme p = ColorScheme.PEARL_PINK;
        if ("pearl_pink".equals(id)) return p;
        int a = accent();
        return new ColorScheme(id, id, a, p.topBarText(), map(p.pageBg()), a,
                tint(saturation * .15f, 1f), p.navTextActive(), p.maidBubble(), p.maidText(),
                p.playerBubble(), p.playerText(), p.errorBubble(), p.errorText(), p.sosBg(), p.sosText(),
                tint(saturation * .22f, .98f), tint(saturation * .35f, .94f), p.dangerBg(), p.dangerText(),
                p.neutralBg(), p.neutralText(), map(p.pageBgList()), map(p.cardBg()),
                0xFF292929, 0xFF555555, 0xFF777777, tint(saturation * .12f, .87f), a);
    }
}
