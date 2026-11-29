package lunchtime.ai;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reads entries by their pack-relative names from a jar or an existing NIO file system. */
final class KbReadSource {
    private static final String STONE = "data/minecraft/loot_table/blocks/stone.json";
    private static final String BREAD = "data/minecraft/recipe/bread.json";
    static final String VANILLA_EN_US = "assets/minecraft/lang/en_us.json";
    private static final List<String> VANILLA_PATHS = List.of(
            "assets/minecraft/blockstates", VANILLA_EN_US, "data/minecraft");

    interface OpenEntry {
        InputStream open() throws IOException;
    }

    interface ReadEntry {
        void read(String name, OpenEntry entry) throws IOException;
    }

    private KbReadSource() {}

    static Path findVanilla(ClassLoader loader) throws IOException {
        var urls = loader.getResources(STONE);
        Exception lastFailure = null;
        while (urls.hasMoreElements()) {
            URL url = urls.nextElement();
            try {
                if ("jar".equals(url.getProtocol()) && url.openConnection() instanceof JarURLConnection jar
                        && STONE.equals(jar.getEntryName()) && "file".equals(jar.getJarFileURL().getProtocol())) {
                    Path path = Path.of(jar.getJarFileURL().toURI());
                    try (ZipFile zip = new ZipFile(path.toFile())) {
                        if (zip.getEntry(STONE) != null && zip.getEntry(BREAD) != null) return path;
                    }
                } else {
                    Path resource = Path.of(url.toURI());
                    Path relative = resource.getFileSystem().getPath(STONE);
                    if (!resource.endsWith(relative) || !Files.isRegularFile(resource)) continue;
                    Path root = resource.toAbsolutePath();
                    for (int i = 0; i < relative.getNameCount(); i++) root = root.getParent();
                    if (Files.isRegularFile(root.resolve(BREAD))) return root;
                }
            } catch (Exception e) {
                lastFailure = new IOException("Cannot read " + url, e);
            }
        }
        throw new IOException("No Minecraft data source contains " + STONE + " and " + BREAD, lastFailure);
    }

    static void scan(Path path, boolean vanilla, ReadEntry read) throws IOException {
        if (vanilla && Files.isDirectory(path)) {
            for (String name : VANILLA_PATHS) {
                Path start = path.resolve(name);
                if (Files.notExists(start)) continue;
                try (var files = Files.walk(start)) {
                    var entries = files.filter(Files::isRegularFile).sorted().iterator();
                    while (entries.hasNext()) {
                        Path file = entries.next();
                        String relative = path.relativize(file).toString().replace(path.getFileSystem().getSeparator(), "/");
                        if (isVanilla(relative)) read.read(relative, () -> Files.newInputStream(file));
                    }
                }
            }
            return;
        }
        try (ZipFile zip = new ZipFile(path.toFile())) {
            var files = zip.stream().filter(entry -> !entry.isDirectory() && (!vanilla || isVanilla(entry.getName())));
            if (vanilla) files = files.sorted(Comparator.comparing(ZipEntry::getName));
            var entries = files.iterator();
            while (entries.hasNext()) {
                ZipEntry entry = entries.next();
                read.read(entry.getName(), () -> zip.getInputStream(entry));
            }
        }
    }

    private static boolean isVanilla(String name) {
        return name.endsWith(".json") && (name.equals(VANILLA_EN_US) || name.startsWith("assets/minecraft/blockstates/")
                || name.startsWith("data/minecraft/") && !name.startsWith("data/minecraft/datapacks/"));
    }
}
