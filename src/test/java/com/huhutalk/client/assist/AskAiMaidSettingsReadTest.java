package com.huhutalk.client.assist;

import com.huhutalk.client.assist.AskAiMaidSettingsRead.Fact;
import com.huhutalk.client.assist.AskAiMaidSettingsRead.Outcome;
import com.huhutalk.client.assist.AskAiMaidSettingsRead.Result;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.Effective;
import com.huhutalk.core.social.SocialPolicyStore.Preferences;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import com.huhutalk.phone.pages.ManualTextSource;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * 纯 Java 适配器测试：不启动 Minecraft，不发送网络包。合成快照、会话标识和回执覆盖
 * 允许列表、归属校验、每次提问新回执、迟到回执和失败无事实。
 */
public class AskAiMaidSettingsReadTest {
    private static final String SESSION = "connection|level|player";
    private static final String SCOPE = "maid:maid-a";

    private static final Set<String> ALLOWED_KEYS = Set.of(
            "gui.huhutalk.ask_ai.maid_facts_intro",
            "gui.huhutalk.ask_ai.maid_fact.social",
            "gui.huhutalk.ask_ai.maid_fact.private_chat",
            "gui.huhutalk.ask_ai.maid_fact.space_post",
            "gui.huhutalk.ask_ai.maid_fact.space_interaction",
            "gui.huhutalk.ask_ai.maid_fact.outing",
            "gui.huhutalk.ask_ai.maid_fact.pause_work",
            "gui.huhutalk.ask_ai.maid_fact.sharing",
            "gui.huhutalk.ask_ai.maid_fact.outlet",
            "gui.huhutalk.ask_ai.setting_on",
            "gui.huhutalk.ask_ai.setting_off",
            "gui.huhutalk.social.sharing_-1",
            "gui.huhutalk.social.sharing_0",
            "gui.huhutalk.social.sharing_1",
            "gui.huhutalk.social.outlet_-1",
            "gui.huhutalk.social.outlet_0",
            "gui.huhutalk.social.outlet_1",
            "gui.huhutalk.social.interaction_off",
            "gui.huhutalk.social.interaction_comment",
            "gui.huhutalk.social.interaction_comment_and_reply");

