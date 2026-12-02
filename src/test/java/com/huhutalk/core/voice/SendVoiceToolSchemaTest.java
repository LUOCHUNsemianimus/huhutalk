package com.huhutalk.core.voice;

import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.network.S2CPhoneVoiceMessagePacket;
import com.mojang.serialization.JsonOps;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.stream.StreamSupport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 语音 tool 的 id/参数 schema/codec，以及 S2C 投递包只接受 READY 元数据的边界测试。
 * 不启动 Minecraft、不碰磁盘、不调用 TTS。
 */
public class SendVoiceToolSchemaTest {

    private static final Gson GSON = new GsonBuilder().create();

    @Test
    public void expressionSchemaContainsEveryVisualValue() {
        SendVoiceTool tool = new SendVoiceTool();
        JsonObject schema = GSON.toJsonTree(tool.parameters(ObjectParameter.create(), null)).getAsJsonObject();
        JsonObject expression = schema.getAsJsonObject("properties").getAsJsonObject("expression");
        JsonArray values = expression.getAsJsonArray("enum");
        assertNotNull(values);
        List<String> actual = StreamSupport.stream(values.spliterator(), false)
                .map(value -> value.getAsString()).toList();
        List<String> expected = Arrays.stream(VoiceExpression.Visual.values())
                .map(VoiceExpression.Visual::wireName).toList();
        assertEquals(expected, actual);
        assertTrue(actual.contains("wave"));
        for (String value : expected) {
            assertTrue(value, expression.get("description").getAsString().contains(value));
            assertTrue(value, tool.summary(null).contains(value));
        }
    }

    @Test
    public void toolExposesRequiredBoundedTextParameter() {
        SendVoiceTool tool = new SendVoiceTool();
        assertEquals("huhutalk_send_voice", tool.id());

        String summary = tool.summary(null);
        assertTrue(summary.contains("phone chat"));
        assertTrue(summary.contains("NOT sent"));
        assertTrue(summary.contains("1-500"));

        JsonObject schema = GSON.toJsonTree(tool.parameters(ObjectParameter.create(), null))
                .getAsJsonObject();
        assertEquals("object", schema.get("type").getAsString());
        JsonObject properties = schema.getAsJsonObject("properties");
        JsonObject text = properties.getAsJsonObject("text");
        assertNotNull(text);
        assertEquals("string", text.get("type").getAsString());
        assertNotNull(text.get("description"));
        JsonArray required = schema.getAsJsonArray("required");
        assertNotNull(required);
        assertTrue(required.toString().contains("text"));

        JsonObject args = new JsonObject();
        args.addProperty("text", "主人，晚安。");
        SendVoiceTool.Result parsed = tool.codec().parse(JsonOps.INSTANCE, args)
                .result().orElseThrow();
        assertEquals("主人，晚安。", parsed.text());
    }

    @Test
    public void deliveryPacketAcceptsOnlyReadyMetadataWithRef() {
        VoiceMessageRef ref = new VoiceMessageRef("voice-msg-1", "0".repeat(64),
                100, 1_000L, "world-1");
        String readyJson = VoiceProtocol.Response.ready("req-1", "maid-1", "world-1",
                "主人，晚安。", ref).toJson();
        S2CPhoneVoiceMessagePacket packet = new S2CPhoneVoiceMessagePacket(readyJson, false);
        assertEquals(readyJson, packet.metadataJson());
        assertEquals(false, packet.isPlayer());

        String generatingJson = VoiceProtocol.Response.generating("req-1", "maid-1",
                "voice-msg-1", "world-1").toJson();
        assertThrows(IllegalArgumentException.class,
                () -> new S2CPhoneVoiceMessagePacket(generatingJson, false));
        assertThrows(IllegalArgumentException.class,
                () -> new S2CPhoneVoiceMessagePacket("{}", false));
        assertThrows(IllegalArgumentException.class,
                () -> new S2CPhoneVoiceMessagePacket(null, false));
    }
}
