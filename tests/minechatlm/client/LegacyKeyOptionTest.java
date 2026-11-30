package minechatlm.client;

import java.util.List;

public final class LegacyKeyOptionTest {
    public static void main(String[] args) {
        expect(List.of("fov:0.5", "key_key.lunchtime_ai.open:key.keyboard.k", "key_key.mine_chat_lm.open:key.keyboard.f7"),
                "key.keyboard.k");
        expect(List.of("fov:0.5", "key_key.mine_chat_lm.open:key.keyboard.f7"), null);
        expect(List.of(), null);
        expect(List.of("key_key.lunchtime_ai.open:"), null);
        System.out.println("LegacyKeyOptionTest ok");
    }

    private static void expect(List<String> lines, String expected) {
        String actual = LegacyKeyOption.find(lines);
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(lines + " expected=" + expected + " got=" + actual);
        }
    }
}
