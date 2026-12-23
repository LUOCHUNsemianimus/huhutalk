package com.huhutalk.common.assist;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** The shipped help topics and the pages the phone may open for them. */
public final class HelpCatalog {
    public enum Destination { NONE, VOICE_PLATFORM, CONTACTS, SETTINGS, SOCIAL_WORLD, SOCIAL_OWNER, SOCIAL_MAID, SOCIAL_GROUP, SPACE }

    public record Topic(String titleKey, String bodyKey, Destination destination) {}

    private record Entry(Topic topic, List<Pattern> terms) {
        int score(String question) {
            int score = 0;
            for (Pattern term : terms) {
                var match = term.matcher(question);
                if (match.find()) {
                    score += match.end() - match.start();
                }
            }
            return score;
        }
    }

    private static final List<Entry> ENTRIES = List.of(
            topic("voice_platform", Destination.VOICE_PLATFORM,
                    "语音平台", "语音站点", "声音合成", "语音合成", "女仆没声音", "百炼", "tts",
                    "voice platform", "voice site", "text to speech", "bailian", "dashscope"),
            topic("maid_voice", Destination.CONTACTS,
                    "音色", "声线", "不同女仆", "配音", "恢复默认音色", "voice id",
                    "maid voice", "different voices", "voice preset", "voice per maid"),
            topic("speech_input", Destination.NONE,
                    "语音识别", "麦克风", "按住说话", "语音输入", "转文字", "stt", "asr",
                    "microphone", "speech recognition", "push to talk", "speech to text"),
            topic("voice_error", Destination.VOICE_PLATFORM,
                    "no_credentials", "voice_timeout", "语音未配置", "语音凭据", "音色报错",
                    "voice credentials", "voice error", "tts error"),
            topic("provider_error", Destination.NONE,
                    "401", "402", "429", "503", "llm_disabled", "api报错", "deepseek报错",
                    "deepseek error", "rate limit", "insufficient balance", "invalid api key"),
            topic("model", Destination.NONE,
                    "deepseek", "聊天模型", "女仆ai", "聊天站点", "llm",
                    "chat model", "maid ai", "llm site"),
            topic("social_world", Destination.SOCIAL_WORLD,
                    "社交调度", "世界活跃度", "自由世界", "友好刷新", "队外女仆", "集体外出", "额度",
                    "社交设置", "暂停预算", "互动预算", "每天调用", "全服", "工作中断", "world activity", "social settings",
                    "daily budget", "free world", "autonomous outings",
                    "当前游戏未开启女仆外出", "允许女仆自己组织活动", "停下手头工作", "互动频率",
                    "maid outings are disabled", "allow maids to organize activities", "stop working for outings",
                    "proactive interaction frequency"),
            topic("social_owner", Destination.SOCIAL_OWNER,
                    "主动联系", "不主动说话", "不主动找我", "不开口", "主动私聊", "主动给我", "没来电", "不打视频",
                    "主动视频", "主动打电话", "群提醒", "事件问候", "自动发动态", "我的设置",
                    "maid won't message", "proactive call", "group reminder", "owner settings"),
            topic("social_maid", Destination.SOCIAL_MAID,
                    "单女仆", "这位女仆", "这只女仆", "这名女仆", "日常分享", "随性格", "偏好",
                    "maid settings", "sharing preference", "this maid", "单女仆外出开关灰色",
                    "女仆外出开关灰色", "maid outing switch is greyed out", "maid outing switch is grayed out"),
            topic("social_group", Destination.SOCIAL_GROUP,
                    "群聊调度", "群组调度", "群聊设置", "群聊没人回", "群回复", "高自由度", "连续回复",
                    "谁先回", "没人主动开聊", "group scheduling", "group replies", "start a group chat",
                    "群聊额度", "本群额度", "群聊与额度管理", "群聊提额", "group chat quota",
                    "group allowance", "group chat and quota management"),
            topic("space_automatic", Destination.SPACE,
                    "点赞", "动态", "自动评论", "自动回复", "空间参与", "只评论", "选哪些女仆",
                    "互动节奏", "首次等待", "第一次自动互动", "每次尝试之间的间隔", "后续间隔",
                    "auto like", "auto comment", "space participation", "like chance", "interaction timing",
                    "before the first interaction", "interval between attempts", "空间隐私", "动态隐私",
                    "space privacy", "post privacy"),
            topic("agent_tasks", Destination.NONE,
                    "agent", "有限感知", "不限感知", "有限视角", "任务委托", "让女仆工作", "让女仆采集",
                    "换任务", "女仆挖矿", "寻找矿洞", "暂停任务", "召回", "maid task", "unlimited perception"),
            manual("settings.entry", Destination.SETTINGS,
                    "设置在哪里", "设置入口", "显示与渲染", "桌面图标", "识图模型", "墨水屏",
                    "where are settings", "settings app", "display settings", "desktop icons"),
            manual("contacts.settings", Destination.CONTACTS,
                    "联系人设置", "头像", "删除聊天", "删除联系人",
                    "contact settings", "avatar", "delete chat", "delete contact"),
            manual("server.setup", Destination.NONE,
                    "如何开服", "安装模组", "联机安装", "服务端安装", "neoforge",
                    "server setup", "install the mod", "dedicated server"),
            manual("huhutalk.what", Destination.NONE,
                    "模组介绍", "功能介绍", "能做什么", "what can huhutalk do", "mod overview"),
            manual("social.players", Destination.CONTACTS,
                    "玩家私聊", "加好友", "players chat", "add a friend"),
            manual("social.groups", Destination.NONE,
                    "群聊", "建群", "群邀请", "group chat", "create a group", "group invite"),
            manual("calls.controls", Destination.NONE,
                    "打视频", "视频通话", "语音通话", "挂断", "video call", "voice call", "hang up"),
            manual("calls.maid", Destination.CONTACTS,
                    "女仆通话", "女仆视频", "maid call", "maid video"),
            manual("chat.file", Destination.NONE,
                    "传文件", "文件发送", "文件传输", "send a file", "file transfer"),
            manual("contacts.offline", Destination.CONTACTS,
                    "女仆离线", "女仆下线", "maid offline", "offline maid"));

