// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import com.botmaker.sluice.Level;
import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.Version;
import com.botmaker.sluice.decide.Decider;
import com.botmaker.sluice.decide.Plan;
import com.botmaker.sluice.desktop.Fixtures;
import com.botmaker.sluice.desktop.model.ReleaseSpec;
import com.botmaker.sluice.desktop.model.Umbrella;
import com.botmaker.sluice.execute.Cuts;
import com.botmaker.sluice.execute.Event;
import com.botmaker.sluice.execute.Release;
import com.botmaker.sluice.execute.ReleaseState;
import com.botmaker.sluice.execute.Stage;
import com.botmaker.sluice.gate.GateVerdict;
import javafx.scene.control.ButtonType;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.util.WaitForAsyncUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseTabTest extends FxHeadless {

    @TempDir
    Path tmp;

    private Umbrella umbrella;
    private Fake backend;
    private ReleaseTab tab;

    /** Answers a preview with the real decide pass and the verdicts it is given; runs nothing. */
    private static final class Fake implements ReleaseBackend {
        final List<ReleaseSpec> previewed = new ArrayList<>();
        List<GateVerdict> verdicts = List.of(new GateVerdict("clean", GateVerdict.Status.OK, "every tree clean", ""));
        volatile Supplier<Optional<ReleaseState>> resumable = Optional::empty;
        volatile Cuts agreed;
        /** A preview or a run answers only once this is down: a test holds it to act while it runs. */
        CountDownLatch hold = new CountDownLatch(0);

        @Override
        public Release.Preview preview(Path root, ReleaseSpec spec) {
            try {
                hold.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            previewed.add(spec);
            Umbrella read = Umbrella.open(root);
            Plan plan = Decider.decide(read.graph(), read.config(), spec.requests(),
                    spec.options(false).dependents(read.config()));
            return new Release.Preview(plan, read.config().tagPattern(), verdicts);
        }

        @Override
        public Release.Outcome run(Path root, ReleaseSpec spec, Cuts agreed, BooleanSupplier stop,
                                   Consumer<Event> events) {
            this.agreed = agreed;
            try {
                hold.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new Release.Outcome(Release.Status.DONE, Optional.empty(), Optional.empty());
        }

        @Override
        public Release.Outcome resume(Path root, ReleaseSpec spec, BooleanSupplier stop, Consumer<Event> events) {
            throw new AssertionError("no run in this test");
        }

        @Override
        public Optional<ReleaseState> resumable(Path root) {
            return resumable.get();
        }
    }

    @BeforeEach
    void open() {
        umbrella = Fixtures.open(Fixtures.pinned(tmp));
        backend = new Fake();
        interact(() -> {
            tab = new ReleaseTab(umbrella, backend, url -> {
            });
            show(tab);
        });
        settle();
    }

    private static void settle() {
        WaitForAsyncUtils.sleep(200, TimeUnit.MILLISECONDS);
        WaitForAsyncUtils.waitForFxEvents();
    }

    private void previewAllPatch() throws TimeoutException {
        interact(() -> tab.all().setSelected(true));
        interact(() -> tab.previewButton().fire());
        // Preview is disabled while it runs, and enabled again once its answer is shown.
        WaitForAsyncUtils.waitFor(20, TimeUnit.SECONDS, () -> !tab.previewButton().isDisabled());
        WaitForAsyncUtils.waitForFxEvents();
    }

    @Test
    void nothingAskedPreviewsNothing() {
        assertTrue(tab.previewButton().isDisabled());
        assertTrue(tab.executeButton().isDisabled());
        assertTrue(tab.resumeButton().isDisabled());
    }

    @Test
    void aCleanPreviewArmsExecuteAndSaysWhatItWouldCut() throws TimeoutException {
        previewAllPatch();

        assertEquals("sluice preview --all patch", tab.commandLine());
        assertFalse(tab.executeButton().isDisabled());
        assertEquals("1.0.0 → 1.0.1", tab.cut("a"));
        assertTrue(tab.output().startsWith("decided:\n  a 1.0.0 -> 1.0.1\n  b 0.1.0 -> 0.1.1\n"), tab.output());
        assertTrue(tab.output().contains("[OK] clean: every tree clean"), tab.output());
    }

    @Test
    void theRunIsToldFromItsStartToItsEnd() throws TimeoutException {
        previewAllPatch();
        assertFalse(tab.releasing().get());
        backend.hold = new CountDownLatch(1);
        AtomicReference<Boolean> atEnd = new AtomicReference<>();
        interact(() -> tab.setOnEnded(() -> atEnd.set(tab.releasing().get())));

        later(() -> tab.executeButton().fire());
        waitFor(() -> lookup(".dialog-pane .text-field").tryQuery().isPresent());
        interact(() -> lookup(".dialog-pane .text-field").queryAs(TextField.class).setText(ReleaseConfirm.WORD));
        interact(() -> lookup("Cut the release").queryButton().fire());
        waitFor(() -> tab.releasing().get());

        backend.hold.countDown();
        waitFor(() -> atEnd.get() != null);
        assertFalse(atEnd.get(), "the tabs reload once nothing is blocked");
        assertEquals("{a=v1.0.1, b=v0.1.1}", backend.agreed.toString());
    }

    private static ReleaseState stopped(ReleaseState.Entry... entries) {
        return new ReleaseState(ReleaseState.Status.STOPPED, List.of(entries));
    }

    private static ReleaseState.Entry entry(String module, int patch, Stage stage, String detail) {
        return new ReleaseState.Entry(module, new Version(1, 0, patch), stage, detail);
    }

    private String asked() {
        waitFor(() -> lookup(".dialog-pane .text-area").tryQuery().isPresent());
        return lookup(".dialog-pane .text-area").queryAs(TextArea.class).getText();
    }

    @Test
    void resumeListsWhatItWouldCutAsTheRunIsNow() {
        backend.resumable = () -> Optional.of(stopped(entry("a", 1, Stage.DECIDED, "")));
        interact(() -> tab.setShowing(true));
        waitFor(() -> !tab.resumeButton().isDisabled());
        backend.resumable = () -> Optional.of(stopped(entry("a", 1, Stage.FAILED, "the build broke"),
                entry("b", 2, Stage.DECIDED, ""), entry("c", 3, Stage.SNAPSHOT, "")));

        later(() -> tab.resumeButton().fire());
        String list = asked();
        answer(ButtonType.CANCEL);

        assertTrue(list.contains("a  v1.0.2") && list.contains("v1.0.1") && list.contains("the build broke"), list);
        assertTrue(list.contains("b  v1.0.2"), list);
        assertFalse(list.contains("c  "), list);
        waitFor(() -> !tab.resumeButton().isDisabled());
        assertEquals("Resume… (2 left)", tab.resumeButton().getText());
    }

    @Test
    void resumeAsksNothingOnceTheRunWasFinishedElsewhere() {
        backend.resumable = () -> Optional.of(stopped(entry("a", 1, Stage.DECIDED, "")));
        interact(() -> tab.setShowing(true));
        waitFor(() -> !tab.resumeButton().isDisabled());
        backend.resumable = Optional::empty;

        later(() -> tab.resumeButton().fire());
        waitFor(() -> tab.resumeButton().getText().equals("Resume…"));
        settle();

        assertTrue(lookup(".dialog-pane").tryQuery().isEmpty());
        assertTrue(tab.resumeButton().isDisabled());
    }

    @Test
    void aStateThatDoesNotReadIsSaidBesideResumeUntilItReads() throws TimeoutException {
        backend.resumable = () -> {
            throw new Refusal("x.json: not a sluice state file");
        };
        interact(() -> tab.setShowing(true));
        waitFor(() -> tab.resumeProblem().contains("x.json: not a sluice state file"));
        previewAllPatch();
        assertTrue(tab.resumeProblem().contains("x.json"), "a preview's status does not hide it");

        backend.resumable = Optional::empty;
        interact(() -> tab.setShowing(true));
        waitFor(() -> tab.resumeProblem().isEmpty());
    }

    @Test
    void aSavedConfigDisarmsExecuteAndKeepsTheRequests() throws Exception {
        interact(() -> tab.request("a", "minor"));
        previewAllPatch();
        assertFalse(tab.executeButton().isDisabled());
        Files.writeString(umbrella.root().resolve("sluice.yml"), "changelog: true\ntag: \"r{version}\"\n");

        interact(() -> tab.configSaved());
        assertTrue(tab.executeButton().isDisabled());
        assertEquals("", tab.cut("a"));
        waitFor(() -> !tab.previewButton().isDisabled());

        assertTrue(tab.executeButton().isDisabled());
        assertEquals("minor", tab.spec().picked().get("a"));
    }

    @Test
    void aConfigSavedWhileAPreviewRunsDropsIt() {
        backend.hold = new CountDownLatch(1);
        interact(() -> tab.all().setSelected(true));
        interact(() -> tab.previewButton().fire());

        backend.resumable = () -> Optional.of(stopped(entry("a", 1, Stage.DECIDED, "")));
        interact(() -> tab.setShowing(true));
        interact(() -> tab.configSaved());
        settle();
        assertTrue(tab.resumeButton().isDisabled(), "the dropped preview's gates still run");
        backend.hold.countDown();
        waitFor(() -> !tab.previewButton().isDisabled());
        assertFalse(tab.resumeButton().isDisabled());

        assertTrue(tab.executeButton().isDisabled());
        assertEquals("", tab.cut("a"));
    }

    @Test
    void changingAFlagAfterThePreviewDisarmsExecute()throws TimeoutException {
        previewAllPatch();

        interact(() -> tab.level().setValue(Level.MINOR));

        assertTrue(tab.executeButton().isDisabled());
        assertEquals("sluice preview --all minor", tab.commandLine());
    }

    @Test
    void stopDropsAPreviewAndItsAnswerIsIgnored() throws TimeoutException {
        backend.hold = new CountDownLatch(1);
        interact(() -> tab.all().setSelected(true));
        interact(() -> tab.previewButton().fire());
        assertFalse(tab.stopButton().isDisabled());

        interact(() -> tab.stopButton().fire());
        // Its gates still run: no new preview until they end.
        assertTrue(tab.previewButton().isDisabled());
        backend.hold.countDown();
        WaitForAsyncUtils.waitFor(20, TimeUnit.SECONDS, () -> !tab.previewButton().isDisabled());
        settle();

        assertTrue(tab.executeButton().isDisabled());
        assertEquals("", tab.cut("a"));
    }

    @Test
    void aPreviewWhoseFlagsChangedWhileItRanArmsNothing() throws TimeoutException {
        backend.hold = new CountDownLatch(1);
        interact(() -> tab.all().setSelected(true));
        interact(() -> tab.previewButton().fire());
        interact(() -> tab.level().setValue(Level.MINOR));

        backend.hold.countDown();
        WaitForAsyncUtils.waitFor(20, TimeUnit.SECONDS, () -> !tab.previewButton().isDisabled());
        settle();

        assertTrue(tab.executeButton().isDisabled());
        assertEquals("", tab.cut("a"));
    }

    @Test
    void aRefusedPreviewShowsTheGateAndArmsNothing() throws TimeoutException {
        backend.verdicts = List.of(new GateVerdict("clean", GateVerdict.Status.REFUSED, "b is dirty",
                "b: src/B.java modified"));

        previewAllPatch();

        assertTrue(tab.executeButton().isDisabled());
        assertTrue(tab.banner().isVisible());
        assertEquals("A gate refused", tab.banner().title());
    }

    @Test
    void aRowThatIsNoRequestIsRefusedBeforeAnyPreview() {
        interact(() -> tab.request("a", "soon"));
        interact(() -> tab.previewButton().fire());
        settle();

        assertEquals(List.of(), backend.previewed);
        assertEquals("Not a request", tab.banner().title());
    }
}
