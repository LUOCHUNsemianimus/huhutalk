package com.huhutalk.client.assist;

import com.huhutalk.client.assist.AskAiMaidVoiceRead.Outcome;
import com.huhutalk.client.assist.AskAiMaidVoiceRead.Result;
import com.huhutalk.client.assist.AskAiMaidVoiceRead.Source;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.common.voice.VoiceSettingsProtocol.CredentialMode;
import com.huhutalk.common.voice.VoiceSettingsProtocol.Entry;
import com.huhutalk.common.voice.VoiceSettingsProtocol.VoiceKind;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.phone.pages.ManualTextSource;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * 纯 Java 适配器测试：不启动 Minecraft，不发送语音请求，不使用真实凭据。
 *
 * <p>合成快照覆盖：授权拒绝但服务端仍返回 OK 快照、独立配置下不泄露 workspace/凭据/指令/音色库、
 * 本人覆盖/全局默认/平台默认的来源判定、无效音色、迟到回执、会话变化、超时失败，以及
 * “当前音色状态”与“设计/克隆/绑定教学”之间的读取阈值。事实渲染既核对语言键，也核对 jar 内
 * 随包中文/英文文案。</p>
 */
public class AskAiMaidVoiceReadTest {
    private static final String SESSION = "connection|level|player";
    private static final String SCOPE = "maid:maid-a";
    private static final String OWN_VOICE = "voice-own-1";
    private static final String GLOBAL_VOICE = "voice-global-1";

    @Test public void authorizedReadProjectsTheEffectiveVoiceAndOwnOverride() {
        var attempt = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        Result result = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(snapshot(OWN_VOICE, GLOBAL_VOICE, OWN_VOICE, true)), null,
                "她现在用的谁的声音？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertTrue(result.hasFacts());
        assertTrue(result.facts().contains("gui.huhutalk.ask_ai.maid_voice_fact.effective[" + OWN_VOICE + "]"));
        assertTrue(result.facts().contains("gui.huhutalk.ask_ai.maid_voice_fact.own_override"));
        assertFalse(result.facts().contains("maid_voice_fact.global_default"));
        assertFalse(result.facts().contains("maid_voice_fact.provider_default"));
    }

    @Test public void authorizationDenialStillOkSnapshotNeverBecomesTargetFacts() {
        // 服务端在 canEditMaid=false 时仍返回 OK，并填入平台默认数据；这绝不能当成目标女仆事实。
        var attempt = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        var defaultOnly = snapshot("", VoiceIds.DEFAULT_VOICE, VoiceIds.DEFAULT_VOICE, false);
        Result result = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(defaultOnly), null, "她的音色覆盖了吗？", text);

