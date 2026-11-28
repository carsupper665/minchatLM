package lunchtime.ai;

/**
 * T-05: a child that stays alive and keeps stdout open must still hit the timeout.
 */
public final class CliExecTimeoutTest {
    public static void main(String[] args) {
        long t0 = System.nanoTime();
        CliExec.Out out = CliExec.run(java.util.List.of("sleep", "30"), null, 500, false);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        int fails = 0;
        if (!out.timedOut) {
            System.out.println("FAIL expected timeout, exit=" + out.exitCode);
            fails++;
        } else System.out.println("ok   timed out");
        if (ms > 1500) {
            System.out.println("FAIL returned in " + ms + " ms");
            fails++;
        } else System.out.println("ok   returned in " + ms + " ms");
        if (fails > 0) System.exit(1);
        System.out.println("CliExecTimeoutTest ok");
    }
}
