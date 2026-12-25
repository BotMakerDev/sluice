// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import com.botmaker.sluice.desktop.Fixtures;
import com.botmaker.sluice.testing.FixtureUmbrella;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.ButtonType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangelogTabTest extends FxHeadless {

    private static final String TEXT = "# Changelog\n\n## [Unreleased]\n\n- A new thing.\n";
    private static final String EDIT = TEXT + "- Another.\n";
    private static final String OUTSIDE = TEXT.replace("[Unreleased]", "[1.0.1]");

    @TempDir
    Path tmp;

    private FixtureUmbrella fixture;
    private ChangelogTab tab;
    private final BooleanProperty releasing = new SimpleBooleanProperty();

    private void open(String text) {
        fixture = Fixtures.pinned(tmp).commit("a", "CHANGELOG.md", text);
        interact(() -> {
            tab = new ChangelogTab(Fixtures.open(fixture));
            tab.setBlocked(releasing);
            show(tab);
        });
        waitFor(() -> tab.status().contains("modules have"));
    }

    private void type(String text) {
        interact(() -> tab.editor().setText(text));
    }

    private Path changelog() {
        return fixture.dir("a").resolve("CHANGELOG.md");
    }

    private AtomicReference<Boolean> askWhetherTheEditMayGo() {
        AtomicReference<Boolean> may = new AtomicReference<>();
        later(() -> may.set(tab.mayDiscard()));
        return may;
    }

    @Test
    void anEditMayGoOnlyIfTheUserSaysSo() {
        open(TEXT);
        type(EDIT);

        AtomicReference<Boolean> refused = askWhetherTheEditMayGo();
        answer(ButtonType.CANCEL);
        waitFor(() -> refused.get() != null);
        AtomicReference<Boolean> accepted = askWhetherTheEditMayGo();
        answer(ButtonType.OK);
        waitFor(() -> accepted.get() != null);

        assertFalse(refused.get());
        assertTrue(accepted.get());
        assertEquals(EDIT, tab.editor().getText());
    }

    @Test
    void aFileOnlyOpenedIsNoEditWhateverItsLineEnds() {
        open(TEXT.replace("\n", "\r\n"));

        AtomicReference<Boolean> may = askWhetherTheEditMayGo();
        waitFor(() -> may.get() != null);

        assertTrue(may.get());
        assertTrue(tab.saveButton().isDisabled());
    }

    @Test
    void aSaveKeepsTheFilesLineEnds() throws IOException {
        open(TEXT.replace("\n", "\r\n"));
        type(EDIT);

        interact(() -> tab.saveButton().fire());
        waitFor(() -> tab.status().startsWith("Saved"));

        assertEquals(EDIT.replace("\n", "\r\n"), Files.readString(changelog()));
        assertTrue(tab.saveButton().isDisabled());
    }

    @Test
    void aFileChangedOnDiskIsNotOverwrittenAndReloadReadsItAgain() throws IOException {
        open(TEXT);
        type(EDIT);
        Files.writeString(changelog(), OUTSIDE);

        interact(() -> tab.commitButton().fire());
        waitFor(() -> tab.status().contains("changed on disk"));

        assertEquals(OUTSIDE, Files.readString(changelog()));
        assertEquals(EDIT, tab.editor().getText());

        later(() -> tab.reloadButton().fire());
        answer(ButtonType.CANCEL);
        assertEquals(EDIT, tab.editor().getText());
        later(() -> tab.reloadButton().fire());
        answer(ButtonType.OK);
        waitFor(() -> tab.editor().getText().equals(OUTSIDE));
    }

    @Test
    void aSaveWhoseCommitFailedIsSavedAndCanBeCommittedAgain() throws IOException {
        open(TEXT);
        type(EDIT);
        Path lock = fixture.dir("a").resolve(FixtureUmbrella.git(fixture.dir("a"), "rev-parse", "--git-path",
                "index.lock").out().strip());
        Files.createFile(lock);

        interact(() -> tab.commitButton().fire());
        waitFor(() -> tab.status().contains("not committed"));
        assertEquals(EDIT, Files.readString(changelog()));
        assertTrue(tab.saveButton().isDisabled());

        Files.delete(lock);
        interact(() -> tab.commitButton().fire());
        waitFor(() -> tab.status().startsWith("Saved and committed"));
    }

    @Test
    void reloadReadsTheConfigAgainAndKeepsAnEdit() {
        open(TEXT);
        interact(() -> tab.select("b"));
        assertTrue(tab.heading().contains("newest v0.1.0"), tab.heading());

        Fixtures.config(fixture, "changelog: true\ntag: \"r{version}\"\n");
        interact(() -> tab.reload());
        waitFor(() -> tab.heading().contains("never tagged"));
        assertTrue(tab.heading().startsWith("b "), tab.heading());

        type(EDIT);
        Fixtures.config(fixture, "changelog: true\n");
        interact(() -> tab.reload());
        waitFor(() -> !tab.reloadButton().isDisabled());
        assertEquals(EDIT, tab.editor().getText());
        assertTrue(tab.heading().contains("newest v0.1.0"), tab.heading());
    }

    @Test
    void theListFollowsTheEditorWhenAReloadEndsWhileTheEditIsAskedAbout() {
        open(TEXT);
        for (ButtonType button : new ButtonType[] {ButtonType.CANCEL, ButtonType.OK}) {
            type(EDIT);
            later(() -> tab.select("b"));
            waitFor(() -> lookup(".dialog-pane").tryQuery().isPresent());
            interact(() -> tab.reload());
            waitFor(() -> !tab.reloadButton().isDisabled());
            answer(button);

            String shown = button == ButtonType.OK ? "b" : "a";
            waitFor(() -> tab.selected().equals(shown));
            assertTrue(tab.heading().startsWith(shown + " "), tab.heading());
        }
    }

    @Test
    void nothingIsSavedWhileTheFilesAreReadAgain() {
        open(TEXT);

        interact(() -> {
            tab.reload();
            tab.editor().setText(EDIT);
            assertTrue(tab.saveButton().isDisabled());
            assertTrue(tab.commitButton().isDisabled());
        });

        waitFor(() -> !tab.saveButton().isDisabled());
        assertEquals(EDIT, tab.editor().getText());
    }

    @Test
    void nothingIsSavedOrCommittedWhileAReleaseRuns() {
        open(TEXT);
        type(EDIT);
        assertFalse(tab.saveButton().isDisabled());

        interact(() -> releasing.set(true));
        assertTrue(tab.saveButton().isDisabled());
        assertTrue(tab.commitButton().isDisabled());
        type(EDIT + "- More.\n");
        assertTrue(tab.saveButton().isDisabled());

        interact(() -> releasing.set(false));
        assertFalse(tab.saveButton().isDisabled());
        assertFalse(tab.commitButton().isDisabled());
    }
}
