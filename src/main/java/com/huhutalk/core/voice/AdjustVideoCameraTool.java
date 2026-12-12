package com.huhutalk.core.voice;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.BoolParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.VoiceCallChatCallback;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

public final class AdjustVideoCameraTool implements ITool<AdjustVideoCameraTool.Request> {
    public record Request(int pitch, int yaw, int roll, boolean reset, Optional<String> facing) {}

    private static final Codec<Request> REQUEST_CODEC = RecordCodecBuilder.create(builder -> builder.group(
            Codec.INT.optionalFieldOf("pitch", 0).forGetter(Request::pitch),
            Codec.INT.optionalFieldOf("yaw", 0).forGetter(Request::yaw),
            Codec.INT.optionalFieldOf("roll", 0).forGetter(Request::roll),
            Codec.BOOL.optionalFieldOf("reset", false).forGetter(Request::reset),
            Codec.STRING.optionalFieldOf("facing").forGetter(Request::facing)
    ).apply(builder, Request::new));

    @Override
    public String id() {
        return "huhutalk_adjust_video_camera";
    }

    @Override
    public String summary(EntityMaid maid) {
        return "Use only when the owner asks to adjust the current video call camera. "
                + "Prefer 8–10 degree increments, with total offsets limited to ±30 degrees per axis. "
                + "Reset clears the offsets. A facing request changes only the selected camera.";
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("pitch", IntegerParameter.create().setDescription("Relative degrees. Positive tilts up."), false);
        root.addProperties("yaw", IntegerParameter.create().setDescription("Relative degrees. Positive turns toward the viewer's right."), false);
        root.addProperties("roll", IntegerParameter.create().setDescription("Relative degrees. Positive tilts the phone top toward the viewer's right."), false);
        var reset = BoolParameter.create();
        reset.setDescription("Clear all angle offsets instead of applying increments.");
        root.addProperties("reset", reset, false);
        root.addProperties("facing", StringParameter.create().setDescription("Select front or rear independently of angles.")
                .addEnumValues("front", "rear"), false);
        return root;
    }

    @Override
    public Codec<Request> codec() {
        return REQUEST_CODEC;
    }

    @Override
    public LLMCallback onCall(String callId, Request request, LLMCallback callback) {
        if (!(callback instanceof VoiceCallChatCallback call)) {
            return callback.addToolResult("This tool requires the current owner video call.", callId);
        }
        if (request == null) {
            return callback.addToolResult("Supply a camera adjustment request.", callId);
        }
        return callback.addToolResult(call.adjustVideoCamera(callId, request.pitch(), request.yaw(),
                request.roll(), request.reset(), request.facing()), callId);
    }

    @Override
    public CompletableFuture<LLMCallback> onCallAsync(String callId, Request request, LLMCallback callback,
                                                       LLMClient client) {
        if (callback instanceof VoiceCallChatCallback call && call.getSender() != null) {
            var server = call.getSender().getServer();
            if (server != null && !server.isSameThread()) {
                return server.submit(() -> onCall(callId, request, call));
            }
        }
        return CompletableFuture.completedFuture(onCall(callId, request, callback));
    }
}
