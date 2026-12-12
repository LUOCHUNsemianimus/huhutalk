package com.huhutalk.core.agent;

import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

/** Single-cell authorization from the original phone request. */
record AgentSingleBlockOrder(AgentReachInteract.Interaction interaction, String block, BlockPos target) {
    private static final String COORDINATE = "(-?[0-9]{1,8})";
    private static final Pattern REQUEST = Pattern.compile(
            "(?:请\\s*)?(放置|破坏)\\s+(\\S+)\\s+" + COORDINATE + "\\s+" + COORDINATE + "\\s+" + COORDINATE);

    static boolean startsWithCommand(String request) {
        String text = request.strip();
        if (text.startsWith("请")) {
            text = text.substring(1).stripLeading();
        }
        return text.startsWith("放置") || text.startsWith("破坏");
    }

    static AgentSingleBlockOrder parse(String request) {
        if (request == null) {
            return null;
        }
        var matcher = REQUEST.matcher(request.strip());
        if (!matcher.matches()) {
            return null;
        }
        boolean place = "放置".equals(matcher.group(1));
        String requested = switch (matcher.group(2)) {
            case "圆石" -> "minecraft:cobblestone";
            case "石头" -> "minecraft:stone";
            case "木板", "橡木木板" -> "minecraft:oak_planks";
            case "钻石块" -> "minecraft:diamond_block";
            case "铁块" -> "minecraft:iron_block";
            default -> matcher.group(2);
        };
        ResourceLocation id = ResourceLocation.tryParse(requested);
        if (id == null) {
            return null;
        }
        var target = new BlockPos(Integer.parseInt(matcher.group(3)),
                Integer.parseInt(matcher.group(4)), Integer.parseInt(matcher.group(5)));
        return new AgentSingleBlockOrder(place ? AgentReachInteract.Interaction.PLACE_BLOCK
                : AgentReachInteract.Interaction.BREAK_BLOCK, id.toString(), target);
    }

    boolean authorizes(AgentReachInteract.Interaction requested, String type, BlockPos position) {
        return interaction == requested && block.equals(type) && target.equals(position);
    }

    String completionReason() {
        return interaction == AgentReachInteract.Interaction.PLACE_BLOCK ? "block_placed" : "block_broken";
    }

    static void appendObservation(StringBuilder json, AgentGoal goal) {
        AgentSingleBlockOrder order = parse(goal.requestText());
        if (order == null) {
            return;
        }
        boolean verified = goal.status() == AgentGoal.Status.COMPLETED
                && order.completionReason().equals(goal.statusReason());
        json.append(",\"single_block_order\":{\"interaction\":\"").append(order.interaction().id())
                .append("\",\"block\":\"").append(order.block())
                .append("\",\"x\":").append(order.target().getX())
                .append(",\"y\":").append(order.target().getY())
                .append(",\"z\":").append(order.target().getZ())
                .append(",\"effect_verified\":").append(verified).append('}');
    }
}
