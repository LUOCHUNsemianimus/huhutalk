package com.huhutalk.phone.pages;

import com.huhutalk.client.assist.AskAiTools;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import java.util.*;
import java.util.regex.Pattern;
import com.huhutalk.client.assist.AskAiClient;
import java.util.function.BooleanSupplier;

/** Never resolve arbitrary setting names, server objects or localized resource-pack text. */
final class AskAiLookup implements AskAiTools.Lookup {
    static final Map<String,String> TOPICS;
    static {
        var topics = new LinkedHashMap<String,String>();
        topics.put("microphone_noise_pause","mic threshold silence");
        topics.put("voice_synthesis","voice binding clone design");
        topics.put("video_calls","groupfps fast fps quality rear");
        topics.put("video_shaders","pp pm gp gm");
        topics.put("appearance","style theme cursor casepick icon");
        topics.put("display","desktop ink aspect size font light");
        topics.put("notifications","dnd whisper immersive");
        topics.put("animations","message ui typing max");
        topics.put("camera_gallery","photo gallery selfie landscape");
        topics.put("contacts_history","contact history memory");
        topics.put("chat_replies","reply toolbar buttons");
        topics.put("rescue_supply","rescue supply sos");
        topics.put("social_activity","autonomy owner maid outing world");
        topics.put("groups_budget","group budget payer personal");
        topics.put("space_posts","space likes timing privacy");
        topics.put("profile_sharing","cover forward privacy");
        topics.put("assistant","ai memory vision");
        TOPICS = Collections.unmodifiableMap(topics);
    }

    private final boolean zh;
    private final BooleanSupplier authorized;
    AskAiLookup(String language, BooleanSupplier authorized) {
        this.zh = language.startsWith("zh");
        this.authorized = authorized;
    }

    public Set<String> topics() { return TOPICS.keySet(); }

    private static String local(String id) {
        if (id.equals("threshold")) return HuhuTalkClientSettings.groupMicrophone().thresholdDbfs()+" dBFS";
        return switch (id) {
            case "silence" -> SettingsGuide.SILENCE.read()+" ms";
            case "typing" -> SettingsGuide.TYPING.read()+" ms";
            case "max" -> SettingsGuide.MAX.read()+" ms";
            case "fps" -> SettingsGuide.FPS.read()+" fps";
            case "groupfps" -> SettingsGuide.GROUPFPS.read()+" fps";
            case "style" -> SettingsGuide.STYLE.read()==1 ? "modern" : "pixel";
            case "light","size","font" -> SettingsGuide.valueOf(id.toUpperCase(Locale.ROOT)).read()+"%";
            case "mic","fast","rear","message","ui","ink","dnd","whisper","immersive","pp","pm","gp","gm" ->
                    SettingsGuide.valueOf(id.toUpperCase(Locale.ROOT)).read()==1 ? "on" : "off";
            default -> "";
        };
    }

    public String read(String topic, boolean state) {
        if (!authorized.getAsBoolean() || !TOPICS.containsKey(topic)) return null;
        var text = new StringBuilder(zh ? "随包帮助。仅标注本机值的项可确认现状，其余未知。\n"
                : "Bundled help. Only marked local values are known. All other state is unknown.\n");
        for (var id : TOPICS.get(topic).split(" ")) {
            var entry = AskAiControls.ALL.get(id);
            if (entry == null) continue;
            String fact = AskAiControls.describe(entry,zh);
            if (fact.isBlank()) continue;
            String value = state ? local(id) : "";
            if (!value.isEmpty()) fact += (zh ? " 本机值=" : " Local=")+value;
            if (text.length()+fact.length()<1400) text.append(fact).append('\n');
        }
        return text.toString();
    }

    record Plan(List<AskAiClient.Source> sources, AskAiLookup fallback) {}

