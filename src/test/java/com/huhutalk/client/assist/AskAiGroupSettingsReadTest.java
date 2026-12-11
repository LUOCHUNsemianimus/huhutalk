package com.huhutalk.client.assist;

import com.huhutalk.client.assist.AskAiGroupSettingsRead.Attempt;
import com.huhutalk.client.assist.AskAiGroupSettingsRead.Fact;
import com.huhutalk.client.assist.AskAiGroupSettingsRead.Outcome;
import com.huhutalk.client.assist.AskAiGroupSettingsRead.Result;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.phone.pages.ManualTextSource;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 纯 Java 适配器测试：不启动 Minecraft，不发送网络包，不使用真实 API。
 *
 * <p>合成会话、页面作用域与群 UUID 代表一次按次只读尝试；回执直接用既有
 * {@link GroupTextSchedulingPayloads.Result} 构造，覆盖允许、拒绝、缺频道、失败、迟到和
 * 会话/目标变化。事实渲染使用随包 zh_cn/en_us 语言 JSON（{@link ManualTextSource#shippedText}），
 * 因此可以断言实际发给模型的中文/英文文案、占位符填充与“只投影所问字段”的边界。</p>
 */
public class AskAiGroupSettingsReadTest {
    private static final UUID GROUP = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID OTHER_GROUP = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String SESSION = "synthetic-connection|synthetic-level|synthetic-player";
    private static final String SCOPE = "group:" + GROUP;
    private static final String PARTICIPANTS_INTRO_ZH = "本群当前保存的文字调度设置（本次读取）：";
    private static final String PARTICIPANTS_INTRO_EN =
            "This group's saved text scheduling settings (read for this question):";

    @Test public void memberReadProjectsOnlyTheRequestedGroupFields() {
        var attempt = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        var text = new RecordingText("zh_cn");
        Result result = AskAiGroupSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(attempt, snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, false)), null,
                "这个群有几个女仆可以参与？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertTrue(result.hasFacts());
        assertEquals(List.of(Fact.PARTICIPANTS), result.selected());
        assertEquals(PARTICIPANTS_INTRO_ZH + "\n" + "手动模式保存的人数上限：3 位女仆。智能安排不受此值限制。", result.facts());
        // renderFacts 先逐条渲染事实行，最后渲染总览标题行。
        assertEquals(List.of("gui.huhutalk.ask_ai.group_fact.participants",
                "gui.huhutalk.ask_ai.group_facts_intro"), text.keys());
        // 只投影所问字段：不带回复数、来源、启用/禁用等其他群状态或原始键名。
        assertFalse(result.facts().contains("手动模式保存的每人回复上限"));
        assertFalse(result.facts().contains("设置来源"));
        assertFalse(result.facts().contains("已启用"));
        assertFalse(result.facts().contains("已禁用"));
        assertFalse(result.facts().contains("gui.huhutalk."));
        assertFalse(result.facts().contains("%s"));
    }

    @Test public void secondAttemptForTheSameGroupTakesTheNewSnapshot() {
        var text = new RecordingText("zh_cn");
        var first = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        Result firstResult = AskAiGroupSettingsRead.accept(first, first, SESSION, SCOPE,
                ok(first, snapshot(2, 1, TextProfileSource.GROUP_OVERRIDE, false)), null,
                "每位女仆最多回复几次？", text);
        assertEquals(Outcome.OK, firstResult.outcome());
        assertEquals(PARTICIPANTS_INTRO_ZH + "\n" + "手动模式保存的每人回复上限：1 次。智能安排不受此值限制。", firstResult.facts());

        var second = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        assertNotEquals(first.id(), second.id());
        assertNotEquals(first.requestId(), second.requestId());
        Result secondResult = AskAiGroupSettingsRead.accept(second, second, SESSION, SCOPE,
                ok(second, snapshot(5, 3, TextProfileSource.WORLD_DEFAULT, true)), null,
                "每位女仆最多回复几次？", text);
        assertEquals(Outcome.OK, secondResult.outcome());
        assertEquals(PARTICIPANTS_INTRO_ZH + "\n" + "手动模式保存的每人回复上限：3 次。智能安排不受此值限制。", secondResult.facts());
        assertNotEquals(firstResult.facts(), secondResult.facts());
        assertFalse(secondResult.facts().contains("1 次"));
    }

    @Test public void shortFollowUpReusesOnlyTheConfirmedIntent() {
        var text = new RecordingText("zh_cn");
        var first = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        Result firstResult = AskAiGroupSettingsRead.accept(first, first, SESSION, SCOPE,
                ok(first, snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, false)), null,
                "这个群有几个女仆可以参与？", text);
        assertEquals(List.of(Fact.PARTICIPANTS), firstResult.selected());

        var followUp = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        Result reused = AskAiGroupSettingsRead.accept(followUp, followUp, SESSION, SCOPE,
                ok(followUp, snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, false)), null,
                "还有呢？", text, firstResult.selected());
        assertEquals(Outcome.OK, reused.outcome());
        assertEquals(List.of(Fact.PARTICIPANTS), reused.selected());
        assertEquals(PARTICIPANTS_INTRO_ZH + "\n" + "手动模式保存的人数上限：3 位女仆。智能安排不受此值限制。", reused.facts());
        assertFalse(reused.facts().contains("手动模式保存的每人回复上限"));
        assertFalse(reused.facts().contains("设置来源"));
        assertFalse(reused.facts().contains("已启用"));
        assertFalse(reused.facts().contains("已禁用"));

        // 没有已确认的字段意图时，短续问不猜测主题，也不附任何群设置事实。
        var bare = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        var bareText = new RecordingText("zh_cn");
        Result bareResult = AskAiGroupSettingsRead.accept(bare, bare, SESSION, SCOPE,
                ok(bare, snapshot(5, 3, TextProfileSource.GROUP_OVERRIDE, false)), null,
                "还有呢？", bareText, List.of());
        assertEquals(Outcome.OK, bareResult.outcome());
        assertEquals(List.of(), bareResult.selected());
        assertFalse(bareResult.hasFacts());
        assertEquals("", bareResult.facts());
        assertTrue(bareText.keys().isEmpty());
    }

    @Test public void unrelatedOrUnscopedGenericQuestionsCarryNoFacts() {
        var text = new RecordingText("zh_cn");
        for (String question : List.of("今天天气怎么样？", "默认开启吗？")) {
            assertEquals(List.of(), AskAiGroupSettingsRead.selectFacts(question));
            var attempt = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
            Result result = AskAiGroupSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                    ok(attempt, snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, false)), null,
                    question, text);
            // 每问仍重新授权读取，但无关问题不会退化成整套设置。
            assertEquals(Outcome.OK, result.outcome());
            assertEquals(List.of(), result.selected());
            assertFalse(result.hasFacts());
            assertEquals("", result.facts());
        }
        assertTrue(text.keys().isEmpty());
    }

    @Test public void deniedMissingChannelAndFailuresCarryNoFacts() {
        var text = new RecordingText("zh_cn");
        var live = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        var missing = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, false);

        assertNoFacts(Outcome.MISSING_CHANNEL, AskAiGroupSettingsRead.accept(missing, missing,
                SESSION, SCOPE, null, null, "这个群有几个女仆可以参与？", text));
        // 拒绝回执即使意外带快照也不能产生事实。
        assertNoFacts(Outcome.UNAVAILABLE, AskAiGroupSettingsRead.accept(live, live, SESSION, SCOPE,
                new GroupTextSchedulingPayloads.Result(live.requestId(), GROUP, Status.DENIED,
                        snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, false), false),
                null, "这个群有几个女仆可以参与？", text));
        assertNoFacts(Outcome.STORAGE_ERROR, AskAiGroupSettingsRead.accept(live, live, SESSION, SCOPE,
                receipt(live, Status.ERROR), null, "这个群有几个女仆可以参与？", text));
        assertNoFacts(Outcome.INVALID, AskAiGroupSettingsRead.accept(live, live, SESSION, SCOPE,
                receipt(live, Status.INVALID), null, "这个群有几个女仆可以参与？", text));
        assertNoFacts(Outcome.FAILED, AskAiGroupSettingsRead.accept(live, live, SESSION, SCOPE,
                receipt(live, Status.CONFLICT), null, "这个群有几个女仆可以参与？", text));
        assertNoFacts(Outcome.FAILED, AskAiGroupSettingsRead.accept(live, live, SESSION, SCOPE,
                receipt(live, Status.BUSY), null, "这个群有几个女仆可以参与？", text));
        // OK 但没有快照、回执缺失或超时失败，都不能拿上一份设置或群历史补位。
        assertNoFacts(Outcome.FAILED, AskAiGroupSettingsRead.accept(live, live, SESSION, SCOPE,
                receipt(live, Status.OK), null, "这个群有几个女仆可以参与？", text));
        assertNoFacts(Outcome.FAILED, AskAiGroupSettingsRead.accept(live, live, SESSION, SCOPE,
                null, null, "这个群有几个女仆可以参与？", text));
        assertNoFacts(Outcome.FAILED, AskAiGroupSettingsRead.accept(live, live, SESSION, SCOPE,
                ok(live, snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, false)),
                new IllegalStateException("Group text settings receipt timed out"),
                "这个群有几个女仆可以参与？", text));
        assertTrue(text.keys().isEmpty());

        assertEquals("", AskAiGroupSettingsRead.statusKey(Outcome.OK));
        assertEquals("", AskAiGroupSettingsRead.statusKey(Outcome.LATE));
        assertEquals("group_read_missing_channel", AskAiGroupSettingsRead.statusKey(Outcome.MISSING_CHANNEL));
        assertEquals("group_read_failed", AskAiGroupSettingsRead.statusKey(Outcome.FAILED));
        assertEquals("group_read_unavailable", AskAiGroupSettingsRead.statusKey(Outcome.UNAVAILABLE));
        assertEquals("group_read_storage_error", AskAiGroupSettingsRead.statusKey(Outcome.STORAGE_ERROR));
        assertEquals("group_read_invalid", AskAiGroupSettingsRead.statusKey(Outcome.INVALID));
        assertEquals("group_read_session_lost", AskAiGroupSettingsRead.statusKey(Outcome.SESSION_LOST));
    }

    @Test public void staleWrongIdWrongGroupWrongSessionAndWrongTargetAreRejected() {
        var text = new RecordingText("zh_cn");
        var first = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        var second = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        var current = snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, false);
        String question = "这个群有几个女仆可以参与？";

        // 旧尝试（页面已经换了新的票据）迟到。
        Result late = AskAiGroupSettingsRead.accept(first, second, SESSION, SCOPE,
                ok(first, current), null, question, text);
        assertEquals(Outcome.LATE, late.outcome());
        assertNoFacts(late);

        // 回执自己的请求 ID 与尝试不一致。
        Result wrongId = AskAiGroupSettingsRead.accept(first, first, SESSION, SCOPE,
                new GroupTextSchedulingPayloads.Result(UUID.randomUUID(), GROUP, Status.OK, current, false),
                null, question, text);
        assertEquals(Outcome.LATE, wrongId.outcome());
        assertNoFacts(wrongId);

        // 回执属于另一个群。
        Result wrongGroup = AskAiGroupSettingsRead.accept(first, first, SESSION, SCOPE,
                new GroupTextSchedulingPayloads.Result(first.requestId(), OTHER_GROUP, Status.OK, current, false),
                null, question, text);
        assertEquals(Outcome.LATE, wrongGroup.outcome());
        assertNoFacts(wrongGroup);

        // 连接/存档/玩家变化。
        Result lostSession = AskAiGroupSettingsRead.accept(first, first,
                "other-connection|other-level|other-player", SCOPE, ok(first, current), null, question, text);
        assertEquals(Outcome.SESSION_LOST, lostSession.outcome());
        assertNoFacts(lostSession);

        // 页面目标变成了另一个群。
        Result lostTarget = AskAiGroupSettingsRead.accept(first, first, SESSION,
                "group:" + OTHER_GROUP, ok(first, current), null, question, text);
        assertEquals(Outcome.SESSION_LOST, lostTarget.outcome());
        assertNoFacts(lostTarget);

        assertTrue(text.keys().isEmpty());

        // 同一票据、同一会话、同一目标仍然接受。
        Result accepted = AskAiGroupSettingsRead.accept(first, first, SESSION, SCOPE,
                ok(first, current), null, question, text);
        assertEquals(Outcome.OK, accepted.outcome());
        assertEquals(PARTICIPANTS_INTRO_ZH + "\n" + "手动模式保存的人数上限：3 位女仆。智能安排不受此值限制。", accepted.facts());
    }

    @Test public void explicitOverviewRendersAllPackagedEnglishFacts() {
        var attempt = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        var text = new RecordingText("en_us");
        Result result = AskAiGroupSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(attempt, snapshot(4, 2, TextProfileSource.GROUP_OVERRIDE, false)), null,
                "公开群文字设置是什么？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertEquals(List.of(Fact.values()), result.selected());
        assertEquals(PARTICIPANTS_INTRO_EN + "\n"
                + "Saved manual participant limit: 4 maids. Smart mode is independent of this limit.\n"
                + "Saved manual reply limit: 2 per maid. Smart mode is independent of this limit.\n"
                + "Settings source: Group override.\n"
                + "Group text scheduling is currently enabled.", result.facts());
        assertFalse(result.facts().contains("gui.huhutalk."));
        assertFalse(result.facts().contains("%s"));
    }

    @Test public void disableQuestionProjectsOnlyTheDisabledFact() {
        var text = new RecordingText("zh_cn");
        var disabledAttempt = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        Result disabled = AskAiGroupSettingsRead.accept(disabledAttempt, disabledAttempt, SESSION, SCOPE,
                ok(disabledAttempt, snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, true)), null,
                "这个群的文字调度是不是关闭了？", text);
        assertEquals(Outcome.OK, disabled.outcome());
        assertEquals(List.of(Fact.DISABLED), disabled.selected());
        assertEquals(PARTICIPANTS_INTRO_ZH + "\n" + "本群文字调度当前已禁用。", disabled.facts());
        assertFalse(disabled.facts().contains("参与人数上限"));
        assertFalse(disabled.facts().contains("手动模式保存的每人回复上限"));
        assertFalse(disabled.facts().contains("设置来源"));

        var enabledAttempt = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        Result enabled = AskAiGroupSettingsRead.accept(enabledAttempt, enabledAttempt, SESSION, SCOPE,
                ok(enabledAttempt, snapshot(3, 2, TextProfileSource.GROUP_OVERRIDE, false)), null,
                "这个群的文字调度可以开启吗？", text);
        assertEquals(Outcome.OK, enabled.outcome());
        assertEquals(List.of(Fact.DISABLED), enabled.selected());
        assertEquals(PARTICIPANTS_INTRO_ZH + "\n" + "本群文字调度当前已启用。", enabled.facts());
    }

    @Test public void sourceQuestionProjectsOnlyTheNestedPackagedSourceLabel() {
        var attempt = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        var text = new RecordingText("zh_cn");
        Result result = AskAiGroupSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                ok(attempt, snapshot(3, 2, TextProfileSource.WORLD_DEFAULT, false)), null,
                "这个群的文字调度会继承世界默认吗？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertEquals(List.of(Fact.SOURCE), result.selected());
        assertEquals(PARTICIPANTS_INTRO_ZH + "\n" + "设置来源：世界默认。", result.facts());
        assertFalse(result.facts().contains("参与人数上限"));
        assertFalse(result.facts().contains("手动模式保存的每人回复上限"));
        assertFalse(result.facts().contains("已启用"));
        assertFalse(result.facts().contains("已禁用"));
        // 来源标签本身也是一层随包翻译，未解析的键名不会流入事实。
        assertFalse(result.facts().contains("gui.huhutalk."));
    }

    @Test public void requestRefusesWithoutASessionInsteadOfSending() {
        var attempt = AskAiGroupSettingsRead.begin(GROUP, SESSION, SCOPE, true);
        assertThrows(IllegalStateException.class, () -> AskAiGroupSettingsRead.request(null, attempt));
        assertThrows(IllegalStateException.class, () -> AskAiGroupSettingsRead.request(null, null));
    }

    private static void assertNoFacts(Outcome expected, Result result) {
        assertEquals(expected, result.outcome());
        assertNoFacts(result);
    }

    private static void assertNoFacts(Result result) {
        assertFalse(result.hasFacts());
        assertEquals("", result.facts());
        assertTrue(result.selected().isEmpty());
    }

    private static GroupTextSchedulingPayloads.Result ok(Attempt attempt, TextProfileSnapshot snapshot) {
        return new GroupTextSchedulingPayloads.Result(attempt.requestId(), attempt.group(), Status.OK,
                snapshot, false);
    }

    private static GroupTextSchedulingPayloads.Result receipt(Attempt attempt, Status status) {
        return new GroupTextSchedulingPayloads.Result(attempt.requestId(), attempt.group(), status, null, false);
    }

    private static TextProfileSnapshot snapshot(int participants, int replies, TextProfileSource source,
                                                boolean disabled) {
        return new TextProfileSnapshot(new TextProfile(participants, replies), source, disabled);
    }

    /** 用随包语言 JSON 渲染事实并记录实际用到的语言键，避免测试依赖 Minecraft 的 I18n。 */
    private static final class RecordingText implements AskAiGroupSettingsRead.Text {
        private final String locale;
        private final List<String> keys = new ArrayList<>();

        RecordingText(String locale) {
            this.locale = locale;
        }

        @Override public String tr(String key, Object... args) {
            keys.add(key);
            return AskAiGroupSettingsRead.fillShipped(ManualTextSource.shippedText(locale, key), args);
        }

        List<String> keys() {
            return keys;
        }
    }
}
