package com.huhutalk.client.assist;

import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 问问 AI 在群聊上下文里的按次只读设置适配器。
 *
 * <p>页面每次有效提问、短续问和重试都会创建一个新的 {@link Attempt}，并通过既有
 * {@link GroupTextSchedulingPayloads.Request} 的 {@code expected=null, next=null} 路径读取一次
 * 当前群的已保存文本调度。服务端入口先用 {@code GroupChatStore.playerGroup} 做成员鉴权：
 * 普通成员和群主都可读，非成员得到 {@code DENIED}；群主编辑规则不在这里改变。</p>
 *
 * <p>只有仍属于同一页面作用域、同一服务端连接/存档/玩家、同一请求 ID 和同一群 UUID 的成功回执
 * 才会被接受；旧回执、迟到回执、会话变化和页面关闭都在这里退化为无事实结果。失败、拒绝和缺频道
 * 都不会产生可发送事实，页面只显示本地说明并保留重试，不会把该群历史或上一份设置发给模型。</p>
 *
 * <p>本类还是唯一的事实允许列表：只投影文本调度快照能证明的参与人数、每位回复数、有效来源和
 * 禁用状态，并按问题做有界投影。群名原文、成员列表、聊天、角色资料、原始配置和其他群状态都不在
 * 这里。旧群设置快照里已存在但尚未接入实时读取的字段（自主开场开关与轮数、普通回复参与方式与
 * 容量、高自由度续聊生效状态、无人开场参与范围与配额、等待策略、自动回复间隔、历史压缩与最近
 * 消息数）明确列为待覆盖。</p>
 */
public final class AskAiGroupSettingsRead {

    /** 一次读取尝试的结局；只有 {@link #OK} 会带来可发送事实。 */
    public enum Outcome {
        OK,
        MISSING_CHANNEL,
        FAILED,
        UNAVAILABLE,
        STORAGE_ERROR,
        INVALID,
        SESSION_LOST,
        LATE
    }

    /** 群文本调度快照里允许投影的字段，按问题相关性选择。 */
    public enum Fact { PARTICIPANTS, REPLIES, SOURCE, DISABLED }

    /** 页面渲染边界；生产用 jar 内随包文案，测试注入纯函数本地化。 */
    public interface Text {
        String tr(String key, Object... args);
    }

    /** 一次读取的结果；{@link Outcome#OK} 只代表授权读取成功。 */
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
     * 一次按次读取尝试。{@code id} 每次提问/重试都会变化；{@code requestId} 与 {@code group}
     * 是回执归属票据；{@code session} 与 {@code scope} 固定为页面打开时的作用域。
     */
    public record Attempt(long id, UUID requestId, UUID group, Object session, String scope,
                          boolean channelAvailable) {
        public Attempt {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(scope, "scope");
        }
    }

    /** 发往模型的群设置资料标题后备；随包翻译缺失时只使用这个可信固定标题。 */
    public static final String GROUP_SETTINGS_LABEL_FALLBACK = "Current group text settings";

    private static final AtomicLong NEXT_ATTEMPT = new AtomicLong();

    private AskAiGroupSettingsRead() {}

    /** 新建一次读取尝试；同一问题重试也必须调用本方法取得新回执票据。 */
    public static Attempt begin(UUID group, Object pageSession, String scope, boolean channelAvailable) {
        return new Attempt(NEXT_ATTEMPT.incrementAndGet(), UUID.randomUUID(), group, pageSession, scope,
                channelAvailable);
    }

    /** 既有客户端只读能力查询：群文字调度请求与回执频道都可用才可读取。 */
    public static boolean readChannelAvailable(Session session) {
        return session != null && session.connection() != null
                && NetworkRegistry.hasChannel(session.connection(), GroupTextSchedulingPayloads.Request.TYPE.id())
                && NetworkRegistry.hasChannel(session.connection(), GroupTextSchedulingPayloads.Result.TYPE.id());
    }

    /**
     * 走既有群文字调度只读路径；expected/next 都为 null，服务端不会写入设置。
     * 调用方必须先核对 {@code session} 与页面打开时的会话相同。
     */
    public static void request(Session session, Attempt attempt) {
        if (session == null || attempt == null || !attempt.channelAvailable()
                || !readChannelAvailable(session) || !session.equals(Session.current())) {
            throw new IllegalStateException("Group text settings read channel unavailable");
        }
        PacketDistributor.sendToServer(new GroupTextSchedulingPayloads.Request(
                attempt.requestId(), attempt.group(), null, null));
    }