    private HelpCatalog() {}

    public static List<Topic> referenceTopics() {
        return ENTRIES.stream().map(Entry::topic).toList();
    }

    public static List<Topic> search(String question) {
        String query = question.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
        return ENTRIES.stream()
                .map(entry -> new Match(entry.topic, entry.score(query)))
                .filter(match -> match.score > 0)
                .sorted(Comparator.comparingInt(Match::score).reversed())
                .limit(3)
                .map(Match::topic)
                .toList();
    }

    public static boolean canReadSocialStatus(Topic topic) {
        return switch (topic.destination()) {
            case SOCIAL_WORLD, SOCIAL_OWNER, SOCIAL_MAID, SPACE -> true;
            default -> false;
        };
    }

    private record Match(Topic topic, int score) {}

    private static Entry topic(String id, Destination destination, String... terms) {
        return entry("gui.huhutalk.ask_ai.topic." + id, destination, terms);
    }

    private static Entry manual(String id, Destination destination, String... terms) {
        return entry("gui.huhutalk.manual." + id, destination, terms);
    }

    private static Entry entry(String key, Destination destination, String... terms) {
        return new Entry(new Topic(key + ".title", key + ".body", destination),
                List.of(terms).stream().map(HelpCatalog::term).toList());
    }

    private static Pattern term(String word) {
        String quoted = Pattern.quote(word);
        if (word.chars().anyMatch(character -> character >= 128)) {
            return Pattern.compile(quoted);
        }
        return Pattern.compile("(?<![a-z0-9_])" + quoted + "(?![a-z0-9_])");
    }
}
