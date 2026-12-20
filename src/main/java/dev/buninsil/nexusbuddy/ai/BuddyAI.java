package dev.buninsil.nexusbuddy.ai;

import java.io.IOException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.NoRouteToHostException;
import javax.net.ssl.SSLException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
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
    private static final Pattern API_KEY = Pattern.compile("(?i)(sk-or-v1-[A-Za-z0-9_-]+|sk-[A-Za-z0-9_-]{16,})");
    private static final Pattern BEARER = Pattern.compile("(?i)Bearer\\s+[^\\s\\\"]+");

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
        if (lower.contains("отдай") || lower.contains("передай мне") || lower.contains("инвентарь")
                || lower.contains("что у тебя")) {
            int delivered = buddy.deliverItems(player);
            player.sendSystemMessage(Component.literal("§b[Нексус] §fПередал " + delivered
                    + " предметов. Если инвентарь заполнен, остаток оставил у себя."));
            return;
        }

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
                .thenAccept(answer -> {
                    if (player.getServer() != null) {
                        player.getServer().execute(() -> {
                            if (player.isAlive()) player.sendSystemMessage(Component.literal("§b[Нексус] §f" + answer));
                        });
                    }
                })
                .exceptionally(error -> {
                    BuddyLog.error("Asynchronous AI request failed", error);
                    if (player.getServer() != null) {
                        player.getServer().execute(() -> {
                            if (player.isAlive()) player.sendSystemMessage(Component.literal(
                                    "§c[Нексус] Не удалось связаться с ИИ: " + safe(error.getMessage())));
                        });
                    }
                    return null;
                });
    }

    private static String callProvider(String userMessage) {
        Properties config = loadConfig();
        String endpoint = config.getProperty("endpoint", "").trim();
        String apiKey = config.getProperty("api_key", "").trim();
        String model = config.getProperty("model", "").trim();
        if (endpoint.isEmpty() || apiKey.isEmpty() || model.isEmpty()) {
            BuddyLog.warn("AI provider configuration is incomplete (endpoint/model/API key missing)");
            return "Я пока без подключённого мозга. Открой config/nexusbuddy.properties и укажи endpoint, model и api_key. "
                    + "Ключ хранится только у тебя локально.";
        }

        final URI uri;
        try {
            uri = URI.create(endpoint);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return "Небезопасный адрес API: endpoint должен начинаться с https://.";
            }
        } catch (IllegalArgumentException invalidUri) {
            BuddyLog.error("Invalid AI provider endpoint URI", invalidUri);
            return "Неверный endpoint в config/nexusbuddy.properties. Проверь адрес API.";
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

        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(45))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .header("HTTP-Referer", "https://github.com/BuninSil/minecraft")
                .header("X-Title", "Nexus Buddy")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            BuddyLog.info("AI provider returned HTTP " + status + " for model " + model);
            if (status < 200 || status >= 300) {
                String detail = extractProviderError(response.body());
                String safeDetail = redactSecrets(detail);
                BuddyLog.warn("AI provider HTTP " + status + " response: " + truncate(safeDetail, 700));
                return explainHttpError(status, safeDetail);
            }

            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
            JsonArray choices = json.has("choices") && json.get("choices").isJsonArray()
                    ? json.getAsJsonArray("choices") : null;
            if (choices == null || choices.isEmpty()) {
                String detail = extractProviderError(response.body());
                BuddyLog.warn("AI provider returned HTTP 200 without choices: " + truncate(redactSecrets(detail), 500));
                return "OpenRouter ответил без текста (пустой список choices). Попробуй другую модель.";
            }
            JsonObject choice = choices.get(0).getAsJsonObject();
            JsonObject responseMessage = choice.has("message") && choice.get("message").isJsonObject()
                    ? choice.getAsJsonObject("message") : null;
            if (responseMessage == null || !responseMessage.has("content")
                    || responseMessage.get("content").isJsonNull()) {
                BuddyLog.warn("AI provider returned a choice without message content");
                return "Модель вернула пустой ответ. Попробуй повторить запрос или выбрать другую модель.";
            }
            JsonElement content = responseMessage.get("content");
            String answer = content.isJsonPrimitive() ? content.getAsString() : content.toString();
            if (answer.isBlank()) return "Модель вернула пустой ответ. Попробуй ещё раз.";
            return answer;
        } catch (InterruptedException e) {
            BuddyLog.warn("AI provider request interrupted");
            Thread.currentThread().interrupt();
            return "Запрос прерван.";
        } catch (IOException e) {
            String diagnosis = diagnoseNetworkError(e);
            BuddyLog.error("Network error while contacting AI provider: " + diagnosis, e);
            writeNetworkDiagnostic(uri, model, e, diagnosis);
            return "Не удалось подключиться к API (" + diagnosis
                    + "). Подробности: config/nexusbuddy-errors.log";
        } catch (Exception e) {
            BuddyLog.error("AI provider response could not be processed", e);
            return "Не удалось разобрать ответ API: " + safe(e.getMessage());
        }
    }


    private static String diagnoseNetworkError(IOException error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        if (root instanceof UnknownHostException) return "DNS не смог найти сервер: " + safe(root.getMessage());
        if (root instanceof ConnectException) return "соединение отклонено: " + safe(root.getMessage());
        if (root instanceof SocketTimeoutException || root instanceof java.net.http.HttpTimeoutException)
            return "истекло время ожидания ответа";
        if (root instanceof NoRouteToHostException) return "нет маршрута до сервера: " + safe(root.getMessage());
        if (root instanceof SSLException) return "ошибка TLS/сертификата: " + safe(root.getMessage());
        return root.getClass().getSimpleName() + ": " + safe(root.getMessage());
    }

    private static void writeNetworkDiagnostic(URI uri, String model, IOException error, String diagnosis) {
        Path path = FMLPaths.CONFIGDIR.get().resolve("nexusbuddy-errors.log");
        StringBuilder report = new StringBuilder();
        report.append("[").append(java.time.LocalDateTime.now()).append("] API connection failure\\n")
                .append("Host: ").append(uri.getHost() == null ? "(unknown)" : uri.getHost()).append("\\n")
                .append("Model: ").append(redactSecrets(model)).append("\\n")
                .append("Diagnosis: ").append(redactSecrets(diagnosis)).append("\\n");
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 8) {
            report.append("Cause ").append(depth).append(": ")
                    .append(current.getClass().getName()).append(": ")
                    .append(redactSecrets(current.getMessage())).append("\\n");
            current = current.getCause();
        }
        report.append("\\n");
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, report.toString(), StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException logError) {
            BuddyLog.error("Could not write dedicated API diagnostic file", logError);
        }
    }

    private static String explainHttpError(int status, String detail) {
        String suffix = detail == null || detail.isBlank() ? "" : " Подробности: " + truncate(detail, 350);
        return switch (status) {
            case 400 -> "OpenRouter отклонил запрос (HTTP 400). Проверь выбранную модель и формат запроса." + suffix;
            case 401 -> "OpenRouter не принял API-ключ (HTTP 401). Создай новый активный ключ и замени api_key в конфиге." + suffix;
            case 402 -> "У OpenRouter недостаточно кредитов или бесплатная модель сейчас недоступна (HTTP 402)." + suffix;
            case 403 -> "OpenRouter запретил запрос (HTTP 403). Проверь ограничения ключа и доступ к модели." + suffix;
            case 404 -> "OpenRouter не нашёл endpoint или модель (HTTP 404). Проверь endpoint и model." + suffix;
            case 429 -> "Лимит запросов OpenRouter исчерпан (HTTP 429). Подожди сброса лимита или попробуй позже." + suffix;
            case 500, 502, 503, 504 -> "Сбой на стороне OpenRouter или выбранного провайдера (HTTP " + status + "). Попробуй позже." + suffix;
            default -> "OpenRouter вернул HTTP " + status + "." + suffix;
        };
    }

    private static String extractProviderError(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) return "Пустое тело ответа";
        try {
            JsonObject json = JsonParser.parseString(responseBody).getAsJsonObject();
            if (json.has("error")) {
                JsonElement error = json.get("error");
                if (error.isJsonObject()) {
                    JsonObject object = error.getAsJsonObject();
                    if (object.has("message") && !object.get("message").isJsonNull())
                        return object.get("message").getAsString();
                    return object.toString();
                }
                return error.getAsString();
            }
            return truncate(responseBody, 700);
        } catch (Exception ignored) {
            return truncate(responseBody, 700);
        }
    }

    private static String redactSecrets(String value) {
        if (value == null) return "";
        return BEARER.matcher(API_KEY.matcher(value).replaceAll("[REDACTED_API_KEY]"))
                .replaceAll("Bearer [REDACTED]");
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max) + "...";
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
        }
        return properties;
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) return "причина не указана (проверь errors.log)";
        return truncate(redactSecrets(value), 180);
    }
}
