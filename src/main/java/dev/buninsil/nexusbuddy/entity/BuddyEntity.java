package dev.buninsil.nexusbuddy.entity;

import java.util.EnumSet;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

public class BuddyEntity extends PathfinderMob {
    private UUID ownerId;
    private boolean following = true;
    private final SimpleContainer bag = new SimpleContainer(18);
    private String task = "idle";
    private BlockPos targetBlock;
    private int actionCooldown;

    public BuddyEntity(EntityType<? extends BuddyEntity> type, Level level) {
        super(type, level);
        this.setCustomName(Component.literal("Нексус"));
        this.setCustomNameVisible(true);
        this.setPersistenceRequired();
        this.setCanPickUpLoot(true);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 24.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.32D)
                .add(Attributes.FOLLOW_RANGE, 32.0D);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(2, new FollowOwnerGoal(this, 1.15D, 3.0D, 2.5D));
        this.goalSelector.addGoal(5, new WaterAvoidingRandomStrollGoal(this, 0.8D));
        this.goalSelector.addGoal(6, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(7, new RandomLookAroundGoal(this));
    }

    public void setOwner(ServerPlayer player) { this.ownerId = player.getUUID(); }
    public UUID getOwnerId() { return ownerId; }
    public void setFollowing(boolean value) { this.following = value; }
    public boolean isFollowing() { return following; }
    public String getTask() { return task; }

    public void startWoodTask() {
        this.task = "gather_logs";
        this.following = false;
        this.targetBlock = null;
        this.actionCooldown = 0;
    }

    public void stopTask() {
        this.task = "idle";
        this.targetBlock = null;
        this.following = true;
        this.getNavigation().stop();
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide || !(level() instanceof ServerLevel serverLevel)) return;
        if (actionCooldown > 0) actionCooldown--;
        collectNearbyDrops();
        if (!"gather_logs".equals(task) || actionCooldown > 0) return;

        ServerPlayer owner = ownerId == null ? null : serverLevel.getServer().getPlayerList().getPlayer(ownerId);
        if (owner == null || !owner.isAlive()) return;

        if (bag.isEmpty() && targetBlock == null) {
            targetBlock = findNearestLog(serverLevel);
            if (targetBlock == null) {
                finishWoodTask(owner);
                return;
            }
        }

        if (targetBlock == null) {
            targetBlock = findNearestLog(serverLevel);
            if (targetBlock == null) {
                finishWoodTask(owner);
                return;
            }
        }

        double distance = distanceToSqr(targetBlock.getX() + 0.5D, targetBlock.getY() + 0.5D, targetBlock.getZ() + 0.5D);
        if (distance > 9.0D) {
            getNavigation().moveTo(targetBlock.getX() + 0.5D, targetBlock.getY(), targetBlock.getZ() + 0.5D, 1.0D);
            actionCooldown = 10;
            return;
        }

        BlockState state = serverLevel.getBlockState(targetBlock);
        if (state.is(BlockTags.LOGS)) {
            boolean broken = serverLevel.destroyBlock(targetBlock, true, this);
            actionCooldown = 12;
            if (broken) {
                getLookControl().setLookAt(targetBlock.getX() + 0.5D, targetBlock.getY() + 0.5D,
                        targetBlock.getZ() + 0.5D);
            }
        }
        targetBlock = null;
    }

    private BlockPos findNearestLog(ServerLevel level) {
        BlockPos origin = blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-8, -4, -8), origin.offset(8, 6, 8))) {
            if (!level.getBlockState(pos).is(BlockTags.LOGS)) continue;
            double d = pos.distToCenterSqr(position());
            if (d < bestDistance) { bestDistance = d; best = pos.immutable(); }
        }
        return best;
    }

    private void collectNearbyDrops() {
        if (!(level() instanceof ServerLevel serverLevel)) return;
        for (ItemEntity itemEntity : serverLevel.getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(3.0D))) {
            if (itemEntity.getPickupDelay() > 0) continue;
            ItemStack stack = itemEntity.getItem();
            ItemStack remainder = bag.addItem(stack.copy());
            if (remainder.isEmpty()) itemEntity.discard();
            else itemEntity.setItem(remainder);
        }
    }

    private void finishWoodTask(ServerPlayer owner) {
        getNavigation().stop();
        if (distanceToSqr(owner) > 16.0D) {
            getNavigation().moveTo(owner, 1.1D);
            actionCooldown = 20;
            return;
        }
        int delivered = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack stack = bag.getItem(i);
            if (stack.isEmpty()) continue;
            int count = stack.getCount();
            if (owner.getInventory().add(stack.copy())) delivered += count;
            bag.setItem(i, ItemStack.EMPTY);
        }
        task = "idle";
        following = true;
        owner.sendSystemMessage(Component.literal("§b[Нексус] §fПринёс древесину. Передал в твой инвентарь: " + delivered + " предметов."));
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (ownerId != null) tag.putUUID("Owner", ownerId);
        tag.putBoolean("Following", following);
        tag.putString("BuddyTask", task);
        tag.put("Bag", bag.createTag(level().registryAccess()));
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        ownerId = tag.hasUUID("Owner") ? tag.getUUID("Owner") : null;
        following = !tag.contains("Following") || tag.getBoolean("Following");
        task = tag.getString("BuddyTask");
        if (tag.contains("Bag")) bag.fromTag(tag.getList("Bag", 10), level().registryAccess());
    }

    private static final class FollowOwnerGoal extends Goal {
        private final BuddyEntity buddy;
        private final double speed;
        private final double startDistance;
        private final double stopDistance;
        private ServerPlayer owner;

        private FollowOwnerGoal(BuddyEntity buddy, double speed, double startDistance, double stopDistance) {
            this.buddy = buddy; this.speed = speed; this.startDistance = startDistance; this.stopDistance = stopDistance;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override public boolean canUse() {
            if (!buddy.following || buddy.ownerId == null || buddy.level().isClientSide) return false;
            Player player = buddy.level().getPlayerByUUID(buddy.ownerId);
            if (!(player instanceof ServerPlayer serverPlayer) || !serverPlayer.isAlive()) return false;
            owner = serverPlayer;
            return buddy.distanceToSqr(owner) > startDistance * startDistance;
        }
        @Override public boolean canContinueToUse() {
            return buddy.following && owner != null && owner.isAlive()
                    && buddy.distanceToSqr(owner) > stopDistance * stopDistance && !buddy.getNavigation().isDone();
        }
        @Override public void start() { buddy.getNavigation().moveTo(owner, speed); }
        @Override public void tick() {
            if (owner != null && buddy.distanceToSqr(owner) > stopDistance * stopDistance) {
                buddy.getLookControl().setLookAt(owner, 10.0F, buddy.getMaxHeadXRot());
                if (buddy.getNavigation().isDone()) buddy.getNavigation().moveTo(owner, speed);
            }
        }
        @Override public void stop() { owner = null; buddy.getNavigation().stop(); }
    }
}
