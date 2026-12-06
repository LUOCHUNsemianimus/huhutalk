package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** World-local work evidence. Historical work supplies destinations, never live animal counts. */
final class AgentRanchWork extends SavedData {
    private static final int MAX_FACTS = 4096;

    enum Kind { FEED, BREED, CENSUS, FIELD }

    record Fact(UUID id, UUID owner, UUID worker, ResourceLocation dimension, BlockPos position, long tick,
                Kind kind, ResourceLocation species, Set<String> products, List<UUID> entities, String evidence) {
        Fact {
            position = position.immutable();
            products = Set.copyOf(products);
            entities = List.copyOf(entities);
        }
    }

    private final Map<UUID, Fact> facts = new LinkedHashMap<>();
    private record Pen(ResourceLocation dimension, ResourceLocation species, BlockPos anchor) {}
    private final Map<Pen, Set<BlockPos>> pens = new LinkedHashMap<>();

    private final Map<Pen, List<UUID>> parents = new LinkedHashMap<>();

    List<UUID> reserveParents(ResourceLocation dimension, ResourceLocation species, BlockPos anchor,
                              Set<BlockPos> interior, List<UUID> adults) {
        var pen = pens.entrySet().stream().filter(entry -> entry.getKey().dimension().equals(dimension)
                && entry.getKey().species().equals(species) && entry.getValue().equals(interior))
                .map(Map.Entry::getKey).findFirst().orElse(new Pen(dimension, species, anchor.immutable()));
        registerPen(dimension, species, pen.anchor(), interior);
        var pair = new java.util.ArrayList<UUID>();
        parents.getOrDefault(pen, List.of()).stream().filter(adults::contains).forEach(pair::add);
        for (UUID adult : adults) {
            if (pair.size() == 2) break;
            if (!pair.contains(adult)) pair.add(adult);
        }
        // Preserve the recorded identity through a temporary loss until a complete
        // observation establishes that a replacement pair is available.
        if (pair.size() == 2 && !pair.equals(parents.put(pen, List.copyOf(pair)))) setDirty();
        return List.copyOf(pair);
    }

    boolean protectedParent(UUID animal) {
        return parents.values().stream().anyMatch(pair -> pair.contains(animal));
    }

