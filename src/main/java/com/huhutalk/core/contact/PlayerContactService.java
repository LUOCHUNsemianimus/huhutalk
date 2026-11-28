package com.huhutalk.core.contact;

import com.huhutalk.common.contact.PlayerContactProtocol;
import com.huhutalk.common.contact.PlayerContactProtocol.*;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.network.C2SPlayerContactPacket;
import com.huhutalk.network.S2CPlayerContactPacket;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Server-thread only. Rate state is scoped to the player connection. */
public final class PlayerContactService {
    private static final Map<ServerPlayer, Long> lastRequest = new WeakHashMap<>();
    private static final Comparator<Entry> ORDER = Comparator.comparing((Entry e) -> e.name().toLowerCase(Locale.ROOT)).thenComparing(Entry::id);
    private PlayerContactService() {}
    public static void handle(ServerPlayer player, C2SPlayerContactPacket p) {
        if (!NetworkRegistry.hasChannel(player.connection, S2CPlayerContactPacket.TYPE.id())) return;
        long now = System.nanoTime();
        Long last = lastRequest.get(player);
        Status status = Status.OK; List<Entry> entries = List.of(); boolean more = false;
        if (last != null && now - last < 100_000_000L) status = Status.RATE_LIMITED;
        else {
            lastRequest.put(player, now);
            if (p.page() < 0 || p.page() > 1_000_000 || p.prefix().length() > PlayerContactProtocol.MAX_PREFIX) status = Status.INVALID_REQUEST;
            else if (p.kind() == Kind.ADD) {
                if (p.target().equals(player.getUUID())) status = Status.INVALID_REQUEST;
                else if (player.getServer().getPlayerList().getPlayer(p.target()) == null && player.getServer().getProfileCache().get(p.target()).isEmpty()) status = Status.UNKNOWN_PLAYER;
                else PlayerContactBook.get(player.getServer()).addOrRefresh(player.getServer(), player, p.target());
            } else if (p.kind() == Kind.REMOVE) {
                PlayerContactBook.get(player.getServer()).remove(new PlayerIdentity(player.getUUID()), new PlayerIdentity(p.target()));
            } else {
                List<Entry> all = new ArrayList<>();
                if (p.kind() == Kind.SAVED) PlayerContactBook.get(player.getServer()).list(new PlayerIdentity(player.getUUID())).forEach((id,name) -> all.add(new Entry(id.uuid(),name)));
                else for (ServerPlayer candidate : player.getServer().getPlayerList().getPlayers()) {
                    String name = candidate.getGameProfile().getName();
                    if (!candidate.getUUID().equals(player.getUUID()) && name.toLowerCase(Locale.ROOT).startsWith(p.prefix().toLowerCase(Locale.ROOT))) all.add(new Entry(candidate.getUUID(),name));
                }
                all.sort(ORDER); int from = (int)Math.min((long)p.page() * PlayerContactProtocol.PAGE_SIZE, all.size());
                int to = Math.min(from + PlayerContactProtocol.PAGE_SIZE, all.size()); entries = List.copyOf(all.subList(from,to)); more = to < all.size();
            }
        }
        PacketDistributor.sendToPlayer(player, new S2CPlayerContactPacket(p.requestId(),p.kind(),status,p.page(),more,p.target(),entries));
    }
}
