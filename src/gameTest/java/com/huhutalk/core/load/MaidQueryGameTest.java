package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.agent.ProbeOwner;
import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.core.chat.PhoneChatSourceController;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.rescue.RescueMaidPicker;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.C2SPhoneTypingDonePacket;
import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.S2CMaidListPacket;
import com.huhutalk.network.S2CSosBindPacket;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class MaidQueryGameTest {
    private static volatile Object sink;

    @GameTest(template = "workflow_empty", batch = "huhutalk_query", timeoutTicks = 600)
    public static void queryPaths(GameTestHelper h) {
        var level = h.getLevel();
        var server = level.getServer();
        var at = h.absolutePos(BlockPos.ZERO).above(2);
        var book = MaidContactBook.get(server);
        var stands = new ArrayList<ArmorStand>();
        var maids = new ArrayList<EntityMaid>();
        String offline = UUID.randomUUID().toString();
        try (var connection = ProbeOwner.connect(level, at)) {
            var owner = connection.player();
            var other = UUID.randomUUID();
            for (int i = 0; i < 512; i++) {
                var stand = new ArmorStand(level, at.getX(), at.getY(), at.getZ());
                h.assertTrue(level.addFreshEntity(stand), "stand spawn");
                stands.add(stand);
            }
            for (int i = 0; i < 8; i++) {
                var m = new EntityMaid(level);
                m.setPos(at.getX()+0.5, at.getY(), at.getZ()+0.5);
                m.setTame(true, true);
                m.setOwnerUUID(i < 6 ? owner.getUUID() : other);
                if (i != 5) m.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                String key = MaidStableIdHelper.getOrCreateStableId(m);
                h.assertTrue(level.addFreshEntity(m), "maid spawn");
                maids.add(m);
                book.markOnline(key, "maid"+i, level.dimension().location().toString(), level.getGameTime(),
                        m.getOwnerUUID().toString());
                h.assertTrue(MaidChatHandler.findMaidByStableId(server, key) == m, "new join");
            }
            book.markOnline(offline, "offline", level.dimension().location().toString(), level.getGameTime(),
                    owner.getUUID().toString());
            book.markOffline(offline, level.getGameTime());
            var replies = new ArrayList<Object>();
            var ctx = (IPayloadContext) Proxy.newProxyInstance(IPayloadContext.class.getClassLoader(),
                    new Class<?>[]{IPayloadContext.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "player" -> owner;
                        case "enqueueWork" -> {
                            ((Runnable) args[0]).run();
                            yield CompletableFuture.completedFuture(null);
                        }
                        case "reply" -> { replies.add(args[0]); yield null; }
                        default -> throw new AssertionError(method);
                    });
            var request = new C2SRequestMaidListPacket();
            Supplier<Object> contacts = () -> {
                replies.clear();
                C2SRequestMaidListPacket.handle(request, ctx);
                return replies.getFirst();
            };
            var target = maids.get(4);
            String id = MaidStableIdHelper.getOrCreateStableId(target);
            var packet = (S2CMaidListPacket) contacts.get();
            h.assertTrue(replies.size() == 2 && replies.get(1) instanceof S2CSosBindPacket, "SOS reply");
            h.assertTrue(packet.maids().size() == 7 && packet.maids().stream().anyMatch(e ->
                    offline.equals(e.stableId()) && e.modelId().isEmpty())
                    && packet.maids().stream().anyMatch(e -> id.equals(e.stableId())
                    && target.getModelId().equals(e.modelId())
                    && target.getFavorabilityManager().getLevel() == e.favorabilityLevel()), "contact metadata");
            PhoneChatSourceController.open(target);
            h.assertTrue(PhoneChatSourceController.isOpen(target.getUUID()), "typing open");
            C2SPhoneTypingDonePacket.handle(new C2SPhoneTypingDonePacket(id), ctx);
            h.assertTrue(!PhoneChatSourceController.isOpen(target.getUUID()), "typing close");
            h.assertTrue(MaidGroupChatMembers.owned(owner).size() == 6, "owner selection");
            h.assertTrue(RescueMaidPicker.reachableMaids(server, owner).size() == 5, "rescue eligibility");
            h.assertTrue(MaidChatHandler.findMaidByStableId(server, offline) == null, "offline");
            for (int count : new int[]{512, 0}) {
                if (count == 0) stands.forEach(ArmorStand::discard);
                measure(count, "hit", () -> MaidChatHandler.findMaidByStableId(server, id));
                measure(count, "miss", () -> MaidChatHandler.findMaidByStableId(server, offline));
                measure(count, "list", contacts);
                measure(count, "group", () -> MaidGroupChatMembers.owned(owner));
                measure(count, "rescue", () -> RescueMaidPicker.reachableMaids(server, owner));
            }
            var duplicate = maids.getLast();
            String original = MaidStableIdHelper.getOrCreateStableId(duplicate);
            ((StableIdProvider) duplicate).setStableId(id);
            target.setHealth(0);
            h.assertTrue(MaidChatHandler.findMaidByStableId(server, id) == duplicate, "skip dead duplicate");
            ((StableIdProvider) duplicate).setStableId(original);
            h.assertTrue(MaidChatHandler.findMaidByStableId(server, id) == null, "dead maid returned");
            duplicate.discard();
            h.assertTrue(MaidChatHandler.findMaidByStableId(server, original) == null, "stale instance");
        } finally {
            sink = null;
            book.remove(offline);
            for (var m : maids) {
                book.remove(MaidStableIdHelper.getOrCreateStableId(m));
                m.discard();
            }
            for (var stand : stands) if (!stand.isRemoved()) stand.discard();
        }
        h.succeed();
    }

    private static void measure(int count, String op, Supplier<Object> run) {
        long[] samples = new long[41];
        for (int batch = -20; batch < samples.length; batch++) {
            long start = System.nanoTime();
            for (int j = 0; j < 64; j++) sink = run.get();
            if (batch >= 0) samples[batch] = (System.nanoTime() - start) / 64;
        }
        Arrays.sort(samples);
        LogUtils.getLogger().info("HT_QUERY stands={} op={} medianNs={} p95Ns={}", count, op, samples[20], samples[38]);
    }
}
