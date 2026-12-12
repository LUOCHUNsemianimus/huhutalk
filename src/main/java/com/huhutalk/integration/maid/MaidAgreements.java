package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.social.MaidAgreementDecision.Terms;
import com.huhutalk.core.social.MaidAgreementNotice;
import com.huhutalk.core.social.MaidAgreementStore;
import com.huhutalk.core.social.MaidAgreementStore.Agreement;
import com.huhutalk.core.social.MaidAgreementStore.Metric;
import com.huhutalk.core.social.MaidLifeFacts;
import com.huhutalk.core.social.SocialPersona;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.network.S2CMaidOutingPacket;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import com.huhutalk.network.transport.PacketDistributor;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

public final class MaidAgreements {
    private final MaidAgreementNotice notices = new MaidAgreementNotice();
    private static final Gson GSON = new Gson();
    private MaidAgreementStore journal;

    private MaidAgreementStore journal(MinecraftServer server) throws IOException {
        if (journal == null) journal = new MaidAgreementStore(server.getWorldPath(LevelResource.ROOT));
        return journal;
    }

    public Agreement draft(ServerPlayer owner, EntityMaid maid, ArchiveTurnContext turn) throws IOException {
        var entry = journal(owner.getServer()).current(owner.getUUID(), maid.getUUID(), turn.maidStableId());
        return entry != null && !entry.confirmed() && !entry.designatedBy().turn().equals(turn.turnId())
                && entry.binding().equals(MaidAgreementBinding.current(owner, maid)) ? entry : null;
    }

    public String confirm(ServerPlayer owner, EntityMaid maid, ArchiveTurnContext turn,
                          Agreement expected, Terms terms) throws IOException {
        if (!expected.equals(draft(owner, maid, turn))) return "The verified draft changed. No agreement was saved.";
        return record(owner, maid, turn, true, expected.metric(), expected.item(), expected.goal(),
                terms.threshold(), terms.commitment());
    }

