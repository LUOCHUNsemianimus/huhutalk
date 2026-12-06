package com.huhutalk.integration.maid.client;

import com.huhutalk.client.MaidSelfieClient;
import com.huhutalk.core.social.AgentTaskReports;
import com.huhutalk.network.AgentTaskSelfiePayloads;
import com.huhutalk.network.S2CMaidFramedSelfiePacket;
import com.huhutalk.network.S2CMaidSelfiePacket;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.minecraft.server.level.ServerPlayer;

public final class MaidSelfiePayloadRegistration {
    private MaidSelfiePayloadRegistration() {
    }

    public static void register(PayloadRegistrar registrar) {
        // 服务端 → 客户端：一次有界女仆自拍请求（只含身份，不含图片）
        registrar.playToClient(S2CMaidSelfiePacket.TYPE,
                S2CMaidSelfiePacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) handleMaidSelfie(packet, context);
                });
        // 服务端发送前用 NetworkRegistry.hasChannel 决定是否允许取景选项通道。
        registrar.optional().playToClient(S2CMaidFramedSelfiePacket.TYPE,
                S2CMaidFramedSelfiePacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) handleMaidFramedSelfie(packet, context);
                });
        registrar.optional().playToClient(AgentTaskSelfiePayloads.Request.TYPE, AgentTaskSelfiePayloads.Request.CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) {
                        context.enqueueWork(() -> MaidSelfieClient.onRequest(packet));
                    }
                });
        registrar.optional().playToServer(AgentTaskSelfiePayloads.Receipt.TYPE, AgentTaskSelfiePayloads.Receipt.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer owner) AgentTaskReports.receipt(owner, packet);
                }));
    }

    /** 女仆自拍请求：主线程登记；未通过当前世界/实体校验的在客户端明确失败。 */
    private static void handleMaidSelfie(S2CMaidSelfiePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> MaidSelfieClient.onRequest(packet));
    }

    /** 带取景选项的自拍请求：沿用同一客户端请求校验与存图路径。 */
    private static void handleMaidFramedSelfie(S2CMaidFramedSelfiePacket packet,
                                               IPayloadContext context) {
        context.enqueueWork(() -> MaidSelfieClient.onRequest(packet));
    }
}
