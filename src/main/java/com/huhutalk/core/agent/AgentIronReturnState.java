package com.huhutalk.core.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.List;

/** The owning goal supplies the maid, owner, dimension and original request. */
record AgentIronReturnState(String goalId, BlockPos target, List<BlockPos> trail, int backpackBefore,
                            JsonObject productionReceipt, Phase phase, String reason, boolean gainPresent) {
    static final int MAX_STANDS = 2048;
    enum Phase { RETURNING, ARRIVED, INTERRUPTED }

    AgentIronReturnState {
        trail = List.copyOf(trail);
    }

    static void recordStand(List<BlockPos> trail, BlockPos feet) {
        int past = trail.lastIndexOf(feet);
        if (past >= 0) {
            trail.subList(past + 1, trail.size()).clear();
        } else {
            if (trail.size() == MAX_STANDS) trail.removeFirst();
            trail.add(feet.immutable());
        }
    }

    boolean matches(AgentGoal goal) { return goal != null && goalId.equals(goal.id()); }
    boolean returning() { return phase == Phase.RETURNING; }
    boolean hasBackpackGain(int currentCount) { return gainPresent && currentCount > backpackBefore; }

    // Only first-iron production places a furnace before generating this collection receipt.
    BlockPos productionFurnace() {
        if (!AgentGoalService.hasFirstIronReceipt(this)) return null;
        var receipt = productionReceipt.getAsJsonObject("production").getAsJsonObject("furnace");
        if (!new JsonPrimitive("smelted").equals(receipt.get("status"))) return null;
        var position = receipt.get("furnace");
        if (position == null || !position.isJsonObject()) return null;
        var coordinates = position.getAsJsonObject();
        if (!coordinates.has("x") || !coordinates.has("y") || !coordinates.has("z")) return null;
        try {
            return new BlockPos(Integer.parseInt(coordinates.get("x").toString()),
                    Integer.parseInt(coordinates.get("y").toString()), Integer.parseInt(coordinates.get("z").toString()));
        } catch (NumberFormatException malformedReceipt) {
            return null;
        }
    }

    AgentIronReturnState retarget(BlockPos newTarget, String why) {
        if (target.equals(newTarget) && reason.equals(why)) return this;
        return new AgentIronReturnState(goalId, newTarget, trail, backpackBefore, productionReceipt, phase, why, gainPresent);
    }

    AgentIronReturnState advance(int remaining) {
        return new AgentIronReturnState(goalId, target, trail.subList(0, remaining), backpackBefore,
                productionReceipt, phase, reason, gainPresent);
    }

    AgentIronReturnState finish(Phase terminal, String why) {
        return new AgentIronReturnState(goalId, target, List.of(), backpackBefore, productionReceipt,
                terminal, why, gainPresent);
    }

    AgentIronReturnState loseGain() {
        return new AgentIronReturnState(goalId, target, List.of(), backpackBefore, productionReceipt,
                returning() ? Phase.INTERRUPTED : phase, "backpack_gain_missing", false);
    }

    JsonObject observation(int currentCount) {
        JsonObject result = new JsonObject();
        result.addProperty("status", phase.name().toLowerCase(java.util.Locale.ROOT));
        result.addProperty("reason", reason);
        result.addProperty("item", "minecraft:iron_ingot");
        result.addProperty("unsent_in_backpack", hasBackpackGain(currentCount) ? 1 : 0);
        result.addProperty("handoff", "manual_backpack");
        JsonObject pos = new JsonObject();
        pos.addProperty("x", target.getX());
        pos.addProperty("y", target.getY());
        pos.addProperty("z", target.getZ());
        result.add("owner_target", pos);
        return result;
    }

    CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putString("goal", goalId);
        tag.putLong("target", target.asLong());
        tag.putLongArray("trail", trail.stream().mapToLong(BlockPos::asLong).toArray());
        tag.putInt("backpack_before", backpackBefore);
        tag.putString("production_receipt", productionReceipt.toString());
        tag.putString("phase", phase.name());
        tag.putString("reason", reason);
        tag.putBoolean("gain_present", gainPresent);
        return tag;
    }

    static AgentIronReturnState load(CompoundTag tag) {
        if (tag.getString("goal").isBlank() || !tag.contains("target", Tag.TAG_LONG)
                || !tag.contains("trail", Tag.TAG_LONG_ARRAY) || !tag.contains("backpack_before", Tag.TAG_INT)
                || !tag.contains("gain_present", Tag.TAG_BYTE) || tag.getInt("backpack_before") < 0) return null;
        long[] storedTrail = tag.getLongArray("trail");
        if (storedTrail.length > MAX_STANDS) return null;
        List<BlockPos> trail = new ArrayList<>(storedTrail.length);
        for (long feet : storedTrail) trail.add(BlockPos.of(feet));
        try {
            var receipt = JsonParser.parseString(tag.getString("production_receipt"));
            if (!receipt.isJsonObject()) return null;
            return new AgentIronReturnState(tag.getString("goal"), BlockPos.of(tag.getLong("target")), trail,
                    tag.getInt("backpack_before"), receipt.getAsJsonObject(),
                    Phase.valueOf(tag.getString("phase")), tag.getString("reason"), tag.getBoolean("gain_present"));
        } catch (IllegalArgumentException | JsonParseException invalid) {
            return null;
        }
    }
}