    public String record(ServerPlayer owner, EntityMaid maid, ArchiveTurnContext turn, boolean confirm,
                         Metric metric, String item, String goal, int threshold, String commitment) throws IOException {
        var server = owner.getServer();
        if (!owner.getUUID().equals(turn.ownerUuid()) || !maid.isOwnedBy(owner)) return "Private turn unavailable.";
        var store = journal(server);
        var previous = store.current(owner.getUUID(), maid.getUUID(), turn.maidStableId());
        boolean reuse = confirm && previous != null && !previous.confirmed();
        if (!confirm && metric != Metric.BOUND_ITEM_COUNT) return "Designation requires verified storage.";
        if (reuse && previous.metric() == metric) {
            if (item.isEmpty()) item = previous.item();
            if (goal.isEmpty()) goal = previous.goal();
        }
        var id = ResourceLocation.tryParse(item);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id) || BuiltInRegistries.ITEM.get(id) == Items.AIR) {
            return "A registered item is required.";
        }
        var binding = metric == Metric.BOUND_ITEM_COUNT ? MaidAgreementBinding.current(owner, maid) : null;
        var reading = MaidAgreementBinding.read(owner, maid, binding, BuiltInRegistries.ITEM.get(id));
        if (metric == Metric.BOUND_ITEM_COUNT && (reading == null || (reuse && !binding.equals(previous.binding())))) {
            return "The equipped storage could not be verified. No agreement was saved.";
        }
        if (goal.isEmpty()) goal = id.toString();
        var source = new MaidAgreementStore.Source(turn.originWorldId(), turn.turnId(), turn.playerMessageId());
        long tick = server.overworld().getGameTime();
        Agreement saved;
        if (confirm) {
            if (reading != null && threshold == 0) threshold = reading.capacity();
            if (reading != null && threshold > reading.capacity()) return "The target exceeds storage capacity.";
            saved = store.confirm(owner.getUUID(), maid.getUUID(), turn.maidStableId(), source, metric, binding,
                    id.toString(), goal, threshold, commitment, reading == null ? 0 : reading.count(), tick);
        } else {
            saved = store.designate(owner.getUUID(), maid.getUUID(), turn.maidStableId(), source, binding, id.toString(), goal);
        }
        return saved == null ? "An outstanding agreement or a threshold limit prevented saving."
                : "Agreement saved. " + GSON.toJson(facts(saved, count(owner, maid, saved), tick));
    }

    public String context(ServerPlayer owner, EntityMaid maid, String maidId) throws IOException {
        var server = owner.getServer();
        var store = journal(server);
        var entry = store.current(owner.getUUID(), maid.getUUID(), maidId);
        if (entry == null) {
            var binding = MaidAgreementBinding.current(owner, maid);
            return "No verified agreement is recorded. Current equipped storage: " + (binding == null ? "unknown."
                    : binding.dimension() + " " + net.minecraft.core.BlockPos.of(binding.position()).toShortString());
        }
        long tick = server.overworld().getGameTime();
        var value = count(owner, maid, entry);
        if (entry.confirmed() && value != null) store.sample(entry, value, tick);
        return "Use these owner-only facts for progress questions. An unknown reading does not establish progress. "
                + GSON.toJson(facts(entry, value, tick));
    }

    public void work(MinecraftServer server, UUID owner, UUID maid, String maidId, String reference,
                     List<MaidLifeFacts.ItemCount> outputs) throws IOException {
        journal(server).recordWork(owner, maid, maidId, reference, outputs, server.overworld().getGameTime());
    }

    public boolean consider(ServerPlayer owner, net.minecraft.world.entity.Entity entity, SocialPolicyStore.Scope scope,
                            SocialPolicyStore policy, Executor receipts, BooleanSupplier worldActive,
                            BooleanSupplier privateReady) throws IOException {
        if (!(entity instanceof EntityMaid maid)) return false;
        if (notices.busy(maid.getUUID())) return true;
        var server = owner.getServer();
        var store = journal(server);
        var entry = store.current(owner.getUUID(), maid.getUUID(), scope.maidId());
        if (entry == null || !entry.confirmed()) return false;
        var value = count(owner, maid, entry);
        if (value == null) return false;
        long tick = server.overworld().getGameTime();
        var sampled = store.sample(entry, value, tick);
        var milestone = sampled.milestone(value);
        if (milestone == null || !policy.effective(scope).privateChat() || !privateReady.getAsBoolean()) return false;
        var selected = MaidSocialModel.directDecision(maid);
        if (selected.isEmpty()) return false;
        var setting = MaidSocialModel.roleTemplate(maid).filter(template -> template.length() <= 32_767);
        String language = MaidSocialModel.chatLanguage(maid);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("milestone", milestone.name());
        data.put("language", language);
        data.put("agreement", facts(sampled, value, tick));
        setting.ifPresent(template -> {
            data.put("character_setting", template);
            policy.persona(scope, SocialPersona.fingerprint(template)).ifPresent(persona -> data.put("personality", persona));
        });
        notices.consider(policy, scope, maid.getUUID(), sampled.id(), milestone, GSON.toJson(data),
                selected.get().model(), receipts, System::currentTimeMillis, worldActive, () -> {
                    if (!privateReady.getAsBoolean() || !selected.equals(MaidSocialModel.directDecision(maid))
                            || !language.equals(MaidSocialModel.chatLanguage(maid))
                            || !setting.equals(MaidSocialModel.roleTemplate(maid).filter(template -> template.length() <= 32_767))) {
                        return false;
                    }
                    var active = store.current(owner.getUUID(), maid.getUUID(), scope.maidId());
                    return active != null && active.confirmed() && sampled.id().equals(active.id())
                            && Objects.equals(value, count(owner, maid, active)) && active.milestone(value) == milestone;
                }, (id, body) -> {
                    String text = wireText(body);
                    if (!MaidSocialModel.archiveLifeMessage(owner, maid, scope.maidId(), id, text)) return false;
                    PacketDistributor.sendToPlayer(owner, new S2CMaidOutingPacket(scope.maidId(), id, text));
                    return true;
                });
        return notices.busy(maid.getUUID());
    }

    static String wireText(String body) {
        final int limit = 280;
        if (body.length() <= limit) return body;
        int end = Character.isSurrogatePair(body.charAt(limit - 1), body.charAt(limit)) ? limit - 1 : limit;
        return body.substring(0, end);
    }

    private static Long count(ServerPlayer owner, EntityMaid maid, Agreement entry) {
        if (entry.metric() == Metric.VERIFIED_WORK_OUTPUT) return entry.count();
        var id = ResourceLocation.tryParse(entry.item());
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) return null;
        var reading = MaidAgreementBinding.read(owner, maid, entry.binding(), BuiltInRegistries.ITEM.get(id));
        return reading == null ? null : (long) reading.count();
    }

    private static Map<String, Object> facts(Agreement entry, Long value, long tick) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("item", entry.item());
        result.put("goal", entry.goal());
        result.put("metric", entry.metric());
        if (!entry.confirmed()) {
            result.put("status", "DESIGNATED");
            result.put("binding_verified", value != null);
        } else {
            result.put("status", value == null ? "UNKNOWN" : value >= entry.threshold() ? "COMPLETE" : "IN_PROGRESS");
            result.put("threshold", entry.threshold());
            result.put("commitment", entry.commitment());
            if (value != null) {
                result.put("count", value);
                result.put("remaining", Math.max(0, entry.threshold() - value));
                result.put("evidence_game_tick", entry.metric() == Metric.BOUND_ITEM_COUNT ? tick : entry.observedAt());
            }
        }
        return result;
    }
}
