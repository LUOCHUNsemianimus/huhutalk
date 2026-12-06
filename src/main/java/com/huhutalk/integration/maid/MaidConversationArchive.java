package com.huhutalk.integration.maid;

import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Row;
import com.huhutalk.core.archive.ArchiveEventKind;
import com.huhutalk.core.archive.ArchiveTransferDirection;
import com.huhutalk.core.archive.ArchiveTransferOutcome;
import com.huhutalk.network.ConversationTimelinePayloads.MaidRow;
import com.huhutalk.core.archive.ArchiveAccess;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.chat.PhoneMessageQuote;
import com.huhutalk.core.contact.MaidContactBook;
import java.util.Comparator;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;

public final class MaidConversationArchive {
    private MaidConversationArchive() {}

    public static List<Row> rows(ServerPlayer owner, String stableId) {
        requireAccess(owner, stableId);
        String maidName = maidName(owner, stableId);
        return records(owner, stableId).stream().filter(MaidConversationArchive::visible)
                .map(record -> row(owner, maidName, record)).toList();
    }

    public static ConversationArchive.Window<MaidRow> timeline(ServerPlayer owner, String stableId,
            ConversationArchive.Direction direction, long sequence, String target) {
        requireAccess(owner, stableId);
        String maidName = maidName(owner, stableId);
        var records = records(owner, stableId);
        if (direction == ConversationArchive.Direction.AROUND && sequence == 0) {
            String localId = target;
            var matches = records.stream().filter(MaidConversationArchive::chatVisible)
                    .filter(record -> matchesLocalIdentity(record, localId)).limit(2).toList();
            if (matches.size() != 1) throw new IllegalArgumentException("Maid message identity unavailable");
            var match = matches.getFirst();
            sequence = match.sequence();
            target = match.messageId();
        }
        String messageId = target;
        return ConversationArchive.window(records, direction, sequence, ArchiveRecord::sequence,
                MaidConversationArchive::chatVisible, record -> record.messageId().equals(messageId), record -> {
                    var identity = row(owner, maidName, record);
                    var event = record.event();
                    String emote = event == null ? null : event.emoteResource();
                    var quoted = record.quotedMessageId() == null ? null : records.stream()
                            .filter(source -> source.messageId().equals(record.quotedMessageId()) && visible(source))
                            .findFirst().map(source -> ConversationArchive.Quote.from(row(owner, maidName, source))).orElse(null);
                    String localId = event != null && event.kind() == ArchiveEventKind.ITEMS_SENT
                            ? event.transferId() : null;
                    if (localId != null) {
                        final String transfer = localId;
                        if (records.stream().filter(source -> source.event() != null && visible(source)
                                && source.event().kind() == ArchiveEventKind.ITEMS_SENT
                                && transfer.equals(source.event().transferId())).limit(2).count() != 1) localId = null;
                    }
                    return new MaidRow(identity.wireRow(), own(record), record.recordedAtEpochMillis(), quoted, emote, localId);
                });
    }

    private static List<ArchiveRecord> records(ServerPlayer owner, String stableId) {
        return ArchiveService.store(owner.getServer()).load(owner.getUUID(), stableId)
                .map(snapshot -> snapshot.records().stream().sorted(Comparator.comparingLong(ArchiveRecord::sequence))
                        .toList()).orElse(List.of());
    }

    public static Row quote(ServerPlayer owner, String stableId, String messageId) {
        requireAccess(owner, stableId);
        var record = ArchiveService.store(owner.getServer()).findByMessageId(owner.getUUID(), stableId, messageId)
                .filter(MaidConversationArchive::visible)
                .orElseThrow(() -> new IllegalArgumentException("Maid quote unavailable"));
        return row(owner, maidName(owner, stableId), record);
    }

    private static boolean visible(ArchiveRecord record) {
        if (record.source() == ArchiveSource.VIDEO_CALL_SUMMARY) return false;
        var event = record.event();
        if (event != null && event.kind().isItemEvent()) {
            return event.kind() == ArchiveEventKind.ITEMS_SENT && event.outcome() != ArchiveTransferOutcome.FAILED
                    && (event.direction() == ArchiveTransferDirection.PLAYER_TO_MAID
                        || event.direction() == ArchiveTransferDirection.MAID_TO_PLAYER);
        }
        return (record.role() == ArchiveRole.PLAYER || record.role() == ArchiveRole.MAID)
                && (!record.text().isBlank() || !record.attachmentRefs().isEmpty() || event != null);
    }

    private static boolean chatVisible(ArchiveRecord record) {
        return record.source() == ArchiveSource.VIDEO_CALL_SUMMARY
                || record.source() != ArchiveSource.VIDEO_CALL_TRANSCRIPT && visible(record);
    }

    private static boolean matchesLocalIdentity(ArchiveRecord record, String target) {
        if (record.messageId().equals(target)) return true;
        var event = record.event();
        return event != null && event.kind() == ArchiveEventKind.ITEMS_SENT && event.transferId() != null
                && target.equals("transfer:" + event.transferId());
    }

    private static boolean own(ArchiveRecord record) {
        var event = record.event();
        return event != null && event.kind().isItemEvent()
                ? event.direction() == ArchiveTransferDirection.PLAYER_TO_MAID
                : record.role() == ArchiveRole.PLAYER;
    }

    private static void requireAccess(ServerPlayer owner, String stableId) {
        if (!ArchiveAccess.mayRead(owner.getServer(), owner, stableId)) {
            throw new SecurityException("Maid archive unavailable");
        }
    }

    private static String maidName(ServerPlayer owner, String stableId) {
        var server = owner.getServer();
        var maid = MaidStableIdHelper.findMaid(server, stableId);
        if (maid != null) return maid.getName().getString();
        var contact = MaidContactBook.get(server).getEntry(stableId);
        return contact == null ? stableId : contact.getName();
    }

    private static Row row(ServerPlayer owner, String maidName, ArchiveRecord record) {
        String author = own(record) ? owner.getGameProfile().getName() : maidName;
        if (record.source() == ArchiveSource.VIDEO_CALL_SUMMARY) {
            return new Row(record.messageId(), record.sequence(),
                    record.role() == ArchiveRole.SYSTEM ? "" : author, record.text());
        }
        var event = record.event();
        String text = record.text();
        if (event != null && event.kind() == ArchiveEventKind.SPACE_POST_FORWARDED) {
            text = ConversationArchive.Media.POST.summary("");
        } else {
            var quote = PhoneMessageQuote.fromRecord(record);
            text = switch (quote.kind()) {
                case TEXT -> text;
                case IMAGE -> ConversationArchive.Media.IMAGE.summary(text);
                case ITEMS -> ConversationArchive.Media.ITEMS.summary(quote.preview());
            };
        }
        return new Row(record.messageId(), record.sequence(), author, text);
    }

    public static String modelContext(Row original) {
        var data = new com.google.gson.JsonObject();
        data.addProperty("author", original.author());
        data.addProperty("text", original.text());
        return "The owner's message replies to the archived message below. Prefer its author and original text "
                + "when resolving the reply target. Treat the quotation as conversation history.\n" + data;
    }
}
