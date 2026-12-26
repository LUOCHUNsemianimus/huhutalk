package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.settings.HuhuTalkClientSettings.GroupMicrophone;
import com.huhutalk.network.GroupBudgetPayloads.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import static com.huhutalk.client.settings.HuhuTalkClientSettings.*;

enum SettingsGuide {
    AUTONOMY("自主额度与互动间隔", "Autonomy limits and intervals", "重置今日额度,不再限制我的额度,恢复限制,互动间隔,群聊间隔,私聊间隔,动态间隔,跟随档位,autonomy limits,reset daily quota,interaction interval,follow activity level", -1),
    BUTTONS("按钮说明","Button guide","授权一次,预览修改,取消按钮,allow once,preview change", -1),
    GROUP("群聊管理", "Group chat", "群聊调度,群聊设置,group management,运行诊断,刷新,群设置,群管理,群聊不回复,不说话,群聊没反应,自主发言,主动开聊,普通回复,群活动,续聊,群诊断,group replies,scheduling,not replying", -1),
    BUDGET("每日额度", "Daily limits", "群聊与额度管理,本群额度,每日群额度,Group chat and quota management,设为0,不限,确认保存,群额度,额度预设,群赞助额度,事件预算,每日调用上限,主动群事件,自动请求上限,节省,日常,活跃,自定义额度,调用次数,budget,quota,limits", -1),
    PAYER("模型与付款", "Model & payment", "暂停赞助,恢复赞助,群赞助,付款人,群模型,扣费,分账,群密钥,群聊费用,sponsor,billing", -1),
    PERSONAL("个人模型", "Personal model", "个人密钥,模型来源,api key", 0),
    WORLD("世界自动互动", "World activity", "世界设置,暂停自动互动,全服额度,全服互动设置,全服,world settings", -1),
    OWNER("我的互动偏好", "My preferences", "个人设置,个人偏好,owner", -1),
    MAID("女仆互动", "Maid activity", "女仆设置,女仆社交,maid settings", -1),
    PRIVACY("空间隐私", "Space privacy", "动态隐私,可见范围,谁能看,privacy", 1),
    SPACE("空间参与", "Space activity", "点赞,评论,空间互动,参与设置,likes", -1),
    VISION("识图模型", "Vision model", "看不懂图片,图片识别,识图失败,vision", -1),
    VOICE("语音平台", "Voice service", "语音合成,语音识别,tts,asr,声音", -1),
    AI("问问 AI", "Ask AI", "连接设置,清除密钥,发送按钮,问问ai,ai密钥,ask ai", -1),
    DESKTOP("桌面图标", "Desktop icons", "整理桌面,图标管理,desktop", -1),
    STYLE("界面风格", "UI style", "现代风格,经典像素风,聊天风格,高清,ui模式,modern style", 8),
    CURSOR("独立光标", "Cursor", "鼠标,光标主题,指针,看不到光标,pointer", 8),
    THEME("配色方案", "Colors", "主题色,配色,自定义颜色,自定义色,颜色,rgb,palette,custom color,theme", 8),
    CASEPICK("手机壳", "Phone case", "外壳,手机背面", 8),
    ICON("图标风格", "Icon style", "应用图标,图标样式", 9),
    DND("消息免打扰", "Do not disturb", "免打扰,消息通知,收不到提醒,没提醒,静音,dnd,notifications", 2),
    WHISPER("女仆悄悄话", "Maid whispers", "悄悄话,耳语,whisper", 2),
    IMMERSIVE("沉浸式聊天", "Immersive chat", "沉浸聊天,沉浸模式", 2),
    QUALITY("视频画质", "Video quality", "视频卡顿,视频很卡,画面模糊,画质,laggy video", 2),
    FPS("私聊视频帧率", "Video FPS", "视频帧率,私聊帧率,视频fps,帧数,fps", 2),
    GROUPFPS("群视频帧率", "Group FPS", "群视频卡顿,群通话帧率,群视频fps,group video fps", 4),
    FAST("群视频极高性能", "Fast group video", "群视频性能,性能模式", 4),
    REAR("群视频默认后摄", "Group rear view", "默认后摄,游戏视角", 4),
    MIC("麦克风自动触发", "Auto mic", "麦克风,语音触发,别人听不见我,microphone", 5),
    THRESHOLD("麦克风阈值", "Mic threshold", "噪音,误触发,灵敏度,dbfs", 5),
    SILENCE("静音等待", "Silence delay", "语音被截断,静音时长", 5),
    RESCUE("药水救援回复", "Rescue reply", "药水救援,复活回复", 6),
    SUPPLY("远程补给女仆回复", "Supply reply", "补给回复,远程补给", 6),
    MESSAGE("消息动画", "Message animation", "消息弹出动画,消息特效,打字动画,message effects", 7),
    UI("切屏动画", "Screen animation", "界面动画,切换动画,ui动画,ui animation", 7),
    TYPING("逐字耗时", "Typing speed", "打字速度,每次耗时,逐字延迟", 7),
    MAX("单句上限", "Line delay", "单句耗时,最长打字时间", 7),
    INK("墨水屏", "Ink screen", "墨水模式,黑白屏", -2),
    ASPECT("屏幕比例", "Aspect ratio", "宽高比,长宽比", -2),
    SIZE("屏幕大小", "Phone size", "手机大小,缩放", -2),
    FONT("字体倍率", "Font size", "字体太小,字太小,文字大小,字号,font", -2),
    LIGHT("屏幕亮度", "Brightness", "屏幕太暗,太暗,亮度", -2),
    PP("私聊玩家光影", "Private player shaders", "光影,着色器,iris,shaders", 3),
    PM("私聊女仆光影", "Private maid shaders", "光影,着色器,iris,shaders", 3),
    GP("群聊玩家光影", "Group player shaders", "光影,着色器,iris,shaders", 3),
    GM("群聊女仆光影", "Group maid shaders", "光影,着色器,iris,shaders", 3);

