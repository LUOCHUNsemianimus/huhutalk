package com.huhutalk.client;

import com.huhutalk.common.chat.ChatReplyUnits;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.core.chat.PhoneMessageQuote;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * 聊天历史 + 草稿存储（按世界隔离 + 磁盘持久化）。
 * 键为女仆 stableId（死亡/复活不变）。
 * <p>
 * 消息保存时写入完整 JSON，输入期间只同步写同目录的 .drafts。
 * 草稿快照绑定主文件版本，完整保存后即使残留旧快照也不会恢复旧草稿。
 * 切换世界时：保存旧世界 -> 切换 key -> 从磁盘加载新世界。
 * 游戏完全退出后重新进入存档，历史依然存在。
 */
public class ChatHistoryStorage {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static String currentWorldKey = "default";
    private static UUID currentSnapshot;
    private static boolean draftWriteFailed;
    private static final Map<String, Map<String, List<ChatMessageEntry>>> WORLD_HISTORY = new HashMap<>();
    private static final Map<String, Map<String, String>> WORLD_DRAFTS = new HashMap<>();

    /** 切换世界：先保存旧世界，再加载新世界 */
    public static void onWorldChanged(String newKey) {
        if (!newKey.equals(currentWorldKey)) {
            saveToDisk(currentWorldKey); // 旧世界落盘
        }
        currentWorldKey = newKey;
        currentSnapshot = null;
        draftWriteFailed = false;
        WORLD_HISTORY.putIfAbsent(newKey, new HashMap<>());
        WORLD_DRAFTS.putIfAbsent(newKey, new HashMap<>());
        loadFromDisk(newKey); // 新世界从磁盘恢复
    }

    /** 显式保存当前世界（退出世界/退出游戏时调用） */
    public static void saveCurrentWorld() {
        saveToDisk(currentWorldKey);
    }

    private static Map<String, List<ChatMessageEntry>> currentHistory() {
        return WORLD_HISTORY.computeIfAbsent(currentWorldKey, k -> new HashMap<>());
    }

    private static Map<String, String> currentDrafts() {
        return WORLD_DRAFTS.computeIfAbsent(currentWorldKey, k -> new HashMap<>());
    }

    public static void appendMessage(String stableId, String text, boolean isPlayer, boolean isError) {
        appendMessage(stableId, text, null, null, isPlayer, isError);
    }

    /** 带表情的消息（emote 为表情资源路径，null=普通文本）。玩家/女仆表情消息均走这里落盘 */
    public static void appendMessage(String stableId, String text, String emote, boolean isPlayer, boolean isError) {
        appendMessage(stableId, text, emote, null, isPlayer, isError);
    }

    /** 带图片的消息（image 为图片 key/文件名，null=无）。玩家发送图片消息走这里落盘，重进页面可恢复图片气泡 */
    public static void appendMessage(String stableId, String text, String emote, String image, boolean isPlayer, boolean isError) {
        appendMessage(stableId, text, emote, image, isPlayer, isError, null);
    }

    /**
     * 完整消息落盘：额外携带可选只读引用。旧调用点继续走上面的重载并写 null，
     * 旧 client JSON 里没有 quote 字段时 Gson 同样得到 null。
     */
    public static void appendMessage(String stableId, String text, String emote, String image,
                                     boolean isPlayer, boolean isError, PhoneMessageQuote quote) {
        appendMessage(stableId, text, emote, image, isPlayer, isError, quote, null, null);
    }

    public static void appendMessage(String stableId, String text, String emote, String image,
            boolean isPlayer, boolean isError, PhoneMessageQuote quote,
            com.huhutalk.common.chat.ConversationArchive.Quote original, UUID requestId) {
        currentHistory()
                .computeIfAbsent(stableId, k -> new ArrayList<>())
                .add(new ChatMessageEntry(text, isPlayer, isError, false, currentGameTime(), emote, image,
                        null, quote, null, null, null, original, requestId));
        saveToDisk(currentWorldKey); // 写入即落盘
    }

