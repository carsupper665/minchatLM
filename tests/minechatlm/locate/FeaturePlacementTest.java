package minechatlm.locate;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Stream;

public final class FeaturePlacementTest {
    public static void main(String[] args) {
        var ids = Set.of("minecraft:monster_room", "minecraft:monster_room_deep", "minecraft:ore_vein", "test:stone_arch");
        var languages = Map.of("placed_feature.test.stone_arch", Map.of("zh_tw", "石拱門"));
        equal(List.of("test:stone_arch"), FeaturePlacement.resolve("石拱門", ids, languages));
        equal(List.of("test:stone_arch"), FeaturePlacement.resolve("test:stone_arch", ids, languages));
        equal(List.of("minecraft:monster_room", "minecraft:monster_room_deep"), FeaturePlacement.resolve("地牢", ids, languages));
        equal(List.of("minecraft:ore_vein"), FeaturePlacement.resolve("ore_vein", ids, languages));
        equal(List.of(), FeaturePlacement.resolve("不存在", ids, languages));

        Function<Integer, Stream<Integer>> count = y -> Stream.of(y, y, y);
        PrimitiveIterator.OfInt rolls = Arrays.stream(new int[] {0, 2, 0}).iterator();
        Function<Integer, Stream<Integer>> rarity = y -> rolls.nextInt() == 0 ? Stream.of(y) : Stream.empty();
        PrimitiveIterator.OfInt heights = Arrays.stream(new int[] {-58, 30}).iterator();
        Function<Integer, Stream<Integer>> heightRange = y -> Stream.of(heights.nextInt());
        equal(List.of(-58, 30), FeaturePlacement.positions(0, List.of(count, rarity, heightRange), Function::apply).toList());
        equal(false, rolls.hasNext());
        equal(false, heights.hasNext());

        Function<Integer, Stream<Integer>> rejectAll = y -> Stream.empty();
        equal(List.of(), FeaturePlacement.positions(0, List.of(rejectAll, count, heightRange), Function::apply).toList());

        var random = Arrays.stream(new int[] {12, 1, 24, 0, 36, 1}).iterator();
        Function<Integer, Stream<Integer>> draw = y -> Stream.of(random.nextInt());
        var placed = new ArrayList<Integer>();
        FeaturePlacement.positions(0, List.of(count, draw), Function::apply).forEach(y -> {
            if (random.nextInt() == 1) placed.add(y);
        });
        equal(List.of(12, 36), placed);
        System.out.println("FeaturePlacementTest ok");
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
