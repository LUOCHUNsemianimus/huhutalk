package com.huhutalk.phone.pages;

final class GroupChatResume {
    private GroupChatResume() {}

    static boolean refresh(boolean acknowledgedSend, long latest, long coveredLatest, long loadedTail) {
        return acknowledgedSend || latest > Math.max(coveredLatest, loadedTail);
    }
}
