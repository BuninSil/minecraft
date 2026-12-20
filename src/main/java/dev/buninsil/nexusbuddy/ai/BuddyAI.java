package dev.buninsil.nexusbuddy.ai;

import dev.buninsil.nexusbuddy.BuddyLog;
import dev.buninsil.nexusbuddy.config.NexusConfig;
import dev.buninsil.nexusbuddy.entity.BuddyEntity;
import dev.buninsil.nexusbuddy.entity.ModEntities;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.concurrent.CompletableFuture;

public final class BuddyAI {
    private BuddyAI() {}

    public static void handleChat(ServerPlayer player, String message) {
        BuddyLog.info("Handling request from " + player.getGameProfile().getName() + ": " + message);
        NexusConfig config = NexusConfig.load();
        if (!config.legacyMobEnabled()) {
            player.sendSystemMessage(Component.literal("§b[Нексус] §fLegacy-моб отключён. Используй второй клиент и панель http://127.0.0.1:" + config.bridgePort() + "/ui."));
            return;
        }
        ServerLevel level = player.serverLevel();
        BuddyEntity buddy = level.getEntitiesOfClass(BuddyEntity.class, player.getBoundingBox().inflate(96.0D),
                b -> player.getUUID().equals(b.getOwnerId())).stream().findFirst().orElse(null);
        if (buddy == null) {
            buddy = ModEntities.BUDDY.get().create(level);
            if (buddy == null) {
                player.sendSystemMessage(Component.literal("§c[Нексус] Не получилось создать legacy-моба."));
                return;
            }
            buddy.moveTo(player.getX() + 1.0D, player.getY(), player.getZ() + 1.0D, player.getYRot(), 0.0F);
            buddy.setOwner(player);
            level.addFreshEntity(buddy);
            player.sendSystemMessage(Component.literal("§b[Нексус] §fLegacy-моб создан (экспериментальный режим)."));
        }
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("следуй") || lower.contains("иди за мной") || lower.contains("ко мне")) { buddy.stopTask(); player.sendSystemMessage(Component.literal("§b[Нексус] §fИду за тобой.")); return; }
        if (lower.contains("стой") || lower.contains("останься") || lower.contains("жди здесь")) { buddy.setFollowing(false); buddy.getNavigation().stop(); player.sendSystemMessage(Component.literal("§b[Нексус] §fОстаюсь здесь.")); return; }
        if (lower.contains("статус") || lower.contains("что делаешь")) { player.sendSystemMessage(Component.literal("§b[Нексус] §fСейчас: " + buddy.getTask())); return; }
        ask(player, message);
    }

    public static void ask(ServerPlayer player, String message) {
        player.sendSystemMessage(Component.literal("§b[Нексус] §7Думаю..."));
        CompletableFuture.supplyAsync(() -> {
            try {
                NexusConfig config = NexusConfig.load();
                AiProvider provider = new AiProvider(config);
                String system = "Ты Нексус, игровой помощник в Minecraft. Отвечай кратко и по делу по-русски. "
                        + "Не утверждай, что выполнил действие в мире, если это не подтверждено отдельной игровой системой. "
                        + "Для реального управления вторым клиентом используется отдельный client bridge/панель.";
                return provider.complete(system, message);
            } catch (Exception e) {
                BuddyLog.error("Legacy AI chat failed", e);
                return "Не удалось связаться с ИИ: " + AiProvider.safe(e.getMessage());
            }
        }).thenAccept(answer -> {
            if (player.getServer() != null) {
                player.getServer().execute(() -> {
                    if (player.isAlive()) player.sendSystemMessage(Component.literal("§b[Нексус] §f" + answer));
                });
            }
        });
    }
}
