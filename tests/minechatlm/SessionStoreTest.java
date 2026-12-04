package minechatlm;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

public final class SessionStoreTest {
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String LEGACY_JSON = """
            {
              "%s": {"playerUuid":"%s","playerName":"艾莉絲","turns":3,"focusIds":["minecraft:stone"]},
              "%s": {"playerUuid":"%s","playerName":"鮑伯","turns":7,"grokSessionId":"bob-session"}
            }
            """.formatted(ALICE, ALICE, BOB, BOB);

    private enum Fault { NONE, PARTIAL_WRITE, BEFORE_MOVE, UNSUPPORTED_ATOMIC_MOVE }

    private static Fault fault = Fault.NONE;

    private final Method load;
    private final Method save;
    private final Method get;
    private final Object diskLock;
    private final Path file;
    private final List<String> initialFiles;

    private SessionStoreTest(Path root) throws Exception {
        Class<?> store = faultableStore();
        load = store.getMethod("load");
        save = store.getMethod("save");
        get = store.getMethod("get", UUID.class);
        Field lock = store.getDeclaredField("DISK_LOCK");
        lock.setAccessible(true);
        diskLock = lock.get(null);
        AiConfig.loadAt(root);
        file = root.resolve("sessions.json");
        Files.writeString(file, LEGACY_JSON);
        initialFiles = directoryEntries();
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("mine-chat-lm-sessions-test");
        try {
            SessionStoreTest test = new SessionStoreTest(root);
            test.loadRemovesStaleTempFiles();
            test.roundTrip();
            test.failedSaveLeavesPreviousFile(Fault.PARTIAL_WRITE);
            test.failedSaveLeavesPreviousFile(Fault.BEFORE_MOVE);
            test.failedSaveLeavesPreviousFile(Fault.UNSUPPORTED_ATOMIC_MOVE);
            test.interleavedSaves(Fault.NONE);
            test.interleavedSaves(Fault.BEFORE_MOVE);
            System.out.println("SessionStoreTest ok");
        } finally {
            List<Path> paths;
            try (var tree = Files.walk(root)) {
                paths = tree.sorted(Comparator.reverseOrder()).toList();
            }
            for (Path path : paths) Files.delete(path);
        }
    }

    private void loadRemovesStaleTempFiles() throws Exception {
        Files.writeString(file.resolveSibling("sessions-first.tmp"), "{");
        Files.writeString(file.resolveSibling("sessions-second.tmp"), "{}");
        checkReload(3, 7);
        checkNoTempFiles();
    }

    private void roundTrip() throws Exception {
        checkReload(3, 7);
        session(ALICE).turns = 4;
        session(BOB).turns = 8;
        save.invoke(null);
        checkNoTempFiles();
        checkReload(4, 8);
    }

    private void failedSaveLeavesPreviousFile(Fault failure) throws Exception {
        byte[] previous = Files.readAllBytes(file);
        int previousTurns = session(ALICE).turns;
        session(ALICE).turns++;
        fault = failure;
        save.invoke(null);
        check(fault == Fault.NONE, "did not inject " + failure);
        check(Arrays.equals(previous, Files.readAllBytes(file)), failure + " changed sessions.json");
        checkNoTempFiles();
        checkReload(previousTurns, 8);

        session(ALICE).turns++;
        save.invoke(null);
        checkNoTempFiles();
        checkReload(previousTurns + 1, 8);
    }

    private void interleavedSaves(Fault newerFailure) throws Exception {
        FutureTask<Void> olderSave = new FutureTask<>(() -> {
            save.invoke(null);
            return null;
        });
        Thread older = new Thread(olderSave, "older-session-save");
        older.setDaemon(true);
        synchronized (diskLock) {
            session(ALICE).turns = 20;
            older.start();
            awaitDiskLock(older);
            session(ALICE).turns = 21;
            fault = newerFailure;
            save.invoke(null);
            check(fault == Fault.NONE, "did not inject " + newerFailure);
        }
        olderSave.get(5, TimeUnit.SECONDS);
        checkNoTempFiles();
        checkReload(newerFailure == Fault.NONE ? 21 : 20, 8);
    }