        assertEquals(Outcome.NOT_AUTHORIZED, result.outcome());
        assertFalse(result.hasFacts());
        assertEquals("", result.facts());
        assertTrue(text.keys().isEmpty());
        assertEquals("maid_voice_read_not_authorized", AskAiMaidVoiceRead.statusKey(result.outcome()));
    }

    @Test public void independentConfigExposesNoWorkspaceCredentialsInstructionsOrLibrary() {
        var library = List.of(new Entry("lib-secret-voice", "target-model-secret", "pref",
                VoiceKind.CLONED, 1700000000000L));
        var snapshot = new VoiceSettingsProtocol.Snapshot(CredentialMode.INDEPENDENT, true,
                "workspace-secret", GLOBAL_VOICE, "default-instruction-secret", "", GLOBAL_VOICE,
                "maid-instruction-secret", "effective-instruction-secret", true, true, library);
        var attempt = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        Result result = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(snapshot), null, "她的音色默认是什么？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertTrue(result.facts().contains("maid_voice_fact.global_default"));
        for (String secret : List.of("workspace-secret", "default-instruction-secret",
                "maid-instruction-secret", "effective-instruction-secret", "lib-secret-voice",
                "target-model-secret", "independent", "api")) {
            assertFalse("事实不应包含敏感字段: " + secret, result.facts().toLowerCase().contains(secret));
        }
    }

    @Test public void sourceIsClaimedOnlyWhereTheSnapshotProvesIt() {
        var text = new RecordingText();
        assertEquals(Source.OWN_OVERRIDE, sourceOf(OWN_VOICE, GLOBAL_VOICE, OWN_VOICE, text));
        assertEquals(Source.GLOBAL_DEFAULT, sourceOf("", GLOBAL_VOICE, GLOBAL_VOICE, text));
        assertEquals(Source.PROVIDER_DEFAULT, sourceOf("", VoiceIds.DEFAULT_VOICE,
                VoiceIds.DEFAULT_VOICE, text));

        // 覆盖值与有效音色互相矛盾时，不猜测来源，只报告已校验的有效音色字面量。
        var attempt = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        Result inconsistent = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(snapshot(OWN_VOICE, GLOBAL_VOICE, GLOBAL_VOICE, true)), null,
                "她的音色当前用的是哪个？", text);
        assertEquals(Outcome.OK, inconsistent.outcome());
        assertTrue(inconsistent.facts().contains("maid_voice_fact.effective[" + GLOBAL_VOICE + "]"));
        assertFalse(inconsistent.facts().contains("maid_voice_fact.own_override"));
        assertFalse(inconsistent.facts().contains("maid_voice_fact.global_default"));
    }

    @Test public void invalidVoiceIdentifierIsRejectedInsteadOfRendered() {
        var invalid = snapshot("", GLOBAL_VOICE, "not a voice id", true);
        var attempt = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        Result result = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(invalid), null, "她的音色当前是什么？", text);

        assertEquals(Outcome.INVALID, result.outcome());
        assertFalse(result.hasFacts());
        assertEquals("", result.facts());
        assertEquals("maid_voice_read_invalid", AskAiMaidVoiceRead.statusKey(result.outcome()));
    }

    @Test public void lateSessionAndTimeoutAttemptsCarryNoFacts() {
        var first = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        var second = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        var okRead = ok(snapshot(OWN_VOICE, GLOBAL_VOICE, OWN_VOICE, true));
        var text = new RecordingText();

        Result late = AskAiMaidVoiceRead.accept(first, second, SESSION, SCOPE, okRead, null,
                "她的音色当前是什么？", text);
        assertEquals(Outcome.LATE, late.outcome());
        assertFalse(late.hasFacts());

        Result session = AskAiMaidVoiceRead.accept(first, first, "other|level|player", SCOPE, okRead, null,
                "她的音色当前是什么？", text);
        assertEquals(Outcome.SESSION_LOST, session.outcome());
        assertFalse(session.hasFacts());

        Result scope = AskAiMaidVoiceRead.accept(first, first, SESSION, "maid:maid-b", okRead, null,
                "她的音色当前是什么？", text);
        assertEquals(Outcome.SESSION_LOST, scope.outcome());
        assertFalse(scope.hasFacts());

        Result timeout = AskAiMaidVoiceRead.accept(first, first, SESSION, SCOPE, null,
                new IllegalStateException("voice settings snapshot timed out"), "她的音色当前是什么？", text);
        assertEquals(Outcome.FAILED, timeout.outcome());
        assertFalse(timeout.hasFacts());
        assertEquals("", timeout.facts());
    }

    @Test public void explicitOwnershipAndChannelFailuresAreRetryableLocalMessages() {
        var attempt = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();

        Result forbidden = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                VoiceSettingsClient.Reply.error(VoiceException.Code.OWNERSHIP), null,
                "她的音色覆盖了吗？", text);
        assertEquals(Outcome.NOT_AUTHORIZED, forbidden.outcome());
        assertFalse(forbidden.hasFacts());

        Result timedOutReply = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                VoiceSettingsClient.Reply.error(VoiceException.Code.TIMEOUT), null,
                "她的音色覆盖了吗？", text);
        assertEquals(Outcome.FAILED, timedOutReply.outcome());
        assertFalse(timedOutReply.hasFacts());

        var missing = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, false);
        Result channel = AskAiMaidVoiceRead.accept(missing, missing, SESSION, SCOPE, null, null,
                "她的音色覆盖了吗？", text);
        assertEquals(Outcome.MISSING_CHANNEL, channel.outcome());
        assertFalse(channel.hasFacts());

        assertEquals("", AskAiMaidVoiceRead.statusKey(Outcome.OK));
        assertEquals("", AskAiMaidVoiceRead.statusKey(Outcome.LATE));
        assertNotEquals(AskAiMaidVoiceRead.statusKey(Outcome.NOT_AUTHORIZED),
                AskAiMaidVoiceRead.statusKey(Outcome.FAILED));
        assertNotEquals(AskAiMaidVoiceRead.statusKey(Outcome.FAILED),
                AskAiMaidVoiceRead.statusKey(Outcome.INVALID));
    }

    @Test public void voiceStateQuestionsTriggerWhileHowToDesignCloneBindDoesNot() {
        assertTrue(AskAiMaidVoiceRead.wantsState("她现在用的谁的声音？"));
        assertTrue(AskAiMaidVoiceRead.wantsState("她的音色当前是什么？"));
        assertTrue(AskAiMaidVoiceRead.wantsState("她有没有音色覆盖？"));
        assertTrue(AskAiMaidVoiceRead.wantsState("为什么她的音色没生效？"));
        assertTrue(AskAiMaidVoiceRead.wantsState("whose voice does she use?"));
        assertTrue(AskAiMaidVoiceRead.wantsState("is there a voice override for her?"));

        assertFalse(AskAiMaidVoiceRead.wantsState("怎么设计音色？"));
        assertFalse(AskAiMaidVoiceRead.wantsState("如何克隆一个音色？"));
        assertFalse(AskAiMaidVoiceRead.wantsState("怎么绑定女仆音色？"));
        assertFalse(AskAiMaidVoiceRead.wantsState("怎么换音色？"));
        assertFalse(AskAiMaidVoiceRead.wantsState("怎么配置语音站点？"));
        assertFalse(AskAiMaidVoiceRead.wantsState("她的社交设置是什么？"));

        // 语音短续问意图与社交意图分开：只有上一轮确认过语音主题时才继续读取。
        assertTrue(AskAiMaidVoiceRead.isShortFollowUp("还有呢？"));
        assertTrue(AskAiMaidVoiceRead.wantsRead("还有呢？", true));
        assertFalse(AskAiMaidVoiceRead.wantsRead("还有呢？", false));
        assertFalse(AskAiMaidVoiceRead.wantsRead("她外出会打断工作吗？", true));
    }

    @Test public void shippedLabelsRenderTheEffectiveVoiceWithoutRawKeys() {
        var snapshot = snapshot(OWN_VOICE, GLOBAL_VOICE, OWN_VOICE, true);
        var attempt = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        var text = (AskAiMaidVoiceRead.Text) (key, args) -> AskAiMaidVoiceRead.fillShipped(
                ManualTextSource.shippedText("zh_cn", key), args);
        Result result = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(snapshot), null, "她的音色当前是什么？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertFalse(result.facts().contains("gui.huhutalk."));
        assertTrue(result.facts().contains("当前保存的有效音色 ID：" + OWN_VOICE));
        assertTrue(result.facts().contains("自己的覆盖设置"));
    }

    private static Source sourceOf(String maidVoice, String defaultVoice, String effective,
                                   AskAiMaidVoiceRead.Text text) {
        var attempt = AskAiMaidVoiceRead.begin("maid-a", SESSION, SCOPE, true);
        Result result = AskAiMaidVoiceRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(snapshot(maidVoice, defaultVoice, effective, true)), null,
                "她的音色当前是什么？", text);
        assertEquals(Outcome.OK, result.outcome());
        if (result.facts().contains("maid_voice_fact.own_override")) return Source.OWN_OVERRIDE;
        if (result.facts().contains("maid_voice_fact.global_default")) return Source.GLOBAL_DEFAULT;
        if (result.facts().contains("maid_voice_fact.provider_default")) return Source.PROVIDER_DEFAULT;
        return null;
    }

    private static VoiceSettingsClient.Reply ok(VoiceSettingsProtocol.Snapshot snapshot) {
        return VoiceSettingsClient.Reply.snapshot(snapshot);
    }

    private static VoiceSettingsProtocol.Snapshot snapshot(String maidVoice, String defaultVoice,
                                                           String effectiveVoice, boolean canEditMaid) {
        return new VoiceSettingsProtocol.Snapshot(CredentialMode.LEGACY_ALIYUN, false,
                "", defaultVoice, "", maidVoice, effectiveVoice, "", "",
                true, canEditMaid, List.of());
    }

    /** 记录渲染键，并避免测试依赖 Minecraft 的 I18n。 */
    private static final class RecordingText implements AskAiMaidVoiceRead.Text {
        private final List<String> keys = new ArrayList<>();

        @Override public String tr(String key, Object... args) {
            keys.add(key);
            var out = new StringBuilder(key);
            if (args.length > 0) {
                out.append('[');
                for (int index = 0; index < args.length; index++) {
                    if (index > 0) out.append(',');
                    out.append(args[index]);
                }
                out.append(']');
            }
            return out.toString();
        }

        List<String> keys() {
            return keys;
        }
    }
}
