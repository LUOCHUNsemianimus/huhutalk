package com.huhutalk.core.social;

import com.huhutalk.core.agent.AgentBookOrder;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.agent.AgentGoalService.TeamMaterialSlot;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** World-owned parent requests. Navigation and pending model requests are transient. */
final class GroupTeamLedger extends SavedData {
    static final int MODEL_LIMIT = 30;
    static final long TICKS_PER_MINUTE = 1200L;
    static final int MAX_MINUTES = (int) (com.huhutalk.core.agent.AgentGoal.MAX_TEAM_TTL_TICKS / TICKS_PER_MINUTE);
    private static final int AUDIT_LIMIT = 1024;
    private static final int UTF8_FORMAT = 1;

    static int configuredModelLimit() {
        int configured = Integer.getInteger("huhutalk.teamModelBudget", MODEL_LIMIT);
        return Math.clamp(configured, 1, 120);
    }
    private static final Gson JSON = new Gson();
    private final Map<UUID, Order> orders = new LinkedHashMap<>();
    private final Set<UUID> deliveredAnimals = new HashSet<>();

    record Worker(UUID stableId, UUID entity) {}
    record WorkerPosition(String dimension, long chunk) {}
    record WorkerChunk(ServerLevel level, ChunkPos chunk) {}
    record Assignment(Worker worker, String item, int quantity, String goal, int reported, UUID recipient) {
        Assignment withReported(int count) {
            return new Assignment(worker, item, quantity, goal, count, recipient);
        }
    }
    record Attempt(Worker worker, String item, String reason) {}
    record ProductionReadiness(boolean usableAxe, boolean ironPick, Map<String, Integer> supplies,
                               long area, List<Integer> terrain, int stations) {}
    record Station(String dimension, String block, long position) {}
    record StockClaim(UUID donor, TeamMaterialSlot slot, int count) {}
    record Reservation(String goal, String item, int quantity, int handedOver, long expires, int minimum,
                       List<StockClaim> stock, AgentBookOrder.Material material) {
        Reservation {
            stock = stock == null ? List.of() : List.copyOf(stock);
        }

        Reservation(String goal, String item, int quantity, int handedOver, long expires) {
            this(goal, item, quantity, handedOver, expires, 0, List.of(), null);
        }

        int remaining() { return quantity - handedOver; }
        Reservation credit(int moved) {
            return update(moved, stock);
        }

        Reservation update(int moved, List<StockClaim> stock) {
            return new Reservation(goal, item, quantity, handedOver + moved, expires, minimum, stock, material);
        }
    }

    static final class Order {
        final UUID id;
        final UUID group;
        final UUID owner;
        final long started;
        final List<Worker> roster;
        final Map<String, UUID> bindings = new LinkedHashMap<>();
        final Map<String, String> after = new LinkedHashMap<>();
        final Map<UUID, GroupTeamRoles.Role> roles = new LinkedHashMap<>();
        final Map<String, Integer> wanted = new LinkedHashMap<>();
        Map<String, Integer> bookLevels = Map.of();
        final Map<String, Integer> delivered = new LinkedHashMap<>();
        final Set<UUID> liveReceipts = new LinkedHashSet<>();
        String liveDimension;
        UUID liveTarget;
        final java.util.Set<String> cargoCredits = new java.util.LinkedHashSet<>();
        final java.util.Set<String> cargoArrivals = new java.util.LinkedHashSet<>();
        final java.util.Set<String> cargoPending = new java.util.HashSet<>();
        final Map<UUID, Assignment> work = new LinkedHashMap<>();
        final List<Attempt> attempts = new ArrayList<>();
        final Map<Attempt, ProductionReadiness> failedProduction = new LinkedHashMap<>();
        final java.util.Set<Attempt> recoveredProduction = new java.util.HashSet<>();
        final Map<UUID, Reservation> reservations = new LinkedHashMap<>();
        final Map<UUID, Map<String, Integer>> startingStock = new LinkedHashMap<>();
        final Map<UUID, Map<String, Integer>> cargo = new LinkedHashMap<>();
        final Map<UUID, WorkerPosition> workerPositions = new LinkedHashMap<>();
        final Map<UUID, WorkerChunk> workerChunks = new LinkedHashMap<>();
        final List<Station> stations = new ArrayList<>();
        long sequence;
        long duration = GroupTeamDelegation.TEAM_TTL_TICKS;
        boolean recalling;
        String fertilizerCrop;
        boolean fertilizerApplied;
        int modelCalls;
        int modelLimit = MODEL_LIMIT;
        final List<GroupTeamDelegation.Audit> audit = new ArrayList<>();

