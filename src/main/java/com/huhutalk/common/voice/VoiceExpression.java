package com.huhutalk.common.voice;

import com.huhutalk.core.voice.VoiceException;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Qwen-Audio TTS 表达能力的纯值定义：官方 control / nonverbal 标签，以及可选的
 * {@code instruction} 文本规范化。
 *
 * <p>标签是<b>精确方括号文本</b>，由模型直接嵌入朗读 {@code text}；本类不解析、不替换
 * 普通中文括号，也不把未知 {@code [物品]} 当标签删除。{@code instruction} 只作为风格
 * 指令随 HTTP 发送，<b>不会</b>被朗读，也不写进语音存档文本。</p>
 */
public final class VoiceExpression {

    /** 单个 instruction 的本地字段上限（不是阿里云官方限制）。 */
    public static final int MAX_INSTRUCTION_CHARS = 500;
    /** 默认场景指令 + 当轮指令拼接后的最大合成指令长度。 */
    public static final int MAX_COMPOSED_INSTRUCTION_CHARS = 1100;
    /**
     * CosyVoice 3.5 Plus 的保守指令权重上限：中日韩字符双计，其他字符单计。
     * 只用于发给 CosyVoice 的请求，不放宽 tool / store / protocol 的单字段上限。
     */
    public static final int MAX_COSY_INSTRUCTION_WEIGHT = 100;
    /** 默认场景指令与当轮指令之间的明确分隔文本。 */
    public static final String TURN_INSTRUCTION_SEPARATOR = "本轮表达：";

    /**
     * 通话当前回复可选的显式视觉表情/动作。wire 值大小写敏感；旧四个表情 ID 与顺序
     * 保持不变，本批在末尾追加点头、摇头、挥手、摊手、指方向、哈欠和眯眼凑近。
     * 缺失或无法识别的值一律回退为无表情，不会改变台词、声音指令或存档。
     */
    public enum Visual {
        CURIOUS("curious"),
        LOOK_AROUND("look_around"),
        SMILE2("smile2"),
        THINKING("thinking"),
        /** 头部俯仰的短暂点头。 */
        NOD("nod"),
        /** 头部偏航的短暂摇头，和点头使用不同轴，画面可区分。 */
        SHAKE("shake"),
        /** 空闲左手举起并摆动。 */
        WAVE("wave"),
        /** 空闲左手单向摊手。 */
        SHRUG("shrug"),
        /** 空闲左手向一侧伸出示意，不锁定任何游戏内目标。 */
        POINT("point"),
        /** 短暂非说话动作：先眯眼、再抬头、自然回落；只在安静间隙执行。 */
        YAWN("yawn"),
        /** 眯眼并有限前倾，区别于 smile2 的眯眼笑。 */
        SQUINT_LEAN("squint_lean"),
        /** 单眼眨眼并在空闲时抬左手。 */
        WINK("wink"),
        KISS("kiss");

        private final String wireName;

        Visual(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        /** 本批追加的显式手势/动作；旧四个表情不算。 */
        public boolean isGesture() {
            return this == NOD || this == SHAKE || this == WAVE || this == SHRUG
                    || this == POINT || this == YAWN || this == SQUINT_LEAN || this == WINK
                    || this == KISS;
        }

        /** 需要占用空闲左手的手势；副手有物品时不得应用。 */
        public boolean usesFreeLeftHand() {
            return this == WAVE || this == SHRUG || this == POINT || this == WINK;
        }

        /** 哈欠与 wink 的短标志帧使用指定嘴型。 */
        public boolean isMouthGesture() {
            return this == YAWN || this == WINK;
        }

        /** 只在可确认的安静间隙摆动嘴部；真实语音开始即中止。 */
        public boolean isQuietGesture() {
            return this == YAWN;
        }

        /** 头部俯仰动作（点头），可与摇头在骨骼轴上区分。 */
        public boolean isPitchGesture() {
            return this == NOD;
        }

        /** 头部偏航动作（摇头）。 */
        public boolean isYawGesture() {
            return this == SHAKE;
        }

        /** 未知/缺失返回 null；调用方据此按无表情处理。 */
        public static Visual fromWire(String value) {
            if (value == null) {
                return null;
            }
            String trimmed = value.trim();
            for (Visual visual : values()) {
                if (visual.wireName.equals(trimmed)) {
                    return visual;
                }
            }
            return null;
        }
    }

    /** 工具说明共用的视觉表情列表：只描述当前回复的视觉选择，不涉及朗读内容。 */
    public static final String VISUAL_GUIDE = "Optional visual expression for THIS spoken reply only "
            + "(curious = puzzled head tilt; look_around = glances around; smile2 = soft squinting "
            + "smile; thinking = slight frown and free hand near the mouth; nod = nods; shake = shakes head; "
            + "wave = waves; shrug = shrugs; point = gestures to a side; yawn = yawns; "
            + "squint_lean = squints and leans closer; wink = winks; kiss = leans in for a kiss). "
            + "Use it only when the words "
            + "clearly fit; omit it or leave it unknown for no expression. It never changes the spoken "
            + "text, voice instruction, archive text, or an ordinary voice message.";

