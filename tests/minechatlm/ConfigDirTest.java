package minechatlm;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

public final class ConfigDirTest {
    // Keep the full legacy name in the migration code only.
    private static final String LEGACY_DIR = "lunch" + "time-ai";

    public static void main(String[] args) throws IOException {
        Path root = Files.createTempDirectory("mine-chat-lm-config-test");
        try {
            onlyNew(root.resolve("new"));
            onlyOld(root.resolve("old"));
            neither(root.resolve("neither"));
            staleTmp(root.resolve("stale"));
        } finally {
            try (var entries = Files.walk(root)) {
                for (Path path : entries.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
        System.out.println("ConfigDirTest ok");
    }

    private static void onlyNew(Path game) throws IOException {
        Path dest = Files.createDirectories(game.resolve("config/mine-chat-lm"));
        Files.writeString(dest.resolve("config.json"), "{}");
        check(ConfigDir.resolve(game).equals(dest), "Existing config should be used");
        check(Files.readString(dest.resolve("config.json")).equals("{}"), "Existing config should be intact");
    }

    private static void onlyOld(Path game) throws IOException {
        Path legacy = Files.createDirectories(game.resolve("config").resolve(LEGACY_DIR));
        Files.createDirectories(legacy.resolve("work/.cli"));
        Files.writeString(legacy.resolve("config.json"), "{\"packName\":\"Example\"}");
        Files.write(legacy.resolve("work/.cli/session"), new byte[] {0, 12, -1});
        Files.createDirectory(legacy.resolve("faq"));

        Path dest = ConfigDir.resolve(game);
        check(dest.equals(game.resolve("config/mine-chat-lm")), "Migration should return the new path");
        check(Files.mismatch(legacy.resolve("config.json"), dest.resolve("config.json")) == -1,
                "Original and copied config should match");
        check(Files.mismatch(legacy.resolve("work/.cli/session"), dest.resolve("work/.cli/session")) == -1,
                "Original and copied nested session should match");
        check(Files.isDirectory(dest.resolve("faq")), "Empty directories should be copied");
        check(Files.notExists(dest.resolveSibling("mine-chat-lm.tmp")), "Staging directory should be gone");

        Files.writeString(dest.resolve("config.json"), "{\"packName\":\"Updated\"}");
        check(ConfigDir.resolve(game).equals(dest), "Subsequent resolves should use the new config");
        check(Files.readString(dest.resolve("config.json")).contains("Updated"), "Legacy config should not overwrite updates");
    }

    private static void neither(Path game) {
        check(ConfigDir.resolve(game).equals(game.resolve("config/mine-chat-lm")), "Fresh setup should use the new path");
        check(Files.notExists(game.resolve("config")), "Caller should create config directories");
    }

    private static void staleTmp(Path game) throws IOException {
        Path dest = ConfigDir.resolve(game);
        Path legacy = Files.createDirectories(dest.resolveSibling(LEGACY_DIR));
        Path tmp = Files.createDirectories(dest.resolveSibling("mine-chat-lm.tmp").resolve("nested"));
        Files.writeString(tmp.resolve("stale.json"), "{}");
        Files.writeString(legacy.resolve("fresh.json"), "{}");

        check(ConfigDir.resolve(game).equals(dest), "Stale staging files should not block migration");
        check(Files.isRegularFile(dest.resolve("fresh.json")), "Legacy content should be migrated");
        check(Files.notExists(dest.resolve("nested")), "Stale staging content should not be migrated");
        check(Files.notExists(tmp.getParent()), "Staging directory should be gone");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
