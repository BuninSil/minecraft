package dev.buninsil.nexusbuddy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.buninsil.nexusbuddy.BuddyLog;
import dev.buninsil.nexusbuddy.NexusBuddy;
import dev.buninsil.nexusbuddy.config.NexusConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

@EventBusSubscriber(modid = NexusBuddy.MOD_ID, value = Dist.CLIENT)
public final class ClientController {
    private static final ConcurrentLinkedQueue<Runnable> MAIN_THREAD = new ConcurrentLinkedQueue<>();
    private static volatile HttpServer server;
    private static volatile NexusConfig config;
    private static volatile String pairingToken;
    private static volatile String lastAction = "idle";
    private static volatile String lastActionError = "";
    private static volatile long lastActionMs = 0L;

    private static int moveTicks;
    private static float forward;
    private static float strafe;
    private static boolean jumping;
    private static boolean sprinting;
    private static boolean sneaking;
    private static int attackTicks;
    private static int useTicks;

    private static final Set<String> SAFE_ACTIONS = Set.of(
            "move", "stop", "look", "look_at", "rotate_camera", "attack", "use", "hotbar", "inventory_click", "drop", "equip",
            "open_inventory", "close_container", "mine_block", "place_block", "find_blocks", "find_entities",
            "registry_query", "recipes", "mods", "navigate_to", "move_to", "follow_player", "stay", "craft", "say", "status",
            "inspect_block", "get_target_block", "get_container_contents"
    );

