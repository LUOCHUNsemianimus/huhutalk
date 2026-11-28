package com.huhutalk.common.voice;

import com.huhutalk.core.voice.VoiceException;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 官方表达标签清单与可选 instruction 的纯值规则。
 */
public class VoiceExpressionTest {

    @Test
    public void officialTagsAreExactAndComplete() {
        assertEquals(21, VoiceExpression.CONTROL_TAGS.size());
        assertFalse(VoiceExpression.TOOL_TAG_GUIDE.contains("[whispers]"));
        assertFalse(VoiceExpression.TOOL_TAG_GUIDE.contains("[asmr]"));
        assertEquals(7, VoiceExpression.NONVERBAL_TAGS.size());

        assertTrue(VoiceExpression.CONTROL_TAGS.contains("[deep and loud shouting]"));
        assertTrue(VoiceExpression.CONTROL_TAGS.contains("[like dracula]"));
        assertTrue(VoiceExpression.CONTROL_TAGS.contains("[very slowly]"));
        assertTrue(VoiceExpression.CONTROL_TAGS.contains("[very fast]"));
        assertTrue(VoiceExpression.NONVERBAL_TAGS.contains("[clears throat]"));
        assertTrue(VoiceExpression.NONVERBAL_TAGS.contains("[sighing]"));

        for (String tag : VoiceExpression.CONTROL_TAGS) {
            assertTrue(tag, tag.startsWith("[") && tag.endsWith("]"));
        }
        for (String tag : VoiceExpression.NONVERBAL_TAGS) {
            assertTrue(tag, tag.startsWith("[") && tag.endsWith("]"));
        }
        for (String tag : VoiceExpression.CONTROL_TAGS) {
            assertTrue(VoiceExpression.TOOL_TAG_GUIDE.contains(tag));
        }
    }

    @Test
    public void legacyVisualIdsStayStableAndNewGesturesAppend() {
        // 旧四表情的 wire 值与解析保持原样，未知值仍回退 null。
        assertEquals("curious", VoiceExpression.Visual.fromWire("curious").wireName());
        assertEquals("look_around", VoiceExpression.Visual.fromWire("look_around").wireName());
        assertEquals("smile2", VoiceExpression.Visual.fromWire("smile2").wireName());
        assertEquals("thinking", VoiceExpression.Visual.fromWire("thinking").wireName());
        assertFalse(VoiceExpression.Visual.CURIOUS.isGesture());
        assertFalse(VoiceExpression.Visual.THINKING.isGesture());
        assertNull(VoiceExpression.Visual.fromWire("unknown"));
        assertNull(VoiceExpression.Visual.fromWire(null));

        // 本批追加的大正动作 wire ID，大小写敏感且可往返。
        assertEquals("nod", VoiceExpression.Visual.NOD.wireName());
        assertEquals("shake", VoiceExpression.Visual.SHAKE.wireName());
        assertEquals("wave", VoiceExpression.Visual.WAVE.wireName());
        assertEquals("shrug", VoiceExpression.Visual.SHRUG.wireName());
        assertEquals("point", VoiceExpression.Visual.POINT.wireName());
        assertEquals("yawn", VoiceExpression.Visual.YAWN.wireName());
        assertEquals("squint_lean", VoiceExpression.Visual.SQUINT_LEAN.wireName());
        for (VoiceExpression.Visual visual : List.of(
                VoiceExpression.Visual.NOD, VoiceExpression.Visual.SHAKE,
                VoiceExpression.Visual.WAVE, VoiceExpression.Visual.SHRUG,
                VoiceExpression.Visual.POINT, VoiceExpression.Visual.YAWN,
                VoiceExpression.Visual.SQUINT_LEAN, VoiceExpression.Visual.WINK, VoiceExpression.Visual.KISS)) {
            assertTrue(visual.isGesture());
            assertEquals(visual, VoiceExpression.Visual.fromWire(visual.wireName()));
        }
        assertNull(VoiceExpression.Visual.fromWire("NOD"));
    }

    @Test
    public void gesturesOnlyUseFreeHandWhereDeclared() {
        assertTrue(VoiceExpression.Visual.WAVE.usesFreeLeftHand());
        assertTrue(VoiceExpression.Visual.SHRUG.usesFreeLeftHand());
        assertTrue(VoiceExpression.Visual.POINT.usesFreeLeftHand());
        assertTrue(VoiceExpression.Visual.WINK.usesFreeLeftHand());
        assertFalse(VoiceExpression.Visual.NOD.usesFreeLeftHand());
        assertFalse(VoiceExpression.Visual.SHAKE.usesFreeLeftHand());
        assertFalse(VoiceExpression.Visual.SQUINT_LEAN.usesFreeLeftHand());

        // 哈欠和 wink 可选择动作嘴型，只有哈欠等待安静。
        assertTrue(VoiceExpression.Visual.YAWN.isMouthGesture());
        assertTrue(VoiceExpression.Visual.YAWN.isQuietGesture());
        assertTrue(VoiceExpression.Visual.WINK.isMouthGesture());
        for (VoiceExpression.Visual visual : VoiceExpression.Visual.values()) {
            if (visual != VoiceExpression.Visual.YAWN) {
                if (visual != VoiceExpression.Visual.WINK) {
                    assertFalse(visual.isMouthGesture());
                }
                assertFalse(visual.isQuietGesture());
            }
        }
    }

