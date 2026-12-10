package com.huhutalk.common.assist;

import com.huhutalk.common.assist.AskAiNamedTarget.Category;
import com.huhutalk.common.assist.AskAiNamedTarget.Result;
import com.huhutalk.common.assist.AskAiNamedTarget.State;
import com.huhutalk.common.assist.AskAiNamedTarget.Target;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** {@link AskAiNamedTarget} 的纯本地行为：没有游戏客户端、网络或权限系统。 */
public class AskAiNamedTargetTest {

    private static final Target GROUP_ALPHA = group("group-alpha", "Alpha");
    private static final Target GROUP_BETA = group("group-beta", "Beta");
    private static final Target GROUP_RESEARCH = group("group-research", "研发群");
    private static final Target MAID_ALPHA = maid("maid-alpha", "Alpha");

    @Test
    public void resolvesQuotedChineseGroupName() {
        Result result = resolve("「研发群」的成员列表在哪里？", GROUP_RESEARCH);
        assertUnique(result, GROUP_RESEARCH);
    }

    @Test
    public void resolvesQuotedEnglishGroupNameWithStraightAndCurlyQuotes() {
        assertUnique(resolve("Where is the member list for \"Alpha\"?", GROUP_ALPHA), GROUP_ALPHA);
        assertUnique(resolve("What settings does “Alpha” use?", GROUP_ALPHA), GROUP_ALPHA);
    }

    @Test
    public void resolvesCommonUnquotedSettingsQuestions() {
        assertUnique(resolve("群 研发群 的设置入口在哪？", GROUP_RESEARCH), GROUP_RESEARCH);
        assertUnique(resolve("Alpha 群的成员有哪些", GROUP_ALPHA), GROUP_ALPHA);
        assertUnique(resolve("group Alpha settings", GROUP_ALPHA), GROUP_ALPHA);
        assertUnique(resolve("Alpha group settings", GROUP_ALPHA), GROUP_ALPHA);
    }

    @Test
    public void ordinaryEducationalQuestionStaysGeneral() {
        assertEquals(State.GENERAL, resolve("What is a group chat and how does it work?", GROUP_ALPHA).state());
        assertEquals(State.GENERAL, resolve("群聊是什么，有什么用处？", GROUP_RESEARCH).state());
    }

    @Test
    public void aNameWithoutCategoryOrQuotesIsNotAnExplicitReference() {
        assertEquals(State.GENERAL, resolve("Alpha 的设置入口在哪？", GROUP_ALPHA).state());
    }

    @Test
    public void unknownQuotedNameIsNoMatch() {
        assertEquals(State.NO_MATCH, resolve("「不存在的群」怎么设置", GROUP_RESEARCH).state());
        assertEquals(State.NO_MATCH, resolve("Where is \"Nonexistent\" group?", GROUP_ALPHA).state());
    }

    @Test
    public void sameDisplayNameWithDistinctIdsIsAmbiguous() {
        Target other = group("group-alpha-2", "Alpha");
        Result result = resolve("「Alpha」的设置", GROUP_ALPHA, other);
        assertEquals(State.AMBIGUOUS, result.state());
        assertNull(result.target());
    }

    @Test
    public void multipleIndependentExplicitTargetsAreAmbiguous() {
        Result result = resolve("群 Alpha 和群 Beta 的设置", GROUP_ALPHA, GROUP_BETA);
        assertEquals(State.AMBIGUOUS, result.state());
        assertNull(result.target());
    }

    @Test
    public void repeatedMentionsOfTheSameIdAreDeduplicated() {
        assertUnique(resolve("群 Alpha 和群 Alpha 的公告", GROUP_ALPHA), GROUP_ALPHA);
        assertUnique(resolve("\"Alpha\" and \"Alpha\"", GROUP_ALPHA), GROUP_ALPHA);
    }

    @Test
    public void duplicateListEntriesWithTheSameIdAreDeduplicated() {
        Result result = resolve("「Alpha」的设置", List.of(GROUP_ALPHA, GROUP_ALPHA));
        assertUnique(result, GROUP_ALPHA);
    }

