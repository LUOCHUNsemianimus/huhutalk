package com.huhutalk.core.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.advancements.critereon.FishingHookPredicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.LootDataType;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class AgentFishingBookLoot {
    private static final ResourceLocation TREASURE = new ResourceLocation("minecraft", "gameplay/fishing/treasure");
    // Canonical hashes of the two 1.20.1 tables on the book path.
    private static final String FISHING_HASH = "c981218e08e655c96e5571bb5d5f805d8da38c1a478847178661aa8514377b89";
    private static final String TREASURE_HASH = "edbaf7fd3ae015ec10b1dd7745bae0d486bb30f589509255945ab3aef877d3b2";

    private AgentFishingBookLoot() {}

    static boolean provesBookPath(LootContext context) {
        var server = context.getLevel().getServer();
        // The versioned root has one roll and the treasure entry has weight 5 + 2 * luck.
        return FishingHookPredicate.inOpenWater(true).matches(context.getParam(LootContextParams.THIS_ENTITY),
                context.getLevel(), context.getParam(LootContextParams.ORIGIN))
                && Mth.floor(5 + 2 * context.getLuck()) > 0
                && knownBookPath(server);
    }

    static boolean knownBookPath(MinecraftServer server) {
        return provesTable(server, BuiltInLootTables.FISHING, FISHING_HASH)
                && provesTable(server, TREASURE, TREASURE_HASH);
    }

    private static boolean provesTable(MinecraftServer server, ResourceLocation key, String hash) {
        var path = new ResourceLocation(key.getNamespace(), "loot_tables/" + key.getPath() + ".json");
        var resource = server.getResourceManager().getResource(path).orElse(null);
        if (resource == null) return false;
        try (var reader = resource.openAsReader()) {
            var json = JsonParser.parseReader(reader);
            var canonical = canonical(json).toString().getBytes(StandardCharsets.UTF_8);
            if (!hash.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical)))) return false;
            var parser = LootDataType.TABLE.parser();
            var expected = parser.fromJson(json, LootTable.class);
            var active = server.getLootData().getLootTable(key);
            return expected != null && parser.toJsonTree(expected).equals(parser.toJsonTree(active));
        } catch (IOException | com.google.gson.JsonParseException unreadable) {
            return false;
        } catch (NoSuchAlgorithmException missingSha256) {
            throw new IllegalStateException(missingSha256);
        }
    }

    private static JsonElement canonical(JsonElement value) {
        if (value.isJsonObject()) {
            var sorted = new JsonObject();
            new TreeMap<>(value.getAsJsonObject().asMap()).forEach((key, element) -> sorted.add(key, canonical(element)));
            return sorted;
        }
        if (value.isJsonArray()) {
            var array = new com.google.gson.JsonArray();
            value.getAsJsonArray().forEach(element -> array.add(canonical(element)));
            return array;
        }
        return value;
    }

    static ItemStack candidate(LootContext context, Map<String, Integer> wanted, List<ItemStack> inventory) {
        if (!provesBookPath(context)) return ItemStack.EMPTY;
        var pool = selectionPool(context.getLevel().registryAccess());
        if (pool.stream().anyMatch(row -> row.containsAll(wanted.entrySet()))) {
            var exact = create(context, wanted);
            if (!exact.isEmpty()) return exact;
        }
        var missing = new TreeMap<String, Long>();
        for (var entry : wanted.entrySet()) {
            missing.put(entry.getKey(), AgentFishingAnvil.missingUnits(
                    inventory, entry.getKey(), entry.getValue(), wanted));
        }
        var best = new TreeMap<String, Integer>();
        for (var row : pool) {
            var candidate = new TreeMap<String, Integer>();
            for (var level : row) {
                long units = AgentFishingAnvil.units(level.getValue());
                if (units <= missing.getOrDefault(level.getKey(), 0L)) {
                    candidate.put(level.getKey(), level.getValue());
                }
            }
            // Choose the strongest missing inputs from a single legal enchantment roll.
            int strength = candidate.values().stream().mapToInt(Integer::intValue).sum();
            int bestStrength = best.values().stream().mapToInt(Integer::intValue).sum();
            if (strength > bestStrength && !create(context, candidate).isEmpty()) best = candidate;
        }
        return best.isEmpty() ? ItemStack.EMPTY : create(context, best);
    }

    static List<Set<Map.Entry<String, Integer>>> selectionPool(net.minecraft.core.RegistryAccess access) {
        var pool = new ArrayList<Set<Map.Entry<String, Integer>>>();
        var book = new ItemStack(Items.BOOK);
        int enchantability = book.getEnchantmentValue();
        if (enchantability <= 0) return pool;
        // Native level 30, positive book enchantability, two bounded bonuses and ±15% perturbation.
        int min = Math.round(31F * 0.85F);
        int max = Math.round((31 + 2 * (enchantability / 4)) * 1.15F);
        for (int strength = min; strength <= max; strength++) {
            var available = new java.util.HashSet<Map.Entry<String, Integer>>();
            for (var entry : EnchantmentHelper.getAvailableEnchantmentResults(strength, book, true)) {
                var id = BuiltInRegistries.ENCHANTMENT.getKey(entry.enchantment);
                if (id != null) available.add(Map.entry(id.toString(), entry.level));
            }
            pool.add(available);
        }
        return pool;
    }

    private static ItemStack create(LootContext context, Map<String, Integer> levels) {
        var registry = BuiltInRegistries.ENCHANTMENT;
        var result = new ItemStack(Items.ENCHANTED_BOOK);
        var holders = new ArrayList<Enchantment>();
        for (var entry : levels.entrySet()) {
            var holder = registry.getOptional(new ResourceLocation(entry.getKey())).orElse(null);
            if (holder == null || entry.getValue() > holder.getMaxLevel()
                    || holders.stream().anyMatch(prior -> !prior.isCompatibleWith(holder))) return ItemStack.EMPTY;
            holders.add(holder);
            EnchantedBookItem.addEnchantment(result, new EnchantmentInstance(holder, entry.getValue()));
        }
        return result;
    }
}
