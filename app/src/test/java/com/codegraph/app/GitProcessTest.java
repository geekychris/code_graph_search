package com.codegraph.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** CGS-25: every way out of a git call leaves no child process. */
class GitProcessTest {

    private static final Duration LONG = Duration.ofSeconds(30);

    @TempDir Path tmp;

    @Test
    void repeatedCallsLeaveNoChildren() throws Exception {
        for (int i = 0; i < 25; i++) {
            assertThat(GitProcess.run(git("--version"), LONG).out()).startsWith("git version");
            GitProcess.Result failed = GitProcess.run(git("no-such-subcommand"), LONG);
            assertThat(failed.exitCode()).isNotZero();
            assertThat(failed.err()).contains("no-such-subcommand");
            assertThatThrownBy(() -> GitProcess.run(sh("sleep 60"), Duration.ofMillis(20)))
                    .isInstanceOf(TimeoutException.class);
            assertThatThrownBy(() -> GitProcess.run(git("--version").directory(tmp.resolve("missing").toFile()), LONG))
                    .isInstanceOf(IOException.class);
            Thread.currentThread().interrupt();
            assertThatThrownBy(() -> GitProcess.run(sh("sleep 60"), LONG))
                    .isInstanceOf(InterruptedException.class);
            Thread.interrupted();
        }
        assertThat(ProcessHandle.current().children()).isEmpty();
    }

    @Test
    void timeoutKillsWhatTheCommandForked() throws Exception {
        Path pidFile = tmp.resolve("child.pid");
        assertThatThrownBy(() -> GitProcess.run(
                sh("sleep 60 & echo $! > '" + pidFile + "'; wait"), Duration.ofSeconds(2)))
                .isInstanceOf(TimeoutException.class);
        long pid = Long.parseLong(Files.readString(pidFile).trim());
        for (int i = 0; i < 40 && running(pid); i++) Thread.sleep(50);
        assertThat(running(pid)).isFalse();
    }

    @Test
    void backgroundChildHoldingTheOutputDoesNotBlockTheCaller() throws Exception {
        Path pidFile = tmp.resolve("background.pid");
        long start = System.nanoTime();
        GitProcess.Result result = GitProcess.run(
                sh("sleep 60 & echo $! > '" + pidFile + "'; echo done"), LONG);
        try {
            assertThat(result.out()).isEqualTo("done\n");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(LONG);
        } finally {
            ProcessHandle.of(Long.parseLong(Files.readString(pidFile).trim()))
                    .ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    private ProcessBuilder git(String arg) {
        return new ProcessBuilder("git", arg).directory(tmp.toFile());
    }

    private ProcessBuilder sh(String script) {
        return new ProcessBuilder("sh", "-c", script).directory(tmp.toFile());
    }

    /** Alive and not a zombie (reaping an orphan is the job of the container's init). */
    private static boolean running(long pid) {
        try {
            String stat = Files.readString(Path.of("/proc", Long.toString(pid), "stat"));
            return stat.charAt(stat.lastIndexOf(')') + 2) != 'Z';
        } catch (IOException e) {
            return false;
        }
    }
}
