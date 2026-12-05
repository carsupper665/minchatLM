package minechatlm.client;

public final class SlashServerCommandTest {
    public static void main(String[] args) {
        server("/ai close", "ai close");
        server("  /AI   CLOSE ", "ai close");
        server("/ai status", "ai status");
        eq(SlashCommands.Kind.UNKNOWN, SlashCommands.parse("/ai what is a creeper"));
        eq(SlashCommands.Kind.UNKNOWN, SlashCommands.parse("/ai seed"));
        eq(SlashCommands.Kind.UNKNOWN, SlashCommands.parse("/foo"));
        eq(SlashCommands.Kind.UNKNOWN, SlashCommands.parse("/aiwl list"));
        eq(SlashCommands.Kind.NEW, SlashCommands.parse("/new"));
        eq(SlashCommands.Kind.NEW, SlashCommands.parse("/ai new"));
        eq(SlashCommands.Kind.COMPACT, SlashCommands.parse("/ai compact"));
        eq(SlashCommands.Kind.UNDO, SlashCommands.parse("/ai undo"));
        System.out.println("SlashServerCommandTest ok");
    }

    private static void server(String typed, String command) {
        eq("SERVER", SlashCommands.parse(typed).name());
        eq(command, SlashCommands.serverCommand(typed));
    }

    private static void eq(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
