package dev.buninsil.nexusbuddy.entity;

import java.util.EnumSet;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import dev.buninsil.nexusbuddy.BuddyLog;
import net.minecraft.core.Direction;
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
    private int breakingTicks;
    private BlockPos breakingTarget;
    private int pickupMessageCooldown;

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
        BuddyLog.info("Wood task accepted by buddy " + getUUID() + " at " + blockPosition());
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
        if (pickupMessageCooldown > 0) pickupMessageCooldown--;
        collectNearbyDrops();
        if (!"gather_logs".equals(task) || actionCooldown > 0) return;

        ServerPlayer owner = ownerId == null ? null : serverLevel.getServer().getPlayerList().getPlayer(ownerId);
        if (owner == null || !owner.isAlive()) return;

        if (bag.isEmpty() && targetBlock == null) {
            targetBlock = findNearestLog(serverLevel, owner);
            if (targetBlock == null) {
                BuddyLog.warn("No log blocks found near buddy " + getUUID() + " at " + blockPosition());
                finishWoodTask(owner);
                return;
            }
        }

        if (targetBlock == null) {
            targetBlock = findNearestLog(serverLevel, owner);
            if (targetBlock == null) {
                finishWoodTask(owner);
                return;
            }
        }

        BlockState state = serverLevel.getBlockState(targetBlock);
        if (!state.is(BlockTags.LOGS)) {
            BuddyLog.warn("Selected log target is no longer a log: " + targetBlock);
            targetBlock = null;
            breakingTarget = null;
            breakingTicks = 0;
            getNavigation().stop();
            return;
        }

        // Navigate to a clear block beside the trunk, never into the log itself.
        BlockPos approach = findApproachPosition(serverLevel, targetBlock);
        if (approach == null) {
            BuddyLog.warn("No reachable approach position for log " + targetBlock + " from " + blockPosition());
            getNavigation().stop();
            actionCooldown = 20;
            targetBlock = null;
            return;
        }

        double distanceToApproach = distanceToSqr(
                approach.getX() + 0.5D, approach.getY(), approach.getZ() + 0.5D);
        if (distanceToApproach > 3.2D) {
            var path = getNavigation().createPath(approach, 0);
            if (path != null && path.canReach()) {
                boolean started = getNavigation().moveTo(path, 1.0D);
                BuddyLog.info("Path to log approach " + approach + " for target " + targetBlock
                        + " | pathNodes=" + path.getNodeCount() + " | started=" + started);
            } else {
                BuddyLog.warn("Pathfinder returned no reachable path to " + approach + " for log " + targetBlock);
                targetBlock = null;
            }
            actionCooldown = 10;
            return;
        }

        getNavigation().stop();
        getLookControl().setLookAt(targetBlock.getX() + 0.5D, targetBlock.getY() + 0.5D,
                targetBlock.getZ() + 0.5D);
        if (!targetBlock.equals(breakingTarget)) {
            breakingTarget = targetBlock.immutable();
            float hardness = state.getDestroySpeed(serverLevel, targetBlock);
            if (hardness < 0.0F) {
                BuddyLog.warn("Refusing to break unbreakable log at " + targetBlock);
                targetBlock = null;
                breakingTarget = null;
                actionCooldown = 20;
                return;
            }
            breakingTicks = Math.max(8, Math.min(80, (int) Math.ceil(30.0D * Math.max(0.25D, hardness))));
            BuddyLog.info("Started survival-style log breaking at " + targetBlock
                    + " | hardness=" + hardness + " | ticks=" + breakingTicks);
        }
        if (breakingTicks > 0) {
            breakingTicks--;
            return;
        }
        BlockPos brokenTarget = targetBlock;
        boolean broken = serverLevel.destroyBlock(brokenTarget, true, this);
        BuddyLog.info("Finished survival-style log break " + brokenTarget + " | success=" + broken
                + " | blockAfter=" + serverLevel.getBlockState(brokenTarget));
        actionCooldown = broken ? 8 : 20;
        targetBlock = null;
        breakingTarget = null;
        breakingTicks = 0;
    }

    private BlockPos findNearestLog(ServerLevel level, ServerPlayer owner) {
        BlockPos origin = blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-8, -4, -8), origin.offset(8, 6, 8))) {
            if (!level.getBlockState(pos).is(BlockTags.LOGS)) continue;
            if (pos.distToCenterSqr(owner.position()) < 16.0D) continue;
            double d = pos.distToCenterSqr(position());
            if (d < bestDistance) { bestDistance = d; best = pos.immutable(); }
        }
        return best;
    }

    private BlockPos findApproachPosition(ServerLevel level, BlockPos log) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        int[][] offsets = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
        for (int[] offset : offsets) {
            BlockPos candidate = new BlockPos(log.getX() + offset[0], log.getY(), log.getZ() + offset[1]);
            if (!level.getBlockState(candidate).isAir() || !level.getBlockState(candidate.above()).isAir()) continue;
            if (!level.getBlockState(candidate.below()).isFaceSturdy(level, candidate.below(), Direction.UP)) continue;
            var path = getNavigation().createPath(candidate, 0);
            if (path == null || !path.canReach()) continue;
            double distance = candidate.distToCenterSqr(position());
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    private void collectNearbyDrops() {
        if (!(level() instanceof ServerLevel serverLevel)) return;
        ServerPlayer owner = ownerId == null ? null : serverLevel.getServer().getPlayerList().getPlayer(ownerId);
        int collected = 0;
        for (ItemEntity itemEntity : serverLevel.getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(5.0D))) {
            ItemStack remainder = itemEntity.getItem().copy();
            int originalCount = remainder.getCount();

            // Deliver directly when the owner is nearby; store any overflow in the buddy's bag.
            if (owner != null && owner.isAlive() && distanceToSqr(owner) <= 64.0D) {
                owner.getInventory().add(remainder);
            }
            if (!remainder.isEmpty()) remainder = bag.addItem(remainder);
            int accepted = originalCount - remainder.getCount();
            if (accepted > 0) collected += accepted;

            if (remainder.isEmpty()) itemEntity.discard();
            else itemEntity.setItem(remainder);
        }
        if (collected > 0) {
            BuddyLog.info("Picked up " + collected + " dropped item(s); bagItems=" + countBagItems());
            if (owner != null && pickupMessageCooldown == 0) {
                owner.sendSystemMessage(Component.literal("§b[Нексус] §fПодобрал предметы: "
                        + collected + ". " + (countBagItems() > 0 ? "Часть храню у себя." : "Передал тебе.")));
                pickupMessageCooldown = 40;
            }
        }
    }

    private int countBagItems() {
        int count = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) count += bag.getItem(i).getCount();
        return count;
    }

    public int deliverItems(ServerPlayer owner) {
        int delivered = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack stack = bag.getItem(i);
            if (stack.isEmpty()) continue;
            int before = stack.getCount();
            ItemStack remainder = stack.copy();
            owner.getInventory().add(remainder);
            delivered += before - remainder.getCount();
            bag.setItem(i, remainder);
        }
        BuddyLog.info("Manual item delivery to " + owner.getGameProfile().getName()
                + " | delivered=" + delivered + " | remaining=" + countBagItems());
        return delivered;
    }

    private void finishWoodTask(ServerPlayer owner) {
        getNavigation().stop();
        if (distanceToSqr(owner) > 16.0D) {
            getNavigation().moveTo(owner, 1.1D);
            actionCooldown = 20;
            return;
        }
        int delivered = deliverItems(owner);
        task = "idle";
        following = true;
        BuddyLog.info("Wood task finished for owner " + owner.getGameProfile().getName()
                + " | deliveredItems=" + delivered + " | buddy=" + getUUID());
        owner.sendSystemMessage(Component.literal("§b[Нексус] §fПринёс древесину. Передал в твой инвентарь: " + delivered + " предметов."));
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (ownerId != null) tag.putUUID("Owner", ownerId);
        tag.putBoolean("Following", following);
        tag.putString("BuddyTask", task);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        ownerId = tag.hasUUID("Owner") ? tag.getUUID("Owner") : null;
        following = !tag.contains("Following") || tag.getBoolean("Following");
        task = tag.getString("BuddyTask");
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
