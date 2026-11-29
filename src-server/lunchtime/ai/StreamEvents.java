package lunchtime.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Incremental parsers for each CLI's real streaming / JSONL output.
 * Only fields verified from official --help, bundled docs, or official event schemas
 * are interpreted as reasoning or answer text. Unknown types update the stage at most.
 */
public final class StreamEvents {
    public interface Progress {
        void stage(String stage);
        void think(String delta);
        void answer(String delta);
        void tool(String line);
        /** 2.6.3: text streamed before a tool call was narration, not the answer; clear it in the UI. */
        default void answerReset() {}
    }

    public static final class Acc {
        public final StringBuilder thinking = new StringBuilder();
        public final StringBuilder answer = new StringBuilder();
        public String session;
        public int usage;
        public int sessionUsage;
        public String error = "";
        public boolean failed;
        public boolean sawJson;
    }

    private StreamEvents() {}

    static void ingestUsage(Acc acc, JsonObject obj) {
        int u = Tokens.parseUsageTotal(obj);
        if (u > 0) acc.usage = u;
        int s = Tokens.parseSessionTokens(obj);
        if (s > 0) acc.sessionUsage = s;
    }


    public static void applyLine(String kind, String line, Acc acc, Progress progress) {
        if (line == null) return;
        String t = line.strip();
        if (t.isEmpty() || t.charAt(0) != '{') return;
        JsonObject obj;
        try {
            obj = JsonParser.parseString(t).getAsJsonObject();
        } catch (Exception e) {
            return;
        }
        acc.sawJson = true;
        String k = kind == null ? "" : kind.toLowerCase();
        switch (k) {
            case "codex" -> applyCodex(obj, acc, progress);
            case "claude" -> applyClaude(obj, acc, progress);
            default -> applyGrok(obj, acc, progress);
        }
    }

    /**
     * Codex {@code exec --json} JSONL. Official event types: thread.started, turn.started,
     * turn.completed, turn.failed, item.started / item.updated / item.completed, error.
     * Reasoning is {@code item.type=reasoning} with {@code text}, emitted as item.completed
     * (not token-level deltas). Answer is {@code item.type=agent_message} on item.completed.
     */
    static void applyCodex(JsonObject obj, Acc acc, Progress p) {
        String type = prim(obj, "type", "");
        if ("thread.started".equals(type)) {
            String id = prim(obj, "thread_id", "");
            if (!id.isBlank()) acc.session = id;
            stage(p, "已建立對話");
            return;
        }
        if ("turn.started".equals(type)) {
            stage(p, "開始回合");
            return;
        }
        if ("turn.completed".equals(type)) {
            ingestUsage(acc, obj);
            stage(p, "回合完成");
            return;
        }
        if ("error".equals(type)) {
            acc.failed = true;
            acc.error = prim(obj, "message", type);
            return;
        }
        if ("turn.failed".equals(type)) {
            acc.failed = true;
            if (obj.has("error") && obj.get("error").isJsonObject()) {
                acc.error = prim(obj.getAsJsonObject("error"), "message", type);
            }
            if (acc.error.isBlank()) acc.error = prim(obj, "message", type);
            return;
        }
        if (type.startsWith("item.") && obj.has("item") && obj.get("item").isJsonObject()) {
            applyCodexItem(type, obj.getAsJsonObject("item"), acc, p);
        }
    }

