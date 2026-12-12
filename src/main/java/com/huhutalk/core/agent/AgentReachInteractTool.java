package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public final class AgentReachInteractTool implements ITool<AgentReachInteractTool.Parameters> {
    private static final Codec<Parameters> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("goal_id").forGetter(Parameters::goalId),
            Codec.STRING.optionalFieldOf("interaction", "").forGetter(Parameters::interaction),
            Codec.STRING.optionalFieldOf("kind", "").forGetter(Parameters::kind),
            Codec.INT.optionalFieldOf("number").forGetter(p -> java.util.Optional.ofNullable(p.number())),
            Codec.INT.optionalFieldOf("x").forGetter(p -> java.util.Optional.ofNullable(p.x())),
            Codec.INT.optionalFieldOf("y").forGetter(p -> java.util.Optional.ofNullable(p.y())),
            Codec.INT.optionalFieldOf("z").forGetter(p -> java.util.Optional.ofNullable(p.z())),
            Codec.STRING.optionalFieldOf("recipe", "").forGetter(Parameters::recipe),
            Codec.STRING.optionalFieldOf("item", "").forGetter(Parameters::item),
            Codec.STRING.optionalFieldOf("fuel", "").forGetter(Parameters::fuel),
            Codec.STRING.optionalFieldOf("hand", "main_hand").forGetter(Parameters::hand),
            Codec.STRING.optionalFieldOf("face").forGetter(p -> java.util.Optional.ofNullable(p.face())),
            Codec.STRING.optionalFieldOf("expected_block").forGetter(p -> java.util.Optional.ofNullable(p.expectedBlock()))
    ).apply(instance, (goal, interaction, kind, number, x, y, z, recipe, item, fuel, hand, face, expectedBlock) ->
            new Parameters(goal, interaction, kind, number.orElse(null), x.orElse(null), y.orElse(null),
                    z.orElse(null), recipe, item, fuel, hand, face.orElse(null), expectedBlock.orElse(null))));

    @Override public String id() { return "huhutalk_agent_reach_interact"; }
    @Override public String summary(EntityMaid maid) {
        return "Approach a known block and interact. Prefer a published numbered target: kind workstation or oak with its number, plus a recipe for workstation. x/y/z are optional hints for numbered targets; when supplied all three must be present. The coordinate form needs interaction plus exact x/y/z. Use " + AgentReachInteract.Interaction.unboundInteractionIds() + " with exact observed or remembered coordinates. Acceptance starts one server-side approach; observe the goal for its outcome.";
    }
    @Override public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("goal_id", StringParameter.create().setDescription("Current goal ID"));
        root.addProperties("kind", StringParameter.create().setDescription("Optional numbered target kind: workstation or oak. Requires number; published in known_targets."), false);
        root.addProperties("number", IntegerParameter.create().setDescription("Published target number for the given kind, e.g. workstation number 1 or oak number 1."), false);
        root.addProperties("interaction", StringParameter.create().setDescription("Coordinate form only; for numbered targets it is derived from kind and may be omitted or must match. Values: " + AgentReachInteract.Interaction.unboundInteractionIds()), false);
        root.addProperties("x", IntegerParameter.create().setDescription("Optional hint X for numbered targets; required for the coordinate form. 0 is a real coordinate, not missing."), false);
        root.addProperties("y", IntegerParameter.create().setDescription("Optional hint Y for numbered targets; required for the coordinate form. 0 is a real coordinate, not missing."), false);
        root.addProperties("z", IntegerParameter.create().setDescription("Optional hint Z for numbered targets; required for the coordinate form. 0 is a real coordinate, not missing."), false);
        root.addProperties("recipe", StringParameter.create().setDescription("Required exact recipe ID for craft"), false);
        root.addProperties("item", StringParameter.create().setDescription("For smelt: required exact input item ID; for use_item_on_block: optional exact held item ID"), false);
        root.addProperties("fuel", StringParameter.create().setDescription("Required exact fuel item ID for smelt"), false);
        root.addProperties("hand", StringParameter.create().setDescription("For use_item_on_block: main_hand (default) or off_hand"), false);
        root.addProperties("face", StringParameter.create().setDescription("Optional block face: down, up, north, south, west, east"), false);
        root.addProperties("expected_block", StringParameter.create().setDescription("For use_item_on_block: optional exact resulting block ID; confirm and retry once after a rollback. Omit for one use."), false);
        return root;
    }
    @Override public Codec<Parameters> codec() { return CODEC; }
    @Override public LLMCallback onCall(String callId, Parameters request, LLMCallback callback) {
        String result;
        if (!(callback instanceof HuhuTalkChatCallback phone)) {
            result = AgentGoalJson.error("phone_text_capability_required");
        } else if (request.kind() != null && !request.kind().isBlank()) {
            if (request.number() == null) {
                result = AgentGoalJson.error("target_number_required");
            } else {
                result = AgentGoalService.reachKnownNumbered(phone, request.goalId(),
                        request.interaction(), request.kind(), request.number(),
                        request.x(), request.y(), request.z(),
                        request.recipe(), request.item(), request.fuel());
            }
        } else if (request.interaction() == null || request.interaction().isBlank()) {
            result = AgentGoalJson.error("interaction_required");
        } else if (request.x() == null || request.y() == null || request.z() == null) {
            result = AgentGoalJson.error("target_coordinates_required");
        } else {
            result = AgentGoalService.reachKnownTarget(phone, request.goalId(),
                    request.x(), request.y(), request.z(), request.interaction(),
                    request.recipe(), request.item(), request.fuel(), request.hand(),
                    request.face(), request.expectedBlock());
        }
        return callback.addToolResult(result, callId);
    }
    public record Parameters(String goalId, String interaction, String kind, Integer number,
                             Integer x, Integer y, Integer z, String recipe, String item,
                             String fuel, String hand, String face, String expectedBlock) {
        public Parameters(String goalId, String interaction, String kind, Integer number,
                          Integer x, Integer y, Integer z, String recipe, String item, String fuel) {
            this(goalId, interaction, kind, number, x, y, z, recipe, item, fuel, "main_hand", null, null);
        }
        public Parameters(String goalId, String interaction, int x, int y, int z, String recipe, String item, String fuel, String hand, String face, String expectedBlock) {
            this(goalId, interaction, "", null, x, y, z, recipe, item, fuel, hand, face, expectedBlock);
        }
        public Parameters(String goalId, String interaction, int x, int y, int z, String recipe, String item, String fuel, String hand, String face) {
            this(goalId, interaction, x, y, z, recipe, item, fuel, hand, face, null);
        }
        public Parameters(String goalId, String interaction, int x, int y, int z, String recipe, String item, String fuel) {
            this(goalId, interaction, x, y, z, recipe, item, fuel, "main_hand", null);
        }
        public Parameters(String goalId, String interaction, int x, int y, int z, String recipe) {
            this(goalId, interaction, x, y, z, recipe, "", "");
        }
    }
}
