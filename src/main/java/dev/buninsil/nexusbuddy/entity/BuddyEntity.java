package dev.buninsil.nexusbuddy.entity;

import java.util.EnumSet;
import java.util.UUID;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

public class BuddyEntity extends PathfinderMob {
    private UUID ownerId;
    private boolean following = true;

    public BuddyEntity(EntityType<? extends BuddyEntity> type, Level level) {
        super(type, level);
        this.setCustomName(Component.literal("Нексус"));
        this.setCustomNameVisible(true);
        this.setPersistenceRequired();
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
        this.goalSelector.addGoal(2, new FollowOwnerGoal(this, 1.15D, 3.0D, 18.0D));
        this.goalSelector.addGoal(5, new WaterAvoidingRandomStrollGoal(this, 0.8D));
        this.goalSelector.addGoal(6, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(7, new RandomLookAroundGoal(this));
    }

    public void setOwner(ServerPlayer player) {
        this.ownerId = player.getUUID();
    }

    public UUID getOwnerId() {
        return ownerId;
    }

    public void setFollowing(boolean value) {
        this.following = value;
    }

    public boolean isFollowing() {
        return following;
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (ownerId != null) tag.putUUID("Owner", ownerId);
        tag.putBoolean("Following", following);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        ownerId = tag.hasUUID("Owner") ? tag.getUUID("Owner") : null;
        following = !tag.contains("Following") || tag.getBoolean("Following");
    }

    private static final class FollowOwnerGoal extends Goal {
        private final BuddyEntity buddy;
        private final double speed;
        private final double startDistance;
        private final double stopDistance;
        private ServerPlayer owner;

        private FollowOwnerGoal(BuddyEntity buddy, double speed, double startDistance, double stopDistance) {
            this.buddy = buddy;
            this.speed = speed;
            this.startDistance = startDistance;
            this.stopDistance = stopDistance;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            if (!buddy.following || buddy.ownerId == null || buddy.level().isClientSide) return false;
            Player player = buddy.level().getPlayerByUUID(buddy.ownerId);
            if (!(player instanceof ServerPlayer serverPlayer) || !serverPlayer.isAlive()) return false;
            owner = serverPlayer;
            return buddy.distanceToSqr(owner) > startDistance * startDistance;
        }

        @Override
        public boolean canContinueToUse() {
            return buddy.following && owner != null && owner.isAlive()
                    && buddy.distanceToSqr(owner) > stopDistance * stopDistance
                    && !buddy.getNavigation().isDone();
        }

        @Override
        public void start() {
            buddy.getNavigation().moveTo(owner, speed);
        }

        @Override
        public void tick() {
            if (owner != null && buddy.distanceToSqr(owner) > stopDistance * stopDistance) {
                buddy.getLookControl().setLookAt(owner, 10.0F, buddy.getMaxHeadXRot());
                if (buddy.getNavigation().isDone()) buddy.getNavigation().moveTo(owner, speed);
            }
        }

        @Override
        public void stop() {
            owner = null;
            buddy.getNavigation().stop();
        }
    }
}