    private static void applyCodexItem(String event, JsonObject item, Acc acc, Progress p) {
        String itype = prim(item, "type", "");
        boolean started = "item.started".equals(event);
        boolean updated = "item.updated".equals(event);
        boolean completed = "item.completed".equals(event);
        if ("reasoning".equals(itype)) {
            String text = prim(item, "text", "");
            if (!text.isBlank() && completed) {
                if (acc.thinking.length() > 0) acc.thinking.append('\n');
                acc.thinking.append(text);
                if (p != null) p.think((acc.thinking.length() == text.length() ? "" : "\n") + text);
            }
            if (started) stage(p, "思考中");
            return;
        }
        if ("agent_message".equals(itype) || "message".equals(itype)) {
            String text = prim(item, "text", "");
            if (!text.isBlank() && (completed || updated)) {
                // Official schema documents agent_message mainly on item.completed.
                // If a later CLI emits updates, replace with the latest full text.
                String prev = acc.answer.toString();
                if (text.startsWith(prev)) {
                    String delta = text.substring(prev.length());
                    acc.answer.append(delta);
                    if (p != null && !delta.isEmpty()) p.answer(delta);
                } else if (prev.isEmpty()) {
                    acc.answer.append(text);
                    if (p != null) p.answer(text);
                } else {
                    acc.answer.setLength(0);
                    acc.answer.append(text);
                    if (p != null) p.answer(text);
                }
            }
            if (started) stage(p, "撰寫回覆");
            return;
        }
        if ("command_execution".equals(itype)) {
            String cmd = prim(item, "command", "");
            String status = prim(item, "status", started ? "進行中" : (completed ? "完成" : "更新"));
            tool(p, "指令「" + shorten(cmd, 80) + "」" + (status.isBlank() ? "" : "（" + status + "）"));
            stage(p, started ? "執行指令" : (completed ? "指令結束" : "指令更新"));
            return;
        }
        if ("web_search".equals(itype)) {
            String q = prim(item, "query", prim(item, "text", ""));
            tool(p, "搜尋：" + (q.isBlank() ? "（進行中）" : shorten(q, 80)));
            stage(p, "網路搜尋");
            return;
        }
        if ("mcp_tool_call".equals(itype) || "collab_tool_call".equals(itype)) {
            String tool = prim(item, "tool", prim(item, "name", itype));
            String server = prim(item, "server", "");
            tool(p, "工具：" + (server.isBlank() ? "" : server + "/") + tool);
            stage(p, "呼叫工具");
            return;
        }
        if ("todo_list".equals(itype) || "file_change".equals(itype)) {
            stage(p, "todo_list".equals(itype) ? "更新計劃" : "套用檔案變更");
        }
    }

    /**
     * Claude {@code -p --output-format stream-json --include-partial-messages}.
     * Official: top-level {@code stream_event} wraps API events; thinking is
     * {@code event.delta.type=thinking_delta} / {@code event.delta.thinking};
     * answer is {@code text_delta}. A final {@code type:result} carries {@code result}.
     */
    static void applyClaude(JsonObject obj, Acc acc, Progress p) {
        String type = prim(obj, "type", "");
        if (obj.has("session_id") && obj.get("session_id").isJsonPrimitive()) {
            acc.session = obj.get("session_id").getAsString();
        } else if (obj.has("sessionId") && obj.get("sessionId").isJsonPrimitive()) {
            acc.session = obj.get("sessionId").getAsString();
        }
        if ("stream_event".equals(type) && obj.has("event") && obj.get("event").isJsonObject()) {
            applyClaudeEvent(obj.getAsJsonObject("event"), acc, p);
            return;
        }
        if ("assistant".equals(type) && obj.has("message") && obj.get("message").isJsonObject()) {
            // Complete block (no token deltas if partial messages were omitted).
            absorbClaudeContent(obj.getAsJsonObject("message"), acc, p, false);
            return;
        }
        if ("result".equals(type)) {
            ingestUsage(acc, obj);
            if (obj.has("is_error") && obj.get("is_error").isJsonPrimitive()
                    && obj.get("is_error").getAsBoolean()) {
                acc.failed = true;
            }
            if (obj.has("result") && obj.get("result").isJsonPrimitive()) {
                String text = obj.get("result").getAsString();
                if (acc.answer.length() == 0 && text != null && !text.isBlank()) {
                    acc.answer.append(text);
                    if (p != null) p.answer(text);
                }
            }
            if (acc.failed && acc.error.isBlank()) {
                acc.error = prim(obj, "result", prim(obj, "error", "CLI 回報錯誤"));
            }
            stage(p, "完成");
            return;
        }
        if ("system".equals(type)) {
            String sub = prim(obj, "subtype", "");
            if (!sub.isBlank()) stage(p, "系統：" + sub);
        }
    }