    /**
     * control 标签的轻量有序元数据：精确方括号文本 + 一句选用情境。
     * 标签清单与共享说明都从这里生成，避免两处漂移。
     */
    private static final List<TagInfo> CONTROL_TAG_INFO = List.of(
            new TagInfo("[sad]", "grief or disappointment that lowers the voice"),
            new TagInfo("[amazed]", "surprise at an unexpected result or sight"),
            new TagInfo("[deep and loud shouting]",
                    "a strong shout for real danger or great distance, only when clearly needed"),
            new TagInfo("[trembling]", "a voice shaking with fear or held-back tears"),
            new TagInfo("[angry]", "real anger at a person or an unfair act"),
            new TagInfo("[excited]", "looking forward to something or sharing good news"),
            new TagInfo("[sarcastic]", "teasing mockery with no real hostility"),
            new TagInfo("[curious]", "genuinely wanting to understand or find out"),
            new TagInfo("[like dracula]", "playful spooky imitation for a joke or story"),
            new TagInfo("[bored]", "nothing interesting is happening"),
            new TagInfo("[tired]", "low energy after effort or before sleep"),
            new TagInfo("[scornful]", "contempt for something beneath notice"),
            new TagInfo("[shouting]", "raised voice to be heard, short of the extreme shout"),
            new TagInfo("[panicked]", "sudden loss of control in an emergency"),
            new TagInfo("[mischievously]", "deliberately teasing or setting up a prank"),
            new TagInfo("[empathetic]", "sincere concern for what the listener feels"),
            new TagInfo("[reluctantly]", "agreeing while not wanting to"),
            new TagInfo("[crying]", "tears actually breaking the voice"),
            new TagInfo("[serious]", "an important matter with no joking"),
            new TagInfo("[very slowly]", "a clearly slow line such as a warning, only when the plot needs it"),
            new TagInfo("[very fast]", "rushed speech, only when the plot clearly needs it"));

    /** HuhuTalk 支持的 control 标签，保持文档中的精确方括号文本与顺序。 */
    public static final List<String> CONTROL_TAGS = tagsOf(CONTROL_TAG_INFO);

    private static final Pattern DISABLED_TAGS =
            Pattern.compile("\\[\\h*(?:whispers?|asmr)\\h*\\]", Pattern.CASE_INSENSITIVE);

    /** nonverbal 标签的轻量有序元数据：精确方括号文本 + 实际发声情境。 */
    private static final List<TagInfo> NONVERBAL_TAG_INFO = List.of(
            new TagInfo("[gasp]", "a short sharp breath at sudden surprise"),
            new TagInfo("[sighing]", "a long breath out of relief or weariness"),
            new TagInfo("[clears throat]", "a real throat clear before speaking"),
            new TagInfo("[giggles]", "a short light laugh at something small"),
            new TagInfo("[laughing]", "clearly laughing out loud"),
            new TagInfo("[cough]", "an actual cough from the throat"),
            new TagInfo("[snorts]", "a sudden unplanned snort of laughter"));

    /** 官方 nonverbal 标签。 */
    public static final List<String> NONVERBAL_TAGS = tagsOf(NONVERBAL_TAG_INFO);

    public static final String VIDEO_VOICE_GUIDE = """
            视频通话通常在首句用一个贴合台词的语气标签，语气明显变化时才换标签。
            对话中自然出现好笑、惊讶或松一口气时，可加入 [giggles]、[gasp]、[sighing] 等实际声音。
            主人明确要求发出声音时，用对应的合法声音标签。不要口述声音，也无需每句都加标签。
            """.strip();

    /**
     * 工具说明可展示的标签列表：只陈述模型可自然选用的官方标签与简短情境，
     * 不要求每句都加；无标签的自然台词始终有效。
     */
    public static final String TOOL_TAG_GUIDE = "Tags are optional and chosen by meaning; plain untagged speech "
            + "is always valid. Control tags: " + describeTags(CONTROL_TAG_INFO)
            + ". Nonverbal tags (a real sound at that exact spot, not an emotion switch): "
            + describeTags(NONVERBAL_TAG_INFO)
            + ". Use [deep and loud shouting], [shouting], [panicked], [crying], [very slowly] or [very fast] "
            + "only when the plot clearly needs it. Use only the listed tags. Never tag every "
            + "sentence, restate a continuing tone, or put two tags at one switch. Optional instruction controls "
            + "delivery style and is never read aloud, e.g. \"用中文温柔地安慰主人\".";

    private static List<String> tagsOf(List<TagInfo> infos) {
        return infos.stream().map(TagInfo::tag).toList();
    }

    private static String describeTags(List<TagInfo> infos) {
        StringBuilder description = new StringBuilder();
        for (TagInfo info : infos) {
            if (!description.isEmpty()) {
                description.append("; ");
            }
            description.append(info.tag()).append(' ').append(info.situation());
        }
        return description.toString();
    }

    /** 单个官方标签及其一句选用情境。 */
    private record TagInfo(String tag, String situation) {
    }

