package dev.buninsil.nexusbuddy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class RegistryIndex {
    private RegistryIndex() {}

    public static JsonObject query(Minecraft mc, String text, int limit) {
        JsonObject out = new JsonObject();
        String needle = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        int max = clampLimit(limit);
        JsonArray blocks = new JsonArray();
        JsonArray items = new JsonArray();
        JsonArray entities = new JsonArray();
        Set<String> namespaces = new LinkedHashSet<>();

        BuiltInRegistries.BLOCK.keySet().forEach(id -> namespaces.add(id.getNamespace()));
        BuiltInRegistries.ITEM.keySet().forEach(id -> namespaces.add(id.getNamespace()));
        BuiltInRegistries.ENTITY_TYPE.keySet().forEach(id -> namespaces.add(id.getNamespace()));

        for (ResourceLocation id : BuiltInRegistries.BLOCK.keySet()) {
            if (blocks.size() >= max) break;
            String s = id.toString();
            String name = BuiltInRegistries.BLOCK.get(id).getName().getString();
            if (matches(needle, s, name)) {
                JsonObject o = new JsonObject();
                o.addProperty("id", s);
                o.addProperty("name", name);
                blocks.add(o);
            }
        }
        for (ResourceLocation id : BuiltInRegistries.ITEM.keySet()) {
            if (items.size() >= max) break;
            String s = id.toString();
            ItemStack stack = BuiltInRegistries.ITEM.get(id).getDefaultInstance();
            String name = stack.isEmpty() ? s : stack.getHoverName().getString();
            if (matches(needle, s, name)) {
                JsonObject o = new JsonObject();
                o.addProperty("id", s);
                o.addProperty("name", name);
                items.add(o);
            }
        }
        for (ResourceLocation id : BuiltInRegistries.ENTITY_TYPE.keySet()) {
            if (entities.size() >= max) break;
            String s = id.toString();
            String name = BuiltInRegistries.ENTITY_TYPE.get(id).getDescription().getString();
            if (matches(needle, s, name)) {
                JsonObject o = new JsonObject();
                o.addProperty("id", s);
                o.addProperty("name", name);
                entities.add(o);
            }
        }
        out.addProperty("query", needle);
        out.add("blocks", blocks);
        out.add("items", items);
        out.add("entities", entities);
        JsonArray ns = new JsonArray();
        for (String n : namespaces) ns.add(n);
        out.add("namespaces", ns);
        out.addProperty("namespaceCount", namespaces.size());
        return out;
    }

    public static JsonObject mods(Minecraft mc, int limit) {
        JsonObject out = new JsonObject();
        Set<String> namespaces = new LinkedHashSet<>();
        BuiltInRegistries.BLOCK.keySet().forEach(id -> namespaces.add(id.getNamespace()));
        BuiltInRegistries.ITEM.keySet().forEach(id -> namespaces.add(id.getNamespace()));
        BuiltInRegistries.ENTITY_TYPE.keySet().forEach(id -> namespaces.add(id.getNamespace()));
        JsonArray arr = new JsonArray();
        int max = clampLimit(limit);
        for (String ns : namespaces) {
            if (arr.size() >= max) break;
            JsonObject o = new JsonObject();
            o.addProperty("namespace", ns);
            o.addProperty("blockCount", countNamespace(BuiltInRegistries.BLOCK.keySet(), ns));
            o.addProperty("itemCount", countNamespace(BuiltInRegistries.ITEM.keySet(), ns));
            o.addProperty("entityCount", countNamespace(BuiltInRegistries.ENTITY_TYPE.keySet(), ns));
            arr.add(o);
        }
        out.add("mods", arr);
        out.addProperty("count", namespaces.size());
        try {
            Class<?> modList = Class.forName("net.neoforged.fml.ModList");
            Object instance = modList.getMethod("get").invoke(null);
            Object loaded = modList.getMethod("getMods").invoke(instance);
            if (loaded instanceof Collection<?> c) out.addProperty("loadedModCount", c.size());
        } catch (Throwable ignored) {
            // Registry namespaces are still useful without ModList reflection.
        }
        return out;
    }

    public static JsonObject recipes(Minecraft mc, String itemId, int limit) {
        JsonObject out = new JsonObject();
        out.addProperty("item", itemId == null ? "" : itemId);
        JsonArray arr = new JsonArray();
        out.add("recipes", arr);
        if (mc.level == null) {
            out.addProperty("error", "not in a world");
            return out;
        }
        String needle = itemId == null ? "" : itemId.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            out.addProperty("error", "item id is required");
            return out;
        }
        int max = clampLimit(limit);
        RecipeManager manager = mc.level.getRecipeManager();
        try {
            Collection<RecipeHolder<?>> holders = getAllRecipeHolders(manager);
            for (RecipeHolder<?> holder : holders) {
                if (arr.size() >= max) break;
                Recipe<?> recipe = holder.value();
                ItemStack result = safeResult(recipe, mc);
                if (result.isEmpty()) continue;
                ResourceLocation resultId = BuiltInRegistries.ITEM.getKey(result.getItem());
                String resultStr = resultId.toString();
                String resultName = result.getHoverName().getString();
                if (!matches(needle, resultStr, resultName)) continue;

                JsonObject r = new JsonObject();
                r.addProperty("id", holder.id().toString());
                r.addProperty("type", recipe.getType() == null ? "" : String.valueOf(BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType())));
                r.addProperty("resultId", resultStr);
                r.addProperty("resultName", resultName);
                r.addProperty("resultCount", result.getCount());
                r.addProperty("serializer", safeSerializerId(recipe));

                JsonArray ingredients = new JsonArray();
                try {
                    for (Ingredient ing : recipe.getIngredients()) {
                        if (ing.isEmpty()) continue;
                        JsonArray options = new JsonArray();
                        for (ItemStack stack : ing.getItems()) {
                            if (stack.isEmpty()) continue;
                            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                            if (id != null) options.add(id.toString());
                            if (options.size() >= 12) break;
                        }
                        if (!options.isEmpty()) ingredients.add(options);
                    }
                } catch (Throwable t) {
                    r.addProperty("ingredientsError", String.valueOf(t.getClass().getSimpleName()));
                }
                r.add("ingredients", ingredients);
                r.addProperty("special", recipe.isSpecial());
                arr.add(r);
            }
        } catch (Throwable t) {
            out.addProperty("error", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
        }
        out.addProperty("count", arr.size());
        return out;
    }

    private static Collection<RecipeHolder<?>> getAllRecipeHolders(RecipeManager manager) throws Exception {
        for (String name : new String[]{"getRecipes", "getAllRecipesFor", "getOrderedRecipes"}) {
            // getAllRecipesFor needs type; skip it here.
        }
        Method m = manager.getClass().getMethod("getRecipes");
        Object value = m.invoke(manager);
        Collection<RecipeHolder<?>> out = new ArrayList<>();
        collectRecipeHolders(value, out, 0);
        if (!out.isEmpty()) return out;
        // Fallback: try any no-arg method returning collection/map with RecipeHolder values.
        for (Method method : manager.getClass().getMethods()) {
            if (method.getParameterCount() != 0) continue;
            if (!"getRecipes".equals(method.getName()) && !method.getName().toLowerCase(Locale.ROOT).contains("recipe")) continue;
            try {
                Object v = method.invoke(manager);
                collectRecipeHolders(v, out, 0);
                if (!out.isEmpty()) return out;
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void collectRecipeHolders(Object value, Collection<RecipeHolder<?>> out, int depth) {
        if (value == null || depth > 3) return;
        if (value instanceof RecipeHolder<?> holder) {
            out.add(holder);
            return;
        }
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
            // 1.21.1 Recipe has getResultItem(HolderLookup.Provider) in many mappings; try common signatures reflectively.
            for (Method method : recipe.getClass().getMethods()) {
                String name = method.getName();
                if (!name.equals("getResultItem") && !name.equals("getResult")) continue;
                if (method.getParameterCount() == 1) {
                    Object reg = mc.level.registryAccess();
                    Object r = method.invoke(recipe, reg);
                    if (r instanceof ItemStack stack) return stack;
                }
                if (method.getParameterCount() == 0) {
                    Object r = method.invoke(recipe);
                    if (r instanceof ItemStack stack) return stack;
                }
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }

    private static String safeSerializerId(Recipe<?> recipe) {
        try {
            ResourceLocation id = BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer());
            return id == null ? "" : id.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean matches(String needle, String id, String name) {
        if (needle.isEmpty()) return true;
        return id.toLowerCase(Locale.ROOT).contains(needle)
                || (name != null && name.toLowerCase(Locale.ROOT).contains(needle));
    }

    private static int countNamespace(Iterable<ResourceLocation> ids, String ns) {
        int c = 0;
        for (ResourceLocation id : ids) if (ns.equals(id.getNamespace())) c++;
        return c;
    }

    private static int clampLimit(int limit) {
        if (limit <= 0) return 20;
        return Math.min(limit, 200);
    }
}
