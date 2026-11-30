package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** One ledger per save. Server-thread only. Audience is captured once, at the source. */
public final class WorldFactData extends SavedData {
    private static final String NAME = "huhutalk_world_facts";
    private static final int VERSION = 1;
    static final int MAX_FACTS = 1024;
    static final int MAX_OWNER_FACTS = 128;
    public static final int MAX_WITNESSES = 32;
    private static final int MAX_HOMES = 512;
    private static final int MAX_OWNER_HOMES = 32;
    private static final int MAX_ID_LENGTH = 192;
    private static final int MAX_HOME_LENGTH = 224;
    static final long RETAIN_TICKS = 30 * 24_000L;
    static final long LONG_ABSENCE_TICKS = 24_000L;
    private static final long DANGER_WINDOW = 200L;
    private static final long GREETING_WINDOW = 1_200L;

    private final Map<EventKey, Fact> facts = new LinkedHashMap<>();
    private final Map<Scope, HomeWatch> homes = new LinkedHashMap<>();
    private final boolean supported;

    WorldFactData() {
        this(true);
    }

    private WorldFactData(boolean supported) {
        this.supported = supported;
    }

    public static WorldFactData get(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("World facts require the server thread");
        return server.overworld().getDataStorage().computeIfAbsent(
                new Factory<>(WorldFactData::new, WorldFactData::load), NAME);
    }

    public enum Kind {
        ADVANCEMENT, DEATH, DANGER, LONG_ABSENCE, RETURN_HOME
    }

    public enum Knowledge {
        WITNESSED, DURATION_ONLY
    }

    /** Details available only for a witnessed event. Subject is an advancement or damage type ID. */
    public record WitnessEvidence(long gameTick, ResourceLocation dimension, BlockPos position,
                                  ResourceLocation subject) {}

    /** Immutable server-side projection. ID is the consumer deduplication key within this save. */
    public record KnownFact(UUID id, Kind kind, Knowledge knowledge, long observedAwayTicks,
                            WitnessEvidence evidence) {}

    private record Scope(UUID owner, UUID maid) {}
    private record EventKey(UUID owner, Kind kind, ResourceLocation dimension, String subject, long window) {}
    private record Fact(UUID id, UUID owner, Kind kind, long at, ResourceLocation dimension, BlockPos position,
                        ResourceLocation subject, UUID episode, long duration, Set<UUID> audience) {
        EventKey key() {
            return switch (kind) {
                case ADVANCEMENT -> new EventKey(owner, kind, null, subject.toString(), 0);
                case DEATH -> new EventKey(owner, kind, dimension, "", at);
                case DANGER -> new EventKey(owner, kind, dimension, subject.toString(), at / DANGER_WINDOW);
                case LONG_ABSENCE, RETURN_HOME -> new EventKey(owner, kind, dimension, episode.toString(), 0);
            };
        }

        KnownFact known() {
            if (episode != null) return new KnownFact(id, kind, Knowledge.DURATION_ONLY, duration, null);
            return new KnownFact(id, kind, Knowledge.WITNESSED, 0,
                    new WitnessEvidence(at, dimension, position, subject));
        }
    }

    private record HomeWatch(String anchor, long at, UUID episode, long duration) {}

    /**
     * Trusted event adapter only. The supplier runs on admission so a duplicate can neither rescan
     * entities nor change an existing audience. Repeated injuries of one type coalesce per ten seconds.
     */
    public void recordIncident(UUID owner, Kind kind, long now, ResourceLocation dimension, BlockPos position,
                               ResourceLocation subject, Supplier<List<UUID>> witnesses) {
        if (kind != Kind.ADVANCEMENT && kind != Kind.DEATH && kind != Kind.DANGER) {
            throw new IllegalArgumentException("Expected an incident kind");
        }
        if (!supported || !bounded(dimension) || !bounded(subject) || now < 0) return;
        var incident = new Fact(null, owner, kind, now, dimension, position.immutable(), subject,
                null, 0, Set.of());
        Fact previous = facts.get(incident.key());
        if (previous != null && current(previous.at(), now)) return;
        Set<UUID> audience = new LinkedHashSet<>();
        for (UUID maid : witnesses.get()) {
            audience.add(maid);
            if (audience.size() == MAX_WITNESSES) break;
        }
        insert(new Fact(UUID.randomUUID(), owner, kind, now, dimension, incident.position(), subject,
                null, 0, Set.copyOf(audience)));
    }

