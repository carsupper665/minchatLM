package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public final class ResearchSkillTest {
    private static final String SKILL = "skills/mine-chat-lm-research/SKILL.md";

    public static void main(String[] args) throws Exception {
        checkProjectSkills();
        checkItemCodeIndex();
        System.out.println("ResearchSkillTest ok");
    }

    private static void checkProjectSkills() throws Exception {
        Path work = Files.createTempDirectory("mcl-research-skill-");
        try (var bundled = McpSupport.class.getResourceAsStream("/minechatlm/" + SKILL)) {
            check(bundled != null, "Missing bundled skill");
            byte[] expected = bundled.readAllBytes();
            Path claude = work.resolve(".claude").resolve(SKILL);
            Files.createDirectories(claude.getParent());
            Files.writeString(claude, "old version");
            McpSupport.writeProjectConfig(work);
            for (String cli : List.of(".claude", ".agents", ".grok")) {
                Path skill = work.resolve(cli).resolve(SKILL);
                check(Arrays.equals(expected, Files.readAllBytes(skill)), "Skill differs at " + skill);
            }
        } finally {
            try (var paths = Files.walk(work)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void checkItemCodeIndex() {
        var calls = new ArrayList<String>();
        String index = SessionPrompt.itemCodeIndex(
                "pack:bare [item:pack:machine] [item:PACK:MACHINE] [item:pack:tool] [item:pack:part] [item:pack:fourth]",
                id -> {
                    calls.add(id);
                    return new ModCode.ItemClasses("測試模組", "1.2", "pack.jar", "sample.Item",
                            id.equals("pack:machine") ? "sample.Block" : "",
                            id.equals("pack:machine") ? "sample.Entity" : "");
                });
        check(calls.equals(List.of("pack:machine", "pack:tool", "pack:part")), "Unexpected lookups " + calls);
        check(index.equals("""
                【物品程式碼索引】
                - pack:machine｜測試模組 1.2｜pack.jar
                  物品 sample.Item｜方塊 sample.Block｜方塊實體 sample.Entity
                - pack:tool｜測試模組 1.2｜pack.jar
                  物品 sample.Item
                - pack:part｜測試模組 1.2｜pack.jar
                  物品 sample.Item
                """), "Unexpected index " + index);
        check(SessionPrompt.itemCodeIndex("pack:bare", id -> {
            throw new AssertionError("Bare ids must not trigger code lookups");
        }).isEmpty(), "Expected no index for a bare id");
        check(SessionPrompt.itemCodeIndex("[item:pack:unknown]", id -> null).isEmpty(), "Expected no empty index");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