    // Symptom clusters supplement the shipped control names. Never infer a topic from a model answer.
    private static final Pattern PRIVATE = Pattern.compile(
            "密钥|赞助|付款|额度|扣费|账号|密码|api.?key|password|token|payment|sponsor|billing|quota");
    private static final Pattern NOW = Pattern.compile(
            "目前|现在|这次|再查|查一下|查到|查查|刚改|改完|刚调|重新|多少|几秒|几张|多久|多响|数值|状态|current|right now|how (long|many|loud)|check again");
    private static final Pattern RECHECK = Pattern.compile(
            "^(那|它|这个|我?刚(改|调|换)了?|改完(了)?|再查|重新查|改了|再看|查查|帮我看)?[，, ]*"
            + "(现在|目前|这次|还是|刚才|一下)(呢|的值|多少|多久|是多少|是什么|怎么样|生效了吗|变了吗|还有吗|开着吗|关了吗)?"
            + "([，。？！,.?! ]|只报|最新|数值|当前|不要|别|用|上次|的|旧值|结果|只要)*$"
            + "|^(what about now|and now|check again|now|i changed it)[? .]*$");
    private static final Pattern INTERRUPTION = Pattern.compile("抢话|抢我.{0,3}话|插嘴|interrupts? me|talks over me");
    private static final Pattern NOISE = Pattern.compile(
            "多响|多大声|音量门槛|收音|没开口|没出声|没讲话|敲击|键盘声|环境音|how loud|noise gate|background noise");
    private static final Pattern PAUSE = Pattern.compile(
            "换气|喘气|停一下|停了下|后半句|后半截|还没讲完|pause mid|take a breath");
    private static final Pattern PAGE = Pattern.compile("换页|翻页|页面过渡|硬切|切屏|page transition|switch pages");
    private static final Pattern TEXT = Pattern.compile("字.{0,4}(慢|冒|跳|蹦)|逐字|消息动画|typewriter|letter by letter");
    private static final Pattern MULTI = Pattern.compile("多人|多路|好几人|好几个|小窗|一堆|group|multiple");
    private static final Pattern VIDEO = Pattern.compile("帧|幻灯片|露脸|画面|每秒|fps|frames|slideshow");
    private static final Pattern IMAGE = Pattern.compile("那张|这张|拍的|拍完|相片|photo|picture");
    private static final Pattern MISSING = Pattern.compile("没了|不见|找不到|在哪|存|留底|missing|find|saved");
    private static final Pattern MIRROR = Pattern.compile("镜像|反的|反了|左右颠倒|mirrored|backwards");
    private static final Pattern SELF = Pattern.compile("自己|自拍|前置|字|selfie|front camera");
    private static final Pattern SINGLE = Pattern.compile("只|单独|别动|不动|保留|only|leave .* alone");
    private static final Pattern LIMITED = Pattern.compile("别替|别帮|不要改|只想知道|只查|don't change|just check");

    private static boolean hit(Pattern pattern, String text) { return pattern.matcher(text).find(); }

    private static List<String> targets(String q) {
        var keys = new LinkedHashSet<String>();
        if (hit(PAUSE,q)) keys.add("silence");
        if (hit(NOISE,q) && !q.contains("自动收音")) keys.add("threshold");
        if (hit(PAGE,q)) keys.add("ui");
        if (hit(TEXT,q)) keys.add("message");
        if (hit(MULTI,q) && hit(VIDEO,q)) keys.add("groupfps");
        if (hit(IMAGE,q) && hit(MISSING,q)) keys.add("photo");
        if (hit(SELF,q) && hit(MIRROR,q)) keys.add("selfie");
        for (var e : AskAiControls.ALL.values()) {
            if (e.terms().stream().anyMatch(t -> t.length()>=2 && q.contains(t))) {
                if (e.id().equals("mic") && keys.contains("threshold")) continue;
                keys.add(e.id());
            }
        }
        return List.copyOf(keys);
    }

    static List<String> focus(String q, List<AskAiClient.Turn> history) {
        if (hit(PRIVATE,q)) return List.of();
        var keys = targets(q);
        if (!keys.isEmpty() || !hit(NOW,q) || !hit(RECHECK,q)) return keys;
        // Only inherit an unambiguous recent user topic, and never step across a subject change.
        for (int i=history.size()-1; i>=Math.max(0,history.size()-4); i--) {
            String prior = history.get(i).question().toLowerCase(Locale.ROOT);
            if (hit(PRIVATE,prior) || hit(INTERRUPTION,prior)) break;
            var previous = targets(prior);
            if (!previous.isEmpty()) return previous.size()==1 ? previous : List.of();
            if (!hit(RECHECK,prior) || !hit(NOW,prior)) break;
        }
        return List.of();
    }

