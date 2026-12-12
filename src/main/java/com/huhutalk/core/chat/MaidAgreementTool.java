package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.social.MaidAgreementDecision.Terms;
import com.huhutalk.core.social.MaidAgreementStore.Metric;
import com.huhutalk.core.space.SpaceService;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

public final class MaidAgreementTool implements ITool<MaidAgreementTool.Arguments> {
    public record Arguments(String action, String evidence, String metric, String item, String goal,
                            int threshold, String commitment) {}

    private static final Codec<Arguments> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("action").forGetter(Arguments::action),
            Codec.STRING.optionalFieldOf("evidence", "").forGetter(Arguments::evidence),
            Codec.STRING.optionalFieldOf("metric", "").forGetter(Arguments::metric),
            Codec.STRING.optionalFieldOf("item", "").forGetter(Arguments::item),
            Codec.STRING.optionalFieldOf("goal", "").forGetter(Arguments::goal),
            Codec.INT.optionalFieldOf("threshold", -1).forGetter(Arguments::threshold),
            Codec.STRING.optionalFieldOf("commitment", "").forGetter(Arguments::commitment)
    ).apply(instance, Arguments::new));

    @Override
    public String id() {
        return "huhutalk_record_private_agreement";
    }

    @Override
    public String summary(EntityMaid maid) {
        return """
                Use only for the latest private phone text from the owner. Designate records an explicitly
                selected, verified equipped container and item. Confirm records an explicit measurable condition
                and promised activity. Quote the owner's exact words for evidence and commitment. For an active
                draft, decide once before replying: confirm with the draft's item, metric and goal omitted, or
                noop if the message does not commit to the draft. Report the actual tool result.
                """;
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        return root.addProperties("action", StringParameter.create().addEnumValues("designate", "confirm", "noop"), true)
                .addProperties("evidence", StringParameter.create().setDescription("Exact excerpt from the current owner message"))
                .addProperties("metric", StringParameter.create().addEnumValues("bound_item_count", "verified_work_output"))
                .addProperties("item", StringParameter.create().setDescription("Registered item ID"))
                .addProperties("goal", StringParameter.create().setDescription("Short description of the target"))
                .addProperties("threshold", IntegerParameter.create().setDescription(
                        "Explicit item count, or zero when the owner explicitly asks to fill the bound container"))
                .addProperties("commitment", StringParameter.create().setDescription("Exact excerpt stating the promised activity"));
    }

    @Override
    public Codec<Arguments> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String id, Arguments args, LLMCallback callback) {
        return callback.addToolResult("Agreement recording requires an active asynchronous private phone turn.", id);
    }

    @Override
    public CompletableFuture<LLMCallback> onCallAsync(String id, Arguments args, LLMCallback callback, LLMClient client) {
        return CommentMaidSpaceTool.inPhone(id, callback, phone -> CommentMaidSpaceTool.result(
                phone.runWithActiveAgentSession(() -> apply(phone, args))
                        .orElse("The private phone turn has ended.")));
    }

    private static String apply(HuhuTalkChatCallback phone, Arguments args) {
        if (!phone.canUseAgreement()) return "A live private owner phone text is required.";
        String evidence = args.evidence().strip();
        String commitment = args.commitment().strip();
        String request = phone.getAgentGoalRequestText();
        boolean confirm = "confirm".equals(args.action());
        if (phone.agreementDraft() != null) {
            if ("noop".equals(args.action())) {
                return phone.claimAgreementDecision() ? "Draft unchanged." : "The draft was already decided.";
            }
            var terms = new Terms(evidence, args.threshold(), commitment);
            if (!confirm || !args.metric().isEmpty() || !args.item().isEmpty() || !args.goal().isEmpty()
                    || !terms.matches(request)) return "Confirm the current draft with exact terms, or choose noop.";
            if (!phone.claimAgreementDecision()) return "The draft was already decided.";
            return confirmDraft(phone, terms);
        }
        if ((!confirm && !"designate".equals(args.action())) || evidence.isBlank() || evidence.length() > 512
                || !request.contains(evidence) || (confirm && (commitment.isBlank() || commitment.length() > 256
                || !request.contains(commitment))) || args.item().length() > 128 || args.goal().length() > 160) {
            return "Agreement terms must come from the latest owner message.";
        }
        if (!phone.claimAgreementDecision()) return "This turn has already submitted an agreement.";
        Metric metric = switch (args.metric().toLowerCase(Locale.ROOT)) {
            case "", "bound_item_count" -> Metric.BOUND_ITEM_COUNT;
            case "verified_work_output" -> Metric.VERIFIED_WORK_OUTPUT;
            default -> null;
        };
        if (metric == null) return "Unknown agreement measurement.";
        try {
            var agreements = SpaceService.privateAgreements(phone.getSender(), phone.getMaid(), phone.getStableId());
            if (agreements == null) return "The private phone turn is unavailable.";
            return agreements.record(phone.getSender(), phone.getMaid(), phone.getArchiveTurn(), confirm, metric,
                    args.item().strip(), args.goal().strip(), args.threshold(), commitment);
        } catch (IOException failure) {
            return archiveUnavailable(phone, failure);
        }
    }

    static String confirmDraft(HuhuTalkChatCallback phone, Terms terms) {
        if (!phone.canUseAgreement()) return "The private phone turn is unavailable.";
        try {
            var agreements = SpaceService.privateAgreements(phone.getSender(), phone.getMaid(), phone.getStableId());
            if (agreements == null) return "The private phone turn is unavailable.";
            return agreements.confirm(phone.getSender(), phone.getMaid(), phone.getArchiveTurn(), phone.agreementDraft(), terms);
        } catch (IOException failure) {
            return archiveUnavailable(phone, failure);
        }
    }

    private static String archiveUnavailable(HuhuTalkChatCallback phone, IOException failure) {
        HuhuTalk.LOGGER.warn("Could not save private agreement for maid {}", phone.getStableId(), failure);
        return "The agreement archive is unavailable.";
    }
}
