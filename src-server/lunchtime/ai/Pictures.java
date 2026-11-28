package lunchtime.ai;

import java.nio.file.Files;
import java.nio.file.Path;

public final class Pictures {
    public static final class Saved {
        public final Path path;
        public final String mime;
        public final int width;
        public final int height;
        public final int bytes;
        /** 2.6.3: true when the original was over the limit and re-encoded. */
        public boolean compressed;
        public String note;
        public Saved(Path path, String mime, int width, int height, int bytes) {
            this.path = path;
            this.mime = mime;
            this.width = width;
            this.height = height;
            this.bytes = bytes;
        }
    }

    private Pictures() {}

    /** Effective per-image limit: min(transport/grok cap, admin maxImageBytes). See {@link lunchtime.ai.net.ImageFit}. */
    public static int limit() {
        int cfg = AiConfig.get().maxImageBytes;
        return cfg > 0 ? Math.min(cfg, lunchtime.ai.net.ImageFit.MAX_BYTES) : lunchtime.ai.net.ImageFit.MAX_BYTES;
    }

    /**
     * 2.6.3: save the original bytes in their own format (PNG stays PNG, no scaling, no JPEG) unless the
     * image is over {@link #limit()}; only then re-encode to just under it ({@link Saved#compressed}).
     * Name kept for callers; it no longer always compresses.
     */
    public static Saved compressAndSave(byte[] raw, String declaredMime, Path destNoExt) throws Exception {
        lunchtime.ai.net.ImageFit.Result r = lunchtime.ai.net.ImageFit.fit(raw, limit());
        Path dest = Path.of(destNoExt.toString() + "." + r.ext);
        Files.createDirectories(dest.getParent());
        Files.write(dest, r.data);
        Saved s = new Saved(dest, r.mime, r.width, r.height, r.data.length);
        s.compressed = r.compressed;
        s.note = r.note();
        return s;
    }
}
