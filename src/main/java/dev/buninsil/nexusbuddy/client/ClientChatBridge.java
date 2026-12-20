package dev.buninsil.nexusbuddy.client;

import dev.buninsil.nexusbuddy.BuddyLog;
import dev.buninsil.nexusbuddy.NexusBuddy;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;

@EventBusSubscriber(modid = NexusBuddy.MOD_ID, value = Dist.CLIENT)
public final class ClientChatBridge {
    private static long lastHandledMs = 0L;
    private static String lastHandled = "";

    private ClientChatBridge() {}

    @SubscribeEvent
    public static void onChat(ClientChatReceivedEvent event) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;
            String raw = event.getMessage() == null ? "" : event.getMessage().getString();
            if (raw == null) return;
            String msg = raw.trim();
            if (msg.isEmpty()) return;
            // avoid loops from our own status messages
            if (msg.startsWith("[NexusBuddy]") || msg.startsWith("[Нексус]")) return;

            String lower = msg.toLowerCase(java.util.Locale.ROOT);
            int idx = lower.indexOf("нексус");
            if (idx < 0) idx = lower.indexOf("nexus");
            if (idx < 0) return;

            // extract command after name
            String after = msg.substring(idx);
            after = after.replaceFirst("(?i)^(нексус|nexus)[: ,.!-]*", "").trim();
            if (after.isBlank()) after = "status";

            String key = after + "|" + (System.currentTimeMillis() / 2000);
            if (key.equals(lastHandled) && System.currentTimeMillis() - lastHandledMs < 3000) return;
            lastHandled = key;
            lastHandledMs = System.currentTimeMillis();

            if (after.equalsIgnoreCase("stop") || after.equalsIgnoreCase("стоп")) {
                ClientAgent.stop();
                BuddyLog.info("Chat command: stop");
                if (mc.player != null) mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal("[NexusBuddy] Останавливаю задачу."), false);
                return;
            }
            if (after.equalsIgnoreCase("status") || after.equalsIgnoreCase("статус")) {
                if (mc.player != null) mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal("[NexusBuddy] running=" + ClientAgent.isRunning() + " task=" + ClientAgent.currentTask()), false);
                return;
            }

            boolean started = ClientAgent.start(after);
            String reply = started ? "[NexusBuddy] Принял задачу: " + after : "[NexusBuddy] Уже выполняю задачу. Напиши 'Нексус стоп' или дождись завершения.";
            BuddyLog.info("Chat command task start=" + started + " text=" + after);
            if (mc.player != null) mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal(reply), false);
        } catch (Throwable t) {
            BuddyLog.error("Client chat bridge error", t);
        }
    }
}
