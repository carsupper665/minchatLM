package lunchtime.ai;

import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

/** Pure, bounded class metadata; never invokes inspected methods or reads field values. */
public final class InspectionFacts {
    private InspectionFacts() {}

    public static boolean isContainer(Class<?> type) {
        return implementsNamed(type, "net.minecraft.world.Container");
    }

    public static boolean isWorldlyContainer(Class<?> type) {
        return implementsNamed(type, "net.minecraft.world.WorldlyContainer");
    }

    /** Keep vanilla container sizes when available and fall back to the NeoForge handler. */
    public static Integer inventorySlots(Integer containerSlots, Integer handlerSlots) {
        return containerSlots != null ? containerSlots : handlerSlots;
    }

    static boolean implementsNamed(Class<?> type, String name) {
        if (type == null) return false;
        if (type.getName().equals(name)) return true;
        for (Class<?> iface : type.getInterfaces())
            if (implementsNamed(iface, name)) return true;
        return implementsNamed(type.getSuperclass(), name);
    }

    public static List<String> classChain(Class<?> type) {
        var names = new java.util.ArrayList<String>();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            names.add(c.getName());
            if (c.getName().startsWith("net.minecraft.")) break;
        }
        return List.copyOf(names);
    }

    public static List<String> codeHints(Class<?> type) {
        if (type == null) return List.of();
        var names = new TreeSet<String>();
        Arrays.stream(type.getDeclaredMethods()).forEach(m -> names.add("method:" + m.getName()));
        Arrays.stream(type.getDeclaredFields()).forEach(f -> names.add("field:" + f.getName()));
        return names.stream().limit(48).map(n -> n.length() > 120 ? n.substring(0, 120) : n).toList();
    }
}
