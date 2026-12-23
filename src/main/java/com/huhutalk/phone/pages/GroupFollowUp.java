package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.network.GroupBudgetPayloads.Field;
import com.huhutalk.network.GroupRepairPayloads.Topic;
import com.huhutalk.phone.PhoneOverlay;
import java.text.Normalizer;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Client thread. A pointer to the last diagnosis, never a transcript, balance or authorization. */
final class GroupFollowUp {
    private GroupFollowUp() {}

    record Target(UUID group, Topic topic, long sequence, Field field, Integer preview) {}
    record Question(Field field, BudgetPreset preset, Integer value, boolean adjust, boolean ambiguous) {}
    private static Session owner;
    private static Target last;

    static String tr(String key,Object... args) { return PhoneText.tr("gui.huhutalk.follow."+key,args); }
    static void clear() { owner = null; last = null; }
    static void tick() {
        if (owner != null && (!owner.equals(Session.current()) || !owner.connection().getConnection().isConnected())) clear();
    }
    static void remember(UUID group, Topic topic, long sequence) {
        var session = Session.current();
        if (session.connection() == null || session.player() == null || session.level() == null) return;
        owner = session;
        var memory = AskAiSession.client();
        String scope = "group:"+group;
        memory.topic(scope);
        memory.select(scope);
        last = new Target(group,topic,sequence,Field.GROUP,null);
    }
    static Target current(String scope) {
        tick();
        return last != null && (scope.isEmpty() || last.group().toString().equals(scope)) ? last : null;
    }
    static void focus(Target target, Field field, Integer preview) {
        if (target == last && field != null)
            last = new Target(target.group(),target.topic(),target.sequence(),field,preview);
    }
    static void ask(UUID group) {
        PhoneOverlay.pushPage(AskAiPage.forGroup(group.toString()));
    }

    private static final Pattern EVENTS = Pattern.compile("事件|events?");
    private static final Pattern WORLD = Pattern.compile("全服|世界|每日调用|自动互动|world|dailycalls");
    private static final Pattern GROUP = Pattern.compile("群额度|本群|群赞助|这个群|群模型|groupquota|groupunits");
    private static final Pattern READ = Pattern.compile(
            "还(能|有|剩)|剩余|多少|上限|额度|预算|消耗|花费|费用|开销|计费|怎么算|什么意思|怎么用|什么用|区别|几次|几轮|够用|remaining|howmany|howmuch|quota|cost|budget|limit|explain");
    private static final Pattern PLAN = Pattern.compile("节省|日常|活跃|自定义|economy|everyday|active|custom");
    private static final Pattern CHANGE = Pattern.compile(
            "^(?:那|请|帮我|给我|把|将|就|改成|调到|调成|设为|设置为|换成|改为|改到|设成|调为|切换到|切到|用|本群|这个群|群额度|群赞助|额度|每日调用|上限|全服|世界|事件|预算|的|set|switch|to|please|groupquota|world|dailycalls|events)*+(节省|日常|活跃|自定义|economy|everyday|active|custom|[0-9]{1,9})(?:档|模式|次|单位|个|吧|档位)?$");
    private static final Pattern COMMAND = Pattern.compile("改成|调到|调成|设为|设置为|换成|改为|改到|设成|调为|切换到|切到|set|switch");

    static Question parse(String input, Field previous) {
        String q = Normalizer.normalize(input,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\s，,。!?！？]+","");
        q = q.replace("主动群事件","事件预算").replace("自动请求","每日调用");
        if (q.isEmpty() || q.length()>96 || q.contains("私聊") || q.contains("私信") || q.contains("private")
                || q.contains("另一个群") || q.contains("别的群") || q.contains("其他群") || q.contains("帧率") || q.contains("音量") || q.contains("光标") || q.contains("壁纸")) return null;
        if (q.matches("(?:确认|同意|授权|确定|保存|确认保存|取消|confirm|save|cancel)"))
            return new Question(previous,null,null,false,false);
        boolean event = EVENTS.matcher(q).find();
        boolean world = WORLD.matcher(q).find() && (!event || q.contains("调用"));
        boolean group = GROUP.matcher(q).find();
        boolean mixed = (event?1:0)+(world?1:0)+(group?1:0)>1;
        Field field = event ? Field.EVENTS : world ? Field.CALLS : group ? Field.GROUP : previous;
        var change = CHANGE.matcher(q);
        boolean adjust = change.matches() && COMMAND.matcher(q).find()
                && !input.matches(".*[0-9０-９][,，。 ]+[0-9０-９].*");
        var plan = PLAN.matcher(q);
        boolean hasPlan = plan.find();
        if (!adjust && !hasPlan && COMMAND.matcher(q).find() && q.matches(".*[0-9].*")
                && (group || event || world || q.matches("^(?:请|那|帮我|给我)*(调到|改到|设为|改成|设置为)[0-9.+-].*")))
            return new Question(null,null,null,false,true);
        if (hasPlan && !adjust && !READ.matcher(q).find() && !q.matches(".*(档|模式|调到|改成|设为|预设|preset|switch|set).*"))
            return null;
        if (!adjust && !hasPlan && !READ.matcher(q).find()
                && !q.matches(".*(调高|调低|提高|降低|调一下|增加一点|再加点).*")) return null;
        if (!adjust && !hasPlan && !group && !event && !world &&
                !q.matches(".*(额度|预算|调用|消耗|费用|开销|计费|几次|几轮|用多少|剩多少|还剩|够用|调高|调低|remaining|cost|quota|budget|limit|howmany|howmuch).*"))
            return null;
        if (mixed) return new Question(null,null,null,false,true);
        BudgetPreset preset = !hasPlan ? null : switch (plan.group()) {
            case "节省","economy" -> BudgetPreset.SAVE;
            case "日常","everyday" -> BudgetPreset.DAILY;
            case "活跃","active" -> BudgetPreset.ACTIVE;
            default -> BudgetPreset.CUSTOM;
        };
        if (hasPlan && plan.find()) return new Question(null,null,null,false,true);
        Integer value = adjust && !hasPlan ? Integer.valueOf(change.group(1)) : null;
        if (!hasPlan && !adjust && q.matches(".*(这样|那样|刚才的|这个档|that|wouldit).*") && last != null
                && last.field()==field) value = last.preview();
        return new Question(field,preset,value,adjust,false);
    }
}
