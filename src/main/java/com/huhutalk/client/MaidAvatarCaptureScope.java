package com.huhutalk.client;

final class MaidAvatarCaptureScope {
    private static final ThreadLocal<Object> SUBJECT = new ThreadLocal<>();

    private MaidAvatarCaptureScope() {}

    static boolean contains(Object subject) {
        return subject != null && SUBJECT.get() == subject;
    }

    static void render(Object subject, Runnable draw) {
        Object previous = SUBJECT.get();
        SUBJECT.set(subject);
        try {
            draw.run();
        } finally {
            if (previous == null) {
                SUBJECT.remove();
            } else {
                SUBJECT.set(previous);
            }
        }
    }
}
