package com.huhutalk.core.agent;

/** 工具结果使用的有界 JSON 片段构造器；不引入第三方 JSON 运行时。 */
final class AgentGoalJson {

    private AgentGoalJson() {
    }

    static String escape(String value) {
        if (value == null) {
            return "unknown";
        }
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    static String error(String reason) {
        return "{\"ok\":false,\"reason\":\"" + escape(reason) + "\"}";
    }

    static String error(String reason, String goalId) {
        return "{\"ok\":false,\"reason\":\"" + escape(reason)
                + "\",\"goal_id\":\"" + escape(goalId) + "\"}";
    }
}