    /**
     * Samples a maid staying at her current home. A null anchor means the home or owner cannot be
     * observed. A gap breaks the episode, and a new departure requires another joint home sample.
     */
    public void observeHome(UUID owner, UUID maid, ResourceLocation dimension, String anchor, boolean ownerAway,
                            long now, long sampleInterval) {
        if (!supported || now < 0 || sampleInterval <= 0) return;
        var scope = new Scope(owner, maid);
        if (anchor == null || anchor.length() > MAX_HOME_LENGTH || !bounded(dimension)) {
            if (homes.remove(scope) != null) setDirty();
            return;
        }
        HomeWatch previous = homes.get(scope);
        boolean sameHome = previous != null && previous.anchor().equals(anchor);
        if (sameHome && previous.at() == now) return;
        boolean continuous = sameHome && now - previous.at() == sampleInterval;
        if (!ownerAway) {
            if (continuous && previous.duration() >= LONG_ABSENCE_TICKS) {
                homeFact(scope, Kind.RETURN_HOME, dimension, now, previous.episode(), previous.duration());
            }
            putHome(scope, new HomeWatch(anchor, now, null, 0));
        } else if (continuous) {
            UUID episode = previous.episode() == null ? UUID.randomUUID() : previous.episode();
            // The first away sample anchors time at zero. Only subsequent away samples add time.
            long duration = previous.episode() == null ? 0 : previous.duration() + sampleInterval;
            if (duration >= LONG_ABSENCE_TICKS && previous.duration() < LONG_ABSENCE_TICKS) {
                homeFact(scope, Kind.LONG_ABSENCE, dimension, now, episode, duration);
            }
            putHome(scope, new HomeWatch(anchor, now, episode, duration));
        } else if (previous != null) {
            homes.remove(scope);
            setDirty();
        }
    }

    public void forgetHomeObservation(UUID owner, UUID maid) {
        if (homes.remove(new Scope(owner, maid)) != null) setDirty();
    }

    public void forgetOwnerHomeObservations(UUID owner) {
        if (homes.keySet().removeIf(scope -> scope.owner().equals(owner))) setDirty();
    }

    private void homeFact(Scope scope, Kind kind, ResourceLocation dimension, long now, UUID episode,
                          long duration) {
        var fact = new Fact(UUID.randomUUID(), scope.owner(), kind, now, dimension, null, null,
                episode, duration, Set.of(scope.maid()));
        if (!facts.containsKey(fact.key())) insert(fact);
    }

    private void putHome(Scope scope, HomeWatch watch) {
        if (homes.remove(scope) == null) {
            putBounded(homes, scope, watch, Scope::owner, MAX_HOMES, MAX_OWNER_HOMES);
        } else {
            homes.put(scope, watch);
        }
        setDirty();
    }

    private void insert(Fact fact) {
        EventKey key = fact.key();
        facts.remove(key);
        putBounded(facts, key, fact, EventKey::owner, MAX_FACTS, MAX_OWNER_FACTS);
        setDirty();
    }

    private static <K, V> void putBounded(Map<K, V> entries, K key, V value,
                                          Function<K, UUID> ownerOf, int total, int perOwner) {
        UUID owner = ownerOf.apply(key);
        K first = null;
        int count = 0;
        for (K candidate : entries.keySet()) {
            if (owner.equals(ownerOf.apply(candidate))) {
                if (first == null) first = candidate;
                count++;
            }
        }
        if (count >= perOwner) entries.remove(first);
        if (entries.size() >= total) entries.remove(entries.keySet().iterator().next());
        entries.put(key, value);
    }