    private ClientController() {}

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        startServer();
        Minecraft mc = Minecraft.getInstance();
        Runnable task;
        while ((task = MAIN_THREAD.poll()) != null) {
            try { task.run(); } catch (Throwable error) { BuddyLog.error("Client bridge action failed", error); }
        }
        if (mc.player == null || mc.level == null) {
            releaseKeys(mc);
            Navigator.onWorldExit();
            return;
        }
        try {
            Navigator.onClientTick(mc);
        } catch (Throwable t) {
            BuddyLog.error("Navigator tick failed", t);
            try { Navigator.stop(); } catch (Throwable ignored) {}
        }
        if (moveTicks > 0) {
            mc.options.keyUp.setDown(forward > 0);
            mc.options.keyDown.setDown(forward < 0);
            mc.options.keyRight.setDown(strafe > 0);
            mc.options.keyLeft.setDown(strafe < 0);
            mc.options.keyJump.setDown(jumping);
            mc.options.keySprint.setDown(sprinting);
            mc.options.keyShift.setDown(sneaking);
            moveTicks--;
        } else if (!Navigator.isActive()) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keyJump.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(false);
        }
        mc.options.keyAttack.setDown(attackTicks > 0);
        mc.options.keyUse.setDown(useTicks > 0);
        if (attackTicks > 0) attackTicks--;
        if (useTicks > 0) useTicks--;
    }

    private static synchronized void startServer() {
        if (server != null) return;
        try {
            config = NexusConfig.load();
            if (!config.autoStartBridge()) {
                BuddyLog.info("Client bridge disabled by config (auto_start_bridge=false)");
                server = dummy();
                return;
            }
            pairingToken = config.pairingToken();
            HttpServer instance = HttpServer.create(new InetSocketAddress(config.bridgeBind(), config.bridgePort()), 0);
            instance.createContext("/health", ex -> respond(ex, 200, "{\"ok\":true,\"service\":\"nexusbuddy-client\"}"));
            instance.createContext("/ui", ex -> {
                if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) { respond(ex, 405, "{\"error\":\"GET required\"}"); return; }
                respondHtml(ex, 200, controlPanelHtml());
            });
            instance.createContext("/state", ex -> {
                if (!authorized(ex)) { respond(ex, 401, "{\"error\":\"unauthorized\"}"); return; }
                waitForState(ex);
            });
            instance.createContext("/task", ex -> {
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { respond(ex, 405, "{\"error\":\"POST required\"}"); return; }
                if (!authorized(ex)) { respond(ex, 401, "{\"error\":\"unauthorized\"}"); return; }
                JsonObject json = readJson(ex);
                if (json == null) { respond(ex, 400, "{\"error\":\"invalid json\"}"); return; }
                String task = optString(json, "task");
                if (task.isBlank()) { respond(ex, 400, "{\"error\":\"task is required\"}"); return; }
                boolean started = ClientAgent.start(task);
                JsonObject r = new JsonObject();
                r.addProperty("accepted", started);
                r.addProperty("task", task);
                r.addProperty("error", started ? "" : "agent already running or task empty");
                respond(ex, started ? 202 : 409, r.toString());
            });
            instance.createContext("/agent/status", ex -> {
                if (!authorized(ex)) { respond(ex, 401, "{\"error\":\"unauthorized\"}"); return; }
                respond(ex, 200, ClientAgent.status().toString());
            });
            instance.createContext("/agent/stop", ex -> {
                if (!authorized(ex)) { respond(ex, 401, "{\"error\":\"unauthorized\"}"); return; }
                ClientAgent.stop();
                MAIN_THREAD.add(() -> releaseKeys(Minecraft.getInstance()));
                respond(ex, 200, "{\"stopped\":true}");
            });
            instance.createContext("/config", ex -> {
                if (!authorized(ex)) { respond(ex, 401, "{\"error\":\"unauthorized\"}"); return; }
                respond(ex, 200, safeConfigJson());
            });
            instance.createContext("/action", ex -> {
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { respond(ex, 405, "{\"error\":\"POST required\"}"); return; }
                if (!authorized(ex)) { respond(ex, 401, "{\"error\":\"unauthorized\"}"); return; }
                JsonObject json = readJson(ex);
                if (json == null) { respond(ex, 400, "{\"error\":\"invalid json\"}"); return; }
                handleAction(ex, json);
            });
            instance.setExecutor(Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "NexusBuddy-LocalBridge");
                t.setDaemon(true);
                return t;
            }));
            instance.start();
            server = instance;
            BuddyLog.info("Nexus Buddy client bridge listening on " + config.bridgeBind() + ":" + config.bridgePort());
        } catch (Throwable error) {
            BuddyLog.error("Could not start Nexus Buddy client bridge", error);
        }
    }

    private static HttpServer dummy() { try { return HttpServer.create(); } catch (Exception e) { return null; } }

    private static void handleAction(HttpExchange exchange, JsonObject json) {
        String type = optString(json, "type");
        if (type.isBlank() || !SAFE_ACTIONS.contains(type)) {
            respond(exchange, 400, "{\"accepted\":false,\"error\":\"unsupported or missing action type\"}");
            return;
        }
        AtomicReference<String> out = new AtomicReference<>(null);
        final Object lock = new Object();
        MAIN_THREAD.add(() -> {
            String result;
            try {
                result = executeOnClient(json);
            } catch (Throwable t) {
                JsonObject err = new JsonObject();
                err.addProperty("accepted", false);
                err.addProperty("applied", false);
                err.addProperty("type", type);
                err.addProperty("error", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
                result = err.toString();
            }
            synchronized (lock) { out.set(result); lock.notifyAll(); }
        });
        try {
            synchronized (lock) { if (out.get() == null) lock.wait(4000); }
            String body = out.get();
            if (body == null) body = "{\"accepted\":false,\"applied\":false,\"error\":\"client tick timeout\"}";
            respond(exchange, 200, body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            respond(exchange, 503, "{\"accepted\":false,\"error\":\"interrupted\"}");
        }
    }

    private static String executeOnClient(JsonObject action) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        JsonObject result = new JsonObject();
        String type = optString(action, "type");
        result.addProperty("type", type);
        lastAction = type;
        lastActionMs = System.currentTimeMillis();
        lastActionError = "";
        if (player == null || mc.level == null) {
            result.addProperty("accepted", false);
            result.addProperty("applied", false);
            result.addProperty("reason", "not in world");
            return result.toString();
        }
        switch (type) {
            case "status" -> {
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
                result.add("agent", ClientAgent.status());
                result.add("navigation", Navigator.status());
            }
            case "stop" -> {
                releaseKeys(mc);
                Navigator.stop();
                ClientAgent.stop();
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
            }
            case "move" -> {
                forward = clamp((float) optDouble(action, "forward", 0));
                strafe = clamp((float) optDouble(action, "strafe", 0));
                jumping = optBool(action, "jump", false);
                sprinting = optBool(action, "sprint", false);
                sneaking = optBool(action, "sneak", false);
                moveTicks = clampInt(optInt(action, "ticks", 10), 1, config == null ? 100 : config.maxActionTicks());
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
                result.addProperty("ticks", moveTicks);
            }
            case "look", "look_at", "rotate_camera" -> {
                float yaw;
                float pitch;
                if (action.has("x") && action.has("y") && action.has("z")) {
                    double dx = optDouble(action, "x", 0) - player.getX();
                    double dy = optDouble(action, "y", 0) - (player.getY() + player.getEyeHeight());
                    double dz = optDouble(action, "z", 0) - player.getZ();
                    double horiz = Math.sqrt(dx * dx + dz * dz);
                    yaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)));
                    pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
                } else {
                    yaw = (float) optDouble(action, "yaw", player.getYRot());
                    pitch = (float) optDouble(action, "pitch", player.getXRot());
                }
                player.setYRot(yaw);
                player.setXRot(Math.max(-90f, Math.min(90f, pitch)));
                player.setYHeadRot(yaw);
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
                result.addProperty("yaw", yaw);
                result.addProperty("pitch", pitch);
            }
            case "attack" -> {
                attackTicks = clampInt(optInt(action, "ticks", 1), 1, 40);
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
                result.addProperty("ticks", attackTicks);
            }
            case "use" -> {
                useTicks = clampInt(optInt(action, "ticks", 1), 1, 40);
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
                result.addProperty("ticks", useTicks);
            }
            case "select_hotbar", "inventory_click", "drop", "equip", "open_inventory", "close_container" -> {
                return InventoryController.execute(mc, action).toString();
            }
            case "mine_block" -> {
                result = mineBlock(mc, player, action);
            }
            case "place_block" -> {
                result = placeBlock(mc, player, action);
            }
            case "find_blocks" -> {
                result = findBlocks(mc, player, action);
            }
            case "find_entities" -> {
                result = findEntities(mc, player, action);
            }
            case "registry_query" -> {
                String text = optString(action, "text");
                int limit = clampInt(optInt(action, "limit", 20), 1, 100);
                return RegistryIndex.query(mc, text, limit).toString();
            }
            case "recipes" -> {
                String item = optString(action, "item");
                int limit = clampInt(optInt(action, "limit", 10), 1, 50);
                return RegistryIndex.recipes(mc, item, limit).toString();
            }
            case "mods" -> {
                return RegistryIndex.mods(mc, clampInt(optInt(action, "limit", 100), 1, 500)).toString();
            }
            case "navigate_to", "move_to" -> {
                if (!action.has("x") || !action.has("y") || !action.has("z")) return fail(type, "navigate_to requires x,y,z");
                BlockPos target = new BlockPos(optInt(action, "x", 0), optInt(action, "y", 0), optInt(action, "z", 0));
                boolean ok = Navigator.navigateTo(target);
                result.addProperty("accepted", ok);
                result.addProperty("applied", ok);
                result.add("navigation", Navigator.status());
                if (!ok) result.addProperty("reason", "cannot start navigation");
            }
            case "inspect_block" -> {
                if (!action.has("x") || !action.has("y") || !action.has("z")) return fail(type, "inspect_block requires x,y,z");
                BlockPos p = new BlockPos(optInt(action, "x", 0), optInt(action, "y", 0), optInt(action, "z", 0));
                var bs = mc.level.getBlockState(p);
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
                result.addProperty("x", p.getX()); result.addProperty("y", p.getY()); result.addProperty("z", p.getZ());
                result.addProperty("id", String.valueOf(BuiltInRegistries.BLOCK.getKey(bs.getBlock())));
                result.addProperty("air", bs.isAir());
                result.addProperty("requiresCorrectTool", bs.requiresCorrectToolForDrops());
                result.addProperty("destroySpeed", bs.getDestroySpeed(mc.level, p));
                JsonObject props = new JsonObject();
                for (var entry : bs.getValues().entrySet()) props.addProperty(String.valueOf(entry.getKey().getName()), String.valueOf(entry.getValue()));
                result.add("properties", props);
                var be = mc.level.getBlockEntity(p);
                result.addProperty("hasBlockEntity", be != null);
                if (be != null) result.addProperty("blockEntityType", String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType())));
            }
            case "get_target_block" -> {
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
                if (mc.hitResult instanceof BlockHitResult bhr) {
                    BlockPos p = bhr.getBlockPos();
                    var bs = mc.level.getBlockState(p);
                    result.addProperty("x", p.getX()); result.addProperty("y", p.getY()); result.addProperty("z", p.getZ());
                    result.addProperty("id", String.valueOf(BuiltInRegistries.BLOCK.getKey(bs.getBlock())));
                    result.addProperty("face", bhr.getDirection().getName());
                } else {
                    result.addProperty("reason", "not targeting a block");
                }
            }
            case "get_container_contents" -> {
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
                result.addProperty("containerId", player.containerMenu.containerId);
                result.addProperty("containerType", player.containerMenu.getClass().getSimpleName());
                JsonArray menuSlots = new JsonArray();
                for (int i = 0; i < player.containerMenu.slots.size(); i++) {
                    ItemStack stack = player.containerMenu.getSlot(i).getItem();
                    if (stack.isEmpty()) continue;
                    JsonObject slot = new JsonObject();
                    slot.addProperty("slot", i);
                    slot.addProperty("item", String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem())));
                    slot.addProperty("name", stack.getHoverName().getString());
                    slot.addProperty("count", stack.getCount());
                    menuSlots.add(slot);
                }
                result.add("slots", menuSlots);
            }
            case "follow_player" -> {
                String name = optString(action, "name");
                if (name.isBlank()) name = optString(action, "player");
                boolean ok = Navigator.follow(name);
                result.addProperty("accepted", ok);
                result.addProperty("applied", ok);
                result.addProperty("target", name);
                result.add("navigation", Navigator.status());
            }
            case "stay" -> {
                Navigator.stay();
                releaseKeys(mc);
                result.addProperty("accepted", true);
                result.addProperty("applied", true);
            }
            case "craft" -> {
                return CraftingController.execute(mc, action).toString();
            }
            case "say" -> {
                String text = optString(action, "text");
                if (text.isBlank()) return fail(type, "say requires text");
                if (config != null && !config.allowChat()) return fail(type, "chat disabled by config");
                if (text.length() > 200) text = text.substring(0, 200);
                if (mc.getConnection() != null) {
                    mc.getConnection().sendChat(text);
                    result.addProperty("accepted", true);
                    result.addProperty("applied", true);
                    result.addProperty("text", text);
                } else {
                    return fail(type, "no connection");
                }
            }
            default -> {
                return fail(type, "unsupported action");
            }
        }
        if (!optBool(result, "accepted", false) && result.has("reason")) lastActionError = optString(result, "reason");
        return result.toString();
    }

    private static JsonObject mineBlock(Minecraft mc, LocalPlayer player, JsonObject action) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "mine_block");
        if (config != null && !config.allowMining()) return failObj(result, "mining disabled by config");
        if (mc.gameMode == null) return failObj(result, "no game mode");
        if (!action.has("x") || !action.has("y") || !action.has("z")) return failObj(result, "mine_block requires x,y,z");
        BlockPos pos = new BlockPos(optInt(action, "x", 0), optInt(action, "y", 0), optInt(action, "z", 0));
        double dist = Math.sqrt(pos.distToCenterSqr(player.position()));
        result.addProperty("x", pos.getX()); result.addProperty("y", pos.getY()); result.addProperty("z", pos.getZ());
        result.addProperty("distance", dist);
        var state = mc.level.getBlockState(pos);
        result.addProperty("blockId", String.valueOf(BuiltInRegistries.BLOCK.getKey(state.getBlock())));
        if (state.isAir()) return failObj(result, "target block is air");
        if (dist > 6.5) return failObj(result, "target too far; navigate closer first");

        Direction dir = directionFromPlayer(player, pos);
        mc.gameMode.startDestroyBlock(pos, dir);
        mc.gameMode.continueDestroyBlock(pos, dir);
        attackTicks = Math.max(attackTicks, 8);
        try { mc.gameMode.continueDestroyBlock(pos, dir); } catch (Throwable ignored) {}
        boolean stillThere = !mc.level.getBlockState(pos).isAir();
        if (!stillThere) {
            result.addProperty("accepted", true);
            result.addProperty("applied", true);
            result.addProperty("completed", true);
            result.addProperty("status", "broken");
            return result;
        }
        boolean creative = mc.gameMode.getPlayerMode().isCreative();
        if (creative) {
            try { mc.gameMode.destroyBlock(pos); } catch (Throwable ignored) {}
            stillThere = !mc.level.getBlockState(pos).isAir();
        }
        result.addProperty("accepted", true);
        result.addProperty("applied", true);
        result.addProperty("completed", !stillThere);
        result.addProperty("status", stillThere ? "breaking_started" : "broken");
        result.addProperty("note", stillThere ? "Block not broken yet; call mine_block again while close and facing it." : "Block broken.");
        return result;
    }

    private static JsonObject placeBlock(Minecraft mc, LocalPlayer player, JsonObject action) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "place_block");
        if (config != null && !(config.allowBuilding() || config.allowContainers())) return failObj(result, "building disabled by config");
        if (mc.gameMode == null) return failObj(result, "no game mode");
        if (!action.has("x") || !action.has("y") || !action.has("z")) return failObj(result, "place_block requires target x,y,z");
        BlockPos pos = new BlockPos(optInt(action, "x", 0), optInt(action, "y", 0), optInt(action, "z", 0));
        Direction face = parseDirection(optString(action, "face"), Direction.UP);
        double dist = Math.sqrt(pos.distToCenterSqr(player.position()));
        result.addProperty("x", pos.getX()); result.addProperty("y", pos.getY()); result.addProperty("z", pos.getZ());
        result.addProperty("face", face.getName());
        if (dist > 6.5) return failObj(result, "target too far; navigate closer first");
        Vec3 hit = Vec3.atCenterOf(pos).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        BlockHitResult bhr = new BlockHitResult(hit, face, pos, false);
        var interaction = mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, bhr);
        boolean consumed = interaction.consumesAction();
        result.addProperty("accepted", true);
        result.addProperty("applied", consumed);
        result.addProperty("interaction", interaction.toString());
        if (!consumed) result.addProperty("reason", "interaction did not consume action (wrong item/face/block state)");
        return result;
    }

    private static JsonObject findBlocks(Minecraft mc, LocalPlayer player, JsonObject action) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "find_blocks");
        String needle = optString(action, "block").toLowerCase(Locale.ROOT);
        if (needle.isBlank()) needle = optString(action, "id").toLowerCase(Locale.ROOT);
        if (needle.isBlank()) return failObj(result, "find_blocks requires block/id");
        int radius = clampInt(optInt(action, "radius", 24), 1, 64);
        int max = clampInt(optInt(action, "max", 20), 1, 100);
        JsonArray arr = new JsonArray();
        BlockPos origin = player.blockPosition();
        for (int r = 0; r <= radius && arr.size() < max; r++) {
            for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8) && arr.size() < max; dy++) {
                int y = origin.getY() + dy;
                for (int dx = -r; dx <= r && arr.size() < max; dx++) {
                    for (int dz = -r; dz <= r && arr.size() < max; dz++) {
                        if (Math.abs(dx) != r && Math.abs(dz) != r && r != 0) continue;
                        BlockPos pos = new BlockPos(origin.getX() + dx, y, origin.getZ() + dz);
                        var st = mc.level.getBlockState(pos);
                        if (st.isAir()) continue;
                        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(st.getBlock());
                        String idStr = id.toString().toLowerCase(Locale.ROOT);
                        boolean isLog = st.is(net.minecraft.tags.BlockTags.LOGS);
                        boolean match = idStr.contains(needle) || (needle.contains("log") && isLog);
                        if (!match) continue;
                        JsonObject o = new JsonObject();
                        o.addProperty("id", id.toString());
                        o.addProperty("x", pos.getX()); o.addProperty("y", pos.getY()); o.addProperty("z", pos.getZ());
                        o.addProperty("distance", Math.sqrt(pos.distToCenterSqr(player.position())));
                        arr.add(o);
                    }
                }
            }
        }
        java.util.List<JsonObject> list = new java.util.ArrayList<>();
        for (int i = 0; i < arr.size(); i++) list.add(arr.get(i).getAsJsonObject());
        list.sort(java.util.Comparator.comparingDouble(o -> o.get("distance").getAsDouble()));
        JsonArray sorted = new JsonArray();
        for (JsonObject o : list) { if (sorted.size() >= max) break; sorted.add(o); }
        result.addProperty("accepted", true);
        result.addProperty("applied", true);
        result.addProperty("query", needle);
        result.add("blocks", sorted);
        result.addProperty("count", sorted.size());
        return result;
    }

    private static JsonObject findEntities(Minecraft mc, LocalPlayer player, JsonObject action) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "find_entities");
        String needle = optString(action, "entity").toLowerCase(Locale.ROOT);
        if (needle.isBlank()) needle = optString(action, "type").toLowerCase(Locale.ROOT);
        int radius = clampInt(optInt(action, "radius", 16), 1, 96);
        int max = clampInt(optInt(action, "max", 20), 1, 100);
        JsonArray arr = new JsonArray();
        for (Entity e : mc.level.getEntities(player, player.getBoundingBox().inflate(radius), x -> true)) {
            if (arr.size() >= max) break;
            String id = String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType())).toLowerCase(Locale.ROOT);
            String name = e.getName().getString();
            if (!needle.isBlank() && !id.contains(needle) && !name.toLowerCase(Locale.ROOT).contains(needle)) continue;
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("name", name);
            o.addProperty("uuid", e.getUUID().toString());
            o.addProperty("x", e.getX()); o.addProperty("y", e.getY()); o.addProperty("z", e.getZ());
            o.addProperty("distance", Math.sqrt(e.distanceToSqr(player)));
            if (e instanceof LivingEntity le) o.addProperty("health", le.getHealth());
            arr.add(o);
        }
        result.addProperty("accepted", true);
        result.addProperty("applied", true);
        result.add("entities", arr);
        result.addProperty("count", arr.size());
        return result;
    }

    private static Direction directionFromPlayer(LocalPlayer player, BlockPos pos) {
        Vec3 eye = player.getEyePosition();
        Vec3 center = Vec3.atCenterOf(pos);
        Vec3 delta = eye.subtract(center);
        Direction best = Direction.UP;
        double bestDot = -Double.MAX_VALUE;
        for (Direction d : Direction.values()) {
            double dot = delta.x * d.getStepX() + delta.y * d.getStepY() + delta.z * d.getStepZ();
            if (dot > bestDot) { bestDot = dot; best = d; }
        }
        return best;
    }

    private static Direction parseDirection(String raw, Direction def) {
        if (raw == null || raw.isBlank()) return def;
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "up" -> Direction.UP;
            case "down" -> Direction.DOWN;
            case "north" -> Direction.NORTH;
            case "south" -> Direction.SOUTH;
            case "east" -> Direction.EAST;
            case "west" -> Direction.WEST;
            default -> def;
        };
    }

    private static void waitForState(HttpExchange exchange) {
        final String[] result = new String[1];
        final Object lock = new Object();
        MAIN_THREAD.add(() -> {
            try { result[0] = buildStateJson(); }
            catch (Throwable t) { result[0] = "{\"error\":\"state failed: " + sanitize(t.getMessage()) + "\"}"; }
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

    private static String buildStateJson() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) return "{\"error\":\"not in a world\"}";
        JsonObject state = new JsonObject();
        state.addProperty("name", player.getGameProfile().getName());
        state.addProperty("uuid", player.getUUID().toString());
        state.addProperty("dimension", mc.level.dimension().location().toString());
        state.addProperty("x", player.getX());
        state.addProperty("y", player.getY());
        state.addProperty("z", player.getZ());
        state.addProperty("yaw", player.getYRot());
        state.addProperty("pitch", player.getXRot());
        state.addProperty("health", player.getHealth());
        state.addProperty("maxHealth", player.getMaxHealth());
        state.addProperty("food", player.getFoodData().getFoodLevel());
        state.addProperty("hunger", player.getFoodData().getFoodLevel());
        state.addProperty("saturation", player.getFoodData().getSaturationLevel());
        state.addProperty("experienceLevel", player.experienceLevel);
        state.addProperty("experienceProgress", player.experienceProgress);
        state.addProperty("onGround", player.onGround());
        state.addProperty("gameMode", mc.gameMode == null ? "unknown" : mc.gameMode.getPlayerMode().getName());
        state.addProperty("selectedSlot", player.getInventory().selected);
        state.addProperty("mainHand", stackDesc(player.getMainHandItem()));
        state.addProperty("offHand", stackDesc(player.getOffhandItem()));
        JsonObject armor = new JsonObject();
        armor.addProperty("head", stackDesc(player.getInventory().getArmor(3)));
        armor.addProperty("chest", stackDesc(player.getInventory().getArmor(2)));
        armor.addProperty("legs", stackDesc(player.getInventory().getArmor(1)));
        armor.addProperty("feet", stackDesc(player.getInventory().getArmor(0)));
        state.add("armor", armor);
        JsonObject equipment = new JsonObject();
        equipment.addProperty("mainHand", stackDesc(player.getMainHandItem()));
        equipment.addProperty("offHand", stackDesc(player.getOffhandItem()));
        equipment.add("armor", armor);
        state.add("equipment", equipment);
        state.addProperty("worldTime", mc.level.getDayTime());
        state.addProperty("isRaining", mc.level.isRaining());
        state.addProperty("isThundering", mc.level.isThundering());
        try { state.addProperty("biome", String.valueOf(mc.level.getBiome(player.blockPosition()).unwrapKey().map(k -> k.location().toString()).orElse("unknown"))); } catch (Throwable ignored) {}
        state.addProperty("lastAction", lastAction);
        state.addProperty("lastActionError", lastActionError);
        state.addProperty("lastActionMsAgo", lastActionMs == 0 ? -1 : (System.currentTimeMillis() - lastActionMs));

        if (mc.hitResult != null) {
            state.addProperty("targetType", mc.hitResult.getType().name());
            if (mc.hitResult instanceof BlockHitResult blockHit) {
                BlockPos p = blockHit.getBlockPos();
                state.addProperty("targetBlock", String.valueOf(BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(p).getBlock())));
                state.addProperty("targetX", p.getX());
                state.addProperty("targetY", p.getY());
                state.addProperty("targetZ", p.getZ());
            }
        }

        JsonObject inv = new JsonObject();
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty()) inv.addProperty(Integer.toString(i), stack.getCount() + "x " + BuiltInRegistries.ITEM.getKey(stack.getItem()));
        }
        state.add("inventory", inv);
        state.add("inventoryDetailed", InventoryController.snapshot(player));

        state.addProperty("containerId", player.containerMenu.containerId);
        state.addProperty("containerType", player.containerMenu.getClass().getSimpleName());
        JsonArray menuSlots = new JsonArray();
        for (int i = 0; i < player.containerMenu.slots.size(); i++) {
            ItemStack stack = player.containerMenu.getSlot(i).getItem();
            if (stack.isEmpty()) continue;
            JsonObject slot = new JsonObject();
            slot.addProperty("slot", i);
            slot.addProperty("item", String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem())));
            slot.addProperty("name", stack.getHoverName().getString());
            slot.addProperty("count", stack.getCount());
            menuSlots.add(slot);
        }
        state.add("menuSlots", menuSlots);

        JsonArray nearbyBlocks = new JsonArray();
        BlockPos origin = player.blockPosition();
        int r = 6;
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -3; dy <= 4; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    var blockState = mc.level.getBlockState(pos);
                    if (blockState.isAir()) continue;
                    ResourceLocation id = BuiltInRegistries.BLOCK.getKey(blockState.getBlock());
                    String ids = id.toString();
                    if (!(ids.endsWith("log") || ids.endsWith("leaves") || ids.contains("ore") || ids.contains("chest")
                            || ids.contains("crafting_table") || ids.contains("furnace") || ids.contains("anvil")
                            || ids.contains("water") || ids.contains("lava") || ids.contains("dirt")
                            || ids.contains("stone") || ids.contains("cobblestone") || ids.contains("deepslate")
                            || ids.contains("create:") || ids.contains("tfmg:"))) continue;
                    JsonObject block = new JsonObject();
                    block.addProperty("x", pos.getX()); block.addProperty("y", pos.getY()); block.addProperty("z", pos.getZ());
                    block.addProperty("id", ids);
                    nearbyBlocks.add(block);
                    if (nearbyBlocks.size() >= 250) break;
                }
                if (nearbyBlocks.size() >= 250) break;
            }
            if (nearbyBlocks.size() >= 250) break;
        }
        state.add("nearbyBlocks", nearbyBlocks);

        JsonArray nearbyEntities = new JsonArray();
        for (Entity entity : mc.level.getEntities(player, new AABB(player.blockPosition()).inflate(12))) {
            if (nearbyEntities.size() >= 40) break;
            JsonObject seen = new JsonObject();
            seen.addProperty("type", String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType())));
            seen.addProperty("name", entity.getName().getString());
            seen.addProperty("x", entity.getX()); seen.addProperty("y", entity.getY()); seen.addProperty("z", entity.getZ());
            seen.addProperty("distance", Math.sqrt(entity.distanceToSqr(player)));
            if (entity instanceof LivingEntity living) seen.addProperty("health", living.getHealth());
            nearbyEntities.add(seen);
        }
        state.add("nearbyEntities", nearbyEntities);
        state.add("agent", ClientAgent.status());
        state.add("navigation", Navigator.status());
        state.add("config", safeConfigObject());
        return state.toString();
    }

    private static String safeConfigJson() {
        return safeConfigObject().toString();
    }

    private static JsonObject safeConfigObject() {
        JsonObject c = new JsonObject();
        try {
            NexusConfig cfg = NexusConfig.load();
            c.addProperty("endpoint", cfg.endpoint());
            c.addProperty("model", cfg.model());
            c.addProperty("apiKeySet", cfg.apiKey() != null && !cfg.apiKey().isBlank());
            c.addProperty("serverAddress", cfg.serverAddress());
            c.addProperty("botName", cfg.botName());
            c.addProperty("bridgeBind", cfg.bridgeBind());
            c.addProperty("bridgePort", cfg.bridgePort());
        } catch (Throwable t) {
            c.addProperty("error", String.valueOf(t.getMessage()));
        }
        return c;
    }

    private static String stackDesc(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        return stack.getCount() + "x " + BuiltInRegistries.ITEM.getKey(stack.getItem());
    }

    private static void releaseKeys(Minecraft mc) {
        if (mc == null || mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        moveTicks = 0; forward = 0; strafe = 0; jumping = false; sprinting = false; sneaking = false;
        attackTicks = 0; useTicks = 0;
    }

    private static String controlPanelHtml() {
        String token = pairingToken == null ? "" : pairingToken;
        return "<!doctype html><html lang='ru'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>Nexus Buddy</title><style>"
                + "*{box-sizing:border-box}body{margin:0;background:#0f141b;color:#e8edf5;font:15px system-ui;min-height:100vh;padding:18px}"
                + "main{max-width:1100px;margin:0 auto;display:grid;grid-template-columns:1.1fr .9fr;gap:16px}"
                + ".card{background:#18212d;border:1px solid #314156;border-radius:16px;padding:16px}"
                + "h1{margin:0 0 8px;font-size:24px}p{color:#a8b7ca;margin:0 0 12px}textarea,input{width:100%;background:#0e1520;color:#fff;border:1px solid #40516a;border-radius:10px;padding:10px;font:inherit}"
                + "textarea{min-height:110px;resize:vertical}.row{display:flex;gap:8px;flex-wrap:wrap;margin-top:10px}"
                + "button{border:0;border-radius:10px;padding:10px 14px;font-weight:700;cursor:pointer;background:#6ea8ff;color:#08111f}"
                + "button.stop{background:#ff7b7b}button.secondary{background:#8aa0b8}pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#0e1520;border-radius:10px;padding:12px;color:#c5d3e4;max-height:520px;overflow:auto;margin:0}"
                + "#status{color:#8ed6a4;font-weight:600;margin:10px 0}.small{font-size:12px;color:#9aabc0}@media(max-width:900px){main{grid-template-columns:1fr}}"
                + "</style></head><body><main><section class='card'><h1>Nexus Buddy</h1><p>Локальная панель управления реальным клиентом-ботом. Работает в вашей LAN (токен обязателен).</p>"
                + "<textarea id='task' placeholder='Например: добудь 4 бревна и отдай игроку BuninSil'></textarea>"
                + "<div class='row'><button id='start'>Выполнить</button><button class='stop' id='stop'>Стоп</button><button class='secondary' id='refresh'>Обновить</button></div>"
                + "<div id='status'>Подключение...</div>"
                + "<div class='small' id='cfg'>Конфиг: ...</div>"
                + "<h3>Ответ агента</h3><pre id='reply'>-</pre></section>"
                + "<section class='card'><h3>Состояние</h3><pre id='state'>Загрузка...</pre></section></main><script>"
                + "const token=" + jsonString(token) + ";"
                + "async function api(path,body){const r=await fetch(path,{method:body?'POST':'GET',headers:{'Authorization':'Bearer '+token,'Content-Type':'application/json'},body:body?JSON.stringify(body):undefined});const t=await r.text();try{return JSON.parse(t);}catch(e){return {raw:t,status:r.status};}}"
                + "async function refresh(){try{const s=await api('/state');document.getElementById('state').textContent=JSON.stringify(s,null,2);const a=await api('/agent/status');document.getElementById('status').textContent=(a.running?'Задача выполняется':'Ожидает задачу')+(a.task?' — '+a.task:'');document.getElementById('reply').textContent=(a.lastReply||'-')+(a.lastError?'\\nОшибка: '+a.lastError:'');const c=s.config||await api('/config');if(c)document.getElementById('cfg').textContent='Конфиг: endpoint='+ (c.endpoint||'?') +' | model='+(c.model||'?')+' | apiKey='+(c.apiKeySet?'set':'NOT SET')+' | bridge='+ (c.bridgeBind||'?')+':'+(c.bridgePort||'?');}catch(e){document.getElementById('status').textContent='Ошибка панели: '+e;}}"
                + "document.getElementById('start').onclick=async()=>{const task=document.getElementById('task').value.trim();if(!task)return;const r=await api('/task',{task});document.getElementById('status').textContent=r.accepted?'Задача принята':('Не принято: '+(r.error||'ошибка'));await refresh();};"
                + "document.getElementById('stop').onclick=async()=>{await api('/agent/stop',{});await refresh();};"
                + "document.getElementById('refresh').onclick=refresh;refresh();setInterval(refresh,2500);"
                + "</script></body></html>";
    }

    private static String jsonString(String s) {
        if (s == null) return "\"\"";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "") + "\"";
    }

    private static JsonObject readJson(HttpExchange exchange) {
        try {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            return JsonParser.parseString(body).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean authorized(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        return header != null && pairingToken != null && header.equals("Bearer " + pairingToken);
    }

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

    private static String optString(JsonObject o, String key) {
        try { return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : ""; }
        catch (RuntimeException e) { return ""; }
    }
    private static int optInt(JsonObject o, String key, int def) {
        try { return o != null && o.has(key) ? o.get(key).getAsInt() : def; } catch (RuntimeException e) { return def; }
    }
    private static double optDouble(JsonObject o, String key, double def) {
        try { return o != null && o.has(key) ? o.get(key).getAsDouble() : def; } catch (RuntimeException e) { return def; }
    }
    private static boolean optBool(JsonObject o, String key, boolean def) {
        try { return o != null && o.has(key) ? o.get(key).getAsBoolean() : def; } catch (RuntimeException e) { return def; }
    }
    private static boolean optBool(JsonObject o, String key) { return optBool(o, key, false); }
    private static int clampInt(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
    private static float clamp(float v) { return Math.max(-1f, Math.min(1f, v)); }
    private static String sanitize(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "'").replace("\n", " "); }
    private static String fail(String type, String reason) {
        JsonObject o = new JsonObject(); o.addProperty("type", type); o.addProperty("accepted", false); o.addProperty("applied", false); o.addProperty("reason", reason); return o.toString();
    }
    private static JsonObject failObj(JsonObject o, String reason) { o.addProperty("accepted", false); o.addProperty("applied", false); o.addProperty("reason", reason); lastActionError = reason; return o; }
}
