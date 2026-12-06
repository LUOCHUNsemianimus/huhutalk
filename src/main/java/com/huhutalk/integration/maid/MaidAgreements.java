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
import com.huhutalk.core.social.OutingService.Why;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.core.social.SocialPersona;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.network.S2CMaidOutingPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

public final class MaidAgreements {
    private static final Gson GSON = new Gson();
    private final MaidAgreementNotice notices = new MaidAgreementNotice();
    private MaidAgreementStore store;

    private MaidAgreementStore store(MinecraftServer server) throws IOException {
        if (store == null) store = new MaidAgreementStore(server.getWorldPath(LevelResource.ROOT));
        return store;
    }

    public Agreement activeDraft(ServerPlayer owner, EntityMaid maid, ArchiveTurnContext turn) throws IOException {
        var current = store(owner.getServer()).current(owner.getUUID(), maid.getUUID(), turn.maidStableId());
        if (current == null || current.confirmed() || current.designatedBy().turn().equals(turn.turnId())
                || !Objects.equals(current.binding(), MaidAgreementBinding.current(owner, maid))) return null;
        return current;
    }

    public String confirmDraft(ServerPlayer owner, EntityMaid maid, ArchiveTurnContext turn,
                               Agreement expected, Terms terms) throws IOException {
        if (!expected.equals(activeDraft(owner, maid, turn))) {
            return "No agreement saved. The designated draft or its verified storage changed.";
        }
        return record(owner, maid, turn, true, expected.metric(), expected.item(), expected.goal(),
                terms.threshold(), terms.commitment());
    }

    public String record(ServerPlayer owner, EntityMaid maid, ArchiveTurnContext turn, boolean confirm,
                         Metric metric, String item, String goal, int threshold, String commitment) throws IOException {
        MinecraftServer server = owner.getServer();
        if (!owner.getUUID().equals(turn.ownerUuid()) || !maid.isOwnedBy(owner)) return "This private turn is unavailable.";
        var journal = store(server);
        var previous = journal.current(owner.getUUID(), maid.getUUID(), turn.maidStableId());
        boolean reuseDraft = confirm && previous != null && !previous.confirmed();
        if (metric == null) metric = Metric.BOUND_ITEM_COUNT;
        if (!confirm && metric != Metric.BOUND_ITEM_COUNT) return "No agreement saved. Designation requires storage.";
        if (reuseDraft && metric == previous.metric()) {
            if (item.isEmpty()) item = previous.item();
            if (goal.isEmpty()) goal = previous.goal();
        }
        var itemId = ResourceLocation.tryParse(item);
        if (itemId == null || !BuiltInRegistries.ITEM.containsKey(itemId)
                || BuiltInRegistries.ITEM.get(itemId) == Items.AIR) {
            return "No agreement saved. A registered item is required.";
        }
        item = itemId.toString();
        if (goal.isEmpty()) goal = item;
        var binding = metric == Metric.BOUND_ITEM_COUNT ? MaidAgreementBinding.current(owner, maid) : null;
        var reading = binding == null ? null : MaidAgreementBinding.read(owner, maid, binding, BuiltInRegistries.ITEM.get(itemId));
        if (metric == Metric.BOUND_ITEM_COUNT && (reading == null
                || (reuseDraft && !Objects.equals(previous.binding(), binding)))) {
            return "No agreement saved. The designated storage is unknown; verify the current equipped wireless binding.";
        }
        var source = new MaidAgreementStore.Source(turn.originWorldId(), turn.turnId(), turn.playerMessageId());
        long tick = server.overworld().getGameTime();
        Agreement saved;
        if (confirm) {
            if (reading != null && threshold == 0) threshold = reading.capacity();
            if (reading != null && threshold > reading.capacity()) return "No agreement saved. Target exceeds capacity.";
            saved = journal.confirm(owner.getUUID(), maid.getUUID(), turn.maidStableId(), source, metric, binding,
                    item, goal, threshold, commitment, reading == null ? 0 : reading.count(), tick);
        } else {
            saved = journal.designate(owner.getUUID(), maid.getUUID(), turn.maidStableId(), source, binding, item, goal);
        }
        if (saved == null) return "No agreement saved. An outstanding agreement or a threshold limit prevents this change.";
        return "Agreement saved. " + GSON.toJson(facts(saved, count(owner, maid, saved), tick));
    }

    public String privateContext(ServerPlayer owner, EntityMaid maid, String stableId) throws IOException {
        MinecraftServer server = owner.getServer();
        var journal = store(server);
        var agreement = journal.current(owner.getUUID(), maid.getUUID(), stableId);
        if (agreement == null) {
            var current = MaidAgreementBinding.current(owner, maid);
            String target = current == null ? "unknown" : current.dimension() + " " + BlockPos.of(current.position()).toShortString();
            return "Private agreement status: none recorded. Old chat messages are not verified agreements. "
                    + "Currently verified equipped storage target: " + target + ".";
        }
        long tick = server.overworld().getGameTime();
        Long value = count(owner, maid, agreement);
        if (value != null && agreement.confirmed()) journal.sample(agreement, value, tick);
        return "Owner-only agreement data. For progress questions use this data even if the owner does not name "
                + "the goal. An unknown reading means no verified count or completion. Never infer progress from "
                + "chat history or make up numbers. " + GSON.toJson(facts(agreement, value, tick));
    }

