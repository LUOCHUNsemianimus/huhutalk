package com.huhutalk.core.social;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Outcomes of actual transfers to a configured external storage target. */
public final class MaidStorageTasks {
    private MaidStorageTasks() {}

    public record Target(String dimension, int x, int y, int z) {}

    public record Transfer(int inserted, int remaining) {
        public Transfer {
            if (inserted < 0 || remaining < 0 || (inserted == 0 && remaining == 0)) {
                throw new IllegalArgumentException("Empty storage transfer");
            }
        }

        public Transfer plus(Transfer other) {
            return new Transfer(inserted + other.inserted(), remaining + other.remaining());
        }
    }

    public record Todo(UUID id, Target target, String item, long firstFailedAt, boolean notified) {
        Todo acknowledge() {
            return new Todo(id, target, item, firstFailedAt, true);
        }
    }

    static final class Journal {
        private final Map<String, Todo> active = new LinkedHashMap<>();

        private static String key(Target target, String item) {
            return target.dimension() + "/" + target.x() + "/" + target.y() + "/" + target.z() + "/" + item;
        }

        Todo observe(Target target, String item, Transfer transfer, long tick) {
            String key = key(target, item);
            if (transfer.remaining() == 0) return active.remove(key);
            return active.computeIfAbsent(key, ignored -> new Todo(UUID.randomUUID(), target, item, tick, false));
        }

        java.util.Collection<Todo> todos() {
            return active.values();
        }

        Todo lookup(Target target, String item) {
            return active.get(key(target, item));
        }

        boolean acknowledge(Todo todo) {
            return active.replace(key(todo.target(), todo.item()), todo, todo.acknowledge());
        }
    }
}
