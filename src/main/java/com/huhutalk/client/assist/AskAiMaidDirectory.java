package com.huhutalk.client.assist;

import com.huhutalk.client.network.ServerFeatureClient;
import com.huhutalk.common.assist.AskAiNamedTarget;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Contact;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Reply;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Request;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Client-thread directory reads for the currently visible phone page. */
public final class AskAiMaidDirectory {
    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static Pending pending;
    private static long sequence;

    private AskAiMaidDirectory() {}

    public enum Outcome { OK, MISSING_CHANNEL, INVALID, INCOMPLETE, THROTTLED, BUSY, EXPIRED, CANCELLED }
    public enum MatchState { UNIQUE, AMBIGUOUS, NO_MATCH }

    public record Result(Outcome outcome, List<Contact> contacts) {}
    public record Match(MatchState state, List<Contact> candidates) {}

    /** Cancel the returned future on page hide or replacement. */
    public static CompletableFuture<Result> read() {
        tick();
        var scope = Scope.current();
        if (scope == null) return failure(Outcome.CANCELLED);
        var session = ServerFeatureClient.maidDirectorySession();
        if (session == null) return failure(Outcome.MISSING_CHANNEL);
        if (pending != null) return failure(Outcome.BUSY);

        var request = new Request(session, ++sequence);
        var future = new CompletableFuture<Result>();
        pending = new Pending(scope, request, System.nanoTime() + TIMEOUT_NANOS, future);
        PacketTransport.sendToServer(request);
        return future;
    }

    public static Match match(String name, List<Contact> contacts) {
        String target = AskAiNamedTarget.normalize(name);
        var candidates = contacts.stream()
                .filter(contact -> AskAiNamedTarget.normalize(contact.name()).equals(target))
                .toList();
        return classify(candidates);
    }

    public static Match matchQuestion(String question, List<Contact> contacts) {
        String normalized = AskAiNamedTarget.normalize(question);
        var mentions = contacts.stream().flatMap(contact ->
                namePattern(contact.name()).matcher(normalized).results()
                        .map(hit -> new Mention(contact, new AskAiNamedTarget.Span(hit.start(), hit.end()))))
                .toList();
        return classify(mentions.stream()
                .filter(hit -> mentions.stream().noneMatch(other -> other.span().strictlyCovers(hit.span())))
                .map(Mention::contact).distinct().toList());
    }

    public static String stripName(String question, String name) {
        var pattern = namePattern(name);
        if (pattern.matcher(question).find()) return pattern.matcher(question).replaceAll("");
        String normalized = AskAiNamedTarget.normalize(question);
        return pattern.matcher(normalized).find() ? pattern.matcher(normalized).replaceAll("") : question;
    }

    private static java.util.regex.Pattern namePattern(String displayName) {
        String name = AskAiNamedTarget.normalize(displayName);
        if (name.isEmpty()) return java.util.regex.Pattern.compile("(?!)");
        return java.util.regex.Pattern.compile("(?iu)(?<![a-z0-9_])"
                + java.util.regex.Pattern.quote(name) + "(?![a-z0-9_])");
    }

    private record Mention(Contact contact, AskAiNamedTarget.Span span) {}

    private static Match classify(List<Contact> candidates) {
        return new Match(switch (candidates.size()) {
            case 0 -> MatchState.NO_MATCH;
            case 1 -> MatchState.UNIQUE;
            default -> MatchState.AMBIGUOUS;
        }, candidates);
    }

    public static void receive(Reply reply) {
        tick();
        if (pending == null || !pending.request().equals(reply.request())) return;
        finish(new Result(switch (reply.status()) {
            case OK -> Outcome.OK;
            case INVALID -> Outcome.INVALID;
            case INCOMPLETE -> Outcome.INCOMPLETE;
            case THROTTLED -> Outcome.THROTTLED;
        }, reply.contacts()));
    }

    public static void tick() {
        if (pending == null) return;
        if (pending.future().isDone()) {
            pending = null;
        } else if (!pending.scope().equals(Scope.current())) {
            cancelPending();
        } else if (System.nanoTime() - pending.deadline() >= 0) {
            finish(new Result(Outcome.EXPIRED, List.of()));
        }
    }

    public static void cancelPending() {
        if (pending != null) finish(new Result(Outcome.CANCELLED, List.of()));
    }

    private static void finish(Result result) {
        var finished = pending;
        pending = null;
        finished.future().complete(result);
    }

    private static CompletableFuture<Result> failure(Outcome outcome) {
        return CompletableFuture.completedFuture(new Result(outcome, List.of()));
    }

    private record Pending(Scope scope, Request request, long deadline, CompletableFuture<Result> future) {}

    private record Scope(Connection connection, LocalPlayer player, ClientLevel level, IPhonePage page) {
        static Scope current() {
            var minecraft = Minecraft.getInstance();
            var listener = minecraft.getConnection();
            if (!PhoneOverlay.isVisible() || listener == null || !listener.getConnection().isConnected()
                    || minecraft.player == null || minecraft.level == null) return null;
            return new Scope(listener.getConnection(), minecraft.player, minecraft.level, PhoneOverlay.getCurrentPage());
        }
    }
}
