// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Runner;
import com.botmaker.sluice.config.Config;
import com.botmaker.sluice.layout.UmbrellaLayout;
import com.botmaker.sluice.model.Graph;
import com.botmaker.sluice.model.Module;
import com.botmaker.sluice.testing.FixtureUmbrella;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static com.botmaker.sluice.execute.ReleaseFixture.EXECUTE;
import static com.botmaker.sluice.execute.ReleaseFixture.lines;
import static com.botmaker.sluice.execute.ReleaseFixture.pinned;
import static com.botmaker.sluice.execute.ReleaseFixture.run;
import static com.botmaker.sluice.execute.ReleaseFixture.served;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StashTest {

    @TempDir
    Path tmp;

    /** Edits {@code module} and stashes it as a run does. */
    private static Stash held(FixtureUmbrella umbrella, String module, List<String> said) throws Exception {
        Files.writeString(umbrella.dir(module).resolve("src/B.java"), "class B { int half; }\n");
        Module held = Graph.build(UmbrellaLayout.of(umbrella.root()), Config.defaults()).modules().stream()
                .filter(m -> m.name().equals(module)).findFirst().orElseThrow();
        Stash stash = Stash.hold(List.of(held), new Runner(false, said::add));
        assertEquals(List.of(held), stash.held());
        return stash;
    }

    @Test
    void aListThatFailsIsNotAStashThatIsGone() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        List<String> said = lines();
        Stash stash = held(umbrella, "b", said);
        Path git = umbrella.dir("b").resolve(".git");
        Path away = umbrella.dir("b").resolve("git-away");
        Files.move(git, away);
        Files.writeString(git, "not a repository\n");

        stash.close();

        String last = said.getLast();
        assertFalse(last.contains("is gone"), last);
        assertTrue(last.contains("could not be listed") && last.contains("git -C b stash list"), last);
    }

    @Test
    void aStashThatIsGoneIsSaid() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        List<String> said = lines();
        Stash stash = held(umbrella, "b", said);
        FixtureUmbrella.git(umbrella.dir("b"), "stash", "drop");

        stash.close();

        assertTrue(said.getLast().contains("is gone"), said.getLast());
    }

    /** What a killed run leaves: its stash, and nobody to give it back. */
    @Test
    void aRunNamesTheStashAnEarlierOneLeft() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        held(umbrella, "b", lines());
        // Refused by its gates: what an earlier run left is said before them.
        Files.writeString(umbrella.dir("a").resolve("pom.xml"), "<!-- not committed -->\n",
                StandardOpenOption.APPEND);
        List<String> said = lines();

        run(umbrella, EXECUTE, served(), said, "a");

        assertTrue(said.stream().anyMatch(line -> line.startsWith("b: ") && line.contains("stash@{0}")
                && line.contains("earlier")), String.join("\n", said));
    }

    /** Giving one back renumbers those older than it: the oldest is named first. */
    @Test
    void twoStashesLeftAreNamedOldestFirst() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        held(umbrella, "b", lines());
        // Two equal changes stashed within a second would be one commit, and one stash.
        Files.writeString(umbrella.dir("b").resolve("pom.xml"), "<!-- not committed -->\n",
                StandardOpenOption.APPEND);
        List<Module> b =held(umbrella, "b", lines()).held();
        List<String> said = lines();

        Stash.sayLeft(b, new Runner(false, said::add));

        assertEquals(2, said.size(), said.toString());
        assertTrue(said.getFirst().contains("stash@{1}"), said.toString());
        assertTrue(said.getLast().contains("stash@{0}"), said.toString());
    }
}
