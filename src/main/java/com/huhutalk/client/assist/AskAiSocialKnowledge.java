package com.huhutalk.client.assist;

import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.core.social.SocialPolicyStore.Rhythm;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Read-only public facts. No player state, action or permission is carried between requests. */
public final class AskAiSocialKnowledge {
    private AskAiSocialKnowledge() {}

    private enum Topic {
        GROUP("群聊|群里|群内|本群|群组|群额度|群赞助|群事件|开聊|群活跃|群.{0,3}调度|群.{0,3}说话|群.{0,3}热闹|群.{0,3}档位|group chat|group quota|group allowance|my group"),
        SHARING("私聊|私信|私下|单独.{0,5}(找|聊)|主动.{0,4}找我|找我聊天|主动联系|分享偏好|分享日常|分享地点|多分享|private chat|direct message|message me|sharing preference"),
        SPACE("朋友圈|空间动态|空间.{0,3}(发|回复|评论|分享|更新)|发动态|动态.{0,5}(发|评论|回复|间隔|额度)|发空间|空间分享|空间评论|空间发帖|moments|space post|social feed|post more"),
        PACE("活跃(度|程度|档|模式)|互动(节奏|频率|档位)|自动互动|自主互动|主动互动|节省档|日常档|安静.{0,3}秒|activity (level|preset)|interaction frequency"),
        LIMIT("全服.{0,4}(额度|调用|限额|上限)|群.{0,3}(额度|预算|限额)|群事件|自动(请求|调用)|自主额度|群赞助|不限额|server quota|world quota|group quota|group events|automatic calls|sponsor"),
        NOISE("太吵|打扰|清静|安静点|少说点|刷屏|太频繁|too chatty|too noisy|less often"),
        LIVELY("热闹|冷清|多说点|太安静|多聊|聊得少|talk more|话太少|不爱说话|不冒泡|不主动|more lively|more talkative|too quiet"),
        SHARED("三(个)?(地方|渠道|边).{0,12}(冒泡|共用|消耗|花|算)|各渠道|一起冒泡|all three channels|three channels");
        final Pattern pattern;
        Topic(String terms) { pattern = Pattern.compile(terms); }
    }

    private static final Pattern COST = Pattern.compile("额度|预算|调用|用量|赞助|开销|扣费|花费|收费|花钱|烧钱|花的|付钱|谁付|共用|算进去|用完|用光|耗尽|限额|免费|quota|cost|pay|charge|budget|allowance");
    private static final Pattern FOLLOW = Pattern.compile("^(那|所以|然后|就是|如果|这个|那个|它|这两|两者|哪个|怎么选|为什么|还有|what about|and |so |then |which |how about)|各个档|有啥区别|有什么不同|调高|调低|开到最高|自己开口|也算|还收|difference|does that|do i pay");
    private static final Pattern OTHER = Pattern.compile("相机|拍照|通话|视频|语音|扬声器|声音|音量|麦克风|配色|主题色|字体|画质|渲染|光影|动画|亮度|图库|壁纸|光标|铃声|按键|密钥|api.?key|camera|voice|audio|volume|video|font|theme|shader|animation|brightness|wallpaper");
    private static final Pattern DETAIL = Pattern.compile("档位|活跃|节省|日常|自定义|频率|间隔|等待|多久|多长|几分钟|preset|interval|active|how often");
    private static final Pattern PLAYER = Pattern.compile("自己开口|我(自己)?(主动|先)|手动发|玩家(主动|发)|我发|我说|自己发|i (start|send|speak)|player message");

    private static String normalized(String s) {
        return s == null ? "" : s.substring(0, Math.min(512, s.length())).strip().toLowerCase(Locale.ROOT);
    }

    private static EnumSet<Topic> direct(String q) {
        var result = EnumSet.noneOf(Topic.class);
        for (Topic topic : Topic.values()) if (topic.pattern.matcher(q).find()) result.add(topic);
        if (OTHER.matcher(q).find() && !result.contains(Topic.LIMIT)) result.clear();
        return result;
    }

    private static boolean follows(String q) {
        return !q.isBlank() && !OTHER.matcher(q).find()
                && (FOLLOW.matcher(q).find() || COST.matcher(q).find() || DETAIL.matcher(q).find() || PLAYER.matcher(q).find());
    }

