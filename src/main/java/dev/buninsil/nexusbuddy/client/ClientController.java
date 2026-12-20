package dev.buninsil.nexusbuddy.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.buninsil.nexusbuddy.BuddyLog;
import dev.buninsil.nexusbuddy.NexusBuddy;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Properties;
import java.util.concurrent.ConcurrentLinkedQueue;

@EventBusSubscriber(modid = NexusBuddy.MOD_ID, value = Dist.CLIENT)
public final class ClientController {
    private static final int PORT = 18765;
    private static final ConcurrentLinkedQueue<Runnable> MAIN_THREAD = new ConcurrentLinkedQueue<>();
    private static volatile HttpServer server;
    private static volatile String pairingToken;
    private static int moveTicks;
    private static float forward;
    private static float strafe;
    private static boolean jumping;
    private static int attackTicks;
    private static int useTicks;
    private static boolean sprinting;
    private static boolean sneaking;

    private ClientController() {}

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        startServer();
        Minecraft minecraft = Minecraft.getInstance();
        Runnable task;
        while ((task = MAIN_THREAD.poll()) != null) {
            try { task.run(); } catch (Throwable error) { BuddyLog.error("Client bridge action failed", error); }
        }
        if (minecraft.player == null || minecraft.level == null) {
            releaseKeys(minecraft);
            return;
        }
        if (moveTicks > 0) {
            minecraft.options.keyUp.setDown(forward > 0);
            minecraft.options.keyDown.setDown(forward < 0);
            minecraft.options.keyRight.setDown(strafe > 0);
            minecraft.options.keyLeft.setDown(strafe < 0);
            minecraft.options.keyJump.setDown(jumping);
            minecraft.options.keySprint.setDown(sprinting);
            minecraft.options.keyShift.setDown(sneaking);
            moveTicks--;
        } else {
            minecraft.options.keyUp.setDown(false);
            minecraft.options.keyDown.setDown(false);
            minecraft.options.keyLeft.setDown(false);
            minecraft.options.keyRight.setDown(false);
            minecraft.options.keyJump.setDown(false);
            minecraft.options.keySprint.setDown(false);
            minecraft.options.keyShift.setDown(false);
        }
        minecraft.options.keyAttack.setDown(attackTicks > 0);
        minecraft.options.keyUse.setDown(useTicks > 0);
        if (attackTicks > 0) attackTicks--;
        if (useTicks > 0) useTicks--;
    }

    private static void releaseKeys(Minecraft minecraft) {
        minecraft.options.keyUp.setDown(false);
        minecraft.options.keyDown.setDown(false);
        minecraft.options.keyLeft.setDown(false);
        minecraft.options.keyRight.setDown(false);
        minecraft.options.keyJump.setDown(false);
        minecraft.options.keySprint.setDown(false);
        minecraft.options.keyShift.setDown(false);
        moveTicks = 0;
        forward = 0;
        strafe = 0;
        jumping = false;
        sprinting = false;
        sneaking = false;
        attackTicks = 0;
        useTicks = 0;
        minecraft.options.keyAttack.setDown(false);
        minecraft.options.keyUse.setDown(false);
    }

    private static synchronized void startServer() {
        if (server != null) return;
        try {
            pairingToken = loadOrCreateToken();
            HttpServer instance = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
            instance.createContext("/health", exchange -> respond(exchange, 200, "{\"ok\":true,\"service\":\"nexusbuddy-client\"}"));
            instance.createContext("/ui", exchange -> {
                if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) { respond(exchange, 405, "{\"error\":\"GET required\"}"); return; }
                respondHtml(exchange, 200, controlPanelHtml());
            });
            instance.createContext("/state", exchange -> {
                if (!authorized(exchange)) { respond(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
                // State is returned on the next client tick through a bounded synchronous handoff.
                waitForState(exchange);
            });
            instance.createContext("/task", exchange -> {
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) { respond(exchange, 405, "{\"error\":\"POST required\"}"); return; }
                if (!authorized(exchange)) { respond(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                try {
                    JsonObject json = JsonParser.parseString(body).getAsJsonObject();
                    String task = json.has("task") ? json.get("task").getAsString() : "";
                    if (task.isBlank()) { respond(exchange, 400, "{\"error\":\"task is required\"}"); return; }
                    boolean started = ClientAgent.start(task);
                    respond(exchange, started ? 202 : 409, started
                            ? "{\"accepted\":true,\"agent\":\"running\"}"
                            : "{\"accepted\":false,\"error\":\"agent is already running or task is empty\"}");
                } catch (RuntimeException badJson) {
                    respond(exchange, 400, "{\"error\":\"invalid json\"}");
                }
            });
            instance.createContext("/agent/status", exchange -> {
                if (!authorized(exchange)) { respond(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
                JsonObject status = new JsonObject();
                status.addProperty("running", ClientAgent.isRunning());
                respond(exchange, 200, status.toString());
            });
            instance.createContext("/agent/stop", exchange -> {
                if (!authorized(exchange)) { respond(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
                ClientAgent.stop();
                respond(exchange, 200, "{\"stopped\":true}");
            });
            instance.createContext("/action", exchange -> {
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) { respond(exchange, 405, "{\"error\":\"POST required\"}"); return; }
                if (!authorized(exchange)) { respond(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                JsonObject json;
                try { json = JsonParser.parseString(body).getAsJsonObject(); }
                catch (RuntimeException badJson) { respond(exchange, 400, "{\"error\":\"invalid json\"}"); return; }
                String type = json.has("type") ? json.get("type").getAsString() : "";
                if (!java.util.Set.of("move", "stop", "look", "attack", "use", "hotbar", "inventory_click", "drop").contains(type)) {
                    respond(exchange, 400, "{\"error\":\"supported actions: move, stop, look, attack, use, hotbar, inventory_click, drop\"}"); return;
                }
                MAIN_THREAD.add(() -> {
                    Minecraft mc = Minecraft.getInstance();
                    LocalPlayer player = mc.player;
                    if ("stop".equals(type)) {
                        releaseKeys(mc);
                    } else if (player != null) {
                        switch (type) {
                            case "move" -> {
                                forward = clamp(json.has("forward") ? json.get("forward").getAsFloat() : 0f);
                                strafe = clamp(json.has("strafe") ? json.get("strafe").getAsFloat() : 0f);
                                jumping = json.has("jump") && json.get("jump").getAsBoolean();
                                sprinting = json.has("sprint") && json.get("sprint").getAsBoolean();
                                sneaking = json.has("sneak") && json.get("sneak").getAsBoolean();
                                moveTicks = Math.max(1, Math.min(100, json.has("ticks") ? json.get("ticks").getAsInt() : 10));
                            }
                            case "look" -> {
                                float yaw = json.has("yaw") ? json.get("yaw").getAsFloat() : player.getYRot();
                                float pitch = json.has("pitch") ? json.get("pitch").getAsFloat() : player.getXRot();
                                player.setYRot(yaw);
                                player.setXRot(Math.max(-90f, Math.min(90f, pitch)));
                                player.setYHeadRot(yaw);
                            }
                            case "attack" -> attackTicks = Math.max(1, Math.min(40, json.has("ticks") ? json.get("ticks").getAsInt() : 1));
                            case "use" -> useTicks = Math.max(1, Math.min(40, json.has("ticks") ? json.get("ticks").getAsInt() : 1));
                            case "hotbar" -> {
                                int slot = json.has("slot") ? json.get("slot").getAsInt() : 0;
                                if (slot >= 0 && slot <= 8) player.getInventory().selected = slot;
                            }
                            case "inventory_click" -> {
                                int slot = json.has("slot") ? json.get("slot").getAsInt() : -1;
                                int button = json.has("button") ? json.get("button").getAsInt() : 0;
                                String click = json.has("click") ? json.get("click").getAsString() : "pickup";
                                ClickType clickType = switch (click.toLowerCase(java.util.Locale.ROOT)) {
                                    case "quick_move" -> ClickType.QUICK_MOVE;
                                    case "swap" -> ClickType.SWAP;
                                    case "throw" -> ClickType.THROW;
                                    case "clone" -> ClickType.CLONE;
                                    case "pickup_all" -> ClickType.PICKUP_ALL;
                                    default -> ClickType.PICKUP;
                                };
                                if (slot >= -1 && slot < player.containerMenu.slots.size() && button >= 0 && button <= 1) {
                                    mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, slot, button, clickType, player);
                                }
                            }
                            case "drop" -> {
                                boolean all = json.has("all") && json.get("all").getAsBoolean();
                                if (player.containerMenu == player.inventoryMenu) {
                                    mc.gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId, player.getInventory().selected + 36, all ? 1 : 0, ClickType.THROW, player);
                                }
                            }
                        }
                    }
                });
                respond(exchange, 202, "{\"accepted\":true}");
            });
            instance.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "NexusBuddy-LocalBridge");
                thread.setDaemon(true);
                return thread;
            }));
            instance.start();
            server = instance;
            BuddyLog.info("Nexus Buddy client bridge listening on 127.0.0.1:" + PORT);
        } catch (IOException error) {
            BuddyLog.error("Could not start Nexus Buddy client bridge", error);
        }
    }

    private static void waitForState(HttpExchange exchange) {
        // Client tick owns all Minecraft state access. The handler waits only briefly for its snapshot.
        final String[] result = new String[1];
        final Object lock = new Object();
        MAIN_THREAD.add(() -> {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer player = mc.player;
            if (player == null || mc.level == null) {
                result[0] = "{\"error\":\"not in a world\"}";
            } else {
                JsonObject state = new JsonObject();
                state.addProperty("dimension", mc.level.dimension().location().toString());
                state.addProperty("x", player.getX());
                state.addProperty("y", player.getY());
                state.addProperty("z", player.getZ());
                state.addProperty("health", player.getHealth());
                state.addProperty("food", player.getFoodData().getFoodLevel());
                state.addProperty("onGround", player.onGround());
                state.addProperty("yaw", player.getYRot());
                state.addProperty("pitch", player.getXRot());
                state.addProperty("selectedSlot", player.getInventory().selected);
                state.addProperty("mainHand", player.getMainHandItem().isEmpty() ? "" : player.getMainHandItem().getHoverName().getString());
                state.addProperty("offHand", player.getOffhandItem().isEmpty() ? "" : player.getOffhandItem().getHoverName().getString());
                state.addProperty("gameMode", mc.gameMode == null ? "unknown" : mc.gameMode.getPlayerMode().getName());
                if (mc.hitResult != null) {
                    state.addProperty("targetType", mc.hitResult.getType().name());
                    if (mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult blockHit) {
                        state.addProperty("targetBlock", mc.level.getBlockState(blockHit.getBlockPos()).getBlock().toString());
                        state.addProperty("targetX", blockHit.getBlockPos().getX());
                        state.addProperty("targetY", blockHit.getBlockPos().getY());
                        state.addProperty("targetZ", blockHit.getBlockPos().getZ());
                    }
                }
                state.addProperty("name", player.getGameProfile().getName());
                JsonObject inventory = new JsonObject();
                for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                    ItemStack stack = player.getInventory().getItem(i);
                    if (!stack.isEmpty()) inventory.addProperty(Integer.toString(i), stack.getCount() + "x " + stack.getHoverName().getString());
                }
                state.add("inventory", inventory);
                state.addProperty("containerId", player.containerMenu.containerId);
                state.addProperty("containerType", player.containerMenu.getClass().getSimpleName());
                JsonArray menuSlots = new JsonArray();
                for (int i = 0; i < player.containerMenu.slots.size(); i++) {
                    ItemStack stack = player.containerMenu.getSlot(i).getItem();
                    JsonObject slot = new JsonObject();
                    slot.addProperty("slot", i);
                    if (!stack.isEmpty()) {
                        slot.addProperty("item", net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                        slot.addProperty("name", stack.getHoverName().getString());
                        slot.addProperty("count", stack.getCount());
                    }
                    menuSlots.add(slot);
                }
                state.add("menuSlots", menuSlots);

                // Compact local world observation for an external planner.
                JsonArray nearbyBlocks = new JsonArray();
                BlockPos origin = player.blockPosition();
                for (int dx = -5; dx <= 5; dx++) {
                    for (int dy = -2; dy <= 3; dy++) {
                        for (int dz = -5; dz <= 5; dz++) {
                            BlockPos pos = origin.offset(dx, dy, dz);
                            var blockState = mc.level.getBlockState(pos);
                            if (!blockState.isAir()) {
                                JsonObject block = new JsonObject();
                                block.addProperty("x", pos.getX());
                                block.addProperty("y", pos.getY());
                                block.addProperty("z", pos.getZ());
                                block.addProperty("id", net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(blockState.getBlock()).toString());
                                nearbyBlocks.add(block);
                            }
                        }
                    }
                }
                state.add("nearbyBlocks", nearbyBlocks);

                JsonArray nearbyEntities = new JsonArray();
                for (Entity entity : mc.level.getEntities(player, new AABB(player.blockPosition()).inflate(8))) {
                    JsonObject seen = new JsonObject();
                    seen.addProperty("type", net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
                    seen.addProperty("x", entity.getX());
                    seen.addProperty("y", entity.getY());
                    seen.addProperty("z", entity.getZ());
                    seen.addProperty("name", entity.getName().getString());
                    if (entity instanceof LivingEntity living) seen.addProperty("health", living.getHealth());
                    nearbyEntities.add(seen);
                }
                state.add("nearbyEntities", nearbyEntities);
                result[0] = state.toString();
            }
            synchronized (lock) { lock.notifyAll(); }
        });
        try {
            synchronized (lock) { if (result[0] == null) lock.wait(1500); }
            respond(exchange, result[0] == null ? 503 : 200,
                    result[0] == null ? "{\"error\":\"client tick unavailable\"}" : result[0]);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            respond(exchange, 503, "{\"error\":\"interrupted\"}");
        }
    }

    private static String controlPanelHtml() {
        String token = pairingToken == null ? "" : pairingToken;
        return """
                <!doctype html><html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Nexus Buddy</title><style>
                *{box-sizing:border-box}body{margin:0;background:#10141c;color:#e8edf5;font:16px system-ui;display:grid;place-items:center;min-height:100vh}
                main{width:min(720px,94vw);background:#1b2330;border:1px solid #344256;border-radius:18px;padding:24px;box-shadow:0 20px 70px #0008}
                h1{margin:0 0 6px;font-size:26px}p{color:#aab8ca;margin-top:0}textarea{width:100%;min-height:110px;resize:vertical;background:#0e1520;color:#fff;border:1px solid #40516a;border-radius:10px;padding:12px;font:inherit}
                button{border:0;border-radius:10px;padding:11px 16px;font-weight:700;cursor:pointer;margin:10px 8px 0 0;background:#75a7ff;color:#08111f}button.stop{background:#ff7777}
                pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#0e1520;border-radius:10px;padding:12px;color:#c5d3e4;max-height:300px;overflow:auto}
                #status{color:#8ed6a4;font-weight:600;margin:12px 0}
                </style></head><body><main><h1>Nexus Buddy</h1><p>Локальная панель управления вторым игроком Minecraft.</p>
                <textarea id="task" placeholder="Например: подойди к ближайшему дереву и добудь несколько брёвен."></textarea>
                <div><button id="start">Выполнить задачу</button><button class="stop" id="stop">Остановить</button><button id="refresh">Обновить состояние</button></div>
                <div id="status">Подключение...</div><pre id="state">Ожидание данных игры</pre>
                <script>
                const token = "__TOKEN__";
                async function api(path,body){const r=await fetch(path,{method:body?"POST":"GET",headers:{"Authorization":"Bearer "+token,"Content-Type":"application/json"},body:body?JSON.stringify(body):undefined});return await r.json();}
                async function refresh(){try{const s=await api("/state");document.querySelector("#state").textContent=JSON.stringify(s,null,2);const a=await api("/agent/status");document.querySelector("#status").textContent=a.running?"ИИ выполняет задачу":"ИИ ожидает задачу";}catch(e){document.querySelector("#status").textContent="Ошибка связи с Minecraft: "+e;}}
                document.querySelector("#start").onclick=async()=>{const task=document.querySelector("#task").value.trim();if(!task)return;try{const r=await api("/task",{task});document.querySelector("#status").textContent=r.accepted?"Задача принята":"Не удалось запустить: "+(r.error||"ошибка");}catch(e){document.querySelector("#status").textContent="Ошибка: "+e;}};
                document.querySelector("#stop").onclick=async()=>{try{await api("/agent/stop",{});await refresh();}catch(e){document.querySelector("#status").textContent="Ошибка: "+e;}};
                document.querySelector("#refresh").onclick=refresh;refresh();setInterval(refresh,3000);
                </script></main></body></html>
                """.replace("__TOKEN__", token);
    }

    private static void respondHtml(HttpExchange exchange, int status, String body) {
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        } catch (IOException ignored) {
            BuddyLog.warn("Local control panel response could not be sent");
        }
    }

    private static boolean authorized(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        return header != null && header.equals("Bearer " + pairingToken);
    }

    private static String loadOrCreateToken() throws IOException {
        Path file = FMLPaths.CONFIGDIR.get().resolve("nexusbuddy-client.properties");
        Properties properties = new Properties();
        if (Files.exists(file)) {
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { properties.load(reader); }
        }
        String token = properties.getProperty("pairing_token", "").trim();
        if (token.isEmpty()) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            properties.setProperty("pairing_token", token);
            Files.createDirectories(file.getParent());
            try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                properties.store(writer, "Local Nexus Buddy client bridge secret. Do not share.");
            }
        }
        return token;
    }

    private static float clamp(float value) { return Math.max(-1f, Math.min(1f, value)); }

    private static void respond(HttpExchange exchange, int status, String body) {
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        } catch (IOException ignored) {
            BuddyLog.warn("Local bridge response could not be sent");
        }
    }
}
