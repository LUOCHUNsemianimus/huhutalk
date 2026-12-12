package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.social.GroupChatStore.PriorExchange;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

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
