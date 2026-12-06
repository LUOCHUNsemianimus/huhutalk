package com.huhutalk.core.agent;

import com.huhutalk.HuhuTalk;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.S2CMaidOutingPacket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.network.PacketDistributor;

final class AgentPrivateSupply {
    static final int MAX_ITEMS = 8;
    private static final long STALL_TICKS = 20L * 10;

    enum Phase { CHECKING, REQUESTED, RECEIVED }

    record Request(int minimum, int lastStock, long since, Phase phase) {
        Request afterPause(long ticks) {
            return new Request(minimum, lastStock, since + ticks, phase);
        }

        Request observe(int stock, long now) {
            if (stock >= minimum) return new Request(minimum, stock, since, Phase.RECEIVED);
            if (phase == Phase.CHECKING && stock > lastStock) return new Request(minimum, stock, now, phase);
            return this;
        }

        boolean stalled(long now) {
            return now - since >= STALL_TICKS;
        }

        CompoundTag save() {
            var tag = new CompoundTag();
            tag.putInt("minimum", minimum);
            tag.putInt("stock", lastStock);
            tag.putLong("since", since);
            tag.putInt("phase", phase.ordinal());
            return tag;
        }

        static Request load(CompoundTag tag) {
            int minimum = tag.getInt("minimum");
            int stock = tag.getInt("stock");
            int phase = tag.getInt("phase");
            if (minimum < 1 || minimum > 64 || stock < 0 || phase < 0 || phase >= Phase.values().length) return null;
            return new Request(minimum, stock, tag.getLong("since"), Phase.values()[phase]);
        }
    }

    private AgentPrivateSupply() {}

    static boolean request(AgentGoalService.BackgroundContext ctx, String itemId, int minimum) {
        var item = item(itemId);
        if (item == null || minimum < 1 || minimum > 64 || !candidate(item)
                || !BuiltInRegistries.ITEM.getKey(item).toString().equals(itemId)
                || ctx.goal().contract().requirements().stream().anyMatch(req -> itemId.equals(req.itemId()))) return false;
        var data = AgentGoalSavedData.get(ctx.level().getServer());
        var requests = data.privateSupplies(ctx.goal());
        var previous = requests.get(itemId);
        if (previous != null) return previous.phase() != Phase.RECEIVED;
        if (requests.size() >= MAX_ITEMS || requests.values().stream().anyMatch(r -> r.phase() != Phase.RECEIVED))
            return false;
        int stock = stock(ctx, itemId, item);
        if (stock >= minimum || ownerStock(ctx, item, minimum - stock) < minimum - stock) return false;
        data.putPrivateSupply(ctx.goal(), itemId, new Request(minimum, stock, ctx.now(), Phase.CHECKING));
        return true;
    }

    static boolean waiting(AgentGoalService.BackgroundContext ctx) {
        var server = ctx.level().getServer();
        var data = AgentGoalSavedData.get(server);
        for (var entry : data.privateSupplies(ctx.goal()).entrySet()) {
            var request = entry.getValue();
            if (request.phase() == Phase.RECEIVED) continue;
            String itemId = entry.getKey();
            var item = item(itemId);
            if (item == null) {
                data.putPrivateSupply(ctx.goal(), itemId, null);
                return false;
            }
            int stock = stock(ctx, itemId, item);
            var observed = request.observe(stock, ctx.now());
            if (observed != request) data.putPrivateSupply(ctx.goal(), itemId, observed);
            if (observed.phase() == Phase.RECEIVED) return false;
            if (observed.phase() == Phase.REQUESTED || !observed.stalled(ctx.now())) return true;
            int missing = request.minimum() - stock;
            if (ownerStock(ctx, item, missing) < missing) {
                data.putPrivateSupply(ctx.goal(), itemId, null);
                return false;
            }
            var id = UUID.nameUUIDFromBytes((ctx.goal().id() + "/supply/" + itemId).getBytes(StandardCharsets.UTF_8));
            String configured = MaidSocialModel.chatLanguage(ctx.maid());
            String language = configured == null ? "" : configured.toLowerCase(Locale.ROOT);
            String body = language.startsWith("zh") || language.contains("chinese") || language.contains("中文")
                    ? "任务缺少 " + missing + " × " + itemId + "。可以放进我的背包，或用手机发给我。"
                    : "I need " + missing + " × " + itemId + " for this task. You can put it in my backpack or send it by phone.";
            try {
                if (ArchiveService.recordMaidLifeMessage(server, ctx.owner(), ctx.maid(), ctx.goal().stableId(), id, body)) {
                    PacketDistributor.sendToPlayer(ctx.owner(), new S2CMaidOutingPacket(ctx.goal().stableId(), id, body));
                }
                data.putPrivateSupply(ctx.goal(), itemId, new Request(request.minimum(), stock, ctx.now(), Phase.REQUESTED));
            } catch (ArchiveException failure) {
                HuhuTalk.LOGGER.warn("Could not record private task supply request for {}", ctx.goal().id(), failure);
                data.putPrivateSupply(ctx.goal(), itemId, new Request(request.minimum(), stock, ctx.now(), Phase.CHECKING));
            }
            return true;
        }
        return false;
    }

    private static Item item(String itemId) {
        if (itemId == null) return null;
        var key = ResourceLocation.tryParse(itemId);
        return key == null ? null : BuiltInRegistries.ITEM.getOptional(key).orElse(null);
    }

    private static boolean candidate(Item item) {
        var stack = new ItemStack(item);
        return !stack.isEmpty() && !stack.is(ItemTags.LOGS) && !stack.is(ItemTags.PLANKS)
                && !stack.is(Items.STICK) && !stack.is(Items.DIRT) && !stack.is(Items.COBBLESTONE);
    }

    private static int stock(AgentGoalService.BackgroundContext ctx, String itemId, Item item) {
        return AgentGoalDelivery.count(ctx.maid(), itemId)
                + AgentGoalDelivery.count(ctx.maid().getHandsInvWrapper(), stack -> stack.is(item));
    }

    private static int ownerStock(AgentGoalService.BackgroundContext ctx, Item item, int target) {
        var inventory = ctx.owner().getInventory();
        int count = 0;
        for (int slot = 0; slot < inventory.getContainerSize() && count < target; slot++) {
            var stack = inventory.getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }
}