    static AgentRanchWork get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(
                new Factory<>(AgentRanchWork::new, AgentRanchWork::load), "huhutalk_ranch_work");
    }

    private record Construction(ResourceLocation dimension, BlockPos center, List<UUID> animals, long until) {}
    private final Map<String, Construction> construction = new LinkedHashMap<>();

    boolean claim(String goal, ResourceLocation dimension, BlockPos center, List<UUID> animals, long now, long until) {
        construction.values().removeIf(site -> site.until() <= now);
        if (construction.entrySet().stream().anyMatch(entry -> !entry.getKey().equals(goal)
                && (entry.getValue().animals().stream().anyMatch(animals::contains)
                    || entry.getValue().dimension().equals(dimension)
                        && entry.getValue().center().distSqr(center) <= 64))) return false;
        construction.put(goal, new Construction(dimension, center.immutable(), List.copyOf(animals), until));
        return true;
    }

    boolean constructionParent(UUID animal, long now) {
        return construction.values().stream().anyMatch(site -> site.until() > now && site.animals().contains(animal));
    }

    void release(String goal) {
        construction.remove(goal);
    }

    Fact lookup(UUID id) {
        return facts.get(id);
    }

    void registerPen(ResourceLocation dimension, ResourceLocation species, BlockPos anchor, Set<BlockPos> interior) {
        var pen = new Pen(dimension, species, anchor.immutable());
        if (!interior.equals(pens.put(pen, Set.copyOf(interior)))) setDirty();
    }

    List<BlockPos> penAnchors(ResourceLocation dimension, ResourceLocation species, BlockPos animal) {
        return pens.entrySet().stream().filter(entry -> entry.getKey().dimension().equals(dimension)
                        && entry.getKey().species().equals(species)
                        && (entry.getValue().contains(animal) || entry.getValue().contains(animal.below())))
                .map(entry -> entry.getKey().anchor()).toList();
    }

    List<Fact> known(UUID owner, UUID worker, ResourceLocation dimension, String product) {
        return facts.values().stream()
                .filter(fact -> fact.kind() != Kind.CENSUS && fact.owner().equals(owner)
                        && (fact.kind() == Kind.FIELD || fact.worker().equals(worker)) && fact.dimension().equals(dimension)
                        && fact.products().contains(product))
                .toList();
    }

    void record(Fact fact) {
        facts.put(fact.id(), fact);
        if (facts.size() > MAX_FACTS) facts.remove(facts.keySet().iterator().next());
        setDirty();
    }

    static AgentRanchWork load(CompoundTag root, HolderLookup.Provider registries) {
        var data = new AgentRanchWork();
        for (Tag tag : root.getList("pens", Tag.TAG_COMPOUND)) {
            if (!(tag instanceof CompoundTag row)) continue;
            var dimension = ResourceLocation.tryParse(row.getString("dimension"));
            var species = ResourceLocation.tryParse(row.getString("species"));
            if (dimension == null || species == null) continue;
            var cells = java.util.Arrays.stream(row.getLongArray("cells")).mapToObj(BlockPos::of)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            if (cells.isEmpty()) continue;
            var pen = new Pen(dimension, species, BlockPos.of(row.getLong("anchor")));
            data.pens.put(pen, cells);
            if (row.hasUUID("first_parent") && row.hasUUID("second_parent")
                    && !row.getUUID("first_parent").equals(row.getUUID("second_parent"))) {
                data.parents.put(pen, List.of(row.getUUID("first_parent"), row.getUUID("second_parent")));
            }
        }
        for (Tag tag : root.getList("work", Tag.TAG_COMPOUND)) {
            if (!(tag instanceof CompoundTag row)) continue;
            var dimension = ResourceLocation.tryParse(row.getString("dimension"));
            var species = ResourceLocation.tryParse(row.getString("species"));
            if (dimension == null || species == null || !row.hasUUID("id")
                    || !row.hasUUID("owner") || !row.hasUUID("worker")) continue;
            var kind = switch (row.getString("kind")) {
                case "FEED" -> Kind.FEED;
                case "BREED" -> Kind.BREED;
                case "CENSUS" -> Kind.CENSUS;
                case "FIELD" -> Kind.FIELD;
                default -> null;
            };
            if (kind == null) continue;
            Set<String> products = Set.copyOf(row.getList("products", Tag.TAG_STRING).stream()
                    .map(Tag::getAsString).toList());
            var entities = row.getList("entities", Tag.TAG_COMPOUND).stream()
                    .filter(CompoundTag.class::isInstance).map(CompoundTag.class::cast)
                    .filter(value -> value.hasUUID("uuid")).map(value -> value.getUUID("uuid")).toList();
            var fact = new Fact(row.getUUID("id"), row.getUUID("owner"), row.getUUID("worker"), dimension,
                    BlockPos.of(row.getLong("position")), row.getLong("tick"), kind, species,
                    products, entities, row.getString("evidence"));
            data.facts.put(fact.id(), fact);
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag root, HolderLookup.Provider registries) {
        var savedPens = new ListTag();
        pens.forEach((pen, cells) -> {
            var row = new CompoundTag();
            row.putString("dimension", pen.dimension().toString());
            row.putString("species", pen.species().toString());
            row.putLong("anchor", pen.anchor().asLong());
            row.putLongArray("cells", cells.stream().mapToLong(BlockPos::asLong).sorted().toArray());
            var pair = parents.get(pen);
            if (pair != null) {
                row.putUUID("first_parent", pair.getFirst());
                row.putUUID("second_parent", pair.getLast());
            }
            savedPens.add(row);
        });
        root.put("pens", savedPens);
        var rows = new ListTag();
        for (var fact : facts.values()) {
            var row = new CompoundTag();
            row.putUUID("id", fact.id());
            row.putUUID("owner", fact.owner());
            row.putUUID("worker", fact.worker());
            row.putString("dimension", fact.dimension().toString());
            row.putLong("position", fact.position().asLong());
            row.putLong("tick", fact.tick());
            row.putString("kind", fact.kind().name());
            row.putString("species", fact.species().toString());
            row.putString("evidence", fact.evidence());
            var products = new ListTag();
            fact.products().stream().sorted().map(StringTag::valueOf).forEach(products::add);
            row.put("products", products);
            var entities = new ListTag();
            for (UUID id : fact.entities()) {
                var value = new CompoundTag();
                value.putUUID("uuid", id);
                entities.add(value);
            }
            row.put("entities", entities);
            rows.add(row);
        }
        root.put("work", rows);
        return root;
    }
}
