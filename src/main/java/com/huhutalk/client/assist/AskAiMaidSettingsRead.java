package com.huhutalk.client.assist;

import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;

public final class AskAiMaidSettingsRead {
    public enum Topic {
        WORLD_SOCIAL, WORLD_CHAT, WORLD_POST, WORLD_INTERACTION, WORLD_BUDGET,
        SOCIAL, CHAT, POST, INTERACTION, OUTING, PAUSE, SHARING, OUTLET;

        public boolean world() {
            return name().startsWith("WORLD_");
        }
    }

    private AskAiMaidSettingsRead() {}

    public static CompletableFuture<Receipt> request(String maidId) {
        var future = new CompletableFuture<Receipt>();
        if (!SocialSettingsClient.request(maidId, Field.READ, 0, future::complete)) future.complete(null);
        return future;
    }

    public static String failure(Receipt receipt) {
        if (receipt == null) return "live_settings_missing";
        return switch (receipt.status()) {
            case OK -> receipt.snapshot() == null ? "live_settings_read_failed" : null;
            case FORBIDDEN -> "live_settings_forbidden";
            case UNAVAILABLE -> "live_settings_unavailable";
            case INVALID, STORAGE_ERROR -> "live_settings_read_failed";
        };
    }

    public static Topic topic(String question, boolean maid) {
        String q = question.toLowerCase(Locale.ROOT);
        if (has(q, "how to", "how do", "怎么", "如何", "怎样")) return null;
        if (!has(q, "当前", "现在", "目前", "生效", "是否", "开启了吗", "开着吗", "是多少", "是什么",
                "current", "enabled", "effective", "right now", "is ", "are ", "what is")) return null;

        boolean world = !maid && has(q, "世界", "全服", "world", "server");
        if (!maid && !world && !has(q, "本人", "主人", "我的", "owner", "my ")) return null;
        if (world && has(q, "额度", "预算", "budget", "limit")) return Topic.WORLD_BUDGET;
        if (maid && has(q, "外出", "outing")) return Topic.OUTING;
        if (maid && has(q, "暂停工作", "pause work")) return Topic.PAUSE;
        if (maid && has(q, "地点", "outlet", "location")) return Topic.OUTLET;
        if (maid && has(q, "分享", "sharing")) return Topic.SHARING;
        if (has(q, "评论", "回复", "点赞", "互动", "comment", "reply", "like", "interaction")) {
            return world ? Topic.WORLD_INTERACTION : Topic.INTERACTION;
        }
        if (has(q, "发帖", "发动态", "space post")) return world ? Topic.WORLD_POST : Topic.POST;
        if (has(q, "私聊", "私信", "private chat", "private message")) return world ? Topic.WORLD_CHAT : Topic.CHAT;
        if (has(q, "社交", "social")) return world ? Topic.WORLD_SOCIAL : Topic.SOCIAL;
        return null;
    }

    public static String project(Snapshot snapshot, Topic topic) {
        var world = snapshot.world();
        var rules = snapshot.restrictions();
        var effective = snapshot.effective();
        return switch (topic) {
            case WORLD_SOCIAL -> "world.activity=" + world.activity();
            case WORLD_CHAT -> "world.private_chat=" + !world.blockPrivateChat();
            case WORLD_POST -> "world.space_post=" + !world.blockSpacePost();
            case WORLD_INTERACTION -> "world.interaction=" + world.interaction();
            case WORLD_BUDGET -> "world.daily_limit=" + world.dailyLimit() + ", used_today=" + snapshot.usedToday()
                    + ", paused=" + world.budgetPaused() + ", unlimited=" + world.unlimited();
            case SOCIAL -> "social.allowed=" + !rules.blockSocial() + ", effective=" + effective.social();
            case CHAT -> "private_chat.allowed=" + !rules.blockPrivateChat() + ", effective=" + effective.privateChat();
            case POST -> "space_post.allowed=" + !rules.blockSpacePost() + ", effective=" + effective.spacePost();
            case INTERACTION -> "space_interaction.allowed=" + !rules.blockSpaceInteraction()
                    + ", comment=" + effective.spaceComment() + ", reply=" + effective.spaceReply();
            case OUTING -> "autonomous_outing=" + snapshot.activityPermissions().autonomousOuting();
            case PAUSE -> "pause_work=" + snapshot.activityPermissions().pauseWork();
            case SHARING -> "sharing=" + snapshot.preferences().sharing();
            case OUTLET -> "outlet=" + snapshot.preferences().outlet();
        };
    }

    private static boolean has(String question, String... terms) {
        for (String term : terms) {
            if (question.contains(term)) return true;
        }
        return false;
    }
}
