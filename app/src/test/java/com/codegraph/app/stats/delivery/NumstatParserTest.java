package com.codegraph.app.stats.delivery;

import com.codegraph.core.stats.delivery.*;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NumstatParserTest {

    private static final char S = NumstatParser.SEP;

    @Test
    void parsesMultipleCommitsIntoCommitChangeRecords() {
        String text = S + "aaa111" + S + "alice@example.com" + S + "2026-01-05T10:00:00Z" + S + "First commit\n"
                + "10\t2\tsrc/Foo.java\n"
                + "\n"
                + S + "bbb222" + S + "bob@example.com" + S + "2026-01-06T11:30:00Z" + S + "Second commit\n"
                + "3\t0\tsrc/Bar.java\n"
                + "0\t5\tsrc/Baz.java\n";

        List<NumstatParser.CommitChange> commits = NumstatParser.parse(text);

        assertThat(commits).hasSize(2);
        NumstatParser.CommitChange first = commits.get(0);
        assertThat(first.hash()).isEqualTo("aaa111");
        assertThat(first.authorEmail()).isEqualTo("alice@example.com");
        assertThat(first.date()).isEqualTo(Instant.parse("2026-01-05T10:00:00Z"));
        assertThat(first.subject()).isEqualTo("First commit");
        assertThat(first.files()).containsExactly(new NumstatParser.FileChange("src/Foo.java", 10, 2, false));

        NumstatParser.CommitChange second = commits.get(1);
        assertThat(second.hash()).isEqualTo("bbb222");
        assertThat(second.files()).containsExactly(
                new NumstatParser.FileChange("src/Bar.java", 3, 0, false),
                new NumstatParser.FileChange("src/Baz.java", 0, 5, false));
    }

    @Test
    void binaryFileRowParsesWithoutException() {
        String text = S + "ccc333" + S + "c@example.com" + S + "2026-01-07T00:00:00Z" + S + "Add image\n"
                + "-\t-\tassets/logo.png\n";

        List<NumstatParser.CommitChange> commits = NumstatParser.parse(text);

        assertThat(commits).hasSize(1);
        NumstatParser.FileChange fc = commits.get(0).files().get(0);
        assertThat(fc.path()).isEqualTo("assets/logo.png");
        assertThat(fc.binary()).isTrue();
        assertThat(fc.additions()).isZero();
        assertThat(fc.deletions()).isZero();
    }

    @Test
    void simpleRenameResolvesToNewPath() {
        assertThat(NumstatParser.resolvePath("old.txt => new.txt")).isEqualTo("new.txt");
    }

    @Test
    void bracedPartialRenameResolvesToNewPath() {
        assertThat(NumstatParser.resolvePath("src/{old => new}/File.java")).isEqualTo("src/new/File.java");
    }

    @Test
    void normalAddDeleteRowParsesExactCounts() {
        NumstatParser.FileChange fc = NumstatParser.parseNumstatLine("42\t7\tsrc/main/Thing.java");
        assertThat(fc.path()).isEqualTo("src/main/Thing.java");
        assertThat(fc.additions()).isEqualTo(42);
        assertThat(fc.deletions()).isEqualTo(7);
        assertThat(fc.binary()).isFalse();
    }
}
