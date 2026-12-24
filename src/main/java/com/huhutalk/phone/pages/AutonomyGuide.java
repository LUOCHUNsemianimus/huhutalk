package com.huhutalk.phone.pages;

import java.util.Locale;

/** Local, read-only routing for specific autonomy questions. */
final class AutonomyGuide {
    enum Scope { WORLD, GROUP }
    record Result(Scope scope) {}
    private AutonomyGuide() {}

    static Result match(String text, boolean knownGroup) {
        String q = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
        boolean quota = q.matches(".*(?:额度|quota|allowance|limit).*" );
        boolean reset = quota && q.matches(".*(?:重置|reset).*" );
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
        if (!(reset || unlimited || interval || exhausted || stopped)) return null;
        boolean world = q.matches(".*(?:全服|世界|server.wide|world|server).*" );
        boolean group = q.matches(".*(?:本群|这个群|群赞助|我的额度|本人|my quota|my limit|my allowance|my group|sponsor).*" );
        return new Result(world || interval ? Scope.WORLD : group || knownGroup || stopped ? Scope.GROUP : Scope.WORLD);
    }
}
