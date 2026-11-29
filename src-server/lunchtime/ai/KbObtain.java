package lunchtime.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Acquisition routes inferred from jar resources, without loading Minecraft classes. */
final class KbObtain {
    record Route(String kind, String source, Double chance, List<String> conditions) {
        Route {
            conditions = List.copyOf(conditions);
        }

        // Chance is for this route, given its stated non-random conditions.
        static final Comparator<Route> ORDER = Comparator
                .comparing(Route::chance, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparingInt(route -> route.conditions.size())
                .thenComparing(Route::kind)
                .thenComparing(Route::source);
    }
    private static final Pattern RESOURCE = Pattern.compile(
            "^data/([^/]+)/(loot_tables?|loot_modifiers|neoforge/biome_modifier|"
                    + "worldgen/(?:biome|placed_feature|configured_feature)|tags/worldgen/placed_feature)/(.+)\\.json$");
    private final Map<String, JsonObject> tables = new LinkedHashMap<>();
    private final Map<String, JsonObject> modifiers = new LinkedHashMap<>();
    private final Map<String, JsonObject> biomes = new LinkedHashMap<>();
    private final Map<String, JsonElement> biomeFeatures = new LinkedHashMap<>();
    private final Map<String, JsonObject> placed = new HashMap<>();
    private final Map<String, JsonObject> configured = new HashMap<>();
    private final Map<String, Set<String>> placedTags = new HashMap<>();
    private final Set<String> enabledModifiers = new LinkedHashSet<>();

    void indexEntry(String path, InputStream in) {
        var match = RESOURCE.matcher(path);
        if (!match.matches()) return;
        JsonElement json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        if (!json.isJsonObject()) return;
        JsonObject root = json.getAsJsonObject();
        String id = match.group(1) + ":" + match.group(3);
        switch (match.group(2)) {
            case "loot_table", "loot_tables" -> tables.put(id, root);
            case "loot_modifiers" -> {
                if (id.equals("neoforge:global_loot_modifiers")) {
                    if ("true".equals(text(root, "replace"))) enabledModifiers.clear();
                    array(root, "entries").forEach(entry -> enabledModifiers.add(id(text(entry))));
                } else modifiers.put(id, root);
            }
            case "neoforge/biome_modifier" -> biomes.put(id, root);
            case "worldgen/biome" -> biomeFeatures.put(id, root.get("features"));
            case "worldgen/placed_feature" -> placed.put(id, root);
            case "worldgen/configured_feature" -> configured.put(id, root);
            case "tags/worldgen/placed_feature" -> {
                Set<String> values = placedTags.computeIfAbsent(id, key -> new LinkedHashSet<>());
                if ("true".equals(text(root, "replace"))) values.clear();
                array(root, "values").forEach(value -> values.add(KbFacts.tagValue(value)));
            }
        }
    }

