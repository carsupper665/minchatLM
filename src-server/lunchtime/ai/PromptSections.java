package lunchtime.ai;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Builds and measures the prompt sent to the CLI, section by section, so we can
 * keep a typical request well under ~8K tokens and log what each part costs.
 */
public final class PromptSections {
    public static final int HISTORY_TURNS = 3;
    public static final int HISTORY_TOKENS_PER_TURN = 400;
    public static final int RECIPE_TOKEN_CAP = 800;
    public static final int TARGET_TOTAL_TOKENS = 8000;

    public String system = "";
    public String context = "";
    public String knowledge = "";
    public String history = "";
    public String recipe = "";
    public String question = "";
    public String imageNote = "";

    public String build() {
        StringBuilder sb = new StringBuilder();
        if (!system.isBlank()) sb.append(system);
        if (!context.isBlank()) sb.append(context);
        if (!knowledge.isBlank()) sb.append(knowledge);
        if (!history.isBlank()) sb.append(history);
        if (!recipe.isBlank()) sb.append(recipe);
        if (!question.isBlank()) sb.append(question);
        if (!imageNote.isBlank()) sb.append(imageNote);
        return sb.toString();
    }

    public int bytes(String s) {
        return (s == null || s.isEmpty()) ? 0 : s.getBytes(StandardCharsets.UTF_8).length;
    }

    public int tokens(String s) { return Tokens.estimate(s); }

    public String report() {
        String all = build();
        return "system=" + bytes(system) + "B/~" + tokens(system)
                + "  context=" + bytes(context) + "B/~" + tokens(context)
                + "  kb=" + bytes(knowledge) + "B/~" + tokens(knowledge)
                + "  history=" + bytes(history) + "B/~" + tokens(history)
                + "  recipe=" + bytes(recipe) + "B/~" + tokens(recipe)
                + "  question=" + bytes(question) + "B/~" + tokens(question)
                + "  images=" + bytes(imageNote) + "B/~" + tokens(imageNote)
                + "  total=" + bytes(all) + "B/~" + tokens(all);
    }

    public void log(String label) {
        LunchtimeAi.LOGGER.info("[lunchtime-ai] prompt sections {}: {}", label, report());
    }

    /**
     * Last few user/assistant turns, truncated, with image payloads omitted
     * (a one-line note if images were present). Never includes thinking dumps.
     */
    public static String formatRecentHistory(UUID playerId, String currentQuestion, int turns, int tokensPerTurn) {
        List<ConversationStore.Msg> all = ConversationStore.get(playerId);
        List<ConversationStore.Msg> picked = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0 && picked.size() < turns * 2; i--) {
            ConversationStore.Msg m = all.get(i);
            if (m == null) continue;
            String role = m.role == null ? "" : m.role;
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            // Skip the current user question if it was already appended to the store.
            if ("user".equals(role) && currentQuestion != null && currentQuestion.equals(m.text) && picked.isEmpty()) {
                continue;
            }
            picked.add(0, m);
        }
        if (picked.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("\n【最近對話（只附上最近幾輪文字，已截斷；不重送舊圖片）】\n");
        for (ConversationStore.Msg m : picked) {
            String role = "user".equals(m.role) ? "玩家" : "助手";
            String text = m.text == null ? "" : m.text.strip();
            text = trimTokens(text, tokensPerTurn);
            sb.append(role).append("：").append(text);
            if (m.images != null && !m.images.isEmpty()) {
                sb.append("\n（當時附上了 ").append(m.images.size()).append(" 張圖片，此處不重送。）");
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    public static String trimTokens(String text, int maxTokens) {
        if (text == null) return "";
        if (Tokens.estimate(text) <= maxTokens) return text;
        // Approximate: walk until the budget is hit.
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int n = Character.charCount(cp);
            String piece = text.substring(i, i + n);
            int add = Tokens.estimate(piece);
            if (used + add > maxTokens) break;
            sb.append(piece);
            used += Math.max(1, add);
            i += n;
        }
        return sb + "…";
    }
}
