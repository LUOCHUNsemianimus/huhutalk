package com.huhutalk.core.agent;

import com.huhutalk.core.social.GroupTeamDelegation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Shares physical-resource search time and destinations across the workers of one order. */
final class AgentLocationSearch {
    static final int SEARCH_TICKS = 3600;
    private static final int LOCAL_RANGE = 12;
    private static final int MAX_REMEMBERED = 128;
    private static final TicketType<String> RETURN_TICKET =
            TicketType.create("huhutalk_location_return", String::compareTo, 60);

    static final class Search {
        private int ticks;
        private long lastTick = Long.MIN_VALUE;
        private final Set<Long> announced = new LinkedHashSet<>();
        private final Set<Long> rejected = new LinkedHashSet<>();

        boolean advance(long now) {
            if (ticks >= SEARCH_TICKS || lastTick == now) return false;
            lastTick = now;
            ticks++;
            return true;
        }

        boolean ready() { return ticks >= SEARCH_TICKS; }

        int ticks() { return ticks; }

        int notices() { return announced.size(); }

        CompoundTag save() {
            var tag = new CompoundTag();
            tag.putInt("ticks", ticks);
            tag.putLong("last_tick", lastTick);
            tag.putLongArray("announced", announced.stream().mapToLong(Long::longValue).toArray());
            tag.putLongArray("rejected", rejected.stream().mapToLong(Long::longValue).toArray());
            return tag;
        }

        static Search load(CompoundTag tag) {
            var search = new Search();
            search.ticks = net.minecraft.util.Mth.clamp(tag.getInt("ticks"), 0, SEARCH_TICKS);
            search.lastTick = tag.getLong("last_tick");
            Arrays.stream(tag.getLongArray("announced")).limit(MAX_REMEMBERED).forEach(search.announced::add);
            Arrays.stream(tag.getLongArray("rejected")).limit(MAX_REMEMBERED).forEach(search.rejected::add);
            return search;
        }
    }

    record Trip(String item, BlockPos block, BlockPos stand, BlockPos departure, ResourceLocation dimension,
                long started, boolean walkingBack) {
        boolean teleported() { return departure != null; }

        Trip walkBack() { return new Trip(item, block, stand, departure, dimension, started, true); }

        CompoundTag save() {
            var tag = new CompoundTag();
            tag.putString("item", item);
            if (block != null) tag.putLong("block", block.asLong());
            tag.putLong("stand", stand.asLong());
            if (departure != null) tag.putLong("departure", departure.asLong());
            tag.putString("dimension", dimension.toString());
            tag.putLong("started", started);
            tag.putBoolean("walking_back", walkingBack);
            return tag;
        }

        static Trip load(CompoundTag tag) {
            var dimension = ResourceLocation.tryParse(tag.getString("dimension"));
            if (dimension == null || tag.getString("item").isEmpty()) return null;
            return new Trip(tag.getString("item"), tag.contains("block") ? BlockPos.of(tag.getLong("block")) : null,
                    BlockPos.of(tag.getLong("stand")),
                    tag.contains("departure") ? BlockPos.of(tag.getLong("departure")) : null, dimension,
                    tag.getLong("started"), tag.getBoolean("walking_back"));
        }
    }

    private record Site(BlockPos block, BlockPos stand) {}

    record TripAccess(BooleanSupplier permitsOuting, BiConsumer<String, String> receipt) {
        static TripAccess team(AgentGoalService.BackgroundContext ctx) {
            var server = ctx.level().getServer();
            return new TripAccess(
                    () -> GroupTeamDelegation.permitsLocationOuting(server, ctx.goal().id(), ctx.maid().getUUID()),
                    (type, detail) -> GroupTeamDelegation.recordReceipt(server, ctx.goal().id(),
                            ctx.maid().getUUID(), type, detail));
        }
    }

    private String active;
    private AgentMaterialQuery query;
    private String queryItem;
    private long queryRetry;

    void searching(String item) { active = item; }

    void pause() { active = null; }

    void tick(AgentGoalService.BackgroundContext ctx) {
        if (active == null || ctx.maid().hurtTime > 0) return;
        var data = data(ctx);
        if (data.locationSearch(ctx.goal(), active).advance(ctx.now())) data.setDirty();
    }

    void progress(AgentGoalService.BackgroundContext ctx, String item) {
        var search = data(ctx).locationSearch(ctx.goal(), item);
        if (search.ticks == 0) return;
        search.ticks = 0;
        data(ctx).setDirty();
    }

