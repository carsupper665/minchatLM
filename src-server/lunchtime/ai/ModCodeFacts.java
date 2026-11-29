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
