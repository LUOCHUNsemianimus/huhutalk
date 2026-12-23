package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupDiagnosticPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** A single use, page-scoped diagnostic read. No names, messages or model configuration. */
public final class GroupDiagnostics {
    static final String PREFIX = "gui.huhutalk.group_diagnostic.";
    private final Request request;
    private final Session session;
    private final long deadline = System.nanoTime() + 8_000_000_000L;
    private boolean waiting;
    private Snapshot snapshot;

    GroupDiagnostics(UUID id) {
        request = new Request(UUID.randomUUID(), id);
        session = Session.current();
    }

    static boolean supported(Session session) {
        return session != null && session.connection() != null && session.connection().getConnection().isConnected()
                && NetworkRegistry.hasChannel(session.connection(), Request.TYPE.id())
                && NetworkRegistry.hasChannel(session.connection(), Result.TYPE.id());
    }

    void read() {
        if (supported(session) && session.equals(Session.current())) {
            waiting = true;
            PacketDistributor.sendToServer(request);
        }
    }

    public static void receive(Result result, Player player) {
        var page = PhoneOverlay.getCurrentPage();
        if (page instanceof GroupSchedulingHomePage home) home.acceptDiagnostic(result, player);
        else if (page instanceof GroupChatPage host && host.panel != null) host.panel.acceptDiagnostic(result, player);
        else if (page instanceof AskAiPage ask) ask.acceptDiagnostic(result, player);
    }

    boolean accept(Result result, Player player) {
        if (!waiting || player != session.player() || !request.id().equals(result.id())
                || !request.group().equals(result.group()) || expired()) return false;
        waiting = false;
        snapshot = result.data();
        PhoneOverlay.requestRedraw();
        return true;
    }

    boolean expired() {
        return !session.equals(Session.current()) || System.nanoTime() - deadline >= 0;
    }

    void timeout() { waiting = false; }
    boolean waiting() { return waiting; }
    Snapshot data() { return session.equals(Session.current()) ? snapshot : null; }

    static String tr(String key, Object... args) { return PhoneText.tr(PREFIX + key, args); }

    static String funding(Snapshot s) { return "payer_" + s.funding().name().toLowerCase(Locale.ROOT); }

    static String payment(Snapshot s) {
        return switch (s.source()) {
            case READY -> "ready";
            case MISSING_CREDENTIAL -> "key";
            case DAILY_LIMIT -> "limit";
            case SPONSOR_REVOKED -> "revoked";
            case SPONSOR_DISABLED -> s.funding() == Funding.UNAVAILABLE ? "offline"
                    : s.funding() == Funding.PAUSED ? "paused" : "required";
        };
    }

    static String replies(Snapshot s) {
        return s.disabled() ? "disabled" : s.replies() == 0 ? "no_maids" : "eligible";
    }

    static String opening(Snapshot s) {
        if (!s.opening()) return "off";
        if (!s.worldBudget()) return "world";
        if (!s.events()) return "events";
        if (s.starters() == 0) return "no_starters";
        if (s.source() != TextState.READY) return "blocked";
        return s.seconds() > 0 ? "waiting" : "possible";
    }

    String summary() {
        var s = data();
        if (s == null) return tr(waiting ? "loading" : "unavailable");
        if (s.source() != TextState.READY) return tr(payment(s));
        if (s.disabled() || s.replies() == 0) return tr(replies(s));
        return s.opening() ? tr(opening(s)) : tr("ready");
    }

    // Only finite, server-derived facts, rendered by the caller from shipped translations.
    static List<String> facts(Snapshot s) {
        return List.of(s.players() == 1 ? "single" : "multi", funding(s), "direct", payment(s),
                replies(s), opening(s), s.worldBudget() ? "world_ok" : "world",
                s.events() ? "events_ok" : "events");
    }

    static boolean requested(String question) {
        String q = question.toLowerCase(Locale.ROOT);
        return List.of("诊断", "状态", "赞助", "付款", "费用", "扣费", "开聊", "不说话", "不回复", "没反应",
                "额度", "预算", "不发言", "不聊天", "diagnos", "status", "sponsor", "pay", "budget",
                "not replying", "not responding", "silent", "not talking").stream().anyMatch(q::contains);
    }
}
