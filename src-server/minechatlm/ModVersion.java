package minechatlm;

import net.neoforged.neoforgespi.language.IModInfo;

/** Loaded mod version as text. */
final class ModVersion {
    private ModVersion() {}

    /** Reflective because ArtifactVersion is not on the standalone compile classpath. */
    static String of(IModInfo mod) {
        try {
            return IModInfo.class.getMethod("getVersion").invoke(mod).toString();
        } catch (ReflectiveOperationException e) {
            return "unknown";
        }
    }
}
