package lunchtime.ai;

import java.util.List;

/** Official CLI options for enabling native search, shared by spawn and resident launchers. */
final class CliWebSearch {
    private CliWebSearch() {}

    static void addOptions(List<String> argv, String kind, boolean readImages) {
        switch (kind) {
            // codex --help: global option, placed before exec (including exec resume).
            case "codex" -> argv.add("--search");
            case "claude" -> {
                // Bind the variadic option so a following ACP subcommand cannot become a tool name.
                argv.add("--allowedTools=" + (readImages ? "WebSearch,WebFetch,Read" : "WebSearch,WebFetch"));
            }
            // Grok enables search by default, including agent stdio. Do not disable it.
            default -> {}
        }
    }
}
