package minechatlm;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/** Resolves the shared config directory for dedicated, integrated and client use. */
public final class ConfigDir {
    private static final Logger LOGGER = System.getLogger("mine-chat-lm");

    private ConfigDir() {}

    public static synchronized Path resolve(Path gameDir) {
        Path config = gameDir.toAbsolutePath().normalize().resolve("config");
        Path dest = config.resolve("mine-chat-lm");
        if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) return dest;
        Path legacy = config.resolve("lunchtime-ai");
        if (!Files.isDirectory(legacy)) return dest;

        Path tmp = dest.resolveSibling(dest.getFileName() + ".tmp");
        try {
            deleteTree(tmp);
            copyTree(legacy, tmp);
            Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | SecurityException e) {
            try {
                deleteTree(tmp);
            } catch (IOException | SecurityException cleanup) {
                e.addSuppressed(cleanup);
            }
            LOGGER.log(Level.WARNING, "[mine-chat-lm] Config migration failed, using " + legacy, e);
            return legacy;
        }
        LOGGER.log(Level.INFO, "[mine-chat-lm] Migrated config to {0}", dest);
        return dest;
    }

    private static void copyTree(Path source, Path dest) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectory(dest.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, dest.resolve(source.relativize(file)),
                        LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteTree(Path root) throws IOException {
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