    @Test
    public void categoryMarkerDisambiguatesSameNameAcrossCategories() {
        assertUnique(resolve("群 Alpha 的设置", GROUP_ALPHA, MAID_ALPHA), GROUP_ALPHA);
        assertUnique(resolve("女仆 Alpha 的设置", GROUP_ALPHA, MAID_ALPHA), MAID_ALPHA);
        assertUnique(resolve("群「Alpha」的设置", GROUP_ALPHA, MAID_ALPHA), GROUP_ALPHA);
        assertUnique(resolve("「Alpha」这个女仆怎么设置", GROUP_ALPHA, MAID_ALPHA), MAID_ALPHA);
    }

    @Test
    public void longerMultiwordNameBeatsItsContainedShortNameAtSameOccurrence() {
        Target shortName = group("group-alpha-short", "Alpha");
        Target longerName = group("group-alpha-team", "Alpha Team");
        Result result = resolve("群 Alpha Team 的设置", shortName, longerName);
        assertUnique(result, longerName);
    }

    @Test
    public void independentlyOccurringShortNameKeepsAmbiguity() {
        Target shortName = group("group-alpha-short", "Alpha");
        Target longerName = group("group-alpha-team", "Alpha Team");
        Result result = resolve("群 Alpha Team 和群 Alpha 的设置", shortName, longerName);
        assertEquals(State.AMBIGUOUS, result.state());
        assertNull(result.target());
    }

    @Test
    public void quotedLongerPhraseDoesNotResolveToItsContainedShortName() {
        Result result = resolve("「Alpha Team」的设置", GROUP_ALPHA);
        assertEquals(State.NO_MATCH, result.state());
        assertFalse(result.hasTarget());
    }

    @Test
    public void unicodeNormalizationAndCaseFoldingApplyToNamesAndQuestions() {
        Target cafe = group("group-cafe", "Cafe");
        assertUnique(resolve("群 ＣＡＦＥ 的设置", cafe), cafe);
        assertUnique(resolve("群 ALPHA 的设置", GROUP_ALPHA), GROUP_ALPHA);
        assertUnique(resolve("Where is \"ＡＬＰＨＡ\"?", GROUP_ALPHA), GROUP_ALPHA);
    }

    @Test
    public void latinNameDoesNotMatchInsideAnEnglishWord() {
        Target ann = group("group-ann", "Ann");
        Result result = resolve("群 announcement 的设置", ann);
        assertEquals(State.GENERAL, result.state());
        assertFalse(result.hasTarget());
    }

    @Test
    public void emptyQuestionAndEmptyTargetListStayGeneral() {
        assertEquals(State.GENERAL, AskAiNamedTarget.resolve(null, List.of()).state());
        assertEquals(State.GENERAL, AskAiNamedTarget.resolve("   ", List.of(GROUP_ALPHA)).state());
        assertEquals(State.GENERAL, AskAiNamedTarget.resolve("群聊怎么设置", List.of()).state());
    }

    @Test
    public void quotedUnknownNameWithEmptyDirectoryIsNoMatch() {
        assertEquals(State.NO_MATCH, AskAiNamedTarget.resolve("「研发群」在哪", List.of()).state());
    }

    @Test
    public void ordinaryQuotedHelpStaysGeneralEvenWithEmptyDirectory() {
        assertEquals(State.GENERAL,
                AskAiNamedTarget.resolve("怎么开启「消息免打扰」？", List.of()).state());
        assertEquals(State.GENERAL,
                AskAiNamedTarget.resolve("What does the group setting \"reply limit\" do?", List.of()).state());
        assertEquals(State.GENERAL, resolve("怎么开启「消息免打扰」？", GROUP_RESEARCH).state());
        assertEquals(State.GENERAL,
                resolve("What does the group setting \"reply limit\" do?", GROUP_ALPHA).state());
    }