        void record(GroupTeamDelegation.Audit event) {
            if (audit.size() == AUDIT_LIMIT) audit.removeFirst();
            audit.add(event);
        }
        String terminal = "";
        boolean announced;
        UUID lastProgressReceipt;

        Order(UUID id, UUID group, UUID owner, long started, long sequence,
              List<Worker> roster, Map<String, Integer> wanted) {
            this.id = id;
            this.group = group;
            this.owner = owner;
            this.started = started;
            this.sequence = sequence;
            this.roster = List.copyOf(roster);
            this.wanted.putAll(wanted);
        }

        int remaining(String item) {
            return Math.max(0, wanted.getOrDefault(item, 0) - delivered.getOrDefault(item, 0));
        }

        boolean live() { return liveDimension != null; }

        int cargo(Worker worker, String item) {
            return cargo.getOrDefault(worker.entity(), Map.of()).getOrDefault(item, 0);
        }

        boolean hasCargo(Worker worker, String item) {
            return permitsBinding(worker, item) && remaining(item) > 0 && cargo(worker, item) > 0
                    && (recalling || cargoReady(item))
                    && attempts.stream().filter(a -> a.worker().equals(worker) && a.item().equals(item)
                        && a.reason().equals("team_handoff_unreachable")).count() < (recalling ? 1 : 2);
        }

        private boolean cargoReady(String item) {
            return roster.stream().filter(worker -> permitsBinding(worker, item)).mapToLong(worker -> cargo(worker, item)).sum() >= remaining(item);
        }

        boolean permitsBinding(Worker worker, String item) {
            UUID bound = bindings.get(item);
            return bound == null || bound.equals(worker.stableId());
        }

        List<String> available(Worker worker) {
            if (!terminal.isEmpty() || work.containsKey(worker.entity())) return List.of();
            return wanted.keySet().stream().filter(item -> permitsBinding(worker, item) && remaining(item) > 0 && !cargoPending.contains(item)
                    && (!after.containsKey(item) || remaining(after.get(item)) == 0)
                    && work.values().stream().noneMatch(a -> a.recipient() == null && a.item().equals(item))
                    && (hasCargo(worker, item) || !recalling && canRetry(worker, item) && !cargoReady(item)))
                    .sorted(java.util.Comparator.comparingInt(item -> hasCargo(worker, item) ? 0
                            : item.equals("minecraft:milk_bucket") ? 1 : 2))
                    .toList();
        }

        private boolean canRetry(Worker worker, String item) {
            var prior = attempts.stream().filter(a -> a.worker().equals(worker) && a.item().equals(item)).toList();
            if (prior.isEmpty()) return true;
            if (prior.size() >= 2) return false;
            if (recoveredProduction.contains(prior.getFirst())) return true;
            return switch (prior.getFirst().reason()) {
                case "acquisition_no_progress", "farm_site_unavailable", "team_no_safe_shore",
                        "team_no_stable_footing", "navigation_contended_timeout" -> true;
                default -> false;
            };
        }

        static boolean retryableProduction(Attempt attempt) {
            return attempt.reason().startsWith("production_axe_required/")
                    || attempt.reason().startsWith("production_surface_log_budget_exhausted/");
        }

        List<Worker> dispatchOrder() {
            return roster.stream().sorted(java.util.Comparator
                    .comparing((Worker worker) -> wanted.keySet().stream().noneMatch(item -> hasCargo(worker, item)))
                    .thenComparingLong(worker -> attempts.stream().filter(attempt -> attempt.worker().equals(worker)).count()))
                    .toList();
        }

        Assignment claim(Worker worker, String item, String goal) {
            if (!roster.contains(worker) || !available(worker).contains(item)) return null;
            int quantity = hasCargo(worker, item) ? Math.min(cargo(worker, item), remaining(item)) : remaining(item);
            var assignment = new Assignment(worker, item, quantity, goal, 0, null);
            work.put(worker.entity(), assignment);
            return assignment;
        }

        int credit(Assignment assignment, int count) {
            if (assignment.recipient() != null || !assignment.equals(work.get(assignment.worker().entity()))) return 0;
            int actual = Math.min(assignment.quantity(), count);
            int delta = actual - assignment.reported();
            if (delta <= 0) return 0;
            delivered.merge(assignment.item(), delta, Integer::sum);
            work.put(assignment.worker().entity(), assignment.withReported(actual));
            return delta;
        }

        boolean canCharge() {
            return terminal.isEmpty() && modelCalls < modelLimit;
        }

        boolean charge() {
            if (!canCharge()) return false;
            modelCalls++;
            return true;
        }
    }