    private static final Pattern SPECIFIC = Pattern.compile("赞助|额度|自动|主动|群聊|互动|动态|私聊|预算|限额|autonom|proactive|quota|allowance|group chat|private chat|posts|budget|sponsor");
    private static final Pattern MIXED = Pattern.compile("联系人|删除|撤回|头像|截图|好友|相册|权限|模型|任务|外出|图片|绑定|转发|表情|隐私|可见|sos|contact|delete|avatar|permission|privacy|photo|task|model");

    /** Read only user questions from the same bounded context already approved for this request. */
    public static void append(List<AskAiClient.Source> sources, String question, List<AskAiClient.Turn> context, String language, int publicManualCount) {
        String q = normalized(question);
        var topics = direct(q);
        if (follows(q) && (topics.isEmpty() || FOLLOW.matcher(q).find() || topics.equals(EnumSet.of(Topic.PACE)))) {
            for (int i = context.size()-1; i >= Math.max(0,context.size()-4); --i) {
                var turn = context.get(i);
                if (turn == null) break;
                String previous = normalized(turn.question());
                var last = direct(previous);
                if (last.isEmpty() && !follows(previous)) break;
                topics.addAll(last);
                if (!last.isEmpty() && !FOLLOW.matcher(previous).find()) break;
            }
        }
        if (topics.isEmpty()) return;
        boolean group = topics.contains(Topic.GROUP);
        boolean pace = topics.contains(Topic.PACE) || topics.contains(Topic.NOISE) || topics.contains(Topic.LIVELY) || DETAIL.matcher(q).find();
        boolean quota = topics.contains(Topic.LIMIT) || topics.contains(Topic.SHARED) || COST.matcher(q).find() || PLAYER.matcher(q).find();
        boolean compare = DETAIL.matcher(q).find() || q.matches(".*(区别|不同|怎么选|difference|which one).*");
        boolean share = topics.contains(Topic.SHARING) || topics.contains(Topic.SPACE) || topics.contains(Topic.NOISE);
        boolean zh = language != null && language.toLowerCase(Locale.ROOT).startsWith("zh");
        // Trim weak manual matches only on short, focused public questions.
        // Setting facts and scoped snapshots are never in this prefix.
        if (publicManualCount > 0 && q.length() <= 80 && !OTHER.matcher(q).find() && !MIXED.matcher(q).find()
                && (pace || quota || (share && topics.contains(Topic.SPACE) && topics.contains(Topic.SHARING)))) {
            sources.subList(0, publicManualCount).removeIf(source -> !SPECIFIC.matcher(source.title()).find());
        }
        var body = new StringBuilder(zh
                ? "以下是本版本的公开帮助，优先于旧回答。预设并非当前值，不推断权限。简要回答并指明相关设置。\n"
                : "Public presets and paths, never evidence of live values or permission. Explain the relationship and give a short path. State assumptions for ambiguous questions.\n");
        if (group || pace) body.append(zh
                ? "设置→群聊管理→选群→活跃程度，调本群自主开聊。全服·主动互动规则控制各渠道节奏；只改本群不会直接改私聊和动态。群聊取本群和全服较慢的间隔；群内安静等待从最后发言算，另须满足调度、权限和额度，间隔到只代表有机会。\n"
                : "Settings > Group management > select group > Activity controls autonomous openings. Server proactive rules set channel pacing. The slower group/server interval applies. Quiet time after chat is separate. Eligibility, scheduling and limits still apply; no guaranteed message.\n");
        if (pace) {
            if (compare) addPresets(body, zh);
            body.append(zh ? "节省减少打扰，日常折中，活跃更频繁且可能增加费用。第四档自定义记忆上次手调间隔。比较档位时含自定义。节奏和额度可分开调，但升档可能同步上调全服节奏及推荐额度，取决于权限、原档和界面确认。不会覆盖自定义额度或代开赞助。\n"
                    : "Save reduces interruptions, Daily balances cost, Active may cost more. Custom remembers manual intervals. Eligible upgrades may also raise server pacing and limits subject to permissions and confirmation, never overwrite custom quotas or authorize sponsorship.\n");
        }
        if (quota || group) body.append(zh
                ? "全服·主动互动规则→查看用量/额度细则。自主群聊、主动私聊、空间发帖和自动评论共享全服自动调用。群自主开聊另受群事件限制，一次事件可有多次模型请求。群聊与额度管理的“本群额度”按模型请求限制付款人在此群的赞助，玩家发起的对话也可能使用赞助。单玩家群有女仆时可用本人模型，多玩家群需有效赞助。群主能改节奏，无权替他人提额。适用限制各自检查，任一耗尽可阻止对应自动活动，不相加，也不要求本群数字小于全服。玩家主动群聊不占自主调用额度，仍需有效付款，可能消耗赞助并产生模型费。\n"
                : "Server rules > usage and limits. Autonomous group chat, DMs, posts and comments share server automatic calls. Group openings also use events; one event may involve several calls. Group and quota management limits a payer's sponsorship in that group. Each applicable limit must pass, not additive or numerically ordered. Player-initiated group chat bypasses the automatic quota but still requires valid payment and may consume sponsorship and incur fees.\n");
        if (quota && (!pace || q.matches(".*(重置|不限|恢复|reset|unlimited).*"))) body.append(zh
                ? "UTC 零点刷新。全服重置或不限额同时作用于群事件和自动调用，不解除个人赞助限制、不退款。仅有权限者在独立确认页操作。\n"
                : "UTC daily reset. Server reset/unlimited covers both events and calls, not personal sponsorship or refunds. Requires authority and separate confirmation.\n");
        if (share) body.append(zh
                ? "朋友圈即空间动态。设置→女仆主动联系与互动→单女仆→选择女仆，‘她更喜欢在哪里分享’选私聊、空间或随性格，‘她多常想分享日常’选少说、随性格或多分享。换渠道只改地点，保留频率；少说会减少整体分享。动态还受全服发帖许可限制，自动评论与回复有独立设置。偏好不保证发言。检查全服允许、主人与女仆主动互动开关、对应私聊或动态权限和共享额度。多个候选者由调度选人。\n"
                : "Moments are Space posts. Settings > proactive interactions > individual maid: sharing outlet (DM, Space or personality) and frequency (less, personality, more) are independent preferences, not guarantees. To shift sharing to DMs change only the outlet; reducing frequency affects all sharing. Check world, owner, maid, channel permissions and shared calls. Scheduling selects among candidates.\n");
        if (share && topics.contains(Topic.SPACE)) body.append(zh
                ? "单女仆有独立开关“允许自主发布空间动态”，有权时可关闭自主发帖。只想更多私聊时先改地点即可，不必关闭发帖或降低分享频率。\n"
                : "The individual maid also has a separate permission to publish posts autonomously. Authorized players may switch it off. For more DMs, first change the outlet alone.\n");
        if (pace && compare) body.append(zh
                ? "当前问题涉及活跃程度。比较时用上表列出节省、日常、活跃的群间隔分钟和自定义，分清秒和次数，说明升档可能联动全服。"
                : "For activity comparisons give all three group intervals in minutes and explain Custom and conditional server synchronization.");
        sources.add(new AskAiClient.Source(zh ? "公开帮助 · 自主互动规则" : "Public help · Proactive interactions", body.toString()));
    }

    private static void addPresets(StringBuilder body, boolean zh) {
        body.append(zh ? "三档推荐值（非当前值）：\n"
                : "Presets (minutes except quiet seconds; recommended daily server limits):\n");
        for (PaceProfile p : PaceProfile.values()) {
            var r = Rhythm.valueOf(p.name());
            var w = WorldQuotaRecommendation.valueOf(p.name());
            body.append(zh ? switch(p) {case SAVE -> "节省";case DAILY -> "日常";case ACTIVE -> "活跃";} : p.name())
                    .append(zh ? " 群" : " group ").append(p.window()/60)
                    .append(zh ? "分钟 安静" : " quiet s ").append(p.quiet)
                    .append(zh ? "秒 全服私聊" : " server DM ").append(r.privateMinutes)
                    .append(zh ? "分钟 动态" : " posts ").append(r.spaceMinutes)
                    .append(zh ? "分钟；每日推荐群事件" : " events ").append(w.events(0))
                    .append(zh ? " 自动调用" : " calls ").append(w.calls(0)).append('\n');
        }
    }
}
