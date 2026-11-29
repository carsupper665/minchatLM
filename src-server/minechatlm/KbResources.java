package minechatlm;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.zip.ZipFile;

/** Streams named resources to the extractor from a jar or a mounted filesystem. */
@FunctionalInterface
interface KbResources {
    void forEach(BiConsumer<String, Opener> consumer) throws IOException;

    @FunctionalInterface
    interface Opener {
        InputStream open() throws IOException;
    }

    static Path locate(ClassLoader loader, String marker) throws IOException, URISyntaxException {
        var resource = loader.getResource(marker);
        if (resource == null) return null;
        if ("jar".equals(resource.getProtocol())) {
            var connection = (JarURLConnection) resource.openConnection();
            return Path.of(connection.getJarFileURL().toURI());
        }
        Path root = Path.of(resource.toURI());
        for (String component : marker.split("/")) root = root.getParent();
        return root;
    }

    static KbResources at(Path source) {
        return Files.isDirectory(source) ? directory(source) : jar(source);
    }

    static String readText(Opener opener) {
        try (InputStream in = opener.open()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static KbResources jar(Path jar) {
        return consumer -> {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (!entry.isDirectory()) consumer.accept(entry.getName(), () -> zip.getInputStream(entry));
                }
            }
        };
    }

    private static KbResources directory(Path root) {
        return consumer -> {
            try (var files = Files.walk(root)) {
                files.filter(Files::isRegularFile).sorted().forEach(file -> {
                    String name = root.relativize(file).toString().replace(root.getFileSystem().getSeparator(), "/");
                    consumer.accept(name, () -> Files.newInputStream(file));
                });
            }
        };
    }
}