    Map<String, List<Route>> routes() {
        Map<String, Set<Route>> found = new HashMap<>();
        BiConsumer<String, Route> add = (item, route) -> {
            if (!item.isEmpty() && (route.chance == null || route.chance > 0)) {
                found.computeIfAbsent(item, key -> new LinkedHashSet<>()).add(route);
            }
        };
        tables.forEach((source, table) -> loot(table, new Gate(), List.of(), new HashSet<>(Set.of(source)),
                (item, gate) -> add.accept(item, gate.route(lootKind(table, source), source))));
        enabledModifiers.forEach(modifier -> modifierRoutes(modifier, add));
        biomes.forEach((source, modifier) -> worldgen(source, modifier, add));
        Map<String, Set<String>> biomesByFeature = new LinkedHashMap<>();
        biomeFeatures.forEach((biome, generationSteps) -> {
            Set<String> features = new LinkedHashSet<>();
            collectFeatureIds(generationSteps, features, new HashSet<>());
            for (String feature : features) {
                biomesByFeature.computeIfAbsent(feature, key -> new LinkedHashSet<>()).add(biome);
            }
        });
        biomesByFeature.forEach((feature, names) ->
                addPlacedRoutes(feature, List.of("生態域 " + String.join("、", names)), add));
        Map<String, List<Route>> result = new HashMap<>();
        found.forEach((item, routes) -> result.put(item, routes.stream().sorted(Route.ORDER).toList()));
        return result;
    }
    /** Keep the first item of every kind, then fill up to limit; original order is preserved. */
    static <T> List<T> diverse(List<T> items, java.util.function.Function<T, String> kind, int limit) {
        boolean[] keep = new boolean[items.size()];
        Set<String> seen = new HashSet<>();
        int kept = 0;
        for (int i = 0; i < items.size() && kept < limit; i++)
            if (seen.add(kind.apply(items.get(i)))) { keep[i] = true; kept++; }
        for (int i = 0; i < items.size() && kept < limit; i++)
            if (!keep[i]) { keep[i] = true; kept++; }
        List<T> out = new ArrayList<>(kept);
        for (int i = 0; i < items.size(); i++) if (keep[i]) out.add(items.get(i));
        return out;
    }
    private static String lootKind(JsonObject table, String source) {
        String type = localType(table, "type");
        for (String kind : List.of("chest", "entity", "block", "archaeology", "gameplay")) {
            String plural = kind.equals("entity") ? "entities" : kind + "s";
            if (type.equals(kind) || source.contains(":" + kind + "/")
                    || source.contains(":" + plural + "/")) return kind;
        }
        return type.endsWith("gift") || source.contains(":gift") ? "gameplay" : "other";
    }
    private static final class Gate {
        Double chance = 1.0;
        final List<String> conditions = new ArrayList<>();

        Gate() {}

        Gate(Gate parent) {
            chance = parent.chance;
            conditions.addAll(parent.conditions);
        }

        void multiply(Double probability) {
            if (Double.valueOf(0).equals(chance) || Double.valueOf(0).equals(probability)) chance = 0.0;
            else if (chance == null || probability == null) chance = null;
            else chance *= probability;
        }

        void readConditions(JsonObject node) {
            for (JsonElement value : array(node, "conditions")) {
                JsonObject condition = object(value);
                String type = localType(condition, "condition");
                switch (type) {
                    case "random_chance" -> {
                        Double probability = number(condition.get("chance"));
                        multiply(probability);
                        conditions.add(value.toString());
                    }
                    case "killed_by_player", "match_tool", "block_state_property",
                            "neoforge:loot_table_id", "entity_properties", "location_check" -> conditions.add(value.toString());
                    case "table_bonus" -> {
                        conditions.add("依附魔等級（從 0 起）的機率 " + value);
                        multiply(null);
                    }
                    default -> {
                        conditions.add(value.toString());
                        multiply(null);
                    }
                }
            }
            if (node.has("neoforge:conditions")) {
                conditions.add("載入條件 " + node.get("neoforge:conditions"));
            }
        }

        Route route(String kind, String source) {
            return new Route(kind, source, chance, conditions);
        }
    }

    private void loot(JsonObject table, Gate outer, List<JsonObject> outerFunctions, Set<String> stack,
                      BiConsumer<String, Gate> add) {
        List<JsonObject> tableFunctions = functions(table, outerFunctions);
        for (JsonElement value : array(table, "pools")) {
            JsonObject pool = object(value);
            Gate poolGate = new Gate(outer);
            poolGate.readConditions(pool);
            JsonArray entries = array(pool, "entries");
            Double rolls = constant(pool.get("rolls"));
            Double bonus = pool.has("bonus_rolls") ? constant(pool.get("bonus_rolls")) : Double.valueOf(0);
            Double weight = totalWeight(entries);
            for (JsonElement entryValue : entries) {
                JsonObject entry = object(entryValue);
                Gate selection = new Gate();
                if (weight != null) selection.multiply(weight > 0 ? weight(entry) / weight : 0);
                else if (entries.size() != 1 || quality(entry) != 0) selection.multiply(null);
                entry(entry, selection, functions(pool, tableFunctions), stack, (item, perRoll) -> {
                    Gate gate = new Gate(poolGate);
                    gate.conditions.addAll(perRoll.conditions);
                    if (rolls != null && rolls < 1 && Double.valueOf(0).equals(bonus)) return;
                    if (rolls == null || bonus == null || bonus != 0) {
                        gate.conditions.add("抽取次數 " + pool.get("rolls")
                                + (pool.has("bonus_rolls") ? "；額外抽取 " + pool.get("bonus_rolls") : ""));
                        gate.multiply(null);
                    } else if (perRoll.chance != null) {
                        gate.multiply(1 - Math.pow(1 - perRoll.chance, Math.max(0, Math.floor(rolls))));
                    } else gate.multiply(null);
                    add.accept(item, gate);
                });
            }
        }
    }

