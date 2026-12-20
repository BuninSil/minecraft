package dev.buninsil.nexusbuddy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.buninsil.nexusbuddy.BuddyLog;
import net.neoforged.fml.loading.FMLPaths;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ClientAgent {
    private static final String LOCAL = "http://127.0.0.1:18765";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "NexusBuddy-Agent");
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile String currentTask = "";

    private ClientAgent() {}

    public static boolean start(String task) {
        if (task == null || task.isBlank() || !RUNNING.compareAndSet(false, true)) return false;
        currentTask = task.trim();
        WORKER.submit(() -> runTask(currentTask));
        return true;
    }

    public static void stop() {
        RUNNING.set(false);
        currentTask = "";
        postLocal("/action", "{\"type\":\"stop\"}");
    }

    public static boolean isRunning() { return RUNNING.get(); }

    private static void runTask(String task) {
        try {
            Properties config = loadConfig();
            String endpoint = config.getProperty("endpoint", "https://openrouter.ai/api/v1/chat/completions").trim();
            String model = config.getProperty("model", "openrouter/free").trim();
            String apiKey = config.getProperty("api_key", "").trim();
            if (apiKey.isEmpty()) {
                BuddyLog.warn("Autonomous agent cannot start: API key is missing in config/nexusbuddy.properties");
                return;
            }
            String token = loadPairingToken();
            if (token.isEmpty()) throw new IOException("Client bridge pairing token is missing");
            URI api = URI.create(endpoint);
            if (!"https".equalsIgnoreCase(api.getScheme())) throw new IOException("AI endpoint must use HTTPS");

            StringBuilder history = new StringBuilder();
            history.append("Задача игрока: ").append(task);
            for (int step = 0; step < 80 && RUNNING.get(); step++) {
                String state = getState(token);
                JsonObject decision = askModel(api, apiKey, model, task, state, history.toString());
                String thought = decision.has("say") ? decision.get("say").getAsString() : "";
                if (!thought.isBlank()) BuddyLog.info("Agent step " + (step + 1) + ": " + safe(thought));
                if (decision.has("done") && decision.get("done").getAsBoolean()) {
                    BuddyLog.info("Agent completed task: " + safe(task));
                    break;
                }
                JsonObject action = decision.has("action") && decision.get("action").isJsonObject()
                        ? decision.getAsJsonObject("action") : null;
                if (action == null || !action.has("type")) {
                    history.append("\nПоследний ответ не содержал допустимого действия. Верни JSON с action.type или done=true.");
                    continue;
                }
                postLocal("/action", action.toString(), token);
                history.append("\nВыполнено действие: ").append(action);
                Thread.sleep(900);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception error) {
            BuddyLog.error("Autonomous client agent failed: " + safe(error.getMessage()), error);
        } finally {
            RUNNING.set(false);
            currentTask = "";
            postLocal("/action", "{\"type\":\"stop\"}");
        }
    }

    private static JsonObject askModel(URI endpoint, String key, String model, String task,
                                       String state, String history) throws IOException, InterruptedException {
        JsonObject requestBody = new JsonObject();
        requestBody.addProperty("model", model);
        requestBody.addProperty("temperature", 0.15);
        JsonArray messages = new JsonArray();
        JsonObject system = new JsonObject();
        system.addProperty("role", "system");
        system.addProperty("content", """
                Ты управляешь настоящим игроком Minecraft Java 1.21.1 с NeoForge и модами Create.
                Верни ТОЛЬКО один JSON-объект без Markdown: {"done":false,"say":"краткое пояснение","action":{"type":"move","forward":1,"strafe":0,"jump":false,"sprint":false,"sneak":false,"ticks":8}}.
                Доступные действия: move(forward -1..1, strafe -1..1, jump, sprint, sneak, ticks 1..30), look(yaw,pitch),
                attack(ticks 1..20), use(ticks 1..20), hotbar(slot 0..8),
                inventory_click(slot,button 0|1,click pickup|quick_move|swap|throw|clone|pickup_all), stop.
                Состояние содержит координаты, инвентарь, блоки в радиусе 5 и существа в радиусе 8.
                Делай короткие действия, после каждого заново изучай состояние. Не заявляй о результате, пока он не подтверждён следующим состоянием.
                Не пытайся выполнять команды ОС, читать файлы, обходить авторизацию или ломать ограничения сервера.
                Если задача опасна, невозможна по видимому состоянию или требует неизвестных действий, объясни это в say и поставь done=true.
                Не повторяй одно и то же действие бесконечно. Если персонаж застрял, смени план.
                """);
        messages.add(system);
        JsonObject user = new JsonObject();
        user.addProperty("role", "user");
        user.addProperty("content", "ЗАДАЧА: " + task + "\nПРЕДЫДУЩИЙ КОНТЕКСТ: " + history
                + "\nТЕКУЩЕЕ СОСТОЯНИЕ JSON: " + state);
        messages.add(user);
        requestBody.add("messages", messages);
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(35))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + key)
                .header("HTTP-Referer", "https://github.com/BuninSil/minecraft")
                .header("X-Title", "Nexus Buddy")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IOException("AI provider HTTP " + response.statusCode() + ": " + redact(response.body()));
        JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
        JsonElement content = root.getAsJsonArray("choices").get(0).getAsJsonObject()
                .getAsJsonObject("message").get("content");
        if (content == null || content.isJsonNull()) throw new IOException("AI provider returned empty content");
        String raw = content.getAsString().trim();
        if (raw.startsWith("```")) raw = raw.replaceFirst("^\\`\\`\\`(?:json)?\\s*", "").replaceFirst("\\s*\\`\\`\\`$", "");
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) throw new IOException("AI did not return a JSON action");
        return JsonParser.parseString(raw.substring(start, end + 1)).getAsJsonObject();
    }

    private static String getState(String token) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(LOCAL + "/state"))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token).GET().build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IOException("Cannot read Minecraft state: HTTP " + response.statusCode());
        return response.body();
    }

    private static void postLocal(String path, String body) { postLocal(path, body, loadPairingToken()); }

    private static void postLocal(String path, String body, String token) {
        if (token == null || token.isEmpty()) return;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(LOCAL + path))
                    .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
            HTTP.send(request, HttpResponse.BodyHandlers.discarding());
        } catch (Exception error) {
            BuddyLog.warn("Could not send local agent action: " + safe(error.getMessage()));
        }
    }

    private static String loadPairingToken() {
        Path path = FMLPaths.CONFIGDIR.get().resolve("nexusbuddy-client.properties");
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { properties.load(reader); }
        catch (IOException ignored) { return ""; }
        return properties.getProperty("pairing_token", "").trim();
    }

    private static Properties loadConfig() throws IOException {
        Path path = FMLPaths.CONFIGDIR.get().resolve("nexusbuddy.properties");
        Properties properties = new Properties();
        if (Files.notExists(path)) {
            Files.createDirectories(path.getParent());
            properties.setProperty("endpoint", "https://openrouter.ai/api/v1/chat/completions");
            properties.setProperty("model", "openrouter/free");
            properties.setProperty("api_key", "");
            try (var writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                properties.store(writer, "Nexus Buddy AI provider settings. Keep your API key private.");
            }
        }
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { properties.load(reader); }
        return properties;
    }

    private static String redact(String value) {
        if (value == null) return "";
        return value.replaceAll("(?i)sk-or-v1-[A-Za-z0-9_-]+", "[REDACTED]")
                .replaceAll("(?i)Bearer\\s+[^\\s\\\"]+", "Bearer [REDACTED]");
    }

    private static String safe(String value) {
        return redact(value == null ? "" : value).replaceAll("[\\r\\n]+", " ");
    }
}