    /** Server-side read for a currently loaded, owned maid. Oldest first. */
    public static List<KnownFact> knownFacts(ServerPlayer owner, TamableAnimal maid) {
        return knownFacts(owner, maid, RETAIN_TICKS);
    }

    /** Only newly observed facts can prompt proactive contact. */
    public static List<KnownFact> recentFacts(ServerPlayer owner, TamableAnimal maid) {
        return knownFacts(owner, maid, GREETING_WINDOW);
    }

    private static List<KnownFact> knownFacts(ServerPlayer owner, TamableAnimal maid, long maxAge) {
        MinecraftServer server = owner.serverLevel().getServer();
        if (!server.isSameThread()) throw new IllegalStateException("World facts require the server thread");
        if (server.getPlayerList().getPlayer(owner.getUUID()) != owner
                || !(maid.level() instanceof ServerLevel level) || level.getServer() != server
                || !maid.isAlive() || level.getEntity(maid.getUUID()) != maid
                || !owner.getUUID().equals(maid.getOwnerUUID())) return List.of();
        return get(server).knownFacts(owner.getUUID(), maid.getUUID(), server.overworld().getGameTime(), maxAge);
    }

    public static Optional<KnownFact> knownFact(ServerPlayer owner, TamableAnimal maid, UUID factId) {
        return knownFacts(owner, maid).stream().filter(fact -> fact.id().equals(factId)).findFirst();
    }

    List<KnownFact> knownFacts(UUID owner, UUID maid, long now) {
        return knownFacts(owner, maid, now, RETAIN_TICKS);
    }

    private List<KnownFact> knownFacts(UUID owner, UUID maid, long now, long maxAge) {
        var result = new ArrayList<KnownFact>();
        for (Fact fact : facts.values()) {
            if (fact.owner().equals(owner) && fact.audience().contains(maid)
                    && fact.at() <= now && now - fact.at() < maxAge) {
                result.add(fact.known());
            }
        }
        return List.copyOf(result);
    }

    public void prune(long now) {
        boolean removedFacts = facts.values().removeIf(fact -> !current(fact.at(), now));
        boolean removedHomes = homes.values().removeIf(watch -> !current(watch.at(), now));
        if (removedFacts || removedHomes) setDirty();
    }

    private static boolean current(long at, long now) {
        return at >= 0 && at <= now && now - at < RETAIN_TICKS;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("version", VERSION);
        var incidentTags = new ListTag();
        for (Fact fact : facts.values()) {
            var entry = new CompoundTag();
            entry.putUUID("id", fact.id());
            entry.putUUID("owner", fact.owner());
            entry.putString("kind", fact.kind().name());
            entry.putLong("at", fact.at());
            entry.putString("dimension", fact.dimension().toString());
            if (fact.episode() == null) {
                entry.putLong("position", fact.position().asLong());
                entry.putString("subject", fact.subject().toString());
            } else {
                entry.putUUID("episode", fact.episode());
                entry.putLong("duration", fact.duration());
            }
            var audience = new ListTag();
            fact.audience().forEach(maid -> audience.add(NbtUtils.createUUID(maid)));
            entry.put("audience", audience);
            incidentTags.add(entry);
        }
        tag.put("facts", incidentTags);
        var homeTags = new ListTag();
        for (var home : homes.entrySet()) {
            var entry = new CompoundTag();
            entry.putUUID("owner", home.getKey().owner());
            entry.putUUID("maid", home.getKey().maid());
            var watch = home.getValue();
            entry.putString("anchor", watch.anchor());
            entry.putLong("at", watch.at());
            if (watch.episode() != null) {
                entry.putUUID("episode", watch.episode());
                entry.putLong("duration", watch.duration());
            }
            homeTags.add(entry);
        }
        tag.put("homes", homeTags);
        return tag;
    }

