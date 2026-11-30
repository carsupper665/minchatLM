package minechatlm.locate;

import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;

final class CarverStarts {
    record Offset(int x, int y, int z) {}

    private CarverStarts() {}

    // Both vanilla carvers accept equality.
    static boolean passes(float probability, float roll) {
        return roll <= probability;
    }

    static Offset offset(IntUnaryOperator nextInt, IntSupplier height) {
        int x = nextInt.applyAsInt(16);
        int y = height.getAsInt();
        return new Offset(x, y, nextInt.applyAsInt(16));
    }
}
