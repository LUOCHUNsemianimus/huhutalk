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
            Codec.STRING.fieldOf("interaction").forGetter(Parameters::interaction),
            Codec.INT.fieldOf("x").forGetter(Parameters::x),
            Codec.INT.fieldOf("y").forGetter(Parameters::y),
            Codec.INT.fieldOf("z").forGetter(Parameters::z),
            Codec.STRING.optionalFieldOf("recipe", "").forGetter(Parameters::recipe),
            Codec.STRING.optionalFieldOf("item", "").forGetter(Parameters::item),
            Codec.STRING.optionalFieldOf("fuel", "").forGetter(Parameters::fuel)
    ).apply(instance, Parameters::new));

    @Override public String id() { return "huhutalk_agent_reach_interact"; }
    @Override public String summary(EntityMaid maid) {
        return "Approach a known iron ore, crafting table, or furnace and interact. Use mine, craft, or smelt and exact observed or remembered coordinates. Craft requires an exact recipe ID; smelt requires item and fuel IDs; mine requires none of these three fields. Acceptance starts an attempt; observe the goal for its outcome.";
    }
    @Override public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("goal_id", StringParameter.create().setDescription("Current goal ID"));
        root.addProperties("interaction", StringParameter.create().setDescription("mine, craft, or smelt"));
        root.addProperties("x", IntegerParameter.create().setDescription("Known block X"));
        root.addProperties("y", IntegerParameter.create().setDescription("Known block Y"));
        root.addProperties("z", IntegerParameter.create().setDescription("Known block Z"));
        root.addProperties("recipe", StringParameter.create().setDescription("Required exact recipe ID for craft"), false);
        root.addProperties("item", StringParameter.create().setDescription("Required exact input item ID for smelt"), false);
        root.addProperties("fuel", StringParameter.create().setDescription("Required exact fuel item ID for smelt"), false);
        return root;
    }
    @Override public Codec<Parameters> codec() { return CODEC; }
    @Override public LLMCallback onCall(String callId, Parameters request, LLMCallback callback) {
        String result = callback instanceof HuhuTalkChatCallback phone
                ? AgentGoalService.reachKnownTarget(phone, request.goalId(), request.x(), request.y(), request.z(), request.interaction(), request.recipe(), request.item(), request.fuel())
                : AgentGoalJson.error("phone_text_capability_required");
        return callback.addToolResult(result, callId);
    }
    public record Parameters(String goalId, String interaction, int x, int y, int z, String recipe, String item, String fuel) {
        public Parameters(String goalId, String interaction, int x, int y, int z, String recipe) {
            this(goalId, interaction, x, y, z, recipe, "", "");
        }
    }
}
