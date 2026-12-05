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
    static final Pattern PATH = Pattern.compile("data/([^/]+)/(loot_tables?|loot_modifiers)/(.+)\\.json");
    private static final JsonArray EMPTY = new JsonArray();
    private static final Set<String> NON_RESTRICTIVE = Set.of(
            "時運加成", "掠奪加成", "附魔加成", "爆炸衰減", "需在爆炸後存留");
    private final Map<String, JsonObject> tables = new LinkedHashMap<>(), modifiers = new HashMap<>();
    private final Set<String> enabled = new LinkedHashSet<>();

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
        if (!match.group(2).equals("loot_modifiers")) tables.putIfAbsent(id, json);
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
            if (targets.isEmpty()) targets.add("");
            List<String> conditions = conditions(modifier);
            boolean guessed = !text(modifier, "type").equals("neoforge:add_table");
            if (guessed) conditions.add("推測");
            // One route per target table, so each `table` value can be passed to loot_chances as is.
            for (String table : targets) {
                if (!guessed) {
                    String added = id(text(modifier, "table"));
                    if (tables.containsKey(added)) walk(tables.get(added), "glm", source, table, conditions,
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
        return result;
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
