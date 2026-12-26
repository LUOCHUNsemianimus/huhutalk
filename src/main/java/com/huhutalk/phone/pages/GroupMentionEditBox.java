package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.phone.pages.GroupMentionDraft.Fragment;
import com.huhutalk.phone.pages.GroupMentionDraft.Range;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.SharedConstants;
import net.minecraft.Util;
import net.minecraft.util.Mth;
import org.lwjgl.system.JNI;
import org.lwjgl.system.Platform;
import org.lwjgl.system.windows.User32;

/** Uses the vanilla key bindings with range-based edits for the structured group draft. */
final class GroupMentionEditBox extends EditBox {
    static final class Clipboard {
        private Fragment fragment;
        private int revision;

        void copy(KeyboardHandler keyboard, Fragment selection) {
            if (selection.text().isEmpty()) return;
            int before = revision();
            keyboard.setClipboard(selection.text());
            revision = revision();
            fragment = revision != 0 && revision != before && selection.structured() ? selection : null;
        }

        Fragment paste(KeyboardHandler keyboard) {
            int before = revision();
            String text = keyboard.getClipboard();
            if (fragment != null && before == revision && revision == revision() && fragment.text().equals(text)) {
                return fragment;
            }
            fragment = null;
            return Fragment.plain(text);
        }

        private static int revision() {
            return Platform.get() == Platform.WINDOWS && Windows.CLIPBOARD_SEQUENCE != 0
                    ? JNI.invokeI(Windows.CLIPBOARD_SEQUENCE) : 0;
        }

        private static final class Windows {
            private static final long CLIPBOARD_SEQUENCE =
                    User32.getLibrary().getFunctionAddress("GetClipboardSequenceNumber");
        }
    }

    private final GroupMentionDraft draft;
    private final Clipboard clipboard;
    private int anchor;

    GroupMentionEditBox(Font font, GroupMentionDraft draft, Clipboard clipboard) {
        super(font, 0, 0, 1, 1, Component.empty());
        this.draft = draft;
        this.clipboard = clipboard;
    }

    @Override public void setHighlightPos(int position) {
        super.setHighlightPos(position);
        anchor = Mth.clamp(position, 0, getValue().length());
    }

    @Override public void moveCursorTo(int position) {
        int from = getCursorPosition();
        super.moveCursorTo(draft.snap(position, from));
    }

    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (canConsumeInput()) {
            if (Screen.isCopy(keyCode) || Screen.isCut(keyCode)) {
                Range range = selection();
                clipboard.copy(Minecraft.getInstance().keyboardHandler, draft.copy(range));
                if (Screen.isCut(keyCode)) replace(range, Fragment.plain(""));
                return true;
            }
            if (Screen.isPaste(keyCode)) {
                Fragment paste = clipboard.paste(Minecraft.getInstance().keyboardHandler);
                if (paste.structured()) replace(selection(), paste);
                else insertText(paste.text());
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override public void insertText(String text) {
        Range range = selection();
        String filtered = SharedConstants.filterText(text);
        int room = GroupChat.MAX_TEXT - (getValue().length() - (range.end() - range.start()));
        if (filtered.length() > room) {
            int end = room;
            if (end > 0 && Character.isHighSurrogate(filtered.charAt(end - 1))) end--;
            filtered = filtered.substring(0, end);
        }
        replace(range, Fragment.plain(filtered));
    }

    @Override public void deleteChars(int count) {
        int cursor = getCursorPosition();
        replace(draft.range(cursor, cursor == anchor ? Util.offsetByCodepoints(getValue(), cursor, count) : anchor), Fragment.plain(""));
    }

    private Range selection() {
        return draft.range(getCursorPosition(), anchor);
    }

    private void replace(Range range, Fragment fragment) {
        if (range.start() == range.end() && fragment.text().isEmpty()) return;
        if (draft.replace(range, fragment)) {
            setValue(draft.text());
            super.moveCursorTo(draft.cursor());
            setHighlightPos(draft.cursor());
        }
    }
}
