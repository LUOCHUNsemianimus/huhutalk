package com.huhutalk.phone.pages;

import com.huhutalk.core.social.AutonomyService.*;
import com.huhutalk.core.social.AutonomyService;
import com.huhutalk.network.AutonomyPayloads.Request;
import com.huhutalk.network.AutonomyPayloads.Result;
import com.huhutalk.network.AutonomyPayloads.RequestV3;
import com.huhutalk.network.AutonomyPayloads.ResultV3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Client-thread API. One active scope and one outstanding request per connection. */
public final class AutonomyClient {
    private AutonomyClient() {}
    private record Scope(ClientPacketListener connection, ResourceLocation dimension, UUID group) {}
    record Reminder(UUID group, LocalDate day, Notice notice) {}
    private static Scope scope;
    private static UUID pending;
    private static long pendingStarted;
    private static State state;
    private static UUID previewToken;
    private static Scope previewScope;
    private static long previewStarted;
    private static long lastRead;
    private static final Map<UUID, Long> groupReads = new HashMap<>();
    private static Action pendingAction;
    private static boolean pendingV3;
    private static UUID writeGroup;
    private static Status writeStatus;
    private static LocalDate stateDay;
    private static long stateReceived;
    private static LocalDate requestDay;
    private static final Set<Reminder> dismissed = new HashSet<>();


