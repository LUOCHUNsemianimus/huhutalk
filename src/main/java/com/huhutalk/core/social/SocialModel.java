package com.huhutalk.core.social;

import java.util.concurrent.CompletableFuture;

/** A single fresh, tool-free request. Supply only context authorized for the intended audience. */
@FunctionalInterface
public interface SocialModel {
    CompletableFuture<Reply> request(String instruction, String authorizedInput);

    record Reply(SocialPolicyStore.Status status, String text, String result, SocialPolicyStore.Usage usage) {}
}