    public static void appendReply(String stableId, List<ChatReplyUnits.Unit> units, PhoneMessageQuote quote,
            com.huhutalk.common.chat.ConversationArchive.Quote original) {
        var history = currentHistory().computeIfAbsent(stableId, key -> new ArrayList<>());
        long time = currentGameTime();
        boolean first = true;
        for (var unit : units) {
            history.add(new ChatMessageEntry(unit.isText() ? unit.value() : "", false, false, false, time,
                    unit.isText() ? null : unit.value(), null, null, first ? quote : null,
                    null, null, null, original, null, true));
            first = false;
        }
        saveToDisk(currentWorldKey);
    }

    public static void acknowledgeMessage(String stableId, UUID requestId,
            com.huhutalk.common.chat.ConversationArchive.Quote original) {
        var entries = currentHistory().get(stableId);
        if (entries == null) return;
        for (int index = entries.size() - 1; index >= 0; index--) {
            var entry = entries.get(index);
            if (!requestId.equals(entry.requestId())) continue;
            entries.set(index, new ChatMessageEntry(entry.text(), entry.isPlayer(), entry.isError(), entry.pending(),
                    entry.gameTime(), entry.emote(), entry.image(), entry.item(), entry.quote(), entry.voice(),
                    entry.postId(), entry.outingId(), original, null));
            saveToDisk(currentWorldKey);
            return;
        }
    }

    public static boolean appendMaidOuting(String stableId, UUID messageId, String body) {
        List<ChatMessageEntry> entries = currentHistory().computeIfAbsent(stableId, key -> new ArrayList<>());
        if (entries.stream().anyMatch(entry -> messageId.equals(entry.outingId()))) return false;
        entries.add(new ChatMessageEntry(body, false, false, false, currentGameTime(),
                null, null, null, null, null, null, messageId));
        saveToDisk(currentWorldKey);
        return true;
    }

