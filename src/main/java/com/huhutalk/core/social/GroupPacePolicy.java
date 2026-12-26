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
            if (today > day) return new Progress(today,0,0,0,0, carry(lastAttempt, online), carry(lastReply, online),0,seen,0);
            return new Progress(day, (int)Math.min(Integer.MAX_VALUE, (long)online+Math.max(0,seconds)),windowStart,
                    spent,total,lastAttempt,lastReply,sessions,seen,topics);
        }
        private static int carry(int timestamp, int online) {
            if (timestamp == -1) return -1;
            return (int)Math.max(Integer.MIN_VALUE, Math.min(-2L, (long)timestamp-online));
        }
        Slot slot(PaceProfile p) {
            return new Slot(day,0,p);
        }
        int left(Slot slot) {
            var p=slot.profile();
            return slot.profile().calls-total;
        }
        boolean due(PaceProfile p) { return due(p, false, 0); }
        boolean intervalDue(int minutes) {
            return minutes<=0 || lastAttempt == -1 || (long)online-lastAttempt >= (long)minutes*60;
        }
        Progress attempt() {
            return new Progress(day,online,windowStart,spent,total,online,lastReply,sessions,seen,topics);
        }
        boolean due(PaceProfile p, boolean bypass, int minutes) {
            int gap=minutes>0 ? minutes*60 : p.window();
            if (minutes>0) return online>=gap && (lastAttempt == -1 || (long)online-lastAttempt>=Math.max(60,gap/5))
                    && (lastReply == -1 || (long)online-lastReply>=gap);
            // A fresh signal can bring a chat forward. Missed conversations never form a backlog.
            return (bypass || sessions < p.events && left(slot(p))>=2)
                    && online>=Math.max(p.quiet,gap/6)
                    && (bypass ? online>=gap/8 : online>=sessions*gap+gap/8)
                    && (lastAttempt == -1 || (long)online-lastAttempt>=gap/5)
                    && (lastReply == -1 || (long)online-lastReply>=gap*2/3);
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
            return select(p, visible, now, working, following, false, 0);
        }

        Hint select(PaceProfile p, List<Message> visible, long now, boolean working, boolean following,
                    boolean bypass, int minutes) {
            return selectRows(p, visible, now, working, following, bypass, minutes, Message::sequence, Message::sender,
                    Message::timestampMillis, Message::type);
        }

        Hint selectProjected(PaceProfile p,List<GroupChatIdentityProjection.Line> visible,long now,
                             boolean working, boolean following, boolean bypass, int minutes) {
            return selectRows(p, visible, now, working, following, bypass, minutes, GroupChatIdentityProjection.Line::sequence,
                    GroupChatIdentityProjection.Line::sender, GroupChatIdentityProjection.Line::timestampMillis,
                    GroupChatIdentityProjection.Line::type);
        }

        private <T> Hint selectRows(PaceProfile p, List<T> visible, long now, boolean working, boolean following,
                boolean bypass, int minutes, java.util.function.ToLongFunction<T> sequence, java.util.function.Function<T,Actor> sender,
                java.util.function.ToLongFunction<T> timestamp, java.util.function.Function<T,MessageType> type) {
            if (!due(p,bypass,minutes)) return null;
            // Only caller-provided public intersection. No message content or identifiers persisted.
            Hint latest=null;
            for (var row:visible) {
                long seq = sequence.applyAsLong(row);
                long time = timestamp.applyAsLong(row);
                if (seq<=seen || sender.apply(row).kind()!=Kind.PLAYER
                        || now<time || now-time>900_000) continue;
                var topic=switch(type.apply(row)) {
                    case IMAGE -> Topic.SHARED_MEDIA;
                    case ITEM -> Topic.SHARED_ITEM;
                    case SPACE_POST -> Topic.SHARED_POST;
                    case TEXT -> Topic.PUBLIC_TALK;
                    default -> null;
                };
                if (topic!=null && (latest==null || seq>latest.sequence()))
                    latest=new Hint(topic,seq);
            }
            if (latest!=null) return latest;
            if (working && available(Topic.WORKING)) return new Hint(Topic.WORKING,0);
            if (following && available(Topic.FOLLOWING_OWNER)) return new Hint(Topic.FOLLOWING_OWNER,0);
            // With no public signal, let the director look for a topic at a slower cadence.
            int gap=minutes>0 ? minutes*60 : p.window();
            return (minutes>0 || bypass ? online>=gap*2/3 : online>=sessions*gap+gap*2/3) && (lastAttempt == -1 || (long)online-lastAttempt>=gap*2/3)
                    ? new Hint(Topic.QUIET,0):null;
        }
        Progress debit(Slot w,Hint hint,boolean firstDecision,boolean firstReply) {
            return debit(w,hint,firstDecision,firstReply,false,0);
        }
        Progress debit(Slot w,Hint hint,boolean firstDecision,boolean firstReply,boolean bypass,int minutes) {
            if (!slot(w.profile()).equals(w) || !(bypass || minutes>0) && left(w)<(firstDecision?2:1)
                    || firstDecision && !due(w.profile(),bypass,minutes)) return null;
            int used=windowStart>=w.start()?spent:0;
            int flags=topics;
            if (firstDecision && hint!=null && hint.sequence()==0) flags|=1<<hint.kind().ordinal();
            return new Progress(day,online,w.start(),used+1,total+1,
                    firstDecision?online:lastAttempt,firstReply?online:lastReply,
                    sessions+(firstReply?1:0),firstDecision && hint!=null?Math.max(seen,hint.sequence()):seen,flags);
        }
    }
}
