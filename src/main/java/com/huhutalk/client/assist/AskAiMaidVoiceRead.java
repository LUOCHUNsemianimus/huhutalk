package com.huhutalk.client.assist;

import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.network.C2SVoiceSettingsPacket;
import com.huhutalk.network.S2CVoiceSettingsPacket;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 问问 AI 在女仆上下文里对“当前音色状态”的按次只读适配器。
 *
 * <p>页面只在问题明确询问当前/谁的/是否覆盖/为什么没有生效等音色状态时，才创建一次新的
 * {@link Attempt} 并走既有 {@link VoiceSettingsClient#snapshot(String)} 读取。音色设计、
 * 克隆、绑定等操作教学仍然走随包知识查询，不额外发起读取；短续问只在上一轮已经确认过
 * 语音状态主题时才继续读取。语音续问意图与社交设置续问意图分开保存在页面里，互不扩大。</p>
 *
 * <p>服务端 {@code VoiceSettingsService.snapshot} 在无权读取时也会返回 OK 快照，并用
 * {@code canEditMaid=false} 加平台默认数据填充。本类在投影之前强制要求
 * {@code canEditMaid=true}，否则返回 {@link Outcome#NOT_AUTHORIZED}；页面据此只显示本地可重试
 * 说明，绝不把平台默认数据当成目标女仆事实。</p>
 *
 * <p>本类还是唯一的事实允许列表：只输出已用 {@link VoiceIds#validate(String)} 校验过、可当作
 * 字面量展示的已保存有效音色 ID，以及状态能证明的来源（本人覆盖／全局默认／平台出厂默认）。
 * workspace、凭据、风格指令、音色库与本地音频文件都不在这里。</p>
 */
public final class AskAiMaidVoiceRead {

    /** 一次读取尝试的结局；只有 {@link #OK} 会带来可发送事实。 */
    public enum Outcome {
        OK,
        MISSING_CHANNEL,
        FAILED,
        NOT_AUTHORIZED,
        INVALID,
        SESSION_LOST,
        LATE
    }

    /** 快照能证明的有效音色来源。 */
    public enum Source {
        OWN_OVERRIDE,
        GLOBAL_DEFAULT,
        PROVIDER_DEFAULT
    }

    /** 页面渲染边界；生产用 jar 内随包文案，测试注入纯函数本地化。 */
    public interface Text {
        String tr(String key, Object... args);
    }

    /** 一次读取的结果；{@link Outcome#OK} 只代表目标女仆的读取已通过授权。 */
    public record Result(Outcome outcome, String facts) {
        public Result {
            facts = facts == null ? "" : facts;
        }

        public boolean hasFacts() {
            return outcome == Outcome.OK && !facts.isBlank();
        }
    }

    /**
     * 一次按次读取尝试。{@code id} 每次提问/重试都会变化；{@code session} 与 {@code scope}
     * 固定为页面打开时的作用域，用来识别连接、存档维度、玩家、页面或目标变化。
     */
    public record Attempt(long id, String maidId, Object session, String scope, boolean channelAvailable) {
        public Attempt {
            Objects.requireNonNull(maidId, "maidId");
            if (maidId.isBlank()) throw new IllegalArgumentException("Maid ID is required");
            Objects.requireNonNull(scope, "scope");
        }
    }

    /** 发往模型的语音资料标题后备；随包翻译缺失时只使用这个可信固定标题。 */
    public static final String MAID_VOICE_LABEL_FALLBACK = "Current maid voice settings";

    private static final AtomicLong NEXT_ATTEMPT = new AtomicLong();

    private AskAiMaidVoiceRead() {}

    /** 新建一次读取尝试；同一问题重试也必须调用本方法取得新票据。 */
    public static Attempt begin(String maidId, Object pageSession, String scope, boolean channelAvailable) {
        return new Attempt(NEXT_ATTEMPT.incrementAndGet(), maidId, pageSession, scope, channelAvailable);
    }

    /** 既有客户端只读能力查询：语音设置请求与回执频道都可用才可读取。 */
    public static boolean readChannelAvailable(Session session) {
        return session != null && session.connection() != null
                && NetworkRegistry.hasChannel(session.connection(), C2SVoiceSettingsPacket.TYPE.id())
                && NetworkRegistry.hasChannel(session.connection(), S2CVoiceSettingsPacket.TYPE.id());
    }

    /** 走既有语音设置快照；调用方必须先核对页面/会话/作用域仍属于本次尝试。 */
    public static CompletableFuture<VoiceSettingsClient.Reply> request(String maidId) {
        return VoiceSettingsClient.snapshot(maidId);
    }

    /**
     * 校验回执归属、授权与数据，再投影事实。{@code current} 是页面当前持有的尝试；它不等于
     * {@code attempt} 即视为迟到回执。{@code currentSession}/{@code currentScope} 用来识别连接、
     * 存档维度、玩家、页面或目标变化。失败、拒绝、无权与无法校验的数据都返回无事实结果。
     */
    public static Result accept(Attempt attempt, Attempt current, Object currentSession, String currentScope,
                                VoiceSettingsClient.Reply reply, Throwable failure, String question, Text text) {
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
        if (failure != null || reply == null) {
            return new Result(Outcome.FAILED, "");
        }
        if (!reply.ok()) {
            // OWNERSHIP 是服务端明确拒绝；其它固定错误码（超时、IO、校验等）按可重试失败处理。
            return new Result(reply.error() == VoiceException.Code.OWNERSHIP
                    ? Outcome.NOT_AUTHORIZED : Outcome.FAILED, "");
        }
        VoiceSettingsProtocol.Snapshot snapshot = reply.snapshot();
        if (snapshot == null) {
            return new Result(Outcome.FAILED, "");
        }
        // 无权读取时服务端仍返回 OK 快照，但内容只是平台默认数据，不能当成这位女仆的事实。
        if (!snapshot.canEditMaid()) {
            return new Result(Outcome.NOT_AUTHORIZED, "");
        }
        String effective;
        try {
            effective = VoiceIds.validate(snapshot.effectiveVoiceId());
        } catch (VoiceException exception) {
            return new Result(Outcome.INVALID, "");
        }
        // 快照内部的覆盖/默认值无法与“有效音色”互相印证时，source 为 null，只报告有效音色字面量。
        Source source = source(snapshot, effective);
        return new Result(Outcome.OK, renderFacts(effective, source, text));
    }

    /** 页面状态提示使用的语言键后缀；无警告时返回空串。 */
    public static String statusKey(Outcome outcome) {
        return switch (outcome) {
            case OK, LATE -> "";
            case MISSING_CHANNEL -> "maid_voice_read_missing_channel";
            case FAILED -> "maid_voice_read_failed";
            case NOT_AUTHORIZED -> "maid_voice_read_not_authorized";
            case INVALID -> "maid_voice_read_invalid";
            case SESSION_LOST -> "maid_voice_read_session_lost";
        };
    }

    /**
     * 用已校验的有效音色与来源渲染事实；传 null 来源时只输出有效音色字面量。
     * 来源只在快照能互相印证时才会由 {@link #accept} 传入。
     */
    public static String renderFacts(String effectiveVoiceId, Source source, Text text) {
        if (text == null) {
            return "";
        }
        var lines = new ArrayList<String>();
        addLine(lines, text.tr("gui.huhutalk.ask_ai.maid_voice_fact.effective", effectiveVoiceId));
        if (source != null) {
            addLine(lines, text.tr(sourceKey(source)));
        }
        if (lines.isEmpty()) {
            return "";
        }
        String intro = text.tr("gui.huhutalk.ask_ai.maid_voice_facts_intro");
        return intro == null || intro.isBlank() ? String.join("\n", lines) : intro + "\n" + String.join("\n", lines);
    }

    /**
     * 顺序填充随包语言里的 {@code %s} 占位符。随包文案是可信输入，但不假设出现
     * {@code String.format} 的其它格式说明符。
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

    /** 随包标题为空时回退到可信固定标题；非空随包标题原样使用。 */
    public static String settingsLabel(String shipped) {
        return shipped == null || shipped.isBlank() ? MAID_VOICE_LABEL_FALLBACK : shipped;
    }

    /**
     * 问题是否明确询问当前音色状态。必须先命中音色主题；明确的“当前/谁的/哪个/覆盖/生效/
     * 为什么”类问法直接成立，“默认”类弱问法在没有操作教学词时也成立。
     */
    public static boolean wantsState(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String query = question.toLowerCase(Locale.ROOT);
        if (!any(query, VOICE_TERMS)) {
            return false;
        }
        if (any(query, STRONG_STATE_TERMS)) {
            return true;
        }
        return any(query, WEAK_STATE_TERMS) && !any(query, HOW_TO_TERMS);
    }

    /** 是否是需要沿用上一轮语音状态主题的短续问。 */
    public static boolean isShortFollowUp(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        return SHORT_FOLLOW_UPS.contains(withoutTrailingPunctuation(question.toLowerCase(Locale.ROOT)));
    }

    /** 本次提问是否需要额外读取音色快照：明确状态问句，或已确认语音主题后的短续问。 */
    public static boolean wantsRead(String question, boolean continuationIntent) {
        return wantsState(question) || (continuationIntent && isShortFollowUp(question));
    }

    /**
     * 从快照证明来源：女仆覆盖非空且与有效音色一致时是本人覆盖；否则全局默认与有效音色
     * 一致时，等于平台出厂默认值就按平台默认呈现，其余按全局默认；无法互相印证则返回 null。
     */
    private static Source source(VoiceSettingsProtocol.Snapshot snapshot, String effective) {
        String maid = snapshot.maidVoiceId();
        if (maid != null && !maid.isBlank()) {
            try {
                VoiceIds.validate(maid);
            } catch (VoiceException exception) {
                return null;
            }
            return effective.equals(maid) ? Source.OWN_OVERRIDE : null;
        }
        String global = snapshot.defaultVoiceId();
        if (global != null && !global.isBlank()) {
            try {
                VoiceIds.validate(global);
            } catch (VoiceException exception) {
                return null;
            }
            if (!effective.equals(global)) {
                return null;
            }
            return VoiceIds.DEFAULT_VOICE.equals(global) ? Source.PROVIDER_DEFAULT : Source.GLOBAL_DEFAULT;
        }
        return VoiceIds.DEFAULT_VOICE.equals(effective) ? Source.PROVIDER_DEFAULT : null;
    }

    private static String sourceKey(Source source) {
        return switch (source) {
            case OWN_OVERRIDE -> "gui.huhutalk.ask_ai.maid_voice_fact.own_override";
            case GLOBAL_DEFAULT -> "gui.huhutalk.ask_ai.maid_voice_fact.global_default";
            case PROVIDER_DEFAULT -> "gui.huhutalk.ask_ai.maid_voice_fact.provider_default";
        };
    }

    private static void addLine(List<String> lines, String line) {
        if (line != null && !line.isBlank()) {
            lines.add(line);
        }
    }

    /** 音色主题词；不包含泛化的“语音/语音设置”，避免把语音消息或站点问题当成女仆音色。 */
    private static final String[] VOICE_TERMS = {
            "音色", "声音", "声线", "嗓音", "voice", "timbre"
    };

    /**
     * 强状态词：明确指向当前保存/生效状态，出现即读取，即使同时带有“怎么/设置”等操作词。
     * 例如“为什么我的音色没生效”本质是状态问题，而“怎么换音色”不是。
     */
    private static final String[] STRONG_STATE_TERMS = {
            "当前", "现在", "目前", "实际", "最终", "是谁", "谁的", "哪个", "哪一个",
            "什么音色", "什么声音", "什么声线", "是什么", "用什么音",
            "覆盖", "生效", "没生效", "没有生效", "未生效", "不生效", "为什么", "为何", "原因",
            "current", "currently", "right now", "whose", "which voice", "which one", "which",
            "what voice", "what sound", "override", "effective", "take effect", "taken effect",
            "not work", "not taking effect", "why"
    };

    /** 弱状态词：只在没有操作教学词时成立，避免“怎么设计默认音色”被当成状态问题。 */
    private static final String[] WEAK_STATE_TERMS = {
            "默认", "继承", "default", "inherit"
    };

    /** 操作教学词：设计、克隆、绑定、修改等；单独出现时不触发额外读取。 */
    private static final String[] HOW_TO_TERMS = {
            "怎么", "如何", "怎样", "设计", "克隆", "复刻", "绑定", "创建", "换", "改成",
            "设置", "配置", "上传", "录音", "试听",
            "how", "design", "clone", "bind", "create", "change", "set up", "configure",
            "upload", "record", "preview"
    };

    /**
     * 短续问的完整短语集合；与女仆社交续问保持相同语义，但由页面单独保存“语音主题已确认”
     * 标志，因此不会把社交续问意图扩大成音色读取。
     */
    private static final Set<String> SHORT_FOLLOW_UPS = Set.of(
            "还有呢", "还有吗", "还有", "还有别的", "还有别的吗", "还有没有",
            "然后呢", "然后", "其他呢", "其它呢", "别的呢", "继续说", "继续", "再说", "再说说",
            "再详细", "再详细点", "详细点", "补充", "补充一下", "更多", "再多说点", "呢",
            "more", "what else", "anything else", "and then", "also", "next", "go on");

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

    private static boolean any(String query, String... terms) {
        for (String term : terms) {
            if (query.contains(term)) {
                return true;
            }
        }
        return false;
    }
}
