package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

final class GroupEventBudget {
    private static final Gson JSON = new Gson();
    private static final int DEFAULT_LIMIT = 50;

    record Ticket(UUID event, UUID group, String day) {}
    record Balance(int limit, long used, long remaining) {}
    private enum Status { HELD, USED, ENDED }
    private record Entry(Ticket ticket, UUID request, Status status) {}
    private record Ledger(int limit, Map<UUID, Entry> entries) {}

    private final Path file;
    private Ledger ledger;

    GroupEventBudget(Path worldRoot) {
        file = worldRoot.resolve("huhutalk-group-event-budget.json");
    }

    static String utcDay(long now) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(now), ZoneOffset.UTC).toString();
    }

    synchronized Balance balance(long now) throws IOException {
        return balance(now, null);
    }

    /** Projects committed replies into the balance without persisting recovery. */
    synchronized Balance balance(long now, GroupChatStore chat) throws IOException {
        Ledger current = load();
        String day = utcDay(now);
        long used = 0;
        long held = 0;
        for (Entry entry : current.entries().values()) {
            if (day.equals(entry.ticket().day())) {
                if (entry.status() == Status.USED) used++;
                if (entry.status() == Status.HELD) {
                    boolean committed = chat != null && entry.request() != null
                            && chat.hasCommittedPublicReply(entry.ticket().group(), entry.request());
                    if (committed) used++;
                    else held++;
                }
            }
        }
        return new Balance(current.limit(), used, Math.max(0, current.limit() - used - held));
    }

    synchronized void setLimit(int limit) throws IOException {
        if (limit < 0) throw new IllegalArgumentException("Negative event limit");
        save(new Ledger(limit, load().entries()));
    }

    synchronized Ticket reserve(UUID event, UUID group, long now) throws IOException {
        Objects.requireNonNull(event);
        Objects.requireNonNull(group);
        if (load().entries().containsKey(event) || balance(now).remaining() == 0) return null;
        Ticket ticket = new Ticket(event, group, utcDay(now));
        replace(ticket, null, Status.HELD);
        return ticket;
    }

    synchronized boolean bind(Ticket ticket, UUID request) throws IOException {
        Objects.requireNonNull(request);
        Entry entry = load().entries().get(ticket.event());
        if (!heldBy(entry, ticket)) return false;
        if (entry.request() != null) return request.equals(entry.request());
        for (Entry existing : ledger.entries().values()) {
            if (ticket.group().equals(existing.ticket().group()) && request.equals(existing.request())) return false;
        }
        replace(ticket, request, Status.HELD);
        return true;
    }

    synchronized void reconcile(Ticket ticket, GroupChatStore chat, boolean attemptClosed) throws IOException {
        Entry entry = load().entries().get(ticket.event());
        if (!heldBy(entry, ticket)) return;
        if (entry.request() != null && chat.hasCommittedPublicReply(ticket.group(), entry.request())) {
            replace(ticket, entry.request(), Status.USED);
        } else if (attemptClosed) {
            replace(ticket, entry.request(), Status.ENDED);
        }
    }

    synchronized void recover(GroupChatStore chat) throws IOException {
        for (Entry entry : load().entries().values()) {
            if (entry.status() == Status.HELD && entry.request() != null) reconcile(entry.ticket(), chat, false);
        }
    }

    synchronized void closeInterrupted(GroupChatStore chat) throws IOException {
        for (Entry entry : load().entries().values()) {
            if (entry.status() == Status.HELD) reconcile(entry.ticket(), chat, true);
        }
    }

    private static boolean heldBy(Entry entry, Ticket ticket) {
        return entry != null && entry.status() == Status.HELD && entry.ticket().equals(ticket);
    }

    private Ledger load() throws IOException {
        if (ledger != null) return ledger;
        try {
            Ledger stored = JSON.fromJson(Files.readString(file), Ledger.class);
            if (stored == null || stored.limit() < 0 || stored.entries() == null) {
                throw new IOException("Invalid group event budget");
            }
            for (var row : stored.entries().entrySet()) {
                Entry entry = row.getValue();
                if (entry == null || entry.ticket() == null || entry.status() == null
                        || row.getKey() == null || !row.getKey().equals(entry.ticket().event())
                        || entry.ticket().group() == null || entry.ticket().day() == null
                        || (entry.status() == Status.USED && entry.request() == null)) {
                    throw new IOException("Invalid group event budget entry");
                }
            }
            ledger = stored;
        } catch (NoSuchFileException absent) {
            ledger = new Ledger(DEFAULT_LIMIT, Map.of());
        } catch (JsonParseException invalid) {
            throw new IOException("Invalid group event budget", invalid);
        }
        return ledger;
    }

    private void replace(Ticket ticket, UUID request, Status status) throws IOException {
        Ledger current = load();
        var entries = new HashMap<>(current.entries());
        entries.put(ticket.event(), new Entry(ticket, request, status));
        save(new Ledger(current.limit(), entries));
    }

    private void save(Ledger next) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "group-event-budget-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(next));
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            ledger = next;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