    private static void applyClaudeEvent(JsonObject ev, Acc acc, Progress p) {
        String type = prim(ev, "type", "");
        if ("content_block_start".equals(type)) {
            JsonObject block = ev.has("content_block") && ev.get("content_block").isJsonObject()
                    ? ev.getAsJsonObject("content_block") : null;
            if (block != null) {
                String btype = prim(block, "type", "");
                if ("thinking".equals(btype)) stage(p, "思考中");
                else if ("text".equals(btype)) stage(p, "撰寫回覆");
                else if ("tool_use".equals(btype) || "server_tool_use".equals(btype)) {
                    String name = prim(block, "name", btype);
                    tool(p, "工具：" + name);
                    stage(p, "呼叫工具");
                }
            }
            return;
        }
        if ("content_block_delta".equals(type) && ev.has("delta") && ev.get("delta").isJsonObject()) {
            JsonObject delta = ev.getAsJsonObject("delta");
            String dty = prim(delta, "type", "");
            if ("thinking_delta".equals(dty)) {
                String s = prim(delta, "thinking", "");
                if (!s.isEmpty()) {
                    acc.thinking.append(s);
                    if (p != null) p.think(s);
                }
            } else if ("text_delta".equals(dty)) {
                String s = prim(delta, "text", "");
                if (!s.isEmpty()) {
                    acc.answer.append(s);
                    if (p != null) p.answer(s);
                }
            }
        }
    }

