package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Predicate;

public final class AgentCropAction {
    private static final int RADIUS = 8;
    static final List<String> CULTIVATED_PRODUCTS = List.of("minecraft:wheat", "minecraft:carrot",
            "minecraft:potato", "minecraft:beetroot");

    private AgentCropAction() {}

    static String product(BlockState state) {
        if (state.is(Blocks.WHEAT)) return "minecraft:wheat";
        if (state.is(Blocks.CARROTS)) return "minecraft:carrot";
        if (state.is(Blocks.POTATOES)) return "minecraft:potato";
        if (state.is(Blocks.BEETROOTS)) return "minecraft:beetroot";
        return null;
    }

    public static String seedFor(String product) {
        return switch (product) {
            case "minecraft:wheat" -> "minecraft:wheat_seeds";
            case "minecraft:beetroot" -> "minecraft:beetroot_seeds";
            case "minecraft:carrot", "minecraft:potato" -> product;
            default -> null;
        };
    }

    static BlockState plantedState(net.minecraft.world.item.ItemStack stack) {
        var items = stack.getItem();
        if (items == net.minecraft.world.item.Items.WHEAT_SEEDS) return Blocks.WHEAT.defaultBlockState();
        if (items == net.minecraft.world.item.Items.BEETROOT_SEEDS) return Blocks.BEETROOTS.defaultBlockState();
        if (items == net.minecraft.world.item.Items.CARROT) return Blocks.CARROTS.defaultBlockState();
        if (items == net.minecraft.world.item.Items.POTATO) return Blocks.POTATOES.defaultBlockState();
        return null;
    }

