package lunchtime.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;

/**
 * Builds Grok CLI 1.0.92 {@code --prompt-json} payloads.
 * Verified (unsigned CLI still parses and only then says not signed in):
 * <ul>
 *   <li>A JSON array of ACP blocks, or {@code {"type":"acp","content":[...]}}</li>
 *   <li>Blocks: {@code text}, {@code image} (requires {@code mimeType} + {@code data}),
 *       {@code resource_link}, {@code resource}, {@code audio}</li>
 *   <li>Anthropic {@code source:{type:base64}} is rejected (missing field data)</li>
 *   <li>{@code --prompt-json} cannot be combined with {@code --prompt-file} or {@code --single}</li>
 *   <li>{@code --resume} + {@code --prompt-json} is accepted</li>
 * </ul>
 * Not verified with a logged-in Grok: that the model actually sees the pixels.
 */
public final class PromptJson {
    private PromptJson() {}

    public static String build(String prompt, List<Pictures.Saved> images, int maxChars) throws Exception {
        JsonArray content = new JsonArray();
        JsonObject text = new JsonObject();
        text.addProperty("type", "text");
        StringBuilder body = new StringBuilder(prompt == null ? "" : prompt);
        if (images != null && !images.isEmpty()) {
            body.append("\n\n【玩家附上的圖片】共 ").append(images.size()).append(" 張，請直接查看後再回答。");
            for (Pictures.Saved img : images) {
                body.append("\n- ").append(img.path.toAbsolutePath()).append(" (").append(img.mime)
                        .append(", ").append(img.width).append("x").append(img.height).append(", ")
                        .append(img.bytes).append(" bytes)");
            }
        }
        text.addProperty("text", body.toString());
        content.add(text);
        boolean includeBase64 = images != null && !images.isEmpty();
        JsonArray withImages = new JsonArray();
        withImages.add(text);
        if (includeBase64) {
            for (Pictures.Saved img : images) {
                byte[] bytes = Files.readAllBytes(img.path);
                JsonObject im = new JsonObject();
                im.addProperty("type", "image");
                im.addProperty("mimeType", img.mime);
                im.addProperty("data", Base64.getEncoder().encodeToString(bytes));
                withImages.add(im);
            }
        }
        String full = withImages.toString();
        JsonArray used;
        if (full.length() <= maxChars && includeBase64) {
            used = withImages;
        } else {
            used = content;
            if (images != null) {
                for (Pictures.Saved img : images) {
                    JsonObject link = new JsonObject();
                    link.addProperty("type", "resource_link");
                    link.addProperty("uri", img.path.toAbsolutePath().toUri().toString());
                    link.addProperty("name", img.path.getFileName().toString());
                    link.addProperty("mimeType", img.mime);
                    used.add(link);
                }
            }
            LunchtimeAi.LOGGER.info("[lunchtime-ai] prompt-json using resource_link (base64 would be {} chars, cap {})",
                    full.length(), maxChars);
        }
        return used.toString();
    }
}
