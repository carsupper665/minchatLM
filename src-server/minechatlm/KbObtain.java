package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class KbObtain {
    static final Pattern PATH = Pattern.compile("data/([^/]+)/(loot_tables?|loot_modifiers|neoforge/biome_modifier"
            + "|(?:tags/)?worldgen/(?:biome|placed_feature)|worldgen/configured_feature)/(.+)\\.json");
    private static final JsonArray EMPTY = new JsonArray();
    private static final Set<String> NON_RESTRICTIVE = Set.of(
            "時運加成", "掠奪加成", "附魔加成", "爆炸衰減", "需在爆炸後存留");
    private static final List<String> DECORATION_STEPS = List.of("raw_generation", "lakes", "local_modifications",
            "underground_structures", "surface_structures", "strongholds", "underground_ores",
            "underground_decoration", "fluid_springs", "vegetal_decoration", "top_layer_modification");
    private final Map<String, JsonObject> tables = new LinkedHashMap<>(), modifiers = new HashMap<>();
    private final Set<String> enabled = new LinkedHashSet<>();
    private final Map<String, Map<String, JsonObject>> worldgen = new HashMap<>();
    private final Map<String, List<JsonElement>> worldgenTags = new HashMap<>();
    private final Set<String> replacedWorldgenTags = new LinkedHashSet<>();

    static final class Drop {
        final String kind, source, table;
        final boolean random;
        final List<String> conditions;

        Drop(String kind, String source, String table, boolean random, List<String> conditions) {
            this.kind = kind;
            this.source = source;
            this.table = table;
            this.random = random;
            this.conditions = List.copyOf(new LinkedHashSet<>(conditions));
        }
    }

    void index(String path, JsonObject json) {
        var match = PATH.matcher(path);
        if (!match.matches()) return;
        String id = match.group(1) + ":" + match.group(3);
        String registry = match.group(2);
        if (registry.startsWith("tags/")) {
            String tag = registry.substring(5) + "/" + id;
            // The index reads mods before built-ins and keeps the first resource on conflicts.
            if (replacedWorldgenTags.contains(tag)) return;
            var values = worldgenTags.computeIfAbsent(tag, k -> new ArrayList<>());
            values.addAll(array(json, "values").asList());
            if (text(json, "replace").equals("true")) replacedWorldgenTags.add(tag);
        } else if (registry.contains("/")) {
            worldgen.computeIfAbsent(registry, k -> new LinkedHashMap<>()).putIfAbsent(id, json);
        } else if (!registry.equals("loot_modifiers")) tables.putIfAbsent(id, json);
        else if (id.equals("neoforge:global_loot_modifiers")) {
            if (text(json, "replace").equals("true")) enabled.clear();
            for (var entry : array(json, "entries")) if (entry.isJsonPrimitive()) enabled.add(id(entry.getAsString()));
        } else modifiers.putIfAbsent(id, json);
    }

    Map<String, List<Drop>> drainDrops() {
        Map<String, List<Drop>> result = new HashMap<>();
        tables.forEach((table, json) -> walk(json, kind(table, json), table, table, List.of(), false, Set.of(table), result));
        for (String source : enabled) {
            JsonObject modifier = modifiers.get(source);
            if (modifier == null) continue;
            Set<String> targets = new LinkedHashSet<>();
            collectTargets(modifier, targets);
            List<String> conditions = conditions(modifier);
            Set<String> addedTables = new LinkedHashSet<>();
            for (var entry : modifier.entrySet()) {
                if (entry.getKey().equals("type") || !(entry.getValue() instanceof JsonPrimitive p) || !p.isString()) continue;
                String added = id(p.getAsString());
                if (!tables.containsKey(added)) continue;
                // sophisticatedbackpacks:inject_loot names the receiving chest in `loot_table_to_inject_into`.
                String key = entry.getKey().toLowerCase(java.util.Locale.ROOT);
                if (key.contains("into") || key.contains("target")) targets.add(added);
                else addedTables.add(added);
            }
            addedTables.removeAll(targets);
            if (targets.isEmpty()) targets.add("");
            if (addedTables.isEmpty()) conditions.add("推測");
            // One route per target table, so each `table` value can be passed to loot_chances as is.
            for (String table : targets) {
                if (!addedTables.isEmpty()) {
                    for (String added : addedTables) walk(tables.get(added), "glm", source, table, conditions,
                            random(modifier), Set.of(added), result);
                } else for (String key : List.of("item", "output", "result")) {
                    JsonElement value = modifier.get(key);
                    String item = value instanceof JsonObject obj ? text(obj, obj.has("id") ? "id" : "item") : text(modifier, key);
                    add(result, item, "glm", source, table, random(modifier), conditions);
                }
            }
        }
        tables.clear();
        modifiers.clear();
        enabled.clear();
        addWorldgenDrops(result);
        worldgen.clear();
        worldgenTags.clear();
        replacedWorldgenTags.clear();
        return result;
    }

    private void addWorldgenDrops(Map<String, List<Drop>> out) {
        Map<String, Map<String, Set<String>>> byBiome = new LinkedHashMap<>();
        worldgen.getOrDefault("worldgen/biome", Map.of()).forEach((biome, json) -> {
            var steps = byBiome.computeIfAbsent(biome, k -> new LinkedHashMap<>());
            var features = array(json, "features");
            for (int i = 0; i < Math.min(features.size(), DECORATION_STEPS.size()); i++) {
                steps.put(DECORATION_STEPS.get(i), resolveIds("worldgen/placed_feature", features.get(i)));
            }
        });
        var modifiers = worldgen.getOrDefault("neoforge/biome_modifier", Map.of()).values();
        for (String type : List.of("neoforge:add_features", "neoforge:remove_features")) {
            boolean add = type.equals("neoforge:add_features");
            for (var modifier : modifiers) {
                if (!text(modifier, "type").equals(type)) continue;
                var features = resolveIds("worldgen/placed_feature", modifier.get("features"));
                var steps = elements(modifier.get(add ? "step" : "steps"));
                boolean allSteps = !add && !modifier.has("steps");
                for (String biome : resolveIds("worldgen/biome", modifier.get("biomes"))) {
                    var byStep = byBiome.computeIfAbsent(biome, k -> new LinkedHashMap<>());
                    for (String step : DECORATION_STEPS) {
                        if (!allSteps && !steps.contains(new JsonPrimitive(step))) continue;
                        var placed = byStep.computeIfAbsent(step, k -> new LinkedHashSet<>());
                        if (add) placed.addAll(features);
                        else placed.removeAll(features);
                    }
                }
            }
        }
        Map<String, Set<String>> byFeature = new LinkedHashMap<>();
        byBiome.forEach((biome, steps) -> steps.values().forEach(features -> features.forEach(feature ->
                byFeature.computeIfAbsent(feature, k -> new LinkedHashSet<>()).add(biome))));
        var overworld = resolveIds("worldgen/biome", new JsonPrimitive("#minecraft:is_overworld"));
        var placed = worldgen.getOrDefault("worldgen/placed_feature", Map.of());
        byFeature.forEach((source, biomes) -> {
            JsonObject feature = placed.get(source);
            if (feature == null) return;
            boolean inOverworld = overworld.containsAll(biomes);
            List<String> conditions = new ArrayList<>();
            for (var entry : array(feature, "placement")) {
                if (entry instanceof JsonObject placement && id(text(placement, "type")).equals("minecraft:height_range"))
                    conditions.add(heightLabel(object(placement.get("height")), inOverworld));
            }
            conditions.add(biomes.size() <= 5 ? "生態域：" + String.join("、", biomes)
                    : (inOverworld ? "主世界 " : "") + biomes.size() + " 個生態域");
            Set<String> blocks = new LinkedHashSet<>();
            collectBlocks(feature.get("feature"), true, blocks);
            for (String block : blocks) add(out, block, "worldgen", source, "", true, conditions);
        });
    }

    private Set<String> resolveIds(String registry, JsonElement value) {
        Set<String> ids = new LinkedHashSet<>();
        collectIds(registry, elements(value), new LinkedHashSet<>(), ids);
        return ids;
    }

    private void collectIds(String registry, List<JsonElement> entries, Set<String> seen, Set<String> ids) {
        for (var entry : entries) {
            String ref = entry instanceof JsonPrimitive p && p.isString() ? p.getAsString() : text(object(entry), "id");
            if (ref.startsWith("#")) {
                String tag = registry + "/" + id(ref.substring(1));
                if (seen.add(tag)) collectIds(registry, worldgenTags.getOrDefault(tag, List.of()), seen, ids);
            } else if (!ref.isBlank()) ids.add(id(ref));
        }
    }

    private void collectBlocks(JsonElement value, boolean followSelector, Set<String> blocks) {
        JsonObject feature = resource("worldgen/configured_feature", value);
        JsonObject config = object(feature.get("config"));
        switch (id(text(feature, "type"))) {
            case "minecraft:ore", "minecraft:scattered_ore" -> {
                for (var target : array(config, "targets"))
                    blocks.add(id(text(object(object(target).get("state")), "Name")));
            }
            case "minecraft:simple_block" -> {
                JsonObject provider = object(config.get("to_place"));
                if (id(text(provider, "type")).equals("minecraft:simple_state_provider"))
                    blocks.add(id(text(object(provider.get("state")), "Name")));
            }
            case "minecraft:random_patch" -> {
                if (followSelector) collectPlacedBlocks(config.get("feature"), blocks);
            }
            case "minecraft:random_selector" -> {
                if (!followSelector) return;
                for (var entry : array(config, "features")) {
                    JsonObject choice = object(entry);
                    if (!(choice.get("chance") instanceof JsonPrimitive chance) || !chance.isNumber()) continue;
                    double probability = chance.getAsDouble();
                    if (probability > 0) collectPlacedBlocks(choice.get("feature"), blocks);
                    if (probability >= 1) return;
                }
                collectPlacedBlocks(config.get("default"), blocks);
            }
        }
    }

    private void collectPlacedBlocks(JsonElement value, Set<String> blocks) {
        collectBlocks(resource("worldgen/placed_feature", value).get("feature"), false, blocks);
    }

    private JsonObject resource(String registry, JsonElement value) {
        if (value instanceof JsonPrimitive p && p.isString())
            return worldgen.getOrDefault(registry, Map.of()).getOrDefault(id(p.getAsString()), new JsonObject());
        return object(value);
    }

    private static String heightLabel(JsonObject height, boolean overworld) {
        String type = id(text(height, "type"));
        if (type.isEmpty() || type.equals("minecraft:constant")) {
            Integer y = anchorY(type.isEmpty() ? height : height.get("value"), overworld);
            if (y != null) return "Y " + y;
        }
        if (type.equals("minecraft:uniform") || type.equals("minecraft:trapezoid")) {
            Integer min = anchorY(height.get("min_inclusive"), overworld);
            Integer max = anchorY(height.get("max_inclusive"), overworld);
            if (min != null && max != null) {
                // Diamond's relative range extends below the standard Overworld build height.
                if (overworld) {
                    min = Math.max(-64, min);
                    max = Math.min(319, max);
                }
                if (min <= max) return "Y " + min + "～" + max;
            }
        }
        return "高度規則：" + (type.isEmpty() ? "minecraft:height_range" : type);
    }

    private static Integer anchorY(JsonElement value, boolean overworld) {
        JsonObject anchor = object(value);
        try {
            if (anchor.has("absolute")) return Integer.parseInt(text(anchor, "absolute"));
            if (overworld && anchor.has("above_bottom")) return -64 + Integer.parseInt(text(anchor, "above_bottom"));
            if (overworld && anchor.has("below_top")) return 319 - Integer.parseInt(text(anchor, "below_top"));
        } catch (NumberFormatException ignored) {}
        return null;
    }

    private static List<JsonElement> elements(JsonElement value) {
        if (value == null) return List.of();
        return value instanceof JsonArray a ? a.asList() : List.of(value);
    }

    private static JsonObject object(JsonElement value) {
        return value instanceof JsonObject obj ? obj : new JsonObject();
    }

    private static void collectTargets(JsonObject obj, Set<String> targets) {
        if (text(obj, "condition").equals("neoforge:loot_table_id")) {
            String target = id(text(obj, "loot_table_id"));
            if (!target.isEmpty()) targets.add(target);
        }
        for (String key : List.of("conditions", "terms"))
            for (var el : array(obj, key)) if (el instanceof JsonObject child) collectTargets(child, targets);
    }

    private void walk(JsonObject node, String kind, String source, String table, List<String> inherited,
                      boolean random, Set<String> seen, Map<String, List<Drop>> out) {
        List<String> conditions = new ArrayList<>(inherited);
        conditions.addAll(conditions(node));
        JsonArray entries = array(node, "entries");
        random |= random(node) || entries.size() > 1;
        String type = local(text(node, "type"));
        if (type.equals("item")) {
            add(out, text(node, node.has("name") ? "name" : "id"), kind, source, table, random, conditions);
        } else if (type.equals("loot_table")) {
            String ref = id(text(node, node.has("value") ? "value" : "name"));
            if (node.get("value") instanceof JsonObject inline) walk(inline, kind, source, table, conditions, random, seen, out);
            else if (tables.containsKey(ref) && !seen.contains(ref)) {
                Set<String> next = new LinkedHashSet<>(seen);
                next.add(ref);
                walk(tables.get(ref), kind, source, table, conditions, random, next, out);
            }
        }
        for (String key : List.of("pools", "entries", "children")) {
            for (var child : array(node, key)) {
                if (!(child instanceof JsonObject obj)) continue;
                walk(obj, kind, source, table, conditions, random, seen, out);
                if (type.equals("alternatives")) {
                    var prior = array(obj, "conditions");
                    // A branch with no conditions of its own always wins, unless it is itself a
                    // composite that can fail (nested alternatives/sequence); later branches then never run.
                    String childType = local(text(obj, "type"));
                    if (prior.isEmpty() && !childType.equals("alternatives") && !childType.equals("sequence")) break;
                    conditions.add(prior.size() == 1 && prior.get(0) instanceof JsonObject c
                            ? negate(label(c)) : "前面分支未通過");
                    for (var condition : prior) if (condition instanceof JsonObject c) random |= random(c);
                }
            }
        }
    }

    private static List<String> conditions(JsonObject obj) {
        List<String> notes = new ArrayList<>();
        for (var el : array(obj, "conditions")) if (el instanceof JsonObject c) notes.add(label(c));
        for (var el : array(obj, "functions")) if (el instanceof JsonObject f) {
            switch (local(text(f, "function"))) {
                case "explosion_decay" -> notes.add("爆炸衰減");
                case "apply_bonus", "enchanted_count_increase" -> notes.add(bonus(f));
            }
        }
        return notes;
    }

    private static String label(JsonObject c) {
        String type = text(c, "condition");
        return switch (local(type)) {
            case "match_tool" -> {
                JsonObject predicate = c.get("predicate") instanceof JsonObject p ? p : new JsonObject();
                boolean silk = predicate.toString().contains("\"minecraft:silk_touch\"");
                JsonElement tools = predicate.get("items");
                String tool = tools == null ? "" : tools instanceof JsonArray a
                        ? String.join("／", a.asList().stream().filter(JsonElement::isJsonPrimitive).map(JsonElement::getAsString).toList())
                        : text(predicate, "items");
                yield (tool.isBlank() ? (silk ? "" : "需符合工具條件") : "需工具 " + tool)
                        + (silk ? (tool.isBlank() ? "" : "，") + "需絲綢之觸" : "");
            }
            case "inverted" -> c.get("term") instanceof JsonObject term ? negate(label(term)) : type;
            case "any_of", "all_of" -> {
                var labels = array(c, "terms").asList().stream().filter(JsonElement::isJsonObject)
                        .map(term -> label(term.getAsJsonObject())).toList();
                yield labels.isEmpty() ? type : "（" + String.join(local(type).equals("any_of") ? " 或 " : " 且 ", labels) + "）";
            }
            case "block_state_property" -> {
                JsonObject props = c.get("properties") instanceof JsonObject p ? p : new JsonObject();
                String age = text(props, "age");
                List<String> states = new ArrayList<>();
                for (var e : props.entrySet()) if (e.getValue().isJsonPrimitive()) states.add(e.getKey() + "=" + e.getValue().getAsString());
                yield states.size() == 1 && !age.isEmpty() ? "作物成熟（age=" + age + "）"
                        : "需指定方塊狀態" + (states.isEmpty() ? "" : "（" + String.join("，", states) + "）");
            }
            case "killed_by_player" -> "需玩家擊殺";
            case "survives_explosion" -> "需在爆炸後存留";
            case "table_bonus" -> "機率隨時運提升";
            case "random_chance", "random_chance_with_enchanted_bonus" -> "隨機觸發";
            case "loot_table_id" -> "套用於 " + id(text(c, "loot_table_id"));
            default -> type;
        };
    }

    private static String negate(String condition) {
        if (condition.startsWith("作物成熟（")) return "作物未成熟";
        return switch (condition) {
            case "需絲綢之觸" -> "不可用絲綢之觸";
            case "需工具 minecraft:shears" -> "不用剪刀";
            case "機率隨時運提升" -> "時運機率判定未通過";
            default -> "不符合（" + condition + "）";
        };
    }

    private static String bonus(JsonObject obj) {
        return switch (local(text(obj, "enchantment"))) {
            case "fortune" -> "時運加成";
            case "looting" -> "掠奪加成";
            default -> "附魔加成";
        };
    }

    private static boolean random(JsonObject obj) {
        String type = local(text(obj, "condition"));
        if (type.equals("random_chance") || type.equals("random_chance_with_enchanted_bonus")) return true;
        if (type.equals("table_bonus"))
            return array(obj, "chances").asList().stream().anyMatch(c -> c instanceof JsonPrimitive p && p.isNumber() && p.getAsDouble() < 1);
        if (obj.get("term") instanceof JsonObject term && random(term)) return true;
        if (local(text(obj, "function")).equals("set_count") && canBeZero(obj.get("count"))) return true;
        for (String key : List.of("conditions", "terms", "functions"))
            for (var el : array(obj, key)) if (el instanceof JsonObject child && random(child)) return true;
        return false;
    }

    private static boolean canBeZero(JsonElement count) {
        if (count instanceof JsonPrimitive p && p.isNumber()) return p.getAsDouble() < 1;
        if (!(count instanceof JsonObject provider)) return false;
        if (local(text(provider, "type")).equals("binomial"))
            return canBeZero(provider.get("n")) || canBeZero(provider.get("p"));
        return canBeZero(provider.get(provider.has("min") ? "min" : "value"));
    }

    private static String kind(String table, JsonObject json) {
        String type = local(text(json, "type"));
        return switch (local(table).split("/", 2)[0]) {
            case "blocks", "block" -> "block";
            case "entities", "entity" -> "entity";
            case "chests", "chest" -> "chest";
            case "archaeology" -> "archaeology";
            case "gameplay", "gift" -> "gameplay";
            default -> List.of("block", "entity", "chest", "archaeology").contains(type) ? type : "other";
        };
    }

    private static void add(Map<String, List<Drop>> out, String item, String kind, String source,
                            String table, boolean random, List<String> conditions) {
        if (!item.isBlank()) out.computeIfAbsent(id(item), k -> new ArrayList<>()).add(new Drop(kind, source, table, random, conditions));
    }

    static JsonArray select(JsonArray routes, int budget) {
        var ranked = routes.asList().stream().distinct().map(JsonElement::getAsJsonObject).sorted(
                Comparator.comparingInt((JsonObject row) -> !row.has("random") ? 2 : row.get("random").getAsBoolean() ? 1 : 0)
                        .thenComparingLong(row -> array(row, "conditions").asList().stream()
                                .filter(c -> !NON_RESTRICTIVE.contains(c.getAsString())).count())).toList();
        Map<String, Integer> counts = new HashMap<>();
        Set<JsonObject> chosen = new LinkedHashSet<>();
        budget--; // JSON array brackets
        for (var row : ranked) {
            String kind = text(row, "kind");
            if (counts.putIfAbsent(kind, 1) != null) continue;
            chosen.add(row);
            budget -= Tokens.estimate(row.toString()) + 1;
        }
        for (var row : ranked) {
            String kind = text(row, "kind");
            if (chosen.contains(row) || counts.get(kind) >= 4) continue;
            int cost = Tokens.estimate(row.toString()) + 1;
            if (cost > budget) continue;
            chosen.add(row);
            counts.merge(kind, 1, Integer::sum);
            budget -= cost;
        }
        JsonArray result = new JsonArray();
        ranked.stream().filter(chosen::contains).forEach(result::add);
        return result;
    }

    private static String text(JsonObject obj, String key) { return obj.get(key) instanceof JsonPrimitive p ? p.getAsString() : ""; }

    private static JsonArray array(JsonObject obj, String key) { return obj.get(key) instanceof JsonArray a ? a : EMPTY; }

    private static String local(String id) { return id.substring(id.indexOf(':') + 1); }

    private static String id(String value) { return value.isBlank() || value.contains(":") ? value : "minecraft:" + value; }
}
