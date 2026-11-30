package minechatlm.locate;

import java.util.*;
import java.util.function.BiFunction;
import java.util.stream.Stream;

final class FeaturePlacement {
    private static final Map<String, List<String>> GROUPS = Map.of(
            "地牢", List.of("monster_room", "monster_room_deep"),
            "紫水晶晶洞", List.of("amethyst_geode"), "晶洞", List.of("amethyst_geode"),
            "化石", List.of("fossil_upper", "fossil_lower"),
            "沙漠水井", List.of("desert_well"),
            "熔岩池", List.of("lake_lava_surface", "lake_lava_underground"),
            "礦脈", List.of("ore_vein"));

    static List<String> resolve(String query, Set<String> ids, Map<String, Map<String, String>> languages) {
        String raw = query.trim().toLowerCase(Locale.ROOT);
        String full = raw.contains(":") ? raw : "minecraft:" + raw;
        if (ids.contains(full)) return List.of(full);
        String name = WorldTools.norm(raw.equals("lake_lava") ? "熔岩池" : raw);
        if (name.isEmpty()) return List.of();
        List<String> localized = ids.stream().filter(id -> {
            String key = id.replace(':', '.').replace('/', '.');
            return Stream.of("feature." + key, "placed_feature." + key)
                    .flatMap(k -> languages.getOrDefault(k, Map.of()).values().stream())
                    .anyMatch(v -> name.equals(WorldTools.norm(v)));
        }).sorted().toList();
        if (!localized.isEmpty()) return localized;
        return GROUPS.entrySet().stream().filter(e -> name.equals(WorldTools.norm(e.getKey())))
                .flatMap(e -> e.getValue().stream()).map(id -> "minecraft:" + id).filter(ids::contains).toList();
    }

    static <P, M> Stream<P> positions(P origin, List<M> modifiers, BiFunction<M, P, Stream<P>> apply) {
        Stream<P> positions = Stream.of(origin);
        for (M modifier : modifiers) positions = positions.flatMap(pos -> apply.apply(modifier, pos));
        return positions;
    }
}
