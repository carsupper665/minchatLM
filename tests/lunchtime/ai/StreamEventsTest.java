package lunchtime.ai;

import java.util.ArrayList;
import java.util.List;

/**
 * T-05 / REV-09：StreamEvents（各 CLI 串流 / 單一 JSON 輸出解析）的行為保護測試（僅依賴 JDK + Gson）。
 * 目的：將 CliBackend.parseGrok / parseCodexJsonl / parseClaude 收斂到 StreamEvents 之前與之後，
 * 下列解析結果（answer、thinking、session、usage、failed、error、Progress 回呼）都必須維持不變。
 * CliBackend.parse 端的對照測試已存在於 CliParseTest（需 testenv）。
 */
public final class StreamEventsTest {
    private static int fails = 0;

    /** 記錄 Progress 回呼。 */
    static final class Rec implements StreamEvents.Progress {
        final List<String> stages = new ArrayList<>();
        final StringBuilder think = new StringBuilder();
        final StringBuilder answer = new StringBuilder();
        final List<String> tools = new ArrayList<>();
        public void stage(String s) { stages.add(s); }
        public void think(String d) { think.append(d); }
        public void answer(String d) { answer.append(d); }
        public void tool(String l) { tools.add(l); }
    }

    public static void main(String[] args) {
        grokSingleJson();
        grokNdjson();
        grokError();
        codexJsonl();
        codexTurnFailed();
        codexError();
        claudeStreamJson();
        claudeSingleResult();
        claudeResultIsError();
        ignoresNonJson();
        if (fails > 0) {
            System.err.println("StreamEventsTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("StreamEventsTest ok");
    }

    static StreamEvents.Acc feed(String kind, Rec rec, String... lines) {
        StreamEvents.Acc acc = new StreamEvents.Acc();
        for (String l : lines) StreamEvents.applyLine(kind, l, acc, rec);
        return acc;
    }

    static void grokSingleJson() {
        Rec r = new Rec();
        StreamEvents.Acc a = feed("grok", r,
                "{\"sessionId\":\"abc-1\",\"text\":\"你好\",\"thought\":\"想一下\",\"usage\":{\"total_tokens\":99}}");
        eq("grok single answer", "你好", a.answer.toString());
        eq("grok single thinking", "想一下", a.thinking.toString());
        eq("grok single session", "abc-1", a.session);
        eq("grok single usage", 99, a.usage);
        ok("grok single not failed", !a.failed);
        ok("grok single sawJson", a.sawJson);
        eq("grok single progress answer", "你好", r.answer.toString());
    }

    static void grokNdjson() {
        Rec r = new Rec();
        StreamEvents.Acc a = feed("grok", r,
                "{\"type\":\"thought\",\"data\":\"先查\"}",
                "{\"type\":\"thought\",\"data\":\"配方\"}",
                "{\"type\":\"tool_call\",\"toolName\":\"get_recipe\"}",
                "{\"type\":\"text\",\"data\":\"番茄醬\"}",
                "{\"type\":\"text\",\"data\":\"用烹飪鍋\"}",
                "{\"type\":\"end\",\"sessionId\":\"s-2\",\"usage\":{\"input_tokens\":10,\"output_tokens\":5,\"session_tokens\":300}}");
        eq("grok nd thinking", "先查配方", a.thinking.toString());
        eq("grok nd answer", "番茄醬用烹飪鍋", a.answer.toString());
        eq("grok nd session", "s-2", a.session);
        eq("grok nd usage", 15, a.usage);
        eq("grok nd sessionUsage", 300, a.sessionUsage);
        ok("grok nd tool callback", r.tools.contains("工具：get_recipe"));
        ok("grok nd stage 完成", r.stages.contains("完成"));
        ok("grok nd not failed", !a.failed);
        // 包在 event / update 內的串流事件也要解開
        StreamEvents.Acc w = feed("grok", null, "{\"update\":{\"sessionUpdate\":\"agent_thought_chunk\",\"content\":{\"text\":\"包裝\"}}}");
        eq("grok wrapped thought", "包裝", w.thinking.toString());
    }

    static void grokError() {
        StreamEvents.Acc a = feed("grok", null, "{\"type\":\"error\",\"message\":\"rate limited\"}");
        ok("grok error failed", a.failed);
        eq("grok error message", "rate limited", a.error);
    }

    static void codexJsonl() {
        Rec r = new Rec();
        StreamEvents.Acc a = feed("codex", r,
                "{\"type\":\"thread.started\",\"thread_id\":\"tid-1\"}",
                "{\"type\":\"turn.started\"}",
                "{\"type\":\"item.completed\",\"item\":{\"id\":\"i0\",\"type\":\"reasoning\",\"text\":\"推理一\"}}",
                "{\"type\":\"item.completed\",\"item\":{\"id\":\"i1\",\"type\":\"reasoning\",\"text\":\"推理二\"}}",
                "{\"type\":\"item.started\",\"item\":{\"id\":\"i2\",\"type\":\"command_execution\",\"command\":\"ls\"}}",
                "{\"type\":\"item.completed\",\"item\":{\"id\":\"i3\",\"type\":\"agent_message\",\"text\":\"codex hi\"}}",
                "{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":120,\"cached_input_tokens\":10,\"output_tokens\":40,\"reasoning_output_tokens\":5}}");
        eq("codex session", "tid-1", a.session);
        eq("codex thinking 以換行串接", "推理一\n推理二", a.thinking.toString());
        eq("codex progress think 與 acc 一致", "推理一\n推理二", r.think.toString());
        eq("codex answer", "codex hi", a.answer.toString());
        eq("codex usage", 175, a.usage);
        ok("codex tool callback", r.tools.stream().anyMatch(s -> s.startsWith("指令「ls」")));
        ok("codex not failed", !a.failed);
        // agent_message 的 item.updated 會以最新全文取代
        StreamEvents.Acc u = feed("codex", null,
                "{\"type\":\"item.updated\",\"item\":{\"type\":\"agent_message\",\"text\":\"部分\"}}",
                "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":\"部分完整\"}}");
        eq("codex updated -> completed 增量", "部分完整", u.answer.toString());
    }

    static void codexTurnFailed() {
        StreamEvents.Acc a = feed("codex", null,
                "{\"type\":\"thread.started\",\"thread_id\":\"tid-x\"}",
                "{\"type\":\"turn.failed\",\"error\":{\"message\":\"401 Unauthorized\"}}");
        ok("codex turn.failed failed", a.failed);
        eq("codex turn.failed error", "401 Unauthorized", a.error);
        eq("codex turn.failed session 仍保留", "tid-x", a.session);
    }

    static void codexError() {
        StreamEvents.Acc a = feed("codex", null, "{\"type\":\"error\",\"message\":\"stream disconnected\"}");
        ok("codex error failed", a.failed);
        eq("codex error message", "stream disconnected", a.error);
    }

    static void claudeStreamJson() {
        Rec r = new Rec();
        StreamEvents.Acc a = feed("claude", r,
                "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"sid-c\"}",
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"thinking\"}}}",
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"想\"}}}",
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"tool_use\",\"name\":\"search_items\"}}}",
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"claude \"}}}",
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"hi\"}}}",
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"session_id\":\"sid-c\",\"result\":\"claude hi\","
                        + "\"usage\":{\"input_tokens\":110,\"cache_read_input_tokens\":20,\"output_tokens\":45}}");
        eq("claude stream session", "sid-c", a.session);
        eq("claude stream thinking", "想", a.thinking.toString());
        eq("claude stream answer（result 不重複附加）", "claude hi", a.answer.toString());
        eq("claude stream usage", 175, a.usage);
        ok("claude stream tool", r.tools.contains("工具：search_items"));
        ok("claude stream stage 系統：init", r.stages.contains("系統：init"));
        ok("claude stream not failed", !a.failed);
    }

    static void claudeSingleResult() {
        StreamEvents.Acc a = feed("claude", null,
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"session_id\":\"sid-1\",\"result\":\"單一結果\"}");
        eq("claude single answer", "單一結果", a.answer.toString());
        eq("claude single session", "sid-1", a.session);
        ok("claude single not failed", !a.failed);
        // assistant 完整區塊（無 partial messages）
        Rec r = new Rec();
        StreamEvents.Acc b = feed("claude", r,
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"T\"},{\"type\":\"text\",\"text\":\"A\"},"
                        + "{\"type\":\"server_tool_use\",\"name\":\"web_search\"},{\"type\":\"server_tool_use\"}]}}");
        eq("claude assistant thinking", "T", b.thinking.toString());
        eq("claude assistant answer", "A", b.answer.toString());
        eq("claude assistant server tools", List.of("工具：web_search", "工具：server_tool_use"), r.tools);
    }

    static void claudeResultIsError() {
        StreamEvents.Acc a = feed("claude", null,
                "{\"type\":\"result\",\"subtype\":\"error_during_execution\",\"is_error\":true,\"session_id\":\"sid-e\",\"result\":\"Invalid API key\"}");
        ok("claude is_error failed", a.failed);
        eq("claude is_error error 取 result", "Invalid API key", a.error);
    }

    static void ignoresNonJson() {
        StreamEvents.Acc a = feed("grok", null, "", "   ", "not json", "{broken", null);
        ok("non-json 不設定 sawJson", !a.sawJson);
        eq("non-json 無 answer", "", a.answer.toString());
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
