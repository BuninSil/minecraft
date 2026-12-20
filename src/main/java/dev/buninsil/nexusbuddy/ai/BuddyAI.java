package dev.buninsil.nexusbuddy.ai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import dev.buninsil.nexusbuddy.BuddyLog;
import dev.buninsil.nexusbuddy.entity.BuddyEntity;
import dev.buninsil.nexusbuddy.entity.ModEntities;
import net.neoforged.fml.loading.FMLPaths;

public final class BuddyAI {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(12)).build();

    private BuddyAI() {}

    public static void handleChat(ServerPlayer player, String message) {
        BuddyLog.info("Handling request from " + player.getGameProfile().getName() + ": " + message);
        ServerLevel level = player.serverLevel();
        BuddyEntity buddy = level.getEntitiesOfClass(BuddyEntity.class, player.getBoundingBox().inflate(96.0D),
                b -> player.getUUID().equals(b.getOwnerId())).stream().findFirst().orElse(null);
        if (buddy == null) {
            buddy = ModEntities.BUDDY.get().create(level);
            if (buddy == null) {
                player.sendSystemMessage(Component.literal("§c[Нексус] Не получилось появиться в мире."));
                return;
            }
            buddy.moveTo(player.getX() + 1.0D, player.getY(), player.getZ() + 1.0D, player.getYRot(), 0.0F);
            buddy.setOwner(player);
            level.addFreshEntity(buddy);
            BuddyLog.info("Spawned buddy for " + player.getGameProfile().getName() + " at " + buddy.blockPosition());
            player.sendSystemMessage(Component.literal("§b[Нексус] §fЯ здесь. Можешь просто написать «Нексус, ...»."));
        }

        String lower = message.toLowerCase(java.util.Locale.ROOT);
        if ((lower.contains("собери") || lower.contains("добудь") || lower.contains("принеси")
                || lower.contains("найди") || lower.contains("наруби"))
                && (lower.contains("дерев") || lower.contains("бревн") || lower.contains("древесин") || lower.contains("ствол"))) {
            buddy.startWoodTask();
            BuddyLog.info("Wood gathering task started for " + player.getGameProfile().getName());
            player.sendSystemMessage(Component.literal("§b[Нексус] §fПонял. Ищу деревья поблизости, нарублю и принесу тебе."));
            return;
        }
        if (lower.contains("следуй") || lower.contains("иди за мной") || lower.contains("ко мне")) {
            buddy.stopTask();
            player.sendSystemMessage(Component.literal("§b[Нексус] §fИду за тобой."));
            return;
        }
        if (lower.contains("стой") || lower.contains("останься") || lower.contains("жди здесь")) {
            buddy.setFollowing(false);
            buddy.getNavigation().stop();
            player.sendSystemMessage(Component.literal("§b[Нексус] §fОстаюсь здесь."));
            return;
        }
        if (lower.contains("статус") || lower.contains("что делаешь")) {
            player.sendSystemMessage(Component.literal("§b[Нексус] §fСейчас: " + buddy.getTask()
                    + (buddy.isFollowing() ? ", следую за тобой." : ", жду здесь.")));
            return;
        }
        ask(player, message);
    }

    public static void ask(ServerPlayer player, String message) {
        BuddyLog.info("Sending AI request; endpoint/model configured values will be checked (API key is never logged)");
        player.sendSystemMessage(Component.literal("§b[Нексус]§7 Думаю..."));
        CompletableFuture.supplyAsync(() -> callProvider(message))
                .thenAccept(answer -> player.getServer().execute(() ->
                        player.sendSystemMessage(Component.literal("§b[Нексус] §f" + answer))))
                .exceptionally(error -> {
                    BuddyLog.error("Asynchronous AI request failed", error);
                    player.getServer().execute(() -> player.sendSystemMessage(Component.literal(
                            "§c[Нексус] Не удалось связаться с ИИ: " + safe(error.getMessage()))));
                    return null;
                });
    }

    private static String callProvider(String userMessage) {
        Properties config = loadConfig();
        String endpoint = config.getProperty("endpoint", "").trim();
        String apiKey = config.getProperty("api_key", "").trim();
        String model = config.getProperty("model", "").trim();
        if (endpoint.isEmpty() || apiKey.isEmpty() || model.isEmpty()) {\n            BuddyLog.warn("AI provider configuration is incomplete (endpoint/model/API key missing)");
            return "Я пока без подключённого мозга. Открой config/nexusbuddy.properties и укажи endpoint, model и api_key. "
                    + "Ключ хранится только у тебя локально.";
        }

        JsonObject body = new JsonObject();
        body.addProperty("model", model);
        JsonArray messages = new JsonArray();
        JsonObject system = new JsonObject();
        system.addProperty("role", "system");
        system.addProperty("content", "Ты Нексус, дружелюбный напарник игрока в Minecraft. "
                + "Отвечай по-русски, коротко и естественно. Не утверждай, что выполнил игровые действия: "
                + "сейчас ты можешь общаться, но не управляешь блоками или инвентарём. "
                + "Помогай планировать добычу, крафт и строительство в модовой сборке Create.");
        messages.add(system);
        JsonObject user = new JsonObject();
        user.addProperty("role", "user");
        user.addProperty("content", userMessage);
        messages.add(user);
        body.add("messages", messages);

        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(35))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            BuddyLog.info("AI provider returned HTTP " + response.statusCode());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {\n                BuddyLog.warn("AI provider HTTP error: " + response.statusCode() + "; response body omitted from log");
                return "API вернул HTTP " + response.statusCode() + ". Проверь endpoint, модель и лимиты ключа.";
            }
            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
            return json.getAsJsonArray("choices").get(0).getAsJsonObject()
                    .getAsJsonObject("message").get("content").getAsString();
        } catch (InterruptedException e) {\n            BuddyLog.warn("AI provider request interrupted");
            Thread.currentThread().interrupt();
            return "Запрос прерван.";
        } catch (Exception e) {
            BuddyLog.error("AI provider request failed", e);
            return "Ошибка API: " + safe(e.getMessage());
        }
    }

    private static Properties loadConfig() {
        Path path = FMLPaths.CONFIGDIR.get().resolve("nexusbuddy.properties");
        Properties properties = new Properties();
        try {
            if (Files.notExists(path)) {
                Files.createDirectories(path.getParent());
                properties.setProperty("endpoint", "https://openrouter.ai/api/v1/chat/completions");
                properties.setProperty("model", "openrouter/free");
                properties.setProperty("api_key", "");
                properties.setProperty("# hint", "Use an OpenAI-compatible provider. Never share your API key.");
                try (var writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                    properties.store(writer, "Nexus Buddy AI provider settings");
                }
            }
            try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        } catch (IOException error) {
            BuddyLog.error("Could not read or create AI configuration at " + path, error);
            // The caller gets the local setup hint instead of crashing the server.
        }
        return properties;
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) return "неизвестная ошибка";
        return value.length() > 180 ? value.substring(0, 180) : value;
    }
}