    public static String taskSelfieImage(String stableId, UUID event) {
        return getMessages(stableId).stream().filter(entry -> event.equals(entry.requestId()))
                .map(ChatMessageEntry::image).filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    public static boolean appendTaskSelfie(String stableId, UUID event, String image) {
        List<ChatMessageEntry> entries = currentHistory().computeIfAbsent(stableId, key -> new ArrayList<>());
        for (int index = 0; index < entries.size(); index++) {
            var old = entries.get(index);
            if (!event.equals(old.requestId()) || old.image() == null) continue;
            entries.set(index, new ChatMessageEntry("", false, false, false, old.gameTime(),
                    null, image, null, null, null, null, null, null, event));
            if (saveToDisk(currentWorldKey)) return true;
            entries.set(index, old);
            return false;
        }
        var entry = new ChatMessageEntry("", false, false, false, currentGameTime(),
                null, image, null, null, null, null, null, null, event);
        entries.add(entry);
        if (saveToDisk(currentWorldKey)) return true;
        entries.removeLast();
        return false;
    }

    public static void appendForwardedPost(String stableId, java.util.UUID postId) {
        long time = currentGameTime();
        currentHistory().computeIfAbsent(stableId, k -> new ArrayList<>())
                .add(new ChatMessageEntry("", true, false, false, time, null, null, null, null, null, postId));
        saveToDisk(currentWorldKey);
        if (com.huhutalk.phone.PhoneOverlay.getCurrentPage() instanceof com.huhutalk.phone.pages.ChatPage chat
                && chat.matchesMaid(stableId)) chat.onForwardedPost(postId, time);
    }

    /**
     * 追加一条女仆语音消息（正文 + 只读音频引用）。同一 messageId 只落一次，
     * 返回 {@code true} 表示真的写入了新记录；引用里没有字节/URL/key/进度。
     */
    public static boolean appendVoice(String stableId, String text, VoiceMessageRef voice) {
        return appendVoice(stableId, text, false, voice);
    }

    /**
     * 两个方向共用：{@code isPlayer=true} 是主人自己发送/录制的原声，false 是女仆语音。
     * 旧签名保持女仆侧（false）行为不变；同一 messageId 仍只落一次。
     */
    public static boolean appendVoice(String stableId, String text, boolean isPlayer,
                                      VoiceMessageRef voice) {
        if (stableId == null || voice == null) {
            return false;
        }
        List<ChatMessageEntry> list =
                currentHistory().computeIfAbsent(stableId, k -> new ArrayList<>());
        if (hasVoiceMessage(list, voice.messageId())) {
            return false;
        }
        list.add(new ChatMessageEntry(text == null ? "" : text, isPlayer, false, false,
                currentGameTime(), null, null, null, null, voice));
        saveToDisk(currentWorldKey);
        return true;
    }

    /** 纯逻辑查询：列表中是否已有该 messageId 的语音引用（appendVoice 去重用）。 */
    public static boolean hasVoiceMessage(List<ChatMessageEntry> entries, String messageId) {
        if (entries == null || messageId == null) {
            return false;
        }
        for (ChatMessageEntry entry : entries) {
            if (entry.voice() != null && messageId.equals(entry.voice().messageId())) {
                return true;
            }
        }
        return false;
    }

    /** 新增一条"物品气泡/文件"消息（M→P 女仆发来的物品），玩家侧=false。 */
    public static void appendItemTransfer(String stableId, com.huhutalk.phone.ItemTransfer.Payload payload) {
        appendItemTransfer(stableId, payload, false);
    }

    /**
     * 新增一条"物品气泡/文件"消息。
     * <p>
     * 两个方向共用同一张表：{@code isPlayer=true} 是<b>玩家发出去的文件</b>
     * （P→M，"玩家侧文件气泡"，不可领取，点击无反应）；{@code false} 是女仆发来的文件（M→P，可领取）。
     * 气泡的左右分侧由该字段决定（见 {@code ChatPage} 构造期恢复与 {@code drawItemBubble}）。
     */
    public static void appendItemTransfer(String stableId, com.huhutalk.phone.ItemTransfer.Payload payload,
                                          boolean isPlayer) {
        if (payload == null) {
            return;
        }
        currentHistory()
                .computeIfAbsent(stableId, k -> new ArrayList<>())
                .add(new ChatMessageEntry("", isPlayer, false, false, currentGameTime(), null, null, payload));
        saveToDisk(currentWorldKey);
    }

    /** 领取部分物品后，把对应 transferId 的物品消息的待领取数更新为 newPending（0 即显示已接收）。返回是否命中。 */
    public static boolean updateItemTransfer(String stableId, String transferId, int newPending) {
        if (transferId == null) {
            return false;
        }
        List<ChatMessageEntry> list = currentHistory().get(stableId);
        if (list == null) {
            return false;
        }
        for (int i = 0; i < list.size(); i++) {
            ChatMessageEntry e = list.get(i);
            com.huhutalk.phone.ItemTransfer.Payload p = e.item();
            if (p != null && transferId.equals(p.transferId)) {
                list.set(i, new ChatMessageEntry(e.text(), e.isPlayer(), e.isError(), e.pending(),
                        e.gameTime(), e.emote(), e.image(), p.withPending(newPending), e.quote(), e.voice()));
                saveToDisk(currentWorldKey);
                return true;
            }
        }
        return false;
    }

    /** 当前客户端世界游戏时间（tick）。无世界时返回 0 */
    private static long currentGameTime() {
        net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
        return level != null ? level.getGameTime() : 0L;
    }

    /** 有会话记录的所有女仆 stableId（消息列表页用） */
    public static List<String> getConversationIds() {
        return new ArrayList<>(currentHistory().keySet());
    }

    /** 某女仆是否有任何会话记录 */
    public static boolean hasConversation(String stableId) {
        List<ChatMessageEntry> list = currentHistory().get(stableId);
        return list != null && !list.isEmpty();
    }

    /** 删除某女仆的整段会话记录（消息列表"删除会话"用）。返回是否删除成功 */
    public static boolean deleteConversation(String stableId) {
        List<ChatMessageEntry> removed = currentHistory().remove(stableId);
        if (removed != null && !removed.isEmpty()) {
            currentDrafts().remove(stableId);
            saveToDisk(currentWorldKey);
            return true;
        }
        setDraft(stableId, "");
        return false;
    }

    /** 某会话的最后一条消息文本（无会话返回空串） */
    public static String getLastMessage(String stableId) {
        List<ChatMessageEntry> list = currentHistory().get(stableId);
        if (list == null || list.isEmpty()) {
            return "";
        }
        return list.get(list.size() - 1).text();
    }

    /**
     * 某会话最后一条消息的<b>预览文本</b>（消息列表用）。
     * <p>
     * 普通消息返回文本本身（用户/历史内容<b>原样</b>，不翻译）；若最后一条是
     * 内置生成的文件/图片/表情占位或表情预览，则按当前语言生成显示文案。
     * 这些译文<b>只用于本次显示</b>，不写回历史 {@code message} 字段。
     */
    public static String getLastMessagePreview(String stableId) {
        List<ChatMessageEntry> list = currentHistory().get(stableId);
        if (list == null || list.isEmpty()) {
            return "";
        }
        ChatMessageEntry last = list.get(list.size() - 1);
        if (last.postId() != null) return PhoneText.tr("gui.huhutalk.space.forwarded_post");
        if (last.voice() != null) {
            return PhoneText.tr("gui.huhutalk.chat.preview.voice");
        }
        if (last.item() != null) {
            // 玩家发出去的：没有"领取"概念，只有"已发送"
            if (last.isPlayer()) {
                return PhoneText.tr("gui.huhutalk.chat.preview.file_sent");
            }
            return PhoneText.tr(last.item().claimed()
                    ? "gui.huhutalk.chat.preview.file_received"
                    : "gui.huhutalk.chat.preview.file_pending");
        }
        if (last.image() != null && !last.image().isEmpty()) {
            return PhoneText.tr("gui.huhutalk.chat.preview.image");
        }
        if (last.emote() != null && !last.emote().isEmpty()) {
            return emotePreview(last.emote());
        }
        return last.text();
    }

    /**
     * 内置表情的本地化预览（带括号模板）。
     * <p>
     * 只按 emote <b>文件名</b>这个稳定标识解析 {@code gui.huhutalk.emote.*}，
     * 绝不拿译文去匹配表情；未知文件名回退到通用表情占位符。
     * {@code SendEmoteTool} 的 {@code EMOJI_LABEL} / AI 接口保持原样，此处不改变历史结构。
     */
    private static String emotePreview(String emotePath) {
        int slash = emotePath.lastIndexOf('/');
        String file = slash >= 0 ? emotePath.substring(slash + 1) : emotePath;
        int dot = file.lastIndexOf('.');
        if (dot > 0) {
            file = file.substring(0, dot);
        }
        String label = PhoneText.trOr("gui.huhutalk.emote." + file, null);
        return label == null
                ? PhoneText.tr("gui.huhutalk.chat.preview.emote")
                : PhoneText.tr("gui.huhutalk.chat.preview.emote_named", label);
    }

    /** 某会话的消息条数（无会话返回 0） */
    public static int getConversationCount(String stableId) {
        List<ChatMessageEntry> list = currentHistory().get(stableId);
        return list == null ? 0 : list.size();
    }

    /** 把最后一条"玩家发送"的消息标为未送达（入离线队列），供红"!"显示。返回是否命中 */
    public static boolean markLastSentPending(String stableId) {
        List<ChatMessageEntry> list = currentHistory().get(stableId);
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (int i = list.size() - 1; i >= 0; i--) {
            ChatMessageEntry e = list.get(i);
            if (e.isPlayer()) {
                list.set(i, new ChatMessageEntry(e.text(), true, e.isError(), true, e.gameTime(), e.emote(),
                        e.image(), null, e.quote(), e.voice(), e.postId(), e.outingId(), e.original(), e.requestId()));
                saveToDisk(currentWorldKey);
                return true;
            }
        }
        return false;
    }

    /** 清除某女仆所有未送达标记（女仆回复到达即视为送达） */
    public static void clearPending(String stableId) {
        List<ChatMessageEntry> list = currentHistory().get(stableId);
        if (list == null || list.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (int i = 0; i < list.size(); i++) {
            ChatMessageEntry e = list.get(i);
            if (e.pending()) {
                list.set(i, new ChatMessageEntry(e.text(), e.isPlayer(), e.isError(), false, e.gameTime(),
                        e.emote(), e.image(), null, e.quote(), e.voice(), e.postId(), e.outingId(), e.original(), e.requestId()));
                changed = true;
            }
        }
        if (changed) {
            saveToDisk(currentWorldKey);
        }
    }

    public static List<ChatMessageEntry> getMessages(String stableId) {
        return currentHistory().getOrDefault(stableId, Collections.emptyList());
    }

    /** 该女仆是否有未送达（入离线队列）的消息，用于列表红"!"标记 */
    public static boolean hasPendingMessages(String stableId) {
        List<ChatMessageEntry> list = currentHistory().get(stableId);
        if (list == null) {
            return false;
        }
        for (ChatMessageEntry e : list) {
            if (e.pending()) {
                return true;
            }
        }
        return false;
    }

    public static void setDraft(String stableId, String draft) {
        String value = draft == null ? "" : draft;
        if (!draftWriteFailed && value.equals(getDraft(stableId))) return;
        if (value.isEmpty()) currentDrafts().remove(stableId);
        else currentDrafts().put(stableId, value);
        // 首次保存（含旧格式升级）先建立主文件和版本。
        if (currentSnapshot == null) {
            draftWriteFailed = !saveToDisk(currentWorldKey);
            return;
        }
        try {
            writeAtomic(draftFile(currentWorldKey), new DraftSnapshot(currentSnapshot, currentDrafts()));
            draftWriteFailed = false;
        } catch (IOException e) {
            LOGGER.warn("[HuhuTalk] 草稿写入失败，回退到完整保存", e);
            draftWriteFailed = !saveToDisk(currentWorldKey);
        }
    }

    public static String getDraft(String stableId) {
        return currentDrafts().getOrDefault(stableId, "");
    }

    // ==================== 磁盘读写 ====================

    /** 存档目录：.minecraft/huhutalk/chat/ */
    private static Path storageDir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("huhutalk").resolve("chat");
    }

    /**
     * 世界 key 转安全文件名。
     * 对非法字符做<b>可逆编码</b>（`_` + 4 位 hex 码点），保证两个不同 key 永远不映射到同一文件，
     * 避免仅非法字符不同的世界（如含 `:`/中文的世界名）互相覆盖、跨世界历史丢失。
     */
    private static String sanitizeKey(String key) {
        StringBuilder sb = new StringBuilder(key.length() + 8);
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean keep = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '-';
            if (keep) {
                sb.append(c);
            } else {
                // `_` 从不作为字面量出现，因此编码无歧义、可逆
                sb.append('_').append(String.format("%04x", (int) c));
            }
        }
        return sb.length() == 0 ? "empty" : sb.toString();
    }

