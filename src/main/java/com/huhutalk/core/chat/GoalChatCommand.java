package com.huhutalk.core.chat;

import java.util.Locale;

public enum GoalChatCommand {
    PAUSE, RESUME, CLEAR, RECALL;

    public static GoalChatCommand parse(String text, boolean team) {
        String phrase = text.strip().toLowerCase(Locale.ROOT).replaceFirst("[。！.!]+$", "").strip();
        return switch (phrase) {
            case "暂停任务", "请暂停任务", "暂停当前任务", "pause task", "pause the task", "please pause the task" -> PAUSE;
            case "继续任务", "请继续任务", "续办任务", "继续当前任务", "resume task", "resume the task",
                 "please resume the task" -> RESUME;
            case "清除小队任务", "取消小队任务", "clear team task", "cancel the team task" -> team ? CLEAR : null;
            case "召回小队", "请召回小队", "recall team", "recall the team" -> team ? RECALL : null;
            case "到我这里来", "来我这里", "请到我这里来", "过来找我", "come here", "come to me",
                 "please come to me" -> team ? null : RECALL;
            case "清除任务", "取消任务", "取消当前任务", "请取消任务", "clear task", "cancel task",
                 "cancel the task", "please cancel the task" -> team ? null : CLEAR;
            default -> null;
        };
    }

    public static String replacement(String text) {
        String leading = text.stripLeading();
        for (String prefix : new String[]{"换任务：", "换任务:", "换目标：", "换目标:", "replace task:"}) {
            if (leading.regionMatches(true, 0, prefix, 0, prefix.length())) {
                return leading.substring(prefix.length()).strip();
            }
        }
        return null;
    }
}
