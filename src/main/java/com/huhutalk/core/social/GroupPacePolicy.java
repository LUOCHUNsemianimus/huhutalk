package com.huhutalk.core.social;

import com.huhutalk.common.chat.PaceProfile;
import java.util.List;
import com.huhutalk.common.chat.GroupChat.*;

/** Pure admission policy. The durable request and payer ledgers are still authoritative. */
final class GroupPacePolicy {
    enum Topic { SHARED_MEDIA, SHARED_ITEM, SHARED_POST, PUBLIC_TALK, WORKING, FOLLOWING_OWNER, QUIET }
    record Hint(Topic kind,long sequence) {}
    record Slot(long day, int start, PaceProfile profile) {}
    record Progress(long day,int online,int windowStart,int spent,int total,int lastAttempt,
                    int lastReply,int sessions,long seen,int topics) {
        static Progress fresh(long day) {
            return new Progress(day,0,0,0,0,-1,-1,0,0,0);
        }
        Progress advance(long today,int seconds) {
            if (today > day) return new Progress(today,0,0,0,0,-1,-1,0,seen,0);
            return new Progress(day, Math.min(86400,online+Math.max(0,seconds)),windowStart,
                    spent,total,lastAttempt,lastReply,sessions,seen,topics);
        }
        Slot slot(PaceProfile p) {
            return new Slot(day,0,p);
        }
        int left(Slot slot) {
            var p=slot.profile();
            return slot.profile().calls-total;
        }
        boolean due(PaceProfile p) {
            int gap=p.window();
            // A fresh signal can bring a chat forward. Missed conversations never form a backlog.
            return sessions < p.events && left(slot(p))>=2
                    && online>=Math.max(p.quiet,gap/6)
                    && online>=sessions*gap+gap/8
                    && (lastAttempt<0 || online-lastAttempt>=gap/5)
                    && (lastReply<0 || online-lastReply>=gap*2/3);
        }
        // Slow down only the next opening when actual conversations run longer than expected.
        // Do not cut an active dialogue or save a fixed number of calls for each window.
        boolean onPace(PaceProfile p,long remaining) {
            if (remaining<=0) return false;
            if (total==0 || remaining>=p.calls) return true;
            long expected = 14400L*total/(total+remaining);
            return online>=Math.min(14400-p.window()/2,expected);
        }
        boolean available(Topic topic) { return (topics & (1<<topic.ordinal()))==0; }
        Hint select(PaceProfile p,List<Message> visible,long now,boolean working,boolean following) {
            if (!due(p)) return null;
            // Only caller-provided public intersection. No message content or identifiers persisted.
            Hint latest=null;
            for (var row:visible) {
                if (row.sequence()<=seen || row.sender().kind()!=Kind.PLAYER
                        || now<row.timestampMillis() || now-row.timestampMillis()>900_000) continue;
                var topic=switch(row.type()) {
                    case IMAGE -> Topic.SHARED_MEDIA;
                    case ITEM -> Topic.SHARED_ITEM;
                    case SPACE_POST -> Topic.SHARED_POST;
                    case TEXT -> Topic.PUBLIC_TALK;
                    default -> null;
                };
                if (topic!=null && (latest==null || row.sequence()>latest.sequence()))
                    latest=new Hint(topic,row.sequence());
            }
            if (latest!=null) return latest;
            if (working && available(Topic.WORKING)) return new Hint(Topic.WORKING,0);
            if (following && available(Topic.FOLLOWING_OWNER)) return new Hint(Topic.FOLLOWING_OWNER,0);
            // With no public signal, let the director look for a topic at a slower cadence.
            int gap=p.window();
            return online>=sessions*gap+gap*2/3 && (lastAttempt<0 || online-lastAttempt>=gap*2/3)
                    ? new Hint(Topic.QUIET,0):null;
        }
        Progress debit(Slot w,Hint hint,boolean firstDecision,boolean firstReply) {
            if (!slot(w.profile()).equals(w) || left(w)<(firstDecision?2:1)
                    || firstDecision && !due(w.profile())) return null;
            int used=windowStart>=w.start()?spent:0;
            int flags=topics;
            if (firstDecision && hint!=null && hint.sequence()==0) flags|=1<<hint.kind().ordinal();
            return new Progress(day,online,w.start(),used+1,total+1,
                    firstDecision?online:lastAttempt,firstReply?online:lastReply,
                    sessions+(firstReply?1:0),firstDecision && hint!=null?Math.max(seen,hint.sequence()):seen,flags);
        }
    }
}
