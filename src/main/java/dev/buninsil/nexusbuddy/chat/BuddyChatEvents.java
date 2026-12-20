package dev.buninsil.nexusbuddy.chat;

import dev.buninsil.nexusbuddy.BuddyLog;
import dev.buninsil.nexusbuddy.NexusBuddy;
import dev.buninsil.nexusbuddy.ai.BuddyAI;
import dev.buninsil.nexusbuddy.config.NexusConfig;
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

        BuddyLog.info("Chat trigger from " + event.getPlayer().getGameProfile().getName() + ": " + message);
        String request = message.replaceFirst("(?i)^@?(нексус|nexus)[,: ]*", "").trim();
        if (request.isBlank()) request = "Привет!";
        try {
            NexusConfig cfg = NexusConfig.load();
            if (!cfg.legacyMobEnabled()) {
                // New architecture: real second client is controlled via local bridge/UI.
                // Do not spawn the old server-side mob.
                event.getPlayer().sendSystemMessage(Component.literal(
                        "§b[Нексус] §fРежим legacy-моба отключён. Запусти второй клиент Nexus Buddy и управляй им через http://127.0.0.1:"
                                + cfg.bridgePort() + "/ui или через панель лаунчера."));
                return;
            }
            BuddyAI.handleChat(event.getPlayer(), request);
        } catch (Exception exception) {
            BuddyLog.error("Unhandled exception while processing chat command", exception);
            event.getPlayer().sendSystemMessage(Component.literal("§c[Нексус] Ошибка обработки команды. Подробности в config/nexusbuddy-errors.log"));
        }
    }
}