    @Test
    public void knownNameNextToCategoryInSettingQuestionResolves() {
        assertUnique(resolve("请问 群「研发群」的设置入口在哪里？", GROUP_RESEARCH), GROUP_RESEARCH);
        assertUnique(resolve("Alpha 群的设置入口在哪里？", GROUP_ALPHA), GROUP_ALPHA);
    }

    @Test
    public void groupNameEndingInCategoryResolvesBeforeSettingPhrase() {
        Target weekend = group("group-weekend", "周末群");
        assertUnique(resolve("查一下周末群的设置", weekend), weekend);
        // 推断出的未知名称槽会与整名命中重叠；该命中必须保留，不能变成歧义或未匹配。
        assertEquals(State.GENERAL, resolve("查一下周末群的成员", weekend).state());
        assertEquals(State.GENERAL, resolve("周末群聊些什么", weekend).state());
        // 同一处优先保留更长的完整群名。
        Target shortName = group("group-weekend-short", "周末");
        assertUnique(resolve("查一下周末群的设置", List.of(weekend, shortName)), weekend);
    }

    @Test
    public void unknownQuotedNameWithAdjacentCategoryIsNoMatch() {
        assertEquals(State.NO_MATCH, resolve("群「不存在的群」的设置", GROUP_RESEARCH).state());
        assertEquals(State.NO_MATCH, resolve("女仆「不存在」怎么设置", MAID_ALPHA).state());
    }

    @Test
    public void unknownUnquotedExplicitTargetsAreNoMatch() {
        assertEquals(State.NO_MATCH,
                AskAiNamedTarget.resolve("请查一下不存在群的设置", List.of()).state());
        assertEquals(State.NO_MATCH, resolve("请查一下不存在群的设置", GROUP_RESEARCH).state());
        assertEquals(State.NO_MATCH, resolve("show me group Missing settings", GROUP_ALPHA).state());
        assertEquals(State.GENERAL, resolve("怎么设置群回复次数", GROUP_RESEARCH).state());
    }

    @Test
    public void sameStableIdAcrossCategoriesKeepsAmbiguityWithoutCategory() {
        Target sharedGroup = group("shared-id", "Alpha");
        Target sharedMaid = maid("shared-id", "Alpha");
        Result result = resolve("「Alpha」的设置", sharedGroup, sharedMaid);
        assertEquals(State.AMBIGUOUS, result.state());
        assertNull(result.target());
        assertUnique(resolve("群「Alpha」的设置", sharedGroup, sharedMaid), sharedGroup);
        assertUnique(resolve("「Alpha」这个女仆的设置", sharedGroup, sharedMaid), sharedMaid);
    }

    @Test
    public void knownAndExplicitUnknownTargetsRequireClarification() {
        Result quoted = resolve("「研发群」和「不存在群」的设置", GROUP_RESEARCH);
        assertEquals(State.AMBIGUOUS, quoted.state());
        assertNull(quoted.target());

        Result unquoted = resolve("群 研发群 和 不存在群 的设置", GROUP_RESEARCH);
        assertEquals(State.AMBIGUOUS, unquoted.state());
        assertNull(unquoted.target());
    }

    private static Result resolve(String question, Target... targets) {
        return AskAiNamedTarget.resolve(question, List.of(targets));
    }

    private static Result resolve(String question, List<Target> targets) {
        return AskAiNamedTarget.resolve(question, targets);
    }

    private static void assertUnique(Result result, Target expected) {
        assertEquals(State.UNIQUE, result.state());
        assertTrue(result.hasTarget());
        assertEquals(expected, result.target());
        assertEquals(expected.stableId(), result.target().stableId());
        assertEquals(expected.displayName(), result.target().displayName());
        assertEquals(expected.category(), result.target().category());
    }

    private static Target group(String stableId, String displayName) {
        return new Target(stableId, displayName, Category.GROUP);
    }

    private static Target maid(String stableId, String displayName) {
        return new Target(stableId, displayName, Category.MAID);
    }
}
