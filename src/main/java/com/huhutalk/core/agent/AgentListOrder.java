package com.huhutalk.core.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class AgentListOrder {
    private AgentListOrder() {}

    static <T> List<T> reverseCopy(List<T> sequence) {
        var reversed = new ArrayList<>(sequence);
        Collections.reverse(reversed);
        return reversed;
    }
}