    private void awaitDiskLock(Thread thread) throws InterruptedException {
        var threads = ManagementFactory.getThreadMXBean();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            ThreadInfo info = threads.getThreadInfo(thread.threadId());
            if (info != null && info.getThreadState() == Thread.State.BLOCKED
                    && info.getLockOwnerId() == Thread.currentThread().threadId()
                    && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(diskLock)) {
                return;
            }
            Thread.sleep(1);
        }
        throw new AssertionError("older snapshot did not reach the disk lock");
    }

    private PlayerSession session(UUID id) throws Exception {
        PlayerSession session = (PlayerSession) get.invoke(null, id);
        check(session != null, "missing player " + id);
        return session;
    }

    private void checkReload(int aliceTurns, int bobTurns) throws Exception {
        load.invoke(null);
        PlayerSession alice = session(ALICE);
        PlayerSession bob = session(BOB);
        check(alice.turns == aliceTurns && ALICE.equals(alice.uuid()) && alice.playerName.equals("艾莉絲")
                && alice.focusIds.equals(List.of("minecraft:stone")), "incorrect Alice record");
        check(bob.turns == bobTurns && BOB.equals(bob.uuid()) && bob.playerName.equals("鮑伯")
                && bob.grokSessionId.equals("bob-session"), "incorrect Bob record");
    }

    private void checkNoTempFiles() throws IOException {
        check(directoryEntries().equals(initialFiles), "unexpected session files");
    }

    private List<String> directoryEntries() throws IOException {
        try (var files = Files.list(file.getParent())) {
            return files.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    // Substitute just the two filesystem calls in save(), leaving its locking and error handling intact.
    private static Class<?> faultableStore() throws IOException, ClassNotFoundException {
        String name = "minechatlm.SessionStore";
        try (var bytes = SessionStoreTest.class.getResourceAsStream("SessionStore.class")) {
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(reader, 0);
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(int access, String method, String descriptor,
                        String signature, String[] exceptions) {
                    MethodVisitor visitor = super.visitMethod(access, method, descriptor, signature, exceptions);
                    if (!method.equals("save")) return visitor;
                    return new MethodVisitor(Opcodes.ASM9, visitor) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String called,
                                String descriptor, boolean isInterface) {
                            if (owner.equals("java/nio/file/Files") && (called.equals("writeString") || called.equals("move"))) {
                                owner = "minechatlm/SessionStoreTest";
                            }
                            super.visitMethodInsn(opcode, owner, called, descriptor, isInterface);
                        }
                    };
                }
            }, 0);
            ClassLoader loader = new ClassLoader(SessionStoreTest.class.getClassLoader()) {
                @Override
                protected Class<?> loadClass(String className, boolean resolve) throws ClassNotFoundException {
                    if (!className.equals(name) && !className.startsWith(name + "$")) {
                        return super.loadClass(className, resolve);
                    }
                    Class<?> loaded = findLoadedClass(className);
                    if (loaded == null) {
                        try (var nested = getResourceAsStream(className.replace('.', '/') + ".class")) {
                            byte[] code = className.equals(name) ? writer.toByteArray() : nested.readAllBytes();
                            loaded = defineClass(className, code, 0, code.length);
                        } catch (IOException e) {
                            throw new ClassNotFoundException(className, e);
                        }
                    }
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }
            };
            return loader.loadClass(name);
        }
    }

    public static Path writeString(Path path, CharSequence text, Charset charset, OpenOption... options) throws IOException {
        if (fault == Fault.PARTIAL_WRITE) {
            fault = Fault.NONE;
            Files.writeString(path, "{", charset, options);
            throw new IOException("injected partial write");
        }
        return Files.writeString(path, text, charset, options);
    }

    public static Path move(Path from, Path to, CopyOption... options) throws IOException {
        check(from.getParent().equals(to.getParent()), "snapshot must be in the session directory");
        List<CopyOption> moveOptions = List.of(options);
        check(moveOptions.contains(StandardCopyOption.ATOMIC_MOVE)
                && moveOptions.contains(StandardCopyOption.REPLACE_EXISTING), "expected atomic replacement");
        if (fault == Fault.BEFORE_MOVE) {
            fault = Fault.NONE;
            throw new IOException("injected failure before replacement");
        }
        if (fault == Fault.UNSUPPORTED_ATOMIC_MOVE) {
            fault = Fault.NONE;
            throw new AtomicMoveNotSupportedException(from.toString(), to.toString(), "injected unsupported move");
        }
        return Files.move(from, to, options);
    }
}
