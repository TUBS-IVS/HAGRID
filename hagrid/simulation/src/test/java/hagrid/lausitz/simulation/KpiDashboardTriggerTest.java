package hagrid.lausitz.simulation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("KpiDashboardTrigger")
class KpiDashboardTriggerTest {

    private static String javaBin() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    @Test
    @DisplayName("buildCommand produces python -X faulthandler -u <script> --run-dir <dir>")
    void buildCommandShape() {
        List<String> cmd = KpiDashboardTrigger.buildCommand(
                Path.of("analysis", "kpi", "build_kpis.py"), Path.of("out", "run1"));
        assertThat(cmd).hasSize(7);
        assertThat(cmd.subList(0, 4)).containsExactly("python", "-X", "faulthandler", "-u");
        assertThat(cmd.get(4)).endsWith("build_kpis.py");
        assertThat(cmd.get(5)).isEqualTo("--run-dir");
        assertThat(cmd.get(6)).endsWith("run1");
    }

    // --- hardening 2026-11-02 ------------------------------------------------------------------

    @Test
    @DisplayName("runOnce returns the real exit code of a failing build")
    void runOnceReturnsTheExitCode() {
        int code = KpiDashboardTrigger.runOnce(List.of(javaBin(), "-cp", ".", "NoSuchMainClass_xyz"), null, 5,
                line -> { });
        assertThat(code).isEqualTo(1);
    }

    @Test
    @DisplayName("runOnce reports a missing executable as NOT_STARTED, not as an exit code")
    void runOnceMissingExecutable() {
        assertThat(KpiDashboardTrigger.runOnce(List.of("definitely-not-a-real-exe-xyz-42"), null, 1, line -> { }))
                .isEqualTo(KpiDashboardTrigger.NOT_STARTED);
    }

