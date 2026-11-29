package lunchtime.ai;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

final class ModCodeFacts {
    private ModCodeFacts() {}

    static final Pattern NAME = Pattern.compile("[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*(?:\\.[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*)*");

    static List<String> search(Collection<String> names, String query) {
        String needle = query.trim().toLowerCase(Locale.ROOT);
        return names.stream().filter(n -> n.toLowerCase(Locale.ROOT).contains(needle)).sorted().toList();
    }

    static String truncate(String s, int tokens) {
        if (Tokens.estimate(s) <= tokens) return s;
        int end = 0, units = 0;
        while (end < s.length()) {
            int cp = s.codePointAt(end);
            units += Tokens.isCjk(cp) ? 4 : 1;
            if (units > (tokens - 1) * 4) break;
            end += Character.charCount(cp);
        }
        return s.substring(0, end) + "…";
    }

    record ClassExcerpt(String code, boolean truncated) {}

    private static final Pattern PREAMBLE = Pattern.compile(
            "\\A(?:(?:\\s+|//[^\\r\\n]*|/\\*(?s:.*?)\\*/)*+(?:package|import)\\s+[^;]+;)+");
    private static final Pattern TOKENS = Pattern.compile(
            "//[^\\r\\n]*|/\\*.*?\\*/|\"\"\"(?:\\\\.|(?!\"\"\").)*+\"\"\""
                    + "|\"(?:\\\\.|[^\"\\\\])*+\"|'(?:\\\\.|[^'\\\\])*+'"
                    + "|(class|interface|enum|record)\\s+(?=\\p{javaJavaIdentifierStart})|[^\\s{}();=/\"'@]++|\\S",
            Pattern.DOTALL);
    private static final Pattern METHOD_END = Pattern.compile("\\)\\s*(?:throws\\s+[\\w.$,\\s]+)?$");
    private static final String OUTLINE_HINT = "// 類別大綱。指定 method 可讀完整方法\n";

    static ClassExcerpt classExcerpt(String source, int budget) {
        String code = PREAMBLE.matcher(source).replaceFirst("").strip();
        if (Tokens.estimate(code) <= budget) return new ClassExcerpt(code, false);
        return new ClassExcerpt(classOutline(code, budget), true);
    }

    // Track declaration boundaries without treating comments or literals as code.
    // Braced field initializers continue until their semicolon.
    private static String classOutline(String code, int budget) {
        var outline = new StringBuilder(OUTLINE_HINT);
        var members = new ArrayList<String>();
        int remaining = budget - Tokens.estimate(OUTLINE_HINT + "\n}");
        int memberBudget = 0;
        int depth = 0, parentheses = 0, start = -1, initializer = -1;
        boolean enumConstants = false, hasMethod = false;
        String type = null;
        var tokens = TOKENS.matcher(code);
        while (tokens.find()) {
            int position = tokens.start();
            char symbol = code.charAt(position);
            if (symbol == '/' && tokens.end() - position > 1) continue;
            if (depth > 1) {
                if (symbol == '{') depth++;
                if (symbol == '}') {
                    depth--;
                    if (depth == 1 && initializer < 0 && !enumConstants) start = -1;
                }
                continue;
            }
            if (start < 0) start = position;
            if (symbol == '(') parentheses++;
            if (symbol == ')') parentheses--;
            if (parentheses != 0) continue;
            if (initializer < 0 && tokens.start(1) >= 0) type = tokens.group(1);
            if (symbol == '}') break;
            if (symbol == '=' && initializer < 0) initializer = position;
            if (symbol != '{' && symbol != ';') continue;

            if (depth == 0 && symbol == '{') {
                String header = code.substring(start, position).stripTrailing() + " {";
                if (Tokens.estimate(header) > remaining) {
                    return remaining > 0 ? OUTLINE_HINT + truncate(header, remaining) : truncate(OUTLINE_HINT, budget);
                }
                enumConstants = "enum".equals(type);
                outline.append(header);
                remaining -= Tokens.estimate(header);
                memberBudget = remaining;
                start = -1;
            } else if (depth == 1 && !enumConstants && (symbol == ';' || initializer < 0)) {
                int end = initializer < 0 ? position : initializer;
                String declaration = code.substring(start, end).stripTrailing();
                if (!declaration.isEmpty() && !declaration.equals("static")
                        && type == null) {
                    String member = "\n   " + declaration + ";";
                    int cost = Tokens.estimate(member);
                    boolean method = initializer < 0 && (symbol == '{' || METHOD_END.matcher(declaration).find());
                    // Leave a method name to look up even when fields fill the budget.
                    if (method && !hasMethod && cost <= memberBudget) {
                        while (cost > remaining) remaining += Tokens.estimate(members.removeLast());
                    }
                    if (cost <= remaining) {
                        members.add(member);
                        remaining -= cost;
                        hasMethod |= method;
                    }
                }
            }
            type = null;
            if (symbol == '{') depth++;
            else {
                start = initializer = -1;
                enumConstants = false;
            }
        }
        members.forEach(outline::append);
        return truncate(outline.append("\n}").toString(), budget);
    }

