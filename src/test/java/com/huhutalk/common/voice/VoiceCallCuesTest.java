package com.huhutalk.common.voice;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.List;

public class VoiceCallCuesTest {
    private static PcmEnvelope voicedEnvelope(int durationMs) {
        byte[] pcm = new byte[8000 * 2 * durationMs / 1000];
        for (int i = 0; i < pcm.length; i += 2) { pcm[i] = 16; pcm[i + 1] = 39; }
        return PcmEnvelope.fromPcm(pcm, 8000, 1, false);
    }
    @Test public void latestGestureWinsWithStableTiesAndNoRevival() {
        var timeline = new VoiceCueTimeline(List.of(
                new VoiceCallCues.Cue(VoiceExpression.Visual.WAVE, 10, 10),
                new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, 30, 30),
                new VoiceCallCues.Cue(VoiceExpression.Visual.WAVE, 30, 30)), 100, voicedEnvelope(5000));
        long first = timeline.cues().get(0).startMillis();
        long second = timeline.cues().get(1).startMillis();
        assertEquals(0, timeline.gestureAt(first).index());
        assertEquals(1, timeline.gestureAt(second).index());
        assertEquals(VoiceExpression.Visual.NOD, timeline.gestureAt(second + 100).action());
        assertNull(timeline.gestureAt(second + 2600));
        var reversed = new VoiceCueTimeline(List.of(
                new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, 10, 10),
                new VoiceCallCues.Cue(VoiceExpression.Visual.WAVE, 30, 30)), 100, voicedEnvelope(5000));
        assertEquals(VoiceExpression.Visual.WAVE, reversed.gestureAt(reversed.cues().get(1).startMillis()).action());
    }
    @Test public void finalWaveUsesAvailableTimeWithoutMovingPriorNod() {
        var items = List.of(new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, 40, 40),
                new VoiceCallCues.Cue(VoiceExpression.Visual.WAVE, 99, 99));
        var ordinary = new VoiceCueTimeline(items, 100, voicedEnvelope(4000));
        assertEquals(1600, ordinary.cues().get(0).startMillis());
        assertEquals(3150, ordinary.cues().get(1).startMillis());
        var shortClip = new VoiceCueTimeline(items, 100, voicedEnvelope(600));
        assertEquals(240, shortClip.cues().get(0).startMillis());
        assertEquals(240, shortClip.cues().get(1).startMillis());
        var onlyWave = new VoiceCueTimeline(List.of(items.get(1)), 100, voicedEnvelope(600));
        assertEquals(0, onlyWave.cues().get(0).startMillis());
    }
    @Test public void exampleScopesAndPlainSpeech() {
        var p = VoiceCallCues.parse("（思考）如果主人想的话，我现在去你那边也不是不行（点头），需要我过去嘛（眯眼笑）。");
        assertEquals("如果主人想的话，我现在去你那边也不是不行，需要我过去嘛。", p.text());
        assertEquals(3, p.cues().size());
        int comma = p.text().lastIndexOf('，');
        assertEquals(new VoiceCallCues.Cue(VoiceExpression.Visual.THINKING, 0, comma + 1), p.cues().get(0));
        assertEquals(new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, comma, comma), p.cues().get(1));
        assertEquals(new VoiceCallCues.Cue(VoiceExpression.Visual.SMILE2, comma + 1, p.text().length() - 1), p.cues().get(2));
        assertEquals("你好（普通括号）", VoiceCallCues.parse("你好（普通括号）").text());
    }
    @Test public void ttsWinsAndIdenticalChatCanTransfer() {
        assertEquals(1, VoiceCallCues.select("（思考）你好。", "你好。").cues().size());
        assertTrue(VoiceCallCues.select("（思考）你好。", "Hello.").cues().isEmpty());
        assertEquals(VoiceExpression.Visual.NOD, VoiceCallCues.select("（思考）你好。", "你好(nod)。").cues().get(0).action());
    }
    @Test public void videoKeepsChatLanguageAndAcceptsMatchingSpeechTags() {
        var translation = VoiceCallCues.selectVideoReply("（点头）你好。", "[curious]Hello.");
        assertEquals("你好。", translation.text());
        assertEquals(VoiceExpression.Visual.NOD, translation.cues().getFirst().action());

        var sameWords = VoiceCallCues.selectVideoReply("（点头）你好。", "[curious]你好。");
        assertEquals("[curious]你好。", sameWords.text());
        assertEquals(VoiceExpression.Visual.NOD, sameWords.cues().getFirst().action());
        assertEquals("[giggles]你好。", VoiceCallCues.selectVideoReply("", "[giggles]你好。").text());
    }
    @Test public void mixedTagsTransferAndToolMerge() {
        var parsed = VoiceCallCues.select("你好（挥手），听清了吗？", "[clears throat]你好，[curious]听清了吗？");
        assertEquals(VoiceExpression.Visual.WAVE, parsed.cues().get(0).action());
        assertEquals(parsed.text().indexOf('，'), parsed.cues().get(0).start());
        var merged = VoiceCallCues.mergeExpression(parsed, VoiceExpression.Visual.NOD);
        assertEquals(2, merged.cues().size());
        assertEquals(1, VoiceCallCues.mergeExpression(parsed, VoiceExpression.Visual.WAVE).cues().size());
        assertTrue(VoiceCallCues.select("你好（挥手）", "[curious]Hello").cues().isEmpty());
        assertEquals(1, VoiceCallCues.project(merged, List.of(merged.text())).get(0).stream()
                .filter(c -> c.action() == VoiceExpression.Visual.NOD).count());
    }
    @Test public void rejectsOnlyExplicitUnsupportedWaveClaimsInVideo() {
        var plain = VoiceCallCues.parse("我正在挥手。");
        assertTrue(VoiceCallCues.unsupportedWaveClaim("我正在挥手。", true, plain, null));
        assertTrue(VoiceCallCues.unsupportedWaveClaim("I am waving.", true, plain, null));
        assertTrue(VoiceCallCues.unsupportedWaveClaim("I'm waving!", true, plain, null));
        assertFalse(VoiceCallCues.unsupportedWaveClaim("I'm waving?", true, plain, null));
        assertFalse(VoiceCallCues.unsupportedWaveClaim("I am not waving.", true, plain, null));
        assertFalse(VoiceCallCues.unsupportedWaveClaim("She is waving.", true, plain, null));
        assertFalse(VoiceCallCues.unsupportedWaveClaim("我正在挥手。", false, plain, null));
        assertFalse(VoiceCallCues.unsupportedWaveClaim("我正在挥手。", true, plain, VoiceExpression.Visual.WAVE));
        assertFalse(VoiceCallCues.unsupportedWaveClaim("你好。", true, plain, null));
    }
    @Test public void projectsAcrossRealPieces() {
        var p = VoiceCallCues.parse("（思考）" + "一".repeat(460) + "（点头）。");
        var pieces = VoiceCallText.split(p.text());
        var projected = VoiceCallCues.project(p, pieces);
        assertEquals(2, projected.size());
        assertEquals(450, projected.get(0).get(0).end());
        assertEquals(VoiceExpression.Visual.NOD, projected.get(1).get(1).action());
    }
    @Test public void longTextReachesLengthValidation() {
        var parsed = VoiceCallCues.parse("（思考）" + "字".repeat(5001));
        assertThrows(IllegalArgumentException.class, () -> VoiceCallText.split(parsed.text()));
    }
    @Test public void gestureAtTrimmedBoundaryIsRetained() {
        var parsed = VoiceCallCues.parse("字".repeat(449) + " （点头）" + "字".repeat(50));
        var pieces = VoiceCallText.split(parsed.text());
        var cues = VoiceCallCues.project(parsed, pieces);
        assertEquals(VoiceExpression.Visual.NOD, cues.get(1).get(0).action());
        assertEquals(0, cues.get(1).get(0).start());
    }
    @Test public void timelineUsesNearbyQuietValleyAndFallback() {
        byte[] pcm = new byte[8000 * 2 * 4];
        for (int i = 0; i < pcm.length / 2; i++) {
            int ms = i * 1000 / 8000;
            short sample = (short) ((ms < 200 || ms >= 3800 || (ms >= 1960 && ms < 2100)) ? 0 : 10000);
            pcm[i * 2] = (byte) sample; pcm[i * 2 + 1] = (byte) (sample >> 8);
        }
        var env = PcmEnvelope.fromPcm(pcm, 8000, 1, false);
        var timeline = new VoiceCueTimeline(List.of(new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, 50, 50)), 100, env);
        assertTrue(timeline.cues().get(0).startMillis() >= 1960);
        assertTrue(timeline.cues().get(0).startMillis() <= 2080);
        var fallback = new VoiceCueTimeline(List.of(new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, 20, 20)), 100, env);
        assertTrue(fallback.cues().get(0).startMillis() < 1500);
    }
    @Test public void supportedTagsUseSpokenWeights() {
        String text = "[clears throat]甲[cough]乙[curious]丙";
        var cues = List.of(new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, text.indexOf("乙"), text.indexOf("乙")));
        var weighted = VoiceCallCues.weight(text, cues);
        assertEquals(7, weighted.length());
        assertEquals(5, weighted.cues().get(0).start());
        assertEquals(2, VoiceCallCues.weight("[gasp]", List.of()).length());
        assertEquals(2, VoiceCallCues.weight("[clears throat]", List.of()).length());
        assertEquals(0, VoiceCallCues.weight("[sad][deep and loud shouting][ Whisper ][ASMR]", List.of()).length());
        assertEquals(3, VoiceCallCues.weight("abc", List.of()).length());
        assertEquals(5, VoiceCallCues.weight("[xyz]", List.of()).length());
    }
    @Test public void ignoresBriefDipsAndKeepsBoundariesOrdered() {
        byte[] pcm = new byte[8000 * 2 * 4];
        for (int i = 0; i < pcm.length / 2; i++) {
            int ms = i * 1000 / 8000;
            boolean quiet = ms < 200 || ms >= 3800 || (ms >= 900 && ms < 940)
                    || (ms >= 1900 && ms < 2020) || (ms >= 2800 && ms < 2920);
            short sample = (short) (quiet ? 0 : 10000);
            pcm[i * 2] = (byte) sample; pcm[i * 2 + 1] = (byte) (sample >> 8);
        }
        var env = PcmEnvelope.fromPcm(pcm, 8000, 1, false);
        var items = List.of(new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, 20, 20),
                new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, 50, 50),
                new VoiceCallCues.Cue(VoiceExpression.Visual.NOD, 75, 75));
        var result = new VoiceCueTimeline(items, 100, env).cues();
        assertTrue(result.get(0).startMillis() < 1500);
        assertTrue(result.get(1).startMillis() >= 1900 && result.get(1).startMillis() < 2020);
        assertTrue(result.get(2).startMillis() >= 2800 && result.get(2).startMillis() < 2920);
        assertTrue(result.get(0).startMillis() <= result.get(1).startMillis());
        assertTrue(result.get(1).startMillis() <= result.get(2).startMillis());
    }
}
