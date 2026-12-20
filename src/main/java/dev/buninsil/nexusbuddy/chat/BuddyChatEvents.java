package dev.buninsil.nexusbuddy.chat;

import dev.buninsil.nexusbuddy.NexusBuddy;
import dev.buninsil.nexusbuddy.ai.BuddyAI;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.ServerChatEvent;

@EventBusSubscriber(modid = NexusBuddy.MOD_ID)
public final class BuddyChatEvents {
    private BuddyChatEvents() {}

    @SubscribeEvent
    public static void onChat(ServerChatEvent event) {
        String message = event.getMessage().getString().trim();
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        if (!(lower.startsWith("нексус") || lower.startsWith("@нексус")
                || lower.startsWith("nexus") || lower.startsWith("@nexus"))) return;

        String request = message.replaceFirst("(?i)^@?(нексус|nexus)[,: ]*", "").trim();
        if (request.isBlank()) request = "Привет!";
        BuddyAI.handleChat(event.getPlayer(), request);
    }
}
