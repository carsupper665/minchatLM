package lunchtime.ai;

public final class InspectionFactsTest {
    interface Inventory {}
    interface SidedInventory extends Inventory {}
    static class Parent implements SidedInventory { public void inherited() {} }
    static class Child extends Parent { private int slots; public void insert() {} }
    static class ManyFields {
        int f0;
        int f1;
        int f2;
        int f3;
        int f4;
        int f5;
        int f6;
        int f7;
        int f8;
        int f9;
        int f10;
        int f11;
        int f12;
        int f13;
        int f14;
        int f15;
        int f16;
        int f17;
        int f18;
        int f19;
        int f20;
        int f21;
        int f22;
        int f23;
        int f24;
        int f25;
        int f26;
        int f27;
        int f28;
        int f29;
        int f30;
        int f31;
        int f32;
        int f33;
        int f34;
        int f35;
        int f36;
        int f37;
        int f38;
        int f39;
        int f40;
        int f41;
        int f42;
        int f43;
        int f44;
        int f45;
        int f46;
        int f47;
        int f48;
        int f49;
        int f50;
        int f51;
        int f52;
        int f53;
        int f54;
        int f55;
        int f56;
        int f57;
        int f58;
        int f59;
    }
    public static void main(String[] args) {
        check(InspectionFacts.implementsNamed(Child.class, Inventory.class.getName()), "inherited interface");
        check(InspectionFacts.implementsNamed(Child.class, SidedInventory.class.getName()), "sided interface");
        check(!InspectionFacts.isContainer(Child.class), "unrelated class is not Minecraft Container");
        check(!InspectionFacts.isWorldlyContainer(null), "null BE");
        check(InspectionFacts.inventorySlots(null, null) == null, "unknown slots");
        check(InspectionFacts.inventorySlots(27, 4) == 27, "preserve vanilla container size");
        check(InspectionFacts.inventorySlots(null, 4) == 4, "use item handler slots for handler-only BE");
        check(InspectionFacts.inventorySlots(null, 0) == 0, "zero slots is a known capacity");
        check(InspectionFacts.codeHints(Child.class).equals(java.util.List.of("field:slots", "method:insert")), "only declared names, sorted");
        check(InspectionFacts.codeHints(ManyFields.class).size() == 48, "bounded hints");
        check(InspectionFacts.codeHints(null).isEmpty(), "no BE hints");
        check(InspectionFacts.classChain(Child.class).get(1).equals(Parent.class.getName()), "parent chain");
        check(InspectionFacts.classChain(null).isEmpty(), "no BE chain");
        System.out.println("InspectionFactsTest ok");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
