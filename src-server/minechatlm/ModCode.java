package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.neoforged.fml.ModList;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import net.neoforged.fml.loading.FMLPaths;

import java.io.*;
import java.nio.file.*;
import java.security.DigestInputStream;
import java.util.*;
import java.util.concurrent.*;


final class ModCode {
    private ModCode() {}

    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), task -> {
                var thread = new Thread(task, "mine-chat-lm-mod-code");
                thread.setDaemon(true);
                return thread;
            });
    private static final int CAP = KbTools.RESULT_TOKEN_CAP;

    static JsonObject find(String id, String modid, String query) {
        if (!id.isBlank()) {
            if (!modid.isBlank() || !query.isBlank() || id.length() > 256) return error("expected id or modid + query");
            return run(() -> inspect(id));
        }
        if (modid.isBlank() || query.isBlank()) return error("expected id or modid + query");
        return run(() -> {
            Path path = jarFor(modid);
            if (path == null) return error("unknown mod jar");
            try (var zip = open(path)) {
                var out = success();
                out.addProperty("source", path.getFileName().toString());
                addList(out, "classes", ModCodeFacts.search(members(zip), query));
                return out;
            }
        });
    }

    private static JsonObject inspect(String id) throws IOException {
        ResourceLocation key = ResourceLocation.tryParse(id);
        var out = BlockInspector.inspect(id);
        if (key == null) return out;
        boolean menu = BuiltInRegistries.MENU.containsKey(key);
        if (!out.get("ok").getAsBoolean()) {
            if (!menu) return out;
            out = success();
            out.addProperty("id", id);
        }
        if (menu) out.addProperty("menu_type_id", key.toString());
        // MenuType loses its generic argument at runtime. Inspect concrete menu
        // types referenced by the block/BE instead of opening a menu in a world.
        var candidates = new TreeSet<String>();
        var constructed = new TreeSet<String>();
        Path owner = jarFor(key.getNamespace());
        if (owner != null) try (var zip = open(owner)) {
            Set<String> names = members(zip);
            for (String field : List.of("block_class_chain", "block_entity_class_chain", "item_class")) {
                if (!out.has(field) || out.get(field).isJsonNull()) continue;
                var types = new ArrayList<String>();
                if (out.get(field).isJsonArray()) out.getAsJsonArray(field).forEach(e -> types.add(e.getAsString()));
                else types.add(out.get(field).getAsString());
                for (String type : types) {
                    if (!names.contains(type)) continue;
                    byte[] data = bytes(zip, type);
                    collectMenus(data, constructed);
                    for (String ref : ModCodeFacts.references(data, type, names)) {
                        if (isMenu(ref)) candidates.add(ref);
                    }
                }
            }
            if (menu && candidates.isEmpty()) {
                String stem = key.getPath().replace("_", "").toLowerCase(Locale.ROOT);
                for (String n : names) {
                    String simple = n.substring(n.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                    if (simple.contains(stem) && isMenu(n)) candidates.add(n);
                }
            }
        }
        if (constructed.size() == 1) out.addProperty("menu_class", constructed.first());
        else if (!constructed.isEmpty()) addList(out, "menu_classes", constructed);
        candidates.removeAll(constructed);
        addList(out, "menu_class_candidates", candidates);
        if (Tokens.estimate(out.toString()) > CAP) {
            out.addProperty("truncated", true);
            out.remove("code_hints");
            for (String field : List.of("block_class_chain", "block_entity_class_chain", "menu_class_candidates")) {
                if (!out.has(field)) continue;
                var array = out.getAsJsonArray(field);
                while (array.size() > 0 && Tokens.estimate(out.toString()) > CAP) array.remove(array.size() - 1);
            }
        }
        return out;
    }

    // MenuProvider.createMenu can declare the abstract base type while directly
    // constructing the concrete menu. Read those instructions without invoking it.
    private static void collectMenus(byte[] data, Set<String> menus) {
        new ClassReader(data).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public MethodVisitor visitMethod(int flags, String name, String descriptor,
                    String signature, String[] exceptions) {
                if (!name.equals("createMenu") || !descriptor.startsWith("(ILnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/entity/player/Player;)"))
                    return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitTypeInsn(int opcode, String type) {
                        String binary = type.replace('/', '.');
                        if (opcode == Opcodes.NEW && isMenu(binary)) menus.add(binary);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    private static boolean isMenu(String name) {
        if (name.contains(".client.")) return false;
        try {
            return AbstractContainerMenu.class.isAssignableFrom(Class.forName(name, false, ModCode.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError | RuntimeException ignored) { return false; }
    }

    static JsonObject read(String name, String method) {
        if (name.length() > 512 || !ModCodeFacts.NAME.matcher(name).matches()
                || method.length() > 256 || (!method.isEmpty() && !method.matches("[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*")))
            return error("invalid class or method");
        return run(() -> {
            if (ModCodeFacts.platformClass(name)) return signatures(name, method);
            for (var mod : ModList.get().getMods()) {
                if (mod.getModId().equals("minecraft") || mod.getModId().equals("neoforge")) continue;
                var file = mod.getOwningFile().getFile();
                if (!Files.isRegularFile(file.findResource(entry(name)))) continue;
                Path path = file.getFilePath();
                if (!Files.isRegularFile(path)) continue;
                try (var zip = open(path)) {
                    if (!Files.isRegularFile(zip.getPath(entry(name)))) continue;
                    byte[] data = bytes(zip, name);
                    String source = ModCodeFacts.method(source(path, name, data), method);
                    if (source.isBlank()) return error("method not found in decompiled source");
                    var out = success();
                    out.addProperty("source", path.getFileName() + "!/" + entry(name) + (method.isEmpty() ? "" : "#" + method));
                    addList(out, "references", ModCodeFacts.references(data, name, members(zip)));
                    if (method.isEmpty()) {
                        out.addProperty("code", ModCodeFacts.stripImports(source));
                        if (Tokens.estimate(out.toString()) <= CAP) return out;
                        out.addProperty("code", "");
                        out.addProperty("truncated", true);
                        out.addProperty("note", "類別大綱。指定 method 可讀完整方法。");
                        out.addProperty("code", ModCodeFacts.outline(data, CAP - Tokens.estimate(out.toString())));
                        return out;
                    }
                    int budget = Math.max(1, CAP - Tokens.estimate(out.toString()) - 32);
                    String excerpt = ModCodeFacts.truncate(source, budget);
                    if (!excerpt.equals(source)) out.addProperty("truncated", true);
                    out.addProperty("code", excerpt);
                    while (Tokens.estimate(out.toString()) > CAP && excerpt.length() > 1) {
                        out.addProperty("truncated", true);
                        excerpt = ModCodeFacts.truncate(excerpt, Math.max(1, Tokens.estimate(excerpt) * 3 / 4));
                        out.addProperty("code", excerpt);
                    }
                    return out;
                }
            }
            return error("class not found in loaded mod jars");
        });
    }

    private static JsonObject signatures(String name, String method) throws ClassNotFoundException {
        Class<?> type = Class.forName(name, false, ModCode.class.getClassLoader());
        var out = success();
        out.addProperty("source", type.toGenericString());
        var signatures = Arrays.stream(type.getDeclaredMethods())
                .filter(m -> method.isEmpty() || m.getName().equals(method))
                .map(java.lang.reflect.Method::toString).sorted().toList();
        if (!method.isEmpty() && signatures.isEmpty()) return error("method not found");
        addList(out, "signatures", signatures);
        return out;
    }

    private static Path jarFor(String modid) {
        if (modid.equals("minecraft") || modid.equals("neoforge")) return null;
        var info = ModList.get().getModFileById(modid);
        if (info == null) return null;
        Path path = info.getFile().getFilePath();
        return Files.isRegularFile(path) ? path : null;
    }

    record ItemClasses(String modName, String version, String jar, String item, String block, String blockEntity) {}

    static ItemClasses itemClasses(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null) return null;
        var file = ModList.get().getModFileById(key.getNamespace());
        if (file == null) return null;
        JsonObject classes = BlockInspector.inspect(id);
        String itemClass = className(classes, "item_class");
        if (itemClass.isEmpty()) return null;
        for (var mod : file.getMods()) {
            if (!mod.getModId().equals(key.getNamespace())) continue;
            return new ItemClasses(mod.getDisplayName(), ModVersion.of(mod), file.getFile().getFileName(),
                    itemClass, className(classes, "block_class"), className(classes, "block_entity_class"));
        }
        return null;
    }

    private static String className(JsonObject classes, String field) {
        var value = classes.get(field);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static Set<String> members(FileSystem zip) throws IOException {
        var names = new HashSet<String>();
        Path root = zip.getPath("/");
        try (var entries = Files.walk(root)) {
            entries.map(root::relativize).map(Path::toString).map(ModCodeFacts::modClassName)
                    .filter(Objects::nonNull).forEach(names::add);
        }
        return names;
    }

    private static String entry(String name) { return name.replace('.', '/') + ".class"; }
    private static FileSystem open(Path path) throws IOException { return FileSystems.newFileSystem(path, Map.of()); }

    private static byte[] bytes(FileSystem zip, String name) throws IOException {
        try (var in = Files.newInputStream(zip.getPath(entry(name)))) {
            byte[] data = in.readNBytes(8 * 1024 * 1024 + 1);
            if (data.length > 8 * 1024 * 1024) throw new IOException("class too large");
            return data;
        }
    }

    private static String source(Path jar, String name, byte[] data) throws Exception {
        var digest = ModCodeFacts.sha256();
        try (var stream = new DigestInputStream(Files.newInputStream(jar), digest)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        Path cache = FMLPaths.GAMEDIR.get().resolve(".cache/mine-chat-lm/vineflower-1.11.1");
        Files.createDirectories(cache);
        Path result = cache.resolve(ModCodeFacts.cacheKey(digest.digest(), name) + ".java");
        if (Files.isRegularFile(result)) return Files.readString(result);
        Path temp = Files.createTempDirectory(cache, "decompile-");
        try {
            Path tool = temp.resolve("vineflower.jar");
            try (var in = ModCode.class.getResourceAsStream("decompiler/vineflower.jar")) {
                if (in == null) throw new IOException("missing bundled Vineflower");
                Files.copy(in, tool);
            }
            String simple = name.substring(name.lastIndexOf('.') + 1);
            Path input = temp.resolve(simple + ".class");
            Files.write(input, data);
            Path dest = Files.createDirectory(temp.resolve("source"));
            String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                    "-Xmx256m", "-jar", tool.toString(), "-din=0", "-thr=1", "-ind=   ", input.toString(), dest.toString())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if (!process.waitFor(16, TimeUnit.SECONDS)) throw new IOException("decompiler timed out");
                if (process.exitValue() != 0) throw new IOException("decompiler failed");
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
            try (var files = Files.walk(dest)) {
                Path output = files.filter(p -> p.getFileName().toString().equals(simple + ".java")).findFirst()
                        .orElseThrow(() -> new IOException("decompiler produced no source"));
                if (Files.size(output) > 8 * 1024 * 1024) throw new IOException("decompiled class too large");
                String source = Files.readString(output);
                Files.move(output, result, StandardCopyOption.ATOMIC_MOVE);
                return source;
            }
        } finally {
            try (var files = Files.walk(temp)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    private static void addList(JsonObject out, String field, Iterable<String> values) {
        var array = new JsonArray();
        out.add(field, array);
        for (String value : values) {
            array.add(value);
            if (Tokens.estimate(out.toString()) > CAP - 48 || array.size() > 32) {
                array.remove(array.size() - 1);
                out.addProperty("truncated", true);
                break;
            }
        }
    }

    private static JsonObject run(Callable<JsonObject> task) {
        Future<JsonObject> future;
        try { future = WORKER.submit(task); }
        catch (RejectedExecutionException e) { return error("mod code worker busy"); }
        try {
            JsonObject result = future.get(20, TimeUnit.SECONDS);
            if (Tokens.estimate(result.toString()) <= CAP) return result;
            var limited = error("registry metadata exceeds result limit");
            limited.addProperty("truncated", true);
            return limited;
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error("interrupted");
        } catch (TimeoutException e) {
            return error("mod code lookup timed out");
        } catch (ExecutionException e) {
            return error(ModCodeFacts.truncate(e.getCause().toString(), 120));
        } finally {
            future.cancel(true);
            WORKER.purge();
        }
    }

    private static JsonObject success() {
        var out = new JsonObject();
        out.addProperty("ok", true);
        return out;
    }

    private static JsonObject error(String message) {
        var out = new JsonObject();
        out.addProperty("ok", false);
        out.addProperty("error", message);
        return out;
    }
}