    private static boolean live() {
        var mc = Minecraft.getInstance();
        return scope != null && mc.getConnection() == scope.connection() && mc.level != null
                && mc.level.dimension().location().equals(scope.dimension()) && scope.connection().getConnection().isConnected();
    }
    public static boolean available() {
        var c = Minecraft.getInstance().getConnection();
        return supportsRhythm() || c != null && c.getConnection().isConnected() && NetworkRegistry.hasChannel(c, Request.TYPE.id())
                && NetworkRegistry.hasChannel(c, Result.TYPE.id());
    }
    public static boolean supportsUnified() {
        var c = net.minecraft.client.Minecraft.getInstance().getConnection();
        return c != null && supportsRhythm()
                && NetworkRegistry.hasChannel(c, com.huhutalk.network.GroupPlanPayloads.RhythmRequest.TYPE.id())
                && NetworkRegistry.hasChannel(c, com.huhutalk.network.GroupPlanPayloads.RhythmResult.TYPE.id());
    }
    public static boolean supportsRhythm() {
        var c = Minecraft.getInstance().getConnection();
        return c != null && c.getConnection().isConnected() && NetworkRegistry.hasChannel(c, RequestV3.TYPE.id())
                && NetworkRegistry.hasChannel(c, ResultV3.TYPE.id());
    }
    /** A preview pins its scope until the UI explicitly cancels or confirms it. */
    public static boolean bind(UUID group) {
        var mc = Minecraft.getInstance();
        if (group == null || mc.level == null || !available()) { clear(); return false; }
        var next = new Scope(mc.getConnection(), mc.level.dimension().location(), group);
        if (scope != null && (scope.connection() != next.connection() || !scope.dimension().equals(next.dimension()))) clear();
        if (!next.equals(scope)) {
            if (previewToken != null) return false;
            scope = next; pending = null; pendingAction = null; state = null; stateDay = null;
        }
        return true;
    }
    public static void clear() { scope = null; pending = null; pendingAction = null; state = null; stateDay = null; cancelPreview(); lastRead = 0; groupReads.clear(); dismissed.clear(); }
    public static State state() {
        if (!live()) { clear(); return null; }
        if (stateDay != null && (!stateDay.equals(LocalDate.now(ZoneOffset.UTC))
                || System.nanoTime() - stateReceived >= 175_000_000_000L)) {
            state = null; stateDay = null; cancelPreview(); groupReads.remove(scope.group());
        }
        return state;
    }
    public static boolean pending() {
        if (live() && pending != null && System.nanoTime() - pendingStarted >= 8_000_000_000L) {
            pending = null; pendingAction = null; state = null; stateDay = null;
            groupReads.remove(scope.group());
        }
        return live() && pending != null;
    }
    public static boolean poll() { return read(false); }
    public static boolean refresh() { return read(true); }
    private static boolean read(boolean force) {
        if (!live() || !available() || previewToken != null || pending != null) return false;
        long now = System.nanoTime();
        if (lastRead != 0 && now - lastRead < 300_000_000L) return false;
        Long groupRead = groupReads.get(scope.group());
        if (!force && groupRead != null && now - groupRead < 20_000_000_000L) return false;
        if (!send(Action.READ, null, 0, 0, 0)) return false;
        state = null; stateDay = null;
        lastRead = now; groupReads.put(scope.group(), now); return true;
    }
    public static boolean beginPreview() {
        if (!live() || pending != null || state() == null || state.status() != Status.OK || state.token() == null) return false;
        previewToken = state.token(); previewScope = scope; previewStarted = System.nanoTime(); return true;
    }
    public static void cancelPreview() { previewToken = null; previewScope = null; previewStarted = 0; }
    /** A confirmation consumes only the original preview token; stale responses never cause retry. */
    public static boolean confirm(Action action, int groupMinutes, int privateMinutes, int spaceMinutes) {
        State current = state();
        if (action == null || action == Action.READ || previewToken == null || pending != null || !live() || !available()
                || !scope.equals(previewScope) || current == null || !previewToken.equals(current.token())
                || System.nanoTime() - previewStarted >= 180_000_000_000L) { cancelPreview(); return false; }
        UUID token = previewToken; cancelPreview();
        writeGroup = scope.group(); writeStatus = null;
        return send(action, token, groupMinutes, privateMinutes, spaceMinutes);
    }
    private static boolean send(Action action, UUID token, int groupMinutes, int privateMinutes, int spaceMinutes) {
        if (!live() || !available() || pending != null) return false;
        if (AutonomyService.unifiedAction(action) && !supportsUnified()) return false;
        boolean v3 = supportsRhythm();
        if (!v3 && (action == Action.RHYTHM_SAVE || action == Action.RHYTHM_DAILY || action == Action.RHYTHM_ACTIVE)) return false;
        pendingV3 = v3;
        pending = UUID.randomUUID(); pendingStarted = System.nanoTime(); pendingAction = action; requestDay = LocalDate.now(ZoneOffset.UTC);
        if (v3) PacketDistributor.sendToServer(new RequestV3(pending,scope.group(),action,token,groupMinutes,privateMinutes,spaceMinutes));
        else PacketDistributor.sendToServer(new Request(pending,scope.group(),action,token,groupMinutes,privateMinutes,spaceMinutes));
        return true;
    }
    public static void receive(Result result, Player player) {
        if (pendingV3) return;
        receiveState(result.id(), result.group(), result.state(), player);
    }
    public static void receive(ResultV3 result, Player player) {
        if (!pendingV3) return;
        receiveState(result.id(), result.group(), result.state(), player);
    }
    private static void receiveState(UUID id, UUID group, State incoming, Player player) {
        var mc = Minecraft.getInstance();
        if (!live() || player != mc.player || pending == null || !pending.equals(id) || !scope.group().equals(group)) return;
        Action completed = pendingAction;
        if (completed != Action.READ && scope.group().equals(writeGroup)) writeStatus = incoming.status();
        pending = null; pendingAction = null;
        if (incoming.status() == Status.BUSY && completed == Action.READ) {
            state = null; stateDay = null; groupReads.remove(scope.group()); return;
        }
        if (!LocalDate.now(ZoneOffset.UTC).equals(requestDay)) { state = null; stateDay = null; groupReads.remove(scope.group()); return; }
        state = incoming; stateDay = requestDay; stateReceived = System.nanoTime();
        if (state.status() == Status.OK) {
            recover(dismissed, scope.group(), state.worldRecovered(), state.paymentRecovered());
            if (completed == Action.RESET_WORLD || completed == Action.UNLIMIT_WORLD || completed == Action.RESTORE_WORLD)
                recover(dismissed, scope.group(), true, false);
            if (completed == Action.RESET_MINE || completed == Action.UNLIMIT_MINE || completed == Action.RESTORE_MINE)
                recover(dismissed, scope.group(), false, true);
        }
    }
    public static Status writeStatus(UUID group) { return group.equals(writeGroup) ? writeStatus : null; }
    static void recover(Set<Reminder> records, UUID group, boolean world, boolean payment) {
        records.removeIf(r -> r.group().equals(group) && ((world && isWorld(r.notice())) || (payment && isPayment(r.notice()))));
    }
    private static boolean isWorld(Notice n) { return n == Notice.WORLD_CALLS || n == Notice.WORLD_EVENTS || n == Notice.WORLD_RESERVE; }
    private static boolean isPayment(Notice n) { return n == Notice.PAYMENT_MINE || n == Notice.PAYMENT_OTHER || n == Notice.PAYMENT_RESERVE; }
    /** Returns a display candidate. Call dismissNotice only after it was actually shown. */
    public static Notice notice() {
        State s = state();
        if (s == null || s.status() != Status.OK || s.notice() == Notice.NONE) return Notice.NONE;
        var key = new Reminder(scope.group(), LocalDate.now(ZoneOffset.UTC), s.notice());
        return dismissed.contains(key) ? Notice.NONE : s.notice();
    }
    public static void dismissNotice(Notice shown) {
        if (shown != Notice.NONE && shown == notice()) dismissed.add(new Reminder(scope.group(),LocalDate.now(ZoneOffset.UTC),shown));
    }
}
