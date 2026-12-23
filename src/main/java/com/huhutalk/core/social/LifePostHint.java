package com.huhutalk.core.social;

import java.util.Set;

/** A deliberately small, non-textual summary of a published space post. */
public record LifePostHint(String topic, String angle, boolean photo) {
    private static final Set<String> TOPICS = Set.of("unknown", "work", "arrival", "photo", "mixed");
    private static final Set<String> OUTPUTS = Set.of("craft_output", "smelt_output", "gather_output",
            "harvest_output", "item_picked_up");
    private static final Set<String> ANGLES = Set.of("unknown", "achievement", "feeling", "humor", "plan",
            "reflection", "invitation");
    private static final Set<String> ITEMS = Set.of(
            "minecraft:wheat", "minecraft:wheat_seeds", "minecraft:carrot", "minecraft:potato",
            "minecraft:beetroot", "minecraft:beetroot_seeds", "minecraft:pumpkin", "minecraft:melon_slice",
            "minecraft:sugar_cane", "minecraft:cocoa_beans", "minecraft:bread", "minecraft:cookie",
            "minecraft:cake", "minecraft:pumpkin_pie", "minecraft:baked_potato",
            "minecraft:sugar", "minecraft:egg", "minecraft:milk_bucket", "minecraft:iron_ingot",
            "minecraft:gold_ingot", "minecraft:copper_ingot", "minecraft:netherite_ingot",
            "minecraft:coal", "minecraft:charcoal", "minecraft:diamond", "minecraft:emerald",
            "minecraft:lapis_lazuli", "minecraft:redstone", "minecraft:quartz", "minecraft:raw_iron",
            "minecraft:raw_gold", "minecraft:raw_copper", "minecraft:iron_pickaxe", "minecraft:stick");

    public LifePostHint {
        if (!validTopic(topic) || angle == null || !ANGLES.contains(angle)) throw new IllegalArgumentException("Invalid life post hint");
    }

    public record Recent(LifePostHint hint, String age) {
        public Recent {
            if (hint == null || age == null || !Set.of("just_now", "earlier", "today").contains(age)) {
                throw new IllegalArgumentException("Invalid recent life post");
            }
        }
    }

    static String normalizeAngle(String angle) {
        return angle != null && ANGLES.contains(angle) ? angle : "unknown";
    }

    private static boolean validTopic(String topic) {
        if (topic == null) return false;
        if (TOPICS.contains(topic)) return true;
        int separator = topic.indexOf('|');
        return separator > 0 && OUTPUTS.contains(topic.substring(0, separator))
                && validItem(topic.substring(separator + 1));
    }

    private static boolean validItem(String id) {
        return id != null && ITEMS.contains(id);
    }

    /** Returns no memory for a private or silent decision. */
    public static LifePostHint from(MaidLifeFacts.Batch batch, MaidLifeDecision.Decision decision) {
        if (batch == null || decision == null || decision.outlet() != MaidLifeDecision.Outlet.SPACE) return null;
        boolean photo = "space_photo".equals(decision.photo());
        String topic = "unknown";
        boolean output = batch.reasons().contains(MaidLifeFacts.Reason.VERIFIED_OUTPUT) && !batch.outputs().isEmpty();
        int categories = (output ? 1 : 0) + (batch.hasObservedWork() ? 1 : 0)
                + (batch.reasons().contains(MaidLifeFacts.Reason.ARRIVAL) ? 1 : 0) + (photo ? 1 : 0);
        if (categories > 1 || batch.outputsTruncated() || (output && batch.outputs().size() != 1)) {
            topic = "mixed";
        } else if (output) {
            var item = batch.outputs().getFirst();
            if (item != null && item.kind() != null && item.item() != null) {
                String candidate = item.kind().name().toLowerCase(java.util.Locale.ROOT) + "|" + item.item().itemId();
                if (validTopic(candidate)) topic = candidate;
            }
        } else if (batch.hasObservedWork()) topic = "work";
        else if (batch.reasons().contains(MaidLifeFacts.Reason.ARRIVAL)) topic = "arrival";
        else if (photo) topic = "photo";
        return new LifePostHint(topic, normalizeAngle(decision.angle()), photo);
    }
}
