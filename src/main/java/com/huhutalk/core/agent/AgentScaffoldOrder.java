package com.huhutalk.core.agent;

import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;

/** Exact three-step authorization from the original request. */
record AgentScaffoldOrder(String block, BlockPos base, BlockPos platform) {
    private static final String COORDINATE = "(-?[0-9]{1,8})";
    private static final Pattern REQUEST = Pattern.compile("搭高三格\\s+(minecraft:cobblestone|minecraft:white_wool)\\s+"
            + COORDINATE + "\\s+" + COORDINATE + "\\s+" + COORDINATE + "\\s+"
            + COORDINATE + "\\s+" + COORDINATE + "\\s+" + COORDINATE);

    static boolean startsWithCommand(String request) {
        return request != null && request.strip().startsWith("搭高三格");
    }

    static AgentScaffoldOrder parse(String request) {
        if (request == null) return null;
        var match = REQUEST.matcher(request.strip());
        if (!match.matches()) return null;
        BlockPos base = new BlockPos(Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3)),
                Integer.parseInt(match.group(4)));
        BlockPos platform = new BlockPos(Integer.parseInt(match.group(5)), Integer.parseInt(match.group(6)),
                Integer.parseInt(match.group(7)));
        if (platform.getY() != base.getY() + 3
                || Math.abs(platform.getX() - base.getX()) + Math.abs(platform.getZ() - base.getZ()) != 1) return null;
        return new AgentScaffoldOrder(match.group(1), base, platform);
    }
}
