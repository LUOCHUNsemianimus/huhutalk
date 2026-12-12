package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public final class TakeMaidSelfieTool implements ITool<TakeMaidSelfieTool.Arguments> {
    private static final Codec<Arguments> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("framing", "portrait").forGetter(Arguments::framing),
            Codec.INT.optionalFieldOf("roll", 0).forGetter(Arguments::roll)
    ).apply(instance, Arguments::new));

    public record Arguments(String framing, int roll) {}

    @Override public String id() { return "huhutalk_take_selfie"; }

    @Override public String summary(EntityMaid maid) {
        return "Queue one real selfie only when the owner explicitly asks in private phone chat. "
                + "Use group for a photo with the owner, maids for nearby owned maids, and scenic for surroundings. "
                + "The photo is attempted after the final reply; do not claim that it has been delivered.";
    }

    @Override public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        var framing = StringParameter.create().setDescription("Portrait by default, or one of the listed presets.");
        framing.addEnumValues(java.util.Arrays.stream(MaidSelfieFraming.values())
                .map(MaidSelfieFraming::id).toArray(String[]::new));
        root.addProperties("framing", framing, false);
        root.addProperties("roll", IntegerParameter.create().setDescription("Optional relative tilt in degrees (-10 to 10)."), false);
        return root;
    }

    @Override public Codec<Arguments> codec() { return CODEC; }

    @Override public LLMCallback onCall(String id, Arguments args, LLMCallback callback) {
        var framing = MaidSelfieFraming.fromId(args.framing());
        boolean queued = framing != null && callback instanceof HuhuTalkChatCallback phone
                && phone.queueSelfie(framing, MaidSelfieFraming.clampRoll(args.roll()));
        return callback.addToolResult(queued ? "Selfie queued for after the reply." : "No selfie was queued.", id);
    }
}
