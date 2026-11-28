package lunchtime.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Local, no-LLM query rewrite for follow-ups and pronouns.
 * Conversational meta-questions ("剛剛第一個問題問什麼") are left alone
 * so the CLI session, not the KB, answers them.
 */
public final class QueryRewriter {
    private static final Pattern PRONOUN = Pattern.compile(
            "那[一]?[個碗盤杯件台東西是種]|那碗|那盤|那是|那台|它|它們|這個|這[個碗盤杯件台]|剛剛[的那]?|上面那|剛才|上一題|前一題|同一個");
    private static final Pattern META = Pattern.compile(
            "第[一二三1-3]個問題|問了什麼|問什麼|剛才說|你剛剛|上一題是什麼|記得我|還記不記得");
    private static final Pattern HAS_ITEMISH = Pattern.compile(
            "[\\u4e00-\\u9fff]{2,}|[a-z0-9_]+:[a-z0-9_/]+", Pattern.CASE_INSENSITIVE);

    private QueryRewriter() {}

    public static final class Result {
        public final String original;
        public final String rewritten;
        public final List<String> resolvedIds;
        public final boolean followUp;
        public final boolean conversational;

        Result(String original, String rewritten, List<String> resolvedIds, boolean followUp, boolean conversational) {
            this.original = original == null ? "" : original;
            this.rewritten = rewritten == null || rewritten.isBlank() ? this.original : rewritten;
            this.resolvedIds = resolvedIds == null ? List.of() : List.copyOf(resolvedIds);
            this.followUp = followUp;
            this.conversational = conversational;
        }
    }

    public static Result rewrite(String question, List<String> focusIds) {
        String q = question == null ? "" : question.trim();
        List<String> focus = new ArrayList<>();
        if (focusIds != null) {
            for (String id : focusIds) if (id != null && !id.isBlank() && !focus.contains(id)) focus.add(id);
        }
        boolean conversational = !q.isEmpty() && META.matcher(q).find();
        if (conversational) {
            return new Result(q, q, focus, false, true);
        }
        boolean pronoun = !q.isEmpty() && PRONOUN.matcher(q).find();
        boolean shortBare = q.length() <= 12 && !HAS_ITEMISH.matcher(q).find();
        boolean followUp = !focus.isEmpty() && (pronoun || shortBare);
        if (!followUp) {
            return new Result(q, q, focus, false, false);
        }
        StringBuilder hint = new StringBuilder();
        KnowledgeIndex idx = KnowledgeBase.index();
        int n = 0;
        for (String id : focus) {
            if (n >= 4) break;
            if (n > 0) hint.append("、");
            String name = idx != null ? idx.displayName(id) : id;
            hint.append(name);
            n++;
        }
        String rewritten = q + "（可能指：" + hint + "）";
        return new Result(q, rewritten, focus, true, false);
    }
}
