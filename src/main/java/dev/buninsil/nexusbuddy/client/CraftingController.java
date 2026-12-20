package dev.buninsil.nexusbuddy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public final class CraftingController {
    private CraftingController() {}

    public static JsonObject execute(Minecraft mc, JsonObject action) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "craft");
        LocalPlayer player = mc.player;
        if (mc.level == null || player == null || mc.gameMode == null) {
            result.addProperty("accepted", false);
            result.addProperty("applied", false);
            result.addProperty("reason", "player not in world");
            return result;
        }
        String wantedItem = action.has("item") ? action.get("item").getAsString().trim() : "";
        String wantedRecipe = action.has("recipe") ? action.get("recipe").getAsString().trim() : "";
        int count = Math.max(1, Math.min(64, action.has("count") ? action.get("count").getAsInt() : 1));
        if (wantedItem.isEmpty() && wantedRecipe.isEmpty()) {
            result.addProperty("accepted", false);
            result.addProperty("applied", false);
            result.addProperty("reason", "craft requires item or recipe");
            return result;
        }
        try {
            RecipeHolder<?> holder = findRecipe(mc, wantedItem, wantedRecipe);
            if (holder == null) {
                result.addProperty("accepted", false);
                result.addProperty("applied", false);
                result.addProperty("reason", "recipe not found for " + (wantedRecipe.isEmpty() ? wantedItem : wantedRecipe));
                return result;
            }
            Recipe<?> recipe = holder.value();
            ItemStack recipeResult = safeResult(recipe, mc);
            result.addProperty("recipeId", holder.id().toString());
            result.addProperty("recipeSerializer", safeSerializerId(recipe));
            result.addProperty("resultId", recipeResult.isEmpty() ? "" : String.valueOf(BuiltInRegistries.ITEM.getKey(recipeResult.getItem())));
            result.addProperty("resultName", recipeResult.isEmpty() ? "" : recipeResult.getHoverName().getString());
            result.addProperty("special", recipe.isSpecial());

            List<Ingredient> ingredients = recipe.getIngredients();
            JsonArray ingJson = new JsonArray();
            for (Ingredient ing : ingredients) {
                if (ing.isEmpty()) continue;
                JsonArray opts = new JsonArray();
                for (ItemStack st : ing.getItems()) {
                    if (st.isEmpty()) continue;
                    opts.add(String.valueOf(BuiltInRegistries.ITEM.getKey(st.getItem())));
                    if (opts.size() >= 8) break;
                }
                ingJson.add(opts);
            }
            result.add("ingredients", ingJson);

            if (recipe.isSpecial() || ingredients.isEmpty() && !isSimpleSingleResult(recipeResult)) {
                result.addProperty("accepted", false);
                result.addProperty("applied", false);
                result.addProperty("reason", "recipe is special/modded and cannot be executed in vanilla crafting grid; use machine/container actions");
                return result;
            }
            // Heuristic: recipes with >4 ingredients need 3x3 grid.
            boolean needs3x3 = ingredients.size() > 4 || looksShaped3x3(recipe);
            if (needs3x3 && !(player.containerMenu instanceof CraftingMenu)) {
                result.addProperty("accepted", false);
                result.addProperty("applied", false);
                result.addProperty("reason", "recipe needs 3x3 crafting table; open a crafting table first");
                result.addProperty("needs3x3", true);
                return result;
            }
            if (!needs3x3 && !(player.containerMenu instanceof InventoryMenu) && !(player.containerMenu instanceof CraftingMenu)) {
                // try to close unknown container and use inventory
                player.closeContainer();
                mc.setScreen(new InventoryScreen(player));
            }

            Grid grid = gridFor(player);
            if (grid == null) {
                result.addProperty("accepted", false);
                result.addProperty("applied", false);
                result.addProperty("reason", "no supported crafting grid is open");
                return result;
            }
            if (needs3x3 && grid.size < 9) {
                result.addProperty("accepted", false);
                result.addProperty("applied", false);
                result.addProperty("reason", "open crafting table required (3x3)");
                return result;
            }

            int crafted = 0;
            int before = countItem(player, recipeResult);
            for (int i = 0; i < count; i++) {
                clearGrid(mc, player, grid);
                List<Integer> missing = placeIngredients(mc, player, grid, ingredients);
                if (!missing.isEmpty()) {
                    result.addProperty("accepted", crafted > 0);
                    result.addProperty("applied", crafted > 0);
                    result.addProperty("reason", "missing ingredients for recipe");
                    result.addProperty("missingCount", missing.size());
                    break;
                }
                // pick result
                ItemStack beforeCarry = player.containerMenu.getCarried().copy();
                ItemStack beforeResult = player.containerMenu.getSlot(grid.resultSlot).getItem().copy();
                if (beforeResult.isEmpty()) {
                    result.addProperty("accepted", crafted > 0);
                    result.addProperty("applied", crafted > 0);
                    result.addProperty("reason", "crafting result slot is empty after placing ingredients (recipe/placement mismatch)");
                    clearGrid(mc, player, grid);
                    break;
                }
                mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, grid.resultSlot, 0, ClickType.QUICK_MOVE, player);
                int after = countItem(player, recipeResult);
                if (after <= before + crafted) {
                    // try pickup fallback
                    mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, grid.resultSlot, 0, ClickType.PICKUP, player);
                    // put into first empty/hotbar slot
                    int target = findPlaceForCarry(player, grid);
                    if (target >= 0) {
                        mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, target, 0, ClickType.PICKUP, player);
                    }
                    after = countItem(player, recipeResult);
                }
                if (after <= before + crafted) {
                    result.addProperty("accepted", crafted > 0);
                    result.addProperty("applied", crafted > 0);
                    result.addProperty("reason", "result was not transferred to inventory; crafting not verified");
                    result.addProperty("resultSlotBefore", beforeResult.getCount() + "x " + String.valueOf(BuiltInRegistries.ITEM.getKey(beforeResult.getItem())));
                    break;
                }
                crafted++;
            }
            int afterTotal = countItem(player, recipeResult);
            result.addProperty("craftedCount", crafted);
            result.addProperty("resultCountBefore", before);
            result.addProperty("resultCountAfter", afterTotal);
            result.addProperty("verified", afterTotal > before);
            if (!result.has("accepted")) {
                result.addProperty("accepted", crafted > 0);
                result.addProperty("applied", crafted > 0);
                if (crafted == 0) result.addProperty("reason", "no items crafted");
            }
            result.add("inventory", InventoryController.snapshot(player));
            return result;
        } catch (Throwable t) {
            result.addProperty("accepted", false);
            result.addProperty("applied", false);
            result.addProperty("reason", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
            return result;
        }
    }

    private static RecipeHolder<?> findRecipe(Minecraft mc, String wantedItem, String wantedRecipe) throws Exception {
        RecipeManager manager = mc.level.getRecipeManager();
        Collection<RecipeHolder<?>> holders = getAllRecipeHolders(manager);
        RecipeHolder<?> byId = null;
        RecipeHolder<?> byItem = null;
        for (RecipeHolder<?> holder : holders) {
            ResourceLocation id = holder.id();
            if (!wantedRecipe.isEmpty() && id.toString().equals(wantedRecipe)) {
                byId = holder;
                break;
            }
            if (!wantedItem.isEmpty()) {
                ItemStack result = safeResult(holder.value(), mc);
                if (result.isEmpty()) continue;
                String rid = String.valueOf(BuiltInRegistries.ITEM.getKey(result.getItem()));
                String name = result.getHoverName().getString();
                if (matches(wantedItem, rid, name)) {
                    if (byItem == null || (!holder.value().isSpecial() && byItem.value().isSpecial())) byItem = holder;
                }
            }
        }
        return byId != null ? byId : byItem;
    }

    private static Collection<RecipeHolder<?>> getAllRecipeHolders(RecipeManager manager) throws Exception {
        Method m = manager.getClass().getMethod("getRecipes");
        Object value = m.invoke(manager);
        List<RecipeHolder<?>> out = new ArrayList<>();
        collectRecipeHolders(value, out, 0);
        if (!out.isEmpty()) return out;
        for (Method method : manager.getClass().getMethods()) {
            if (method.getParameterCount() != 0) continue;
            if (!method.getName().toLowerCase(Locale.ROOT).contains("recipe")) continue;
            try {
                Object v = method.invoke(manager);
                collectRecipeHolders(v, out, 0);
                if (!out.isEmpty()) return out;
            } catch (Throwable ignored) { }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void collectRecipeHolders(Object value, Collection<RecipeHolder<?>> out, int depth) {
        if (value == null || depth > 3) return;
        if (value instanceof RecipeHolder<?> holder) { out.add(holder); return; }
        if (value instanceof Collection<?> collection) {
            for (Object item : collection) collectRecipeHolders(item, out, depth + 1);
            return;
        }
        if (value instanceof java.util.Map<?, ?> map) {
            for (Object item : map.values()) collectRecipeHolders(item, out, depth + 1);
        }
    }

    private static ItemStack safeResult(Recipe<?> recipe, Minecraft mc) {
        try {
            for (Method method : recipe.getClass().getMethods()) {
                String name = method.getName();
                if (!name.equals("getResultItem") && !name.equals("getResult")) continue;
                if (method.getParameterCount() == 1) {
                    Object r = method.invoke(recipe, mc.level.registryAccess());
                    if (r instanceof ItemStack stack) return stack;
                }
                if (method.getParameterCount() == 0) {
                    Object r = method.invoke(recipe);
                    if (r instanceof ItemStack stack) return stack;
                }
            }
        } catch (Throwable ignored) { }
        return ItemStack.EMPTY;
    }

    private static String safeSerializerId(Recipe<?> recipe) {
        try {
            ResourceLocation id = BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer());
            return id == null ? "" : id.toString();
        } catch (Throwable ignored) { return ""; }
    }

    private static boolean looksShaped3x3(Recipe<?> recipe) {
        try {
            for (Method m : recipe.getClass().getMethods()) {
                if (m.getParameterCount() != 0) continue;
                if (m.getName().equals("getWidth") || m.getName().equals("getHeight")) {
                    Object v = m.invoke(recipe);
                    if (v instanceof Integer i && i > 2) return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static boolean isSimpleSingleResult(ItemStack stack) {
        return stack != null && !stack.isEmpty();
    }

    private static Grid gridFor(LocalPlayer player) {
        if (player.containerMenu instanceof CraftingMenu) {
            return new Grid(0, 1, 9); // result 0, 3x3 starts at 1
        }
        if (player.containerMenu instanceof InventoryMenu) {
            return new Grid(0, 1, 4); // result 0, 2x2 starts at 1
        }
        return null;
    }

    private static void clearGrid(Minecraft mc, LocalPlayer player, Grid grid) {
        for (int i = 0; i < grid.size; i++) {
            int slot = grid.inputStart + i;
            ItemStack stack = player.containerMenu.getSlot(slot).getItem();
            if (stack.isEmpty()) continue;
            mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, slot, 0, ClickType.QUICK_MOVE, player);
        }
        // clear carried
        if (!player.containerMenu.getCarried().isEmpty()) {
            int target = findPlaceForCarry(player, grid);
            if (target >= 0) mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, target, 0, ClickType.PICKUP, player);
        }
    }

    private static List<Integer> placeIngredients(Minecraft mc, LocalPlayer player, Grid grid, List<Ingredient> ingredients) {
        List<Integer> missing = new ArrayList<>();
        // Build a copy of available counts by slot id for rough validation.
        int placed = 0;
        for (Ingredient ing : ingredients) {
            if (ing.isEmpty()) continue;
            if (placed >= grid.size) { missing.add(placed); continue; }
            int source = findSourceSlot(player, grid, ing);
            if (source < 0) { missing.add(placed); placed++; continue; }
            int target = grid.inputStart + placed;
            // pickup one from source, place one into target, return rest
            mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, source, 0, ClickType.PICKUP, player);
            mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, target, 1, ClickType.PICKUP, player); // right click places one
            if (!player.containerMenu.getCarried().isEmpty()) {
                // put remainder back to source or any free slot
                mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, source, 0, ClickType.PICKUP, player);
                if (!player.containerMenu.getCarried().isEmpty()) {
                    int dump = findPlaceForCarry(player, grid);
                    if (dump >= 0) mc.gameMode.handleInventoryMouseClick(player.containerMenu.containerId, dump, 0, ClickType.PICKUP, player);
                }
            }
            // verify placed
            if (player.containerMenu.getSlot(target).getItem().isEmpty()) {
                // fallback: try full stack move then take back not possible; mark missing
                missing.add(placed);
            }
            placed++;
        }
        return missing;
    }

    private static int findSourceSlot(LocalPlayer player, Grid grid, Ingredient ing) {
        // prefer main inventory/hotbar, not crafting grid/result/armor.
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < player.containerMenu.slots.size(); i++) {
            if (i == grid.resultSlot) continue;
            if (i >= grid.inputStart && i < grid.inputStart + grid.size) continue;
            if (isArmorOrOffhand(player, i)) continue;
            ItemStack stack = player.containerMenu.slots.get(i).getItem();
            if (stack.isEmpty()) continue;
            if (ing.test(stack)) candidates.add(i);
        }
        // prefer non-hotbar first to keep selected item stable, then hotbar
        candidates.sort(Comparator.comparingInt(i -> (i >= 36 && i <= 44) ? 1 : 0));
        return candidates.isEmpty() ? -1 : candidates.get(0);
    }

    private static boolean isArmorOrOffhand(LocalPlayer player, int slotIndex) {
        if (player.containerMenu instanceof InventoryMenu) {
            return (slotIndex >= 5 && slotIndex <= 8) || slotIndex == 45;
        }
        return false;
    }

    private static int findPlaceForCarry(LocalPlayer player, Grid grid) {
        ItemStack carried = player.containerMenu.getCarried();
        if (carried.isEmpty()) return -1;
        // first try stackable existing
        for (int i = 0; i < player.containerMenu.slots.size(); i++) {
            if (i == grid.resultSlot || (i >= grid.inputStart && i < grid.inputStart + grid.size)) continue;
            ItemStack st = player.containerMenu.slots.get(i).getItem();
            if (!st.isEmpty() && ItemStack.isSameItemSameComponents(st, carried) && st.getCount() < st.getMaxStackSize()) return i;
        }
        for (int i = 0; i < player.containerMenu.slots.size(); i++) {
            if (i == grid.resultSlot || (i >= grid.inputStart && i < grid.inputStart + grid.size)) continue;
            if (player.containerMenu.slots.get(i).getItem().isEmpty()) return i;
        }
        return -1;
    }

    private static int countItem(LocalPlayer player, ItemStack result) {
        if (result == null || result.isEmpty()) return 0;
        int total = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack st = player.getInventory().getItem(i);
            if (!st.isEmpty() && ItemStack.isSameItem(st, result)) total += st.getCount();
        }
        // also count carried
        ItemStack carried = player.containerMenu.getCarried();
        if (!carried.isEmpty() && ItemStack.isSameItem(carried, result)) total += carried.getCount();
        return total;
    }

    private static boolean matches(String needleRaw, String id, String name) {
        String needle = needleRaw.toLowerCase(Locale.ROOT);
        String idL = id.toLowerCase(Locale.ROOT);
        String nameL = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return idL.equals(needle) || idL.endsWith(":" + needle) || idL.contains(needle) || nameL.contains(needle);
    }

    private static final class Grid {
        final int resultSlot;
        final int inputStart;
        final int size;
        Grid(int resultSlot, int inputStart, int size) {
            this.resultSlot = resultSlot;
            this.inputStart = inputStart;
            this.size = size;
        }
    }
}