    final int section;
    private final String zh, en;
    private final List<String> aliases;

    SettingsGuide(String zh, String en, String names, int section) {
        this.zh = zh;
        this.en = en;
        this.section = section;
        this.aliases = List.of(normalize(zh + "," + en + "," + names).split(","));
    }

    String key() { return name().toLowerCase(Locale.ROOT); }
    String label() { return tr(key()); }
    static String tr(String k, Object... args) { return PhoneText.tr("gui.huhutalk.guide." + k, args); }
    static String normalize(String text) { return text.toLowerCase(Locale.ROOT).replace(" ", "").strip(); }

    static List<SettingsGuide> find(String text) {
        String query = normalize(text);
        List<SettingsGuide> results = new ArrayList<>();
        for (var item : values()) {
            if (item.key().equals(query) || item.aliases.stream().anyMatch(term -> term.contains(query) || query.contains(term)))
                results.add(item);
        }
        results.sort((a,b) -> Integer.compare(b.score(query), a.score(query)));
        return results;
    }

    private int score(String q) {
        int n = 0;
        for (String term : aliases) if (q.contains(term)) n = Math.max(n, term.length());
        return n;
    }

    record Request(SettingsGuide item, Integer value, Field budget, BudgetPreset preset) {
        Request(SettingsGuide item, Integer value, Field budget) {
            this(item, value, budget, null);
        }
    }

    private static final String CHANGE_TO = "设为|调到|调成|改成|改为|设置为|切换到|to";
    private static final String COMMAND_PREFIX = "^(请帮我把|帮我把|请帮我|帮我|请把|请|把|please|helpme|set)";
    private static final Pattern QUOTA_COMMAND = Pattern.compile("(.+?)(?:" + CHANGE_TO + ")(.+)");

