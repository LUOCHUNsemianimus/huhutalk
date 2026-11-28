package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.chatbubble.implement.TextChatBubbleData;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.mojang.logging.LogUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;

import java.util.Map;
import java.util.WeakHashMap;

/** Optional action labels using the maid's native world-space bubble. */
final class AgentActionDebugBubble {
    private static final boolean ENABLED = Boolean.getBoolean("huhutalk.agent.debugActionBubble");
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<EntityMaid, Entry> LAST = new WeakHashMap<>();

    private AgentActionDebugBubble() { }

    static void showPlan(EntityMaid maid, AgentDecisionLoop.GoalRun.Action action) {
        if (!ENABLED) return;
        String text = switch (action) {
            case NAVIGATE, RETURN_TO_OWNER -> "准备移动";
            case RECOVER_NAVIGATION -> "准备恢复通行";
            case GATHER -> "准备采集";
            case EQUIP -> "准备更换工具";
            case CRAFT -> "准备合成";
            case PLACE -> "准备放置工作方块";
            case SMELT -> "准备熔炼";
            case REACH_INTERACT -> "准备接近并交互";
            case PROSPECT, PROSPECT_STAIRS -> "准备阶梯下挖";
            case SCAFFOLD_ASCENT -> "准备搭脚手架";
            case WAIT -> "等待下一步";
            case BLOCKED -> "行动受阻";
            default -> "";
        };
        if (!text.isEmpty()) show(maid, text);
    }

    static void show(EntityMaid maid, String text) {
        if (!ENABLED || !(maid.level() instanceof ServerLevel level) || !level.getServer().isSameThread()) return;
        var manager = maid.getChatBubbleManager();
        Entry previous = LAST.get(maid);
        if (previous != null && manager.getChatBubble(previous.id()) != null) {
            if (previous.text().equals(text)) return;
            manager.removeChatBubble(previous.id());
        }
        long id = manager.addChatBubble(TextChatBubbleData.type2(Component.literal(text)));
        LAST.put(maid, new Entry(id, text));
        LOGGER.info("[agent-action-bubble] {} {} {}", maid.getUUID(), maid.blockPosition().toShortString(), text);
    }

    private record Entry(long id, String text) { }
}
