package com.codegraph.app.portfolio;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CGS-25: a git call must not leave processes behind, including ones git itself forked. */
class GitProcessLeakTest {

    @TempDir Path tmp;

    @Test
    void timedOutGitLeavesNoProcessBehind() throws Exception {
        // git fetch over ssh forks a transport helper; this one records its pid and hangs.
        Path pidFile = tmp.resolve("helper.pid");
        Path helper = tmp.resolve("hanging-ssh.sh");
        Files.writeString(helper, "#!/bin/sh\necho $$ > '" + pidFile + "'\nexec sleep 60\n");
        Files.setPosixFilePermissions(helper, PosixFilePermissions.fromString("rwx------"));

        GitMirror mirror = new GitMirror(tmp.resolve("mirrors"), null, 3);
        Path dir = Files.createDirectories(mirror.dirFor("repo"));
        git(dir, "init", "--quiet");
        git(dir, "remote", "add", "origin", "ssh://git.invalid/repo.git");
        git(dir, "config", "core.sshCommand", "'" + helper + "'");
        git(dir, "config", "ssh.variant", "ssh");

        long pid = -1;
        try {
            IOException e = assertThrows(IOException.class, () -> mirror.sync("repo", "unused", null));
            assertTrue(e.getMessage().contains("timed out"), e.getMessage());
            assertTrue(Files.exists(pidFile), "git never started its transport helper");
            pid = Long.parseLong(Files.readString(pidFile).trim());

            // SIGKILL is asynchronous, so allow a moment for it to land.
            for (int i = 0; i < 40 && running(pid); i++) Thread.sleep(50);
            assertFalse(running(pid), "process " + pid + " forked by git is still running after the timeout");
        } finally {
            if (pid > 0) ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
        }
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

    private static void git(Path dir, String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).inheritIO().start();
        assertTrue(p.waitFor() == 0, "git " + String.join(" ", args));
    }
}
