package minechatlm.client;

import java.util.Arrays;
import java.util.List;

public final class BareItemIdsTest {
    public static void main(String[] args) {
        expect("物品minecraft:stone和（some-mod.v2:food/rice_cake）",
                "minecraft:stone", "some-mod.v2:food/rice_cake");
        expect("minecraft:stone. minecraft:dirt, minecraft:stone", "minecraft:stone.", "minecraft:dirt", "minecraft:stone");
        expect("10:30, 10:30..., 10:30:45, a:b:c, A:x, a:Upper, /a:b");
        String dotted = "minecraft:stone.";
        if (BareItemIds.find(dotted).getFirst().endWithoutPeriods() != dotted.length() - 1) {
            throw new AssertionError("Expected a punctuation fallback for " + dotted);
        }
        expect("1mod:123 123:part", "1mod:123", "123:part");
        expect("[item:minecraft:stone] minecraft:dirt", "minecraft:dirt");
        expect("`minecraft:stone` and ``minecraft:dirt`` and minecraft:apple",
                "minecraft:stone", "minecraft:dirt", "minecraft:apple");
        expect("`https://example.com/?item=minecraft:stone` and `minecraft:dirt`", "minecraft:dirt");
        expect("https://example.com/?item=minecraft:stone www.example.com/?q=minecraft:dirt");
        expect("example.com/?item=minecraft:stone //example.com:8080/?q=minecraft:dirt");
        expect("[Wiki](https://example.com/?item=minecraft:stone) minecraft:dirt", "minecraft:dirt");
        expect("網址 https://example.com/?item=minecraft:stone，物品minecraft:apple", "minecraft:apple");
        System.out.println("BareItemIdsTest ok");
    }

    private static void expect(String text, String... expected) {
        List<String> actual = BareItemIds.find(text).stream()
                .map(match -> text.substring(match.start(), match.end())).toList();
        if (!actual.equals(Arrays.asList(expected))) {
            throw new AssertionError(text + " expected=" + Arrays.toString(expected) + " got=" + actual);
        }
    }
}
