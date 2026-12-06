package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.api.task.IAttackTask;
import com.github.tartaricacid.touhoulittlemaid.api.task.IRangedAttackTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskFishing;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskMilk;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskNormalFarm;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.core.agent.AgentAnimalAction;
import com.huhutalk.core.agent.AgentCropAction;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeType;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

final class GroupTeamRoles {
    enum Role {
        AUTO("自动"), HUNTER("猎手"), GUARD("护卫"), GATHERER("采集");

        final String label;

        Role(String label) {
            this.label = label;
        }

        static Role parse(String text) {
            return switch (text.toLowerCase(Locale.ROOT)) {
                case "自动", "自动分工", "auto" -> AUTO;
                case "猎手", "hunter" -> HUNTER;
                case "护卫", "guard" -> GUARD;
                case "采集", "采集员", "gatherer" -> GATHERER;
                default -> null;
            };
        }
    }

    record Request(String name, Role role) {
        private static final Pattern COMMAND = Pattern.compile(
                "(?i)^(?:职责|role)\\s+(.+?)\\s+([^\\s]+)$");
        private static final Pattern DIRECT = Pattern.compile(
                "^(.+?)(?:\\s*[，,]\\s*|\\s+)?(?:请)?(?:负责|担任|改任|改为)\\s*"
                        + "(猎手|护卫|采集员|采集|自动分工|自动)[。！!]?$");

        static Request parse(String text) {
            String body = text.strip();
            if (body.startsWith(GroupTeamRequest.PREFIX)) {
                body = body.substring(GroupTeamRequest.PREFIX.length()).strip();
            }
            var match = COMMAND.matcher(body);
            if (!match.matches()) {
                match = DIRECT.matcher(body);
                if (!match.matches()) return null;
            }
            return new Request(match.group(1).strip(), Role.parse(match.group(2)));
        }

        Member target(Group group, List<Mention> mentions, Set<Actor> targets) {
            if (!mentions.isEmpty()) {
                if (mentions.size() != 1 || targets.size() != 1) return null;
                var actor = mentions.getFirst().target();
                var member = group.member(actor);
                return targets.contains(actor) && actor.kind() == GroupChat.Kind.MAID && member != null
                        && name.equals(GroupChat.mentionText(member)) ? member : null;
            }
            String exact = name.startsWith("@") ? name.substring(1) : name;
            var matches = group.members().stream().filter(member -> member.actor().kind() == GroupChat.Kind.MAID
                    && member.name().equalsIgnoreCase(exact)).toList();
            return matches.size() == 1 ? matches.getFirst() : null;
        }
    }

    record Capability(EntityMaid maid, MaidLifeProfile profile) {
        double health() {
            return maid.getHealth() / maid.getMaxHealth();
        }

        boolean protectedForCombat() {
            return health() >= 0.6 && (maid.getArmorValue() >= 2 || maid.getOffhandItem().getItem() instanceof ShieldItem);
        }

        boolean needsEscort() {
            return !protectedForCombat();
        }

        boolean canHunt(boolean dangerous) {
            return health() >= 0.5 && (!dangerous || protectedForCombat())
                    && (has(stack -> stack.is(ItemTags.AXES)) || AgentAnimalAction.hasNativeHuntingWeapon(maid));
        }

        boolean has(Predicate<ItemStack> predicate) {
            if (usable(maid.getMainHandItem()) && predicate.test(maid.getMainHandItem())) return true;
            var inventory = maid.getAvailableBackpackInv();
            for (int i = 0; i < inventory.getSlots(); i++) {
                var stack = inventory.getStackInSlot(i);
                if (usable(stack) && predicate.test(stack)) return true;
            }
            return false;
        }

        double score(Role role, String item) {
            double experience = 0;
            if (profile != null) {
                var career = profile.career();
                experience = tenure(role, item, career.current());
                for (var prior : career.previous()) experience = Math.max(experience, tenure(role, item, prior));
            }
            boolean suited = matches(maid.getTask(), role, item);
            double equipment = switch (role) {
                case GUARD, HUNTER -> Math.min(20, maid.getArmorValue()) * 0.25;
                case GATHERER -> suitedTool(item) ? 8 : 0;
                case AUTO -> 0;
            };
            return equipment + experience + (suited ? 4 : 0) + health() * 2
                    + maid.getFavorabilityManager().getLevel() * 0.25;
        }

        private double tenure(Role role, String item, MaidLifeProfile.WorkTenure tenure) {
            if (tenure == null || tenure.taskId() == null) return 0;
            var id = ResourceLocation.tryParse(tenure.taskId());
            var task = id == null ? null : TaskManager.findTask(id).orElse(null);
            return matches(task, role, item) ? Math.min(4, tenure.observedTicks() / 1200.0) : 0;
        }