    @Test
    public void normalizeInstructionTrimsAndKeepsNaturalMultiline() {
        assertEquals("", VoiceExpression.normalizeInstruction(null));
        assertEquals("", VoiceExpression.normalizeInstruction(""));
        assertEquals("", VoiceExpression.normalizeInstruction(" \n\t\r "));
        assertEquals("第一行\n第二行\t结束",
                VoiceExpression.normalizeInstruction("  第一行\n第二行\t结束  "));
        assertEquals(VoiceExpression.MAX_INSTRUCTION_CHARS,
                VoiceExpression.normalizeInstruction("x".repeat(500)).length());
    }

    @Test
    public void normalizeInstructionEnforcesBoundaryAndRejectsControlCharacters() {
        assertEquals(VoiceExpression.MAX_INSTRUCTION_CHARS,
                VoiceExpression.normalizeInstruction(
                        "x".repeat(VoiceExpression.MAX_INSTRUCTION_CHARS)).length());
        assertEquals(VoiceException.Code.VALIDATION, expectValidation(
                "x".repeat(VoiceExpression.MAX_INSTRUCTION_CHARS + 1)));
        assertEquals(VoiceException.Code.VALIDATION, expectValidation("a\u0000b"));
        assertEquals(VoiceException.Code.VALIDATION, expectValidation("a\u0001b"));
        assertEquals(VoiceException.Code.VALIDATION, expectValidation("a\u001fb"));
    }

    @Test
    public void composeInstructionUsesOneTurnSeparatorAndKeepsBounds() {
        assertEquals("", VoiceExpression.composeInstruction(null, "  "));
        assertEquals("默认", VoiceExpression.composeInstruction("默认", ""));
        assertEquals("当轮", VoiceExpression.composeInstruction("", "当轮"));

        String combined = VoiceExpression.composeInstruction("默认温柔", "当轮稍慢");
        assertTrue(combined.contains("默认温柔"));
        assertTrue(combined.contains(VoiceExpression.TURN_INSTRUCTION_SEPARATOR));
        assertTrue(combined.contains("当轮稍慢"));
        assertTrue(combined.indexOf("默认温柔")
                < combined.indexOf(VoiceExpression.TURN_INSTRUCTION_SEPARATOR));

        String full = VoiceExpression.composeInstruction(
                "a".repeat(VoiceExpression.MAX_INSTRUCTION_CHARS),
                "b".repeat(VoiceExpression.MAX_INSTRUCTION_CHARS));
        assertTrue(full.length() <= VoiceExpression.MAX_COMPOSED_INSTRUCTION_CHARS);
        assertFalse(full.isEmpty());
    }

    @Test
    public void synthesisInstructionAllowsComposedLengthBeyondSingleField() {
        String overSingle = "x".repeat(VoiceExpression.MAX_INSTRUCTION_CHARS + 1);
        assertEquals(overSingle, VoiceExpression.normalizeSynthesisInstruction(overSingle));
        assertEquals(VoiceExpression.MAX_COMPOSED_INSTRUCTION_CHARS,
                VoiceExpression.normalizeSynthesisInstruction(
                        "y".repeat(VoiceExpression.MAX_COMPOSED_INSTRUCTION_CHARS)).length());
        assertEquals(VoiceException.Code.VALIDATION,
                expectSynthesisValidation(
                        "z".repeat(VoiceExpression.MAX_COMPOSED_INSTRUCTION_CHARS + 1)));
        assertEquals(VoiceException.Code.VALIDATION,
                expectSynthesisValidation("a\u0000b"));

        // 单字段 API 仍保持 500 上限，不能借最终组合规范放宽字段。
        assertEquals(VoiceException.Code.VALIDATION, expectValidation(overSingle));
    }

    private static VoiceException.Code expectSynthesisValidation(String instruction) {
        try {
            VoiceExpression.normalizeSynthesisInstruction(instruction);
            fail("expected VALIDATION");
            return null;
        } catch (VoiceException exception) {
            return exception.code();
        }
    }

    private static VoiceException.Code expectValidation(String instruction) {
        try {
            VoiceExpression.normalizeInstruction(instruction);
            fail("expected VALIDATION");
            return null;
        } catch (VoiceException exception) {
            return exception.code();
        }
    }
}