    /**
     * 校验回执归属并投影事实。{@code current} 是页面当前持有的尝试；它不等于 {@code attempt}
     * 即视为迟到回执。{@code currentSession}/{@code currentScope} 用来识别连接、存档维度、玩家、
     * 页面或目标变化；回执自己的请求 ID 与群 UUID 也必须与尝试一致。
     * 失败、拒绝和缺频道都返回无事实结果。
     */
    public static Result accept(Attempt attempt, Attempt current, Object currentSession, String currentScope,
                                GroupTextSchedulingPayloads.Result receipt, Throwable failure,
                                String question, Text text, Collection<Fact> priorIntent) {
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
        if (!attempt.requestId().equals(receipt.id()) || !attempt.group().equals(receipt.group())) {
            return new Result(Outcome.LATE, "");
        }
        Outcome outcome = switch (receipt.status()) {
            case OK -> receipt.snapshot() == null ? Outcome.FAILED : Outcome.OK;
            // DENIED 同时覆盖无权与群不存在：只如实呈现不可访问，不伪造确定原因。
            case DENIED -> Outcome.UNAVAILABLE;
            case ERROR -> Outcome.STORAGE_ERROR;
            case INVALID -> Outcome.INVALID;
            case CONFLICT, BUSY -> Outcome.FAILED;
        };
        if (outcome != Outcome.OK) {
            return new Result(outcome, "");
        }
        List<Fact> selected = selectFacts(question, priorIntent);
        String facts = renderFacts(receipt.snapshot(), selected, text);
        // 授权读取成功但问题不需要任何群文字字段时也为 OK；页面会发送提问而不附当前事实。
        return new Result(Outcome.OK, facts, selected);
    }

    /** 兼容入口：没有可复用的已确认字段意图。 */
    public static Result accept(Attempt attempt, Attempt current, Object currentSession, String currentScope,
                                GroupTextSchedulingPayloads.Result receipt, Throwable failure,
                                String question, Text text) {
        return accept(attempt, current, currentSession, currentScope, receipt, failure, question, text,
                List.of());
    }

    /** 页面状态提示使用的语言键后缀；无警告时返回空串。 */
    public static String statusKey(Outcome outcome) {
        return switch (outcome) {
            case OK, LATE -> "";
            case MISSING_CHANNEL -> "group_read_missing_channel";
            case FAILED -> "group_read_failed";
            case UNAVAILABLE -> "group_read_unavailable";
            case STORAGE_ERROR -> "group_read_storage_error";
            case INVALID -> "group_read_invalid";
            case SESSION_LOST -> "group_read_session_lost";
        };
    }

    /** 用给定字段投影渲染事实；没有字段或没有可用文案时返回空串。 */
    public static String facts(TextProfileSnapshot snapshot, String question, Text text,
                               Collection<Fact> priorIntent) {
        return renderFacts(snapshot, selectFacts(question, priorIntent), text);
    }

    /** 兼容入口：没有可复用的已确认字段意图。 */
    public static String facts(TextProfileSnapshot snapshot, String question, Text text) {
        return facts(snapshot, question, text, List.of());
    }

    /** 事实组装入口：只输出快照可证明的群文字字段。 */
    public static String renderFacts(TextProfileSnapshot snapshot, Collection<Fact> selected, Text text) {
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
        String intro = text.tr("gui.huhutalk.ask_ai.group_facts_intro");
        return intro == null || intro.isBlank() ? String.join("\n", lines)
                : intro + "\n" + String.join("\n", lines);
    }

    private static void addLine(List<String> lines, String line) {
        if (line != null && !line.isBlank()) {
            lines.add(line);
        }
    }

    /**
     * 顺序填充随包语言里的 {@code %s} 占位符。随包文案是可信输入，但不假设出现
     * {@code String.format} 的其它格式说明符，因此只替换实际参数个数。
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

    /** 随包设置标题为空时回退到可信固定标题；非空随包标题原样使用。 */
    public static String settingsLabel(String shipped) {
        return shipped == null || shipped.isBlank() ? GROUP_SETTINGS_LABEL_FALLBACK : shipped;
    }

