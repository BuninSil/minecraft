package dev.buninsil.nexusbuddy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.Locale;

public final class InventoryController {
    private InventoryController() {}

    public static JsonObject execute(Minecraft mc, JsonObject action) {
        JsonObject result = new JsonObject();
        String type = action.has("type") ? action.get("type").getAsString() : "";
        result.addProperty("type", type);
        LocalPlayer player = mc.player;
        if (player == null || mc.gameMode == null) {
            result.addProperty("accepted", false);
            result.addProperty("applied", false);
            result.addProperty("reason", "player not in world");
            return result;
        }
        try {
            switch (type) {
                case "select_hotbar" -> {
                    int slot = getInt(action, "slot", 0);
                    if (slot < 0 || slot > 8) return fail(result, "hotbar slot must be 0..8");
                    player.getInventory().selected = slot;
                    result.addProperty("accepted", true);
                    result.addProperty("applied", true);
                    result.addProperty("selectedSlot", slot);
                }
                case "open_inventory" -> {
                    mc.setScreen(new InventoryScreen(player));
                    result.addProperty("accepted", true);
                    result.addProperty("applied", true);
                }
                case "close_container" -> {
                    player.closeContainer();
                    mc.setScreen(null);
                    result.addProperty("accepted", true);
                    result.addProperty("applied", true);
                }
                case "drop" -> {
                    boolean all = action.has("all") && action.get("all").getAsBoolean();
                    if (player.containerMenu != player.inventoryMenu) return fail(result, "drop is only supported in inventory screen/menu for now");
                    int slot = player.getInventory().selected + 36;
                    mc.gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId, slot, all ? 1 : 0, ClickType.THROW, player);
                    result.addProperty("accepted", true);
                    result.addProperty("applied", true);
                    result.addProperty("slot", slot);
                    result.addProperty("all", all);
                }
                case "inventory_click" -> {
                    int slot = getInt(action, "slot", -999);
                    int button = getInt(action, "button", 0);
                    String click = action.has("click") ? action.get("click").getAsString() : "pickup";
                    ClickType clickType = parseClick(click);
                    if (slot < -1 || slot >= player.containerMenu.slots.size()) return fail(result, "slot out of range: " + slot);
                    if (button < 0 || button > 40) return fail(result, "button out of range: " + button);
                    mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, slot, button, clickType, player);
                    result.addProperty("accepted", true);
                    result.addProperty("applied", true);
                    result.addProperty("slot", slot);
                    result.addProperty("button", button);
                    result.addProperty("click", clickType.name());
                }
                case "equip" -> {
                    String itemId = action.has("item") ? action.get("item").getAsString() : "";
                    if (itemId.isBlank()) return fail(result, "equip requires item id");
                    int source = findItemSlot(player, itemId);
                    if (source < 0) return fail(result, "item not found in inventory: " + itemId);
                    // Armor slots in player inventory menu are 5..8 (helmet..boots). Use quick move if already in inventory menu.
                    if (player.containerMenu != player.inventoryMenu) return fail(result, "open inventory before equip");
                    mc.gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId, source, 0, ClickType.QUICK_MOVE, player);
                    result.addProperty("accepted", true);
                    result.addProperty("applied", true);
                    result.addProperty("sourceSlot", source);
                    result.addProperty("item", itemId);
                }
                default -> {
                    return fail(result, "unsupported inventory action: " + type);
                }
            }
        } catch (Throwable t) {
            result.addProperty("accepted", false);
            result.addProperty("applied", false);
            result.addProperty("reason", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
        }
        result.add("inventory", snapshot(player));
        result.addProperty("containerId", player.containerMenu.containerId);
        result.addProperty("containerType", player.containerMenu.getClass().getSimpleName());
        return result;
    }

    public static JsonObject snapshot(LocalPlayer player) {
        JsonObject inv = new JsonObject();
        JsonArray slots = new JsonArray();
        for (int i = 0; i < player.containerMenu.slots.size(); i++) {
            Slot slot = player.containerMenu.slots.get(i);
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) continue;
            JsonObject o = new JsonObject();
            o.addProperty("slot", i);
            o.addProperty("id", String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem())));
            o.addProperty("name", stack.getHoverName().getString());
            o.addProperty("count", stack.getCount());
            o.addProperty("damage", stack.getDamageValue());
            o.addProperty("maxDamage", stack.getMaxDamage());
            slots.add(o);
        }
        inv.add("slots", slots);
        inv.addProperty("selectedHotbar", player.getInventory().selected);
        inv.addProperty("carried", stackJson(player.containerMenu.getCarried()));
        return inv;
    }

    private static String stackJson(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        return stack.getCount() + "x " + BuiltInRegistries.ITEM.getKey(stack.getItem());
    }

    private static int findItemSlot(LocalPlayer player, String itemId) {
        String needle = itemId.toLowerCase(Locale.ROOT);
        for (int i = 0; i < player.inventoryMenu.slots.size(); i++) {
            ItemStack stack = player.inventoryMenu.slots.get(i).getItem();
            if (stack.isEmpty()) continue;
            String id = String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem())).toLowerCase(Locale.ROOT);
            if (id.equals(needle) || id.endsWith(":" + needle) || stack.getHoverName().getString().toLowerCase(Locale.ROOT).contains(needle)) {
                return i;
            }
        }
        return -1;
    }

    private static ClickType parseClick(String click) {
        return switch (click.toLowerCase(Locale.ROOT)) {
            case "quick_move", "shift", "quick" -> ClickType.QUICK_MOVE;
            case "swap" -> ClickType.SWAP;
            case "throw", "drop" -> ClickType.THROW;
            case "clone", "middle" -> ClickType.CLONE;
            case "pickup_all" -> ClickType.PICKUP_ALL;
            case "quick_craft" -> ClickType.QUICK_CRAFT;
            default -> ClickType.PICKUP;
        };
    }

    private static int getInt(JsonObject o, String key, int def) {
        try { return o.has(key) ? o.get(key).getAsInt() : def; } catch (RuntimeException e) { return def; }
    }

    private static JsonObject fail(JsonObject result, String reason) {
        result.addProperty("accepted", false);
        result.addProperty("applied", false);
        result.addProperty("reason", reason);
        return result;
    }
}
