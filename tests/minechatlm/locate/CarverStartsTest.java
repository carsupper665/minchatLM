package minechatlm.locate;

import java.util.Arrays;
import java.util.function.IntUnaryOperator;

public final class CarverStartsTest {
    public static void main(String[] args) {
        equal(false, CarverStarts.passes(0.01f, 0.02f));
        equal(true, CarverStarts.passes(0.01f, 0.01f));
        equal(true, CarverStarts.passes(0.15f, 0.1f));

        // CanyonWorldCarver.carve draws X, then provider Y, then Z.
        var draws = Arrays.stream(new int[] {15, 19, 7}).iterator();
        var bounds = Arrays.stream(new int[] {16, 58, 16}).iterator();
        IntUnaryOperator nextInt = bound -> {
            equal(bounds.nextInt(), bound);
            return draws.nextInt();
        };
        equal(new CarverStarts.Offset(15, 29, 7), CarverStarts.offset(nextInt, () -> 10 + nextInt.applyAsInt(58)));
        equal(false, draws.hasNext());
        System.out.println("CarverStartsTest ok");
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
