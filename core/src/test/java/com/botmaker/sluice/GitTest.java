// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GitTest {

    @TempDir
    Path tmp;

    @Test
    void relativeDirectoryIsReadOnce() {
        assertTrue(Proc.run(tmp, List.of("git", "init", "-q", "-b", "main")).ok());
        Path here = Path.of("").toAbsolutePath();
        // On Windows the checkout and the temporary directory can be on different drives: no relative path joins them.
        assumeTrue(here.getRoot().equals(tmp.toAbsolutePath().getRoot()), "the temporary directory is on another root");
        Path relative = here.relativize(tmp.toAbsolutePath());

        assertEquals(Optional.of("main"), Git.line(relative, "symbolic-ref", "--short", "-q", "HEAD"),
                "git runs in the directory already; its -C must not be read from inside it");
    }

    /** With Windows' usual {@code core.autocrlf}, git warns beside the names it lists. */
    @Test
    void editedNamesOnlyFilesWhereGitConvertsLineEndings() throws IOException {
        git("init", "-q");
        Files.writeString(tmp.resolve("pom.xml"), "<old/>\n");
        Files.writeString(tmp.resolve("same.txt"), "same\n");
        git("add", "-A");
        git("-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false",
                "commit", "-q", "-m", "first");
        git("config", "core.autocrlf", "true");
        git("config", "core.safecrlf", "warn");
        Files.writeString(tmp.resolve("pom.xml"), "<new/>\n");
        Files.writeString(tmp.resolve("mine.txt"), "untracked\n");

        assertEquals(Set.of("pom.xml"), Git.edited(tmp));
    }

    private void git(String... args) {
        Proc.Result result = Git.run(tmp, args);
        assertTrue(result.ok(), result.out());
    }
}
