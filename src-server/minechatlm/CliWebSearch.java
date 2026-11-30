package minechatlm;

import java.util.List;

/** Official CLI options for enabling native search, shared by spawn and resident launchers. */
final class CliWebSearch {
    private CliWebSearch() {}

    static void addOptions(List<String> argv, String kind, boolean readImages) {
        switch (kind) {
            // codex app-server: config override for live web_search tool.
            case "codex" -> argv.addAll(List.of("-c", "web_search=\"live\""));
            case "claude" -> {
                // Bind the variadic option so a following ACP subcommand cannot become a tool name.
                argv.add("--allowedTools=" + (readImages ? "WebSearch,WebFetch,Read" : "WebSearch,WebFetch"));
            }
            // Grok enables search by default, including agent stdio. Do not disable it.
            default -> {}
        }
    }
}