    public void recordWork(MinecraftServer server, UUID owner, UUID maid, String stableId, String event,
                           List<MaidLifeFacts.ItemCount> outputs) {
        try {
            store(server).recordWork(owner, maid, stableId, event, outputs, server.overworld().getGameTime());
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not record agreement work evidence for maid {}", stableId, failure);
        }
    }

    public boolean consider(ServerPlayer owner, Entity entity, String maidId, SocialPolicyStore policy,
                            LongSupplier clock, UnaryOperator<Optional<SocialModel>> trace, BooleanSupplier worldActive,
                            BooleanSupplier currentMaid) {
        if (!(entity instanceof EntityMaid maid)) return false;
        if (notices.busy(maid.getUUID())) return true;
        MinecraftServer server = owner.getServer();
        var scope = new SocialPolicyStore.Scope(owner.getUUID(), maidId);
        try {
            var journal = store(server);
            var agreement = journal.current(owner.getUUID(), maid.getUUID(), maidId);
            if (agreement == null || !agreement.confirmed()) return false;
            Long value = count(owner, maid, agreement);
            if (value == null) return false;
            long tick = server.overworld().getGameTime();
            var sampled = journal.sample(agreement, value, tick);
            var milestone = sampled.milestone(value);
            if (milestone == null || !policy.effective(scope).privateChat() || !ready(owner, maid, maidId)) return false;
            var selected = MaidSocialModel.directDecision(maid);
            var model = trace.apply(selected.map(MaidSocialModel.DirectDecision::model));
            if (model.isEmpty()) return false;
            var setting = progressRoleTemplate(maid);
            String language = MaidSocialModel.chatLanguage(maid);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("milestone", milestone.name());
            data.put("language", language);
            data.put("agreement", facts(sampled, value, tick));
            setting.ifPresent(template -> {
                data.put("character_setting", template);
                policy.persona(scope, SocialPersona.fingerprint(template))
                        .ifPresent(persona -> data.put("personality", persona));
            });
            String input = GSON.toJson(data);
            notices.consider(policy, scope, maid.getUUID(), sampled.id(), milestone, input,
                    model.get(), server, clock, worldActive, () -> {
                        if (!currentMaid.getAsBoolean() || server.getPlayerList().getPlayer(owner.getUUID()) != owner
                                || !maid.isOwnedBy(owner) || !ready(owner, maid, maidId) || !setting.equals(progressRoleTemplate(maid))
                                || !language.equals(MaidSocialModel.chatLanguage(maid))) return false;
                        var current = journal.current(owner.getUUID(), maid.getUUID(), maidId);
                        var currentSource = MaidSocialModel.directDecision(maid);
                        return current != null && current.confirmed() && sampled.id().equals(current.id())
                                && currentSource.filter(source -> selected.filter(original ->
                                        original.provider().equals(source.provider())
                                                && original.modelName().equals(source.modelName())).isPresent()).isPresent()
                                && Objects.equals(value, count(owner, maid, current))
                                && current.milestone(value) == milestone;
                    }, (id, body) -> {
                        if (!MaidSocialModel.archiveLifeMessage(owner, maid, maidId, id, body)) return false;
                        PacketDistributor.sendToPlayer(owner, new S2CMaidOutingPacket(maidId, id, body));
                        return true;
                    });
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not advance private agreement for maid {}", maidId);
        }
        return notices.busy(maid.getUUID());
    }

    private static Optional<String> progressRoleTemplate(EntityMaid maid) {
        return MaidSocialModel.roleTemplate(maid).filter(template -> template.length() <= 32_767);
    }

    private static boolean ready(ServerPlayer owner, EntityMaid maid, String maidId) {
        return NetworkRegistry.hasChannel(owner.connection, S2CMaidOutingPacket.TYPE.id())
                && MaidSocialModel.phoneGate(owner, maid, maidId) == Why.CHOSEN;
    }

    private static Long count(ServerPlayer owner, EntityMaid maid, Agreement agreement) {
        if (agreement.metric() == Metric.VERIFIED_WORK_OUTPUT) return agreement.count();
        var id = ResourceLocation.tryParse(agreement.item());
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) return null;
        var reading = MaidAgreementBinding.read(owner, maid, agreement.binding(), BuiltInRegistries.ITEM.get(id));
        return reading == null ? null : (long) reading.count();
    }

    private static Map<String, Object> facts(Agreement agreement, Long count, long tick) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("item", agreement.item());
        facts.put("metric", agreement.metric().name());
        facts.put("goal", agreement.goal());
        if (!agreement.confirmed()) {
            facts.put("status", "DESIGNATED");
            facts.put("binding_verified", count != null);
        } else {
            facts.put("status", count == null ? "UNKNOWN" : count >= agreement.threshold() ? "COMPLETE" : "IN_PROGRESS");
            facts.put("threshold", agreement.threshold());
            facts.put("commitment", agreement.commitment());
            if (count != null) {
                facts.put("count", count);
                facts.put("remaining", Math.max(0, agreement.threshold() - count));
                facts.put("evidence_game_tick", agreement.metric() == Metric.BOUND_ITEM_COUNT ? tick : agreement.observedAt());
            }
        }
        return facts;
    }
}
