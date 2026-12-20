package dev.buninsil.nexusbuddy;

import dev.buninsil.nexusbuddy.command.BuddyCommands;
import dev.buninsil.nexusbuddy.entity.BuddyEntity;
import dev.buninsil.nexusbuddy.entity.ModEntities;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;

@Mod(NexusBuddy.MOD_ID)
public final class NexusBuddy {
    public static final String MOD_ID = "nexusbuddy";

    public NexusBuddy(IEventBus modBus) {
        BuddyLog.startSession("0.1.0");
        BuddyLog.info("Mod constructor initialized");
        ModEntities.ENTITY_TYPES.register(modBus);
        modBus.addListener(this::registerAttributes);
        NeoForge.EVENT_BUS.addListener(BuddyCommands::registerCommands);
    }

    private void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(ModEntities.BUDDY.get(), BuddyEntity.createAttributes().build());
        BuddyLog.info("Buddy entity attributes registered");
    }
}
