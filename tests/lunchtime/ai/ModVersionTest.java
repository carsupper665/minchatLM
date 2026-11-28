package lunchtime.ai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** T-09: Check mod metadata against source without loading Minecraft classes. */
public final class ModVersionTest {
    public static void main(String[] args) {
        try {
            Path root = Path.of(System.getProperty("lunchtime.root", "."));
            String tomlVersion = extract(root.resolve("src-server/META-INF/neoforge.mods.toml"),
                    "(?m)^\\h*version\\h*=\\h*\"([^\"]*)\"");
            String sourceVersion = extract(root.resolve("src-server/lunchtime/ai/LunchtimeAi.java"),
                    "(?m)^\\h*public\\h+static\\h+final\\h+String\\h+VERSION\\h*=\\h*\"([^\"]*)\"\\h*;");
            if (!tomlVersion.matches("[0-9].*")) {
                throw new IllegalStateException("TOML version must start with a digit: " + tomlVersion);
            }
            if (!tomlVersion.equals(sourceVersion)) {
                throw new IllegalStateException("Version mismatch: TOML=" + tomlVersion
                        + ", LunchtimeAi.VERSION=" + sourceVersion);
            }
            System.out.println("ModVersionTest ok: " + tomlVersion);
        } catch (Exception e) {
            System.err.println("ModVersionTest FAILED: " + e.getMessage());
            System.exit(1);
        }
    }

    private static String extract(Path file, String regex) throws Exception {
        Matcher matcher = Pattern.compile(regex).matcher(Files.readString(file, StandardCharsets.UTF_8));
        if (!matcher.find()) {
            throw new IllegalStateException("Version declaration not found in " + file);
        }
        return matcher.group(1);
    }
}