    static String harvestProduct(BlockState state) {
        if (state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)) return "minecraft:wheat_seeds";
        if (state.is(Blocks.HAY_BLOCK)) return "minecraft:hay_block";
        return product(state);
    }

    static boolean mature(BlockState state) {
        return !(state.getBlock() instanceof CropBlock crop) || crop.isMaxAge(state);
    }

    static boolean hasNearbyWater(ServerLevel level, BlockPos soil) {
        for (BlockPos pos : BlockPos.betweenClosed(soil.offset(-4, 0, -4), soil.offset(4, 1, 4))) {
            if (AgentNavigation.isChunkLoaded(level, pos) && level.getFluidState(pos).is(FluidTags.WATER)) return true;
        }
        return false;
    }

    static int age(BlockState state) {
        return state.getBlock() instanceof CropBlock crop ? crop.getAge(state) : 0;
    }

    static int maxAge(BlockState state) {
        return state.getBlock() instanceof CropBlock crop ? crop.getMaxAge() : 0;
    }

    static int cropCrowding(ServerLevel level, BlockPos crop) {
        int neighbors = 0;
        for (var pos : BlockPos.betweenClosed(crop.offset(-1, 0, -1), crop.offset(1, 0, 1))) {
            if (AgentNavigation.isChunkLoaded(level, pos) && product(level.getBlockState(pos)) != null) neighbors++;
        }
        return neighbors;
    }

    static boolean hasRandomTicks(ServerLevel level, BlockPos pos) {
        var chunk = new net.minecraft.world.level.ChunkPos(pos);
        if (level.getGameRules().getInt(net.minecraft.world.level.GameRules.RULE_RANDOMTICKING) <= 0
                || !level.shouldTickBlocksAt(chunk.toLong())) return false;
        if (level.getForcedChunks().contains(chunk.toLong())) return true;
        return level.isNaturalSpawningAllowed(chunk) && level.players().stream().anyMatch(player -> {
            double dx = player.getX() - (chunk.getMiddleBlockX() + 0.5);
            double dz = player.getZ() - (chunk.getMiddleBlockZ() + 0.5);
            return !player.isSpectator() && dx * dx + dz * dz < 128 * 128;
        });
    }

    static boolean cultivable(BlockState soil) {
        return soil.is(Blocks.FARMLAND) || soil.is(Blocks.GRASS_BLOCK) || soil.is(Blocks.DIRT);
    }

    static boolean canClearSnow(ServerLevel level, BlockPos snow) {
        var soil = snow.below();
        return cultivable(level.getBlockState(soil)) && level.getBlockState(snow.above()).isAir()
                && hasRandomTicks(level, soil) && hasNearbyWater(level, soil);
    }

    static boolean plantingSite(ServerLevel level, BlockPos soil) {
        var above = level.getBlockState(soil.above());
        return cultivable(level.getBlockState(soil)) && (above.isAir() || above.is(Blocks.SNOW))
                && (level.canSeeSky(soil.above()) || level.getRawBrightness(soil.above(), 0) >= 9)
                && hasRandomTicks(level, soil) && hasNearbyWater(level, soil);
    }

    static boolean fieldSite(ServerLevel level, BlockPos soil, String product) {
        if (!AgentNavigation.isChunkLoaded(level, soil)) return false;
        var cover = level.getBlockState(soil.above());
        if (cover.isAir() || cover.is(Blocks.SNOW)) return plantingSite(level, soil);
        return product.equals(product(cover)) && level.getBlockState(soil).is(Blocks.FARMLAND);
    }

    static boolean visible(ServerLevel level, EntityMaid maid, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.getWorldBorder().isWithinBounds(pos)
                && AgentNavigation.isChunkLoaded(level, pos) && maid.isWithinRestriction(pos)
                && AgentToolUse.hit(level, maid, maid.getEyePosition(), pos, null, RADIUS) != null;
    }

    static List<BlockPos> nearby(ServerLevel level, EntityMaid maid, Predicate<BlockState> matches) {
        return nearby(level, maid, (pos, state) -> matches.test(state));
    }

    static List<BlockPos> nearby(ServerLevel level, EntityMaid maid,
                                 java.util.function.BiPredicate<BlockPos, BlockState> matches) {
        var feet = maid.blockPosition();
        var candidates = new ArrayList<BlockPos>();
        for (var pos : BlockPos.betweenClosed(feet.offset(-RADIUS, -3, -RADIUS), feet.offset(RADIUS, 3, RADIUS))) {
            if (AgentNavigation.isChunkLoaded(level, pos) && matches.test(pos, level.getBlockState(pos))
                    && visible(level, maid, pos)) candidates.add(pos.immutable());
        }
        candidates.sort(Comparator.comparingDouble(feet::distSqr));
        return candidates;
    }

    static void appendObserved(StringBuilder json, ServerLevel level, EntityMaid maid) {
        record Source(String block, String product, String stage) {}
        var sources = new LinkedHashMap<Source, List<BlockPos>>();
        for (var pos : nearby(level, maid, state -> harvestProduct(state) != null)) {
            var state = level.getBlockState(pos);
            String block = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            String stage = state.getBlock() instanceof CropBlock ? mature(state) ? "mature" : "growing" : "wild_or_stored";
            sources.computeIfAbsent(new Source(block, harvestProduct(state), stage), key -> new ArrayList<>()).add(pos);
        }
        var rows = new JsonArray();
        sources.forEach((source, positions) -> {
            var row = new JsonObject();
            row.addProperty("block", source.block());
            row.addProperty("maturity", source.stage());
            row.addProperty("count", positions.size());
            row.addProperty("potential_item", source.product());
            row.addProperty("mature", !"growing".equals(source.stage()));
            row.addProperty("produce", source.product());
            row.addProperty("drop", "minecraft:wheat_seeds".equals(source.product()) ? "chance" : "native_loot");
            row.addProperty("tool", "none_required");
            row.addProperty("path", "visible; reach and protection checked by native interaction");
            var nearest = positions.getFirst();
            row.addProperty("x", nearest.getX());
            row.addProperty("y", nearest.getY());
            row.addProperty("z", nearest.getZ());
            rows.add(row);
        });
        json.append(",\"observed_crops\":").append(rows);
    }
}
