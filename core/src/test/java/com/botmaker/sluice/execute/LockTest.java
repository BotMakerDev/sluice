// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.Spelling;
import com.botmaker.sluice.decide.Requests;
import com.botmaker.sluice.execute.Release.Status;
import com.botmaker.sluice.spi.PublishTarget;
import com.botmaker.sluice.testing.FixtureUmbrella;
import com.botmaker.sluice.testing.GateFixture.FixedTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.botmaker.sluice.execute.ReleaseFixture.EXECUTE;
import static com.botmaker.sluice.execute.ReleaseFixture.lines;
import static com.botmaker.sluice.execute.ReleaseFixture.pinned;
import static com.botmaker.sluice.execute.ReleaseFixture.run;
import static com.botmaker.sluice.execute.ReleaseFixture.served;
import static com.botmaker.sluice.execute.ReleaseFixture.wiring;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LockTest {

    private static final Release.Options STASHING = new Release.Options(true, false, Optional.empty(), true, true);

    @TempDir
    Path tmp;

    private Path lockFile(FixtureUmbrella umbrella) {
        return umbrella.root().resolve(".git").resolve(Lock.FILE);
    }

    @Test
    void secondRunRefused() {
        FixtureUmbrella umbrella = pinned(tmp);
        try (Lock held = Lock.take(umbrella.root(), line -> { })) {
            Refusal refusal = assertThrows(Refusal.class, () -> run(umbrella, EXECUTE, served(), lines(), "a"));
            assertTrue(refusal.getMessage().contains("another release holds the lock: pid "
                    + ProcessHandle.current().pid()), refusal.getMessage());
        }
        assertEquals(List.of("v1.0.0"), ReleaseFixture.tags(umbrella, "a"));
    }

    /** The files it finds changed may be the first run's half-made commit. */
    @Test
    void aSecondCommandChangesNoFile() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        assertEquals(Status.STOPPED, run(umbrella, EXECUTE, new FixedTarget(Spelling.TAG, Optional.empty(),
                PublishTarget.Served.NO), lines(), "a", "b").status());
        Files.writeString(umbrella.dir("b").resolve("src/B.java"), "class B { int half; }\n");
        List<String> said = lines();
        try (Lock held = Lock.take(umbrella.root(), line -> { })) {
            assertThrows(Refusal.class, () -> run(umbrella, STASHING, served(), said, "b"));
            assertThrows(Refusal.class, () -> Release.resume(umbrella.root(), STASHING, () -> false, event -> {
                if (event instanceof Event.Line line) {
                    said.add(line.text());
                }
            }, wiring(served())));
        }
        assertEquals(List.of(), said, "refused before its first command");
    }

    @Test
    void heldFromTheStashToTheEndOfARunAndOfAResume() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        Path edited = umbrella.dir("b").resolve("src/B.java");
        Files.writeString(edited, "class B { int half; }\n");
        List<String> unlocked = lines();
        List<String> said = lines();
        Consumer<Event> watch = event -> {
            if (event instanceof Event.Line line && line.text().startsWith("    $ ")) {
                said.add(line.text());
                if (!Lock.held(umbrella.root())) {
                    unlocked.add(line.text());
                }
            }
        };

        assertEquals(Status.STOPPED, Release.run(umbrella.root(), Requests.parse(List.of("a", "b"), Optional.empty()),
                STASHING, () -> false, watch, wiring(new FixedTarget(Spelling.TAG, Optional.empty(),
                        PublishTarget.Served.NO))).status());
        assertEquals(Status.DONE, Release.resume(umbrella.root(), STASHING, () -> false, watch,
                wiring(served())).status(), String.join("\n", said));

        assertEquals(2, said.stream().filter(line -> line.contains("stash pop")).count(), String.join("\n", said));
        assertEquals(List.of(), unlocked);
        assertFalse(Lock.held(umbrella.root()));
        assertEquals("class B { int half; }\n", Files.readString(edited));
    }

    @Test
    void heldOnlyWhileALiveRunHoldsIt()throws Exception {
        FixtureUmbrella umbrella = pinned(tmp.resolve("umbrella"));
        assertFalse(Lock.held(umbrella.root()));
        try (Lock taken = Lock.take(umbrella.root(), line -> { })) {
            assertTrue(Lock.held(umbrella.root()));
        }
        assertFalse(Lock.held(umbrella.root()));
        Files.writeString(lockFile(umbrella), "pid=" + Long.MAX_VALUE + "\nhost=" + Lock.host() + "\nsince=then\n");
        assertFalse(Lock.held(umbrella.root()), "a dead run's lock holds nothing");
        assertFalse(Lock.held(Files.createDirectories(tmp.resolve("plain"))), "no git repository, no lock");
    }

    @Test
    void deadHolderIsTakenOver() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        Process gone = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-version").redirectErrorStream(true).start();
        gone.getInputStream().readAllBytes();
        gone.waitFor();
        Files.writeString(lockFile(umbrella), "pid=" + gone.pid() + "\nhost=" + Lock.host() + "\nsince=then\n");
        List<String> said = new ArrayList<>();

        try (Lock taken = Lock.take(umbrella.root(), said::add)) {
            assertTrue(Files.readString(lockFile(umbrella)).contains("pid=" + ProcessHandle.current().pid()));
        }
        assertEquals(List.of("taking over the lock of pid " + gone.pid() + " on " + Lock.host()
                + " since then, which no longer runs"), said);
        assertFalse(Files.exists(lockFile(umbrella)));
    }

    /** The second process starts between the first one's look at the dead lock and its taking it over. */
    @Test
    void oneOfTwoProcessesTakesADeadLockOver() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        Files.writeString(lockFile(umbrella), "pid=" + Long.MAX_VALUE + "\nhost=" + Lock.host() + "\nsince=then\n");
        BlockingQueue<String> answers = new LinkedBlockingQueue<>();
        AtomicReference<Process> other = new AtomicReference<>();
        List<String> taken = new ArrayList<>();

        try (Lock mine = Lock.take(umbrella.root(), line -> {
            try {
                Process process = LockTaker.start(umbrella.root());
                other.set(process);
                Thread.startVirtualThread(() -> process.inputReader().lines().forEach(answers::add));
                assertEquals(LockTaker.ASKING, answers.poll(30, TimeUnit.SECONDS));
                // It waits for this take-over to end; one that does not wait answers here.
                Optional.ofNullable(answers.poll(2, TimeUnit.SECONDS)).ifPresent(answers::add);
            } catch (IOException | InterruptedException e) {
                throw new AssertionError(e);
            }
        })) {
            taken.add("this one");
            if (LockTaker.TAKEN.equals(answers.poll(30, TimeUnit.SECONDS))) {
                taken.add("the other");
            }
        } catch (Refusal refused) {
            taken.add("the other");
        } finally {
            other.get().destroy();
        }

        assertEquals(1, taken.size(), taken.toString());
    }

    @Test
    void holderOnAnotherHostRefused() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        Files.writeString(lockFile(umbrella), "pid=1\nhost=elsewhere.invalid\nsince=then\n");

        Refusal refusal = assertThrows(Refusal.class, () -> Lock.take(umbrella.root(), line -> { }));

        assertTrue(refusal.getMessage().contains("on elsewhere.invalid"), refusal.getMessage());
        assertTrue(Files.exists(lockFile(umbrella)));
    }

    @Test
    void lockReleasedOnRefusal() throws Exception {
        FixtureUmbrella umbrella = pinned(tmp);
        // A tracked file changed: an untracked one alone is no refusal, and an owed dependent is now added.
        Files.writeString(umbrella.dir("a").resolve("pom.xml"), "<!-- not committed -->\n",
                StandardOpenOption.APPEND);

        assertEquals(Status.REFUSED, run(umbrella, EXECUTE, served(), lines(), "a").status());

        assertFalse(Files.exists(lockFile(umbrella)));
    }
}
