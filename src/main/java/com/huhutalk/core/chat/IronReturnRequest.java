package com.huhutalk.core.chat;

import java.util.regex.Pattern;

/** Matches an entire current owner message. Quoted, reported and compound sentences do not authorize delivery. */
final class IronReturnRequest {
    private static final String PRODUCT = "(?:这(?:次|一趟)(?:的)?(?:产物|铁锭|东西)|刚(?:炼|烧|做)好?的铁锭|那(?:块|个)?铁锭|铁锭|东西|产物)";
    private static final String SEND = "(?:发送|发|传)(?:给)?我";
    private static final Pattern REQUEST = Pattern.compile(
            "(?:请|麻烦|可以|能不能)?\\s*(?:你)?\\s*(?:在)?(?:返程(?:半路|路上|途中)?|回(?:来|程)(?:的)?(?:路上|途中)|路上)?"
                    + "\\s*[,，]?\\s*(?:(?:先|提前)\\s*(?:把|将)\\s*" + PRODUCT + "\\s*" + SEND
                    + "|(?:把|将)\\s*" + PRODUCT + "\\s*(?:先|提前)\\s*" + SEND
                    + "|(?:先|提前)\\s*" + SEND + "\\s*" + PRODUCT + ")"
                    + "\\s*(?:吧|好吗|可以吗|吗)?[。！!？?]?",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern CARGO_REQUEST = Pattern.compile(
            "(?:请|麻烦)?\\s*(?:先|提前)\\s*(?:把|将)\\s*(?<item>[^，,。！!？?；;、\\r\\n]+?)\\s*"
                    + SEND + "\\s*(?:吧|好吗|可以吗|吗)?[。！!？?]?",
            Pattern.UNICODE_CHARACTER_CLASS);

    private IronReturnRequest() {}

    static boolean matches(String message) {
        return message != null && REQUEST.matcher(message.strip()).matches();
    }

    static String cargoItem(String message) {
        var match = CARGO_REQUEST.matcher(message.strip());
        if (!match.matches()) return null;
        String label = match.group("item").strip();
        if (label.matches("(?:这|那)(?:本|张)?附魔书")) return com.huhutalk.core.agent.AgentBookOrder.ITEM;
        return com.huhutalk.core.social.GroupTeamDelegation.explicitCargoItem(label);
    }
}
