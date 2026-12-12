package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

/** Discovery of actual server entities. A sighting never authorizes a world interaction. */
public final class AgentAnimalSearch {
    private static final int SLICE_SIZE = 64;
    private static final int PROBE_RADIUS = 16;
    private static final int PROBE_TIMEOUT = 100;
    private static final int MEMORY_TICKS = 2400;
    private static final int ANIMAL_RANGE = 16;
    private static final TicketType<ChunkPos> PROBE =
            TicketType.create("huhutalk_animal_probe", Comparator.comparingLong(ChunkPos::toLong), PROBE_TIMEOUT + 20);
    private static final Map<ServerLevel, TreeMap<Integer, UUID>> REGISTERED = new WeakHashMap<>();
    private static final Map<ServerLevel, Probe> PROBES = new WeakHashMap<>();

    record Sighting(UUID uuid, String type, BlockPos pos, long confirmed, Set<String> products) {}
    private record Probe(ChunkPos chunk, CompletableFuture<Optional<CompoundTag>> disk, long started, boolean ticket) {}
    private record Candidate(Sighting sighting, Animal live) {
        BlockPos position() { return live == null ? sighting.pos() : live.blockPosition(); }
    }
    private record Approach(UUID worker, UUID target) {}
    private record FailedApproach(BlockPos feet, BlockPos target, long expires) {}

    private final Map<String, Integer> cursors = new HashMap<>();
    private final Map<Approach, FailedApproach> failures = new LinkedHashMap<>();
    private List<ChunkPos> frontier = List.of();
    private int nextPage;
    private long nextProbe;

    AgentAnimalSearch() {}

    public static void registerListeners(IEventBus eventBus) {
        eventBus.addListener(EventPriority.LOWEST, false, EntityJoinLevelEvent.class, AgentAnimalSearch::joined);
        eventBus.addListener(EventPriority.NORMAL, false, EntityLeaveLevelEvent.class, AgentAnimalSearch::left);
    }

