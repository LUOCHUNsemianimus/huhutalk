package com.huhutalk.phone.pages;

import com.google.gson.Gson;
import com.huhutalk.client.assist.AskAiClient;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** Retrieval only. Neither labels from resource packs nor old answers become feature facts. */
final class AskAiControls {
    private AskAiControls() {}
    record Entry(String id, List<String> path, List<String> requires, List<String> terms,
                 List<String> related, List<String> detail, String source) {}
    static final Map<String,Entry> ALL = load();
    private static final Pattern FOLLOW = Pattern.compile("^(那|还|这个|那个|它|也|如果|换成|为什么|为啥|能不能|怎么|可以|会不会|是不是|what about|and |then |does |can i|why )|区别|有什么不同|一样吗|也会|也能|也要");
    private static final Pattern BOUNDARY = Pattern.compile("密钥|赞助|群额度|全服额度|api.?key|sponsor|quota|billing");
    private static final int MAX_CHARS = 950;

    private static Map<String,Entry> load() {
        try (var in = AskAiControls.class.getResourceAsStream("/assets/huhutalk/ask_ai/controls.json")) {
            if (in == null) return Map.of();
            var entries = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), Entry[].class);
            var map = new LinkedHashMap<String,Entry>();
            for (var entry : entries) {
                if (map.putIfAbsent(entry.id(),entry) != null) return Map.of();
            }
            return Collections.unmodifiableMap(map);
        } catch (Exception invalidResource) {
            return Map.of();
        }
    }

    private static String norm(String s) {
        return s == null ? "" : s.substring(0,Math.min(s.length(),512)).strip().toLowerCase(Locale.ROOT);
    }
    private static List<Entry> matches(String q) {
        if (q.length()<2) return List.of();
        var scores = new LinkedHashMap<Entry,Integer>();
        for (var entry : ALL.values()) {
            int score=0;
            for (var term : entry.terms()) {
                if (q.contains(term)) score=Math.max(score,term.length());
            }
            if (score>0) scores.put(entry,score);
        }
        return scores.entrySet().stream().sorted(Map.Entry.<Entry,Integer>comparingByValue().reversed())
                .map(Map.Entry::getKey).limit(2).toList();
    }

    static List<Entry> select(String question,List<AskAiClient.Turn> context) {
        var q=norm(question);
        if (q.isEmpty()) return List.of();
        var selected=new LinkedHashSet<>(matches(q));
        if (FOLLOW.matcher(q).find() && !BOUNDARY.matcher(q).find()) {
            for (int i=context.size()-1;i>=Math.max(0,context.size()-4);i--) {
                var previous=norm(context.get(i).question());
                if (BOUNDARY.matcher(previous).find()) break;
                var old=matches(previous);
                if (!old.isEmpty()) {
                    var last=old.get(0);
                    if (selected.isEmpty() || selected.stream().anyMatch(e ->
                            e.related().contains(last.id()) || last.related().contains(e.id()))) selected.add(last);
                    break;
                }
                if (!FOLLOW.matcher(previous).find()) break;
            }
        }
        if (selected.isEmpty()) return List.of();
        var first=selected.iterator().next();
        for (String id:first.related()) if (ALL.containsKey(id)) selected.add(ALL.get(id));
        return selected.stream().limit(3).toList();
    }

    static String describe(Entry e,boolean zh) {
        int i=zh?0:1;
        String lang=zh?"zh_cn":"en_us";
        String key="gui.huhutalk.guide."+e.id();
        String label=ManualTextSource.shippedText(lang,key);
        String help=ManualTextSource.shippedText(lang,key+".help");
        String detail=e.detail().get(i);
        String fact=(help==null?"":help)+" "+detail;
        if (fact.isBlank()) return "";
        return e.path().get(i)+(label==null?"":" → "+label)+" · "+fact.strip()+" "+e.requires().get(i);
    }

    static void append(List<AskAiClient.Source> sources,String question,List<AskAiClient.Turn> context,String language) {
        var entries=select(question,context);
        if (entries.isEmpty()) return;
        boolean zh=ManualTextSource.shippedLocale(language).equals("zh_cn");
        var out=new StringBuilder(zh?"按问题选相关控件，先解释原因再给操作路径。关联项不必一起改。不能推断当前值、读写权限或已授权。\n"
                :"Explain the relevant control and path. Related options need not change together. Never assume current values or authorization.\n");
        for (var e:entries) {
            var fact=describe(e,zh);
            if (!fact.isBlank() && out.length()+fact.length()+1<=MAX_CHARS) out.append(fact).append('\n');
        }
        sources.add(new AskAiClient.Source(zh?"公开帮助 · 控件用途与条件":"Public help · Controls and prerequisites",out.toString()));
    }
}
