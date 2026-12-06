package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.api.task.IMaidTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.common.collect.Lists;
import com.huhutalk.HuhuTalk;
import com.mojang.datafixers.util.Pair;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;
import java.util.List;

/** Hidden transient mode; the TLM core brain continues to run. */
public final class TaskAutonomousWork implements IMaidTask {
    public static final TaskAutonomousWork INSTANCE = new TaskAutonomousWork();
    public static final ResourceLocation UID = ResourceLocation.fromNamespaceAndPath(HuhuTalk.MOD_ID, "autonomous_work");
    @Override public ResourceLocation getUid() { return UID; }
    @Override public ItemStack getIcon() { return Items.COMPASS.getDefaultInstance(); }
    @Override @Nullable public SoundEvent getAmbientSound(EntityMaid maid) { return null; }
    @Override public List<Pair<Integer, BehaviorControl<? super EntityMaid>>> createBrainTasks(EntityMaid maid) { return Lists.newArrayList(); }
    @Override public boolean enableLookAndRandomWalk(EntityMaid maid) { return false; }
    @Override public boolean enableEating(EntityMaid maid) { return !AgentTeamCargo.holdsOrderedFood(maid); }
    @Override public boolean isHidden(EntityMaid maid) { return true; }
    @Override public String getMaidActionSummary() { return "Work on the current Agent goal."; }
}
