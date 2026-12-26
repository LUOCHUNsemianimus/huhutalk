package com.huhutalk.phone.pages;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Local, bounded search over the sender's recent dispatches. Never uses an AI provider. */
final class GroupTraceMatcher {
    private GroupTraceMatcher() {}
    private static final Pattern QUOTE = Pattern.compile("[“「『【\"‘](.+?)[”」』】\"’]",Pattern.DOTALL);
    private static final Pattern SYMPTOM = Pattern.compile(
            "没人回|没人理|没人答|没人应|没有人回|没有人理|没有女仆回|没女仆回|不回|没回|未回|没有回|无回复|没反应|不理|没理|不答|没响应|不响应|没回应|没动静|没回复|调度|无人回复|没搭理|没有反应|不理我|没人搭理|no ?repl|no ?response|did(n't| not) (reply|respond)|not reply|nobody (answered|replied|reply)");
    private static final Pattern PREFIX = Pattern.compile(
            "^(?:关于|帮我找|查找|搜一下|找一下|我|刚刚|刚才|之前|刚|最近|在群里|群里|群聊|那条消息|这条消息|发的|发了|发送了|说了|说的|说|问了|让|叫|请|喊|大家|她们|女仆们|女仆|一起|帮忙|去|的|[，,:： ])++");

    static boolean intent(String question, boolean scoped) {
        String q = question.toLowerCase(Locale.ROOT).strip();
        if (q.contains("私聊") || q.contains("私信") || q.contains("private") || q.contains("主动")) return false;
        boolean lookup = q.contains("查找") || q.contains("搜一下") || q.contains("帮我找") || q.contains("找一下");
        if (lookup && (scoped || q.contains("群")) && (QUOTE.matcher(q).find() || q.contains("消息"))) return true;
        if (!SYMPTOM.matcher(q).find()) return false;
        boolean quoted = QUOTE.matcher(q).find();
        boolean recent = List.of("刚","上条","上一条","最近","那条","这条","历史","last","recent","just").stream().anyMatch(q::contains);
        boolean group = scoped || q.contains("群") || q.contains("女仆") || q.contains("maid") || q.contains("group");
        return quoted || q.contains("i said ") || q.contains("i sent ") || recent && (group || q.contains("大家") || q.contains("她们") || q.contains("我发")
                || q.contains("没人") || q.contains("我让") || q.contains("我说")) || group && (q.contains("我说") || q.contains("我发") || q.contains("我让"));
    }

    static String extract(String question) {
        var quoted = QUOTE.matcher(question);
        if (quoted.find()) return quoted.group(1).strip();
        String q = question.toLowerCase(Locale.ROOT);
        if (q.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)) {
            var symptom = SYMPTOM.matcher(q);
            if (symptom.find()) q = q.substring(0,symptom.start());
            q = q.replaceFirst("(为什么|怎么|为何|为啥|咋|结果|但是|却).*","")
                    .replaceFirst("[ ，,。？?！!：:]+$","");
            q = PREFIX.matcher(q).replaceFirst("").replaceFirst("(的消息|这句话|这句|那句话|这条消息|那条消息|吧|呀|啊|了)++$","");
            if (q.matches("(上条|上一条|最近|历史|消息|那条|这条|群消息|群聊|发的|发送的|的|分钟|[0-9]+分钟前)*+")) return "";
        } else {
            var prefix = Pattern.compile("(?:i said |i sent |i asked |about )").matcher(q);
            if (!prefix.find()) return "";
            q = q.substring(prefix.end()).replaceFirst("[,?].*","").strip();
            if (SYMPTOM.matcher(q).find()) return "";
        }
        return q.strip();
    }

    private static String normalized(String s) {
        return Normalizer.normalize(s,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]","");
    }

    private static String canonical(String s) {
        return s.replace("挖矿","采矿").replace("下矿","采矿").replace("挖掘矿石","采矿")
                .replace("砍树","伐木").replace("钓鱼","垂钓").replace("郊游","野餐")
                .replace("过来","来").replace("mining","mine");
    }

    private static Set<String> grams(String s) {
        Set<String> result = new HashSet<>();
        for (int i=1;i<s.length();i++) result.add(s.substring(i-1,i+1));
        return result;
    }

    static int score(String query,String text) {
        String q = normalized(query), t = normalized(text);
        if (q.isEmpty() || t.isEmpty()) return 0;
        if (q.equals(t)) return 100;
        if (q.length() >= 2 && t.contains(q)) return 90;
        q = canonical(q);
        t = canonical(t);
        if (q.length() < 2 || t.length() < 2) return 0;
        if (t.contains(q)) return 85;
        if (t.length() >= 3 && q.contains(t)) return 75;
        var parts = grams(q);
        int count = parts.size();
        parts.retainAll(grams(t));
        if (parts.size() >= 2 && parts.size()*2 >= count) return 40 + 30*parts.size()/count;
        for (String word : List.of("采矿","伐木","垂钓","野餐","集合","出发","回家","战斗","做饭","种田"))
            if (q.contains(word) && t.contains(word)) return 35;
        return 0;
    }

    static List<Integer> rank(String query,List<String> texts) {
        var scores = new HashMap<Integer,Integer>();
        for (int i=0;i<texts.size();i++) {
            int score = score(query,texts.get(i));
            if (score > 0) scores.put(i,score);
        }
        return java.util.stream.IntStream.range(0,texts.size()).boxed().filter(scores::containsKey)
                .sorted(Comparator.comparingInt((Integer i) -> scores.get(i)).reversed()).toList();
    }
}
