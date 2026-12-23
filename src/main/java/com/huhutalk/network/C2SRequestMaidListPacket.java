package com.huhutalk.network;

import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.contact.MaidContactEntry;
import com.huhutalk.core.contact.SosBindData;
import com.huhutalk.common.StableIdProvider;
import com.github.tartaricacid.touhoulittlemaid.api.entity.IMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.load.LoadedMaidIndex;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public record C2SRequestMaidListPacket() implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<C2SRequestMaidListPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "request_maid_list"));

    public static final StreamCodec<RegistryFriendlyByteBuf, C2SRequestMaidListPacket> STREAM_CODEC =
            StreamCodec.of((buf, packet) -> {}, buf -> new C2SRequestMaidListPacket());

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(C2SRequestMaidListPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer serverPlayer) {
                MaidContactBook book = MaidContactBook.get(serverPlayer.getServer());
                List<S2CMaidListPacket.MaidDisplayInfo> displayInfos = new ArrayList<>();

                String ownerId = serverPlayer.getUUID().toString();
                var loaded = byStableId(serverPlayer.getServer());

                // 从全局联系人簿中取出属于该玩家的所有条目（包括离线/死亡）
                for (MaidContactEntry entry : book.getAllEntries().values()) {
                    if (entry.getOwnerUuid().equals(ownerId)) {
                        var maid = loaded.get(entry.getStableId());
                        displayInfos.add(new S2CMaidListPacket.MaidDisplayInfo(
                                entry.getStableId(),
                                entry.getName(),
                                entry.getStatus(),
                                entry.getDeathCount(),
                                entry.getDimension(),
                                maid instanceof IMaid im ? im.getModelId() : "",
                                maid != null ? maid.getFavorabilityManager().getLevel() : 0
                        ));
                    }
                }

                context.reply(new S2CMaidListPacket(displayInfos));
                // 一并下发该玩家的 SOS 绑定列表（含工作模式），供客户端显示徽标与模式选择
                context.reply(new S2CSosBindPacket(
                        SosBindData.get(serverPlayer.getServer()).toEntries(ownerId)));
            }
        });
    }

    /** 保留原列表的重号覆盖顺序，只为当前玩家的联系人读取模型和好感度。 */
    private static Map<String, EntityMaid> byStableId(MinecraftServer server) {
        var maids = LoadedMaidIndex.inLevelOrder(server);
        Map<String, EntityMaid> map = HashMap.newHashMap(maids.size());
        for (var maid : maids) {
            if (!(maid instanceof StableIdProvider sp)) continue;
            String stableId = sp.getStableId();
            if (stableId == null || stableId.isEmpty()) continue;
            map.put(stableId, maid);
        }
        return map;
    }
}