    // A sibling previously requested by the player may be relevant, but is never a second edit.
    private String preserve(List<String> ids, List<AskAiClient.Turn> history) {
        if (ids.size()!=1 || history.isEmpty()) return "";
        String previous=history.get(history.size()-1).question().toLowerCase(Locale.ROOT);
        if (!hit(NOW,previous) || hit(PRIVATE,previous)) return "";
        var before=targets(previous);
        String target=ids.get(0);
        if (before.size()!=2 || !before.contains(target)) return "";
        String sibling=before.get(0).equals(target) ? before.get(1) : before.get(0);
        if (TOPICS.values().stream().noneMatch(keys -> Arrays.asList(keys.split(" ")).containsAll(before))) return "";
        String value=local(sibling);
        if (!value.equals("on") && !value.equals("off")) return "";
        String language=zh ? "zh_cn" : "en_us";
        String label=ManualTextSource.shippedText(language,"gui.huhutalk.guide."+sibling);
        String name=ManualTextSource.shippedText(language,"gui.huhutalk.guide."+target);
        if (label==null || name==null) return "";
        String state=zh ? (value.equals("on") ? "开启" : "关闭") : value;
        return zh ? "唯一操作目标是"+name+"。"+label+"刚核对为"+state+"，保持"+state+"。不得建议切换它，也不能暗示它处于相反状态。"
                : "Only discuss changing "+name+". Keep "+label+" unchanged. Just verified: "+state+".";
    }

    Plan plan(String question, List<AskAiClient.Turn> history, List<AskAiClient.Source> sources) {
        if (!authorized.getAsBoolean()) return new Plan(sources,null);
        String q=question.strip().toLowerCase(Locale.ROOT);
        if (hit(PRIVATE,q)) return new Plan(sources,this);
        var ids=focus(q,history);
        boolean clarify=hit(INTERRUPTION,q) && ids.isEmpty();
        var facts=new StringBuilder();
        var snapshot = new StringBuilder();
        boolean known=!ids.isEmpty() && ids.size()<=3;
        if (clarify) {
            facts.append("Ask which situation first: early end of speech, overlapping playback or chat. Do not assume a cause.\n");
        } else if (known) {
            for (var id:ids) {
                var entry=AskAiControls.ALL.get(id);
                if (entry==null) { known=false; break; }
                String detail=AskAiControls.describe(entry,zh);
                if (detail.isBlank()) { known=false; break; }
                String value=hit(NOW,q) ? local(id) : "";
                if (value.isEmpty() && hit(NOW,q)) known=false;
                facts.append(detail);
                if (!value.isEmpty()) {
                    String label=ManualTextSource.shippedText(zh?"zh_cn":"en_us","gui.huhutalk.guide."+id);
                    snapshot.append(label==null?id:label).append(" [now=").append(value).append("]\n");
                }
                facts.append('\n');
            }
        }
        String instruction=snapshot.isEmpty() ? "Previous answers cannot verify current settings. Clarify uncertainty. " : "";
        if (hit(SINGLE,q)) instruction+="Only discuss the requested change. Leave other switches as they are. ";
        if (hit(LIMITED,q)) instruction+="Explain only; do not claim any edits. ";
        if (known && hit(SINGLE,q)) facts.append(preserve(ids,history));
        if (!snapshot.isEmpty()) {
            facts.append(zh ? "本条问题提交后，客户端已重新读取以下设置。即使与上轮相同也是本次新值。先直接报出实际设置值，忽略历史读数。\n"
                    : "Live settings re-read AFTER this question was submitted. Report these first; ignore historical values.\n");
            facts.append(snapshot);
        }
        var result=new ArrayList<>(sources);
        if (known && ids.size()==1) result.removeIf(s -> s.title().equals("公开帮助 · 控件用途与条件")
                || s.title().equals("Public help · Controls and prerequisites"));
        result.add(new AskAiClient.Source(zh?"本轮核对":"Current request",instruction+"\n"+facts));
        return new Plan(List.copyOf(result), known || clarify ? null : this);
    }


}
