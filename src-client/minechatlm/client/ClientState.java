package minechatlm.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class ClientState {
    public static final class Msg {
        public String role;
        public String text;
        public long ts;
        public List<String> images = new ArrayList<>();
        public String thinking = "";
        public boolean thinkingOpen;
        public boolean streaming;
        public int requestId;
        public int answerRevision;
        public String stage = "";
        public boolean sawAnswer;
        public Msg(String role, String text) {
            this.role = role;
            this.text = text;
            this.ts = System.currentTimeMillis();
        }
    }

    public static final class Attachment {
        public final String name;
        public final String mime;
        public final byte[] data;
        /** 2.6.3: thumbnail prepared off the Render thread; {@code thumbDone} even when it failed. */
        public volatile java.awt.image.BufferedImage thumb;
        public volatile boolean thumbDone;
        /** 2.6.3: non-null when the image was over the limit and re-encoded (shown to the player). */
        public volatile String note;
        public Attachment(String name, String mime, byte[] data) {
            this.name = name;
            this.mime = mime;
            this.data = data;
        }
    }

    public static final List<Msg> history = new CopyOnWriteArrayList<>();
    public static final List<Attachment> attachments = new CopyOnWriteArrayList<>();
    public static volatile String statusJson = "{}";
    public static volatile String lastError = "";
    public static volatile boolean awaiting;
    public static volatile int nextRequestId = 1;
    public static volatile boolean serverHasChannel = false;
    public static volatile String configJson = "";
    public static volatile String configTestJson = "";
    public static volatile int configSeq = 0;
    public static volatile int configTestSeq = 0;
    public static volatile boolean configTestPending = false;
    public static volatile String modelsJson = "";
    public static volatile int modelsSeq = 0;
    /** After a session clear, 復原 stays available until this timestamp (0 = none). */
    public static volatile long undoUntilMs = 0;

    private ClientState() {}

    static String askRejection(boolean hasContent, boolean available, boolean probing, String reason) {
        if (!hasContent) return "請先輸入問題或附上圖片。";
        if (available) return null;
        if (probing) return "正在偵測伺服器 AI，請稍候再送出。";
        return reason == null || reason.isBlank() ? "目前沒有可用的 AI。" : "目前沒有可用的 AI：" + reason;
    }

    static String draftAfterClose(String input, boolean cancelled) {
        return cancelled ? "" : input;
    }

    public static void applyHistory(String json) {
        history.clear();
        try {
            JsonArray arr = JsonParser.parseString(json).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonObject o = arr.get(i).getAsJsonObject();
                Msg m = new Msg(
                        o.has("role") ? o.get("role").getAsString() : "assistant",
                        o.has("text") ? o.get("text").getAsString() : "");
                if (o.has("ts")) m.ts = o.get("ts").getAsLong();
                if (o.has("thinking")) m.thinking = o.get("thinking").getAsString();
                m.thinkingOpen = false;
                m.sawAnswer = m.text != null && !m.text.isBlank();
                history.add(m);
            }
        } catch (Exception ignored) {}
    }

    public static void noteSessionInfo(String text) {
        if (text == null) return;
        if (text.contains("已清空你目前的對話")) {
            undoUntilMs = System.currentTimeMillis() + 60_000L;
        } else if (text.contains("已復原你剛才清空的對話")) {
            undoUntilMs = 0;
        }
    }

    public static boolean canUndoClear() {
        return undoUntilMs > 0 && System.currentTimeMillis() < undoUntilMs;
    }

    public static void add(String role, String text) {
        history.add(new Msg(role, text));
        if (history.size() > 80) history.remove(0);
    }


    public static Msg streamingMsg(int requestId) {
        for (int i = history.size() - 1; i >= 0; i--) {
            Msg m = history.get(i);
            if (m.streaming && m.requestId == requestId) return m;
        }
        return null;
    }

    public static void applyProgress(int requestId, String json) {
        JsonObject o;
        try { o = JsonParser.parseString(json == null || json.isBlank() ? "{}" : json).getAsJsonObject(); }
        catch (Exception e) { return; }
        String op = o.has("op") ? o.get("op").getAsString() : "";
        String text = o.has("text") ? o.get("text").getAsString() : "";
        Msg m = streamingMsg(requestId);
        if (m == null) {
            m = new Msg("assistant", "");
            m.streaming = true;
            m.thinkingOpen = false;
            m.requestId = requestId;
            history.add(m);
        }
        switch (op) {
            case "stage" -> { if (text != null && !text.isBlank()) m.stage = text; }
            case "think+" -> { m.thinking = (m.thinking == null ? "" : m.thinking) + (text == null ? "" : text); }
            case "tool" -> {
                if (text != null && !text.isBlank()) {
                    m.thinking = (m.thinking == null || m.thinking.isBlank() ? "" : m.thinking + "\n") + text;
                }
                if (text != null && !text.isBlank()) m.stage = text;
            }
            case "answer-reset" -> {
                m.text = "";
                m.sawAnswer = false;
                m.answerRevision++;
            }
            case "answer+" -> { m.text = (m.text == null ? "" : m.text) + (text == null ? "" : text); m.sawAnswer = true; }
            default -> { }
        }
        awaiting = true;
    }

    public static void failReply(int requestId, String errorText) {
        Msg m = streamingMsg(requestId);
        if (requestId == 0) {
            for (int i = history.size() - 1; i >= 0; i--) {
                Msg candidate = history.get(i);
                if (candidate.streaming) {
                    m = candidate;
                    break;
                }
            }
        }
        if (m != null) {
            m.streaming = false;
            m.thinkingOpen = false;
        }
        boolean waiting = awaiting;
        awaiting = false;
        lastError = errorText;
        if (waiting) add("assistant", "**錯誤：** " + errorText);
    }

    public static void finishReply(int requestId, String markdown) {
        Msg m = streamingMsg(requestId);
        if (m == null) {
            m = new Msg("assistant", markdown);
            m.requestId = requestId;
            history.add(m);
        } else {
            if (markdown != null && !markdown.isBlank()) {
                if (m.text != null && !markdown.startsWith(m.text)) m.answerRevision++;
                m.text = markdown;
                m.sawAnswer = true;
            }
            m.streaming = false;
            m.thinkingOpen = false;
        }
        awaiting = false;
        if (history.size() > 80) history.remove(0);
    }

    public static boolean canEditSettings() {
        Boolean from = boolField(configJson, "canEdit");
        if (from != null) return from;
        from = boolField(statusJson, "canEditSettings");
        return from != null && from;
    }

    private static Boolean boolField(String json, String key) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            if (o.has(key) && o.get(key).isJsonPrimitive()) return o.get(key).getAsBoolean();
        } catch (Exception ignored) {}
        return null;
    }

    /** Forget everything that belonged to the previous AI source (server ↔ local switch, disconnect). */
    public static void resetForNewSource() {
        history.clear();
        statusJson = "{}";
        configJson = "";
        configSeq++;
        configTestJson = "";
        configTestPending = false;
        modelsJson = "";
        awaiting = false;
        lastError = "";
        undoUntilMs = 0;
    }
}
