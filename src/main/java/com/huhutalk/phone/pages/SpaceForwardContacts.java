package com.huhutalk.phone.pages;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

final class SpaceForwardContacts {
    record Row(UUID id, String name) {}

    private SpaceForwardContacts() {}

    static List<Row> merge(UUID self, List<Row> saved, List<Row> recent, List<Row> online) {
        var rows = new LinkedHashMap<UUID, Row>();
        saved.forEach(row -> rows.put(row.id(), row));
        recent.forEach(row -> rows.putIfAbsent(row.id(), row));
        online.forEach(row -> rows.put(row.id(), row));
        rows.remove(self);
        return rows.values().stream()
                .sorted(Comparator.comparing(Row::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Row::id))
                .toList();
    }
}
