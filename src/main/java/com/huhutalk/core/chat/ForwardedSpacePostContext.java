package com.huhutalk.core.chat;

import com.google.gson.JsonObject;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceSubject;

final class ForwardedSpacePostContext {
    private ForwardedSpacePostContext() {}

    static String message(Post post, SpaceSubject forwarder, SpaceSubject recipient,
                          String forwarderName, String authorName) {
        var author = post.author();
        String relation;
        if (author.equals(forwarder)) {
            relation = "forwarder_and_owner";
        } else if (author.equals(recipient)) {
            relation = "recipient_maid";
        } else {
            relation = switch (author.kind()) {
                case PLAYER -> "other_player";
                case MAID -> "other_maid";
            };
        }

        var data = new JsonObject();
        data.addProperty("author_type", author.kind().name());
        data.addProperty("author_relation", relation);
        if (authorName != null && !authorName.isBlank()) {
            data.addProperty("author_display_name", authorName);
        }
        data.addProperty("forwarder_relation", "owner");
        data.addProperty("forwarder_display_name", forwarderName);
        data.addProperty("quoted_post_text", post.text());
        data.addProperty("has_images", !post.images().isEmpty());
        data.addProperty("has_voice", post.voice() != null);
        return "Forwarded post data (JSON): " + data;
    }
}