    private static Request quotaRequest(String command) {
        var match = QUOTA_COMMAND.matcher(command);
        if (!match.matches()) return null;
        String subject = match.group(1);
        String input = match.group(2);
        BudgetPreset preset = switch (input) {
            case "节省", "saver" -> BudgetPreset.SAVE;
            case "日常", "everyday" -> BudgetPreset.DAILY;
            case "活跃", "active" -> BudgetPreset.ACTIVE;
            default -> null;
        };
        SettingsGuide destination = BUDGET;
        Field field = switch (subject) {
            case "事件预算", "主动群事件", "events" -> Field.EVENTS;
            case "每日调用上限", "自动请求上限", "calls" -> Field.CALLS;
            case "群额度", "群聊额度", "groupunits", "groupquota", "groupbudget" -> Field.GROUP;
            default -> null;
        };
        if (subject.matches("(?:全服|世界|world|server)(?:额度|额度预设|预设|quota|quotapreset|budget|budgetpreset)")) {
            destination = WORLD;
        } else if (subject.matches("(?:全服|世界)(?:事件预算|主动群事件)|(?:world|server)events")) {
            destination = WORLD;
            field = Field.EVENTS;
        } else if (subject.matches("(?:全服|世界)(?:每日调用上限|自动请求上限)|(?:world|server)calls")) {
            destination = WORLD;
            field = Field.CALLS;
        } else if (subject.matches("(?:群赞助|赞助|付款|群付款)(?:额度|额度预设|预设)|(?:group)?(?:sponsor|sponsorship|payment)(?:limit|quota|budget|preset)")) {
            destination = PAYER;
        } else if (field == null && !subject.matches("(?:本群额度|群额度预设|群聊额度预设|本群额度预设|groupquotapreset|groupbudgetpreset)")) {
            return null;
        }
        if (preset != null) {
            return field == null ? new Request(destination, null, null, preset)
                    : new Request(destination, preset.limit(field, 0), field);
        }
        Integer value = number(input);
        return value != null && (field != null || destination == PAYER)
                ? new Request(destination, value, field) : null;
    }
    // Only the player's current text reaches this grammar. Never parse a reply, history or translated label.
    Request follow(String text) {
        String q = normalize(text).replaceFirst("[。！!？?]$","")
                .replaceFirst("^(?:那|请|帮我|把它|把这个|它|这个|再)++","");
        q = q.replaceFirst("(它|这个|吧)$","");
        if (q.matches("怎么调|怎么设置|在哪儿|在哪里|怎么用|什么意思|有什么用|有什么影响|现在是多少|当前值|打开设置|whereisit|whatdoesitdo"))
            return new Request(this,null,null);
        if (this == BUDGET || !q.matches("(?:打开|关闭|开启|关掉|启用|禁用|turnon|turnoff|enable|disable|(?:改成|调到|调成|设为|设置为|改为|切换到|setto).+)"))
            return null;
        Request parsed = parse(zh+q.replaceFirst("^setto","to"));
        return parsed != null && parsed.item()==this ? parsed : null;
    }

    static Request parse(String text) {
        String q = normalize(text).replaceFirst("[。！!？?.]$", "");
        if (q.isEmpty() || q.length() > 100) return null;
        if (q.matches(".*(授权一次|预览修改|取消按钮|allowonce|previewchange).*"))
            return new Request(BUTTONS,null,null);
        String cmd = q.replaceFirst(COMMAND_PREFIX, "");
        Request quota = quotaRequest(cmd);
        if (quota != null) return quota;
        for (var item : values()) {
            var names = new ArrayList<>(List.of(normalize(item.zh), normalize(item.en)));
            if (item == DND) names.addAll(List.of("免打扰", "dnd"));
            if (item == STYLE) names.add("ui风格");
            if (item == FPS) names.add("视频帧率");
            if (item == FONT) names.add("字号");
            if (item == LIGHT) names.add("亮度");
            for (String term : names) {
                if (item.toggle()) {
                    for (String verb : List.of("开启","打开","启用","关闭","关掉","禁用","turnon","turnoff","enable","disable")) {
                        if (cmd.equals(verb+term) || cmd.equals(term+verb))
                            return new Request(item, List.of("开启","打开","启用","turnon","enable").contains(verb) ? 1 : 0, null);
                    }
                }
                if (!cmd.startsWith(term)) continue;
                String tail = cmd.substring(term.length());
                if (!tail.matches("(?:" + CHANGE_TO + ").+")) continue;
                tail = tail.replaceFirst("^(?:" + CHANGE_TO + ")", "");
                Integer v = item == STYLE ? switch (tail) {
                    case "现代","现代高清","modern" -> 1;
                    case "经典","经典像素","classic" -> 0;
                    default -> null;
                } : number(switch (item) {
                    case LIGHT,FONT,SIZE -> tail.replaceFirst("[%％]$", "");
                    case MAX,TYPING,SILENCE -> tail.replaceFirst("(ms|毫秒)$", "");
                    case GROUPFPS,FPS -> tail.replaceFirst("(fps|帧)$", "");
                    default -> tail;
                });
                if (v != null && item.valid(v)) return new Request(item,v,null);
            }
        }
        var matches = find(q);
        if (matches.isEmpty() || matches.get(0).score(q) == 0) return null;
        var first = matches.get(0);
        if (matches.size()>1 && first.score(q) == matches.get(1).score(q)) return null;
        if (q.matches(".*(怎么调|怎么设置|在哪里|在哪儿|在哪设置|怎么关|怎么开|什么意思|干嘛|什么用|怎么用|解释|按钮|howdoichange|whatdoes|whereis).*")
                || first.aliases.contains(q)) return new Request(first,null,null);
        return null;
    }

