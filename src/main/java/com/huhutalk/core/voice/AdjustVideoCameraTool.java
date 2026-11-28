package com.huhutalk.core.voice;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import java.util.concurrent.CompletableFuture;
import java.util.Optional;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.*;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.VoiceCallChatCallback;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** Adjusts the current video-call camera relative to its default composition. */
public class AdjustVideoCameraTool implements ITool<AdjustVideoCameraTool.Result> {
    public static final String TOOL_ID = "huhutalk_adjust_video_camera";
    private static final Codec<Result> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.optionalFieldOf("pitch", 0).forGetter(Result::pitch),
            Codec.INT.optionalFieldOf("yaw", 0).forGetter(Result::yaw),
            Codec.INT.optionalFieldOf("roll", 0).forGetter(Result::roll),
            Codec.BOOL.optionalFieldOf("reset", false).forGetter(Result::reset),
            Codec.STRING.optionalFieldOf("facing").forGetter(Result::facing)
    ).apply(instance, Result::new));

    @Override public String id() { return TOOL_ID; }
    @Override public String summary(EntityMaid maid) {
        return "Adjust the current video camera only when the master requests it. Incremental degrees: "
                + "positive pitch up, positive yaw toward the viewer's right (left is negative), "
                + "positive roll tilts the phone top toward the viewer's right. Prefer 8-10 degree steps. "
                + "Set facing to front or rear to switch cameras independently of angle offsets. Each axis is limited to +/-30 degrees relative to default. Reset restores all axes and takes precedence.";
    }
    @Override public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("pitch", IntegerParameter.create().setDescription("Pitch increment in degrees; positive is up."), false);
        root.addProperties("yaw", IntegerParameter.create().setDescription("Yaw increment in degrees; positive is viewer's right, negative left."), false);
        root.addProperties("roll", IntegerParameter.create().setDescription("Roll increment in degrees; positive tilts phone top to viewer's right."), false);
        BoolParameter reset = BoolParameter.create();
        reset.setDescription("Reset all axes to zero instead of applying increments.");
        root.addProperties("reset", reset, false);
        root.addProperties("facing", StringParameter.create().setDescription("Switch camera facing: front or rear; separate from angle adjustments.").addEnumValues("front", "rear"), false);
        return root;
    }
    @Override public Codec<Result> codec() { return CODEC; }
    @Override public LLMCallback onCall(String toolCallId, Result result, LLMCallback callback) {
        if (!(callback instanceof VoiceCallChatCallback call)) {
            return callback.addToolResult("Video camera adjustment is unavailable outside an active video call.", toolCallId);
        }
        Result value = result == null ? new Result(0, 0, 0, false, Optional.empty()) : result;
        return callback.addToolResult(call.adjustVideoCamera(toolCallId, value.pitch(), value.yaw(), value.roll(), value.reset(), value.facing()), toolCallId);
    }
    @Override public CompletableFuture<LLMCallback> onCallAsync(String toolCallId, Result result, LLMCallback callback, LLMClient client) {
        if (callback instanceof VoiceCallChatCallback call && call.getSender() != null) {
            var server = call.getSender().getServer();
            if (server != null && !server.isSameThread()) {
                return server.submit(() -> onCall(toolCallId, result, callback));
            }
        }
        return CompletableFuture.completedFuture(onCall(toolCallId, result, callback));
    }
    public record Result(int pitch, int yaw, int roll, boolean reset, Optional<String> facing) {}
}