    private static Path worldFile(String key) {
        return storageDir().resolve(sanitizeKey(key) + ".json");
    }

    /** JSON 文件结构：history 与 drafts 均用 stableId 字符串作 key */
    private static class WorldSaveData {
        UUID snapshot;
        Map<String, List<ChatMessageEntry>> history = new HashMap<>();
        Map<String, String> drafts = new HashMap<>();
    }

    private record DraftSnapshot(UUID snapshot, Map<String, String> drafts) {}

    private static Path draftFile(String key) {
        return storageDir().resolve(sanitizeKey(key) + ".drafts");
    }

    private static void writeAtomic(Path file, Object data) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, GSON.toJson(data));
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicEx) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean saveToDisk(String key) {
        if ("default".equals(key)) return false; // 初始占位 key 不落盘
        try {
            WorldSaveData data = new WorldSaveData();
            Map<String, List<ChatMessageEntry>> hist = WORLD_HISTORY.get(key);
            if (hist != null) {
                for (Map.Entry<String, List<ChatMessageEntry>> e : hist.entrySet()) {
                    if (!e.getValue().isEmpty()) {
                        data.history.put(e.getKey(), e.getValue());
                    }
                }
            }
            Map<String, String> drafts = WORLD_DRAFTS.get(key);
            if (drafts != null) {
                for (Map.Entry<String, String> e : drafts.entrySet()) {
                    if (!e.getValue().isEmpty()) {
                        data.drafts.put(e.getKey(), e.getValue());
                    }
                }
            }
            Path file = worldFile(key);
            Files.createDirectories(file.getParent());
            data.snapshot = UUID.randomUUID();
            writeAtomic(file, data);
            currentSnapshot = data.snapshot;
            draftWriteFailed = false;
            try {
                Files.deleteIfExists(draftFile(key));
            } catch (IOException cleanup) {
                LOGGER.warn("[HuhuTalk] 旧草稿快照清理失败", cleanup);
            }
            return true;
        } catch (IOException e) {
            LOGGER.error("[HuhuTalk] 保存聊天历史失败: {}", key, e);
            return false;
        }
    }

    private static void loadFromDisk(String key) {
        Path file = worldFile(key);
        if (!Files.exists(file)) return;
        try {
            WorldSaveData data = GSON.fromJson(Files.readString(file), WorldSaveData.class);
            Map<String, List<ChatMessageEntry>> hist = new HashMap<>();
            Map<String, String> drafts = new HashMap<>();

            if (data != null && data.history != null) {
                for (Map.Entry<String, List<ChatMessageEntry>> e : data.history.entrySet()) {
                    hist.put(e.getKey(), e.getValue() == null ? new ArrayList<>() : e.getValue());
                }
            }
            if (data != null && data.drafts != null) {
                for (Map.Entry<String, String> e : data.drafts.entrySet()) {
                    drafts.put(e.getKey(), e.getValue() == null ? "" : e.getValue());
                }
            }

            currentSnapshot = data == null ? null : data.snapshot;
            if (currentSnapshot != null && Files.exists(draftFile(key))) {
                try {
                    var saved = GSON.fromJson(Files.readString(draftFile(key)), DraftSnapshot.class);
                    if (saved != null && currentSnapshot.equals(saved.snapshot()) && saved.drafts() != null
                            && !saved.drafts().containsValue(null)) {
                        drafts = new HashMap<>(saved.drafts());
                    }
                } catch (IOException | JsonParseException invalid) {
                    LOGGER.warn("[HuhuTalk] 草稿快照不可读，保留主文件草稿", invalid);
                }
            }
            WORLD_HISTORY.put(key, hist);
            WORLD_DRAFTS.put(key, drafts);
        } catch (JsonParseException e) {
            // 损坏/不合法 JSON：不崩溃，回退到空历史（保留旧文件，方便用户排查），避免进档即崩
            LOGGER.error("[HuhuTalk] 聊天历史 JSON 损坏，已回退到空数据: {}", file, e);
            WORLD_HISTORY.put(key, new HashMap<>());
            WORLD_DRAFTS.put(key, new HashMap<>());
        } catch (IOException e) {
            LOGGER.error("[HuhuTalk] 读取聊天历史失败: {}", key, e);
        }
    }

    public record ChatMessageEntry(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                                   String emote, String image,
                                   com.huhutalk.phone.ItemTransfer.Payload item,
                                   PhoneMessageQuote quote,
                                   VoiceMessageRef voice, java.util.UUID postId, UUID outingId,
                                   com.huhutalk.common.chat.ConversationArchive.Quote original, UUID requestId, boolean literal) {
        public ChatMessageEntry(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                                String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item,
                                PhoneMessageQuote quote, VoiceMessageRef voice, UUID postId, UUID outingId,
                                com.huhutalk.common.chat.ConversationArchive.Quote original, UUID requestId) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, quote, voice, postId, outingId,
                    original, requestId, false);
        }
        public ChatMessageEntry(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                                String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item,
                                PhoneMessageQuote quote, VoiceMessageRef voice, UUID postId, UUID outingId) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, quote, voice, postId, outingId, null, null);
        }
        public ChatMessageEntry(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                                String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item,
                                PhoneMessageQuote quote, VoiceMessageRef voice, UUID postId) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, quote, voice, postId, null);
        }
        public ChatMessageEntry(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                                String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item,
                                PhoneMessageQuote quote, VoiceMessageRef voice) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, quote, voice, null);
        }
        /** 兼容旧的无 voice 字段的 9 参构造（voice 默认 null；旧 JSON 同样得到 null）。 */
        public ChatMessageEntry(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                                String emote, String image,
                                com.huhutalk.phone.ItemTransfer.Payload item,
                                PhoneMessageQuote quote) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, quote, null);
        }

        /** 兼容旧的无 quote / voice 字段的 8 参构造。 */
        public ChatMessageEntry(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                                String emote, String image,
                                com.huhutalk.phone.ItemTransfer.Payload item) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, null, null);
        }

        /** 兼容旧的无 item / quote / voice 字段的 7 参构造。 */
        public ChatMessageEntry(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                                String emote, String image) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, null, null, null);
        }
    }
}
