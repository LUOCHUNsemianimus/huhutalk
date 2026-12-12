package com.huhutalk.core.agent;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Decodes book orders and matches the stored enchantments on physical stacks. */
public final class AgentBookOrder {
    public record Material(String enchantment, int level, Map<String, Integer> limits) {
        public Material {
            limits = limits == null ? Map.of() : Map.copyOf(limits);
        }

        public boolean matches(ItemStack stack) {
            var stored = AgentFishingAnvil.stored(stack);
            return stored.getOrDefault(enchantment, 0) == level && AgentFishingAnvil.isMaterial(stored, limits);
        }
    }
    public static final String ITEM = "minecraft:enchanted_book";
    private static final String BOOK = "(?:附魔书|(?:minecraft:)?enchanted_book)";
    private static final Pattern COUNT = Pattern.compile(
            "^(\\d{1,4}|[一二两三四五六七八九十百]+)(?:本|张|个|件|份)?");
    private static final Pattern BOOK_MENTION = Pattern.compile(BOOK);
    private static final Pattern BOOK_FIRST = Pattern.compile("^" + BOOK);
    private static final Pattern BOOK_LAST = Pattern.compile("(?:的)?" + BOOK + "$");
    private static final Pattern ENCHANTMENT = Pattern.compile(
            "^([\\p{IsHan}]+|[a-z0-9_.-]+:[a-z0-9_./-]+?|[a-z_]+?)[：:]?([0-9]{1,4}|[IVXLCDM]{1,8}|[一二两三四五六七八九十百]+)级?$");
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("锋利", "sharpness"), Map.entry("亡灵杀手", "smite"), Map.entry("节肢杀手", "bane_of_arthropods"),
            Map.entry("耐久", "unbreaking"), Map.entry("横扫之刃", "sweeping_edge"), Map.entry("横扫", "sweeping_edge"),
            Map.entry("经验修补", "mending"), Map.entry("修补", "mending"), Map.entry("击退", "knockback"),
            Map.entry("火焰附加", "fire_aspect"), Map.entry("抢夺", "looting"), Map.entry("效率", "efficiency"),
            Map.entry("精准采集", "silk_touch"), Map.entry("时运", "fortune"), Map.entry("力量", "power"),
            Map.entry("冲击", "punch"), Map.entry("火矢", "flame"), Map.entry("无限", "infinity"),
            Map.entry("海之眷顾", "luck_of_the_sea"), Map.entry("饵钓", "lure"), Map.entry("忠诚", "loyalty"),
            Map.entry("穿刺", "impaling"), Map.entry("激流", "riptide"), Map.entry("引雷", "channeling"),
            Map.entry("多重射击", "multishot"), Map.entry("快速装填", "quick_charge"), Map.entry("穿透", "piercing"),
            Map.entry("保护", "protection"), Map.entry("火焰保护", "fire_protection"),
            Map.entry("摔落保护", "feather_falling"), Map.entry("爆炸保护", "blast_protection"),
            Map.entry("弹射物保护", "projectile_protection"), Map.entry("水下呼吸", "respiration"),
            Map.entry("水下速掘", "aqua_affinity"), Map.entry("荆棘", "thorns"), Map.entry("深海探索者", "depth_strider"),
            Map.entry("冰霜行者", "frost_walker"), Map.entry("绑定诅咒", "binding_curse"),
            Map.entry("消失诅咒", "vanishing_curse"), Map.entry("灵魂疾行", "soul_speed"),
            Map.entry("迅捷潜行", "swift_sneak"), Map.entry("致密", "density"),
            Map.entry("破甲", "breach"), Map.entry("风爆", "wind_burst"));

    private AgentBookOrder() {}

    public static boolean mentionsBook(String text) {
        return BOOK_MENTION.matcher(text).find();
    }

    public static AgentGoalProgress.Requirement parse(String text, RegistryAccess registries) {
        String body = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}]+", "")
                .replaceFirst("^(?:请|麻烦|帮我|帮忙|帮|给我|我想要|我想|我需要|我|要|带回|找来|找到|找|准备|拿到|拿|获取|收集|弄到|弄|钓到|钓出|钓)+", "")
                .replaceFirst("(?:吧|好吗|可以吗|吗)?[。.!！?？]*$", "");
        var countToken = COUNT.matcher(body);
        if (!countToken.find()) return null;
        int count = AgentGoalProgress.parseNumber(countToken.group(1));
        if (count <= 0 || count > AgentGoalProgress.MAX_REQUIREMENT_COUNT) return null;
        body = body.substring(countToken.end());
        var first = BOOK_FIRST.matcher(body);
        var last = BOOK_LAST.matcher(body);
        if (first.find()) body = body.substring(first.end());
        else if (last.find()) body = body.substring(0, last.start());
        else return null;
        if (body.isEmpty()) return new AgentGoalProgress.Requirement(ITEM, count);
        body = body.replaceFirst("^[,:，：]", "").replaceFirst("^带有?", "");
        if (body.startsWith("(") && body.endsWith(")")) body = body.substring(1, body.length() - 1);
        if (body.endsWith("的")) body = body.substring(0, body.length() - 1);

        var registry = BuiltInRegistries.ENCHANTMENT;
        var levels = new TreeMap<String, Integer>();
        var holders = new ArrayList<Enchantment>();
        for (String part : body.split("[/,，、+]|以及|和|与", -1)) {
            var token = ENCHANTMENT.matcher(part);
            if (!token.matches()) return null;
            String name = token.group(1).toLowerCase(Locale.ROOT);
            var id = ResourceLocation.tryParse(ALIASES.getOrDefault(name, name));
            if (id == null) return null;
            var holder = registry.getOptional(id).orElse(null);
            int level = level(token.group(2));
            if (holder == null || level <= 0 || level > Math.min(255, holder.getMaxLevel())
                    || levels.putIfAbsent(id.toString(), level) != null
                    || holders.stream().anyMatch(other -> !other.isCompatibleWith(holder))) return null;
            holders.add(holder);
        }
        return new AgentGoalProgress.Requirement(ITEM, count, levels);
    }

    private static int level(String text) {
        if (!text.matches("[IVXLCDM]+")) return AgentGoalProgress.parseNumber(text);
        if (!text.matches("M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})")) return 0;
        int[] values = {1, 5, 10, 50, 100, 500, 1000};
        int total = 0;
        int previous = 0;
        for (int i = text.length() - 1; i >= 0; i--) {
            int value = values["IVXLCDM".indexOf(text.charAt(i))];
            total += value < previous ? -value : value;
            previous = value;
        }
        return total;
    }

    public static Map<String, Integer> validatedLevels(String item, Map<String, Integer> levels) {
        if (levels == null || levels.isEmpty()) return Map.of();
        if (!ITEM.equals(item)) throw new IllegalArgumentException("Stored enchantments require an enchanted book");
        var result = new TreeMap<String, Integer>();
        levels.forEach((id, level) -> {
            var key = ResourceLocation.tryParse(id);
            if (key == null || !key.toString().equals(id) || level == null || level <= 0 || level > 255) {
                throw new IllegalArgumentException("Invalid stored enchantment constraint");
            }
            result.put(id, level);
        });
        return Collections.unmodifiableMap(result);
    }

    public static boolean matches(ItemStack stack, String item, Map<String, Integer> levels) {
        if (stack.isEmpty() || !item.equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())) return false;
        if (levels.isEmpty()) return true;
        return levels.equals(storedLevels(stack));
    }

    static Map<String, Integer> storedLevels(ItemStack stack) {
        if (!stack.is(Items.ENCHANTED_BOOK)) return Map.of();
        var tags = EnchantedBookItem.getEnchantments(stack);
        var levels = new TreeMap<String, Integer>();
        for (int index = 0; index < tags.size(); index++) {
            var tag = tags.getCompound(index);
            var id = EnchantmentHelper.getEnchantmentId(tag);
            int level = EnchantmentHelper.getEnchantmentLevel(tag);
            if (id == null || !BuiltInRegistries.ENCHANTMENT.containsKey(id)
                    || level <= 0 || levels.putIfAbsent(id.toString(), level) != null) return Map.of();
        }
        return levels;
    }

    public static void saveLevels(CompoundTag target, Map<String, Integer> levels) {
        if (levels.isEmpty()) return;
        var tag = new CompoundTag();
        levels.forEach(tag::putInt);
        target.put("stored_enchantments", tag);
    }

    public static Map<String, Integer> loadLevels(CompoundTag source) {
        if (!source.contains("stored_enchantments")) return Map.of();
        var tag = source.getCompound("stored_enchantments");
        if (tag.isEmpty()) throw new IllegalArgumentException("Empty stored enchantment constraint");
        var levels = new TreeMap<String, Integer>();
        for (String id : tag.getAllKeys()) {
            if (!tag.contains(id, Tag.TAG_INT)) throw new IllegalArgumentException("Invalid stored enchantment level");
            levels.put(id, tag.getInt(id));
        }
        return levels;
    }
}
