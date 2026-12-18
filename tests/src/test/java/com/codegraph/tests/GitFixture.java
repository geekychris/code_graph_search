package com.codegraph.tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A throwaway git repository for tests that need real commits and branches. */
final class GitFixture {

    final Path dir;

    GitFixture(Path dir) throws Exception {
        this.dir = dir;
        Files.createDirectories(dir);
        git("init", "--quiet", "--initial-branch=main");
        git("config", "user.email", "test@example.com");
        git("config", "user.name", "Test");
        git("config", "commit.gpgsign", "false");
    }

    void write(String rel, String content) throws IOException {
        Path f = dir.resolve(rel);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content);
    }

    void delete(String rel) throws IOException {
        Files.delete(dir.resolve(rel));
    }

    /** Stages everything and commits; returns the new commit sha. */
    String commit(String message) throws Exception {
        git("add", "-A");
        git("commit", "--quiet", "-m", message);
        return head();
    }

    String head() throws Exception {
        return git("rev-parse", "HEAD").trim();
    }

    void checkout(String branch, boolean create) throws Exception {
        if (create) git("checkout", "--quiet", "-b", branch); else git("checkout", "--quiet", branch);
    }

    String git(String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new IOException("git " + String.join(" ", args) + ": " + out);
        return out;
    }
}
