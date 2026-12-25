// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.PinMoves.Goals;
import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.Version;
import com.botmaker.sluice.decide.Requests;
import com.botmaker.sluice.execute.Release.Outcome;
import com.botmaker.sluice.execute.Release.Status;
import com.botmaker.sluice.execute.Release.Wiring;
import com.botmaker.sluice.execute.ReleaseFixture.Assets;
import com.botmaker.sluice.execute.ReleaseFixture.Flaky;
import com.botmaker.sluice.gate.GateVerdict;
import com.botmaker.sluice.github.GitHub;
import com.botmaker.sluice.github.GitHub.Run;
import com.botmaker.sluice.testing.FixtureUmbrella;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.botmaker.sluice.execute.ReleaseFixture.EXECUTE;
import static com.botmaker.sluice.execute.ReleaseFixture.PREVIEW;
import static com.botmaker.sluice.execute.ReleaseFixture.chain;
import static com.botmaker.sluice.execute.ReleaseFixture.config;
import static com.botmaker.sluice.execute.ReleaseFixture.lines;
import static com.botmaker.sluice.execute.ReleaseFixture.pinned;
import static com.botmaker.sluice.execute.ReleaseFixture.read;
import static com.botmaker.sluice.execute.ReleaseFixture.resume;
import static com.botmaker.sluice.execute.ReleaseFixture.run;
import static com.botmaker.sluice.execute.ReleaseFixture.served;
import static com.botmaker.sluice.execute.ReleaseFixture.show;
import static com.botmaker.sluice.execute.ReleaseFixture.tags;
import static com.botmaker.sluice.execute.ReleaseFixture.wiring;
import static com.botmaker.sluice.execute.ReleaseFixture.withGitHub;
import static com.botmaker.sluice.testing.GateFixture.probe;
import static com.botmaker.sluice.testing.GateFixture.yamlList;
import static com.botmaker.sluice.testing.PlainUmbrella.dep;
import static com.botmaker.sluice.testing.PlainUmbrella.pom;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResumeTest {

    @TempDir
    Path tmp;

    @Test
    @Tag("slow")
    void stopsAfterFailedPublishThenResumesRest() {
        FixtureUmbrella umbrella = chain(tmp);
        Flaky target = new Flaky();
        target.failing.add("b:v0.1.1");
        List<String> lines = lines();

        Outcome stopped = run(umbrella, EXECUTE, target, lines, "a", "b", "c");

        assertEquals(Status.STOPPED, stopped.status(), String.join("\n", lines));
        List<ReleaseState.Entry> entries = StateFile.read(stopped.state().orElseThrow()).modules();
        assertEquals(List.of(Stage.SNAPSHOT, Stage.FAILED, Stage.DECIDED),
                entries.stream().map(ReleaseState.Entry::stage).toList());
        assertEquals("its build failed", entries.get(1).detail());
        assertFalse(tags(umbrella, "c").contains("v0.2.1"));
        assertEquals(List.of("b 0.1.2", "c 0.2.1"), Release.newest(umbrella.root()).orElseThrow().state().left()
                .stream().map(entry -> entry.module() + " " + entry.resumed().version()).toList());

        target.failing.clear();
        List<String> resumed = lines();
        Outcome done = resume(umbrella, target, resumed);

        assertEquals(Status.DONE, done.status(), String.join("\n", resumed));
        assertTrue(done.state().orElseThrow().getFileName().toString().equals("2026-11-10-1200-2.json"),
                done.state().toString());
        assertTrue(tags(umbrella, "b").containsAll(List.of("v0.1.1", "v0.1.2")), tags(umbrella, "b").toString());
        assertEquals(List.of("v1.0.0", "v1.0.1"), tags(umbrella, "a"), "a is not released again");
        String cReleased = show(umbrella, "c", "v0.2.1", "pom.xml");
        assertTrue(cReleased.contains("<b.version>v0.1.2</b.version>"), cReleased);
        assertTrue(show(umbrella, "b", "v0.1.2", "pom.xml").contains("<a.version>v1.0.1</a.version>"));
        String bMain = read(umbrella.dir("b").resolve("pom.xml"));
        assertTrue(bMain.contains("<version>0.1.3-SNAPSHOT</version>")
                && bMain.contains("<a.version>1.0.2-SNAPSHOT</a.version>"), bMain);
        assertTrue(read(umbrella.dir("c").resolve("pom.xml")).contains("<b.version>0.1.3-SNAPSHOT</b.version>"));
    }

    @Test
    void theNotesOfAVersionThatFailedGoToTheOneThatReplacesIt() {
        FixtureUmbrella umbrella = failedWithNotes("changelog: true\n");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        assertEquals("# Changelog\n\n## [1.0.2] — 2026-11-10\n\n- Something.\n\n## [1.0.0]\n\n- Old.\n",
                show(umbrella, "a", "v1.0.2", "CHANGELOG.md").stripTrailing() + "\n");
        assertTrue(resumed.stream().anyMatch(line -> line.startsWith("OK a: CHANGELOG.md has notes under [1.0.1]")),
                String.join("\n", resumed));
    }

    /** The pin lines join the notes, and an empty {@code [Unreleased]} somebody opened since does not take over. */
    @Test
    @Tag("slow")
    void aResumeStoppedInTheReplacementStillGivesItTheNotes() {
        FixtureUmbrella umbrella = failedWithNotes("changelog: {pins: true}\n");
        String text = read(umbrella.dir("a").resolve("CHANGELOG.md"));
        umbrella.commit("a", "CHANGELOG.md", text.replace("## [1.0.1]", "## [Unreleased]\n\n### Added\n\n## [1.0.1]"))
                .push("a");
        List<String> stopped = lines();
        assertEquals(Status.STOPPED, resume(umbrella, failingAfter("a", "set", 1, new Refusal("the version did not "
                + "move")), stopped).status(), String.join("\n", stopped));
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        assertEquals("# Changelog\n\n## [1.0.2] — 2026-11-10\n\n- Something.\n\n## [1.0.0]\n\n- Old.\n",
                show(umbrella, "a", "v1.0.2", "CHANGELOG.md").stripTrailing() + "\n");
    }

    /** Notes written for the repair are the new version's; the failed one keeps its own. */
    @Test
    @Tag("slow")
    void notesWrittenSinceTheFailureAreTheReplacements() {
        FixtureUmbrella umbrella = failedWithNotes("changelog: true\n");
        String text = read(umbrella.dir("a").resolve("CHANGELOG.md"));
        umbrella.commit("a", "CHANGELOG.md", text.replace("## [1.0.1]", "## [Unreleased]\n\n- It builds.\n\n"
                + "## [1.0.1]")).push("a");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        String released = show(umbrella, "a", "v1.0.2", "CHANGELOG.md");
        assertTrue(released.contains("## [1.0.2] — 2026-11-10\n\n- It builds.\n\n## [1.0.1] — 2026-11-10\n\n"
                + "- Something."), released);
    }

    @Test
    @Tag("slow")
    void aResumeRefusesAReplacementWithoutNotes() {
        FixtureUmbrella umbrella = failedWithNotes("changelog: true\n");
        umbrella.commit("a", "CHANGELOG.md", "# Changelog\n").push("a");
        List<String> refused = lines();

        assertEquals(Status.REFUSED, resume(umbrella, served(), refused).status(), String.join("\n", refused));

        assertTrue(String.join("\n", refused).contains("CHANGELOG.md has no notes for 1.0.2"),
                String.join("\n", refused));
        assertFalse(tags(umbrella, "a").contains("v1.0.2"));
    }

    /** {@code a} 1.0.1 released with the note "Something", and its publication failed; {@code b} waits for it. */
    private FixtureUmbrella failedWithNotes(String config) {
        FixtureUmbrella umbrella = pinned(tmp)
                .commit("a", "CHANGELOG.md", "# Changelog\n\n## [Unreleased]\n\n- Something.\n\n## [1.0.0]\n\n- Old.\n")
                .push("a")
                .commit("b", "CHANGELOG.md", "# Changelog\n\n## [Unreleased]\n\n- Of b.\n").push("b");
        config(umbrella, config);
        Flaky target = new Flaky();
        target.failing.add("a:v1.0.1");
        List<String> lines = lines();
        Outcome stopped = run(umbrella, EXECUTE, target, lines, "a", "b");
        assertEquals(Status.STOPPED, stopped.status(), String.join("\n", lines));
        assertEquals(Stage.FAILED, StateFile.read(stopped.state().orElseThrow()).entry("a").orElseThrow().stage());
        return umbrella;
    }

    @Test
    @Tag("slow")
    void resumesTheStepItStoppedInDespiteItsDirtyTree() {
        FixtureUmbrella umbrella = chain(tmp);
        Path records = tmp.resolve("records");
        records.toFile().mkdirs();
        config(umbrella, "steps:\n  - {at: before-release-commit, modules: [b], run: "
                + yamlList(probe(records.resolve("b"), 3)) + "}\n");
        List<String> lines = lines();

        Outcome stopped = run(umbrella, EXECUTE, new Flaky(), lines, "a", "b", "c");

        assertEquals(Status.STOPPED, stopped.status(), String.join("\n", lines));
        assertTrue(read(umbrella.dir("b").resolve("pom.xml")).contains("<version>0.1.1</version>"),
                "the stop leaves the moved pom uncommitted");
        config(umbrella, "steps:\n  - {at: before-release-commit, modules: [b], run: "
                + yamlList(probe(records.resolve("b"), 0)) + "}\n");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, new Flaky(), resumed).status(), String.join("\n", resumed));
        assertTrue(tags(umbrella, "b").contains("v0.1.1") && tags(umbrella, "c").contains("v0.2.1"));
        assertEquals("release: a v1.0.1, b v0.1.1, c v0.2.1", FixtureUmbrella.git(umbrella.root(), "log", "-1",
                "--format=%s").out().strip());
    }

    /** {@code c} pins {@code a}, which the run does not hold, and {@code b}, which it does. */
    @Test
    @Tag("slow")
    void aResumeBuildsAtThePinsOfUpstreamsOutsideItsRunToo() {
        FixtureUmbrella umbrella = FixtureUmbrella.create(tmp)
                .module("a", pom("a", "1.0.1-SNAPSHOT", "")).tag("a", "v1.0.0").push("a")
                .module("b", pom("b", "0.1.1-SNAPSHOT", "")).tag("b", "v0.1.0")
                .commit("b", "src/B.java", "class B {}\n").push("b")
                .module("c", pom("c", "0.2.1-SNAPSHOT", "  <properties><a.version>1.0.1-SNAPSHOT</a.version>"
                        + "<b.version>0.1.1-SNAPSHOT</b.version></properties>\n  <dependencies>"
                        + plainDep("a", "${a.version}") + plainDep("b", "${b.version}") + "</dependencies>\n"))
                .tag("c", "v0.2.0").commit("c", "src/C.java", "class C {}\n").push("c");
        Map<String, List<String>> built = new LinkedHashMap<>();
        boolean[] broken = {true};
        Release.AtPins atPins = (module, pins, graph) -> {
            built.put(module.name(), pins.values().stream().sorted().toList());
            return broken[0] && module.name().equals("c") ? Optional.of(new GateVerdict("builds-at-pins",
                    GateVerdict.Status.REFUSED, "c does not build", "c does not build")) : Optional.empty();
        };
        Wiring wiring = wiring(served(), Assets.NONE, atPins);
        List<String> lines = lines();
        assertEquals(Status.STOPPED, run(umbrella, EXECUTE, wiring, lines, "b", "c").status(),
                String.join("\n", lines));
        built.clear();
        broken[0] = false;
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, wiring, resumed).status(), String.join("\n", resumed));

        assertEquals(List.of("v0.1.1", "v1.0.0"), built.get("c"), String.join("\n", resumed));
    }

    @Test
    @Tag("slow")
    void aResumeSyncsTheStalePinsOfAModuleNotYetCommittedBeforeItGates() {
        FixtureUmbrella umbrella = pinned(tmp);
        Wiring wiring = stoppedOnAStalePin(umbrella);
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, wiring, resumed).status(), String.join("\n", resumed));

        String log = FixtureUmbrella.git(umbrella.dir("b"), "log", "--format=%s", "origin/main").out();
        assertTrue(log.contains("pins synced to their upstreams' main"), log);
        assertTrue(show(umbrella, "b", "v0.1.1", "pom.xml").contains("<a.version>v1.0.1</a.version>"));
    }

    @Test
    @Tag("slow")
    void aResumeFastForwardsAModuleBehindItsOriginBeforeItSyncsItsPins() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        Wiring wiring = stoppedOnAStalePin(umbrella);
        Path other = tmp.resolve("other");
        FixtureUmbrella.git(tmp, "clone", "-q", tmp.resolve("remotes").resolve("b.git").toString(), other.toString());
        FixtureUmbrella.git(other, "config", "user.email", "t@example.invalid");
        FixtureUmbrella.git(other, "config", "user.name", "t");
        Files.writeString(other.resolve("Elsewhere.java"), "class Elsewhere {}\n");
        FixtureUmbrella.git(other, "add", "-A");
        FixtureUmbrella.git(other, "commit", "-q", "-m", "pushed from elsewhere");
        FixtureUmbrella.git(other, "push", "-q", "origin", "main");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, wiring, resumed).status(), String.join("\n", resumed));

        assertEquals("class Elsewhere {}\n", show(umbrella, "b", "v0.1.1", "Elsewhere.java"));
    }

    @Test
    @Tag("slow")
    void aPreviewedResumeDoesNotRefuseForTheCiOfPinsItWouldMove() {
        FixtureUmbrella umbrella = pinned(tmp);
        Wiring wiring = stoppedOnAStalePin(umbrella);
        String before = head(umbrella, "b");
        List<String> resumed = lines();

        Outcome previewed = Release.resume(umbrella.root(), PREVIEW, () -> false, event -> {
            if (event instanceof Event.Verdict verdict) {
                resumed.add(verdict.verdict().status() + " " + verdict.verdict().line());
            }
        }, wiring);

        assertEquals(Status.PREVIEWED, previewed.status(), String.join("\n", resumed));
        assertEquals(before, head(umbrella, "b"));
    }

    /** {@code x} is not in the run, and its checkout moved to another branch after the stop. */
    @Test
    @Tag("slow")
    void aResumeMovesNoPinToAnUpstreamOffTheReleaseBranch() {
        FixtureUmbrella umbrella = FixtureUmbrella.create(tmp)
                .module("x", pom("x", "1.0.1-SNAPSHOT", "")).tag("x", "v1.0.0").push("x")
                .module("a", pom("a", "1.0.1-SNAPSHOT", "")).tag("a", "v1.0.0")
                .commit("a", "src/A.java", "class A {}\n").push("a")
                .module("b", pom("b", "0.1.1-SNAPSHOT", "  <properties><x.version>1.0.1-SNAPSHOT</x.version>"
                        + "<a.version>1.0.1-SNAPSHOT</a.version></properties>\n  <dependencies>"
                        + plainDep("x", "${x.version}") + plainDep("a", "${a.version}") + "</dependencies>\n"))
                .tag("b", "v0.1.0").commit("b", "src/B.java", "class B {}\n").push("b");
        boolean[] broken = {true};
        Release.AtPins atPins = (module, pins, graph) -> broken[0] ? Optional.of(new GateVerdict("builds-at-pins",
                GateVerdict.Status.REFUSED, "b does not build", "b does not build")) : Optional.empty();
        Wiring wiring = wiring(served(), Assets.NONE, atPins);
        List<String> lines = lines();
        assertEquals(Status.STOPPED, run(umbrella, EXECUTE, wiring, lines, "a", "b").status(),
                String.join("\n", lines));
        broken[0] = false;
        FixtureUmbrella.git(umbrella.dir("x"), "switch", "-q", "-c", "feature");
        umbrella.commit("x", "pom.xml", pom("x", "2.0.0-SNAPSHOT", ""));
        List<String> resumed = lines();

        resume(umbrella, wiring, resumed);

        assertFalse(resumed.stream().anyMatch(line -> line.contains("moving it to 2.0.0-SNAPSHOT")),
                String.join("\n", resumed));
    }

    /** The run changed no file of {@code b} before it stopped, so an edit there is somebody's work. */
    @Test
    @Tag("slow")
    void aResumeRefusesAnEditMadeAfterAStopThatChangedNoFile() {
        FixtureUmbrella umbrella = pinned(tmp);
        Path edited = umbrella.dir("b").resolve("src/B.java");
        Wiring wiring = stoppedOnAStalePin(umbrella);
        write(edited, "class B { int half; }\n");
        List<String> refused = lines();

        assertEquals(Status.REFUSED, resume(umbrella, wiring, refused).status(), String.join("\n", refused));

        assertTrue(String.join("\n", refused).contains("src/B.java"), String.join("\n", refused));
        assertFalse(tags(umbrella, "b").contains("v0.1.1"));
        assertEquals("class B { int half; }\n", read(edited));
    }

    @Test
    @Tag("slow")
    void aRunKilledAfterItMovedThePinsResumesItsOwnEditsOnly() {
        FixtureUmbrella umbrella = pinned(tmp);
        Path edited = umbrella.dir("b").resolve("src/B.java");
        List<String> lines = lines();
        assertThrows(Killed.class, () -> run(umbrella, EXECUTE, failingAfter("b", "set-property", 1, new Killed()),
                lines, "a", "b"));
        assertTrue(read(umbrella.dir("b").resolve("pom.xml")).contains("<a.version>v1.0.1</a.version>"),
                "the kill leaves the moved pins uncommitted");
        write(edited, "class B { int half; }\n");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        String released = show(umbrella, "b", "v0.1.1", "pom.xml");
        assertTrue(released.contains("<version>0.1.1</version>")
                && released.contains("<a.version>v1.0.1</a.version>"), released);
        assertEquals("class B {}", show(umbrella, "b", "v0.1.1", "src/B.java").strip());
        assertEquals("class B { int half; }\n", read(edited));
    }

    @Test
    @Tag("slow")
    void aRunKilledInItsSnapshotCommitResumesItsOwnEditsOnly() {
        FixtureUmbrella umbrella = pinned(tmp);
        Path edited = umbrella.dir("b").resolve("src/B.java");
        // The second "set" of b is its next snapshot; the first, its release version.
        assertThrows(Killed.class, () -> run(umbrella, EXECUTE, failingAfter("b", "set", 2, new Killed()), lines(),
                "a", "b"));
        assertTrue(read(umbrella.dir("b").resolve("pom.xml")).contains("<version>0.1.2-SNAPSHOT</version>"),
                "the kill leaves the next snapshot uncommitted");
        write(edited, "class B { int half; }\n");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        assertTrue(show(umbrella, "b", "origin/main", "pom.xml").contains("<version>0.1.2-SNAPSHOT</version>"));
        assertEquals("class B {}", show(umbrella, "b", "origin/main", "src/B.java").strip());
        assertEquals("class B { int half; }\n", read(edited));
    }

    @Test
    @Tag("slow")
    void aResumeAddsTheChangelogItsStoppedRunCreatedAndNoOtherNewFile() {
        // b changed nothing of its own, so the release writes its notes, in a changelog it has to create.
        String bReleased = "  <properties><a.version>v1.0.0</a.version></properties>\n" + dep("a", "${a.version}");
        FixtureUmbrella umbrella = FixtureUmbrella.create(tmp)
                .module("a", pom("a", "1.0.1-SNAPSHOT", "")).tag("a", "v1.0.0")
                .commit("a", "src/A.java", "class A {}\n")
                .commit("a", "CHANGELOG.md", "# Changelog\n\n## [Unreleased]\n\n### Fixed\n\n- A thing.\n").push("a")
                .module("b", pom("b", "0.1.0", bReleased)).tag("b", "v0.1.0")
                .commit("b", "pom.xml", pom("b", "0.1.1-SNAPSHOT", bReleased.replace("v1.0.0", "1.0.1-SNAPSHOT")))
                .push("b");
        config(umbrella, "changelog: {pins: true}\n");
        List<String> lines = lines();
        assertEquals(Status.STOPPED, run(umbrella, EXECUTE, failingAfter("b", "set", 1,
                new Refusal("the pin did not move")), lines, "a", "b").status(), String.join("\n", lines));
        assertTrue(Files.exists(umbrella.dir("b").resolve("CHANGELOG.md")), "made before the pins move");
        write(umbrella.dir("b").resolve("notes.txt"), "mine\n");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        List<String> released = files(umbrella, "b", "v0.1.1");
        assertTrue(released.contains("CHANGELOG.md"), released.toString());
        assertFalse(released.contains("notes.txt"), released.toString());
    }

    /** An edit the first run left out of its commit is left out by the resume too. */
    @Test
    @Tag("slow")
    void aResumeLeavesOutAnEditItsStoppedRunLeftOut() {
        FixtureUmbrella umbrella = pinned(tmp);
        Path edited = umbrella.dir("b").resolve("src/B.java");
        Wiring failing = failingAfter("b", "set", 1, new Refusal("the pin did not move"));
        Wiring editing = new Wiring(failing.targets(), failing.github(), failing.sleeper(), failing.goals(),
                failing.clock(), failing.fetch(), targets -> (module, pins, graph) -> {
            if (module.name().equals("b")) {
                write(edited, "class B { int half; }\n");
            }
            return Optional.empty();
        }, failing.repos());
        List<String> lines = lines();
        assertEquals(Status.STOPPED, run(umbrella, EXECUTE, editing, lines, "a", "b").status(),
                String.join("\n", lines));
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        assertEquals("class B {}", show(umbrella, "b", "v0.1.1", "src/B.java").strip());
        assertEquals("class B { int half; }\n", read(edited));
    }

    @Test
    @Tag("slow")
    void aResumeTagsTheReleaseCommitNotACommitMadeAfterTheStop() {
        FixtureUmbrella umbrella = pinned(tmp);
        stoppedOnceAt(umbrella, Stage.RELEASE_COMMITTED);
        String release = head(umbrella, "b");
        umbrella.commit("b", "src/Later.java", "class Later {}\n");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        assertEquals(release, FixtureUmbrella.git(umbrella.dir("b"), "rev-parse", "v0.1.1^{commit}").out().strip());
        assertTrue(files(umbrella, "b", "origin/main").contains("src/Later.java"));
    }

    @Test
    @Tag("slow")
    void aResumeRefusesAReleaseCommitThatLeftTheBranch() {
        FixtureUmbrella umbrella = pinned(tmp);
        stoppedOnceAt(umbrella, Stage.RELEASE_COMMITTED);
        FixtureUmbrella.git(umbrella.dir("b"), "reset", "-q", "--hard", "HEAD~1");
        List<String> resumed = lines();

        assertEquals(Status.STOPPED, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        assertTrue(String.join("\n", resumed).contains("is not on main"), String.join("\n", resumed));
        assertFalse(tags(umbrella, "b").contains("v0.1.1"));
    }

    @Test
    @Tag("slow")
    void anEditMadeAfterAStopBeforeTheSnapshotStaysOutOfIt() {
        FixtureUmbrella umbrella = pinned(tmp);
        Path edited = umbrella.dir("b").resolve("src/B.java");
        stoppedOnceAt(umbrella, Stage.PUBLISHED);
        write(edited, "class B { int half; }\n");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));

        assertEquals("class B {}", show(umbrella, "b", "origin/main", "src/B.java").strip());
        assertEquals("class B { int half; }\n", read(edited));
    }

    /** A state that names no release commit, as an older sluice wrote it. */
    @Test
    @Tag("slow")
    void aStateWithoutItsReleaseCommitGoesOnFromTheTagAPersonMade() {
        FixtureUmbrella umbrella = pinned(tmp);
        Path file = stoppedOnceAt(umbrella, Stage.RELEASE_COMMITTED);
        ReleaseState state = StateFile.read(file);
        StateFile.write(file, new ReleaseState(state.status(), state.modules().stream()
                .map(entry -> entry.released(Optional.empty())).toList()));
        List<String> refused = lines();
        assertEquals(Status.STOPPED, resume(umbrella, served(), refused).status(), String.join("\n", refused));
        assertFalse(tags(umbrella, "b").contains("v0.1.1"));

        FixtureUmbrella.git(umbrella.dir("b"), "tag", "-a", "v0.1.1", "-m", "by hand");
        List<String> resumed = lines();

        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));
    }

    /** A step may write any file, so one changed and not recorded may be its work or somebody's: nobody guesses. */
    @Test
    @Tag("slow")
    void aResumeOfACommitWithStepsRefusesAChangeItDidNotRecord() {
        FixtureUmbrella umbrella = pinned(tmp);
        Path edited = umbrella.dir("b").resolve("src/B.java");
        Path record = tmp.resolve("record");
        config(umbrella, "steps:\n  - {at: before-release-commit, modules: [b], run: "
                + yamlList(probe(record, 3)) + "}\n");
        List<String> lines = lines();
        assertEquals(Status.STOPPED, run(umbrella, EXECUTE, served(), lines, "a", "b").status(),
                String.join("\n", lines));
        write(edited, "class B { int half; }\n");
        config(umbrella, "steps:\n  - {at: before-release-commit, modules: [b], run: "
                + yamlList(probe(record, 0)) + "}\n");
        List<String> refused = lines();

        assertEquals(Status.STOPPED, resume(umbrella, served(), refused).status(), String.join("\n", refused));

        assertTrue(refused.stream().anyMatch(line -> line.startsWith("stopped at b") && line.contains("src/B.java")),
                String.join("\n", refused));
        assertFalse(tags(umbrella, "b").contains("v0.1.1"));

        FixtureUmbrella.git(umbrella.dir("b"), "checkout", "-q", "--", "src/B.java");
        List<String> resumed = lines();
        assertEquals(Status.DONE, resume(umbrella, served(), resumed).status(), String.join("\n", resumed));
    }

    /**
     * Runs {@code a} and {@code b}, the operator stopping it once {@code b} has reached {@code stage}; the state it
     * left.
     */
    private static Path stoppedOnceAt(FixtureUmbrella umbrella, Stage stage) {
        AtomicBoolean stop = new AtomicBoolean();
        Outcome stopped = Release.run(umbrella.root(), Requests.parse(List.of("a", "b"), Optional.empty()), EXECUTE,
                stop::get, event -> {
                    if (event instanceof Event.Reached reached && reached.module().name().equals("b")
                            && reached.stage() == stage) {
                        stop.set(true);
                    }
                }, wiring(served()));
        assertEquals(Status.STOPPED, stopped.status());
        Path state = stopped.state().orElseThrow();
        assertEquals(stage, StateFile.read(state).entry("b").orElseThrow().stage());
        return state;
    }

    /** What ends a run with no word: nothing of it catches this, as nothing does a kill. */
    private static final class Killed extends RuntimeException {
    }

    /** A run whose {@code nth} {@code goal} on {@code module}'s pom does its work, then throws {@code failure}. */
    private static Wiring failingAfter(String module, String goal, int nth, RuntimeException failure) {
        Wiring wiring = wiring(served());
        AtomicInteger ran = new AtomicInteger();
        return new Wiring(wiring.targets(), wiring.github(), wiring.sleeper(), runner -> {
            Goals goals = wiring.goals().apply(runner);
            return (pom, name, properties) -> {
                goals.run(pom, name, properties);
                if (name.equals(goal) && pom.toAbsolutePath().getParent().endsWith(module)
                        && ran.incrementAndGet() == nth) {
                    throw failure;
                }
            };
        }, wiring.clock(), wiring.fetch(), wiring.atPins(), wiring.repos());
    }

    private static List<String> files(FixtureUmbrella umbrella, String path, String ref) {
        return FixtureUmbrella.git(umbrella.dir(path), "ls-tree", "-r", "--name-only", ref).lines();
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A run of {@code a} and {@code b} stopped on {@code b} before its release commit: {@code b} pins the snapshot
     * {@code a} left, so its CI, which builds {@code a}'s branch, fails until the pin follows.
     */
    private static Wiring stoppedOnAStalePin(FixtureUmbrella umbrella) {
        umbrella.commit("b", ".github/workflows/ci.yml", "on: push\n").push("b");
        GitHub github = (repo, branch) -> Optional.of(!repo.name().equals("b") ? List.of()
                : List.of(new Run("ci", "completed", pinsCurrent(umbrella) ? "success" : "failure", "u",
                head(umbrella, "b"))));
        boolean[] broken = {true};
        Release.AtPins atPins = (module, pins, graph) -> broken[0] ? Optional.of(new GateVerdict("builds-at-pins",
                GateVerdict.Status.REFUSED, "b does not build", "b does not build")) : Optional.empty();
        Wiring wiring = withGitHub(wiring(served(), Assets.NONE, atPins), github);
        List<String> lines = lines();
        assertEquals(Status.STOPPED, run(umbrella, EXECUTE, wiring, lines, "a", "b").status(),
                String.join("\n", lines));
        broken[0] = false;
        return wiring;
    }

    private static boolean pinsCurrent(FixtureUmbrella umbrella) {
        String a = read(umbrella.dir("a").resolve("pom.xml"));
        String held = a.substring(a.indexOf("<version>") + "<version>".length(), a.indexOf("</version>"));
        return read(umbrella.dir("b").resolve("pom.xml")).contains("<a.version>" + held + "</a.version>");
    }

    private static String head(FixtureUmbrella umbrella, String path) {
        return FixtureUmbrella.git(umbrella.dir(path), "rev-parse", "HEAD").out().strip();
    }

    private static String plainDep(String artifact, String version) {
        String whole = dep(artifact, version);
        return whole.substring(whole.indexOf("<dependency>"),
                whole.indexOf("</dependency>") + "</dependency>".length());
    }

    @Test
    void stateDetailWithControlCharactersReadsBack() {
        Path file = tmp.resolve("s.json");
        ReleaseState state = new ReleaseState(ReleaseState.Status.STOPPED, List.of(new ReleaseState.Entry("a",
                Version.parse("1.0.0").orElseThrow(), Stage.FAILED, "bad \u0085 \u009b \u0001 output")));

        StateFile.write(file, state);

        assertEquals(state, StateFile.read(file));
    }

    @Test
    void stateOfACommitUnderWayReadsBack() {
        Path file = tmp.resolve("s.json");
        ReleaseState state = new ReleaseState(ReleaseState.Status.RUNNING, List.of(new ReleaseState.Entry("a",
                Version.parse("1.0.0").orElseThrow(), Stage.SNAPSHOT_COMMITTING, "", 2, Optional.of("0123abc"),
                Set.of("pom.xml", "with \"quotes\".txt"), Version.parse("0.9.0"))));

        StateFile.write(file, state);

        assertEquals(state, StateFile.read(file));
    }

    @Test
    @Tag("slow")
    void finishedRunHasNothingToResume() {
        FixtureUmbrella umbrella = chain(tmp);
        List<String> lines = lines();
        assertEquals(Status.DONE, run(umbrella, EXECUTE, new Flaky(), lines, "a", "b", "c").status(),
                String.join("\n", lines));

        List<String> resumed = lines();
        assertEquals(Status.DONE, resume(umbrella, new Flaky(), resumed).status());
        assertTrue(resumed.getFirst().startsWith("nothing to resume"), resumed.toString());
    }
}
