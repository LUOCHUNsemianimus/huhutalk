package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.huhutalk.common.chat.PaceProfile;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static com.huhutalk.core.social.GroupPacePolicy.*;

/** One server-thread clock per world. Checkpoint time periodically and before any paid work. */
final class GroupPaceStore {
    private static final Gson JSON=new Gson();
    private final Path file;
    private final Map<UUID,Integer> ticks=new HashMap<>();
    private Map<UUID,Progress> rows;
    private boolean dirty;
    private int saved;
    private record Data(Map<UUID,Progress> groups) {}

    GroupPaceStore(Path root) { file=root.resolve("huhutalk-group-pace.json"); }

    private void load() throws IOException {
        if (rows!=null) return;
        try {
            var data=JSON.fromJson(Files.readString(file),Data.class);
            if (data==null || data.groups()==null) throw new IOException("Invalid pacing file");
            for (var v:data.groups().values())
                if (v==null || v.online()<0 || v.spent()<0 || v.total()<v.spent() || v.sessions()<0)
                    throw new IOException("Invalid pacing counter");
            rows=new HashMap<>(data.groups());
        } catch (NoSuchFileException missing) {
            rows=new HashMap<>();
        } catch (RuntimeException invalid) { throw new IOException("Unreadable pacing file",invalid); }
    }

    Progress advance(UUID id,long day,int tick,boolean present) throws IOException {
        load();
        Integer previous=present?ticks.put(id,tick):ticks.remove(id);
        int delta=previous==null?0:tick-previous;
        var old=rows.getOrDefault(id,Progress.fresh(day));
        var value=old.advance(day,delta>0 && delta<=1200?delta/20:0);
        if (!old.equals(value)) { rows.put(id,value); dirty=true; }
        if (dirty && (tick-saved>=1200 || tick<saved)) { flush(); saved=tick; }
        return value;
    }

    boolean charge(UUID id,long day,Slot slot,Hint hint,boolean decision,boolean reply) throws IOException {
        return charge(id,day,slot,hint,decision,reply,decision);
    }

    boolean charge(UUID id,long day,Slot slot,Hint hint,boolean decision,boolean reply,boolean judgment) throws IOException {
        return charge(id,day,slot,hint,decision,reply,judgment,false,0);
    }

    boolean charge(UUID id,long day,Slot slot,Hint hint,boolean decision,boolean reply,boolean judgment,boolean bypass,int minutes) throws IOException {
        load();
        var prior=rows.get(id);
        if (prior==null || slot.day()!=day || judgment && !(bypass || minutes>0) && prior.left(slot)<2) return false;
        var next=prior.debit(slot,hint,decision,reply,bypass,minutes);
        if (next==null) return false;
        rows.put(id,next);
        dirty=true;
        flush();
        return true;
    }

    void markReply(UUID id, long day, int tick) throws IOException {
        var prior=advance(id,day,tick,true);
        rows.put(id,new Progress(prior.day(),prior.online(),prior.windowStart(),prior.spent(),prior.total(),
                prior.lastAttempt(),prior.online(),prior.sessions(),prior.seen(),prior.topics()));
        dirty=true;
        flush();
    }

    void markAttempt(UUID id, long day, int tick, boolean present) throws IOException {
        var prior=advance(id,day,tick,present);
        rows.put(id,prior.attempt());
        dirty=true;
        flush();
    }

    void retainOnline(Set<UUID> present) {
        ticks.keySet().retainAll(present);
    }

    void flush() throws IOException {
        if (!dirty) return;
        var tmp=file.resolveSibling(file.getFileName()+".tmp");
        Files.writeString(tmp,JSON.toJson(new Data(rows)));
        Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        dirty=false;
    }
}