        private boolean suitedTool(String item) {
            if (item == null) return false;
            if (fish(item)) return has(stack -> stack.getItem() instanceof FishingRodItem);
            if (AgentCropAction.seedFor(item) != null) return has(stack -> stack.getItem() instanceof HoeItem);
            if (item.endsWith("_log") || item.endsWith("_stem") || item.endsWith("_planks")) {
                return has(stack -> stack.is(ItemTags.AXES));
            }
            if (item.endsWith("sand") || item.contains("clay")) return has(stack -> stack.is(ItemTags.SHOVELS));
            if (item.contains("iron") || item.endsWith("stone") || item.endsWith(":diamond") || item.endsWith("_ore")) {
                return has(stack -> stack.is(ItemTags.PICKAXES));
            }
            return false;
        }

        IAttackTask guardTask() {
            if (!protectedForCombat()) return null;
            return TaskManager.getTaskIndex().stream()
                    .filter(IAttackTask.class::isInstance).map(IAttackTask.class::cast)
                    .filter(task -> task.isEnable(maid) && !task.isHidden(maid) && guardWeapon(task))
                    .min(Comparator.comparingInt((IAttackTask task) -> task == maid.getTask() ? 0
                            : task instanceof IRangedAttackTask ? 1 : 2))
                    .orElse(null);
        }

        private boolean guardWeapon(IAttackTask task) {
            return has(stack -> task.isWeapon(maid, stack) && ammunition(stack));
        }

        private boolean ammunition(ItemStack stack) {
            return !(stack.getItem() instanceof ProjectileWeaponItem weapon)
                    || weapon.getSupportedHeldProjectiles().test(maid.getOffhandItem())
                    || has(weapon.getAllSupportedProjectiles());
        }

        boolean equip(IAttackTask task) {
            return com.github.tartaricacid.touhoulittlemaid.util.TaskEquipUtil.tryEquipFromBackpack(
                    maid, stack -> usable(stack) && task.isWeapon(maid, stack) && ammunition(stack));
        }
    }

    static Capability inspect(ServerPlayer owner, EntityMaid maid, GroupTeamLedger.Worker worker) throws IOException {
        return new Capability(maid, SpaceService.maidLifeProfile(owner, maid, worker.stableId().toString()).orElse(null));
    }

    static Role workRole(ServerLevel level, String item, boolean live) {
        return !live && !item.equals("minecraft:milk_bucket") && AgentCropAction.seedFor(item) == null
                && (AgentAnimalAction.isAnimalProduct(level, item) || AgentAnimalAction.isHostileProduct(level, item))
                && !hasProductionRecipe(level, item)
                ? Role.HUNTER : Role.GATHERER;
    }

    static boolean dangerous(ServerLevel level, String item) {
        return AgentCropAction.seedFor(item) == null && !AgentAnimalAction.isAnimalProduct(level, item)
                && AgentAnimalAction.isHostileProduct(level, item) && !hasProductionRecipe(level, item);
    }

    private static boolean hasProductionRecipe(ServerLevel level, String item) {
        // A mob drop can also be an ordinary production output, as with sticks in witch loot.
        return level.getRecipeManager().getRecipes().stream().map(holder -> holder.value())
                .filter(recipe -> recipe instanceof CraftingRecipe || recipe.getType() == RecipeType.SMELTING)
                .filter(recipe -> !recipe.getIngredients().isEmpty())
                .map(recipe -> recipe.getResultItem(level.registryAccess()))
                .anyMatch(result -> !result.isEmpty()
                        && item.equals(BuiltInRegistries.ITEM.getKey(result.getItem()).toString()));
    }

    private static boolean fish(String item) {
        return switch (item) {
            case "minecraft:cod", "minecraft:salmon", "minecraft:tropical_fish", "minecraft:pufferfish",
                    "minecraft:enchanted_book" -> true;
            default -> false;
        };
    }

    private static boolean matches(com.github.tartaricacid.touhoulittlemaid.api.task.IMaidTask task, Role role, String item) {
        if (role == Role.GUARD || role == Role.HUNTER) return task instanceof IAttackTask;
        return role == Role.GATHERER && item != null && (fish(item) && task instanceof TaskFishing
                || AgentCropAction.seedFor(item) != null && task instanceof TaskNormalFarm
                || item.equals("minecraft:milk_bucket") && task instanceof TaskMilk);
    }

    private static boolean usable(ItemStack stack) {
        return !stack.isEmpty() && (!stack.isDamageableItem() || stack.getDamageValue() < stack.getMaxDamage() - 1);
    }

    private GroupTeamRoles() {}
}