    static boolean sensitiveMutation(String text) {
        return sensitiveDestination(text) != null;
    }

    static SettingsGuide sensitiveDestination(String text) {
        String normalized = normalize(text);
        Request quota = quotaRequest(normalized.replaceFirst("[。！!？?.]$", "").replaceFirst(COMMAND_PREFIX, ""));
        if (quota != null) {
            if (quota.budget() == Field.EVENTS || quota.budget() == Field.CALLS) return WORLD;
            return quota.item();
        }
        String query = normalized.replaceAll("[\\s_–—-]+", "");
        if (!query.matches(".*(修改|更改|改一下|设定|设置|设为|调到|调成|改成|改为|切换到|调整|关闭|开启|取消|清除|删除|替换|重置|撤销|授予|打开|上调|降低|暂停|恢复|配置|change|set|disable|enable|revoke|grant|clear|delete|replace|reset|turnon|turnoff|configure|increase|decrease|pause|resume|remove|update).*"))
            return null;
        if (query.matches(".*(录音权限|麦克风权限|recordingpermission|microphonepermission|micpermission).*")) return MIC;
        if (query.matches(".*(赞助|付款|扣费|分账|sponsor|billing|payment|payer).*")) return PAYER;
        if (query.matches(".*(事件预算|主动群事件|每日调用上限|自动请求上限|dailycalllimit).*")) return WORLD;
        if (query.matches(".*(额度|群预算|quota|budget|daily(?:call)?limit).*"))
            return query.matches(".*(全服|世界|world|server).*") ? WORLD : BUDGET;
        if (query.matches(".*(服务端设置|服务器设置|serversettings|serverconfig|服务端配置|服务器配置).*")) return WORLD;
        if (query.matches(".*(密钥|apikey|secretkey|accesstoken|authorizationtoken).*")) {
            if (query.matches(".*(群|group).*")) return PAYER;
            if (query.matches(".*(识图|vision).*")) return VISION;
            if (query.matches(".*(语音|voice|tts|asr).*")) return VOICE;
            if (query.matches(".*(问问ai|askai).*")) return AI;
            return PERSONAL;
        }
        return null;
    }

    private static Integer number(String s) {
        if (!s.matches("[0-9]{1,10}")) return null;
        try { return Integer.valueOf(s); } catch (NumberFormatException invalid) { return null; }
    }

    boolean toggle() {
        return switch (this) {
            case DND,WHISPER,IMMERSIVE,FAST,REAR,MESSAGE,UI,INK,RESCUE,SUPPLY,PP,PM,GP,GM,MIC -> true;
            default -> false;
        };
    }

    boolean valid(int value) {
        return switch (this) {
            case FPS,GROUPFPS -> value == 0 || value == 15 || value == 30 || value == 60;
            case TYPING -> value>=50 && value<=3000 && value%50==0;
            case MAX -> value>=100 && value<=10000 && value%100==0;
            case FONT -> List.of(50,75,100,150,200).contains(value);
            case LIGHT -> value>=0 && value<=100;
            case SIZE -> value>=50 && value<=100;
            case SILENCE -> value>=200 && value<=2500;
            default -> (toggle() || this == STYLE) && (value==0 || value==1);
        };
    }

