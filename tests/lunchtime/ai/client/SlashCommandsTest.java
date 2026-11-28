package lunchtime.ai.client;

public final class SlashCommandsTest {
    public static void main(String[] args) {
        eq("compact", SlashCommands.Kind.COMPACT, SlashCommands.parse("/compact"));
        eq("ai compact", SlashCommands.Kind.COMPACT, SlashCommands.parse("/ai compact"));
        eq("new", SlashCommands.Kind.NEW, SlashCommands.parse("/new"));
        eq("clear", SlashCommands.Kind.NEW, SlashCommands.parse("/清空"));
        eq("undo", SlashCommands.Kind.UNDO, SlashCommands.parse("/復原"));
        eq("ask", SlashCommands.Kind.NONE, SlashCommands.parse("最近的村莊在哪"));
        eq("path", SlashCommands.Kind.NONE, SlashCommands.parse("/tmp/build.log"));
        eq("unknown", SlashCommands.Kind.UNKNOWN, SlashCommands.parse("/foo"));
        eq("suggest", 1, SlashCommands.suggestions("/com").size());
        eq("suggest all", SlashCommands.ALL.length, SlashCommands.suggestions("/").size());
        System.out.println("SlashCommandsTest ok");
    }
    private static void eq(String n, Object a, Object b) {
        if (a == null ? b != null : !a.equals(b)) throw new AssertionError(n + ": " + a + " != " + b);
    }
}
