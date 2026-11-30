package com.huhutalk.network;

import com.huhutalk.client.network.ClientPayloadSetup;
import com.huhutalk.integration.maid.client.MaidCallClientPayloadRegistration;
import com.huhutalk.integration.maid.client.MaidSelfiePayloadRegistration;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class ClientboundPayloadRegistration {
    private ClientboundPayloadRegistration() {
    }

    public static void register(PayloadRegistrar registrar) {
        if (com.huhutalk.integration.maid.MaidModPresence.isLoaded()) {
            registrar.playToClient(S2CMaidOutingPacket.TYPE, S2CMaidOutingPacket.STREAM_CODEC, (packet, context) -> {
                if (FMLEnvironment.dist == Dist.CLIENT) {
                    context.enqueueWork(() -> com.huhutalk.client.MaidOutingClient.receive(packet));
                }
            });
            registrar.playToClient(S2CMaidChatResponsePacket.TYPE, S2CMaidChatResponsePacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleResponse(packet, context);
                });
            registrar.playToClient(S2CMaidChatErrorPacket.TYPE, S2CMaidChatErrorPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleError(packet, context);
                });
            registrar.playToClient(S2CMaidChatInfoPacket.TYPE, S2CMaidChatInfoPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleInfo(packet, context);
                });
            registrar.playToClient(S2CMaidDeliveredPacket.TYPE, S2CMaidDeliveredPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleDelivered(packet, context);
                });
            registrar.playToClient(S2CMaidItemTransferPacket.TYPE, S2CMaidItemTransferPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleItemTransfer(packet, context);
                });
            registrar.playToClient(S2CMaidItemClaimResultPacket.TYPE, S2CMaidItemClaimResultPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleItemClaimResult(packet, context);
                });
            registrar.playToClient(S2CMaidItemsSendResultPacket.TYPE, S2CMaidItemsSendResultPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleItemsSendResult(packet, context);
                });
            registrar.playToClient(S2CMaidListPacket.TYPE, S2CMaidListPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleMaidList(packet, context);
                });
            registrar.playToClient(S2CMaidStatusPacket.TYPE, S2CMaidStatusPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleStatus(packet, context);
                });
            registrar.playToClient(S2CSosBindPacket.TYPE, S2CSosBindPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleSosBind(packet, context);
                });
            registrar.playToClient(S2CSosTaskListPacket.TYPE, S2CSosTaskListPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleSosTaskList(packet, context);
                });
            // 服务端 → 客户端：手机聊天来源窗口（驱动「使用手机」附加动画）
            registrar.playToClient(S2CPhoneChatSourcePacket.TYPE, S2CPhoneChatSourcePacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handlePhoneChatSource(packet, context);
                });
            // 服务端 → 客户端：识图平台列表快照（不含密钥）
            registrar.playToClient(S2CVisionSitesPacket.TYPE, S2CVisionSitesPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleVisionSites(packet, context);
                });
        }
        // 服务端 → 客户端：手机聊天档案的一页只读响应
        registrar.playToClient(S2CArchiveHistoryPacket.TYPE, S2CArchiveHistoryPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleArchiveHistory(packet, context);
                });
        // 服务端 → 客户端：按需读取的单张档案图片（二进制，非 base64 JSON）
        registrar.playToClient(S2CArchiveAssetPacket.TYPE, S2CArchiveAssetPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleArchiveAsset(packet, context);
                });
        // 服务端 → 客户端：语音状态/引用元数据 + 可选音频块
        registrar.playToClient(S2CVoiceMessagePacket.TYPE, S2CVoiceMessagePacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleVoiceMessage(packet, context);
                });
        // 服务端 → 客户端：语音设置安全快照/创建 id/预览分块/ACK/固定错误
        registrar.playToClient(S2CVoiceSettingsPacket.TYPE,
                S2CVoiceSettingsPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handleVoiceSettings(packet, context);
                });
        // 服务端 → 客户端：主动投递的已持久化独立语音（READY 元数据，无音频、不自动播放）
        registrar.playToClient(S2CPhoneVoiceMessagePacket.TYPE,
                S2CPhoneVoiceMessagePacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) ClientPayloadSetup.handlePhoneVoiceMessage(packet, context);
                });
        if (com.huhutalk.integration.maid.MaidModPresence.isLoaded()) {
            MaidCallClientPayloadRegistration.register(registrar);
            MaidSelfiePayloadRegistration.register(registrar);
        }
    }

}