    boolean seek(AgentGoalService.BackgroundContext ctx, AgentLocationSource source, TripAccess access,
                 Predicate<BlockPos> walk) {
        if (ctx.goal().perceptionMode() != AgentGoal.PerceptionMode.UNLIMITED || !ctx.owner().mayBuild()) return false;
        var data = data(ctx);
        var trip = data.locationTrip(ctx.goal());
        if (trip != null && (trip.walkingBack() || !trip.item().equals(source.item()))) return false;
        var search = data.locationSearch(ctx.goal(), source.item());
        var feet = ctx.maid().blockPosition();
        if (trip != null && trip.block() != null) {
            if (feet.distSqr(trip.stand()) > 9 && ctx.now() - trip.started() < AgentSurfaceJourney.STALL_TICKS * 2L
                    && walk.test(trip.stand())) return true;
            if (search.rejected.size() < MAX_REMEMBERED) search.rejected.add(trip.block().asLong());
            data.putLocationTrip(ctx.goal(), trip.teleported()
                    ? new Trip(trip.item(), null, feet, trip.departure(), trip.dimension(), trip.started(), false) : null);
            access.receipt().accept("location_retry", source.item() + " @ " + trip.block().toShortString());
        }
        searching(source.item());
        var field = AgentSurfaceObservation.forTeam(ctx);
        var candidates = field.confirmedLocations(ctx, source);
        if (trip == null) {
            for (var block : candidates.stream().filter(pos -> feet.distSqr(pos) <= LOCAL_RANGE * LOCAL_RANGE)
                    .filter(pos -> !search.rejected.contains(pos.asLong())).limit(4).toList()) {
                var stand = standNear(ctx, block);
                if (stand != null && feet.distSqr(stand) > 9 && walk.test(stand)) return true;
            }
        }
        if (!search.ready()) return false;
        if (!access.permitsOuting().getAsBoolean()
                || !ctx.level().getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                || !ctx.level().getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS)) return false;

        var site = candidates.stream()
                .filter(block -> feet.distSqr(block) > LOCAL_RANGE * LOCAL_RANGE)
                .filter(block -> !search.rejected.contains(block.asLong()))
                .filter(block -> !data.locationReserved(ctx.goal(), block))
                .map(block -> new Site(block, standNear(ctx, block)))
                .filter(candidate -> candidate.stand() != null)
                .findFirst().orElse(null);
        if (site == null && source.kind() == AgentLocationSource.Kind.TERRAIN) {
            site = queryTerrain(ctx, source, search, feet);
        }
        if (site == null) {
            field.requestLocationProbe(ctx, source);
            return false;
        }

