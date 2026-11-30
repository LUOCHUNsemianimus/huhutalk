package com.huhutalk.client.contact;

import com.huhutalk.common.contact.PlayerContactProtocol;
import com.huhutalk.common.contact.PlayerContactProtocol.*;
import com.huhutalk.network.C2SPlayerContactPacket;
import com.huhutalk.network.S2CPlayerContactPacket;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Client-thread API. Each page request supersedes the preceding request of its kind. */
public final class PlayerContactClient {
    private static final UUID NONE = new UUID(0,0);
    private static final Map<UUID,C2SPlayerContactPacket> pending = new HashMap<>();
    private static final List<S2CPlayerContactPacket> events = new ArrayList<>();
    private PlayerContactClient() {}
    public static void onConnectionReset() { pending.clear(); events.clear(); }
    public static boolean available() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection,C2SPlayerContactPacket.TYPE.id()) && NetworkRegistry.hasChannel(connection,S2CPlayerContactPacket.TYPE.id());
    }
    public static UUID saved(int page) { return request(Kind.SAVED,page,"",NONE); }
    public static UUID online(String prefix, int page) { return request(Kind.ONLINE,page,prefix,NONE); }
    public static UUID add(UUID target) { return request(Kind.ADD,0,"",target); }
    public static UUID remove(UUID target) { return request(Kind.REMOVE,0,"",target); }
    private static UUID request(Kind kind, int page, String prefix, UUID target) {
        if (!available() || page < 0 || page > 1_000_000 || prefix == null || prefix.length() > PlayerContactProtocol.MAX_PREFIX || target == null) return null;
        UUID id = UUID.randomUUID(); var p = new C2SPlayerContactPacket(id,kind,page,prefix,target);
        if (kind == Kind.SAVED || kind == Kind.ONLINE) pending.values().removeIf(old -> old.kind() == kind);
        pending.put(id,p); PacketDistributor.sendToServer(p); return id;
    }
    public static void receive(S2CPlayerContactPacket p) {
        var request = pending.get(p.requestId());
        if (request == null || request.kind() != p.kind() || request.page() != p.page() || !request.target().equals(p.target())) return;
        pending.remove(p.requestId()); events.add(p);
    }
    public static List<S2CPlayerContactPacket> drainEvents() { var result = List.copyOf(events); events.clear(); return result; }

    public static S2CPlayerContactPacket take(UUID requestId) {
        for (var iterator = events.iterator(); iterator.hasNext();) {
            var result = iterator.next();
            if (result.requestId().equals(requestId)) {
                iterator.remove();
                return result;
            }
        }
        return null;
    }

    public static void cancel(UUID requestId) {
        pending.remove(requestId);
        events.removeIf(event -> event.requestId().equals(requestId));
    }
}
