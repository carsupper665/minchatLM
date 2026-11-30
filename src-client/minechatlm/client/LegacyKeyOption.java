package minechatlm.client;

import java.util.List;

/** Reads the F7 key bound under the old key name from options.txt lines. */
final class LegacyKeyOption {
    static final String LINE_PREFIX = "key_key.lunchtime_ai.open:";

    private LegacyKeyOption() {}

    /** The key name (e.g. "key.keyboard.k") from the old line, or null when absent or empty. */
    static String find(List<String> optionLines) {
        for (String line : optionLines) {
            if (line.startsWith(LINE_PREFIX)) {
                String key = line.substring(LINE_PREFIX.length()).trim();
                return key.isEmpty() ? null : key;
            }
        }
        return null;
    }
}
