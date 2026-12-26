package com.huhutalk.client.network;

import com.huhutalk.client.voice.PlayerVoiceClient;
import com.huhutalk.phone.voice.VoiceInput;
import com.huhutalk.client.assist.AskAiMaidDirectory;

import com.huhutalk.network.AgentTaskSelfiePayloads;
import com.huhutalk.common.chat.ChatReplyUnits;
import java.util.List;

import com.huhutalk.client.contact.PlayerContactClient;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.MaidCallHistoryPayloads;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupMediaOutletPayloads;
import com.huhutalk.phone.pages.GroupMediaOutletPage;
import com.huhutalk.network.GroupQuickSetupPayloads;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.phone.pages.AskAiPage;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads;
import com.huhutalk.phone.pages.GroupSchedulingPage;
import com.huhutalk.network.GroupDialoguePaymentPayloads;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SpaceParticipationOutcomePayloads;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.GroupBudgetPayloads;
import com.huhutalk.phone.pages.GroupBudgetPage;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.network.SpaceLikersPayloads;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.phone.pages.MaidCallPage;
import com.huhutalk.network.S2CVoiceCallPacket;
import com.huhutalk.network.S2CVoiceMessagePacket;
import com.huhutalk.network.S2CVoiceSettingsPacket;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.network.S2CPhoneVoiceMessagePacket;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.client.voice.VoiceMessageClient;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.network.S2CVoiceCallCuesPacket;
import com.huhutalk.network.S2CVideoCameraAnglesPacket;
import com.huhutalk.network.S2CMaidVideoCameraFacingPacket;
import com.huhutalk.network.GroupMediaPayloads;
import com.huhutalk.network.GroupItemPayloads;
import com.huhutalk.phone.pages.GroupItemPage;
import com.huhutalk.network.GroupVideoPayloads;
import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.client.chat.PlayerImageMessageClient;
import com.huhutalk.client.chat.PlayerItemTransferClient;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import com.huhutalk.network.S2CPlayerImageMessagePacket;
import com.huhutalk.network.S2CPlayerVoiceMessagePacket;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.network.S2CPlayerCallMediaPacket;
import com.huhutalk.network.S2CPlayerCallPacket;
import com.huhutalk.client.chat.PlayerTextMessageClient;
import com.huhutalk.network.S2CPlayerContactPacket;
import com.huhutalk.network.S2CPlayerConversationListPacket;
import com.huhutalk.network.S2CPlayerTextPacket;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.ArchiveHistoryClient;
import com.huhutalk.client.ArchiveAssetClient;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.MaidStatusCache;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.PhoneChatSourceCache;
import com.huhutalk.client.SosBindCache;
import com.huhutalk.client.SosTaskCache;
import com.huhutalk.client.vision.VisionSiteCache;
import com.huhutalk.common.SystemText;
import com.huhutalk.core.chat.PhoneMessageQuote;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.S2CVisionSitesPacket;
import com.huhutalk.network.S2CArchiveHistoryPacket;
import com.huhutalk.network.S2CArchiveAssetPacket;
import com.huhutalk.network.S2CPhoneChatSourcePacket;
import com.huhutalk.network.S2CMaidChatErrorPacket;
import com.huhutalk.network.S2CMaidChatInfoPacket;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import com.huhutalk.network.S2CMaidTimelineReplyPacket;
import com.huhutalk.network.ServerFeaturePayloads;
import com.huhutalk.network.S2CMaidChatSentPacket;
import com.huhutalk.network.S2CMaidDeliveredPacket;
import com.huhutalk.network.S2CMaidItemClaimResultPacket;
import com.huhutalk.network.S2CMaidItemTransferPacket;
import com.huhutalk.network.S2CMaidListPacket;
import com.huhutalk.network.S2CMaidItemsSendResultPacket;
import com.huhutalk.network.S2CMaidStatusPacket;
import com.huhutalk.network.S2CSosBindPacket;
import com.huhutalk.network.S2CSosTaskListPacket;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.util.MessageSplitter;
import com.huhutalk.core.archive.ArchiveHistoryProtocol;
import com.huhutalk.core.archive.ArchiveHistoryResponse;
import com.huhutalk.network.transport.IPayloadContext;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.network.transport.PayloadRegistrar;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod.EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public class ClientPayloadSetup {
    private static java.util.UUID outingSession;
    private static java.util.UUID idleRosterSession;

    public static boolean hasIdleRoster() {
        var session = ServerFeatureClient.maidDirectorySession();
        return session != null && session.equals(idleRosterSession);
    }

    public static boolean supportsGroupOuting() {
        var session = ServerFeatureClient.maidDirectorySession();
        return session != null && session.equals(outingSession);
    }
    /** 两条固定到达通知的精确编码；只有 info 与之完全相等才按到达通知处理（参数化/普通 info 不受影响）。 */
    private static final String ARRIVED_GUARD = SystemText.of("message.huhutalk.move.arrived_guard");
    private static final String ARRIVED_WAIT = SystemText.of("message.huhutalk.move.arrived_wait");

    /**
     * 客户端 MOD 生命周期唯一入口：在 FMLClientSetupEvent 的 deferred work 中绑定 15 个 S2C handler。
     * 该阶段早于任何世界加入/网络登录，因此不会丢失初始化；服务端因 subscriber 的
     * {@code Dist.CLIENT} 过滤而不会加载本类。
     */
    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(ClientPayloadSetup::registerHandlers);
    }

    public static void registerHandlers() {
        PacketTransport.setClientPlayerSupplier(() -> Minecraft.getInstance().player);
        PayloadRegistrar registrar = PacketTransport.registrar();
        registrar.playToClient(AgentTaskSelfiePayloads.Request.TYPE, AgentTaskSelfiePayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> com.huhutalk.client.MaidSelfieClient.receive(packet)));
        registrar.playToClient(com.huhutalk.network.S2CMaidOutingPacket.TYPE,
                com.huhutalk.network.S2CMaidOutingPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> com.huhutalk.client.MaidOutingClient.receive(packet)));
        registrar.playToClient(com.huhutalk.network.GoalControlPayloads.Response.TYPE,
                com.huhutalk.network.GoalControlPayloads.Response.CODEC,
                (packet, context) -> context.enqueueWork(() -> com.huhutalk.phone.pages.PhoneGoalControls.receive(packet)));
        registrar.playToClient(S2CPlayerContactPacket.TYPE, S2CPlayerContactPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> PlayerContactClient.receive(packet)));
        registrar.playToClient(S2CPlayerConversationListPacket.TYPE, S2CPlayerConversationListPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> PlayerTextMessageClient.receive(packet)));
        registrar.playToClient(GroupChatPayloads.Response.TYPE, GroupChatPayloads.Response.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        GroupChatPage.receive(packet, player);
                        GroupInboxClient.receive(packet, player);
                        AskAiPage.receiveDirectory(packet, player);
                    });
                });
        registrar.playToClient(GroupChatPayloads.InboxResponse.TYPE, GroupChatPayloads.InboxResponse.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        GroupInboxClient.receive(packet, player);
                    });
                });
        registrar.playToClient(GroupChatPayloads.OptionsUpdate.TYPE, GroupChatPayloads.OptionsUpdate.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        GroupInboxClient.receive(packet, player);
                        GroupChatPage.receive(packet, player);
                    });
                });
        registrar.playToClient(GroupChatPayloads.Reminder.TYPE, GroupChatPayloads.Reminder.CODEC,
                (packet, context) -> GroupInboxClient.receive(packet, context.player()));
        registrar.playToClient(GroupChatPayloads.ReadReceipt.TYPE, GroupChatPayloads.ReadReceipt.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        GroupInboxClient.receive(packet, player);
                    });
                });
        registrar.playToClient(S2CPlayerItemTransferPacket.TYPE, S2CPlayerItemTransferPacket.STREAM_CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> PlayerItemTransferClient.receive(packet, player));
                });
        registrar.playToClient(S2CPlayerImageMessagePacket.TYPE, S2CPlayerImageMessagePacket.STREAM_CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> PlayerImageMessageClient.receive(packet, player));
                });
        registrar.playToClient(S2CPlayerVoiceMessagePacket.TYPE, S2CPlayerVoiceMessagePacket.STREAM_CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> PlayerVoiceMessageClient.receive(packet, player));
                });
        registrar.playToClient(S2CPlayerCallPacket.TYPE, S2CPlayerCallPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> PlayerCallClient.receive(packet)));
        registrar.playToClient(GroupVideoPayloads.VoiceMode.TYPE, GroupVideoPayloads.VoiceMode.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receiveVoiceMode(packet)));
        registrar.playToClient(GroupDialoguePaymentPayloads.Receipt.TYPE, GroupDialoguePaymentPayloads.Receipt.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupDialoguePaymentClient.receive(packet, context.player())));
        registrar.playToClient(GroupDialoguePaymentPayloads.BudgetReceipt.TYPE, GroupDialoguePaymentPayloads.BudgetReceipt.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupDialoguePaymentClient.receiveBudget(packet.receipt(), context.player())));
        registrar.playToClient(GroupDialoguePaymentPayloads.PersonalReceipt.TYPE, GroupDialoguePaymentPayloads.PersonalReceipt.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupDialoguePaymentClient.receive(packet.receipt(), context.player())));
        registrar.playToClient(GroupTextSchedulingPayloads.Result.TYPE, GroupTextSchedulingPayloads.Result.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        AskAiPage.receiveGroupSettings(packet, player);
                        if (player == net.minecraft.client.Minecraft.getInstance().player) GroupSchedulingPage.receive(packet);
                    });
                });
        registrar.playToClient(GroupQuickSetupPayloads.Reply.TYPE, GroupQuickSetupPayloads.Reply.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> AskAiPage.receiveQuickSetup(packet, player));
                });
        registrar.playToClient(GroupAutonomyPayloads.IdleRosterResult.TYPE, GroupAutonomyPayloads.IdleRosterResult.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        if (player != null && player == net.minecraft.client.Minecraft.getInstance().player) {
                            GroupSchedulingPage.receiveIdleRoster(packet.result());
                        }
                    });
                });
        registrar.playToClient(GroupOrdinaryParticipationPayloads.Result.TYPE, GroupOrdinaryParticipationPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupSchedulingPage.receive(packet)));
        registrar.playToClient(GroupAutonomyPayloads.IdleResult.TYPE, GroupAutonomyPayloads.IdleResult.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        if (player == net.minecraft.client.Minecraft.getInstance().player) GroupSchedulingPage.receive(packet);
                    });
                });
        registrar.playToClient(GroupAutonomyPayloads.Result.TYPE, GroupAutonomyPayloads.Result.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        if (player == net.minecraft.client.Minecraft.getInstance().player) GroupSchedulingPage.receive(packet);
                    });
                });
        registrar.playToClient(GroupAutonomyPayloads.HighResult.TYPE, GroupAutonomyPayloads.HighResult.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupSchedulingPage.receive(packet)));
        registrar.playToClient(GroupAutonomyPayloads.WaitPolicyResult.TYPE, GroupAutonomyPayloads.WaitPolicyResult.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupSchedulingPage.receive(packet)));
        registrar.playToClient(GroupAutonomyPayloads.CadenceResult.TYPE, GroupAutonomyPayloads.CadenceResult.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupSchedulingPage.receive(packet)));
        registrar.playToClient(GroupAutonomyPayloads.HistoryResult.TYPE, GroupAutonomyPayloads.HistoryResult.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupSchedulingPage.receive(packet)));
        registrar.playToClient(com.huhutalk.network.GroupOutingPayloads.Result.TYPE,
                com.huhutalk.network.GroupOutingPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.GroupOutingPage.receive(packet, context.player())));
        registrar.playToClient(GroupMediaOutletPayloads.Result.TYPE, GroupMediaOutletPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupMediaOutletPage.receive(packet)));
        registrar.playToClient(MaidCallHistoryPayloads.Result.TYPE, MaidCallHistoryPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() -> ChatPage.receiveMaidCallHistory(packet)));
        registrar.playToClient(S2CVoiceSettingsPacket.TYPE, S2CVoiceSettingsPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> VoiceSettingsClient.onResponse(
                        VoiceSettingsProtocol.Response.decodeJson(packet.metadataJson(), packet.data()))));
        registrar.playToClient(S2CVoiceMessagePacket.TYPE, S2CVoiceMessagePacket.STREAM_CODEC,
                ClientPayloadSetup::handleVoiceMessage);
        registrar.playToClient(S2CPhoneVoiceMessagePacket.TYPE, S2CPhoneVoiceMessagePacket.STREAM_CODEC,
                ClientPayloadSetup::handlePhoneVoiceMessage);
        registrar.playToClient(S2CVoiceCallPacket.TYPE, S2CVoiceCallPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (MaidModPresence.isLoaded()) {
                        ServerFeatureClient.queryVideoCameraSupport();
                        VoiceCallClient.onResponse(VoiceCallProtocol.Response.decodeJson(packet.metadataJson(), packet.data()));
                    }
                }));
        registrar.playToClient(S2CMaidCallInvitationPacket.TYPE, S2CMaidCallInvitationPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (MaidModPresence.isLoaded()) MaidCallPage.receive(packet);
                }));
        registrar.playToClient(S2CVoiceCallCuesPacket.TYPE, S2CVoiceCallCuesPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (MaidModPresence.isLoaded()) VoiceCallClient.onCues(packet);
                }));
        registrar.playToClient(S2CVideoCameraAnglesPacket.TYPE, S2CVideoCameraAnglesPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (MaidModPresence.isLoaded()) VoiceCallClient.onVideoCameraAngles(packet);
                }));
        registrar.playToClient(S2CMaidVideoCameraFacingPacket.TYPE, S2CMaidVideoCameraFacingPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (MaidModPresence.isLoaded()) VoiceCallClient.onMaidVideoCameraFacing(packet);
                }));
        registrar.playToClient(SpaceLikeSettingsPayloads.Result.TYPE, SpaceLikeSettingsPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() ->
                        SpaceClient.receiveSettings(packet, packet.exchange(), packet.owner(), context.player())));
        registrar.playToClient(SpaceInteractionTimingPayloads.Result.TYPE, SpaceInteractionTimingPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() ->
                        SpaceClient.receiveSettings(packet, packet.exchange(), packet.owner(), context.player())));
        registrar.playToClient(com.huhutalk.network.AutonomyPayloads.Result.TYPE,
                com.huhutalk.network.AutonomyPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.AutonomyClient.receive(packet, context.player())));
        registrar.playToClient(com.huhutalk.network.AutonomyPayloads.ResultV3.TYPE,
                com.huhutalk.network.AutonomyPayloads.ResultV3.CODEC,
                (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.AutonomyClient.receive(packet, context.player())));
        registrar.playToClient(com.huhutalk.network.GroupPlanPayloads.RhythmResult.TYPE,
                com.huhutalk.network.GroupPlanPayloads.RhythmResult.CODEC,
                (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.GroupPlanPanel.receiveRhythm(packet, context.player())));
        registrar.playToClient(com.huhutalk.network.GroupPlanPayloads.PaceResult.TYPE,
                com.huhutalk.network.GroupPlanPayloads.PaceResult.CODEC,
                (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.GroupPlanPage.receive(packet, context.player())));
        registrar.playToClient(com.huhutalk.network.GroupDiagnosticPayloads.Result.TYPE,
                com.huhutalk.network.GroupDiagnosticPayloads.Result.CODEC, (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.GroupDiagnostics.receive(packet, context.player())));
        registrar.playToClient(com.huhutalk.network.GroupRepairPayloads.Result.TYPE,
                com.huhutalk.network.GroupRepairPayloads.Result.CODEC, (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.GroupRepairPage.receive(packet, context.player())));
        registrar.playToClient(com.huhutalk.network.GroupTracePayloads.Result.TYPE,
                com.huhutalk.network.GroupTracePayloads.Result.CODEC, (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.GroupTracePage.receive(packet, context.player())));
        registrar.playToClient(com.huhutalk.network.GroupTracePayloads.Candidates.TYPE,
                com.huhutalk.network.GroupTracePayloads.Candidates.CODEC, (packet, context) -> context.enqueueWork(() ->
                        com.huhutalk.phone.pages.GroupTracePage.receive(packet, context.player())));
        registrar.playToClient(GroupBudgetPayloads.Result.TYPE, GroupBudgetPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupBudgetPage.receive(packet, context.player())));
        registrar.playToClient(SpaceParticipationPayloads.Result.TYPE, SpaceParticipationPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() ->
                        SpaceClient.receiveSettings(packet, packet.exchange(), packet.owner(), context.player())));
        registrar.playToClient(SpaceParticipationOutcomePayloads.Result.TYPE,
                SpaceParticipationOutcomePayloads.Result.CODEC, (packet, context) -> context.enqueueWork(() ->
                        SpaceClient.receiveSettings(packet, packet.exchange(), packet.owner(), context.player())));
        registrar.playToClient(SpaceLikersPayloads.Result.TYPE, SpaceLikersPayloads.Result.CODEC,
                (packet, context) -> context.enqueueWork(() -> SpaceClient.receiveLikers(packet, context.player())));
        registrar.playToClient(S2CSpacePacket.TYPE, S2CSpacePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> SpaceClient.receive(packet, context.player())));
        registrar.playToClient(GroupItemPayloads.TransferResult.TYPE, GroupItemPayloads.TransferResult.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupItemPage.receive(packet, context.player())));
        registrar.playToClient(com.huhutalk.network.GroupSpaceForwardPayloads.Result.TYPE,
                com.huhutalk.network.GroupSpaceForwardPayloads.Result.CODEC,
                (packet, context) -> com.huhutalk.client.space.GroupSpaceForwardClient.receive(packet, context.player()));
        registrar.playToClient(com.huhutalk.network.ServerFeaturePayloads.FeatureReply.TYPE,
                com.huhutalk.network.ServerFeaturePayloads.FeatureReply.CODEC,
                (reply, context) -> {
                    ServerFeatureClient.receive(reply);
                    if (reply.nonce().equals(ServerFeatureClient.maidDirectorySession())
                            && (reply.features() & ServerFeaturePayloads.MAID_TIMELINE_REPLY) != 0) {
                        PacketTransport.sendToServer(new ServerFeaturePayloads.MaidTimelineReady());
                    }
                    com.huhutalk.client.ConversationTimelineClient.receiveFeatures(
                            reply, ServerFeatureClient.maidDirectorySession());
                    if (reply.nonce().equals(ServerFeatureClient.maidDirectorySession())) {
                        idleRosterSession = (reply.features() & com.huhutalk.network.ServerFeaturePayloads.GROUP_IDLE_ROSTER) != 0
                                ? reply.nonce() : null;
                        com.huhutalk.phone.PhoneOverlay.requestRedraw();
                    }
                    if (reply.nonce().equals(ServerFeatureClient.maidDirectorySession())
                            && (reply.features() & com.huhutalk.network.ServerFeaturePayloads.GROUP_OUTING) != 0) {
                        outingSession = reply.nonce();
                        com.huhutalk.phone.PhoneOverlay.requestRedraw();
                    }
                });
        com.huhutalk.client.ConversationTimelineClient.register(registrar);
        registrar.playToClient(com.huhutalk.network.S2CMaidFramedSelfiePacket.TYPE,
                com.huhutalk.network.S2CMaidFramedSelfiePacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> com.huhutalk.client.MaidSelfieClient.receive(packet)));
        registrar.playToClient(com.huhutalk.network.AskAiMaidDirectoryPayloads.Reply.TYPE,
                com.huhutalk.network.AskAiMaidDirectoryPayloads.Reply.CODEC,
                (reply, context) -> AskAiMaidDirectory.receive(reply));
        registrar.playToClient(GroupMediaPayloads.Result.TYPE, GroupMediaPayloads.Result.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> GroupMediaClient.receive(player, packet.packet()));
                });
        registrar.playToClient(GroupMediaPayloads.AvatarChanged.TYPE, GroupMediaPayloads.AvatarChanged.CODEC,
                (packet, context) -> {
                    var player = context.player();
                    context.enqueueWork(() -> {
                        if (player != null && player == net.minecraft.client.Minecraft.getInstance().player) {
                            GroupMediaClient.avatarChanged(packet.group());
                        }
                    });
                });
        registrar.playToClient(GroupVideoPayloads.MaidFrameResult.TYPE, GroupVideoPayloads.MaidFrameResult.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receiveMaidVideo(packet.frame())));
        registrar.playToClient(GroupVideoPayloads.TrackedSpeech.TYPE, GroupVideoPayloads.TrackedSpeech.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receiveTracked(packet)));
        registrar.playToClient(GroupVideoPayloads.TrackedCaption.TYPE, GroupVideoPayloads.TrackedCaption.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receiveCaption(packet)));
        registrar.playToClient(GroupVideoPayloads.FloorState.TYPE, GroupVideoPayloads.FloorState.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receiveFloor(packet)));
        registrar.playToClient(GroupVideoPayloads.Progress.TYPE, GroupVideoPayloads.Progress.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receiveProgress(packet)));
        registrar.playToClient(GroupVideoPayloads.TranscriptReceipt.TYPE, GroupVideoPayloads.TranscriptReceipt.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receiveTranscriptReceipt(packet)));
        registrar.playToClient(GroupVideoPayloads.VisibleLine.TYPE, GroupVideoPayloads.VisibleLine.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receiveLine(packet)));
        registrar.playToClient(GroupVideoPayloads.Snapshot.TYPE, GroupVideoPayloads.Snapshot.CODEC,
                (packet, context) -> context.enqueueWork(() -> GroupVideoClient.receive(packet)));
        registrar.playToClient(S2CPlayerCallMediaPacket.TYPE, S2CPlayerCallMediaPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (!GroupVideoClient.receiveMedia(packet.frame())) PlayerCallMediaClient.receive(packet);
                }));
        registrar.playToClient(S2CPlayerTextPacket.TYPE, S2CPlayerTextPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> PlayerTextMessageClient.receive(packet)));
        registrar.playToClient(S2CMaidChatSentPacket.TYPE, S2CMaidChatSentPacket.STREAM_CODEC, (packet, context) -> context.enqueueWork(() -> ChatPage.receiveMaidSent(packet)));
        registrar.playToClient(S2CMaidTimelineReplyPacket.TYPE, S2CMaidTimelineReplyPacket.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    var reply = packet.reply();
                    deliverResponse(reply.stableId(), reply.responseText(), reply.emote(), reply.quote(),
                            reply.units(), packet.original().id());
                }));
        registrar.playToClient(S2CMaidChatResponsePacket.TYPE, S2CMaidChatResponsePacket.STREAM_CODEC, ClientPayloadSetup::handleResponse);
        registrar.playToClient(S2CMaidChatErrorPacket.TYPE, S2CMaidChatErrorPacket.STREAM_CODEC, ClientPayloadSetup::handleError);
        registrar.playToClient(S2CMaidChatInfoPacket.TYPE, S2CMaidChatInfoPacket.STREAM_CODEC, ClientPayloadSetup::handleInfo);
        registrar.playToClient(S2CMaidDeliveredPacket.TYPE, S2CMaidDeliveredPacket.STREAM_CODEC, ClientPayloadSetup::handleDelivered);
        registrar.playToClient(S2CMaidItemTransferPacket.TYPE, S2CMaidItemTransferPacket.STREAM_CODEC, ClientPayloadSetup::handleItemTransfer);
        registrar.playToClient(S2CMaidItemClaimResultPacket.TYPE, S2CMaidItemClaimResultPacket.STREAM_CODEC, ClientPayloadSetup::handleItemClaimResult);
        registrar.playToClient(S2CMaidItemsSendResultPacket.TYPE, S2CMaidItemsSendResultPacket.STREAM_CODEC, ClientPayloadSetup::handleItemsSendResult);
        registrar.playToClient(S2CMaidListPacket.TYPE, S2CMaidListPacket.STREAM_CODEC, ClientPayloadSetup::handleMaidList);
        registrar.playToClient(S2CMaidStatusPacket.TYPE, S2CMaidStatusPacket.STREAM_CODEC, ClientPayloadSetup::handleStatus);
        registrar.playToClient(S2CSosBindPacket.TYPE, S2CSosBindPacket.STREAM_CODEC, ClientPayloadSetup::handleSosBind);
        registrar.playToClient(S2CSosTaskListPacket.TYPE, S2CSosTaskListPacket.STREAM_CODEC, ClientPayloadSetup::handleSosTaskList);
        // 服务端 → 客户端：手机聊天来源窗口（驱动「使用手机」附加动画）
        registrar.playToClient(S2CPhoneChatSourcePacket.TYPE, S2CPhoneChatSourcePacket.STREAM_CODEC, ClientPayloadSetup::handlePhoneChatSource);
        // 服务端 → 客户端：识图平台列表快照（不含密钥）
        registrar.playToClient(S2CVisionSitesPacket.TYPE, S2CVisionSitesPacket.STREAM_CODEC, ClientPayloadSetup::handleVisionSites);
        // 服务端 → 客户端：手机聊天档案的一页只读响应
        registrar.playToClient(S2CArchiveHistoryPacket.TYPE, S2CArchiveHistoryPacket.STREAM_CODEC,
                ClientPayloadSetup::handleArchiveHistory);
        // 服务端 → 客户端：按需读取的单张档案图片（二进制，非 base64 JSON）
        registrar.playToClient(S2CArchiveAssetPacket.TYPE, S2CArchiveAssetPacket.STREAM_CODEC,
                ClientPayloadSetup::handleArchiveAsset);
    }

    /** 图片响应先在客户端主线程过状态机/预算校验，再交给图片控制器解码。 */
    private static void handleArchiveAsset(S2CArchiveAssetPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            try {
                com.huhutalk.core.archive.ArchiveAssetResponse response = packet.toResponse();
                ArchiveAssetClient.onResponse(response);
            } catch (com.huhutalk.core.archive.ArchiveException exception) {
                HuhuTalk.LOGGER.warn("[HuhuTalk] ignored malformed archive asset response",
                        exception);
                // 只有身份字段严格匹配当前 pending 时，会话才会以 ERROR 结束它。
                ArchiveAssetClient.onMalformedResponse(packet.requestId(), packet.maidStableId(),
                        packet.serverWorldId(), packet.assetHash());
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.warn("[HuhuTalk] ignored malformed archive asset response", exception);
            }
        });
    }

    /** 档案响应先在客户端主线程完成 schema/预算/状态校验，再交给独立控制器。 */
    private static void handleArchiveHistory(S2CArchiveHistoryPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            try {
                ArchiveHistoryResponse response = ArchiveHistoryProtocol.decodeResponse(packet.payloadJson());
                ArchiveHistoryClient.onResponse(response);
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.warn("[HuhuTalk] ignored malformed archive history response", exception);
            }
        });
    }

    /** 识图平台列表快照：只写客户端缓存，由「识图模型」页自己取用。 */
    private static void handleVisionSites(S2CVisionSitesPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> VisionSiteCache.set(packet.sites(), packet.canEdit()));
    }

    /** 手机来源窗口同步：只有窗口内的女仆才播放手机动画。 */
    private static void handlePhoneChatSource(S2CPhoneChatSourcePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            // 诊断：与 PhoneAnimation 的"窗口状态"日志对时间，可判断动画重播是否由服务端开/关窗引起
            HuhuTalk.LOGGER.info("[HuhuTalk] 收到窗口包: stableId={} active={}",
                    packet.stableId(), packet.active());
            PhoneChatSourceCache.set(packet.stableId(), packet.active());
        });
    }

    private static void handleResponse(S2CMaidChatResponsePacket packet, IPayloadContext context) {
        // AI 回复原文原样投递：绝不经过 SystemText，即使正文看起来像系统文案编码
        context.enqueueWork(() -> deliverResponse(packet.stableId(), packet.responseText(), packet.emote(),
                packet.quote(), packet.units(), null));
    }

    /**
     * 「女仆消息气泡」的唯一投递实现：落盘 + 当前聊天页实时气泡 + 未读计数 + 界面外提示音。
     * <p>
     * AI 回复（{@link #handleResponse}）与固定系统到达通知（{@link #handleInfo}）共用此路径，
     * 因此两者的落盘/未读/音效行为完全一致；系统通知只在调用前把编码解析成当前语言。
     */
    private static void deliverResponse(String stableId, String text, String emote) {
        deliverResponse(stableId, text, emote, null);
    }

    /**
     * 带可选引用的女仆回复投递。只有正文那一条历史携带 quote；尾部表情是独立记录且不带引用。
     */
    private static void deliverResponse(String stableId, String text, String emote, PhoneMessageQuote quote) {
        deliverResponse(stableId, text, emote, quote, List.of(), null);
    }

    private static void deliverResponse(String stableId, String text, String emote, PhoneMessageQuote quote,
                                        List<ChatReplyUnits.Unit> units, String originalId) {
        if (originalId != null && ChatHistoryStorage.getMessages(stableId).stream()
                .anyMatch(entry -> originalId.equals(entry.archiveMessageId()))) return;
        boolean structured = !units.isEmpty();
        boolean hasEmote = emote != null && !emote.isEmpty();
        // 文本与附件表情分别落盘（同一 tick 写入 → 同 gameTime → 重进后仍同组）
        if (structured) {
            ChatHistoryStorage.appendReply(stableId, units, quote, originalId);
        } else {
            ChatHistoryStorage.appendMessage(stableId, text, null, null, false, false, quote, originalId);
            if (hasEmote) ChatHistoryStorage.appendMessage(stableId, "", emote, null, false, false, null, originalId);
        }
        IPhonePage current = PhoneOverlay.getCurrentPage();
        if (current instanceof ChatPage chatPage && chatPage.getStableId().equals(stableId)) {
            if (structured) chatPage.onReceiveUnits(units, quote, originalId);
            else chatPage.onReceiveMessage(text, false, hasEmote ? emote : null, quote, originalId);
            // 特殊：玩家在该女仆聊天页但已收起手机 → 手机不可见、不产生红点，
            // 此时补响一声界面外通知音（较响 + 限频），提示"有消息来了"。
            if (!PhoneOverlay.isVisible()) {
                HuhuTalkSounds.playMsgReceiveOuter();
            }
        } else {
            // 未读按断句分段数累加，与聊天页逐条气泡显示保持一致；有附件表情再 +1
            NotificationManager.addUnread(stableId,
                    structured ? units.size() : MessageSplitter.split(text).size() + (hasEmote ? 1 : 0));
        }
    }

    private static void handleError(S2CMaidChatErrorPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            // 系统字段用可翻译表示：PhoneText.system 解析 => 当前语言；再加已翻译的「错误」前缀。
            // 只算一次，历史落盘与页面通知共用同一行，避免重复翻译/前缀不一致。
            String shown = PhoneText.tr("gui.huhutalk.chat.error", PhoneText.system(packet.error()));
            ChatHistoryStorage.appendMessage(packet.stableId(), shown, false, true);
            IPhonePage current = PhoneOverlay.getCurrentPage();
            if (current instanceof ChatPage chatPage && chatPage.getStableId().equals(packet.stableId())) {
                // 先标记等待中的图片为识图错误（红!），再显示错误提示
                chatPage.onVisionError();
                chatPage.onReceiveMessage(shown, true);
            }
            NotificationManager.addUnread(packet.stableId());
        });
    }

    private static void handleInfo(S2CMaidChatInfoPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            IPhonePage current = PhoneOverlay.getCurrentPage();
            ChatPage chatPage = (current instanceof ChatPage cp && cp.getStableId().equals(packet.stableId())) ? cp : null;

            if (packet.queued()) {
                // 消息入离线队列：只标红"!"，不显示"女仆不在线"提示文字
                if (chatPage != null) {
                    chatPage.onQueued();
                }
                return;
            }

            // 固定到达通知：info 精确等于两个无参数系统键之一 → 按客户端语言解析，
            // 并复用 AI 回复的女仆消息通路（正常气泡，而非「提示」气泡）。普通 info 不匹配此分支。
            if (ARRIVED_GUARD.equals(packet.info()) || ARRIVED_WAIT.equals(packet.info())) {
                deliverResponse(packet.stableId(), PhoneText.system(packet.info()), "");
                return;
            }

            // 普通提示（如未佩戴手机）：正常显示。系统字段解析 + 已翻译「提示」前缀，只算一次
            String shown = PhoneText.tr("gui.huhutalk.chat.notice", PhoneText.system(packet.info()));
            ChatHistoryStorage.appendMessage(packet.stableId(), shown, false, true);
            if (chatPage != null) {
                chatPage.onReceiveMessage(shown, true);
            }
            NotificationManager.addUnread(packet.stableId());
        });
    }

    private static void handleDelivered(S2CMaidDeliveredPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            // 离线消息已送达女仆 → 清除该女仆所有未送达"!"标记（不等女仆回复）
            ChatHistoryStorage.clearPending(packet.stableId());
            IPhonePage current = PhoneOverlay.getCurrentPage();
            if (current instanceof ChatPage chatPage && chatPage.getStableId().equals(packet.stableId())) {
                chatPage.clearPending();
            }
        });
    }

    /** 收到女仆发来的一批文件（M→P）：落盘 + 若正打开该聊天则实时显示物品气泡。 */
    private static void handleItemTransfer(S2CMaidItemTransferPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            ChatHistoryStorage.appendItemTransfer(packet.stableId(), packet.toPayload());
            IPhonePage current = PhoneOverlay.getCurrentPage();
            if (current instanceof ChatPage chatPage && chatPage.getStableId().equals(packet.stableId())) {
                chatPage.onReceiveItemTransfer(packet.toPayload());
                if (!PhoneOverlay.isVisible()) {
                    HuhuTalkSounds.playMsgReceiveOuter();
                }
            } else {
                NotificationManager.addUnread(packet.stableId());
            }
        });
    }

    /** 领取结果回包：更新该物品气泡的待领取数（0 = 已接收）。 */
    private static void handleItemClaimResult(S2CMaidItemClaimResultPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            ChatHistoryStorage.updateItemTransfer(packet.stableId(), packet.transferId(), packet.pending());
            IPhonePage current = PhoneOverlay.getCurrentPage();
            if (current instanceof ChatPage chatPage && chatPage.getStableId().equals(packet.stableId())) {
                chatPage.onItemClaimResult(packet.transferId(), packet.pending());
            }
        });
    }

    /** P→M "文字+物品"发送结果：ok=整条已发(补文字气泡+清队列)，否则保留队列并提示。 */
    private static void handleItemsSendResult(S2CMaidItemsSendResultPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            String text = packet.text() == null ? "" : packet.text();
            IPhonePage current = PhoneOverlay.getCurrentPage();
            ChatPage chatPage = (current instanceof ChatPage cp && cp.getStableId().equals(packet.stableId())) ? cp : null;

            if (packet.ok()) {
                // 成功：文字已发出 → 落盘（含不在当前页的情况），并在打开页时补内存气泡、清空物品队列
                if (!text.isBlank()) {
                    ChatHistoryStorage.appendMessage(packet.stableId(), text, true, false);
                }
                // 玩家侧"文件气泡"（P→M）：与女仆侧的 M→P 文件气泡对称，同样落盘。
                // 预览由服务端 ack 带回，所以页面没开着也不会丢这条记录。
                boolean hasItems = packet.total() > 0
                        || (packet.previews() != null && !packet.previews().isEmpty());
                if (hasItems) {
                    ChatHistoryStorage.appendItemTransfer(packet.stableId(), packet.toPayload(), true);
                }
                if (chatPage != null) {
                    chatPage.onItemSendAccepted(hasItems ? packet.toPayload() : null);
                }
            } else {
                // 失败：整条未发 → 落盘一条提示，打开页时还原文字并保留队列。
                // problem 是模组自有系统字段（固定错误 SystemText 编码），渲染 + 前缀只算一次
                String notice = (packet.message() == null || packet.message().isBlank())
                        ? PhoneText.tr("gui.huhutalk.chat.item_send_failed")
                        : PhoneText.system(packet.message());
                String shown = PhoneText.tr("gui.huhutalk.chat.notice", notice);
                ChatHistoryStorage.appendMessage(packet.stableId(), shown, false, true);
                NotificationManager.addUnread(packet.stableId());
                if (chatPage != null) {
                    // 传无前缀原因：页面内部用同一 notice 键 + 同一 notice 生成与历史相同的行，保持公开方法原约定
                    chatPage.onItemSendRejected(notice);
                }
            }
        });
    }

    private static void handleMaidList(S2CMaidListPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            MaidListCache.setList(packet.maids());
        });
    }

    private static void handleStatus(S2CMaidStatusPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            MaidStatusCache.set(packet.stableId(), packet.statusText());
        });
    }

    private static void handleSosBind(S2CSosBindPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            SosBindCache.set(packet.bindings());
        });
    }

    private static void handleSosTaskList(S2CSosTaskListPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            SosTaskCache.set(packet.taskUids());
        });
    }
    /** 非法投递包只记录固定类别；即使解码成功也再走客户端 READY/ref 校验。 */
    public static void handlePhoneVoiceMessage(S2CPhoneVoiceMessagePacket packet,
                                                IPayloadContext context) {
        context.enqueueWork(() -> {
            try {
                VoiceProtocol.Response response =
                        VoiceProtocol.Response.decodeJson(packet.metadataJson());
                VoiceMessageClient.onDelivered(response, packet.isPlayer());
                if (packet.isPlayer()) {
                    // 上传 READY：历史已落盘/加未读后清理对应 pending，并通知录音会话。
                    if (PlayerVoiceClient.onDelivered(response)) {
                        if (MaidModPresence.isLoaded()) {
                            VoiceInput.onUploadDelivered(response);
                        }
                    }
                }
            } catch (RuntimeException exception) {
                com.huhutalk.HuhuTalk.LOGGER.warn("[HuhuTalk] ignored malformed phone voice delivery: {}",
                        exception.getClass().getSimpleName());
            }
        });
    }

    /** 非法语音包只记录固定类别，绝不把 raw JSON 或异常正文写进日志。 */
    public static void handleVoiceMessage(S2CVoiceMessagePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            try {
                VoiceProtocol.Response response =
                        VoiceProtocol.Response.decodeJson(packet.metadataJson(), packet.data());
                VoiceMessageClient.onResponse(response);
                // 手动生成/读取的 ERROR 也可能属于玩家上传；上传状态机按 request/message/maid 匹配。
                if (response.status() == VoiceProtocol.Status.ERROR
                        && PlayerVoiceClient.onError(response)) {
                    if (MaidModPresence.isLoaded()) {
                        VoiceInput.onUploadError(response);
                    }
                }
            } catch (RuntimeException exception) {
                com.huhutalk.HuhuTalk.LOGGER.warn("[HuhuTalk] ignored malformed voice response: {}",
                        exception.getClass().getSimpleName());
            }
        });
    }

}
