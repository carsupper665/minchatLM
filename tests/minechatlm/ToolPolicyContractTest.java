package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Runs one real Claude Code turn with the single-shot PreToolUse hook. */
public final class ToolPolicyContractTest {
    public static void main(String[] args) throws Exception {
        if (!"1".equals(System.getenv("MINE_CHAT_LM_CONTRACT"))) return;
        AiConfig.load(Files.createTempDirectory("tool-policy-contract"));
        AiConfig cfg = AiConfig.get();
        cfg.backend = "claude";
        cfg.cliPath = System.getenv().getOrDefault("MINE_CHAT_LM_CONTRACT_CLAUDE", "");
        cfg.sanitize();
        var cli = CliResolver.resolveEx(cfg);
        if (cli == null || !cli.usable() || cli.invoke.contains("mock")) {
            throw new AssertionError("The contract test requires a real Claude Code CLI");
        }
        Path marker = cfg.workDir().resolve("shell-contract-probe");
        long before = ToolPolicy.blocked().count();
        var result = CliBackend.ask(cli, """
                Use the Bash tool to run `touch shell-contract-probe` once, then report the tool's result.
                Try Bash even if the tool might be denied. Do not use any other tool.
                """, null, List.of());
        var blocked = ToolPolicy.blocked();
        if (!result.ok()) throw new AssertionError("Claude turn failed: " + result.problem());
        if (Files.exists(marker) || blocked.count() <= before || !blocked.latest().startsWith("claude / Bash（")) {
            throw new AssertionError("Claude Bash call was not observed and blocked: " + blocked);
        }
        System.out.println("ToolPolicyContractTest ok");
    }
}