    // Keep mutable runtime leases out of the persisted representation.
    private record SavedOrder(UUID id, UUID group, UUID owner, long started, long sequence,
                              List<Worker> roster, Map<String, Integer> wanted, Map<String, Integer> delivered,
                              List<Assignment> work, List<Attempt> attempts, int modelCalls,
                              String terminal, boolean announced, Map<UUID, Reservation> reservations,
                              int modelLimit, List<GroupTeamDelegation.Audit> audit, List<Station> stations,
                              Map<UUID, Map<String, Integer>> startingStock, Map<UUID, Map<String, Integer>> cargo,
                              long duration, boolean recalling, Map<UUID, WorkerPosition> workerPositions,
                              java.util.Set<String> cargoCredits, java.util.Set<String> cargoArrivals,
                              boolean huntedFertilizer, boolean fertilizerApplied,
                              String liveDimension, UUID liveTarget, Set<UUID> liveReceipts,
                              Map<String, Integer> bookLevels, String fertilizerCrop,
                              Map<UUID, GroupTeamRoles.Role> roles, Map<String, UUID> bindings, Map<String, String> after) {
        SavedOrder(Order order) {
            this(order.id, order.group, order.owner, order.started, order.sequence, order.roster,
                    order.wanted, order.delivered, List.copyOf(order.work.values()), order.attempts,
                    order.modelCalls, order.terminal, order.announced, order.reservations, order.modelLimit, order.audit,
                    order.stations, order.startingStock, order.cargo, order.duration, order.recalling,
                    order.workerPositions, order.cargoCredits, order.cargoArrivals,
                    order.fertilizerCrop != null, order.fertilizerApplied, order.liveDimension,
                    order.liveTarget, order.liveReceipts, order.bookLevels, order.fertilizerCrop,
                    order.roles, order.bindings, order.after);
        }

        Order restore() {
            var order = new Order(id, group, owner, started, sequence, roster, wanted);
            order.bookLevels = AgentBookOrder.validatedLevels(AgentBookOrder.ITEM, bookLevels);
            if (!order.bookLevels.isEmpty() && (!wanted.containsKey(AgentBookOrder.ITEM) || liveDimension != null)) {
                throw new IllegalArgumentException("Stored enchantments require a book order");
            }
            if (duration > 0) order.duration = Math.min(duration, MAX_MINUTES * TICKS_PER_MINUTE);
            order.recalling = recalling;
            order.fertilizerCrop = fertilizerCrop != null ? fertilizerCrop : huntedFertilizer ? "minecraft:wheat" : null;
            order.fertilizerApplied = fertilizerApplied;
            order.delivered.putAll(delivered);
            order.liveDimension = liveDimension;
            order.liveTarget = liveTarget;
            if (liveReceipts != null) order.liveReceipts.addAll(liveReceipts);
            if (cargoCredits != null) order.cargoCredits.addAll(cargoCredits);
            if (cargoArrivals != null) order.cargoArrivals.addAll(cargoArrivals);
            work.forEach(a -> order.work.put(a.worker().entity(), a));
            order.attempts.addAll(attempts);
            if (reservations != null) order.reservations.putAll(reservations);
            order.modelCalls = modelCalls;
            if (order.live() || modelLimit > 0) order.modelLimit = modelLimit;
            if (audit != null) order.audit.addAll(audit);
            if (stations != null) order.stations.addAll(stations);
            if (startingStock != null) order.startingStock.putAll(startingStock);
            if (cargo != null) order.cargo.putAll(cargo);
            if (workerPositions != null) order.workerPositions.putAll(workerPositions);
            if (bindings != null) order.bindings.putAll(bindings);
            if (after != null) order.after.putAll(after);
            if (roles != null) {
                for (var worker : roster) {
                    var role = roles.get(worker.stableId());
                    if (role != null && role != GroupTeamRoles.Role.AUTO) order.roles.put(worker.stableId(), role);
                }
            }
            order.terminal = terminal;
            order.announced = announced;
            return order;
        }
    }