    static WorldFactData load(CompoundTag tag, HolderLookup.Provider registries) {
        if (tag.getInt("version") != VERSION) {
            HuhuTalk.LOGGER.warn("Unsupported world fact save version {}", tag.getInt("version"));
            return new WorldFactData(false);
        }
        var data = new WorldFactData();
        var incidentTags = tag.getList("facts", Tag.TAG_COMPOUND);
        var ids = new LinkedHashSet<UUID>();
        for (int i = 0; i < Math.min(incidentTags.size(), MAX_FACTS); i++) {
            Fact fact = readFact(incidentTags.getCompound(i));
            if (fact != null && !data.facts.containsKey(fact.key()) && ids.add(fact.id())) data.insert(fact);
        }
        var homeTags = tag.getList("homes", Tag.TAG_COMPOUND);
        for (int i = 0; i < Math.min(homeTags.size(), MAX_HOMES); i++) {
            CompoundTag entry = homeTags.getCompound(i);
            String anchor = entry.getString("anchor");
            long at = entry.getLong("at");
            long duration = entry.getLong("duration");
            boolean away = entry.hasUUID("episode");
            if (!entry.hasUUID("owner") || !entry.hasUUID("maid") || !entry.contains("at", Tag.TAG_LONG)
                    || anchor.isEmpty() || anchor.length() > MAX_HOME_LENGTH || at < 0
                    || (away && (!entry.contains("duration", Tag.TAG_LONG) || duration < 0 || duration > at))
                    || (!away && (entry.contains("episode") || entry.contains("duration")))) continue;
            var scope = new Scope(entry.getUUID("owner"), entry.getUUID("maid"));
            if (!data.homes.containsKey(scope)) {
                data.putHome(scope, new HomeWatch(anchor, at, away ? entry.getUUID("episode") : null, duration));
            }
        }
        data.setDirty(incidentTags.size() != data.facts.size() || homeTags.size() != data.homes.size());
        return data;
    }

    private static Fact readFact(CompoundTag entry) {
        Kind kind = switch (entry.getString("kind")) {
            case "ADVANCEMENT" -> Kind.ADVANCEMENT;
            case "DEATH" -> Kind.DEATH;
            case "DANGER" -> Kind.DANGER;
            case "LONG_ABSENCE" -> Kind.LONG_ABSENCE;
            case "RETURN_HOME" -> Kind.RETURN_HOME;
            default -> null;
        };
        ResourceLocation dimension = parseId(entry.getString("dimension"));
        long at = entry.getLong("at");
        if (kind == null || dimension == null || !entry.hasUUID("id") || !entry.hasUUID("owner")
                || !entry.contains("at", Tag.TAG_LONG) || at < 0
                || !(entry.get("audience") instanceof ListTag audienceTags)) {
            return null;
        }
        if (audienceTags.size() > MAX_WITNESSES) return null;
        Set<UUID> audience = new LinkedHashSet<>();
        for (Tag member : audienceTags) {
            if (!(member instanceof IntArrayTag array) || array.size() != 4
                    || !audience.add(NbtUtils.loadUUID(array))) return null;
        }
        UUID id = entry.getUUID("id");
        UUID owner = entry.getUUID("owner");
        if (kind == Kind.LONG_ABSENCE || kind == Kind.RETURN_HOME) {
            long duration = entry.getLong("duration");
            if (!entry.hasUUID("episode") || !entry.contains("duration", Tag.TAG_LONG)
                    || duration < LONG_ABSENCE_TICKS || duration > at || audience.size() != 1) return null;
            return new Fact(id, owner, kind, at, dimension, null, null, entry.getUUID("episode"), duration, audience);
        }
        ResourceLocation subject = parseId(entry.getString("subject"));
        if (subject == null || !entry.contains("position", Tag.TAG_LONG)) return null;
        return new Fact(id, owner, kind, at, dimension, BlockPos.of(entry.getLong("position")), subject,
                null, 0, audience);
    }

    private static ResourceLocation parseId(String id) {
        return id.isEmpty() || id.length() > MAX_ID_LENGTH ? null : ResourceLocation.tryParse(id);
    }

    private static boolean bounded(ResourceLocation id) {
        return id != null && id.toString().length() <= MAX_ID_LENGTH;
    }
}
