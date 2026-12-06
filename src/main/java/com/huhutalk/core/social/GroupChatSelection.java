package com.huhutalk.core.social;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.social.GroupChatStore.PriorExchange;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class GroupChatSelection {
    static final String END = "<END>";
    static final String PICNIC = "picnic";
    static final String MINING = "mining";
    private static final Pattern TOKENS = Pattern.compile("\\p{IsHan}{2,}|[\\p{L}\\p{N}]{3,}", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern CHINESE_QUESTION = Pattern.compile(
            "^(?:(?:那|所以)[，,]?\\s*)?[你妳您]\\s*+(?![们們俩倆仨]|(?:和|跟|与|與|及|还有|還有))"
                    + "(?:怎么|怎麼|为何|為何|为什么|為什麼|如何|能否|可否|能不能|是不是|有没有|有沒有|"
                    + ".*[吗嗎么麼呢?？][。.!！?？\\s]*$)");
    private static final Pattern ENGLISH_QUESTION = Pattern.compile(
            "^(?:(?:so|then)[, ]+)?(?:(?:why|how|what|when|where)\\s+)?"
                    + "(?:can|could|would|will|do|did|does|are|were|have|has|should|don't|didn't|aren't|won't)\\s+"
                    + "you\\b(?!\\s+(?:all|both|two|three|lot|folks|guys|girls|people|and)\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHINESE_GROUP = Pattern.compile(
            "^(?:(?:那|所以|今天|现在|現在|刚才|剛才|最近|接下来|接下來|等会儿)[，,]?\\s*)*"
                    + "(?:请问|請問)?\\s*(?:你们|你們|你俩|你倆|大家|各位|诸位|諸位|两位|兩位|所有人)");
    private static final Pattern CHINESE_GROUP_QUESTION = Pattern.compile(
            "[?？]|(?:吗|嗎|呢)[。.!！\\s]*$|什么|什麼|怎么|怎麼|哪里|哪裡|哪裏|哪儿|哪兒|哪位|哪些|"
                    + "谁|誰|如何|为何|為何|是否|在干嘛|在幹嘛|在干吗|在幹嗎|在做啥");
    private static final Pattern ENGLISH_GROUP = Pattern.compile(
            "\\b(?:everyone|everybody|folks|you\\s+(?:all|both|two|three|guys|girls|lot)|"
                    + "all\\s+of\\s+you|both\\s+of\\s+you|each\\s+of\\s+you|y['’]all|anyone|anybody)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ENGLISH_GROUP_QUESTION = Pattern.compile(
            "^(?:(?:hey|hi|so|then)[, ]+)?(?:what|where|when|why|how|which|who|are|is|do|does|"
                    + "did|can|could|would|will|should|has|have|any)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEADING_ADDRESS = Pattern.compile("^(?:(?:hey|hi|so|then)[, ]+)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_ADDRESS = Pattern.compile("[?!.\\s]*");

    private GroupChatSelection() {}

    record Reply(String text, boolean picnic, boolean mining, GroupMaidMedia media, String argument,
                 boolean privateReply) {
        Reply(String text, boolean picnic) {
            this(text, picnic, false, null, null, false);
        }
    }

    static Set<Actor> addressedMaids(Set<Actor> targets) {
        return targets.stream().filter(target -> target.kind() == Kind.MAID).collect(Collectors.toUnmodifiableSet());
    }

    static boolean singularQuestion(Message message) {
        if (message.type() != MessageType.TEXT) return false;
        String text = message.text().strip();
        return text.indexOf('@') < 0 && text.indexOf('＠') < 0 && text.indexOf('\n') < 0
                && (CHINESE_QUESTION.matcher(text).find() || ENGLISH_QUESTION.matcher(text).find());
    }

    static boolean groupQuestion(Message message) {
        if (message.type() != MessageType.TEXT && message.type() != MessageType.IMAGE) return false;
        String text = message.text().strip();
        if (CHINESE_GROUP.matcher(text).find() && CHINESE_GROUP_QUESTION.matcher(text).find()) return true;
        var group = ENGLISH_GROUP.matcher(text);
        if (!group.find()) return false;
        String afterAddress = text.substring(group.end()).replaceFirst("^[, :]+", "");
        String beforeAddress = text.substring(0, group.start());
        if (LEADING_ADDRESS.matcher(beforeAddress).matches()) {
            return text.indexOf('?') >= 0 || ENGLISH_GROUP_QUESTION.matcher(afterAddress).find();
        }
        if (beforeAddress.stripTrailing().endsWith(",") && TRAILING_ADDRESS.matcher(afterAddress).matches()) {
            return text.indexOf('?') >= 0 || ENGLISH_GROUP_QUESTION.matcher(text).find();
        }
        return ENGLISH_GROUP_QUESTION.matcher(text).find()
                && group.group().matches("(?i)you\\s+.+|all\\s+of\\s+you|both\\s+of\\s+you|each\\s+of\\s+you|y['’]all|anyone|anybody");
    }

    static Actor followUpTarget(Group group, Message trigger, PriorExchange exchange, long maxGap,
                                SocialPolicyStore policy) {
        if (exchange == null) return null;
        var prompt = exchange.prompt();
        var reply = exchange.reply();
        Actor speaker = reply.sender();
        long gap = trigger.timestampMillis() - reply.timestampMillis();
        if (prompt.type() != MessageType.TEXT || !prompt.sender().equals(trigger.sender())
                || (reply.type() != MessageType.TEXT && !reply.type().media()) || speaker.kind() != Kind.MAID || group.member(speaker) == null
                || gap < 0 || gap >= maxGap) return null;
        // A direct @ followed by its target, or a recorded player-cycle reply, anchors the prior exchange.
        if (!exchange.mentions().isEmpty()) {
            return exchange.mentions().stream().allMatch(mention -> mention.target().equals(speaker)) ? speaker : null;
        }
        return policy.receipt(exchange.replyRequest()).filter(receipt ->
                receipt.stage() == SocialPolicyStore.Stage.GROUP_PLAYER && group.id().toString().equals(receipt.reference())
                        && speaker.id().toString().equals(receipt.scope().maidId())
                        && receipt.status() == SocialPolicyStore.Status.SUCCEEDED && "committed".equals(receipt.result()))
                .isPresent() ? speaker : null;
    }

    static Reply structuredReply(String raw) {
        if (raw == null || raw.length() > 6 * GroupChat.MAX_TEXT + 128) return null;
        String choice = null;
        String message = null;
        String argument = null;
        try (var json = new JsonReader(new StringReader(raw))) {
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                if (json.peek() != JsonToken.STRING) return null;
                if ("choice".equals(field) && choice == null) choice = json.nextString();
                else if ("message".equals(field) && message == null) message = json.nextString();
                else if ("argument".equals(field) && argument == null) argument = json.nextString();
                else return null;
            }
            json.endObject();
            if (json.peek() != JsonToken.END_DOCUMENT || choice == null || message == null) return null;
        } catch (IOException | IllegalStateException invalid) {
            return null;
        }
        var media = GroupMaidMedia.fromChoice(choice);
        if (media != null) {
            return message.length() <= GroupChat.MAX_TEXT && !END.equals(message.strip()) && media.valid(argument)
                    ? new Reply(message, false, false, media, argument, false) : null;
        }
        if (argument != null) return null;
        if ("silent".equals(choice)) return message.isEmpty() ? new Reply(END, false) : null;
        if (message.isBlank() || message.length() > GroupChat.MAX_TEXT || END.equals(message.strip())) return null;
        return switch (choice) {
            case "chat", "group" -> new Reply(message, false);
            case "private" -> new Reply(message, false, false, null, null, true);
            case "propose_picnic" -> new Reply(message, true);
            case "propose_mining" -> new Reply(message, false, true, null, null, false);
            default -> null;
        };
    }

    static Reply reply(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 6 * GroupChat.MAX_TEXT + 128) return null;
        if (!raw.stripLeading().startsWith("{")) {
            return raw.length() <= GroupChat.MAX_TEXT ? new Reply(raw, false) : null;
        }
        try {
            var value = JsonParser.parseString(raw);
            if (!value.isJsonObject()) return null;
            var object = value.getAsJsonObject();
            if (object.size() != 2 || !PICNIC.equals(string(object.get("proposal")))) return null;
            String text = string(object.get("message"));
            if (text == null || text.isBlank() || text.length() > GroupChat.MAX_TEXT
                    || END.equals(text.strip()) || text.stripLeading().startsWith("{")) return null;
            return new Reply(text, true);
        } catch (JsonParseException invalid) {
            return null;
        }
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    static boolean mentioned(String text, String name) {
        String suffix = name.codePoints().allMatch(codePoint -> codePoint < 128) ? "(?![\\p{L}\\p{N}_])" : "";
        return Pattern.compile("(?<![a-zA-Z0-9_.])[@＠]" + Pattern.quote(name) + suffix,
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text).find();
    }

    static int topicOverlap(String text, String role) {
        Set<String> shared = tokens(text);
        shared.retainAll(tokens(role));
        return Math.min(8, shared.size());
    }

    private static Set<String> tokens(String text) {
        var tokens = new HashSet<String>();
        var matches = TOKENS.matcher(text.toLowerCase(Locale.ROOT));
        while (matches.find()) {
            String word = matches.group();
            if (word.codePoints().allMatch(codePoint -> Character.UnicodeScript.of(codePoint)
                    == Character.UnicodeScript.HAN)) {
                int[] han = word.codePoints().toArray();
                for (int i = 0; i + 1 < han.length; i++) tokens.add(new String(han, i, 2));
            } else {
                tokens.add(word);
            }
        }
        return tokens;
    }
}
