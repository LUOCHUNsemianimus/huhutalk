package com.huhutalk.client.assist;

import com.huhutalk.common.assist.AskAiNamedTarget;
import com.huhutalk.common.assist.AskAiNamedTarget.Span;
import com.huhutalk.common.chat.GroupChat.Group;

import java.util.List;

public final class AskAiGroupDirectory {
    public record Selection(List<Group> groups, boolean unknownReference) {}

    private record Hit(Group group, Span span) {}

    private AskAiGroupDirectory() {}

    public static Selection resolve(String question, List<Group> groups) {
        String normalized = AskAiNamedTarget.normalize(question);
        var hits = groups.stream().flatMap(group -> AskAiNamedTarget.mentions(normalized, group.name()).stream()
                .map(span -> new Hit(group, span))).toList();
        var matches = hits.stream().filter(hit -> hits.stream().noneMatch(other -> other.span().strictlyCovers(hit.span())))
                .map(Hit::group).distinct().toList();
        boolean unknown = AskAiNamedTarget.explicitReferences(normalized).stream()
                .anyMatch(ref -> hits.stream().noneMatch(hit -> hit.span().overlaps(ref)));
        return new Selection(matches, unknown);
    }
}
