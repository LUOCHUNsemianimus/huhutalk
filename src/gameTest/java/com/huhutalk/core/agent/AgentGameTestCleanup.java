package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/** Lifecycle for the isolated, non-overlapping fixtures using this helper. */
final class AgentGameTestCleanup implements GameTestListener {
    private static final TicketType<UUID> FIXTURE_TICKET =
            TicketType.create("huhutalk_agent_gametest", UUID::compareTo);
    private static final int ENTITY_TICKING_DISTANCE = 2;

    private final ServerLevel level;
    private final Supplier<ServerPlayer> owner;
    private final Supplier<? extends EntityMaid> maid;
    private final Supplier<HuhuTalkChatCallback> callback;
    private final Supplier<String> goalId;
    private final List<ChunkPos> forced = new ArrayList<>();
    private final List<ChunkPos> fixtureChunks = new ArrayList<>();
    private UUID fixtureKey;
    private boolean cleaned;

    AgentGameTestCleanup(GameTestHelper helper, Supplier<ServerPlayer> owner,
                         Supplier<? extends EntityMaid> maid, Supplier<HuhuTalkChatCallback> callback,
                         Supplier<String> goalId) {
        this.level = helper.getLevel();
        this.owner = owner;
        this.maid = maid;
        this.callback = callback;
        this.goalId = goalId;
        helper.testInfo.addListener(this);
    }

    void forceChunk(int x, int z) {
        if (level.setChunkForced(x, z, true)) forced.add(new ChunkPos(x, z));
    }

    void holdEntityTickingChunk(int x, int z) {
        if (fixtureKey == null) fixtureKey = UUID.randomUUID();
        var chunk = new ChunkPos(x, z);
        level.getChunkSource().addRegionTicket(FIXTURE_TICKET, chunk, ENTITY_TICKING_DISTANCE, fixtureKey);
        fixtureChunks.add(chunk);
    }

    private void cleanup() {
        if (cleaned) return;
        cleaned = true;
        var entity = maid.get();
        var session = callback.get();
        int cancelled = 0;
        try {
            if (entity != null && session != null) {
                var goal = AgentGoalService.goalFor(level.getServer(), entity.getUUID());
                String id = goalId.get();
                if (goal != null && !goal.status().terminal() && (id == null || id.equals(goal.id()))) {
                    AgentGoalService.cancel(session, goal.id());
                    cancelled = 1;
                }
            }
        } finally {
            try {
                if (session != null) {
                    var release = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
                    release.setAccessible(true);
                    release.invoke(session);
                }
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            } finally {
                try {
                    if (entity != null) entity.discard();
                    if (owner.get() != null) ProbeOwner.unregister(owner.get());
                } finally {
                    for (var chunk : fixtureChunks) {
                        level.getChunkSource().removeRegionTicket(FIXTURE_TICKET, chunk, ENTITY_TICKING_DISTANCE, fixtureKey);
                    }
                    int released = fixtureChunks.size();
                    for (var chunk : forced) if (level.setChunkForced(chunk.x, chunk.z, false)) released++;
                    System.out.println("[AgentGameTestCleanup] cancelled=" + cancelled + " maid=" + (entity != null ? 1 : 0)
                            + " owner=" + (owner.get() != null ? 1 : 0)
                            + " chunks=" + released + "/" + (forced.size() + fixtureChunks.size()));
                }
            }
        }
    }

    public void testStructureLoaded(GameTestInfo test) {}
    public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
    public void testFailed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
    public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
}
