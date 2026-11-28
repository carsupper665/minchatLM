package lunchtime.ai;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Short-lived CLI processes. Stdout and stderr are always drained on daemon
 * threads before {@code waitFor}, so a child that keeps the pipe open cannot
 * stall the caller past the timeout.
 */
final class CliExec {
    static final class Out {
        final int exitCode;
        final String stdout;
        final String stderr;
        final boolean timedOut;

        Out(int exitCode, String stdout, String stderr, boolean timedOut) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
            this.timedOut = timedOut;
        }
    }

    private CliExec() {}

    /**
     * Run {@code cli} plus {@code args}. When {@code cli.viaWsl} is set, arguments
     * are rewritten and wrapped the same way a real ask is.
     */
    static Out runResolved(CliResolver.Resolved cli, AiConfig cfg, List<String> args, long timeoutMs,
                           boolean redirectError) {
        List<String> argv = new ArrayList<>();
        if (cli != null && cli.invoke != null) argv.add(cli.invoke);
        if (args != null) argv.addAll(args);
        List<String> command = argv;
        Path dir = null;
        if (cli != null && cli.viaWsl && cfg != null) {
            List<String> linux = new ArrayList<>();
            for (String a : argv) linux.add(WslSupport.maybeToWslArg(a));
            command = WslSupport.wrapForWsl(cfg, linux, cfg.workDir());
        } else if (cfg != null) {
            try { dir = cfg.workDir(); } catch (Exception ignored) {}
        }
        final CliResolver.Resolved resolved = cli;
        final AiConfig config = cfg;
        return run(command, dir, timeoutMs, redirectError, pb -> {
            if (resolved != null && config != null) WslSupport.enrichPath(pb, resolved.path, config);
        });
    }

    static Out run(List<String> command, Path directory, long timeoutMs, boolean redirectError) {
        return run(command, directory, timeoutMs, redirectError, null);
    }

    static Out run(List<String> command, Path directory, long timeoutMs, boolean redirectError,
                   Consumer<ProcessBuilder> prepare) {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            if (directory != null) pb.directory(directory.toFile());
            pb.redirectErrorStream(redirectError);
            if (prepare != null) prepare.accept(pb);
            process = pb.start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            Thread outThread = pump(process.getInputStream(), out);
            Thread errThread = redirectError ? null : pump(process.getErrorStream(), err);
            outThread.start();
            if (errThread != null) errThread.start();
            boolean finished = process.waitFor(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                try { process.waitFor(500, TimeUnit.MILLISECONDS); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            outThread.join(1000);
            if (errThread != null) errThread.join(1000);
            int code = finished ? process.exitValue() : -1;
            return new Out(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8), !finished);
        } catch (Exception e) {
            if (process != null) process.destroyForcibly();
            return new Out(-1, "", e.toString(), false);
        }
    }

    private static Thread pump(InputStream in, ByteArrayOutputStream into) {
        Thread t = new Thread(() -> {
            try { in.transferTo(into); } catch (Exception ignored) {}
        }, "lunchtime-ai-cli-io");
        t.setDaemon(true);
        return t;
    }
}