    private void entry(JsonObject entry, Gate parent, List<JsonObject> outerFunctions, Set<String> stack,
                       BiConsumer<String, Gate> add) {
        Gate gate = new Gate(parent);
        gate.readConditions(entry);
        if (simpleEntry(entry) && quality(entry) != 0) gate.multiply(null);
        else if (simpleEntry(entry) && weight(entry) == 0) gate.multiply(0.0);
        List<JsonObject> functions = functions(entry, outerFunctions);
        switch (localType(entry, "type")) {
            case "item" -> {
                applyFunctions(functions, gate);
                String name = text(entry, "name");
                add.accept(id(name.isEmpty() ? text(entry, "id") : name), gate);
            }
            case "loot_table" -> {
                JsonElement ref = entry.has("value") ? entry.get("value") : entry.get("name");
                String tableId = id(text(ref));
                if (object(ref).has("pools")) loot(object(ref), gate, functions, stack, add);
                else if (tables.containsKey(tableId) && stack.add(tableId)) {
                    loot(tables.get(tableId), gate, functions, stack, add);
                    stack.remove(tableId);
                }
            }
            case "alternatives", "group", "sequence" -> {
                String type = localType(entry, "type");
                if (!type.equals("alternatives") && array(entry, "children").size() > 1) gate.multiply(null);
                List<String> previous = new ArrayList<>();
                for (JsonElement value : array(entry, "children")) {
                    JsonObject child = object(value);
                    Gate branch = new Gate(gate);
                    if (!previous.isEmpty() && !type.equals("group")) {
                        String requirement = type.equals("alternatives") ? "前面的分支皆未通過 " : "前面的分支皆通過 ";
                        branch.conditions.add(requirement + previous);
                        branch.multiply(null);
                    }
                    entry(child, branch, functions, stack, add);
                    if (type.equals("alternatives") && simpleEntry(child)
                            && array(child, "conditions").isEmpty()) break;
                    previous.add(simpleEntry(child) ? array(child, "conditions").toString() : child.toString());
                }
            }
        }
    }
    private static Double totalWeight(JsonArray entries) {
        double total = 0;
        for (JsonElement value : entries) {
            JsonObject entry = object(value);
            if (!simpleEntry(entry) || quality(entry) != 0 || !array(entry, "conditions").isEmpty()) return null;
            total += weight(entry);
        }
        return total;
    }
    private static boolean simpleEntry(JsonObject entry) {
        return switch (localType(entry, "type")) {
            case "item", "empty", "loot_table" -> true;
            default -> false;
        };
    }
    private static double weight(JsonObject entry) {
        Double weight = number(entry.get("weight"));
        return weight == null ? 1 : Math.max(0, weight);
    }
    private static double quality(JsonObject entry) {
        Double quality = number(entry.get("quality"));
        return quality == null ? 0 : quality;
    }
    private static List<JsonObject> functions(JsonObject node, List<JsonObject> outer) {
        List<JsonObject> all = new ArrayList<>();
        array(node, "functions").forEach(function -> all.add(object(function)));
        all.addAll(outer);
        return all;
    }
    private static void applyFunctions(List<JsonObject> functions, Gate gate) {
        Double survives = 1.0;
        for (JsonObject function : functions) {
            switch (localType(function, "function")) {
                case "set_count" -> {
                    JsonElement count = function.get("count");
                    Double min = constant(count);
                    Double max = min;
                    if ("uniform".equals(localType(object(count), "type"))) {
                        min = number(object(count).get("min"));
                        max = number(object(count).get("max"));
                    }
                    boolean conditional = !array(function, "conditions").isEmpty();
                    boolean additive = "true".equals(text(function, "add"));
                    gate.conditions.add((additive ? "增加數量 " : "數量 ") + count
                            + (conditional ? "（若 " + function.get("conditions") + "）" : ""));
                    if (min == null || max == null || min > max || additive && min < 0) survives = null;
                    else if (!additive) {
                        double positive = Math.max(0, Math.floor(max) - Math.max(1, Math.floor(min)) + 1)
                                / (Math.floor(max) - Math.floor(min) + 1);
                        if (!conditional) survives = positive;
                        else if (!Double.valueOf(positive).equals(survives)) survives = null;
                    } else if (!Double.valueOf(1).equals(survives)) survives = null;
                }
                case "explosion_decay", "limit_count" -> {
                    gate.conditions.add(function.toString());
                    survives = null;
                }
                case "apply_bonus", "enchanted_count_increase" -> gate.conditions.add(function.toString());
            }
        }
        gate.multiply(survives);
    }

