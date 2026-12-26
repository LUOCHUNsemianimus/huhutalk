package com.huhutalk;

import com.huhutalk.network.AgentTaskSelfiePayloads;
import com.huhutalk.core.event.PlayerStarterKit;
import com.huhutalk.core.chat.MaidNarrativeBus;
import com.huhutalk.init.HuhuTalkBlocks;
import com.huhutalk.init.HuhuTalkCreativeTabs;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.MaidCallHistoryPayloads;
import com.huhutalk.network.C2SPlayerContactPacket;
import com.huhutalk.network.C2SPlayerConversationListPacket;
import com.huhutalk.core.voice.PlayerCallMediaRelay;
import com.huhutalk.core.voice.PlayerVoiceMessageService;
import com.huhutalk.core.voice.PlayerVoiceService;
import com.huhutalk.network.C2SVoiceUploadPacket;
import com.huhutalk.core.chat.PlayerImageMessageService;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupReminderService;
import com.huhutalk.core.social.GroupPaymentAccess;
import com.huhutalk.network.GroupDialoguePaymentPayloads;
import com.huhutalk.core.social.GroupVideoService;
import com.huhutalk.core.social.GroupMediaService;
import com.huhutalk.core.social.GroupItemService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.GroupBudgetPayloads;
import com.huhutalk.core.social.GroupBudgetService;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.network.SpaceLikersPayloads;
import com.huhutalk.network.SpaceRestorePayloads;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SpaceParticipationOutcomePayloads;
import com.huhutalk.network.S2CVoiceCallPacket;
import com.huhutalk.network.S2CPhoneVoiceMessagePacket;
import com.huhutalk.network.S2CVoiceMessagePacket;
import com.huhutalk.network.S2CVoiceSettingsPacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.network.S2CVoiceCallCuesPacket;
import com.huhutalk.network.S2CVideoCameraAnglesPacket;
import com.huhutalk.network.S2CMaidVideoCameraFacingPacket;
import com.huhutalk.network.GroupItemPayloads;
import com.huhutalk.network.GroupMediaPayloads;
import com.huhutalk.network.GroupQuickSetupPayloads;
import com.huhutalk.network.ServerFeaturePayloads;
import com.huhutalk.network.AskAiMaidDirectoryPayloads;
import com.huhutalk.network.SocialSettingsPayloads;
import com.huhutalk.network.GroupVideoPayloads;
import com.huhutalk.integration.maid.MaidCommonRuntime;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.C2SSyncWaypointsPacket;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.core.chat.PlayerItemInventoryTransfer;
import com.huhutalk.network.C2SPlayerItemTransferPacket;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import com.huhutalk.network.C2SPlayerImageMessagePacket;
import com.huhutalk.network.S2CPlayerImageMessagePacket;
import com.huhutalk.network.C2SPlayerVoiceMessagePacket;
import com.huhutalk.network.S2CPlayerVoiceMessagePacket;
import com.huhutalk.core.voice.PlayerCallSignalService;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import com.huhutalk.network.C2SPlayerCallPacket;
import com.huhutalk.network.S2CPlayerCallMediaPacket;
import com.huhutalk.network.S2CPlayerCallPacket;
import com.huhutalk.network.C2SPlayerTextHistoryPacket;
import com.huhutalk.network.C2SPlayerTextSendPacket;
import com.huhutalk.network.S2CPlayerContactPacket;
import com.huhutalk.network.S2CPlayerConversationListPacket;
import com.huhutalk.network.S2CPlayerTextPacket;
import com.huhutalk.network.S2CArchiveAssetPacket;
import com.huhutalk.network.S2CArchiveHistoryPacket;
import com.huhutalk.network.S2CMaidChatErrorPacket;
import com.huhutalk.network.S2CMaidChatInfoPacket;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import com.huhutalk.network.S2CMaidChatSentPacket;
import com.huhutalk.network.S2CMaidDeliveredPacket;
import com.huhutalk.network.S2CMaidItemClaimResultPacket;
import com.huhutalk.network.S2CMaidItemTransferPacket;
import com.huhutalk.network.S2CMaidItemsSendResultPacket;
import com.huhutalk.network.S2CMaidListPacket;
import com.huhutalk.network.S2CMaidStatusPacket;
import com.huhutalk.network.S2CPhoneChatSourcePacket;
import com.huhutalk.network.S2CSosBindPacket;
import com.huhutalk.network.S2CSosTaskListPacket;
import com.huhutalk.network.S2CVisionSitesPacket;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.network.transport.PayloadRegistrar;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(HuhuTalk.MOD_ID)
public class HuhuTalk {
    public static final String MOD_ID = "huhutalk";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public HuhuTalk(FMLJavaModLoadingContext context) {
        IEventBus modEventBus = context.getModEventBus();

        // ========== 注册物品 / 方块 ==========
        HuhuTalkItems.ITEMS.register(modEventBus);
        HuhuTalkBlocks.BLOCKS.register(modEventBus);
        HuhuTalkCreativeTabs.TABS.register(modEventBus);
        HuhuTalkSounds.SOUND_EVENTS.register(modEventBus);

        MinecraftForge.EVENT_BUS.addListener(com.huhutalk.command.ModCommands::registerSocial);
        if (MaidModPresence.isLoaded()) MaidCommonRuntime.registerLifecycle();

        // 开局礼包：每个存档、每个玩家一次，发 Pro 版手机、电话手表、WiFi 方块各一个
        // （标记写在 SavedData 里 → 随存档走）
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedInEvent.class, PlayerStarterKit::onPlayerLoggedIn);
        MinecraftForge.EVENT_BUS.addListener(PlayerItemInventoryTransfer::onLogin);
        // 退出时释放该玩家的半包重组缓冲/预算；停服时全部清空。
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class,
                e -> PacketTransport.clearServerPlayer(e.getEntity().getUUID()));
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                GroupVideoService.logout(player);
                GroupMediaService.onPlayerGone(player);
                SpaceService.disconnect(player);
                PlayerCallSignalService.logout(player);
                PlayerCallMediaRelay.disconnect(player);
                PlayerVoiceMessageService.onPlayerGone(player);
                PlayerVoiceService.onPlayerGone(player.getUUID());
                PlayerImageMessageService.onPlayerGone(player);
            }
        });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class, e -> {
            GroupVideoService.stop(e.getServer());
            GroupChatScheduler.stop(e.getServer());
            GroupReminderService.stop(e.getServer());
            GroupPaymentAccess.stop(e.getServer());
            SpaceService.stop(e.getServer());
            PlayerCallSignalService.stop(e.getServer());
            PlayerCallMediaRelay.stop(e.getServer());
            PlayerVoiceMessageService.onServerStopping(e.getServer());
            PlayerVoiceService.onServerStopping(e.getServer());
            PlayerImageMessageService.onServerStopping(e.getServer());
            PacketTransport.clearAll();
        });
        // 服务端 tick 统一走 Forge 1.20.1 的 TickEvent.ServerTickEvent END 阶段。
        // 注意：救援/补给 hook 也注册在同一事件总线；本监听器在它们之后注册，
        // MaidNarrativeBus 仍保持“救援/补给 submit 之后 flush”的原顺序。
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, TickEvent.ServerTickEvent.class, HuhuTalk::onServerTick);
        // ========== 网络：底层只注册一个 Forge SimpleChannel WirePacket ==========
        PayloadRegistrar registrar = PacketTransport.initCommon();
        com.huhutalk.network.PhonePosePayloads.register();
        // C2S 描述和 handler 由共同端登记；专用服也会登记，但不会加载任何客户端类。
        registerServerboundPayloads(registrar);
        // S2C 描述在双方同顺序登记；专用服只登记 descriptor，不注册客户端 handler。
        registerClientboundDescriptors(registrar);
        registrar.playToServer(C2SVoiceUploadPacket.TYPE, C2SVoiceUploadPacket.STREAM_CODEC,
                C2SVoiceUploadPacket::handle);
        // S2C 的真实 handler 绑定属于物理客户端：由 ClientPayloadSetup 上的
        // @Mod.EventBusSubscriber(Dist.CLIENT, bus = MOD) 在 FMLClientSetupEvent 中完成。
        // common 构造不引用任何客户端类，专用服不会加载 ClientPayloadSetup/LocalPlayer。
    }

    private static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        PacketTransport.tick();
        PlayerCallSignalService.tick(event.getServer());
        PlayerCallMediaRelay.tick(event.getServer());
        GroupVideoService.tick(event.getServer());
        GroupChatScheduler.tick(event.getServer());
        GroupReminderService.tick(event.getServer());
        GroupMediaService.tick(event.getServer());
        GroupItemService.tick(event.getServer());
        SpaceService.tick(event.getServer());
        PlayerVoiceMessageService.tick(event.getServer());
        PlayerVoiceService.tick(event.getServer());
        PlayerImageMessageService.tick(event.getServer());
        if (MaidModPresence.isLoaded()) MaidCommonRuntime.tick(event.getServer());
    }

    private static void registerServerboundPayloads(PayloadRegistrar registrar) {
        registrar.playToServer(com.huhutalk.network.GoalControlPayloads.Request.TYPE,
                com.huhutalk.network.GoalControlPayloads.Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player, com.huhutalk.network.GoalControlPayloads.handle(player, packet));
                    }
                }));
        registrar.playToServer(GroupVideoPayloads.Request.TYPE, GroupVideoPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupVideoService.handle(player, packet);
                    }
                }));
        registrar.playToServer(GroupVideoPayloads.FloorInput.TYPE, GroupVideoPayloads.FloorInput.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupVideoService.floorInput(player, packet);
                    }
                }));
        registrar.playToServer(GroupVideoPayloads.LocalTranscript.TYPE, GroupVideoPayloads.LocalTranscript.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupVideoService.localTranscript(player, packet.transcript());
                    }
                }));
        registrar.playToServer(GroupVideoPayloads.MaidFrame.TYPE, GroupVideoPayloads.MaidFrame.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupVideoService.maidFrame(player, packet);
                    }
                }));
        registrar.playToServer(GroupVideoPayloads.Selection.TYPE, GroupVideoPayloads.Selection.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupVideoService.handleSelection(player, packet);
                    }
                }));
        registrar.playToServer(SpaceLikeSettingsPayloads.Request.TYPE, SpaceLikeSettingsPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        SpaceService.handleSettings(player, packet);
                    }
                }));
        registrar.playToServer(SpaceInteractionTimingPayloads.Request.TYPE, SpaceInteractionTimingPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        SpaceService.handleSettings(player, packet);
                    }
                }));
        com.huhutalk.network.GroupDiagnosticPayloads.registerServer(registrar);
        com.huhutalk.network.GroupRepairPayloads.registerServer(registrar);
        com.huhutalk.network.GroupTracePayloads.registerServer(registrar);
        com.huhutalk.network.AutonomyPayloads.registerServer(registrar);
        com.huhutalk.network.GroupPlanPayloads.registerServer(registrar);
        registrar.playToServer(GroupBudgetPayloads.Request.TYPE, GroupBudgetPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player
                            && com.huhutalk.network.transport.PacketTransport.supports(player.connection.connection)) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player,
                                GroupBudgetService.handle(player, packet));
                    }
                }));
        registrar.playToServer(GroupBudgetPayloads.WorldRequest.TYPE, GroupBudgetPayloads.WorldRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player
                            && com.huhutalk.network.transport.PacketTransport.supports(player.connection.connection)) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player,
                                GroupBudgetService.handleWorld(player, packet));
                    }
                }));
        registrar.playToServer(GroupBudgetPayloads.Pair.TYPE, GroupBudgetPayloads.Pair.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player
                            && com.huhutalk.network.transport.PacketTransport.supports(player.connection.connection)) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player,
                                GroupBudgetService.handlePair(player, packet));
                    }
                }));
        registrar.playToServer(GroupBudgetPayloads.PacePair.TYPE, GroupBudgetPayloads.PacePair.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player
                            && com.huhutalk.network.transport.PacketTransport.supports(player.connection.connection)) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player,
                                GroupBudgetService.handlePacePair(player, packet.pair()));
                    }
                }));
        registrar.playToServer(GroupBudgetPayloads.RecommendedPair.TYPE, GroupBudgetPayloads.RecommendedPair.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player
                            && com.huhutalk.network.transport.PacketTransport.supports(player.connection.connection)) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player,
                                GroupBudgetService.handleRecommendedPair(player, packet.pair()));
                    }
                }));
        registrar.playToServer(SpaceParticipationPayloads.Request.TYPE, SpaceParticipationPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        SpaceService.handleSettings(player, packet);
                    }
                }));
        registrar.playToServer(SpaceRestorePayloads.Request.TYPE, SpaceRestorePayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        SpaceService.handleSettings(player, packet);
                    }
                }));
        registrar.playToServer(SpaceParticipationOutcomePayloads.Request.TYPE,
                SpaceParticipationOutcomePayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        SpaceService.handleParticipationOutcomes(player, packet);
                    }
                }));
        registrar.playToServer(SpaceLikersPayloads.Request.TYPE, SpaceLikersPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player, SpaceService.likers(player, packet));
                    }
                }));
        registrar.playToServer(C2SSpacePacket.TYPE, C2SSpacePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        SpaceService.handle(player, packet);
                    }
                }));
        registrar.playToServer(C2SSpacePacket.PrivacyPacket.TYPE, C2SSpacePacket.PrivacyPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        SpaceService.handle(player, packet.request());
                    }
                }));
        registrar.playToServer(C2SSpacePacket.ProfilePacket.TYPE, C2SSpacePacket.ProfilePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        SpaceService.handle(player, packet.request());
                    }
                }));
        registrar.playToServer(GroupItemPayloads.TransferRequest.TYPE, GroupItemPayloads.TransferRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupItemService.handle(player, packet);
                    }
                }));
        registrar.playToServer(ServerFeaturePayloads.FeatureQuery.TYPE, ServerFeaturePayloads.FeatureQuery.CODEC,
                (query, context) -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        AskAiMaidDirectoryPayloads.openSession(player, query.nonce());
                        ServerFeaturePayloads.offerVideoCamera(player, query.nonce());
                    }
                    context.reply(new ServerFeaturePayloads.FeatureReply(
                            query.nonce(), ServerFeaturePayloads.GROUP_IMAGE_VISION | ServerFeaturePayloads.GROUP_QUICK_SETUP
                                    | ServerFeaturePayloads.SOCIAL_SETTINGS | ServerFeaturePayloads.ASK_AI_MAID_DIRECTORY
                                    | ServerFeaturePayloads.GROUP_REMINDER | ServerFeaturePayloads.GROUP_SPACE_FORWARD
                                    | ServerFeaturePayloads.MAID_SPACE_FORWARD | ServerFeaturePayloads.MAID_FRAMED_SELFIE
                                    | ServerFeaturePayloads.MAID_VIDEO_CAMERA | ServerFeaturePayloads.GROUP_OUTING
                                    | ServerFeaturePayloads.GROUP_IDLE_ROSTER | ServerFeaturePayloads.CONVERSATION_WINDOWS_V1
                                    | ServerFeaturePayloads.MAID_TIMELINE_REPLY | ServerFeaturePayloads.GROUP_PAYMENT_DEEPSEEK
                                    | (MaidModPresence.isLoaded() ? ServerFeaturePayloads.MAID_VOICE_UPLOAD : 0)));
                });
        registrar.playToClient(com.huhutalk.network.S2CMaidFramedSelfiePacket.TYPE,
                com.huhutalk.network.S2CMaidFramedSelfiePacket.CODEC);
        registrar.playToServer(ServerFeaturePayloads.FramedSelfieReady.TYPE, ServerFeaturePayloads.FramedSelfieReady.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer owner) {
                        ServerFeaturePayloads.registerSelfieClient(owner);
                    }
                }));
        registrar.playToServer(ServerFeaturePayloads.ReminderReady.TYPE, ServerFeaturePayloads.ReminderReady.CODEC,
                (packet, context) -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupReminderService.registerClient(player);
                    }
                });
        com.huhutalk.network.GroupSpaceForwardPayloads.register(registrar);
        com.huhutalk.network.MaidSpaceForwardPayloads.register(registrar);
        AskAiMaidDirectoryPayloads.register(registrar);
        com.huhutalk.network.ConversationArchivePayloads.register(registrar);
        com.huhutalk.network.ConversationTimelinePayloads.register(registrar);
        registrar.playToClient(ServerFeaturePayloads.FeatureReply.TYPE, ServerFeaturePayloads.FeatureReply.CODEC);
        registrar.playToServer(ServerFeaturePayloads.VideoCameraReady.TYPE, ServerFeaturePayloads.VideoCameraReady.CODEC,
                (ready, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        ServerFeaturePayloads.acknowledgeVideoCamera(player, ready.nonce());
                    }
                }));
        GroupQuickSetupPayloads.register(registrar);
        SocialSettingsPayloads.register(registrar);
        registrar.playToServer(GroupMediaPayloads.VisionBegin.TYPE, GroupMediaPayloads.VisionBegin.CODEC,
                (begin, context) -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        com.huhutalk.core.social.GroupMediaService.handleVisionBegin(player, begin.packet());
                    }
                });
        registrar.playToServer(GroupMediaPayloads.Packet.TYPE, GroupMediaPayloads.Packet.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupMediaService.handle(player, packet);
                    }
                }));
        registrar.playToServer(GroupChatPayloads.Request.TYPE, GroupChatPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupChatService.handle(player, packet);
                    }
                }));
        registrar.playToServer(GroupChatPayloads.InboxRequest.TYPE, GroupChatPayloads.InboxRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupChatService.handle(player, packet.request());
                    }
                }));
        registrar.playToServer(GroupChatPayloads.SchedulingRequest.TYPE, GroupChatPayloads.SchedulingRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupChatService.handle(player, packet.request());
                    }
                }));
        registrar.playToServer(GroupChatPayloads.OptionsRequest.TYPE, GroupChatPayloads.OptionsRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupChatService.handle(player, packet.request());
                    }
                }));
        registrar.playToServer(GroupChatPayloads.NameRequest.TYPE, GroupChatPayloads.NameRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupChatService.handle(player, packet.request());
                    }
                }));
        registrar.playToServer(GroupChatPayloads.ReadThrough.TYPE, GroupChatPayloads.ReadThrough.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupChatService.markRead(player, packet.group(), packet.sequence());
                    }
                }));
        GroupChatService.registerSettings(registrar);
        GroupDialoguePaymentPayloads.register(registrar);
        registrar.playToClient(com.huhutalk.network.GroupOutingPayloads.Result.TYPE,
                com.huhutalk.network.GroupOutingPayloads.Result.CODEC);
        registrar.playToServer(com.huhutalk.network.GroupOutingPayloads.Request.TYPE,
                com.huhutalk.network.GroupOutingPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        context.reply(com.huhutalk.core.social.GroupChatService.outingControl(player, packet));
                    }
                }));
        registrar.playToServer(GroupAutonomyPayloads.CreateGreetingRequest.TYPE, GroupAutonomyPayloads.CreateGreetingRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        GroupChatService.handle(player, packet.request(), true);
                    }
                }));
        registrar.playToServer(C2SPlayerContactPacket.TYPE, C2SPlayerContactPacket.STREAM_CODEC,
                C2SPlayerContactPacket::handle);
        registrar.playToServer(C2SPlayerConversationListPacket.TYPE, C2SPlayerConversationListPacket.STREAM_CODEC,
                C2SPlayerConversationListPacket::handle);
        registrar.playToServer(C2SPlayerItemTransferPacket.TYPE, C2SPlayerItemTransferPacket.STREAM_CODEC,
                C2SPlayerItemTransferPacket::handle);
        registrar.playToServer(C2SPlayerImageMessagePacket.TYPE, C2SPlayerImageMessagePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        PlayerImageMessageService.handle(player, packet);
                    }
                }));
        registrar.playToServer(C2SPlayerVoiceMessagePacket.TYPE, C2SPlayerVoiceMessagePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        PlayerVoiceMessageService.handle(player, packet);
                    }
                }));
        registrar.playToServer(C2SPlayerCallPacket.TYPE, C2SPlayerCallPacket.STREAM_CODEC,
                C2SPlayerCallPacket::handle);
        registrar.playToServer(C2SPlayerCallMediaPacket.TYPE, C2SPlayerCallMediaPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                        PlayerCallMediaRelay.handle(player, packet);
                    }
                }));
        registrar.playToServer(C2SPlayerTextHistoryPacket.TYPE, C2SPlayerTextHistoryPacket.STREAM_CODEC,
                C2SPlayerTextHistoryPacket::handle);
        registrar.playToServer(C2SPlayerTextSendPacket.TYPE, C2SPlayerTextSendPacket.STREAM_CODEC,
                C2SPlayerTextSendPacket::handle);
        registrar.playToServer(C2SSyncWaypointsPacket.TYPE, C2SSyncWaypointsPacket.STREAM_CODEC, C2SSyncWaypointsPacket::handle);
        registrar.playToClient(AgentTaskSelfiePayloads.Request.TYPE, AgentTaskSelfiePayloads.Request.CODEC);
        registrar.playToServer(AgentTaskSelfiePayloads.Receipt.TYPE, AgentTaskSelfiePayloads.Receipt.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (MaidModPresence.isLoaded()
                            && context.player() instanceof net.minecraft.server.level.ServerPlayer owner) {
                        com.huhutalk.core.social.AgentTaskReports.receipt(owner, packet);
                    }
                }));
        if (MaidModPresence.isLoaded()) MaidCommonRuntime.registerPayloads(registrar);
    }

    /**
     * 共同端登记 15 个 S2C 描述。专用服也会执行这里，以便识别/拒绝错误方向的包；
     * 这里的代码不引用任何 {@code net.minecraft.client.*} 类。
     */
    private static void registerClientboundDescriptors(PayloadRegistrar registrar) {
        registrar.playToClient(com.huhutalk.network.AutonomyPayloads.Result.TYPE,
                com.huhutalk.network.AutonomyPayloads.Result.CODEC);
        registrar.playToClient(com.huhutalk.network.AutonomyPayloads.ResultV3.TYPE,
                com.huhutalk.network.AutonomyPayloads.ResultV3.CODEC);
        registrar.playToClient(com.huhutalk.network.S2CMaidOutingPacket.TYPE,
                com.huhutalk.network.S2CMaidOutingPacket.STREAM_CODEC);
        registrar.playToClient(com.huhutalk.network.GoalControlPayloads.Response.TYPE,
                com.huhutalk.network.GoalControlPayloads.Response.CODEC);
        registrar.playToClient(GroupVideoPayloads.VoiceMode.TYPE, GroupVideoPayloads.VoiceMode.CODEC);
        registrar.playToClient(GroupVideoPayloads.TrackedSpeech.TYPE, GroupVideoPayloads.TrackedSpeech.CODEC);
        registrar.playToClient(GroupVideoPayloads.TrackedCaption.TYPE, GroupVideoPayloads.TrackedCaption.CODEC);
        registrar.playToClient(GroupVideoPayloads.FloorState.TYPE, GroupVideoPayloads.FloorState.CODEC);
        registrar.playToClient(GroupVideoPayloads.Progress.TYPE, GroupVideoPayloads.Progress.CODEC);
        registrar.playToClient(GroupVideoPayloads.TranscriptReceipt.TYPE, GroupVideoPayloads.TranscriptReceipt.CODEC);
        registrar.playToClient(GroupVideoPayloads.VisibleLine.TYPE, GroupVideoPayloads.VisibleLine.CODEC);
        registrar.playToClient(GroupVideoPayloads.Snapshot.TYPE, GroupVideoPayloads.Snapshot.CODEC);
        registrar.playToClient(GroupVideoPayloads.MaidFrameResult.TYPE, GroupVideoPayloads.MaidFrameResult.CODEC);
        registrar.playToClient(SpaceLikeSettingsPayloads.Result.TYPE, SpaceLikeSettingsPayloads.Result.CODEC);
        registrar.playToClient(SpaceInteractionTimingPayloads.Result.TYPE, SpaceInteractionTimingPayloads.Result.CODEC);
        registrar.playToClient(com.huhutalk.network.GroupPlanPayloads.RhythmResult.TYPE,
                com.huhutalk.network.GroupPlanPayloads.RhythmResult.CODEC);
        registrar.playToClient(com.huhutalk.network.GroupPlanPayloads.PaceResult.TYPE,
                com.huhutalk.network.GroupPlanPayloads.PaceResult.CODEC);
        registrar.playToClient(com.huhutalk.network.GroupDiagnosticPayloads.Result.TYPE, com.huhutalk.network.GroupDiagnosticPayloads.Result.CODEC);
        registrar.playToClient(com.huhutalk.network.GroupRepairPayloads.Result.TYPE, com.huhutalk.network.GroupRepairPayloads.Result.CODEC);
        registrar.playToClient(com.huhutalk.network.GroupTracePayloads.Result.TYPE, com.huhutalk.network.GroupTracePayloads.Result.CODEC);
        registrar.playToClient(com.huhutalk.network.GroupTracePayloads.Candidates.TYPE, com.huhutalk.network.GroupTracePayloads.Candidates.CODEC);
        registrar.playToClient(GroupBudgetPayloads.Result.TYPE, GroupBudgetPayloads.Result.CODEC);
        registrar.playToClient(SpaceParticipationPayloads.Result.TYPE, SpaceParticipationPayloads.Result.CODEC);
        registrar.playToClient(SpaceLikersPayloads.Result.TYPE, SpaceLikersPayloads.Result.CODEC);
        registrar.playToClient(SpaceParticipationOutcomePayloads.Result.TYPE,
                SpaceParticipationOutcomePayloads.Result.CODEC);
        registrar.playToClient(S2CSpacePacket.TYPE, S2CSpacePacket.STREAM_CODEC);
        registrar.playToClient(MaidCallHistoryPayloads.Result.TYPE, MaidCallHistoryPayloads.Result.CODEC);
        registrar.playToClient(S2CVoiceCallPacket.TYPE, S2CVoiceCallPacket.STREAM_CODEC);
        registrar.playToClient(S2CVoiceSettingsPacket.TYPE, S2CVoiceSettingsPacket.STREAM_CODEC);
        registrar.playToClient(S2CVoiceMessagePacket.TYPE, S2CVoiceMessagePacket.STREAM_CODEC);
        registrar.playToClient(S2CPhoneVoiceMessagePacket.TYPE, S2CPhoneVoiceMessagePacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidCallInvitationPacket.TYPE, S2CMaidCallInvitationPacket.STREAM_CODEC);
        registrar.playToClient(S2CVoiceCallCuesPacket.TYPE, S2CVoiceCallCuesPacket.STREAM_CODEC);
        registrar.playToClient(S2CVideoCameraAnglesPacket.TYPE, S2CVideoCameraAnglesPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidVideoCameraFacingPacket.TYPE, S2CMaidVideoCameraFacingPacket.STREAM_CODEC);
        registrar.playToClient(GroupItemPayloads.TransferResult.TYPE, GroupItemPayloads.TransferResult.CODEC);
        registrar.playToClient(GroupMediaPayloads.Result.TYPE, GroupMediaPayloads.Result.CODEC);
        registrar.playToClient(GroupMediaPayloads.AvatarChanged.TYPE, GroupMediaPayloads.AvatarChanged.CODEC);
        registrar.playToClient(GroupMediaPayloads.Capture.TYPE, GroupMediaPayloads.Capture.CODEC);
        registrar.playToClient(GroupChatPayloads.Response.TYPE, GroupChatPayloads.Response.CODEC);
        registrar.playToClient(GroupChatPayloads.Reminder.TYPE, GroupChatPayloads.Reminder.CODEC);
        registrar.playToClient(GroupChatPayloads.ReadReceipt.TYPE, GroupChatPayloads.ReadReceipt.CODEC);
        registrar.playToClient(GroupChatPayloads.InboxResponse.TYPE, GroupChatPayloads.InboxResponse.CODEC);
        registrar.playToClient(GroupChatPayloads.OptionsUpdate.TYPE, GroupChatPayloads.OptionsUpdate.CODEC);
        registrar.playToClient(S2CPlayerContactPacket.TYPE, S2CPlayerContactPacket.STREAM_CODEC);
        registrar.playToClient(S2CPlayerConversationListPacket.TYPE, S2CPlayerConversationListPacket.STREAM_CODEC);
        registrar.playToClient(S2CPlayerItemTransferPacket.TYPE, S2CPlayerItemTransferPacket.STREAM_CODEC);
        registrar.playToClient(S2CPlayerImageMessagePacket.TYPE, S2CPlayerImageMessagePacket.STREAM_CODEC);
        registrar.playToClient(S2CPlayerVoiceMessagePacket.TYPE, S2CPlayerVoiceMessagePacket.STREAM_CODEC);
        registrar.playToClient(S2CPlayerCallPacket.TYPE, S2CPlayerCallPacket.STREAM_CODEC);
        registrar.playToClient(S2CPlayerCallMediaPacket.TYPE, S2CPlayerCallMediaPacket.STREAM_CODEC);
        registrar.playToClient(S2CPlayerTextPacket.TYPE, S2CPlayerTextPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidChatSentPacket.TYPE, S2CMaidChatSentPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidChatResponsePacket.TYPE, S2CMaidChatResponsePacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidChatErrorPacket.TYPE, S2CMaidChatErrorPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidChatInfoPacket.TYPE, S2CMaidChatInfoPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidDeliveredPacket.TYPE, S2CMaidDeliveredPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidItemTransferPacket.TYPE, S2CMaidItemTransferPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidItemClaimResultPacket.TYPE, S2CMaidItemClaimResultPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidItemsSendResultPacket.TYPE, S2CMaidItemsSendResultPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidListPacket.TYPE, S2CMaidListPacket.STREAM_CODEC);
        registrar.playToClient(S2CMaidStatusPacket.TYPE, S2CMaidStatusPacket.STREAM_CODEC);
        registrar.playToClient(S2CSosBindPacket.TYPE, S2CSosBindPacket.STREAM_CODEC);
        registrar.playToClient(S2CSosTaskListPacket.TYPE, S2CSosTaskListPacket.STREAM_CODEC);
        registrar.playToClient(S2CPhoneChatSourcePacket.TYPE, S2CPhoneChatSourcePacket.STREAM_CODEC);
        registrar.playToClient(S2CVisionSitesPacket.TYPE, S2CVisionSitesPacket.STREAM_CODEC);
        registrar.playToClient(S2CArchiveHistoryPacket.TYPE, S2CArchiveHistoryPacket.STREAM_CODEC);
        registrar.playToClient(S2CArchiveAssetPacket.TYPE, S2CArchiveAssetPacket.STREAM_CODEC);
    }
}