    @Test public void ownerReadProjectsOnlyTheAllowedMaidFields() {
        var snapshot = snapshot(true, false, false, true, false, true, true, false, false, true, false, 1, -1);
        var attempt = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        Result result = AskAiMaidSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshot), null, "她可以怎样主动联系我？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertTrue(result.hasFacts());
        assertTrue(result.facts().contains("gui.huhutalk.ask_ai.maid_fact.social["
                + "gui.huhutalk.ask_ai.setting_off,gui.huhutalk.ask_ai.setting_off]"));
        assertTrue(result.facts().contains("gui.huhutalk.ask_ai.maid_fact.private_chat["
                + "gui.huhutalk.ask_ai.setting_on,gui.huhutalk.ask_ai.setting_on]"));
        assertTrue(ALLOWED_KEYS.containsAll(text.keys()));
        assertFalse(result.facts().contains("owner"));
        assertFalse(result.facts().contains("world"));
    }

    @Test public void nonOwnerAndRefusalsCarryNoFacts() {
        var attempt = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        for (Status status : new Status[]{Status.UNAVAILABLE, Status.FORBIDDEN, Status.STORAGE_ERROR,
                Status.INVALID}) {
            Result result = AskAiMaidSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                    new Receipt(UUID.randomUUID(), status, null), null, "她的设置是什么？", text);
            assertNotEquals(Outcome.OK, result.outcome());
            assertFalse(result.hasFacts());
            assertEquals("", result.facts());
        }
        assertEquals(Outcome.UNAVAILABLE, AskAiMaidSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.UNAVAILABLE, null), null, "她的设置是什么？", text)
                .outcome());
        assertTrue(text.keys().isEmpty());
    }

    @Test public void eachQuestionAndRetryUsesANewReceiptAndLateOnesAreDiscarded() {
        var first = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        var second = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        assertNotEquals(first.id(), second.id());

        var text = new RecordingText();
        Result late = AskAiMaidSettingsRead.accept(first, second, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(-1)), null, "她更喜欢在哪里分享？", text);
        assertEquals(Outcome.LATE, late.outcome());
        assertFalse(late.hasFacts());
        assertEquals(List.of(), late.selected());
        assertEquals("", late.facts());

        Result current = AskAiMaidSettingsRead.accept(second, second, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(1)), null, "她更喜欢在哪里分享？", text);
        assertEquals(Outcome.OK, current.outcome());
        assertTrue(current.facts().contains("gui.huhutalk.social.outlet_1"));
        assertFalse(current.facts().contains("gui.huhutalk.social.outlet_-1"));
    }

    @Test public void shortFollowUpReusesOnlyTheConfirmedFieldIntent() {
        var text = new RecordingText();
        var first = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        Result firstResult = AskAiMaidSettingsRead.accept(first, first, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(0)), null,
                "她外出会打断工作吗？", text);
        assertEquals(Outcome.OK, firstResult.outcome());
        assertEquals(List.of(Fact.OUTING, Fact.PAUSE_WORK), firstResult.selected());

        var followUp = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        Result reused = AskAiMaidSettingsRead.accept(followUp, followUp, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(1)), null,
                "还有呢？", text, firstResult.selected());
        assertEquals(Outcome.OK, reused.outcome());
        assertEquals(List.of(Fact.OUTING, Fact.PAUSE_WORK), reused.selected());
        assertTrue(reused.facts().contains("maid_fact.outing"));
        assertTrue(reused.facts().contains("maid_fact.pause_work"));
        assertFalse(reused.facts().contains("maid_fact.social"));
        assertFalse(reused.facts().contains("maid_fact.sharing"));
    }

    @Test public void shortFollowUpWithoutConfirmedIntentCarriesNoFacts() {
        var attempt = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        Result result = AskAiMaidSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(0)), null,
                "还有呢？", text, List.of());

        // 每问仍重新授权读取，但没有已确认的字段意图时不猜测主题，也不附社交事实。
        assertEquals(Outcome.OK, result.outcome());
        assertEquals(List.of(), result.selected());
        assertFalse(result.hasFacts());
        assertEquals("", result.facts());
        assertTrue(text.keys().isEmpty());
    }

    @Test public void unrelatedQuestionCarriesNoMaidSocialFacts() {
        var attempt = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        Result result = AskAiMaidSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(1)), null,
                "今天天气怎么样？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertEquals(List.of(), AskAiMaidSettingsRead.selectFacts("今天天气怎么样？"));
        assertFalse(result.hasFacts());
        assertEquals("", result.facts());
        assertTrue(result.selected().isEmpty());
        assertTrue(text.keys().isEmpty());
    }

    @Test public void unrelatedQuestionsDoNotReuseConfirmedIntentEvenWithFollowUpWords() {
        var text = new RecordingText();
        var prior = List.of(Fact.OUTING, Fact.PAUSE_WORK);
        var first = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        Result chinese = AskAiMaidSettingsRead.accept(first, first, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(0)), null,
                "怎么换音色呢？", text, prior);
        assertEquals(Outcome.OK, chinese.outcome());
        assertEquals(List.of(), chinese.selected());
        assertFalse(chinese.hasFacts());
        assertEquals("", chinese.facts());
        assertTrue(text.keys().isEmpty());

        var second = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        Result english = AskAiMaidSettingsRead.accept(second, second, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(0)), null,
                "Can I also change her voice?", text, prior);
        assertEquals(Outcome.OK, english.outcome());
        assertEquals(List.of(), english.selected());
        assertFalse(english.hasFacts());
        assertEquals("", english.facts());
        assertTrue(text.keys().isEmpty());
    }

    @Test public void settingsLabelUsesShippedTextOrTheTrustedFixedFallback() {
        assertEquals("女仆当前设置", AskAiMaidSettingsRead.settingsLabel("女仆当前设置"));
        assertEquals(AskAiMaidSettingsRead.MAID_SETTINGS_LABEL_FALLBACK,
                AskAiMaidSettingsRead.settingsLabel(""));
        assertEquals(AskAiMaidSettingsRead.MAID_SETTINGS_LABEL_FALLBACK,
                AskAiMaidSettingsRead.settingsLabel(null));
    }

    @Test public void explicitSettingsOverviewStillGivesTheBoundedAllowedList() {
        var attempt = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();
        Result result = AskAiMaidSettingsRead.accept(attempt, attempt, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(0)), null,
                "她有哪些设置？", text);

        assertEquals(Outcome.OK, result.outcome());
        assertEquals(List.of(Fact.values()), result.selected());
        for (Fact fact : Fact.values()) {
            assertTrue(result.facts().contains("maid_fact." + fact.name().toLowerCase()));
        }
    }

    @Test public void twoSuccessfulReadsTakeTheNewSnapshot() {
        var text = new RecordingText();
        var first = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        Result firstResult = AskAiMaidSettingsRead.accept(first, first, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(-1)), null,
                "她更喜欢在哪里分享？", text);
        assertEquals(Outcome.OK, firstResult.outcome());
        assertTrue(firstResult.facts().contains("gui.huhutalk.social.outlet_-1"));
        assertFalse(firstResult.facts().contains("gui.huhutalk.social.outlet_1"));

        var second = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        Result secondResult = AskAiMaidSettingsRead.accept(second, second, SESSION, SCOPE,
                new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(1)), null,
                "她更喜欢在哪里分享？", text);
        assertEquals(Outcome.OK, secondResult.outcome());
        assertTrue(secondResult.facts().contains("gui.huhutalk.social.outlet_1"));
        assertFalse(secondResult.facts().contains("gui.huhutalk.social.outlet_-1"));
    }

    @Test public void shippedLabelsAreUsedForFactsSentToTheModel() {
        var text = (AskAiMaidSettingsRead.Text) (key, args) -> AskAiMaidSettingsRead.fillShipped(
                ManualTextSource.shippedText("zh_cn", key), args);
        String facts = AskAiMaidSettingsRead.facts(snapshotPreference(1), "她有哪些设置？", text, List.of());
        assertFalse(facts.contains("gui.huhutalk."));
        assertTrue(facts.contains("分享频率偏好"));
        assertTrue(facts.contains("允许自主外出开关"));
    }

    @Test public void twoTargetsAndTwoWorldsCannotShareAReceipt() {
        var worldA = AskAiMaidSettingsRead.begin("maid-a", "world-A|player|connection-A", "maid:maid-a", true);
        var worldB = AskAiMaidSettingsRead.begin("maid-b", "world-B|player|connection-B", "maid:maid-b", true);
        var receipt = new Receipt(UUID.randomUUID(), Status.OK, snapshotPreference(0));
        var text = new RecordingText();

        assertEquals(Outcome.LATE, AskAiMaidSettingsRead.accept(worldA, worldB,
                "world-B|player|connection-B", "maid:maid-b", receipt, null, "她的设置是什么？", text).outcome());
        assertEquals(Outcome.SESSION_LOST, AskAiMaidSettingsRead.accept(worldA, worldA,
                "world-B|player|connection-B", "maid:maid-a", receipt, null, "她的设置是什么？", text).outcome());
        assertEquals(Outcome.SESSION_LOST, AskAiMaidSettingsRead.accept(worldA, worldA,
                "world-A|player|connection-A", "maid:maid-b", receipt, null, "她的设置是什么？", text).outcome());
        assertEquals(Outcome.OK, AskAiMaidSettingsRead.accept(worldA, worldA,
                "world-A|player|connection-A", "maid:maid-a", receipt, null, "她的设置是什么？", text).outcome());
    }

    @Test public void oldChannelTimeoutAndFailureAreDistinctAndCarryNoFacts() {
        var missing = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, false);
        var live = AskAiMaidSettingsRead.begin("maid-a", SESSION, SCOPE, true);
        var text = new RecordingText();

        Result channel = AskAiMaidSettingsRead.accept(missing, missing, SESSION, SCOPE, null, null, "问题", text);
        assertEquals(Outcome.MISSING_CHANNEL, channel.outcome());
        assertFalse(channel.hasFacts());
        assertEquals(List.of(), channel.selected());

        Result timeout = AskAiMaidSettingsRead.accept(live, live, SESSION, SCOPE, null,
                new IllegalStateException("Social settings receipt timed out"), "问题", text);
        assertEquals(Outcome.FAILED, timeout.outcome());
        assertFalse(timeout.hasFacts());
        assertEquals(List.of(), timeout.selected());
        assertEquals("", timeout.facts());

        assertNotEquals(AskAiMaidSettingsRead.statusKey(Outcome.MISSING_CHANNEL),
                AskAiMaidSettingsRead.statusKey(Outcome.FAILED));
        assertNotEquals(AskAiMaidSettingsRead.statusKey(Outcome.FAILED),
                AskAiMaidSettingsRead.statusKey(Outcome.UNAVAILABLE));
        assertNotEquals(AskAiMaidSettingsRead.statusKey(Outcome.UNAVAILABLE),
                AskAiMaidSettingsRead.statusKey(Outcome.FORBIDDEN));
        assertNotEquals(AskAiMaidSettingsRead.statusKey(Outcome.FORBIDDEN),
                AskAiMaidSettingsRead.statusKey(Outcome.STORAGE_ERROR));
        assertEquals("", AskAiMaidSettingsRead.statusKey(Outcome.OK));
        assertEquals("", AskAiMaidSettingsRead.statusKey(Outcome.LATE));
    }

    @Test public void specificQuestionProjectsOnlyItsRelatedFields() {
        assertEquals(List.of(Fact.SOCIAL, Fact.PRIVATE_CHAT),
                AskAiMaidSettingsRead.selectFacts("她会主动私聊我吗？"));
        assertEquals(List.of(Fact.SPACE_POST, Fact.SPACE_INTERACTION),
                AskAiMaidSettingsRead.selectFacts("她会在空间评论吗？"));
        assertEquals(List.of(Fact.OUTING, Fact.PAUSE_WORK),
                AskAiMaidSettingsRead.selectFacts("她外出会打断工作吗？"));
        assertEquals(List.of(Fact.SHARING, Fact.OUTLET),
                AskAiMaidSettingsRead.selectFacts("她的分享偏好是什么？"));
        assertEquals(List.of(Fact.values()), AskAiMaidSettingsRead.selectFacts("她有哪些设置？"));
        assertEquals(List.of(), AskAiMaidSettingsRead.selectFacts("你好"));
        assertEquals(List.of(), AskAiMaidSettingsRead.selectFacts("还有呢？"));
        assertEquals(List.of(), AskAiMaidSettingsRead.selectFacts("怎么换音色呢？",
                List.of(Fact.OUTING, Fact.PAUSE_WORK)));
        assertEquals(List.of(), AskAiMaidSettingsRead.selectFacts("Can I also change her voice?",
                List.of(Fact.OUTING)));
        assertEquals(List.of(Fact.OUTING, Fact.PAUSE_WORK),
                AskAiMaidSettingsRead.selectFacts("还有呢", List.of(Fact.OUTING, Fact.PAUSE_WORK)));
    }

    private static Snapshot snapshot(boolean blockSocial, boolean blockPrivate, boolean blockSpacePost,
                                     boolean blockSpaceInteraction, boolean effectiveSocial,
                                     boolean effectivePrivate, boolean effectivePost, boolean effectiveComment,
                                     boolean effectiveReply, boolean outing, boolean pauseWork,
                                     int sharing, int outlet) {
        var world = new WorldPolicy(Activity.DAILY, 12);
        var restrictions = new Restrictions(blockSocial, blockPrivate, blockSpacePost, blockSpaceInteraction,
                true, true, true, true, new ActivityPermissions(false, false));
        var effective = new Effective(Activity.DAILY, effectiveSocial, effectivePrivate, effectivePost,
                effectiveComment, effectiveReply);
        return new Snapshot(world, 3, false, restrictions, effective, new Preferences(sharing, outlet),
                new ActivityPermissions(outing, pauseWork));
    }

    private static Snapshot snapshotPreference(int outlet) {
        return snapshot(false, false, false, false, true, true, true, true, true, true, true, 0, outlet);
    }

    /** 记录渲染键，并避免测试依赖 Minecraft 的 I18n。 */
    private static final class RecordingText implements AskAiMaidSettingsRead.Text {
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
