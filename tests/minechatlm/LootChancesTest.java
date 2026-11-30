package minechatlm;

import com.google.gson.JsonObject;
import java.util.Map;

public final class LootChancesTest {
    public static void main(String[] args) {
        var stats = new LootChances.Statistics();
        stats.record(Map.of("test:common", 1));
        stats.record(Map.of("test:common", 2, "test:rare", 3));
        stats.record(Map.of("test:common", 3));
        stats.record(Map.of("test:common", 2, "test:rare", 1));

        var rows = stats.results();
        if (rows.size() != 2) throw new AssertionError(rows);
        check(rows.get(0).getAsJsonObject(), "test:common", 1.0, 2.0, 1, 3);
        check(rows.get(1).getAsJsonObject(), "test:rare", 0.5, 1.0, 0, 3);
        System.out.println("LootChancesTest ok");
    }

    private static void check(JsonObject row, String id, double probability, double average, int min, int max) {
        if (!id.equals(row.get("id").getAsString()) || probability != row.get("probability").getAsDouble()
                || average != row.get("average").getAsDouble() || min != row.get("min").getAsInt()
                || max != row.get("max").getAsInt()) {
            throw new AssertionError(id + ": " + row);
        }
    }
}
