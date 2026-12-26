package com.huhutalk.client.assist;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import com.huhutalk.client.assist.AskAiClient.Reply;
import com.huhutalk.client.assist.AskAiClient.Status;

/** A single read-only lookup, followed by at most one answer without tools. */
public final class AskAiTools {
    private AskAiTools() {}
    public interface Lookup {
        Set<String> topics();
        // Called on the client thread only. Null means the page or consent has expired.
        String read(String topic, boolean state);
    }

    private static final String NAME = "lookup_huhutalk";
    static void offer(JsonObject body, Set<String> topics) {
        var spec = JsonParser.parseString("""
                {"type":"function","function":{"name":"lookup_huhutalk",
                "description":"Read bundled help for one topic. Use when clues are indirect or relevant facts are missing. For current local values set state=true. No server, private records, keys, billing or writes. If already answered by supplied facts, answer directly.",
                "parameters":{"type":"object","properties":{"topic":{"type":"string"},"state":{"type":"boolean"}},
                "required":["topic","state"],"additionalProperties":false}}}
                """).getAsJsonObject();
        var options = new JsonArray();
        topics.forEach(options::add);
        spec.getAsJsonObject("function").getAsJsonObject("parameters").getAsJsonObject("properties")
                .getAsJsonObject("topic").add("enum", options);
        var tools = new JsonArray();
        tools.add(spec);
        body.add("tools", tools);
    }

    record Call(String id, String topic, boolean state) {}
    private static String string(JsonObject obj, String key) {
        var p = obj.getAsJsonPrimitive(key);
        if (!p.isString()) throw new IllegalArgumentException();
        return p.getAsString();
    }

    static List<Call> parse(String response, Set<String> topics) {
        try {
            var choice = JsonParser.parseString(response).getAsJsonObject().getAsJsonArray("choices").get(0).getAsJsonObject();
            if (!"tool_calls".equals(string(choice, "finish_reason"))) return null;
            var message = choice.getAsJsonObject("message");
            if (!"assistant".equals(string(message,"role"))) return null;
            var calls = message.getAsJsonArray("tool_calls");
            if (calls.size() < 1 || calls.size() > 3) return null;
            var batch = new ArrayList<Call>();
            var seen = new HashSet<String>();
            for (var item : calls) {
                var call = item.getAsJsonObject();
                var id = string(call,"id");
                if (!id.matches("[A-Za-z0-9_-]{1,128}") || !"function".equals(string(call,"type"))) return null;
                var fn = call.getAsJsonObject("function");
                if (!NAME.equals(string(fn,"name"))) return null;
                String raw = string(fn,"arguments");
                if (raw.length() > 160) return null;
                var args = JsonParser.parseString(raw).getAsJsonObject();
                var topic = string(args,"topic");
                if (!topics.contains(topic) || args.size()!=2 || !args.getAsJsonPrimitive("state").isBoolean()) return null;
                if (!seen.add(id)) return null;
                batch.add(new Call(id, topic, args.get("state").getAsBoolean()));
            }
            return List.copyOf(batch);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    static JsonObject answerBody(JsonObject original, List<Call> batch, List<String> facts) {
        var next = original.deepCopy();
        next.remove("tools");
        var messages = next.getAsJsonArray("messages");
        // Rebuild the call from validated fields. Discard any accompanying model prose.
        var calls = new JsonArray();
        for (var call : batch) {
            var args = new JsonObject();
            args.addProperty("topic", call.topic());
            args.addProperty("state", call.state());
            var fn = new JsonObject();
            fn.addProperty("name", NAME);
            fn.addProperty("arguments", args.toString());
            var tool = new JsonObject();
            tool.addProperty("id", call.id());
            tool.addProperty("type","function");
            tool.add("function",fn);
            calls.add(tool);
        }
        var assistant = new JsonObject();
        assistant.addProperty("role","assistant");
        assistant.add("tool_calls",calls);
        messages.add(assistant);
        for (int i=0; i<batch.size(); i++) {
            var result = new JsonObject();
            result.addProperty("role","tool");
            result.addProperty("tool_call_id",batch.get(i).id());
            result.addProperty("content",facts.get(i));
            messages.add(result);
        }
        return next;
    }

    record Result(int code, String body) {}
    private static Reply failure(Status status) { return new Reply(status,""); }

    static CompletableFuture<Reply> run(JsonObject input, Lookup lookup, java.util.concurrent.Executor client,
                                        Function<JsonObject,CompletableFuture<Result>> send,
                                        Function<Result,Reply> decode) {
        var reply = new CompletableFuture<Reply>();
        var topics = lookup == null ? Set.<String>of() : lookup.topics();
        if (!topics.isEmpty()) offer(input, topics);
        var first = send.apply(input);
        reply.whenComplete((r,e) -> { if (reply.isCancelled()) first.cancel(true); });
        first.whenComplete((result, error) -> {
            if (reply.isDone()) return;
            if (error != null) { reply.complete(failure(Status.NETWORK)); return; }
            var batch = topics.isEmpty() || result.code()!=200 ? null : parse(result.body(),topics);
            if (batch == null) { reply.complete(decode.apply(result)); return; }
            client.execute(() -> {
                if (reply.isDone()) return;
                try {
                    // Only the first topic may include local values. Related lookups are public help.
                    var facts = new ArrayList<String>();
                    for (var call : batch) {
                        String text = lookup.read(call.topic(), facts.isEmpty() && call.state());
                        if (text == null || text.isBlank() || text.length()>1400) {
                            reply.complete(failure(Status.INVALID_RESPONSE));
                            return;
                        }
                        facts.add(text);
                    }
                    if (reply.isDone()) return;
                    var second = send.apply(answerBody(input,batch,facts));
                    reply.whenComplete((r,e) -> { if (reply.isCancelled()) second.cancel(true); });
                    second.whenComplete((answer, fail) -> reply.complete(
                            fail == null ? decode.apply(answer) : failure(Status.NETWORK)));
                } catch (RuntimeException unavailable) {
                    reply.complete(failure(Status.INVALID_RESPONSE));
                }
            });
        });
        return reply;
    }
}