    private VoiceExpression() {
    }

    /**
     * 规范化可选 instruction：null/空白折叠为空串；先拒绝非法 C0 控制字符与 NUL，
     * 再做 trim；允许自然的 {@code \n}、{@code \r}、{@code \t}，长度上限
     * {@value #MAX_INSTRUCTION_CHARS}。
     *
     * @throws VoiceException {@link VoiceException.Code#VALIDATION} 含非法控制字符或超长
     */
    public static String normalizeInstruction(String instruction) {
        return normalizeBounded(instruction, MAX_INSTRUCTION_CHARS);
    }

    /**
     * 最终 HTTP 合成指令规范：允许默认场景与当轮表达组合后超过单字段 500，但不超过
     * {@value #MAX_COMPOSED_INSTRUCTION_CHARS}。只供真正发送 TTS 的组合结果使用，
     * 不放宽 tool / store / protocol 的单字段上限。
     *
     * @throws VoiceException {@link VoiceException.Code#VALIDATION} 含非法控制字符或超长
     */
    public static String normalizeSynthesisInstruction(String instruction) {
        return normalizeBounded(instruction, MAX_COMPOSED_INSTRUCTION_CHARS);
    }

    private static String normalizeBounded(String instruction, int maxChars) {
        if (instruction == null) {
            return "";
        }
        for (int index = 0; index < instruction.length(); index++) {
            char character = instruction.charAt(index);
            if (character < 0x20 && character != '\n' && character != '\r' && character != '\t') {
                throw new VoiceException(VoiceException.Code.VALIDATION,
                        "instruction contains a forbidden control character");
            }
        }
        String trimmed = instruction.trim();
        if (trimmed.length() > maxChars) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "instruction exceeds " + maxChars + " characters");
        }
        return trimmed;
    }

    /**
     * 组合默认场景指令与当轮指令：两者都空返回空串；仅一项非空直接返回该项；
     * 两项都非空时用 {@value #TURN_INSTRUCTION_SEPARATOR} 明确分隔，结果不超过
     * {@value #MAX_COMPOSED_INSTRUCTION_CHARS}。
     *
     * @throws VoiceException {@link VoiceException.Code#VALIDATION} 任一项非法或组合超长
     */
    public static String composeInstruction(String defaultInstruction, String turnInstruction) {
        String normalizedDefault = normalizeInstruction(defaultInstruction);
        String normalizedTurn = normalizeInstruction(turnInstruction);
        if (normalizedDefault.isEmpty()) {
            return normalizedTurn;
        }
        if (normalizedTurn.isEmpty()) {
            return normalizedDefault;
        }
        String composed = normalizedDefault + "\n" + TURN_INSTRUCTION_SEPARATOR + normalizedTurn;
        if (composed.length() > MAX_COMPOSED_INSTRUCTION_CHARS) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "composed instruction exceeds " + MAX_COMPOSED_INSTRUCTION_CHARS + " characters");
        }
        return composed;
    }

    /** 在合成前删除已禁用的标签，保留其余文本。 */
    public static String stripDisabledTags(String text) {
        return text == null ? "" : DISABLED_TAGS.matcher(text).replaceAll("");
    }

    /**
     * 从发给 CosyVoice 的文本中删除<b>已知</b> Qwen control / nonverbal 标签。
     *
     * <p>删除已禁用标签，以及 {@link #CONTROL_TAGS} 与 {@link #NONVERBAL_TAGS} 的精确方括号文本，
     * 未知的 {@code [物品]}、普通中文括号和其余台词原样保留；不 trim、不改写。返回的
     * 文本可用于不支持这些标签的合成服务，也可作为供人阅读的通话原文。</p>
     */
    public static String stripQwenTags(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String stripped = stripDisabledTags(text);
        for (String tag : CONTROL_TAGS) {
            stripped = stripped.replace(tag, "");
        }
        for (String tag : NONVERBAL_TAGS) {
            stripped = stripped.replace(tag, "");
        }
        return stripped;
    }

    /**
     * CosyVoice 3.5 Plus 的保守指令前缀：按 Unicode code point 遍历，绝不切开代理对；
     * 中日韩字符按 2 计、其他字符按 1 计，累计不超过
     * {@value #MAX_COSY_INSTRUCTION_WEIGHT}。已空或取不到任何字符时返回空串，
     * 调用方据此省略 {@code input.instruction}。
     */
    public static String limitCosyInstruction(String instruction) {
        if (instruction == null || instruction.isEmpty()) {
            return "";
        }
        StringBuilder limited = new StringBuilder();
        int weight = 0;
        int index = 0;
        while (index < instruction.length()) {
            int codePoint = instruction.codePointAt(index);
            int cost = isCjk(codePoint) ? 2 : 1;
            if (weight + cost > MAX_COSY_INSTRUCTION_WEIGHT) {
                break;
            }
            limited.appendCodePoint(codePoint);
            weight += cost;
            index += Character.charCount(codePoint);
        }
        return limited.toString();
    }

    private static boolean isCjk(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL;
    }
}