    private static void absorbClaudeContent(JsonObject message, Acc acc, Progress p, boolean incremental) {
        if (!message.has("content") || !message.get("content").isJsonArray()) return;
        JsonArray arr = message.getAsJsonArray("content");
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject c = el.getAsJsonObject();
            String t = prim(c, "type", "");
            if ("thinking".equals(t)) {
                String s = prim(c, "thinking", prim(c, "text", ""));
                if (!s.isEmpty() && acc.thinking.indexOf(s) < 0) {
                    if (acc.thinking.length() > 0) acc.thinking.append('\n');
                    acc.thinking.append(s);
                    if (p != null) p.think(s);
                }
            } else if ("text".equals(t)) {
                String s = prim(c, "text", "");
                if (!s.isEmpty() && acc.answer.indexOf(s) < 0) {
                    acc.answer.append(s);
                    if (p != null) p.answer(s);
                }
            } else if ("tool_use".equals(t) || "server_tool_use".equals(t)) {
                tool(p, "工具：" + prim(c, "name", t));
            }
        }
    }

    /**
     * Grok {@code --output-format streaming-json} NDJSON, verified against this
     * binary's bundled table (grok 1.0.92): {@code thought}/{@code text} have
     * {@code data} deltas; also {@code tool_call}, {@code end}, {@code error}.
     * A non-stream {@code json} object uses {@code text}/{@code sessionId}.
     */
    static void applyGrok(JsonObject obj, Acc acc, Progress p) {
        JsonObject inner = unwrapStream(obj);
        if (inner != obj) {
            applyGrok(inner, acc, p);
            return;
        }
        String type = prim(obj, "type", prim(obj, "sessionUpdate", ""));
        if (isThinkType(type)) {
            String s = thinkDelta(obj);
            if (!s.isEmpty()) {
                acc.thinking.append(s);
                if (p != null) p.think(s);
            }
            stage(p, "思考中");
            return;
        }
        if (type.isEmpty()) {
            // Single final JSON object (non-stream).
            if (obj.has("sessionId") && obj.get("sessionId").isJsonPrimitive()) {
                acc.session = obj.get("sessionId").getAsString();
            }
            ingestUsage(acc, obj);
            if (obj.has("text") && obj.get("text").isJsonPrimitive() && acc.answer.length() == 0) {
                String text = obj.get("text").getAsString();
                acc.answer.append(text);
                if (p != null && !text.isBlank()) p.answer(text);
            }
            if (obj.has("thought") && obj.get("thought").isJsonPrimitive() && acc.thinking.length() == 0) {
                String th = obj.get("thought").getAsString();
                acc.thinking.append(th);
                if (p != null && !th.isBlank()) p.think(th);
            }
            return;
        }
        if ("thought".equals(type)) {
            String s = prim(obj, "data", "");
            if (!s.isEmpty()) {
                acc.thinking.append(s);
                if (p != null) p.think(s);
            }
            stage(p, "思考中");
            return;
        }
        if ("text".equals(type)) {
            String s = prim(obj, "data", "");
            if (!s.isEmpty()) {
                acc.answer.append(s);
                if (p != null) p.answer(s);
            }
            stage(p, "撰寫回覆");
            return;
        }
        if ("tool_call".equals(type)) {
            String name = prim(obj, "toolName", prim(obj, "title", "tool"));
            tool(p, "工具：" + name);
            stage(p, "呼叫工具");
            return;
        }
        if ("tool_call_update".equals(type)) {
            String status = prim(obj, "status", "");
            if (!status.isBlank()) stage(p, "工具：" + status);
            return;
        }
        if ("end".equals(type)) {
            if (obj.has("sessionId") && obj.get("sessionId").isJsonPrimitive()) {
                acc.session = obj.get("sessionId").getAsString();
            }
            ingestUsage(acc, obj);
            stage(p, "完成");
            return;
        }
        if ("error".equals(type)) {
            acc.failed = true;
            acc.error = prim(obj, "message", type);
            return;
        }
        if ("plan".equals(type)) stage(p, "更新計劃");
    }

    private static void stage(Progress p, String s) {
        if (p != null && s != null && !s.isBlank()) p.stage(s);
    }

    private static void tool(Progress p, String s) {
        if (p != null && s != null && !s.isBlank()) p.tool(s);
    }

    /** Pull a nested stream event out of event/update/payload wrappers. */
    private static JsonObject unwrapStream(JsonObject obj) {
        if (obj == null) return obj;
        for (String k : new String[] { "event", "update", "payload" }) {
            if (obj.has(k) && obj.get(k).isJsonObject()) {
                JsonObject in = obj.getAsJsonObject(k);
                String t = prim(in, "type", prim(in, "sessionUpdate", ""));
                if (!t.isEmpty()) return in;
            }
        }
        return obj;
    }

    private static boolean isThinkType(String type) {
        if (type == null || type.isEmpty()) return false;
        String t = type.toLowerCase();
        if ("text".equals(t) || "text_delta".equals(t) || "agent_message".equals(t)
                || "message".equals(t) || "answer".equals(t)) {
            return false;
        }
        return t.equals("thought") || t.equals("thinking") || t.equals("reasoning")
                || t.equals("thinking_delta") || t.equals("thought_delta")
                || t.equals("agent_thought_chunk") || t.equals("agent_thought")
                || t.contains("thinking") || t.contains("thought") || t.contains("reasoning");
    }

    private static String thinkDelta(JsonObject obj) {
        String s = prim(obj, "data", "");
        if (s.isEmpty()) s = prim(obj, "thinking", "");
        if (s.isEmpty()) s = prim(obj, "text", "");
        if (s.isEmpty() && obj.has("content") && obj.get("content").isJsonObject()) {
            JsonObject c = obj.getAsJsonObject("content");
            s = prim(c, "text", prim(c, "thinking", prim(c, "data", "")));
        }
        if (s.isEmpty() && obj.has("delta") && obj.get("delta").isJsonObject()) {
            JsonObject d = obj.getAsJsonObject("delta");
            s = prim(d, "thinking", prim(d, "text", prim(d, "data", "")));
        }
        return s;
    }

    static String prim(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return fallback;
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String shorten(String s, int n) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').trim();
        return t.length() <= n ? t : t.substring(0, Math.max(0, n - 1)) + "…";
    }
}
