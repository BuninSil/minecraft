package dev.buninsil.nexusbuddy.entity;

import dev.buninsil.nexusbuddy.NexusBuddy;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredHolder;

public final class ModEntities {
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, NexusBuddy.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<BuddyEntity>> BUDDY =
            ENTITY_TYPES.register("buddy", () -> EntityType.Builder
                    .of(BuddyEntity::new, MobCategory.MISC)
                    .sized(0.6F, 1.95F)
                    .clientTrackingRange(10)
                    .build("nexusbuddy:buddy"));

    private ModEntities() {}
}