    @Test
    @DisplayName("runOnce hands over every output line before it returns (reader joined)")
    void runOnceDeliversTheLastLines() {
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        int code = KpiDashboardTrigger.runOnce(List.of(javaBin(), "-XshowSettings:properties", "-version"), null, 5,
                line -> {
                    try {
                        Thread.sleep(2);   // a slow sink: without the join the method returns first
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    lines.add(line);
                });
        assertThat(code).isZero();
        assertThat(lines).hasSizeGreaterThan(30);
        assertThat(lines.get(lines.size() - 1)).as("the last line of java -version").containsIgnoringCase("vm");
    }

    @Test
    @DisplayName("runWithRetry tries a non-zero exit once more and succeeds on the second attempt")
    void aCrashIsRetriedOnce() {
        AtomicInteger calls = new AtomicInteger();
        boolean ok = KpiDashboardTrigger.runWithRetry(() -> calls.incrementAndGet() == 1 ? -1073741819 : 0, 2);
        assertThat(ok).isTrue();
        assertThat(calls).hasValue(2);
    }

    @Test
    @DisplayName("runWithRetry gives up after the second failure")
    void twoFailuresGiveUp() {
        AtomicInteger calls = new AtomicInteger();
        assertThat(KpiDashboardTrigger.runWithRetry(() -> { calls.incrementAndGet(); return 1; }, 2)).isFalse();
        assertThat(calls).hasValue(2);
    }

    @Test
    @DisplayName("runWithRetry does not retry a timeout, a failed start, an interrupted wait or a failure after the start")
    void timeoutAndNotStartedAreNotRetried() {
        for (int code : new int[] {KpiDashboardTrigger.TIMED_OUT, KpiDashboardTrigger.NOT_STARTED,
                KpiDashboardTrigger.INTERRUPTED, KpiDashboardTrigger.FAILED_AFTER_START}) {
            AtomicInteger calls = new AtomicInteger();
            assertThat(KpiDashboardTrigger.runWithRetry(() -> { calls.incrementAndGet(); return code; }, 2)).isFalse();
            assertThat(calls).hasValue(1);
        }
    }

    @Test
    @DisplayName("runOnce: an interrupt terminates the build, keeps the interrupt flag and returns INTERRUPTED")
    void runOnceInterruptedTerminatesTheBuild(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        // A child JVM that prints one line and then sleeps far longer than the test may take
        // (single-file source launch, so no helper class has to be on any classpath).
        Path src = tmp.resolve("Sleeper.java");
        java.nio.file.Files.writeString(src, "public class Sleeper { public static void main(String[] a)"
                + " throws Exception { System.out.println(\"sleeper-started\"); Thread.sleep(600000); } }");

        java.util.Set<Long> childrenBefore = ProcessHandle.current().children()
                .map(ProcessHandle::pid).collect(java.util.stream.Collectors.toSet());
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger code = new AtomicInteger(-12345);
        java.util.concurrent.atomic.AtomicBoolean flagAfterReturn = new java.util.concurrent.atomic.AtomicBoolean();
        Thread worker = new Thread(() -> {
            code.set(KpiDashboardTrigger.runOnce(List.of(javaBin(), src.toString()), null, 5, line -> {
                if (line.contains("sleeper-started")) {
                    started.countDown();
                }
            }));
            flagAfterReturn.set(Thread.currentThread().isInterrupted());
        }, "kpi-trigger-under-test");
        worker.start();
        assertThat(started.await(120, java.util.concurrent.TimeUnit.SECONDS))
                .as("the child JVM must be up before the interrupt").isTrue();
        List<ProcessHandle> build = ProcessHandle.current().children()
                .filter(h -> !childrenBefore.contains(h.pid())).toList();
        assertThat(build).as("the running build is a child process of this JVM").isNotEmpty();

        worker.interrupt();
        worker.join(30_000);

        assertThat(worker.isAlive()).as("runOnce must return promptly after the interrupt").isFalse();
        assertThat(code).hasValue(KpiDashboardTrigger.INTERRUPTED);
        assertThat(flagAfterReturn).as("the interrupt is handed on to the caller").isTrue();
        // destroyForcibly is asynchronous: give the OS a moment, then the build must be gone.
        for (ProcessHandle h : build) {
            try {
                h.onExit().get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                h.destroyForcibly();   // do not leave a 10-minute sleeper behind a failing test
            }
            assertThat(h.isAlive()).as("build process %s must be terminated", h.pid()).isFalse();
        }
    }

    /**
     * Audit 2026-11-17 §7.3: the catch-all after {@code pb.start()} reported every failure as
     * "Could not start the KPI dashboard build" - also one that happened AFTER the process was up
     * - and left that process running unobserved. Here the build starts (a child JVM that sleeps
     * for ten minutes) and the very next step, creating the log reader, fails. The message must
     * say the build failed after its start, and the build must be terminated.
     */
    @Test
    @DisplayName("runOnce: a failure after the process started is reported as such and the build is terminated")
    void runOnceExitsAfterLateFailure(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        Path src = tmp.resolve("Sleeper.java");
        java.nio.file.Files.writeString(src, "public class Sleeper { public static void main(String[] a)"
                + " throws Exception { Thread.sleep(600000); } }");
        java.util.Set<Long> childrenBefore = ProcessHandle.current().children()
                .map(ProcessHandle::pid).collect(java.util.stream.Collectors.toSet());

        int code;
        List<ProcessHandle> build;
        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(KpiDashboardTrigger.class)) {
            java.util.concurrent.atomic.AtomicReference<List<ProcessHandle>> seen =
                    new java.util.concurrent.atomic.AtomicReference<>(List.of());
            code = KpiDashboardTrigger.runOnce(List.of(javaBin(), src.toString()), null, 5, line -> { },
                    body -> {
                        // The process is up at this point: remember it, then fail.
                        seen.set(ProcessHandle.current().children()
                                .filter(h -> !childrenBefore.contains(h.pid())).toList());
                        throw new IllegalStateException("simulated failure after the start");
                    });
            build = seen.get();
            assertThat(log.warnings())
                    .as("a late failure must not be reported as a failed start")
                    .noneMatch(m -> m.contains("Could not start"))
                    .anyMatch(m -> m.contains("after it started") && m.contains("simulated failure"));
        }
        assertThat(code).isEqualTo(KpiDashboardTrigger.FAILED_AFTER_START);
        assertThat(build).as("the build was a running child process when the failure hit").isNotEmpty();
        for (ProcessHandle h : build) {
            boolean terminated;
            try {
                h.onExit().get(30, java.util.concurrent.TimeUnit.SECONDS);
                terminated = true;
            } catch (java.util.concurrent.TimeoutException e) {
                terminated = false;
                h.destroyForcibly();   // do not leave a 10-minute sleeper behind a failing test
            }
            assertThat(terminated).as("build process %s must be terminated by runOnce", h.pid()).isTrue();
        }
    }