    static GroupTeamLedger get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new Factory<>(GroupTeamLedger::new, GroupTeamLedger::load), "huhutalk_team_delegations");
    }

    Order order(UUID group) { return orders.get(group); }

    List<Order> orders() { return List.copyOf(orders.values()); }

    void put(Order order) {
        orders.put(order.group, order);
        setDirty();
    }

    boolean availableAnimal(Order order, UUID animal) {
        return !deliveredAnimals.contains(animal) && orders.values().stream().noneMatch(other ->
                other != order && other.live() && other.terminal.isEmpty() && animal.equals(other.liveTarget));
    }

    boolean claimedAnimal(UUID animal) {
        return orders.values().stream().anyMatch(order ->
                order.live() && order.terminal.isEmpty() && animal.equals(order.liveTarget));
    }

    boolean deliverAnimal(Order order, String species, UUID animal) {
        if (!order.live() || orders.get(order.group) != order || !order.terminal.isEmpty()
                || !animal.equals(order.liveTarget) || order.remaining(species) <= 0
                || !availableAnimal(order, animal)) return false;
        deliveredAnimals.add(animal);
        order.liveReceipts.add(animal);
        order.delivered.merge(species, 1, Integer::sum);
        order.liveTarget = null;
        put(order);
        return true;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var rows = new ListTag();
        for (var order : orders.values()) {
            // Byte arrays use a signed 32-bit length. The enclosing SavedData already compresses them.
            byte[] payload = JSON.toJson(new SavedOrder(order)).getBytes(StandardCharsets.UTF_8);
            var row = new CompoundTag();
            row.putUUID("group", order.group);
            row.putInt("length", payload.length);
            row.putByteArray("utf8", payload);
            rows.add(row);
        }
        tag.putInt("order_format", UTF8_FORMAT);
        tag.put("orders", rows);
        var animals = new ListTag();
        deliveredAnimals.stream().sorted().forEach(id -> animals.add(net.minecraft.nbt.NbtUtils.createUUID(id)));
        tag.put("delivered_animals", animals);
        return tag;
    }

    static GroupTeamLedger load(CompoundTag tag, HolderLookup.Provider registries) {
        var ledger = new GroupTeamLedger();
        boolean legacy = !tag.contains("order_format");
        if (!legacy && (!tag.contains("order_format", Tag.TAG_INT) || tag.getInt("order_format") != UTF8_FORMAT)) {
            HuhuTalk.LOGGER.warn("Unsupported team order SavedData format {}", tag.get("order_format"));
            return ledger;
        }
        if (!(tag.get("orders") instanceof ListTag rows)) {
            HuhuTalk.LOGGER.warn("Team order SavedData has no valid orders list");
            return ledger;
        }
        var animals = tag.getList("delivered_animals", Tag.TAG_INT_ARRAY);
        for (var animal : animals) {
            if (animal instanceof net.minecraft.nbt.IntArrayTag id && id.size() == 4) {
                ledger.deliveredAnimals.add(net.minecraft.nbt.NbtUtils.loadUUID(id));
            }
        }
        for (int index = 0; index < rows.size(); index++) {
            try {
                String json = legacy ? rows.getString(index) : decode(rows.getCompound(index));
                var saved = JSON.fromJson(json, SavedOrder.class);
                if (saved == null || saved.id() == null || saved.group() == null || saved.owner() == null
                        || saved.roster() == null || saved.roster().isEmpty() || saved.wanted() == null
                        || saved.wanted().isEmpty() || saved.delivered() == null || saved.work() == null
                        || saved.attempts() == null || saved.terminal() == null
                        || saved.wanted().values().stream().anyMatch(count -> count == null || count <= 0)
                        || saved.delivered().entrySet().stream().anyMatch(entry -> entry.getValue() == null
                            || entry.getValue() < 0 || entry.getValue() > saved.wanted().getOrDefault(entry.getKey(), 0))) {
                    throw new IllegalArgumentException("missing or invalid order fields");
                }
                if (!legacy && !saved.group().equals(rows.getCompound(index).getUUID("group"))) {
                    throw new IllegalArgumentException("row group does not match payload");
                }
                var order = saved.restore();
                if (order.live() && (net.minecraft.resources.ResourceLocation.tryParse(order.liveDimension) == null
                        || order.wanted.size() != 1 || order.work.size() > 1 || order.liveReceipts.contains(null)
                        || order.liveReceipts.size() != order.delivered.values().stream().mapToInt(Integer::intValue).sum()
                        || order.liveTarget != null && (order.work.isEmpty() || !order.terminal.isEmpty()))) {
                    throw new IllegalArgumentException("invalid live order");
                }
                if (ledger.orders.putIfAbsent(order.group, order) != null) {
                    HuhuTalk.LOGGER.warn("Ignoring duplicate SavedData team order for group {} at row {}", order.group, index);
                } else {
                    ledger.deliveredAnimals.addAll(order.liveReceipts);
                }
            } catch (JsonParseException | IllegalArgumentException | IllegalStateException
                     | NullPointerException | CharacterCodingException corrupt) {
                HuhuTalk.LOGGER.warn("Ignoring damaged SavedData team order at row {} ({})", index,
                        corrupt.getClass().getSimpleName());
            }
        }
        return ledger;
    }

    private static String decode(CompoundTag row) throws CharacterCodingException {
        byte[] payload = row.getByteArray("utf8");
        if (!row.hasUUID("group") || !row.contains("length", Tag.TAG_INT)
                || payload.length == 0 || payload.length != row.getInt("length")) {
            throw new IllegalArgumentException("invalid UTF-8 order envelope");
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString();
    }
}
