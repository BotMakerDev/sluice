// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.gate;

import com.botmaker.sluice.Git;
import com.botmaker.sluice.Runner;
import com.botmaker.sluice.config.Config;
import com.botmaker.sluice.gate.GateVerdict.Status;
import com.botmaker.sluice.github.GitHub;
import com.botmaker.sluice.github.GitHub.Repo;
import com.botmaker.sluice.github.GitHub.Run;
import com.botmaker.sluice.model.Module;
import com.botmaker.sluice.spi.GateContext;
import com.botmaker.sluice.testing.FixtureUmbrella;
import com.botmaker.sluice.testing.GateFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.botmaker.sluice.testing.GateFixture.check;
import static com.botmaker.sluice.testing.GateFixture.only;
import static com.botmaker.sluice.testing.PlainUmbrella.dep;
import static com.botmaker.sluice.testing.PlainUmbrella.pom;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CiGateTest {

    private static final Run RUNNING = new Run("ci", "in_progress", "", "https://example.invalid/3", "cccccccccc");
    private static final Run FAILED = new Run("ci", "completed", "failure", "https://example.invalid/2", "bbbbbbbbbb");
    private static final Run PASSED = new Run("ci", "completed", "success", "https://example.invalid/1", "aaaaaaaaaa");

    @TempDir
    Path tmp;

    private FixtureUmbrella umbrella;

    @BeforeEach
    void create() {
        umbrella = FixtureUmbrella.create(tmp).module("a", pom("a", "0.1.0-SNAPSHOT", ""));
    }

    private GateVerdict verdict(Optional<List<Run>> runs) {
        GitHub github = (repo, branch) -> {
            assertEquals("owner/a on main", repo + " on " + branch);
            return runs;
        };
        return only(check(new CiGate(Optional.of(github), module -> Optional.of(new Repo("owner", module.name()))),
                umbrella, Config.defaults(), "a"));
    }

    @Test
    void failureRefused() {
        GateVerdict verdict = verdict(Optional.of(List.of(FAILED, PASSED)));

        assertEquals(Status.REFUSED, verdict.status());
        assertTrue(verdict.refusal().contains("ci: failure at bbbbbbb  https://example.invalid/2"), verdict.refusal());
    }

    @Test
    void runningLeavesTheNewestFinishedToAnswer() {
        GateVerdict green = verdict(Optional.of(List.of(RUNNING, passedAtHead(), FAILED)));
        GateVerdict red = verdict(Optional.of(List.of(RUNNING, FAILED, PASSED)));

        assertEquals(Status.OK, green.status(), green.refusal());
        assertTrue(green.line().contains("a newer run is still going"), green.line());
        assertEquals(Status.REFUSED, red.status());
    }

    /** A green run of the commit {@code a} is on. */
    private Run passedAtHead() {
        String head = FixtureUmbrella.git(umbrella.dir("a"), "rev-parse", "HEAD").lines().getFirst();
        return new Run("ci", "completed", "success", "https://example.invalid/5", head);
    }

    @Test
    void greenRunOfAnOlderCommitSkipped() {
        GateVerdict verdict = verdict(Optional.of(List.of(PASSED)));

        assertEquals(Status.SKIPPED, verdict.status());
        assertTrue(verdict.line().contains("no finished run built its HEAD"), verdict.line());
    }

    @Test
    void cancelledRunLeavesTheOneBeforeItToAnswer() {
        Run cancelled = new Run("ci", "completed", "cancelled", "https://example.invalid/6", "eeeeeeeeee");

        assertEquals(Status.OK, verdict(Optional.of(List.of(cancelled, passedAtHead()))).status());
        assertEquals(Status.REFUSED, verdict(Optional.of(List.of(cancelled, FAILED))).status());
    }

    @Test
    void anotherWorkflowsFailureIsNotHiddenByANewerGreenOne() {
        Run pages = new Run("pages", "completed", "success", "https://example.invalid/4", "dddddddddd");

        assertEquals(Status.REFUSED, verdict(Optional.of(List.of(pages, FAILED))).status());
    }

    /** A run of a second workflow, {@code reuse}, on the commit {@code a} is on. */
    private Run reuseAtHead(String status, String conclusion) {
        return new Run("reuse", status, conclusion, "https://github.com/owner/a/actions/runs/99", passedAtHead().sha());
    }

    @Test
    void aWorkflowStillGoingOnHeadIsNotAnsweredByAnother() {
        Run older = new Run("reuse", "completed", "success", "https://example.invalid/12", "aaaaaaaaaa");

        GateVerdict verdict = verdict(Optional.of(List.of(reuseAtHead("in_progress", ""), passedAtHead(), older)));

        assertEquals(Status.SKIPPED, verdict.status(), verdict.line());
        assertTrue(verdict.line().contains("reuse is still going on its HEAD"), verdict.line());
    }

    @Test
    void aWorkflowCancelledOnHeadIsNotAnsweredByAnother() {
        Run cancelled = reuseAtHead("completed", "cancelled");

        GateVerdict verdict = verdict(Optional.of(List.of(cancelled, passedAtHead())));

        assertEquals(Status.SKIPPED, verdict.status(), verdict.line());
        assertTrue(verdict.line().contains("reuse was cancelled on its HEAD"), verdict.line());
        assertEquals(Status.OK, verdict(Optional.of(List.of(cancelled, reuseAtHead("completed", "success"),
                passedAtHead()))).status(), "a finished run of the same workflow on the same commit answers");
    }

    @Test
    void aWorkflowWithNoRunOnHeadLeavesTheOthersToAnswer() {
        Run elsewhere = new Run("reuse", "completed", "cancelled", "https://example.invalid/13", "aaaaaaaaaa");

        assertEquals(Status.OK, verdict(Optional.of(List.of(passedAtHead(), elsewhere))).status());
    }

    /** What the gate answers when the rerun of {@code reuse}, red on {@code HEAD}, stays as {@code after} says. */
    private GateVerdict rerunEndingAs(Run... after) {
        Run older = new Run("reuse", "completed", "success", "https://example.invalid/12", "aaaaaaaaaa");
        List<Run> ended = new ArrayList<>(List.of(after));
        ended.addAll(List.of(passedAtHead(), older));
        List<List<Run>> answers = new ArrayList<>(List.of(
                List.of(reuseAtHead("completed", "failure"), passedAtHead(), older), ended));
        GitHub github = new GitHub() {
            @Override
            public Optional<List<Run>> runs(Repo repo, String branch) {
                return Optional.of(answers.size() > 1 ? answers.removeFirst() : answers.getFirst());
            }

            @Override
            public Optional<String> rerunFailed(Repo repo, Run run) {
                return Optional.empty();
            }

            @Override
            public Optional<String> failedLog(Repo repo, Run run) {
                return Optional.of("status code: 429");
            }
        };
        return only(new CiGate(Optional.of(github), module -> Optional.of(new Repo("owner", module.name())),
                Optional.of(d -> true)).check(executing(GateFixture.context(umbrella, Config.defaults(), false, "a"))));
    }

    @Test
    void aRedRunStandsUntilItsRerunAnswers() {
        Run newer = new Run("reuse", "completed", "success", "https://example.invalid/14", passedAtHead().sha());
        GateVerdict going = rerunEndingAs(reuseAtHead("in_progress", ""));
        GateVerdict cancelled = rerunEndingAs(reuseAtHead("completed", "cancelled"));

        assertEquals(Status.REFUSED, going.status(), going.line());
        assertTrue(going.refusal().contains("The rerun of reuse is still going"), going.refusal());
        assertEquals(Status.REFUSED, cancelled.status(), cancelled.line());
        assertTrue(cancelled.refusal().contains("The rerun of reuse was cancelled"), cancelled.refusal());
        assertEquals(Status.OK, rerunEndingAs(reuseAtHead("completed", "success")).status());
        assertEquals(Status.OK, rerunEndingAs(newer, reuseAtHead("completed", "cancelled")).status(),
                "a newer run of the workflow answers in its place");
    }

    @Test
    void aRemovedWorkflowsFailureIsIgnored() {
        Run gone = new Run("build", "completed", "failure", "https://example.invalid/7", "ffffffffff",
                ".github/workflows/build.yml", "");
        Run pages = new Run("pages", "completed", "failure", "https://example.invalid/8", "ffffffffff",
                "dynamic/pages/pages-build-deployment", "");

        assertEquals(Status.OK, verdict(Optional.of(List.of(passedAtHead(), gone))).status(),
                "a workflow no longer in the module says nothing of its branch now");
        assertEquals(Status.REFUSED, verdict(Optional.of(List.of(passedAtHead(), pages))).status(),
                "GitHub's own workflows have no file, and still count");
    }

    /** A dependent's CI builds its upstream's branch: an upstream green since it failed is named. */
    @Test
    void anUpstreamGreenSinceTheFailureIsNamed() {
        FixtureUmbrella two = FixtureUmbrella.create(tmp.resolve("two"))
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "0.1.0-SNAPSHOT", "  <properties><a.version>1.0.0-SNAPSHOT</a.version>"
                        + "</properties>\n" + dep("a", "${a.version}")));
        Run failed = new Run("ci", "completed", "failure", "https://example.invalid/9", "bbbbbbbbbb", "",
                "2026-11-10T03:20:00Z");
        Run greenBefore = new Run("ci", "completed", "success", "https://example.invalid/10", "aaaaaaaaaa", "",
                "2026-11-10T03:00:00Z");
        Run greenAfter = new Run("ci", "completed", "success", "https://example.invalid/11", "9999999999", "",
                "2026-11-10T04:00:00Z");

        GateVerdict previewed = only(check(new CiGate(Optional.of((repo, branch) -> Optional.of(
                repo.name().equals("a") ? List.of(greenAfter) : List.of(failed))),
                module -> Optional.of(new Repo("owner", module.name()))), two, Config.defaults(), "b"));
        GateVerdict notNamed = only(check(new CiGate(Optional.of((repo, branch) -> Optional.of(
                repo.name().equals("a") ? List.of(greenBefore) : List.of(failed))),
                module -> Optional.of(new Repo("owner", module.name()))), two, Config.defaults(), "b"));
        // GitHub refuses the rerun: the refusal names the upstream and why.
        GateVerdict named = only(new CiGate(Optional.of((repo, branch) -> Optional.of(
                repo.name().equals("a") ? List.of(greenAfter) : List.of(failed))),
                module -> Optional.of(new Repo("owner", module.name())), Optional.of(d -> true))
                .check(executing(GateFixture.context(two, Config.defaults(), false, "b"))));

        assertEquals(Status.SKIPPED, previewed.status());
        assertTrue(previewed.line().contains("a run reruns its failed jobs and waits up to 20 min"), previewed.line());
        assertEquals(Status.REFUSED, named.status());
        assertTrue(named.refusal().contains("a went green after it, at 9999999: if it failed in a's build, rerun it"),
                named.refusal());
        assertTrue(named.refusal().contains("Its rerun was refused: this GitHub client reruns nothing"),
                named.refusal());
        assertFalse(notNamed.refusal().contains("went green"), notNamed.refusal());
    }

    @Test
    void aRunRerunsARedRunAnUpstreamFixedAndWaitsForIt() {
        FixtureUmbrella two = FixtureUmbrella.create(tmp.resolve("two"))
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "0.1.0-SNAPSHOT", "  <properties><a.version>1.0.0-SNAPSHOT</a.version>"
                        + "</properties>\n" + dep("a", "${a.version}")));
        String head = Git.line(two.dir("b"), "rev-parse", "HEAD").orElseThrow();
        String url = "https://github.com/owner/b/actions/runs/77";
        Run failed = new Run("ci", "completed", "failure", url, head, "", "2026-11-10T03:20:00Z");
        Run rerunning = new Run("ci", "in_progress", "", url, head, "", "2026-11-10T05:00:00Z");
        Run passed = new Run("ci", "completed", "success", url, head, "", "2026-11-10T05:10:00Z");
        Run greenAfter = new Run("ci", "completed", "success", "u", "9999999999", "", "2026-11-10T04:00:00Z");
        List<List<Run>> answers = new ArrayList<>(List.of(List.of(failed), List.of(rerunning), List.of(passed)));
        List<String> reran = new ArrayList<>();
        GitHub github = new GitHub() {
            @Override
            public Optional<List<Run>> runs(Repo repo, String branch) {
                return Optional.of(repo.name().equals("a") ? List.of(greenAfter)
                        : answers.size() > 1 ? answers.removeFirst() : answers.getFirst());
            }

            @Override
            public Optional<String> rerunFailed(Repo repo, Run run) {
                reran.add(repo + " " + run.id().orElseThrow());
                return Optional.empty();
            }
        };

        GateVerdict verdict = only(new CiGate(Optional.of(github), module -> Optional.of(new Repo("owner",
                module.name())), Optional.of(d -> true))
                .check(executing(GateFixture.context(two, Config.defaults(), false, "b"))));

        assertEquals(List.of("owner/b 77"), reran);
        assertEquals(Status.OK, verdict.status(), verdict.refusal());
    }

    @Test
    void aRunRerunsARedRunTheNetworkFailedAndWaitsForIt() {
        String head = Git.line(umbrella.dir("a"), "rev-parse", "HEAD").orElseThrow();
        String url = "https://github.com/owner/a/actions/runs/88";
        Run failed = new Run("ci", "completed", "failure", url, head, "", "2026-12-14T19:05:40Z");
        Run passed = new Run("ci", "completed", "success", url, head, "", "2026-12-14T19:20:00Z");
        String refusedLog = "build\tInstall\t2026-12-14T19:05:36Z [ERROR] Could not transfer artifact x:y:pom:3.4.0 "
                + "from/to central (https://repo.maven.apache.org/maven2): status code: 429, reason phrase: Too Many "
                + "Requests (429)\n";
        List<String> reran = new ArrayList<>();
        List<String> said = new ArrayList<>();
        List<List<Run>> answers = new ArrayList<>(List.of(List.of(failed), List.of(passed)));
        GitHub github = new GitHub() {
            @Override
            public Optional<List<Run>> runs(Repo repo, String branch) {
                return Optional.of(answers.size() > 1 ? answers.removeFirst() : answers.getFirst());
            }

            @Override
            public Optional<String> rerunFailed(Repo repo, Run run) {
                reran.add(repo + " " + run.id().orElseThrow());
                return Optional.empty();
            }

            @Override
            public Optional<String> failedLog(Repo repo, Run run) {
                return Optional.of(refusedLog);
            }
        };
        GateContext preview = GateFixture.context(umbrella, Config.defaults(), false, "a");
        GateContext run = new GateContext(preview.umbrella(), preview.graph(), preview.plan(), preview.config(),
                new Runner(false, said::add), false);

        GateVerdict verdict = only(new CiGate(Optional.of(github), module -> Optional.of(new Repo("owner",
                module.name())), Optional.of(d -> true)).check(run));

        assertEquals(List.of("owner/a 88"), reran);
        assertEquals(Status.OK, verdict.status(), verdict.refusal());
        assertTrue(said.stream().anyMatch(line -> line.contains("failed on the network (status code: 429)")),
                said.toString());
    }

    @Test
    void aRedRunWhoseLogSaysNothingOfTheNetworkIsNotRerun() {
        List<String> reran = new ArrayList<>();
        GitHub github = new GitHub() {
            @Override
            public Optional<List<Run>> runs(Repo repo, String branch) {
                return Optional.of(List.of(FAILED));
            }

            @Override
            public Optional<String> rerunFailed(Repo repo, Run run) {
                reran.add(run.url());
                return Optional.empty();
            }

            @Override
            public Optional<String> failedLog(Repo repo, Run run) {
                return Optional.of("[ERROR] Tests run: 9, Failures: 1\n[ERROR] expected: <1> but was: <2>\n");
            }
        };

        GateVerdict verdict = only(new CiGate(Optional.of(github), module -> Optional.of(new Repo("owner",
                module.name())), Optional.of(d -> true))
                .check(executing(GateFixture.context(umbrella, Config.defaults(), false, "a"))));

        assertEquals(Status.REFUSED, verdict.status());
        assertEquals(List.of(), reran);
    }

    @Test
    void passingLinesAreTheNetworksOnly() {
        assertEquals(Optional.of("status code: 429"), CiGate.passingLine(
                "x\n[ERROR] ... status code: 429, reason phrase: Too Many Requests (429)\n"));
        assertEquals(Optional.of("503 Service Unavailable"), CiGate.passingLine("HTTP/1.1 503 Service Unavailable"));
        assertEquals(Optional.of("Read timed out"), CiGate.passingLine("java.net.SocketTimeoutException: Read timed out"));
        assertEquals(Optional.empty(), CiGate.passingLine("2026-12-14T19:05:36.1974299Z [ERROR] Tests run: 4290"));
    }

    @Test
    void nothingFinishedOrNoAnswerSkipped() {
        assertEquals(Status.SKIPPED, verdict(Optional.of(List.of(RUNNING))).status());
        assertEquals(Status.SKIPPED, verdict(Optional.of(List.of())).status());
        assertEquals(Status.SKIPPED, verdict(Optional.empty()).status());
    }

    /** A module with a workflow and one commit its origin lacks; its {@code HEAD}. */
    private String aheadWithAWorkflow() {
        umbrella.commit("a", ".github/workflows/ci.yml", "on: push\n").commit("a", "src/A.java", "class A {}\n");
        return Git.line(umbrella.dir("a"), "rev-parse", "HEAD").orElseThrow();
    }

    private static Module pendingOne(CiGate gate) {
        assertEquals(1, gate.pending().size(), gate.pending().toString());
        return gate.pending().iterator().next();
    }

    private static GateContext executing(GateContext preview) {
        return new GateContext(preview.umbrella(), preview.graph(), preview.plan(), preview.config(),
                new Runner(false, line -> { }), false);
    }

    @Test
    void previewSaysItWouldPushAndWait() {
        aheadWithAWorkflow();
        GitHub github = (repo, branch) -> Optional.of(List.of(PASSED));

        GateVerdict verdict = only(check(new CiGate(Optional.of(github), module -> Optional.of(new Repo("o", "a"))),
                umbrella, Config.defaults(), "a"));

        assertEquals(Status.SKIPPED, verdict.status());
        assertTrue(verdict.line().contains("a is 2 commit(s) ahead of origin/main: a run pushes it and waits up to "
                + "20 min for CI on its HEAD"), verdict.line());
        assertNotEquals(Git.line(umbrella.dir("a"), "rev-parse", "HEAD"),
                Git.line(umbrella.dir("a"), "rev-parse", "refs/remotes/origin/main"), "a preview pushes nothing");
    }

    @Test
    void runPushesThenSettlesCiOnHeadBeforeTheReleaseCommit() {
        String head = aheadWithAWorkflow();
        List<List<Run>> answers = new ArrayList<>(List.of(List.of(PASSED),
                List.of(new Run("ci", "in_progress", "", "u", head), PASSED),
                List.of(new Run("ci", "completed", "success", "u", head), PASSED)));
        GitHub github = (repo, branch) -> Optional.of(answers.size() > 1 ? answers.removeFirst() : answers.getFirst());
        CiGate gate = new CiGate(Optional.of(github), module -> Optional.of(new Repo("o", "a")),
                Optional.of(duration -> true));
        GateContext ctx = executing(GateFixture.context(umbrella, Config.defaults(), false, "a"));

        GateVerdict deferred = only(gate.check(ctx));

        assertEquals(Status.SKIPPED, deferred.status());
        assertTrue(deferred.line().contains("is still running: the run waits for it, up to 20 min, just before a's "
                + "release commit"), deferred.line());
        assertEquals(Optional.of(head), Git.line(umbrella.dir("a"), "rev-parse", "refs/remotes/origin/main"),
                "pushed before waiting");
        Module a = pendingOne(gate);
        assertEquals(Optional.empty(), gate.settle(ctx, a, false), "still running");
        GateVerdict settled = gate.settle(ctx, a, false).orElseThrow();
        assertEquals(Status.OK, settled.status(), settled.line());
        assertTrue(gate.pending().isEmpty());
    }

    @Test
    void lastSettleLeavesCiUncheckedWhenNoRunBuiltHead() {
        aheadWithAWorkflow();
        GitHub github = (repo, branch) -> Optional.of(List.of(PASSED));
        CiGate gate = new CiGate(Optional.of(github), module -> Optional.of(new Repo("o", "a")),
                Optional.of(duration -> true));
        GateContext ctx = executing(GateFixture.context(umbrella, Config.defaults(), false, "a"));
        gate.check(ctx);
        Module a = pendingOne(gate);

        assertEquals(Optional.empty(), gate.settle(ctx, a, false));
        GateVerdict verdict = gate.settle(ctx, a, true).orElseThrow();

        assertEquals(Status.SKIPPED, verdict.status());
        assertTrue(verdict.line().contains("no finished run built its HEAD"), verdict.line());
    }

    @Test
    void noTokenSkipped() {
        GateVerdict verdict = only(check(new CiGate(Optional.empty()), umbrella, Config.defaults(), "a"));

        assertEquals(Status.SKIPPED, verdict.status());
        assertTrue(verdict.line().contains("GITHUB_TOKEN"), verdict.line());
    }

    @Test
    void remoteThatIsNotOnGitHubSkipped() {
        GitHub github = (repo, branch) -> Optional.of(List.of(FAILED));

        assertEquals(Status.SKIPPED,
                only(check(new CiGate(Optional.of(github)), umbrella, Config.defaults(), "a")).status());
    }
}
