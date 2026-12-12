package com.huhutalk.core.space;

import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.MaidSource;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.integration.gazette.PublicGazetteIssues.Issue;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class MaidNewsScheduleTest {
    private static final long START = 1_790_000_000_000L;
    private static final long MINUTE = Duration.ofMinutes(1).toMillis();
    private static final String MAID_ID = "news-maid";
    private static final String TITLE = "村民报社 第3期";
    private static final String MINING = "第7日，Alex 在地下采掘，破坏矿石或岩石 12 块。";
    private static final String FARMING = "第8日，Steve 在村边收获了 16 株小麦。";
    private static final Issue MINING_ISSUE = issue(TITLE, MINING + "（事实#41）");

    @Rule public TemporaryFolder world = new TemporaryFolder();

    @Test public void waitsForDueTimeAndRechecksWhenThePublicEditionIsEmpty() throws Exception {
        var root = world.getRoot().toPath();
        new MaidNewsSchedule(root).tick(MAID_ID, START, MaidNewsScheduleTest::unexpectedRead,
                MaidNewsScheduleTest::unexpectedPublish);
        var reopened = new MaidNewsSchedule(root);
        reopened.tick(MAID_ID, START + 29 * MINUTE, MaidNewsScheduleTest::unexpectedRead,
                MaidNewsScheduleTest::unexpectedPublish);
        long due = START + 90 * MINUTE;
        reopened.tick(MAID_ID, due, List::of, MaidNewsScheduleTest::unexpectedPublish);
        new MaidNewsSchedule(root).tick(MAID_ID, due + 4 * MINUTE, MaidNewsScheduleTest::unexpectedRead,
                MaidNewsScheduleTest::unexpectedPublish);
        Post[] posted = new Post[1];
        var space = new SpaceStore(root, id -> null);
        new MaidNewsSchedule(root).tick(MAID_ID, due + 5 * MINUTE, () -> List.of(MINING_ISSUE),
                (request, body) -> posted[0] = space.publishMaid(SpaceSubject.maid(MAID_ID), request, MaidSource.WORLD_NEWS, body, null));
        assertNotNull(posted[0]);
        assertTrue(posted[0].text().contains(MINING));
        assertFalse(posted[0].text().contains(TITLE));
    }

    @Test public void selectsDistinctPrintedFactsAndSkipsMastheadsFictionAndIncompleteLines() throws Exception {
        var schedule = new MaidNewsSchedule(world.getRoot().toPath());
        schedule.tick(MAID_ID, START, MaidNewsScheduleTest::unexpectedRead, MaidNewsScheduleTest::unexpectedPublish);
        long due = START + 90 * MINUTE;
        var incomplete = issue("村民报社 第4期", "【坊间拟写】\n传闻挖到了钻石。 （事实#42）\n\n"
                + "第8日，Steve 收获了小麦。（事实#43");
        schedule.tick(MAID_ID, due, () -> List.of(issue(TITLE, ""), incomplete),
                MaidNewsScheduleTest::unexpectedPublish);

        var posts = new ArrayList<String>();
        schedule.tick(MAID_ID, due + 5 * MINUTE, () -> List.of(MINING_ISSUE),
                (request, body) -> posts.add(body));
        var nextIssue = issue("哨塔报社 第8期", "【已核实】\n"
                + "Alex 在地下采掘了 12 块矿石或岩石。 （事实#41）\n\n【已核实】\n"
                + FARMING + "（事实#43）");
        schedule.tick(MAID_ID, due + 95 * MINUTE, () -> List.of(nextIssue, MINING_ISSUE),
                (request, body) -> posts.add(body));
        schedule.tick(MAID_ID, due + 185 * MINUTE, () -> List.of(nextIssue, MINING_ISSUE),
                MaidNewsScheduleTest::unexpectedPublish);
        assertEquals(List.of("翻报纸时读到一件事，想记下来。" + MINING,
                "翻报纸时读到一件事，想记下来。" + FARMING), posts);
    }

    @Test public void resumesTheSameRequestAfterInterruptedPublishAndDeduplicatesAcrossMaids() throws Exception {
        var root = world.getRoot().toPath();
        var owner = SpaceSubject.player(UUID.randomUUID());
        var visitor = SpaceSubject.player(UUID.randomUUID());
        var maid = SpaceSubject.maid(MAID_ID);
        var space = new SpaceStore(root, id -> UUID.fromString(owner.id()));
        var schedule = new MaidNewsSchedule(root);
        schedule.tick(MAID_ID, START, MaidNewsScheduleTest::unexpectedRead, MaidNewsScheduleTest::unexpectedPublish);
        schedule.tick("other-maid", START, MaidNewsScheduleTest::unexpectedRead,
                MaidNewsScheduleTest::unexpectedPublish);
        long due = START + 90 * MINUTE;
        UUID[] requestId = new UUID[1];
        Post[] published = new Post[1];
        assertThrows(IOException.class, () -> schedule.tick(MAID_ID, due, () -> List.of(MINING_ISSUE), (request, body) -> {
            requestId[0] = request;
            published[0] = space.publishMaid(maid, request, MaidSource.WORLD_NEWS, body, null);
            throw new IOException("Interrupted after the post was saved");
        }));

        var restarted = new MaidNewsSchedule(root);
        var reprint = issue("哨塔报社 第5期", MINING + "（事实#41）");
        restarted.tick("other-maid", due, () -> List.of(reprint), MaidNewsScheduleTest::unexpectedPublish);
        var reopenedSpace = new SpaceStore(root, id -> UUID.fromString(owner.id()));
        restarted.tick(MAID_ID, due, MaidNewsScheduleTest::unexpectedRead, (request, body) -> {
            assertEquals(requestId[0], request);
            assertEquals(published[0].text(), body);
            assertEquals(published[0], reopenedSpace.publishMaid(maid, request, MaidSource.WORLD_NEWS, body, null));
        });

        var completed = new MaidNewsSchedule(root);
        completed.tick(MAID_ID, due + 29 * MINUTE, MaidNewsScheduleTest::unexpectedRead,
                MaidNewsScheduleTest::unexpectedPublish);
        completed.tick(MAID_ID, due + 90 * MINUTE, () -> List.of(MINING_ISSUE), MaidNewsScheduleTest::unexpectedPublish);
        completed.tick("other-maid", due + 90 * MINUTE, () -> List.of(reprint),
                MaidNewsScheduleTest::unexpectedPublish);
        assertEquals(1, space.authorSpace(owner, maid, 0, 10).entries().size());
        assertTrue(space.detail(visitor, published[0].id()).isPresent());
        assertTrue(space.setMaidVisibility(owner, maid, MaidVisibilityChange.OWNER_ONLY));
        assertTrue(space.detail(visitor, published[0].id()).isEmpty());
        assertTrue(space.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS));
        assertTrue(space.detail(visitor, published[0].id()).isEmpty());
        assertTrue(space.setMaidVisibility(maid, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        assertTrue(space.detail(visitor, published[0].id()).isPresent());
        assertTrue(space.setMaidVisibility(owner, maid, MaidVisibilityChange.OWNER_ONLY));
        assertTrue(space.detail(visitor, published[0].id()).isEmpty());
        assertTrue(space.detail(owner, published[0].id()).isPresent());
    }

    @Test public void replaysLegacyTitleKeyAndRespectsLegacyUsedTitles() throws Exception {
        var root = world.getRoot().toPath();
        var file = root.resolve("huhutalk_space/maid-news.json");
        Files.createDirectories(file.getParent());
        UUID request = UUID.randomUUID();
        String oldBody = "在《村民坊间报》看到一则标题：“村民报社 第3期”。";
        Files.writeString(file, """
                {"schema":1,"maids":{
                  "news-maid":{"nextAt":%d,"cooldownUntil":0,"pending":{
                    "titleKey":"%s","requestId":"%s","body":"%s"}},
                  "other-maid":{"nextAt":%d,"cooldownUntil":0}
                },"usedTitles":["村民报社 第2期"]}
                """.formatted(START, TITLE, request, oldBody, START));
        var schedule = new MaidNewsSchedule(root);
        assertTrue(schedule.hasPending(MAID_ID));
        assertFalse(schedule.hasPending("other-maid"));
        var alreadyUsed = issue("村民报社 第2期", FARMING + "（事实#43）");
        schedule.tick("other-maid", START, () -> List.of(alreadyUsed, MINING_ISSUE),
                MaidNewsScheduleTest::unexpectedPublish);
        schedule.tick(MAID_ID, START, MaidNewsScheduleTest::unexpectedRead, (replayedRequest, body) -> {
            assertEquals(request, replayedRequest);
            assertEquals(oldBody, body);
        });
        var restarted = new MaidNewsSchedule(root);
        assertFalse(restarted.hasPending(MAID_ID));
        restarted.tick("other-maid", START + 5 * MINUTE, () -> List.of(alreadyUsed, MINING_ISSUE),
                MaidNewsScheduleTest::unexpectedPublish);
    }

    private static Issue issue(String title, String stories) {
        return new Issue(title, title + "\n报社编辑部\n第8日 · 据世界纪事整理\n本期共 2 条经核实事件。\n\n"
                + stories + "\n\n—— 报社编辑部\n事实来自世界纪事。坊间拟写另标。");
    }

    private static List<Issue> unexpectedRead() {
        throw new AssertionError("The public edition should not be queried yet");
    }

    private static void unexpectedPublish(UUID request, String body) {
        throw new AssertionError("No new post should be published");
    }
}
