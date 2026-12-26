package com.huhutalk.phone.pages;

import java.util.Locale;

/** Local, read-only routing for specific autonomy questions. */
final class AutonomyGuide {
    enum Scope { WORLD, GROUP, GROUP_RHYTHM }
    enum Destination { WORLD_RHYTHM, WORLD_QUOTA, GROUP_QUOTA, GROUP_RHYTHM }
    record Result(Destination destination) {
        Scope scope() {
            return switch (destination) {
                case WORLD_RHYTHM, WORLD_QUOTA -> Scope.WORLD;
                case GROUP_QUOTA -> Scope.GROUP;
                case GROUP_RHYTHM -> Scope.GROUP_RHYTHM;
            };
        }
        boolean quotaControls() { return destination == Destination.WORLD_QUOTA; }
    }
    private AutonomyGuide() {}

    static Result match(String text, boolean knownGroup) {
        String q = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
        boolean quota = q.matches(".*(?:额度|群事件|自动调用|quota|allowance|limit|group events|automatic calls).*" );
        boolean reset = quota && q.matches(".*(?:重置|恢复今日|reset).*" );
        boolean unlimited = quota && q.matches(".*(?:不再限制|取消.*限制|恢复.*限制|不限|unlimit|remove.*limit|restore.*limit).*" );
        boolean interval = q.matches(".*(?:互动间隔|发言间隔|私聊间隔|动态间隔|群聊间隔|interaction interval|group(?: chat)? interval|private.*interval|post.*interval|follow.*activity level|跟随档位).*" )
                || q.matches(".*(?:空间动态|主动私聊).*(?:多久|多长时间|频率).*" )
                || q.matches(".*(?:多久|多长时间|频率).*(?:空间动态|主动私聊).*" )
                || (q.contains("群聊") && q.contains("主动发言")
                    && q.matches(".*(?:多久|多长时间|频率).*" ))
                || q.matches(".*(?:how (?:often|long)|frequency).*(?:group chat|private chat|post).*" );
        boolean exhausted = quota && q.matches(".*(?:自主|主动|autonom|proactive).*" )
                && q.matches(".*(?:耗尽|用完|还有|exhaust|remaining|left).*" );
        boolean stopped = q.matches(".*(?:群聊|群组|group chat|my group).*(?:停止$|额度.*预留|额度预留|stopped$|reserv).*" );
        boolean server = q.matches(".*(?:全服|世界|server|world).*");
        // Keep conversational replies, diagnostics and numeric quota edits in their own flows.
        if (!reset && !unlimited && !exhausted && !stopped
                && q.matches(".*(?:回复|不说话|没人理|诊断|额度|预算|reply|respond|budget|quota).*")) return null;
        boolean groupTiming = q.matches(".*(?:本群|这个群|群聊|群组|group chat|this group|my group).*(?:多久|多长时间|间隔|频率|开聊节奏|活跃程度|档位|分钟|interval|how often|frequency|minutes).*")
                || q.matches(".*(?:多久|间隔|频率|how often|interval).*(?:群聊|本群|这个群|group chat|my group).*");
        if (groupTiming && !reset && !unlimited && !exhausted && !stopped
                && !q.matches(".*(?:私聊|动态|private chat|post).*"))
            return new Result(server ? Destination.WORLD_RHYTHM : Destination.GROUP_RHYTHM);
        if (!(reset || unlimited || interval || exhausted || stopped)) return null;
        boolean world = server || q.matches(".*(?:群事件|自动调用|group events|automatic calls).*");
        boolean group = q.matches(".*(?:本群|这个群|群赞助|我的额度|本人|my quota|my limit|my allowance|my group|sponsor).*" );
        if (!world && !interval && (group || knownGroup || stopped)) return new Result(Destination.GROUP_QUOTA);
        return new Result(reset || unlimited || exhausted ? Destination.WORLD_QUOTA : Destination.WORLD_RHYTHM);
    }
}