    private void modifierRoutes(String modifierId, BiConsumer<String, Route> add) {
        JsonObject modifier = modifiers.get(modifierId);
        if (modifier == null) return;
        Gate gate = new Gate();
        gate.readConditions(modifier);
        String source = "全域戰利品表";
        for (JsonElement value : array(modifier, "conditions")) {
            JsonObject condition = object(value);
            if (localType(condition, "condition").equals("neoforge:loot_table_id")) {
                source = id(text(condition, "loot_table_id"));
                gate.conditions.remove(value.toString());
                break;
            }
        }
        gate.conditions.add("修改器 " + modifierId);
        String target = source;
        if (text(modifier, "type").equals("neoforge:add_table")) {
            String ref = id(text(modifier, "table"));
            if (tables.containsKey(ref)) {
                loot(tables.get(ref), gate, List.of(), new HashSet<>(Set.of(ref)),
                        (item, details) -> add.accept(item, details.route("loot_modifier", target)));
            }
        } else {
            // Custom codecs may expose a literal output item; their Java behavior is opaque here.
            for (String field : List.of("item", "addition", "result")) {
                JsonElement value = modifier.get(field);
                String item = text(value);
                if (item.isEmpty()) item = text(object(value), "id");
                if (item.isEmpty()) item = text(object(value), "item");
                if (item.isEmpty()) continue;
                gate.chance = null;
                gate.conditions.add("推測輸出，類型 " + text(modifier, "type"));
                add.accept(id(item), gate.route("loot_modifier", target));
                break;
            }
        }
    }

    private void worldgen(String source, JsonObject modifier, BiConsumer<String, Route> add) {
        if (!text(modifier, "type").equals("neoforge:add_features")) return;
        Set<String> features = new LinkedHashSet<>();
        collectFeatureIds(modifier.get("features"), features, new HashSet<>());
        for (String feature : features) {
            List<String> conditions = new ArrayList<>();
            conditions.add("生態域 " + modifier.get("biomes"));
            conditions.add("生態域修改器 " + source);
            if (modifier.has("neoforge:conditions")) conditions.add("載入條件 " + modifier.get("neoforge:conditions"));
            addPlacedRoutes(feature, conditions, add);
        }
    }

    private void addPlacedRoutes(String feature, List<String> conditions, BiConsumer<String, Route> add) {
        placedFeature(placed.get(feature), conditions, new HashSet<>(),
                (block, details) -> add.accept(block, new Route("worldgen", feature, null, details)));
    }

