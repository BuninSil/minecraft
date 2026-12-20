package dev.buninsil.nexusbuddy;

import dev.buninsil.nexusbuddy.entity.ModEntities;
import dev.buninsil.nexusbuddy.entity.BuddyEntity;
import dev.buninsil.nexusbuddy.command.BuddyCommands;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;

@Mod(NexusBuddy.MOD_ID)
public final class NexusBuddy {
    public static final String MOD_ID = "nexusbuddy";

    public NexusBuddy(FMLJavaModLoadingContext context) {
        IEventBus modBus = context.getModEventBus();
        ModEntities.ENTITY_TYPES.register(modBus);
        modBus.addListener(this::registerAttributes);
        NeoForge.EVENT_BUS.addListener(BuddyCommands::registerCommands);
    }

    private void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(ModEntities.BUDDY.get(), BuddyEntity.createAttributes().build());
    }
}
