package dev.buninsil.nexusbuddy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.buninsil.nexusbuddy.BuddyLog;
import dev.buninsil.nexusbuddy.ai.AiProvider;
import dev.buninsil.nexusbuddy.config.NexusConfig;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class ClientAgent {
    private static final String LOCAL = "http://127.0.0.1:18765";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "NexusBuddy-Agent");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final AtomicBoolean STOP_REQUESTED = new AtomicBoolean(false);
    private static final AtomicReference<String> TASK = new AtomicReference<>("");
    private static final AtomicReference<String> LAST_REPLY = new AtomicReference<>("");
    private static final AtomicReference<String> LAST_ERROR = new AtomicReference<>("");
    private static final Deque<String> MEMORY = new ArrayDeque<>();

    private ClientAgent() {}

    public static boolean start(String task) {
        if (task == null || task.isBlank() || !RUNNING.compareAndSet(false, true)) return false;
        STOP_REQUESTED.set(false);
        TASK.set(task.trim());
        LAST_ERROR.set("");
        LAST_REPLY.set("Задача принята: " + task.trim());
        WORKER.submit(() -> run(task.trim()));
        return true;
    }

    public static void stop() {
        STOP_REQUESTED.set(true);
        RUNNING.set(false);
        TASK.set("");
        postLocal("/action", "{\"type\":\"stop\"}");
    }

    public static boolean isRunning() { return RUNNING.get(); }
    public static String currentTask() { return TASK.get(); }
    public static String lastReply() { return LAST_REPLY.get(); }
    public static String lastError() { return LAST_ERROR.get(); }

    public static JsonObject status() {
        JsonObject o = new JsonObject();
        o.addProperty("running", RUNNING.get());
        o.addProperty("stopRequested", STOP_REQUESTED.get());
        o.addProperty("task", TASK.get());
        o.addProperty("lastReply", LAST_REPLY.get());
        o.addProperty("lastError", LAST_ERROR.get());
        return o;
    }

    private static void run(String task) {
        try {
            NexusConfig config = NexusConfig.load();
            AiProvider provider = new AiProvider(config);
            String token = config.pairingToken();
            StringBuilder history = new StringBuilder();
            history.append("Задача пользователя: ").append(task).append('\n');
            synchronized (MEMORY) {
                for (String m : MEMORY) history.append("Память: ").append(m).append('\n');
            }
            int maxSteps = Math.max(10, Math.min(config.maxSteps(), 300));
            for (int step = 0; step < maxSteps && RUNNING.get() && !STOP_REQUESTED.get(); step++) {
                String state = getState(token);
                JsonObject decision = ask(provider, config, task, state, history.toString(), step);
                String say = optString(decision, "say");
                if (!say.isBlank()) {
                    LAST_REPLY.set(say);
                    BuddyLog.info("Agent[" + (step + 1) + "]: " + AiProvider.safe(say));
                    if (config.allowChat()) maybeSayInGame(token, say);
                }
                if (decision.has("memory") && decision.get("memory").isJsonPrimitive()) {
                    remember(decision.get("memory").getAsString());
                }
                boolean done = decision.has("done") && decision.get("done").getAsBoolean();
                if (done) {
                    remember("Завершено: " + task + " | " + say);
                    return;
                }
                JsonObject action = decision.has("action") && decision.get("action").isJsonObject()
                        ? decision.getAsJsonObject("action") : null;
                if (action == null || !action.has("type")) {
                    history.append("Ошибка: ответ без action/done. Нужно вернуть JSON.\n");
                    continue;
                }
                String actionType = optString(action, "type");
                if (!isAllowed(config, actionType)) {
                    history.append("Действие запрещено настройками: ").append(actionType).append('\n');
                    LAST_ERROR.set("Действие запрещено: " + actionType);
                    continue;
                }
                String actionResult = postLocal("/action", action.toString(), token);
                history.append("Шаг ").append(step + 1).append(" действие ").append(action).append('\n');
                history.append("Результат: ").append(AiProvider.safe(actionResult)).append('\n');
                if (history.length() > 12000) {
                    history.delete(0, history.length() - 9000);
                    history.insert(0, "(история сокращена)\n");
                }
                Thread.sleep(700);
            }
            if (!STOP_REQUESTED.get()) LAST_ERROR.set("Достигнут лимит шагов без подтверждённого завершения");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LAST_ERROR.set(AiProvider.safe(e.getMessage()));
            BuddyLog.error("Client agent failed: " + AiProvider.safe(e.getMessage()), e);
        } finally {
            RUNNING.set(false);
            STOP_REQUESTED.set(false);
            postLocal("/action", "{\"type\":\"stop\"}", NexusConfig.load().pairingToken());
        }
    }

    private static JsonObject ask(AiProvider provider, NexusConfig config, String task, String state,
                                  String history, int step) throws IOException, InterruptedException {
        String system = "Ты управляешь ВТОРЫМ реальным игроком Minecraft Java 1.21.1 (NeoForge). "
                + "Ты не серверный NPC и не админ. Ты действуешь только через игровые действия клиента. "
                + "Отвечай ТОЛЬКО одним JSON объектом без Markdown. "
                + "Формат: {\"done\":false,\"say\":\"кратко\",\"memory\":\"опционально\",\"action\":{...}}. "
                + "Когда задача реально подтверждена состоянием, верни {\"done\":true,\"say\":\"что сделано и как проверено\"}. "
                + "НЕ выдумывай рецепты/ID/координаты/результаты. Используй только данные из state, registry, recipes, inventory. "
                + "Если нужен рецепт/ID — сначала запроси action type=recipes или type=registry_query или type=find_blocks. "
                + "Доступные actions: move(forward,strafe,jump,sprint,sneak,ticks), stop, look(yaw,pitch), "
                + "attack(ticks), use(ticks), select_hotbar(slot), mine_block(x,y,z), place_block(x,y,z,face), "
                + "open_inventory, close_container, inventory_click(slot,button,click), drop(all), equip(item), "
                + "craft(item|recipe,count), find_blocks(block,radius,max), find_entities(type,radius,max), "
                + "registry_query(text,kind,limit), recipes(item,limit), navigate_to(x,y,z), follow_player(name), stay, "
                + "say(text), status. "
                + "Для движения по земле предпочитай navigate_to/follow_player вместо слепого move. "
                + "Для добычи дерева: find_blocks block=log, затем mine_block по найденной координате. "
                + "Для крафта: проверь recipes и inventory, открой инвентарь при 2x2, для 3x3 нужна открытая верстак-меню. "
                + "TFMG/модовые машины могут требовать GUI/контейнер и не поддерживать ванильный craft; в таком случае объясни ограничение по факту. "
                + "Никогда не используй команды ОС, не меняй файлы, не обходи авторизацию. "
                + "Делай один короткий шаг за раз. Если действие не дало прогресс 2-3 раза, измени план. "
                + "Не повторяй одинаковое действие бесконечно. Если опасно/невозможно/нет данных, скажи честно и done=true.";
        String user = "ЗАДАЧА:\n" + task
                + "\n\nШАГ: " + (step + 1)
                + "\n\nИСТОРИЯ/ПАМЯТЬ (сокращённо):\n" + history
                + "\n\nТЕКУЩЕЕ СОСТОЯНИЕ JSON:\n" + state
                + "\n\nВерни только JSON.";
        String raw = provider.complete(system, user);
        String json = AiProvider.extractJsonObject(raw);
        if (json.isBlank()) throw new IOException("AI returned non-JSON: " + AiProvider.safe(raw));
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static boolean isAllowed(NexusConfig config, String type) {
        if (type == null) return false;
        return switch (type) {
            case "mine_block", "attack" -> config.allowMining();
            case "place_block", "use" -> config.allowBuilding() || config.allowContainers();
            case "inventory_click", "drop", "equip", "open_inventory", "close_container", "select_hotbar" -> config.allowContainers() || config.allowMining() || config.allowBuilding() || config.allowCrafting();
            case "craft" -> config.allowCrafting();
            case "say" -> config.allowChat();
            default -> true;
        };
    }

    private static void maybeSayInGame(String token, String text) {
        String msg = text.replaceAll("[\r\n]+", " ").trim();
        if (msg.isEmpty()) return;
        if (msg.length() > 180) msg = msg.substring(0, 180) + "...";
        JsonObject action = new JsonObject();
        action.addProperty("type", "say");
        action.addProperty("text", msg);
        postLocal("/action", action.toString(), token);
    }

    private static void remember(String text) {
        if (text == null || text.isBlank()) return;
        synchronized (MEMORY) {
            MEMORY.addLast(text.trim());
            while (MEMORY.size() > 12) MEMORY.removeFirst();
        }
    }

    private static String getState(String token) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(LOCAL + "/state"))
                .timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + token)
                .GET().build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) throw new IOException("Cannot read state: HTTP " + resp.statusCode() + " " + AiProvider.safe(resp.body()));
        return resp.body();
    }

    private static String postLocal(String path, String body) { return postLocal(path, body, NexusConfig.load().pairingToken()); }

    private static String postLocal(String path, String body, String token) {
        if (token == null || token.isBlank()) return "{\"error\":\"missing token\"}";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(LOCAL + path))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return resp.body();
        } catch (Exception e) {
            return "{\"error\":\"" + AiProvider.safe(e.getMessage()) + "\"}";
        }
    }

    private static String optString(JsonObject o, String key) {
        try { return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : ""; }
        catch (RuntimeException e) { return ""; }
    }
}