    static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    static String cacheKey(byte[] jarDigest, String name) {
        MessageDigest digest = sha256();
        digest.update(jarDigest);
        return HexFormat.of().formatHex(digest.digest(name.getBytes(StandardCharsets.UTF_8)));
    }

    // CONSTANT_Class entries also cover owners of field/method accesses. Signatures
    // and descriptors carry additional types (including generic type arguments).
    static SortedSet<String> references(byte[] bytes, String self, Set<String> members) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt() != 0xCAFEBABE) throw new IOException("invalid class file");
        in.skipNBytes(4);
        int count = in.readUnsignedShort();
        String[] utf = new String[count];
        var classes = new BitSet(count);
        var literals = new BitSet(count);
        for (int i = 1; i < count; i++) {
            switch (in.readUnsignedByte()) {
                case 1 -> utf[i] = in.readUTF();
                case 7 -> classes.set(in.readUnsignedShort());
                case 8 -> literals.set(in.readUnsignedShort());
                case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipNBytes(4);
                case 5, 6 -> { in.skipNBytes(8); i++; }
                case 15 -> in.skipNBytes(3);
                case 16, 19, 20 -> in.skipNBytes(2);
                default -> throw new IOException("invalid constant pool");
            }
        }
        var found = new TreeSet<String>();
        for (int i = 1; i < count; i++) {
            if (utf[i] == null) continue;
            if (classes.get(i)) found.add(utf[i].replace('/', '.'));
            if (!literals.get(i)) {
                var m = DESCRIPTOR.matcher(utf[i]);
                while (m.find()) found.add(m.group(1).replace('/', '.'));
            }
        }
        found.retainAll(members);
        found.remove(self);
        return found;
    }

    private static final Pattern DESCRIPTOR = Pattern.compile("L([\\w$/]+)[;<]");

    // Vineflower emits member declarations and their closing braces at the
    // same indent. Keep overloads, including package-private declarations.
    static String method(String source, String method) {
        if (method.isEmpty()) return source;
        var declaration = Pattern.compile("(?m)^(   )(?=\\S)(?:[\\w$@.,<>?\\[\\] \\t]+[ \\t]+)?"
                + Pattern.quote(method) + "[ \\t]*\\([^;{}]*\\)\\s*(?:throws [\\w.$, \\t]+)?[;{]");
        var matches = declaration.matcher(source);
        var result = new StringJoiner("\n\n");
        int start = 0;
        while (matches.find(start)) {
            int end = matches.end();
            if (source.charAt(end - 1) == '{') {
                var close = Pattern.compile("(?m)^" + Pattern.quote(matches.group(1)) + "\\}").matcher(source);
                if (!close.find(end)) break;
                end = close.end();
            }
            result.add(source.substring(matches.start(), end));
            start = end;
        }
        return result.toString();
    }
}