    @Test
    @DisplayName("runProcess returns true on exit 0")
    void runProcessSuccess() {
        assertThat(KpiDashboardTrigger.runProcess(
                List.of(javaBin(), "-version"), null, 5)).isTrue();
    }

    @Test
    @DisplayName("runProcess returns false (no throw) when the executable does not exist")
    void runProcessMissingExecutable() {
        assertThat(KpiDashboardTrigger.runProcess(
                List.of("definitely-not-a-real-exe-xyz-42"), null, 1)).isFalse();
    }

    @Test
    @DisplayName("runProcess returns false on nonzero exit")
    void runProcessNonZeroExit() {
        assertThat(KpiDashboardTrigger.runProcess(
                List.of(javaBin(), "-cp", ".", "NoSuchMainClass_xyz"), null, 5)).isFalse();
    }

    @Test
    @DisplayName("scriptFor: absolute module root two levels below the repo -> <repo>/analysis/lausitz/kpi/build_kpis.py")
    void scriptForAbsoluteRoot(@org.junit.jupiter.api.io.TempDir Path repo) {
        Path module = repo.resolve("hagrid").resolve("simulation");
        Path expected = repo.resolve("analysis").resolve("lausitz").resolve("kpi").resolve("build_kpis.py");
        assertThat(KpiDashboardTrigger.scriptFor(module)).isEqualTo(expected);
    }

    @Test
    @DisplayName("scriptFor: relative root 'hagrid/simulation' resolves against the CWD and finds the real repo by its marker")
    void scriptForRelativeRootFromRepo() {
        // Until 2026-09-28 this test expected cwd/analysis/... -- the bare two-levels-up
        // arithmetic, which under Surefire (CWD = module dir) is a path that does not exist.
        // The marker walk now climbs on to the directory that really holds build_kpis.py. In
        // the IDE case it was written for (CWD = repo root) old and new answer are identical.
        Path moduleDir = Path.of("").toAbsolutePath().normalize();
        Path expected = moduleDir.getParent().getParent()
                .resolve("analysis").resolve("lausitz").resolve("kpi").resolve("build_kpis.py");
        assertThat(KpiDashboardTrigger.scriptFor(Path.of("hagrid", "simulation"))).isEqualTo(expected);
        assertThat(java.nio.file.Files.exists(expected)).isTrue();
    }

    @Test
    @DisplayName("scriptFor: a module THREE levels below the repo is found by the marker, not by counting levels")
    void scriptForFindsRepoByMarkerAtAnyDepth(@org.junit.jupiter.api.io.TempDir Path repo)
            throws java.io.IOException {
        Path script = repo.resolve("analysis").resolve("lausitz").resolve("kpi").resolve("build_kpis.py");
        java.nio.file.Files.createDirectories(script.getParent());
        java.nio.file.Files.writeString(script, "# marker");
        Path module = repo.resolve("studies").resolve("hagrid").resolve("simulation");
        assertThat(KpiDashboardTrigger.scriptFor(module)).isEqualTo(script);
    }

    @Test
    @DisplayName("scriptFor: relative root '.' (the bat case, CWD = module dir) climbs two levels")
    void scriptForDotRootFromModule() {
        // Unter Surefire ist das CWD der Modulordner hagrid/simulation; zwei Ebenen hoeher liegt die Repo-Wurzel.
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path expected = cwd.getParent().getParent().resolve("analysis").resolve("lausitz").resolve("kpi").resolve("build_kpis.py");
        assertThat(KpiDashboardTrigger.scriptFor(Path.of("."))).isEqualTo(expected);
        assertThat(java.nio.file.Files.exists(expected)).as("the real build_kpis.py is where scriptFor points").isTrue();
    }
}
