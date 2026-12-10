package com.huhutalk.client.assist;

import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.core.social.SocialPolicyStore.Effective;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 问问 AI 在女仆上下文里的按次只读设置适配器。
 *
 * <p>页面每次有效提问、短续问和重试都会创建一个新的 {@link Attempt}，并通过现有
 * {@code SocialSettingsClient.request(..., Field.READ, 0)} 读取一次当前女仆的已保存设置。
 * 只有仍属于同一页面作用域、同一服务端连接/存档维度/玩家以及同一目标的成功回执才会被接受；
 * 旧回执、迟到回执、会话变化和页面关闭都在这里退化为无事实结果，页面据此只显示本地说明并保留重试，
 * 不会把上一份事实或历史发送给模型。</p>
 *
 * <p>本类还是唯一的事实允许列表：{@link #facts(Snapshot, String, Text)} 只投影女仆社交设置页
 * 已公开的解释字段（开关、生效值、外出/暂停工作权限、分享频率与地点偏好），并按问题做有界投影。
 * 全服策略、本人其它设置、其他女仆、原始配置、私聊/群消息、凭据和角色信息都不在这里。</p>
 */
public final class AskAiMaidSettingsRead {

    /** 一次读取尝试的结局；只有 {@link #OK} 会带来可发送事实。 */
    public enum Outcome {
        OK,
        MISSING_CHANNEL,
        FAILED,
        UNAVAILABLE,
        FORBIDDEN,
        STORAGE_ERROR,
        INVALID,
        SESSION_LOST,
        LATE
    }

    /** 女仆社交设置页公开的解释字段，按问题投影时使用。 */
    public enum Fact { SOCIAL, PRIVATE_CHAT, SPACE_POST, SPACE_INTERACTION, OUTING, PAUSE_WORK, SHARING, OUTLET }

    /** 页面渲染边界；生产用 {@code PhoneText::tr}，测试注入纯函数本地化。 */
    public interface Text {
        String tr(String key, Object... args);
    }

    /**
     * 一次读取的结果。{@link Outcome#OK} 只代表授权读取成功，{@code selected} 为空时
     * 表示这个问题明确不需要附社交事实（例如与女仆设置无关的问题）；页面据此仍可正常
     * 发送提问，但不会把当前社交设置交给模型。
     */
    public record Result(Outcome outcome, String facts, List<Fact> selected) {
        public Result {
            selected = selected == null ? List.of() : List.copyOf(selected);
        }

        public Result(Outcome outcome, String facts) {
            this(outcome, facts, List.of());
        }

        public boolean hasFacts() {
            return outcome == Outcome.OK && facts != null && !facts.isBlank();
        }
    }

    /**
     * 一次按次读取尝试。{@code id} 每次提问/重试都会变化，迟到的旧回执因此不能覆盖新结果；
     * {@code session} 与 {@code scope} 固定为页面打开时的作用域，用来识别会话/目标变化。
     */
    public record Attempt(long id, String maidId, Object session, String scope, boolean channelAvailable) {
        public Attempt {
            Objects.requireNonNull(maidId, "maidId");
            if (maidId.isBlank()) throw new IllegalArgumentException("Maid ID is required");
            Objects.requireNonNull(scope, "scope");
        }
    }

    private static final AtomicLong NEXT_ATTEMPT = new AtomicLong();

    private AskAiMaidSettingsRead() {}

    /** 新建一次读取尝试；同一问题重试也必须调用本方法取得新回执票据。 */
    public static Attempt begin(String maidId, Object pageSession, String scope, boolean channelAvailable) {
        return new Attempt(NEXT_ATTEMPT.incrementAndGet(), maidId, pageSession, scope, channelAvailable);
    }

    /** 现有客户端的只读能力查询：常规回执频道或预算频道任一可用即可承载 READ。 */
    public static boolean readChannelAvailable(Session session) {
        return session != null && session.supportsRead();
    }

    /** 走现有社交设置 READ 请求；maidId 来自女仆社交设置页，调用方不得解析聊天文本。 */
    public static CompletableFuture<Receipt> request(Session session, String maidId) {
        return SocialSettingsClient.request(session, maidId, Field.READ, 0);
    }

    /**
     * 校验回执归属并投影事实。{@code current} 是页面当前持有的尝试；它不等于 {@code attempt}
     * 即视为迟到回执。{@code currentSession}/{@code currentScope} 用来识别连接、存档维度、玩家、
     * 页面或目标变化。失败、拒绝和缺频道都返回无事实结果。
     *
     * <p>{@code priorIntent} 是本段对话最近一次成功确认的字段意图；只有短续问且没有新的
     * 明确主题时才复用它，避免把「还有呢」默认扩大成整套社交状态。</p>
     */
    public static Result accept(Attempt attempt, Attempt current, Object currentSession, String currentScope,
                                Receipt receipt, Throwable failure, String question, Text text,
                                Collection<Fact> priorIntent) {
        if (attempt == null || current == null || attempt.id() != current.id()) {
            return new Result(Outcome.LATE, "");
        }
        if (currentSession == null || !currentSession.equals(attempt.session())
                || currentScope == null || !currentScope.equals(attempt.scope())) {
            return new Result(Outcome.SESSION_LOST, "");
        }
        if (!attempt.channelAvailable()) {
            return new Result(Outcome.MISSING_CHANNEL, "");
        }
        if (failure != null || receipt == null) {
            return new Result(Outcome.FAILED, "");
        }
        Outcome outcome = switch (receipt.status()) {
            case OK -> receipt.snapshot() == null ? Outcome.FAILED : Outcome.OK;
            case UNAVAILABLE -> Outcome.UNAVAILABLE;
            case FORBIDDEN -> Outcome.FORBIDDEN;
            case STORAGE_ERROR -> Outcome.STORAGE_ERROR;
            case INVALID -> Outcome.INVALID;
        };
        if (outcome != Outcome.OK) {
            return new Result(outcome, "");
        }
        List<Fact> selected = selectFacts(question, priorIntent);
        String facts = renderFacts(receipt.snapshot(), selected, text);
        // 授权读取成功但问题不需要任何社交字段时也为 OK；页面会发送提问而不附当前事实。
        return new Result(Outcome.OK, facts, selected);
    }

    /** 兼容入口：没有可复用的已确认字段意图。 */
    public static Result accept(Attempt attempt, Attempt current, Object currentSession, String currentScope,
                                Receipt receipt, Throwable failure, String question, Text text) {
        return accept(attempt, current, currentSession, currentScope, receipt, failure, question, text, List.of());
    }

    /** 页面状态提示使用的语言键后缀；无警告时返回空串。 */
    public static String statusKey(Outcome outcome) {
        return switch (outcome) {
            case OK, LATE -> "";
            case MISSING_CHANNEL -> "maid_read_missing_channel";
            case FAILED -> "maid_read_failed";
            case UNAVAILABLE -> "maid_read_unavailable";
            case FORBIDDEN -> "maid_read_forbidden";
            case STORAGE_ERROR -> "maid_read_storage_error";
            case INVALID -> "maid_read_invalid";
            case SESSION_LOST -> "maid_read_session_lost";
        };
    }

    /**
     * 事实组装入口：只输出允许的女仆设置字段。明确命中的主题只投影相关字段；明确设置概览
     * 才给完整但有界的允许列表；短续问复用本段对话已确认的字段意图；明确无关的问题不附任何
     * 社交事实。字段标签由调用方提供的 {@link Text} 渲染，页面发送时传入随包文案。
     */
    public static String facts(Snapshot snapshot, String question, Text text, Collection<Fact> priorIntent) {
        return renderFacts(snapshot, selectFacts(question, priorIntent), text);
    }

    /** 兼容入口：没有可复用的已确认字段意图。 */
    public static String facts(Snapshot snapshot, String question, Text text) {
        return facts(snapshot, question, text, List.of());
    }

    /** 用给定字段投影渲染事实；没有字段或没有可用文案时返回空串，页面不会附加设置来源。 */
    public static String renderFacts(Snapshot snapshot, Collection<Fact> selected, Text text) {
        if (snapshot == null || text == null || selected == null || selected.isEmpty()) {
            return "";
        }
        var lines = new ArrayList<String>();
        for (Fact fact : selected) {
            addLine(lines, factLine(snapshot, fact, text));
        }
        if (lines.isEmpty()) {
            return "";
        }
        String intro = text.tr("gui.huhutalk.ask_ai.maid_facts_intro");
        return intro == null || intro.isBlank() ? String.join("\n", lines) : intro + "\n" + String.join("\n", lines);
    }

    private static void addLine(List<String> lines, String line) {
        if (line != null && !line.isBlank()) {
            lines.add(line);
        }
    }

    /**
     * 顺序填充随包语言里的 {@code %s} 占位符。随包文案是可信输入，但不假设出现
     * {@code String.format} 的其它格式说明符（例如字面量百分号），因此只替换实际参数个数。
     */
    public static String fillShipped(String raw, Object... args) {
        if (raw == null) {
            return "";
        }
        String text = raw;
        for (Object arg : args) {
            int at = text.indexOf("%s");
            if (at < 0) {
                break;
            }
            text = text.substring(0, at) + arg + text.substring(at + 2);
        }
        return text;
    }

    /**
     * 按问题选择公开字段。优先级：明确主题 → 明确设置概览 → 短续问复用已确认意图 →
     * 无关问题空集。空集不会退化成整套设置，只会让这一次提问不带社交状态。
     */
    static List<Fact> selectFacts(String question, Collection<Fact> priorIntent) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String query = question.toLowerCase(Locale.ROOT);
        var selected = EnumSet.noneOf(Fact.class);
        if (any(query, "主动", "社交", "互动", "联系", "私聊", "私信", "消息",
                "social", "contact", "proactive", "private", "message", "chat")) {
            selected.add(Fact.SOCIAL);
            selected.add(Fact.PRIVATE_CHAT);
        }
        if (any(query, "空间", "动态", "帖子", "发帖", "评论", "回复", "点赞",
                "space", "post", "comment", "reply", "like")) {
            selected.add(Fact.SPACE_POST);
            selected.add(Fact.SPACE_INTERACTION);
        }
        if (any(query, "外出", "出游", "暂停工作", "打断工作", "outing", "pause work", "interrupt work")) {
            selected.add(Fact.OUTING);
            selected.add(Fact.PAUSE_WORK);
        }
        if (any(query, "分享", "偏好", "频率", "地点", "sharing", "share", "preference", "frequency", "outlet")) {
            selected.add(Fact.SHARING);
            selected.add(Fact.OUTLET);
        }
        if (!selected.isEmpty()) {
            return List.copyOf(selected);
        }
        if (isOverviewQuestion(query)) {
            return List.of(Fact.values());
        }
        if (isShortFollowUp(query)) {
            if (priorIntent == null || priorIntent.isEmpty()) {
                // 缺少已确认依据时不猜测主题；本次不附社交事实。
                return List.of();
            }
            var reused = EnumSet.noneOf(Fact.class);
            reused.addAll(priorIntent);
            return List.copyOf(reused);
        }
        // 明确无关的问题：即使授权成功也不附带任何社交状态。
        return List.of();
    }

    /** 兼容入口：没有可复用的已确认字段意图。 */
    static List<Fact> selectFacts(String question) {
        return selectFacts(question, List.of());
    }

    private static boolean isOverviewQuestion(String query) {
        return any(query, "总览", "概览", "概况", "全部设置", "所有设置", "哪些设置", "什么设置",
                "设置是什么", "设置怎么样", "设置如何", "女仆设置", "她的设置", "她的配置",
                "社交设置", "社交配置", "女仆配置",
                "overview", "all settings", "her settings", "her configuration", "maid settings",
                "social settings", "social configuration", "what settings", "which settings",
                "settings summary", "settings list");
    }

    /**
     * 短续问的完整短语集合。匹配前只去掉句末标点与空白，必须整句等于其中一项；
     * 「怎么换音色呢？」这类只是含「呢」的独立问题因此不会被当作续问。
     */
    private static final Set<String> SHORT_FOLLOW_UPS = Set.of(
            "还有呢", "还有吗", "还有", "还有别的", "还有别的吗", "还有没有",
            "然后呢", "然后", "其他呢", "其它呢", "别的呢", "继续说", "继续", "再说", "再说说",
            "再详细", "再详细点", "详细点", "补充", "补充一下", "更多", "再多说点", "呢",
            "more", "what else", "anything else", "and then", "also", "next", "go on");

    /**
     * 发往模型的女仆设置资料标题后备。随包翻译缺失时只能使用这个可信固定标题，
     * 不退回运行时/资源包文案。
     */
    public static final String MAID_SETTINGS_LABEL_FALLBACK = "Current maid settings";

    /** 随包设置标题为空时回退到可信固定标题；非空随包标题原样使用。 */
    public static String settingsLabel(String shipped) {
        return shipped == null || shipped.isBlank() ? MAID_SETTINGS_LABEL_FALLBACK : shipped;
    }

    private static boolean isShortFollowUp(String query) {
        return SHORT_FOLLOW_UPS.contains(withoutTrailingPunctuation(query));
    }

    /** 去掉句末标点与空白；句中的标点保留，确保只接受独立短句。 */
    private static String withoutTrailingPunctuation(String query) {
        int end = query.length();
        while (end > 0 && (Character.isWhitespace(query.charAt(end - 1))
                || isSentencePunctuation(query.charAt(end - 1)))) {
            end--;
        }
        return query.substring(0, end).strip();
    }

    private static boolean isSentencePunctuation(char c) {
        return switch (c) {
            case '?', '!', '.', ',', ';', ':', '~',
                    '。', '，', '！', '？', '、', '；', '：', '…', '～', '·' -> true;
            default -> false;
        };
    }

    private static String factLine(Snapshot snapshot, Fact fact, Text text) {
        Effective effective = snapshot.effective();
        var rules = snapshot.restrictions();
        var preferences = snapshot.preferences();
        var permissions = snapshot.activityPermissions();
        return switch (fact) {
            case SOCIAL -> text.tr("gui.huhutalk.ask_ai.maid_fact.social",
                    onOff(!rules.blockSocial(), text), onOff(effective.social(), text));
            case PRIVATE_CHAT -> text.tr("gui.huhutalk.ask_ai.maid_fact.private_chat",
                    onOff(!rules.blockPrivateChat(), text), onOff(effective.privateChat(), text));
            case SPACE_POST -> text.tr("gui.huhutalk.ask_ai.maid_fact.space_post",
                    onOff(!rules.blockSpacePost(), text), onOff(effective.spacePost(), text));
            case SPACE_INTERACTION -> text.tr("gui.huhutalk.ask_ai.maid_fact.space_interaction",
                    onOff(!rules.blockSpaceInteraction(), text), interactionLabel(effective, text));
            case OUTING -> text.tr("gui.huhutalk.ask_ai.maid_fact.outing",
                    onOff(rules.activities().autonomousOuting(), text),
                    onOff(permissions.autonomousOuting(), text));
            case PAUSE_WORK -> text.tr("gui.huhutalk.ask_ai.maid_fact.pause_work",
                    onOff(rules.activities().pauseWork(), text),
                    onOff(permissions.pauseWork(), text));
            case SHARING -> text.tr("gui.huhutalk.ask_ai.maid_fact.sharing",
                    text.tr("gui.huhutalk.social.sharing_" + preferences.sharing()));
            case OUTLET -> text.tr("gui.huhutalk.ask_ai.maid_fact.outlet",
                    text.tr("gui.huhutalk.social.outlet_" + preferences.outlet()));
        };
    }

    private static String interactionLabel(Effective effective, Text text) {
        Interaction interaction = effective.spaceReply() ? Interaction.COMMENT_AND_REPLY
                : effective.spaceComment() ? Interaction.COMMENT : Interaction.OFF;
        return text.tr("gui.huhutalk.social.interaction_" + interaction.name().toLowerCase(Locale.ROOT));
    }

    private static String onOff(boolean enabled, Text text) {
        return text.tr("gui.huhutalk.ask_ai." + (enabled ? "setting_on" : "setting_off"));
    }

    private static boolean any(String query, String... terms) {
        for (String term : terms) {
            if (query.contains(term)) {
                return true;
            }
        }
        return false;
    }
}
