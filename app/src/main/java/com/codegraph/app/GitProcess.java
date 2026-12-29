package com.codegraph.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The one way to run git, so that no call leaves a process behind: it is waited for with a
 * timeout, and on timeout, interrupt or any error it is killed together with everything it
 * forked (ssh, git-remote-https, index-pack).
 *
 * <p>Output goes to temporary files, not pipes: nothing has to be drained while git runs,
 * and a background child that inherited git's output (auto maintenance, a hook) cannot
 * keep the caller reading past the timeout. Orphans that exit later are reaped by the
 * container's init (tini), not by this class.
 */
public final class GitProcess {

    public record Result(int exitCode, byte[] stdout, byte[] stderr) {
        public String out() { return new String(stdout, StandardCharsets.UTF_8); }
        public String err() { return new String(stderr, StandardCharsets.UTF_8); }
    }

    private GitProcess() {}

    /** Runs {@code command} to completion. Redirects set on it are replaced. */
    public static Result run(ProcessBuilder command, Duration timeout)
            throws IOException, InterruptedException, TimeoutException {
        Path out = null;
        Path err = null;
        Process process = null;
        try {
            out = Files.createTempFile("git-out-", null);
            err = Files.createTempFile("git-err-", null);
            process = command.redirectOutput(out.toFile()).redirectError(err.toFile()).start();
            process.getOutputStream().close();   // no input: a prompt sees end of file
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new TimeoutException("timed out after " + timeout.toSeconds() + "s");
            }
            return new Result(process.exitValue(), Files.readAllBytes(out), Files.readAllBytes(err));
        } finally {
            if (process != null) killTree(process);
            if (out != null) Files.deleteIfExists(out);
            if (err != null) Files.deleteIfExists(err);
        }
    }

    /** Kills a still-running process and its descendants, and waits for it to be reaped. */
    private static void killTree(Process process) {
        if (!process.isAlive()) return;
        // listed before the kill: afterwards the children are re-parented and can't be found
        List<ProcessHandle> descendants = process.descendants().toList();
        process.destroyForcibly();
        descendants.forEach(ProcessHandle::destroyForcibly);
        // join() ignores interrupts, so an interrupted caller still waits here
        process.onExit().orTimeout(10, TimeUnit.SECONDS).exceptionally(e -> process).join();
    }
}
