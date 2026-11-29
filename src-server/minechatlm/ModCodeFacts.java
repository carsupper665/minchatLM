package minechatlm;

import com.google.gson.JsonPrimitive;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

final class ModCodeFacts {
    private ModCodeFacts() {}

    static final Pattern NAME = Pattern.compile("[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*(?:\\.[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*)*");
    private static final Pattern SOURCE_HEADER = Pattern.compile("\\A(?:\\s*(?:package|import)\\h+[^;\\r\\n]+;)++\\s*");

    static List<String> search(Collection<String> names, String query) {
        String needle = query.trim().toLowerCase(Locale.ROOT);
        return names.stream().filter(n -> n.toLowerCase(Locale.ROOT).contains(needle)).sorted().toList();
    }

    static String stripImports(String source) {
        return SOURCE_HEADER.matcher(source).replaceFirst("");
    }

    static String outline(byte[] data, int budget) {
        var declarations = new ArrayList<String>();
        var fields = new ArrayList<String>();
        new ClassReader(data).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public void visit(int version, int flags, String name, String signature,
                    String parent, String[] interfaces) {
                String kind = (flags & Opcodes.ACC_ANNOTATION) != 0 ? "@interface"
                        : (flags & Opcodes.ACC_INTERFACE) != 0 ? "interface"
                        : (flags & Opcodes.ACC_ENUM) != 0 ? "enum"
                        : (flags & Opcodes.ACC_RECORD) != 0 ? "record" : "class";
                declarations.add(kind + " " + name.replace('/', '.'));
            }

            @Override public FieldVisitor visitField(int flags, String name, String descriptor, String signature, Object value) {
                fields.add("  " + Type.getType(descriptor).getClassName() + " " + name);
                return null;
            }

            @Override public MethodVisitor visitMethod(int flags, String name, String descriptor,
                    String signature, String[] exceptions) {
                if (name.startsWith("<")) return null;
                var arguments = new StringJoiner(", ");
                for (Type argument : Type.getArgumentTypes(descriptor)) arguments.add(argument.getClassName());
                declarations.add("  " + Type.getReturnType(descriptor).getClassName() + " " + name + "(" + arguments + ")");
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!fields.isEmpty()) declarations.add(1, fields.removeFirst());
        declarations.addAll(fields);
        var outline = new StringJoiner("\n");
        for (String line : declarations) {
            int cost = Tokens.estimate(new JsonPrimitive(line + "\n").toString());
            if (cost > budget) {
                if (budget > 0) outline.add("…");
                break;
            }
            outline.add(line);
            budget -= cost;
        }
        return outline.toString();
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
    static boolean platformClass(String name) {
        return name.startsWith("net.minecraft.") || name.startsWith("com.mojang.") || name.startsWith("net.neoforged.");
    }

    static String modClassName(String classPath) {
        if (!classPath.endsWith(".class")) return null;
        String name = classPath.substring(0, classPath.length() - 6).replace('/', '.');
        return !platformClass(name) && NAME.matcher(name).matches() ? name : null;
    }

    static boolean matchesReference(byte[] bytes, String self, String query) throws IOException {
        var reader = new ClassReader(bytes);
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset != 0 && reader.readByte(offset - 1) == 8 && query.equals(reader.readConst(i, buffer))) return true;
        }
        String name = query.replace('/', '.');
        return !name.equals(self) && NAME.matcher(name).matches() && classReferences(bytes).contains(name);
    }

    static SortedSet<String> references(byte[] bytes, String self, Set<String> members) throws IOException {
        var found = classReferences(bytes);
        found.retainAll(members);
        found.remove(self);
        return found;
    }

    private static SortedSet<String> classReferences(byte[] bytes) throws IOException {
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