        BlockPos departure = trip == null ? null : trip.departure();
        boolean teleport = AgentFriendlyEncounter.enabled(ctx.level()) && safeStand(ctx, feet);
        if (departure == null && teleport) departure = feet;
        var next = new Trip(source.item(), site.block(), site.stand(), departure,
                ctx.level().dimension().location(), ctx.now(), false);
        data.putLocationTrip(ctx.goal(), next);
        if (search.notices() == 0) {
            search.announced.add(new ChunkPos(site.block()).toLong());
            data.setDirty();
            ctx.owner().sendSystemMessage(Component.translatable("huhutalk.agent.location.outing",
                    ctx.maid().getDisplayName(), BuiltInRegistries.ITEM.get(new ResourceLocation(source.item())).getDescription(),
                    site.stand().toShortString(), ctx.level().dimension().location().toString()));
            access.receipt().accept("location_outing", source.item() + " @ " + site.stand().toShortString()
                    + " dimension=" + next.dimension() + " search_ticks=" + search.ticks + " friendly=" + AgentFriendlyEncounter.enabled(ctx.level())
                    + " movement=" + (teleport ? "teleport" : "walk") + " model_requests=0");
        }
        pause();
        if (teleport) {
            move(ctx, site.stand());
            access.receipt().accept("location_arrived", source.item() + " @ " + site.stand().toShortString());
        } else {
            walk.test(site.stand());
        }
        return true;
    }

    private Site queryTerrain(AgentGoalService.BackgroundContext ctx, AgentLocationSource source, Search search,
                              BlockPos feet) {
        if (!source.item().equals(queryItem)) {
            query = null;
            queryRetry = 0;
            queryItem = source.item();
        }
        if (query == null || query.exhausted()) {
            if (ctx.now() < queryRetry) return null;
            var level = ctx.level();
            query = new AgentMaterialQuery(ctx.goal().id(), level, feet, source::matches, true, pos -> {
                var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                return chunk != null && Math.abs(chunk.getHeight(Heightmap.Types.OCEAN_FLOOR,
                        pos.getX() & 15, pos.getZ() & 15) - pos.getY()) <= 3;
            }, new ChunkPos(feet), 4, true);
            queryRetry = ctx.now() + 200;
        }
        var block = query.next(feet, ctx.now());
        if (block == null || feet.distSqr(block) <= LOCAL_RANGE * LOCAL_RANGE || search.rejected.contains(block.asLong())
                || data(ctx).locationReserved(ctx.goal(), block) || !ctx.maid().isWithinRestriction(block)
                || !AgentNavigation.isChunkLoaded(ctx.level(), block) || !ctx.level().mayInteract(ctx.owner(), block)
                || !source.matches(ctx.level().getBlockState(block))) return null;
        var stand = standNear(ctx, block);
        return stand == null ? null : new Site(block, stand);
    }

    private static BlockPos standNear(AgentGoalService.BackgroundContext ctx, BlockPos block) {
        return AgentReachInteract.standCandidates(ctx.level(), block, false, ctx.maid().getEyeHeight(), ctx.maid(), null)
                .stream().filter(stand -> !stand.equals(block.above()) && safeStand(ctx, stand))
                .min(Comparator.comparingDouble(block::distSqr)).orElse(null);
    }

    static BlockPos woodStand(AgentGoalService.BackgroundContext ctx, BlockPos block) {
        var level = ctx.level();
        return AgentReachInteract.standCandidates(level, block, false, ctx.maid().getEyeHeight(), ctx.maid(), null)
                .stream().filter(stand -> stand.getY() <= block.getY() && safeStand(ctx, stand))
                .filter(stand -> !level.getBlockState(stand.below()).is(net.minecraft.tags.BlockTags.LEAVES)
                        && !level.getBlockState(stand.below()).is(net.minecraft.tags.BlockTags.LOGS))
                .min(Comparator.comparingDouble(ctx.maid().blockPosition()::distSqr)).orElse(null);
    }

    private static boolean safeStand(AgentGoalService.BackgroundContext ctx, BlockPos stand) {
        var level = ctx.level();
        var maid = ctx.maid();
        if (stand == null || !maid.isWithinRestriction(stand) || !level.mayInteract(ctx.owner(), stand)
                || !AgentScoutObservation.isUsableStand(level, stand)) return false;
        var body = maid.getBoundingBox().move(position(ctx, stand).subtract(maid.position()));
        return level.noCollision(maid, body)
                && level.getEntitiesOfClass(LivingEntity.class, body, other -> other != maid && other.isAlive()).isEmpty();
    }

    private static Vec3 position(AgentGoalService.BackgroundContext ctx, BlockPos stand) {
        return new Vec3(stand.getX() + 0.5, AgentScoutObservation.standHeight(ctx.level(), stand), stand.getZ() + 0.5);
    }

    private static void move(AgentGoalService.BackgroundContext ctx, BlockPos stand) {
        var point = position(ctx, stand);
        ctx.maid().teleportTo(point.x, point.y, point.z);
        ctx.maid().setDeltaMovement(Vec3.ZERO);
        ctx.maid().fallDistance = 0;
    }

    static boolean recall(MinecraftServer server, AgentGoalService.PerServer state, AgentGoal goal, Trip trip,
                          AgentGoalSavedData data) {
        var worker = goal.maidUuid();
        var owner = server.getPlayerList().getPlayer(goal.ownerUuid());
        var maid = AgentGoalService.findMaidForGoal(server, goal);
        long now = server.overworld().getGameTime();
        if (owner == null || maid == null || owner.level() != maid.level()) return true;
        if (AgentGoalService.invalidReasonForTick(goal, maid, server, now, true) != null) return false;
        var ctx = new AgentGoalService.BackgroundContext(goal, owner, maid, owner.serverLevel(), now);
        return walkBack(ctx, trip, () -> AgentGoalService.cancelLocationActions(state, worker, maid, now), () -> {
            if (!AgentWorkWalk.highPriorityAllowsYield(maid) || !ctx.level().isPositionEntityTicking(maid.blockPosition())) return;
            if (AgentDecisionLoop.statusFor(server, worker, goal.id()) == null) AgentDecisionLoop.onGoalBegun(server, goal, maid);
            AgentDecisionLoop.returnTeamWorker(ctx);
        });
    }

    static boolean walkBack(AgentGoalService.BackgroundContext ctx, Trip trip, Runnable stop, Runnable walk) {
        var data = data(ctx);
        var maid = ctx.maid();
        if (!trip.walkingBack()) {
            data.putLocationTrip(ctx.goal(), trip.walkBack());
            stop.run();
        }
        if (maid.onGround() && !AgentNativeGeometry.inLiquid(maid) && ctx.owner().distanceToSqr(maid) <= 9
                && AgentGoalDelivery.handoffVisible(maid, ctx.owner())) {
            data.putLocationTrip(ctx.goal(), null);
            return false;
        }
        walk.run();
        return true;
    }

    static boolean returnToDeparture(AgentGoalService.BackgroundContext ctx, TripAccess access) {
        var data = data(ctx);
        var trip = data.locationTrip(ctx.goal());
        if (trip == null || !trip.teleported() || trip.walkingBack() || !trip.dimension().equals(ctx.level().dimension().location())
                || !ctx.owner().mayBuild() || !AgentFriendlyEncounter.enabled(ctx.level()) || !access.permitsOuting().getAsBoolean()) return false;
        var departure = trip.departure();
        if (!safeStand(ctx, departure)) {
            if (!AgentNavigation.isChunkLoaded(ctx.level(), departure)) {
                ctx.level().getChunkSource().addRegionTicket(RETURN_TICKET, new ChunkPos(departure), 1, ctx.goal().id());
            }
            return false;
        }
        if (ctx.maid().blockPosition().distSqr(departure) > 4) move(ctx, departure);
        data.putLocationTrip(ctx.goal(), null);
        access.receipt().accept("location_return", departure.toShortString() + " dimension=" + trip.dimension());
        return true;
    }

    private static AgentGoalSavedData data(AgentGoalService.BackgroundContext ctx) {
        return AgentGoalSavedData.get(ctx.level().getServer());
    }

}