    /**
     * 按问题选择公开字段。优先级：明确的群设置概览 → 明确主题 → 短续问复用已确认意图 →
     * 无关问题空集。空集不会退化成整套设置，只会让这一次提问不带群设置。
     */
    static List<Fact> selectFacts(String question, Collection<Fact> priorIntent) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String query = question.toLowerCase(Locale.ROOT);
        if (isOverviewQuestion(query)) {
            return List.of(Fact.values());
        }
        var selected = EnumSet.noneOf(Fact.class);
        if (any(query, "参与", "人数", "几位", "多少位", "participant", "participants",
                "number of maids")) {
            selected.add(Fact.PARTICIPANTS);
        }
        if (any(query, "回复", "回话", "条数", "次数", "上限", "reply", "replies",
                "messages per", "times")) {
            selected.add(Fact.REPLIES);
        }
        if (any(query, "来源", "覆盖", "继承", "source", "override", "inherit")
                || (hasGroupTextContext(query) && any(query, "默认", "default"))) {
            selected.add(Fact.SOURCE);
        }
        if (hasGroupTextContext(query) && any(query, "禁用", "关闭", "停用", "启用", "开启", "开关",
                "disabled", "disable", "enabled", "enable", "turn off", "turn on")) {
            selected.add(Fact.DISABLED);
        }
        if (!selected.isEmpty()) {
            return List.copyOf(selected);
        }
        if (isShortFollowUp(query)) {
            if (priorIntent == null || priorIntent.isEmpty()) {
                // 缺少已确认依据时不猜测主题；本次不附群设置事实。
                return List.of();
            }
            return List.copyOf(priorIntent);
        }
        // 明确无关的问题：即使授权成功也不附带任何群状态。
        return List.of();
    }

    /** 兼容入口：没有可复用的已确认字段意图。 */
    static List<Fact> selectFacts(String question) {
        return selectFacts(question, List.of());
    }

    /**
     * 问题是否明确落在群文字设置语境里。泛化的“默认、开启、关闭”只在同一问句同时出现
     * 群和文字/设置类词时才投影对应字段；单独出现不会附带无关群状态。
     */
    private static boolean hasGroupTextContext(String query) {
        boolean group = any(query, "群", "group");
        boolean text = any(query, "设置", "文字", "文本", "回复", "调度",
                "setting", "text", "reply", "scheduling");
        return group && text;
    }

    private static boolean isOverviewQuestion(String query) {
        return any(query, "总览", "概览", "概况", "全部设置", "所有设置", "哪些设置", "什么设置",
                "设置是什么", "设置怎么样", "设置如何", "群设置", "本群设置", "群聊设置", "群配置",
                "回复设置", "文字设置", "公开群文字",
                "overview", "all settings", "group settings", "group text", "reply settings",
                "public group text", "what settings", "which settings", "settings summary",
                "settings list");
    }

    /**
     * 短续问的完整短语集合。匹配前只去掉句末标点与空白，必须整句等于其中一项；
     * 含续问字样的独立问题因此不会被当作续问。
     */
    private static final Set<String> SHORT_FOLLOW_UPS = Set.of(
            "还有呢", "还有吗", "还有", "还有别的", "还有别的吗", "还有没有",
            "然后呢", "然后", "其他呢", "其它呢", "别的呢", "继续说", "继续", "再说", "再说说",
            "再详细", "再详细点", "详细点", "补充", "补充一下", "更多", "再多说点", "呢",
            "more", "what else", "anything else", "and then", "also", "next", "go on");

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

    private static String factLine(TextProfileSnapshot snapshot, Fact fact, Text text) {
        return switch (fact) {
            case PARTICIPANTS -> text.tr("gui.huhutalk.ask_ai.group_fact.participants",
                    snapshot.profile().participants());
            case REPLIES -> text.tr("gui.huhutalk.ask_ai.group_fact.replies",
                    snapshot.profile().repliesPerParticipant());
            case SOURCE -> text.tr("gui.huhutalk.ask_ai.group_fact.source", text.tr(sourceKey(snapshot.source())));
            case DISABLED -> text.tr(snapshot.disabled()
                    ? "gui.huhutalk.ask_ai.group_fact.disabled"
                    : "gui.huhutalk.ask_ai.group_fact.enabled");
        };
    }

    private static String sourceKey(TextProfileSource source) {
        return switch (source) {
            case GROUP_OVERRIDE -> "gui.huhutalk.group_chat.text_profile_group";
            case WORLD_DEFAULT -> "gui.huhutalk.group_chat.text_profile_world";
            case LEGACY_GROUP -> "gui.huhutalk.group_chat.text_profile_legacy_group";
            case LEGACY_WORLD -> "gui.huhutalk.group_chat.text_profile_legacy_world";
        };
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