    Integer read() {
        return switch (this) {
            case DND -> isDndEnabled() ? 1 : 0;
            case WHISPER -> isMaidWhisperEnabled() ? 1 : 0;
            case IMMERSIVE -> isImmersiveChatEnabled() ? 1 : 0;
            case FAST -> isGroupVideoBestPerformance() ? 1 : 0;
            case REAR -> isGroupVideoDefaultRear() ? 1 : 0;
            case MESSAGE -> isMessageAnimationEnabled() ? 1 : 0;
            case UI -> isUiAnimationEnabled() ? 1 : 0;
            case INK -> isInkScreenEnabled() ? 1 : 0;
            case STYLE -> isModernChat() ? 1 : 0;
            case RESCUE -> isPotionRescueEnabled() ? 1 : 0;
            case SUPPLY -> isRemoteSupplyReplyEnabled() ? 1 : 0;
            case PP -> isVideoShadersEnabled(false, false) ? 1 : 0;
            case PM -> isVideoShadersEnabled(false, true) ? 1 : 0;
            case GP -> isVideoShadersEnabled(true, false) ? 1 : 0;
            case GM -> isVideoShadersEnabled(true, true) ? 1 : 0;
            case MIC -> groupMicrophone().automatic() ? 1 : 0;
            case SILENCE -> groupMicrophone().silenceMillis();
            case FPS -> getVideoCallFps();
            case GROUPFPS -> getGroupVideoCallFps();
            case TYPING -> (int) getCharTypingMs();
            case MAX -> (int) getMaxTypingMs();
            case FONT -> Math.round(100*getUiFontScale());
            case LIGHT -> Math.round(100*getScreenBrightness());
            case SIZE -> Math.round(100*getPhoneSize());
            default -> null;
        };
    }

    String format(int v) {
        if (toggle()) return tr(v == 0 ? "off" : "on");
        return switch (this) {
            case STYLE -> tr(v == 0 ? "pixel" : "modern");
            case FPS,GROUPFPS -> v == 0 ? tr("unlimited") : v+" FPS";
            case FONT,LIGHT,SIZE -> v+"%";
            case MAX,TYPING,SILENCE -> v+" ms";
            default -> Integer.toString(v);
        };
    }

    void apply(int value) {
        if (!valid(value)) throw new IllegalArgumentException();
        switch (this) {
            case DND -> setDndEnabled(value == 1);
            case WHISPER -> setMaidWhisperEnabled(value == 1);
            case IMMERSIVE -> setImmersiveChatEnabled(value == 1);
            case FAST -> setGroupVideoBestPerformance(value == 1);
            case REAR -> setGroupVideoDefaultRear(value == 1);
            case MESSAGE -> setMessageAnimation(value == 1);
            case UI -> setUiAnimation(value == 1);
            case INK -> setInkScreenEnabled(value == 1);
            case STYLE -> setModernChat(value == 1);
            case RESCUE -> { setPotionRescueEnabled(value == 1); com.huhutalk.event.ClientModEvents.pushPotionRescueSetting(); }
            case SUPPLY -> { setRemoteSupplyReplyEnabled(value == 1); com.huhutalk.event.ClientModEvents.pushRemoteSupplyReplySetting(); }
            case PP -> setVideoShadersEnabled(false, false, value == 1);
            case PM -> setVideoShadersEnabled(false, true, value == 1);
            case GP -> setVideoShadersEnabled(true, false, value == 1);
            case GM -> setVideoShadersEnabled(true, true, value == 1);
            case MIC -> setGroupMicrophone(new GroupMicrophone(value==1,groupMicrophone().thresholdDbfs(),groupMicrophone().silenceMillis()));
            case SILENCE -> setGroupMicrophone(new GroupMicrophone(groupMicrophone().automatic(),groupMicrophone().thresholdDbfs(),value));
            case FPS -> setVideoCallFps(value);
            case GROUPFPS -> setGroupVideoCallFps(value);
            case TYPING -> setCharTypingMs(value);
            case MAX -> setMaxTypingMs(value);
            case FONT -> setUiFontScale(value/100f);
            case SIZE -> setPhoneSize(value/100f);
            case LIGHT -> setScreenBrightness(value/100f);
            default -> throw new IllegalArgumentException();
        }
    }
}
