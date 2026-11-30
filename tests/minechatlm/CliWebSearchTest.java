package minechatlm;

import java.util.ArrayList;
import java.util.List;

public final class CliWebSearchTest {
    public static void main(String[] args) {
        check("codex", false, List.of("-c", "web_search=\"live\""));
        check("claude", false, List.of("--allowedTools=WebSearch,WebFetch"));
        check("claude", true, List.of("--allowedTools=WebSearch,WebFetch,Read"));
        check("grok", false, List.of());
        check("mock", false, List.of());
        System.out.println("CliWebSearchTest ok");
    }
    private static void check(String kind, boolean images, List<String> expected) {
        List<String> argv = new ArrayList<>();
        CliWebSearch.addOptions(argv, kind, images);
        if (!argv.equals(expected)) throw new AssertionError(kind + ": " + argv);
    }
}