    private void collectFeatureIds(JsonElement holder, Set<String> features, Set<String> tags) {
        if (holder != null && holder.isJsonArray()) {
            holder.getAsJsonArray().forEach(value -> collectFeatureIds(value, features, tags));
        } else {
            String value = KbFacts.tagValue(holder);
            if (value.startsWith("#")) {
                String tag = id(value.substring(1));
                if (tags.add(tag)) {
                    placedTags.getOrDefault(tag, Set.of()).forEach(member ->
                            collectFeatureIds(new JsonPrimitive(member), features, tags));
                }
            } else if (!value.isEmpty()) features.add(id(value));
        }
    }

    private void placedFeature(JsonObject placement, List<String> outer, Set<String> stack,
                               BiConsumer<String, List<String>> add) {
        if (placement == null || !placement.has("feature")) return;
        List<String> conditions = new ArrayList<>(outer);
        for (JsonElement value : array(placement, "placement")) {
            JsonObject rule = object(value);
            switch (localType(rule, "type")) {
                case "height_range" -> conditions.add("高度 " + rule.get("height"));
                case "heightmap" -> conditions.add("高度圖 " + text(rule, "heightmap"));
            }
        }
        JsonElement feature = placement.get("feature");
        String ref = id(text(feature));
        if (ref.isEmpty()) configuredFeature(object(feature), conditions, stack, add);
        else if (configured.containsKey(ref) && stack.add(ref)) {
            configuredFeature(configured.get(ref), conditions, stack, add);
            stack.remove(ref);
        }
    }

    private void configuredFeature(JsonObject feature, List<String> conditions, Set<String> stack,
                                   BiConsumer<String, List<String>> add) {
        JsonObject config = object(feature.get("config"));
        for (String field : List.of("state", "to_place", "state_provider", "block_provider",
                "trunk_provider", "foliage_provider", "dirt_provider", "flower_provider")) {
            generatedStates(config.get(field), block -> add.accept(block, conditions));
        }
        for (JsonElement target : array(config, "targets")) {
            generatedStates(object(target).get("state"), block -> add.accept(block, conditions));
        }
        for (String field : List.of("feature", "feature_true", "feature_false", "default")) {
            nestedPlacement(config.get(field), conditions, stack, add);
        }
        for (JsonElement child : array(config, "features")) {
            JsonElement ref = object(child).get("feature");
            nestedPlacement(ref == null || object(child).has("placement") ? child : ref, conditions, stack, add);
        }
    }

    private void nestedPlacement(JsonElement child, List<String> conditions, Set<String> stack,
                                 BiConsumer<String, List<String>> add) {
        String ref = id(text(child));
        if (ref.isEmpty()) placedFeature(object(child), conditions, stack, add);
        else if (placed.containsKey(ref) && stack.add("placed/" + ref)) {
            placedFeature(placed.get(ref), conditions, stack, add);
            stack.remove("placed/" + ref);
        }
    }
    private static void generatedStates(JsonElement value, Consumer<String> add) {
        if (value == null) return;
        if (value.isJsonArray()) {
            value.getAsJsonArray().forEach(child -> generatedStates(child, add));
            return;
        }
        JsonObject node = object(value);
        String name = id(text(node, "Name"));
        if (!name.isEmpty() && !name.equals("minecraft:air")) add.accept(name);
        for (String field : List.of("state", "states", "entries", "data", "source", "fallback", "rules", "provider")) {
            generatedStates(node.get(field), add);
        }
    }
    private static String id(String value) {
        return value.isEmpty() || value.contains(":") ? value : "minecraft:" + value;
    }
    private static String localType(JsonObject object, String field) {
        String value = text(object, field);
        return value.startsWith("minecraft:") ? value.substring("minecraft:".length()) : value;
    }
    private static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }
    private static JsonArray array(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }
    private static String text(JsonObject object, String field) {
        return text(object.get(field));
    }
    private static String text(JsonElement value) {
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }
    private static Double constant(JsonElement value) {
        JsonObject provider = object(value);
        return "constant".equals(localType(provider, "type")) ? number(provider.get("value")) : number(value);
    }
    private static Double number(JsonElement value) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            double number = value.getAsDouble();
            if (Double.isFinite(number)) return number;
        }
        return null;
    }
}
