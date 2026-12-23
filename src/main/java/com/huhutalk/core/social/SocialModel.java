package com.huhutalk.core.social;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/** A single fresh, tool-free request. Supply only context authorized for the intended audience. */
@FunctionalInterface
public interface SocialModel {
    CompletableFuture<Reply> request(String instruction, String authorizedInput);

    /** Only adapters that own the transport boundary implement this interface. */
    interface Tracked extends SocialModel {
        @Override
        default CompletableFuture<Reply> request(String instruction, String authorizedInput) {
            return request(instruction, authorizedInput, null);
        }

        CompletableFuture<Reply> request(String instruction, String authorizedInput, DispatchObserver observer);
    }

    interface DispatchObserver {
        default boolean freeThought() { return false; }

        boolean beforeSend(String provider, String model) throws IOException;

        void response(int httpStatus, SocialPolicyStore.Usage usage) throws IOException;
    }

    record Reply(SocialPolicyStore.Status status, String text, String result, SocialPolicyStore.Usage usage) {}
}
