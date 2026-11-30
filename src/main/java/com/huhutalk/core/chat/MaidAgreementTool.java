package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.social.MaidAgreementDecision.Terms;
import com.huhutalk.core.social.MaidAgreementStore.Metric;
import com.huhutalk.core.space.SpaceService;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.io.IOException;
import java.util.Locale;

public final class MaidAgreementTool implements ITool<MaidAgreementTool.Request> {
    public record Request(String action, String evidence, String metric, String item, String goal,
                          int threshold, String commitment) {}

    private static final Codec<Request> CODEC = RecordCodecBuilder.create(builder -> builder.group(
            Codec.STRING.fieldOf("action").forGetter(Request::action),
            Codec.STRING.optionalFieldOf("evidence", "").forGetter(Request::evidence),
            Codec.STRING.optionalFieldOf("metric", "").forGetter(Request::metric),
            Codec.STRING.optionalFieldOf("item", "").forGetter(Request::item),
            Codec.STRING.optionalFieldOf("goal", "").forGetter(Request::goal),
            Codec.INT.optionalFieldOf("threshold", -1).forGetter(Request::threshold),
            Codec.STRING.optionalFieldOf("commitment", "").forGetter(Request::commitment)
    ).apply(builder, Request::new));

    @Override
    public String id() {
        return "huhutalk_record_private_agreement";
    }

    @Override
    public String summary(EntityMaid maid) {
        return """
                Only use in the owner's private phone text when their current message explicitly designates the
                uniquely equipped and verified storage for a particular item, or explicitly makes a conditional
                agreement. Use designate for a storage-only designation and confirm for a measurable target plus
                a promise. During a draft decision, call once before replying. Use confirm for an explicit
                conditional commitment to that draft and noop for any other message. Omit item, metric and goal
                in a draft decision. Do not infer commitments from prior turns, questions, refusals or ambiguity.
                Evidence and the promise must be exact excerpts of the latest owner's message in its language.
                Never invent a binding or claim the write succeeded if the tool rejects it.
                """;
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        return root.addProperties("action", StringParameter.create().addEnumValues("designate", "confirm", "noop"), true)
                .addProperties("evidence", StringParameter.create().setDescription(
                        "Exact latest owner excerpt; for draft confirmation include the condition and promise together"))
                .addProperties("metric", StringParameter.create().addEnumValues("bound_item_count", "verified_work_output"))
                .addProperties("item", StringParameter.create().setDescription("Exact registered item ID; omit to reuse a draft"))
                .addProperties("goal", StringParameter.create().setDescription("Short name for the measurable goal; omit to reuse a draft"))
                .addProperties("threshold", IntegerParameter.create().setDescription(
                        "Explicit required item count, or 0 only when the owner explicitly wants the entire bound container filled"))
                .addProperties("commitment", StringParameter.create().setDescription("Exact promised activity excerpt for confirm"));
    }

    @Override
    public Codec<Request> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String id, Request request, LLMCallback callback) {
        if (!(callback instanceof HuhuTalkChatCallback phone) || !phone.isPrivateOwnerText()
                || phone.getArchiveTurn() == null || phone.getArchiveTurn().source() != ArchiveSource.ONLINE_PHONE_TEXT) {
            return callback.addToolResult("A live private owner phone text is required.", id);
        }
        var result = phone.runWithActiveAgentSession(() -> record(phone, request))
                .orElse("This private turn is no longer current.");
        return callback.addToolResult(result, id);
    }

    private static String record(HuhuTalkChatCallback phone, Request request) {
        if (phone.agreementDraft() != null) return decideDraft(phone, request);
        String text = phone.getAgentGoalRequestText();
        String evidence = request.evidence().strip();
        String commitment = request.commitment().strip();
        boolean confirm = request.action().equals("confirm");
        if ((!confirm && !request.action().equals("designate"))
                || evidence.isBlank() || evidence.length() > 512 || !text.contains(evidence)
                || (confirm && (commitment.isBlank() || commitment.length() > 256 || !text.contains(commitment)))
                || request.goal().length() > 160 || request.item().length() > 128) {
            return "No agreement saved. The terms must come from this owner's latest message.";
        }
        if (!phone.claimAgreementWrite()) return "This turn has already submitted an agreement.";
        Metric metric = switch (request.metric().toLowerCase(Locale.ROOT)) {
            case "bound_item_count" -> Metric.BOUND_ITEM_COUNT;
            case "verified_work_output" -> Metric.VERIFIED_WORK_OUTPUT;
            default -> null;
        };
        if (metric == null && !request.metric().isEmpty()) return "No agreement saved. Unknown measurement.";
        try {
            var agreements = SpaceService.privateAgreements(phone.getSender(), phone.getMaid(), phone.getStableId());
            if (agreements == null || phone.getArchiveTurn() == null) return "This private turn is unavailable.";
            return agreements.record(phone.getSender(), phone.getMaid(), phone.getArchiveTurn(), confirm, metric,
                    request.item().strip(), request.goal().strip(), request.threshold(), commitment);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not write private agreement for maid {}", phone.getStableId(), failure);
            return "No agreement saved because the agreement archive is unavailable.";
        }
    }

    private static String decideDraft(HuhuTalkChatCallback phone, Request request) {
        if ("noop".equals(request.action())) {
            return phone.claimDraftDecision() ? "Draft unchanged. Reply to the current message."
                    : "This turn has already decided the draft.";
        }
        var terms = new Terms(request.evidence().strip(), request.threshold(), request.commitment().strip());
        if (!"confirm".equals(request.action()) || !request.item().isEmpty() || !request.goal().isEmpty()
                || !request.metric().isEmpty() || !terms.matches(phone.getAgentGoalRequestText())) {
            return "No agreement saved. Confirm only the current draft using exact terms from the latest message, or choose noop.";
        }
        if (!phone.claimDraftDecision()) return "This turn has already decided the draft.";
        return confirmDraft(phone, terms);
    }

    static String confirmDraft(HuhuTalkChatCallback phone, Terms terms) {
        try {
            var agreements = SpaceService.privateAgreements(phone.getSender(), phone.getMaid(), phone.getStableId());
            if (agreements == null) return "This private turn is unavailable.";
            return agreements.confirmDraft(phone.getSender(), phone.getMaid(), phone.getArchiveTurn(),
                    phone.agreementDraft(), terms);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not confirm private draft for maid {}", phone.getStableId(), failure);
            return "No agreement saved because the agreement archive is unavailable.";
        }
    }
}
