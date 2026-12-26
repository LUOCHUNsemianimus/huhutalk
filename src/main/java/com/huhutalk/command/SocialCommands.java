package com.huhutalk.command;

import com.huhutalk.HuhuTalk;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Channel;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.Locale;
import java.util.function.UnaryOperator;

final class SocialCommands {
    private static final String KEY = "message.huhutalk.social.";

    private SocialCommands() {}

    static LiteralArgumentBuilder<CommandSourceStack> create() {
        var world = Commands.literal("world").requires(source -> source.hasPermission(2))
                .executes(withPolicy((context, policy) -> showWorld(context.getSource(), policy)));
        var activity = Commands.literal("activity");
        for (Activity value : Activity.values()) {
            activity.then(Commands.literal(activityName(value)).executes(withPolicy((context, policy) -> {
                policy.setWorld(policy.world().withActivity(value));
                return showWorld(context.getSource(), policy);
            })));
        }
        world.then(activity);
        world.then(Commands.literal("daily_limit")
                .executes(withPolicy((context, policy) -> showWorld(context.getSource(), policy)))
                .then(Commands.argument("calls", IntegerArgumentType.integer(0))
                        .executes(withPolicy((context, policy) -> changeBudget(context.getSource(), policy, true,
                                saved -> saved.withBudget(IntegerArgumentType.getInteger(context, "calls"),
                                        false, saved.budgetPaused())))))
                .then(Commands.literal("unlimited").executes(withPolicy((context, policy) ->
                        changeBudget(context.getSource(), policy, true,
                                saved -> saved.withBudget(saved.dailyLimit(), true, saved.budgetPaused())))))
                .then(Commands.literal("pause").executes(withPolicy((context, policy) ->
                        changeBudget(context.getSource(), policy, false,
                                saved -> saved.withBudget(saved.dailyLimit(), saved.unlimited(), true)))))
                .then(Commands.literal("resume").executes(withPolicy((context, policy) ->
                        changeBudget(context.getSource(), policy, false,
                                saved -> saved.withBudget(saved.dailyLimit(), saved.unlimited(), false))))));

        var owner = Commands.literal("owner").requires(source -> source.getEntity() instanceof ServerPlayer);
        addRestrictions(owner, false);
        var maidId = Commands.argument("stable_id", StringArgumentType.word());
        addRestrictions(maidId, true);
        return Commands.literal("social").executes(withPolicy((context, policy) -> showWorld(context.getSource(), policy)))
                .then(world).then(owner).then(Commands.literal("maid")
                        .requires(source -> source.getEntity() instanceof ServerPlayer)
                        .executes(context -> {
                            var source = context.getSource();
                            var player = source.getPlayerOrException();
                            var maids = new java.util.LinkedHashMap<String, String>();
                            if (MaidModPresence.isLoaded()) {
                                MaidGroupChatMembers.spaceMaids(source.getServer()).forEach((id, maid) -> {
                                    if (player.getUUID().equals(maid.owner()) && SpaceService.ownedSocialMaid(player, id).isPresent()) {
                                        maids.put(id, maid.name());
                                    }
                                });
                            }
                            if (maids.isEmpty()) source.sendFailure(Component.translatable(KEY + "no_maids"));
                            maids.forEach((id, name) -> source.sendSuccess(() ->
                                    Component.translatable(KEY + "maid_entry", name, id).withStyle(style ->
                                            style.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                                                    "/huhutalk social maid " + id))), false));
                            return maids.size();
                        }).then(maidId));
    }

    private static void addRestrictions(ArgumentBuilder<CommandSourceStack, ?> node, boolean maid) {
        node.executes(restrictionCommand(maid, null, false));
        for (String field : new String[]{"social", "private_chat"}) {
            node.then(Commands.literal(field)
                    .then(Commands.literal("block").executes(restrictionCommand(maid, field, true)))
                    .then(Commands.literal("inherit").executes(restrictionCommand(maid, field, false))));
        }
    }

    private static Command<CommandSourceStack> restrictionCommand(boolean maid, String field, boolean block) {
        return withPolicy((context, policy) -> {
            var source = context.getSource();
            ServerPlayer owner = source.getPlayerOrException();
            var ownerId = owner.getUUID();
            SocialPolicyStore.Scope scope = null;
            if (maid) {
                String stableId = StringArgumentType.getString(context, "stable_id");
                var owned = SpaceService.ownedSocialMaid(owner, stableId);
                if (owned.isEmpty()) {
                    source.sendFailure(Component.translatable(KEY + "maid_unavailable"));
                    return 0;
                }
                scope = owned.get();
            }
            Restrictions restrictions = maid ? policy.maidRestrictions(scope) : policy.ownerRestrictions(ownerId);
            if (field != null) {
                restrictions = field.equals("social") ? restrictions.withSocialBlocked(block)
                        : restrictions.withBlocked(Channel.PRIVATE_CHAT, block);
                if (maid) policy.setMaidRestrictions(scope, restrictions);
                else policy.setOwnerRestrictions(ownerId, restrictions);
            }
            var effective = maid ? policy.effective(scope) : policy.effectiveOwner(ownerId);
            Restrictions saved = restrictions;
            source.sendSuccess(() -> Component.translatable(KEY + "restrictions", label(saved.blockSocial()),
                    label(saved.blockPrivateChat()), effectiveLabel(effective.social()),
                    effectiveLabel(effective.privateChat())), false);
            return 1;
        });
    }

    private static Component label(boolean block) {
        return Component.translatable(KEY + (block ? "block" : "inherit"));
    }

    private static Component effectiveLabel(boolean enabled) {
        return Component.translatable(KEY + (enabled ? "allowed" : "blocked"));
    }

    private static int changeBudget(CommandSourceStack source, SocialPolicyStore policy, boolean editsLimit,
                                    UnaryOperator<WorldPolicy> update) throws IOException {
        synchronized (policy) {
            if (editsLimit && policy.controls().unlimited()) {
                source.sendFailure(Component.translatable(KEY + "restore_limits"));
                return 0;
            }
            policy.setWorld(update.apply(policy.world()));
            return showWorld(source, policy);
        }
    }

    private static int showWorld(CommandSourceStack source, SocialPolicyStore policy) {
        WorldPolicy world = policy.world();
        int used = policy.usedToday(System.currentTimeMillis());
        source.sendSuccess(() -> Component.translatable(KEY + "world",
                Component.translatable(KEY + "activity." + activityName(world.activity())), used, world.dailyLimit(),
                Component.translatable("gui.huhutalk.social." + ((world.unlimited() || policy.controls().unlimited()) ? "budget_unlimited" : "budget_limited")),
                Component.translatable("gui.huhutalk.social." + (world.budgetPaused() ? "budget_paused" : "budget_active"))), false);
        return 1;
    }

    private static String activityName(Activity activity) {
        return activity.name().toLowerCase(Locale.ROOT);
    }

    private static Command<CommandSourceStack> withPolicy(PolicyCommand command) {
        return context -> {
            try {
                return command.run(context, SpaceService.socialPolicy(context.getSource().getServer()));
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Social policy command could not access world storage", failure);
                context.getSource().sendFailure(Component.translatable(KEY + "storage_error"));
                return 0;
            }
        };
    }

    @FunctionalInterface
    private interface PolicyCommand {
        int run(CommandContext<CommandSourceStack> context, SocialPolicyStore policy)
                throws IOException, com.mojang.brigadier.exceptions.CommandSyntaxException;
    }
}
