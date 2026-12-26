package com.huhutalk.core.social;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** One instance per loaded world, owned by SocialPolicyStore. */
final class GroupEventBudget {
    private static final Gson JSON = new Gson();
    private final Path file;
    private State state;
    private final java.util.function.Supplier<SocialPolicyStore.Controls> controls;

    record Ticket(UUID event, UUID group, String day) {}
    enum Status { HELD, USED, ENDED }
    record Entry(Ticket ticket, UUID request, Status status) {}
    record State(int limit, Map<UUID, Entry> entries) {}
    record Balance(int limit, long used, long remaining) {}

    GroupEventBudget(Path world) {
        this(world, () -> SocialPolicyStore.Controls.DEFAULT);
    }

    GroupEventBudget(Path world, java.util.function.Supplier<SocialPolicyStore.Controls> controls) {
        this.controls = Objects.requireNonNull(controls);
        file = world.resolve("huhutalk-group-event-budget.json");
    }

    static String utcDay(long now) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(now), ZoneOffset.UTC).toString();
    }

    private static final int DEFAULT_LIMIT = com.huhutalk.common.chat.WorldBudgetPreset.DAILY.events(0);

    private State state() throws IOException {
        if (state == null) {
            try {
                state = JSON.fromJson(Files.readString(file), State.class);
                if (state == null || state.limit() < 0 || state.entries() == null
                        || state.entries().entrySet().stream().anyMatch(row -> !valid(row.getKey(), row.getValue()))) {
                    state = null;
                    throw new IOException("Invalid group event budget");
                }
            } catch (java.nio.file.NoSuchFileException absent) {
                state = new State(DEFAULT_LIMIT, Map.of());
            } catch (com.google.gson.JsonParseException invalid) {
                throw new IOException("Invalid group event budget", invalid);
            }
        }
        return state;
    }

    private static boolean valid(UUID id, Entry entry) {
        if (entry == null || entry.ticket() == null || entry.status() == null) return false;
        var ticket = entry.ticket();
        return id != null && id.equals(ticket.event()) && ticket.group() != null && ticket.day() != null
                && (entry.status() != Status.USED || entry.request() != null);
    }

    synchronized Balance balance(long now) throws IOException {
        return balance(now, null);
    }

    /** Projects committed replies into the balance without persisting recovery. */
    synchronized Balance balance(long now, GroupChatStore chat) throws IOException {
        var current = state();
        String day = utcDay(now);
        long used = 0;
        long held = 0;
        for (var entry : current.entries().values()) {
            if (!entry.ticket().day().equals(day)) continue;
            if (entry.status() == Status.USED) used++;
            if (entry.status() == Status.HELD) {
                if (chat != null && entry.request() != null
                        && chat.hasCommittedPublicReply(entry.ticket().group(), entry.request())) used++;
                else held++;
            }
        }
        var c = controls.get();
        long net = Math.max(0, used - (c.resetDay() == Math.floorDiv(now, 86_400_000L) ? c.eventBase() : 0));
        long remaining = current.limit() > 0 && c.unlimited() ? Long.MAX_VALUE : Math.max(0, current.limit() - net - held);
        return new Balance(current.limit(), net, remaining);
    }

    synchronized boolean resetEligible() throws IOException {
        return state().limit() > 0 && state().entries().values().stream().noneMatch(e -> e.status() == Status.HELD);
    }

    synchronized boolean hasPending() throws IOException {
        return state().entries().values().stream().anyMatch(e -> e.status() == Status.HELD);
    }

    synchronized long grossUsed(long now) throws IOException {
        String day = utcDay(now);
        return state().entries().values().stream().filter(e -> e.status() == Status.USED && e.ticket().day().equals(day)).count();
    }

    synchronized boolean unlimited() { return controls.get().unlimited(); }

    synchronized void setLimit(int limit) throws IOException {
        if (limit < 0) throw new IllegalArgumentException("Negative event limit");
        if (controls.get().unlimited()) throw new IllegalStateException("Restore world limits before editing them");
        save(new State(limit, state().entries()));
    }

    /** Reserve once per opportunity. After a restart, recover receipts before admitting new opportunities. */
    synchronized Ticket reserve(UUID event, UUID group, long now) throws IOException {
        Objects.requireNonNull(event);
        Objects.requireNonNull(group);
        if (state().entries().containsKey(event) || balance(now).remaining() == 0) return null;
        var ticket = new Ticket(event, group, utcDay(now));
        update(new Entry(ticket, null, Status.HELD));
        return ticket;
    }

    /** Bind the unique request for the first public action before attempting its group-store write. */
    synchronized boolean bind(Ticket ticket, UUID request) throws IOException {
        Objects.requireNonNull(request);
        var entry = find(ticket);
        if (entry == null || entry.status() != Status.HELD) return false;
        if (entry.request() != null) return entry.request().equals(request);
        if (state().entries().values().stream().anyMatch(other ->
                ticket.group().equals(other.ticket().group()) && request.equals(other.request()))) return false;
        update(new Entry(ticket, request, Status.HELD));
        return true;
    }

    /**
     * Recover positive receipts at any time. A missing receipt releases a bound ticket
     * only after the caller has definitively closed the attempt and excluded later writes.
     */
    synchronized void reconcile(Ticket ticket, GroupChatStore chat, boolean attemptClosed) throws IOException {
        var entry = find(ticket);
        if (entry == null || entry.status() != Status.HELD) return;
        UUID request = entry.request();
        if (request != null && chat.hasCommittedPublicReply(ticket.group(), request)) {
            update(new Entry(ticket, request, Status.USED));
        } else if (attemptClosed) {
            update(new Entry(ticket, request, Status.ENDED));
        }
    }

    synchronized void recover(GroupChatStore chat) throws IOException {
        for (Entry entry : state().entries().values()) {
            if (entry.status() == Status.HELD && entry.request() != null) {
                reconcile(entry.ticket(), chat, false);
            }
        }
    }

    synchronized void closeInterrupted(GroupChatStore chat) throws IOException {
        for (Entry entry : state().entries().values()) {
            if (entry.status() == Status.HELD) reconcile(entry.ticket(), chat, true);
        }
    }

    private Entry find(Ticket ticket) throws IOException {
        var entry = state().entries().get(ticket.event());
        return entry != null && entry.ticket().equals(ticket) ? entry : null;
    }

    private void update(Entry entry) throws IOException {
        var current = state();
        var entries = new HashMap<>(current.entries());
        entries.put(entry.ticket().event(), entry);
        save(new State(current.limit(), entries));
    }

    private void save(State next) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "group-event-budget-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(next));
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            state = next;
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