    private static void joined(EntityJoinLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level && event.getEntity() instanceof Animal animal) {
            REGISTERED.computeIfAbsent(level, ignored -> new TreeMap<>()).put(animal.getId(), animal.getUUID());
        }
    }

    private static void left(EntityLeaveLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level && event.getEntity() instanceof Animal animal) {
            var entities = REGISTERED.get(level);
            if (entities != null) entities.remove(animal.getId(), animal.getUUID());
        }
    }

    static boolean enabled(AgentGoalService.BackgroundContext ctx) {
        return AgentGoalService.isTeamGoal(ctx.goal())
                && ctx.goal().perceptionMode() == AgentGoal.PerceptionMode.UNLIMITED && ctx.owner().mayBuild();
    }

    List<Animal> nearby(AgentGoalService.BackgroundContext ctx, String item) {
        var level = ctx.level();
        var maid = ctx.maid();
        var data = AgentGoalSavedData.get(level.getServer());
        // Query the local area directly so a registry slice or a distant sighting cannot hide a usable animal.
        var local = level.getEntitiesOfClass(Animal.class, maid.getBoundingBox().inflate(ANIMAL_RANGE),
                animal -> inApproachRange(ctx, animal) && !blocked(ctx, animal)
                        && AgentAnimalAction.targetRejection(level, maid, ctx.goal(), animal, item) == null)
                .stream().sorted(Comparator.comparingDouble(maid::distanceToSqr)).limit(8).toList();
        for (var animal : local) {
            data.rememberTeamAnimal(ctx.goal(), sighting(ctx, animal));
        }
        return local;
    }

    List<Animal> liveSpecies(AgentGoalService.BackgroundContext ctx, EntityType<?> species,
                             java.util.function.Predicate<Animal> available) {
        var maid = ctx.maid();
        return ctx.level().getEntitiesOfClass(Animal.class, maid.getBoundingBox().inflate(ANIMAL_RANGE),
                        animal -> animal.getType() == species && inApproachRange(ctx, animal)
                                && permittedPosition(ctx, animal.blockPosition()) && !blocked(ctx, animal)
                                && available.test(animal)).stream()
                .sorted(Comparator.comparingDouble(maid::distanceToSqr)).limit(8).toList();
    }

    static Animal knownForReach(ServerLevel level, EntityMaid maid, AgentGoal goal, UUID id, boolean milk) {
        if (id == null || goal.perceptionMode() != AgentGoal.PerceptionMode.UNLIMITED
                || !AgentGoalService.isTeamGoal(goal)
                || !(level.getEntity(id) instanceof Animal animal)
                || maid.distanceToSqr(animal) > ANIMAL_RANGE * ANIMAL_RANGE) return null;
        boolean known = AgentGoalSavedData.get(level.getServer()).teamAnimals(goal).stream()
                .anyMatch(sighting -> id.equals(sighting.uuid()));
        if (!known) return null;
        boolean allowed = milk ? AgentAnimalAction.targetRejection(level, maid, goal, animal, "minecraft:milk_bucket") == null
                : AgentAnimalAction.permitsHunt(maid, goal, animal);
        return allowed ? animal : null;
    }

    List<AgentSurfaceObservation.Lead> leads(AgentGoalService.BackgroundContext ctx, Set<String> items) {
        var result = new ArrayList<AgentSurfaceObservation.Lead>();
        for (String item : items) {
            if (!AgentAnimalAction.isAnimalProduct(ctx.level(), item)) continue;
            find(ctx, item).stream().limit(8).forEach(candidate -> result.add(new AgentSurfaceObservation.Lead(
                    candidate.position(), candidate.live() == null ? 1 : 0, candidate.sighting().uuid())));
        }
        return result;
    }

    static boolean inApproachRange(AgentGoalService.BackgroundContext ctx, Animal animal) {
        return ctx.maid().distanceToSqr(animal) <= ANIMAL_RANGE * ANIMAL_RANGE;
    }

    static boolean inSurveyReach(AgentGoalService.BackgroundContext ctx, BlockPos target) {
        int radius = PROBE_RADIUS * 16;
        return AgentScoutObservation.horizontalDistanceSquared(ctx.maid().blockPosition(), target)
                <= (long) radius * radius;
    }

    private static Sighting sighting(AgentGoalService.BackgroundContext ctx, Animal animal) {
        return new Sighting(animal.getUUID(), BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType()).toString(),
                animal.blockPosition(), ctx.now(), AgentAnimalAction.products(ctx.level(), animal));
    }

    void recordFailure(ServerLevel level, EntityMaid maid, UUID id, long now) {
        if (!(level.getEntity(id) instanceof Animal animal)) return;
        failures.put(new Approach(maid.getUUID(), id),
                new FailedApproach(maid.blockPosition(), animal.blockPosition(), now + 200));
        if (failures.size() > 128) failures.remove(failures.keySet().iterator().next());
    }

    private boolean blocked(AgentGoalService.BackgroundContext ctx, Animal animal) {
        var failure = failures.get(new Approach(ctx.maid().getUUID(), animal.getUUID()));
        return failure != null && ctx.now() < failure.expires()
                && failure.feet().distSqr(ctx.maid().blockPosition()) < 16
                && failure.target().distSqr(animal.blockPosition()) < 16;
    }

    private List<Candidate> find(AgentGoalService.BackgroundContext ctx, String item) {
        var level = ctx.level();
        var data = AgentGoalSavedData.get(level.getServer());
        var entities = REGISTERED.get(level);
        if (entities != null && !entities.isEmpty()) {
            int cursor = cursors.getOrDefault(item, Integer.MIN_VALUE);
            for (int i = 0; i < Math.min(SLICE_SIZE, entities.size()); i++) {
                var entry = entities.higherEntry(cursor);
                if (entry == null) entry = entities.firstEntry();
                cursor = entry.getKey();
                if (!(level.getEntity(entry.getValue()) instanceof Animal animal)
                        || !AgentAnimalAction.products(level, animal).contains(item)) continue;
                String skipped = AgentAnimalAction.targetRejection(level, ctx.maid(), ctx.goal(), animal, item);
                if (skipped == null) {
                    data.rememberTeamAnimal(ctx.goal(), sighting(ctx, animal));
                }
                AgentSurfaceObservation.forTeam(ctx).auditAnimal(ctx, animal, item,
                        skipped == null && blocked(ctx, animal) ? "recent_approach_failure" : skipped);
            }
            cursors.put(item, cursor);
        }
        var result = new ArrayList<Candidate>();
        for (var sighting : data.teamAnimals(ctx.goal())) {
            if (!sighting.products().contains(item)) continue;
            if (level.getEntity(sighting.uuid()) instanceof Animal animal) {
                if (!blocked(ctx, animal) && AgentAnimalAction.targetRejection(level, ctx.maid(), ctx.goal(), animal, item) == null) {
                    result.add(new Candidate(sighting, animal));
                }
            } else if (ctx.now() - sighting.confirmed() < MEMORY_TICKS
                    && !level.areEntitiesLoaded(ChunkPos.asLong(sighting.pos()))
                    && permittedPosition(ctx, sighting.pos())) {
                result.add(new Candidate(sighting, null));
            } else if (level.areEntitiesLoaded(ChunkPos.asLong(sighting.pos()))) {
                data.forgetTeamAnimal(ctx.goal(), sighting.uuid());
            }
        }
        return result.stream().sorted(Comparator.<Candidate>comparingInt(candidate -> candidate.live() == null ? 1 : 0)
                .thenComparingDouble(candidate -> ctx.maid().distanceToSqr(candidate.position().getCenter()))
                .thenComparing(candidate -> candidate.sighting().uuid())).toList();
    }

    private static boolean permittedPosition(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        return ctx.level().isInWorldBounds(pos) && ctx.level().getWorldBorder().isWithinBounds(pos)
                && ctx.maid().isWithinRestriction(pos) && ctx.level().mayInteract(ctx.owner(), pos);
    }

    /** One asynchronous disk lookup or entity-ready ticket per dimension. Pages advance once per order. */
    void probe(AgentGoalService.BackgroundContext ctx) {
        if (!enabled(ctx)) return;
        var level = ctx.level();
        var source = level.getChunkSource();
        var active = PROBES.get(level);
        if (active != null) {
            long elapsed = ctx.now() - active.started();
            if (active.ticket()) {
                if (elapsed < PROBE_TIMEOUT && !level.areEntitiesLoaded(active.chunk().toLong())) return;
                // Leave the short lease in place after a successful read so the next query can see the entities.
                if (!level.areEntitiesLoaded(active.chunk().toLong())) {
                    source.removeRegionTicket(PROBE, active.chunk(), 1, active.chunk());
                }
            } else if (elapsed < PROBE_TIMEOUT) {
                if (!active.disk().isDone()) return;
                if (!active.disk().isCompletedExceptionally()) {
                    var tag = active.disk().join();
                    if (tag.isPresent() && ChunkStatus.byName(tag.get().getString("Status")) == ChunkStatus.FULL
                            && !level.areEntitiesLoaded(active.chunk().toLong())) {
                        source.addRegionTicket(PROBE, active.chunk(), 1, active.chunk());
                        PROBES.put(level, new Probe(active.chunk(), active.disk(), ctx.now(), true));
                        return;
                    }
                }
            }
            PROBES.remove(level);
        }
        if (ctx.now() < nextProbe) return;
        if (frontier.isEmpty()) {
            var center = new ChunkPos(ctx.goal().origin().position());
            frontier = ChunkPos.rangeClosed(center, PROBE_RADIUS)
                    .sorted(Comparator.comparingInt(pos -> AgentNativeGeometry.chunkDistanceSquared(center, pos))).toList();
        }
        for (int skipped = 0; skipped < 16 && nextPage < frontier.size(); skipped++) {
            var page = frontier.get(nextPage++);
            var middle = new BlockPos(page.getMiddleBlockX(), ctx.maid().getBlockY(), page.getMiddleBlockZ());
            if (!permittedPosition(ctx, middle) || level.areEntitiesLoaded(page.toLong())) continue;
            nextProbe = ctx.now() + 24;
            if (source.getChunkNow(page.x, page.z) != null) {
                source.addRegionTicket(PROBE, page, 1, page);
                PROBES.put(level, new Probe(page, null, ctx.now(), true));
            } else {
                PROBES.put(level, new Probe(page, source.chunkMap.read(page), ctx.now(), false));
            }
            return;
        }
    }
}
