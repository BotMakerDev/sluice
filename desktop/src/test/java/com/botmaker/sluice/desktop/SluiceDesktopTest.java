// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop;

import com.botmaker.sluice.desktop.model.Prefs;
import com.botmaker.sluice.desktop.ui.FxHeadless;
import com.botmaker.sluice.testing.FixtureUmbrella;
import javafx.event.Event;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Labeled;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.stage.WindowEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.api.FxToolkit;

import java.nio.file.Path;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The whole window over an umbrella, with an edit in its Changelog tab that is not saved. */
class SluiceDesktopTest extends FxHeadless {

    private static final String EDIT = "## [Unreleased]\n\n- Not saved.\n";

    @TempDir
    Path tmp;

    private Preferences node;
    private SluiceDesktop window;

    @BeforeEach
    void openWithAnUnsavedEdit() throws Exception {
        node = Preferences.userRoot().node("sluice-desktop-window-test-" + ProcessHandle.current().pid());
        FixtureUmbrella fixture = Fixtures.pinned(tmp).commit("a", "CHANGELOG.md", "# Changelog\n");
        // The umbrella opened last opens with the window.
        Prefs prefs = new Prefs(node);
        prefs.opened(fixture.root());
        window = (SluiceDesktop) FxToolkit.setupApplication(() -> new SluiceDesktop(prefs));
        waitFor(() -> lookup(".tab-bar").tryQuery().isPresent());
        select("Changelog");
        waitFor(() -> lookup("#changelog-editor").tryQueryAs(TextArea.class)
                .filter(editor -> !editor.getText().isEmpty()).isPresent());
        interact(() -> editor().setText(EDIT));
    }

    @AfterEach
    void forget() throws BackingStoreException {
        // The stage is every test's: it keeps nothing of this window.
        interact(() -> stage.setOnCloseRequest(null));
        node.removeNode();
    }

    private void select(String title) {
        interact(() -> {
            TabPane tabs = lookup(".tab-bar").queryAs(TabPane.class);
            tabs.getSelectionModel().select(tabs.getTabs().stream()
                    .filter(tab -> tab.getText().equals(title)).findFirst().orElseThrow());
        });
    }

    private TextArea editor() {
        return lookup("#changelog-editor").queryAs(TextArea.class);
    }

    private void requestClose() {
        later(() -> Event.fireEvent(stage, new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST)));
    }

    @Test
    void closingAsksAboutTheEditAndStaysOpenWhenRefused() {
        requestClose();
        answer(ButtonType.CANCEL);

        assertTrue(stage.isShowing());
        assertEquals(EDIT, editor().getText());
    }

    @Test
    void closingClosesOnceTheEditMayGo() {
        requestClose();
        answer(ButtonType.OK);

        waitFor(() -> !stage.isShowing());
    }

    @Test
    void openingAnotherUmbrellaAsksAboutTheEditAndStaysWhenRefused() {
        later(() -> lookup("Open…").queryButton().fire());
        answer(ButtonType.CANCEL);

        assertEquals(EDIT, editor().getText());
    }

    @Test
    void anEditLetGoForAnotherUmbrellaIsNotAskedAboutAgain() {
        later(() -> lookup("Open…").queryButton().fire());
        answer(ButtonType.OK);
        requestClose();

        waitFor(() -> !stage.isShowing());
    }

    @Test
    void aSavedConfigIsWhatTheOtherTabsShow() {
        interact(() -> editor().setText("# Changelog\n"));
        waitFor(() -> labelled("newest v1.0.0"));

        select("Config");
        interact(() -> lookup(".config-sections").queryListView().getSelectionModel().selectLast());
        interact(() -> lookup("#config-yaml").queryAs(TextArea.class)
                .setText("changelog: true\nbranch: trunk\ntag: \"r{version}\"\n"));
        interact(() -> lookup("#config-save").queryButton().fire());
        answer(ButtonType.CLOSE);

        select("Changelog");
        waitFor(() -> labelled("never tagged"));
        select("Modules");
        waitFor(() -> lookup(".modules-tab .table-view").queryTableView().getColumns().stream()
                .anyMatch(column -> column.getText().equals("On trunk")));
    }

    private boolean labelled(String words) {
        return lookup(".changelog-tab .placeholder-title").queryAllAs(Labeled.class).stream()
                .anyMatch(label -> label.getText().contains(words));
    }

    /** No release runs here, as when it ends while the question is on screen. */
    @Test
    void aReleaseThatEndedDuringTheQuestionLeavesTheWindowToCloseAtOnce() {
        later(() -> window.askToClose());
        answer(ButtonType.OK);
        answer(ButtonType.OK);

        waitFor(() -> !stage.isShowing());
    }

    @Test
    void stoppingTheReleaseToCloseAsksAboutTheEditAndStopsNothingWhenRefused() {
        later(() -> window.askToClose());
        answer(ButtonType.OK);
        answer(ButtonType.CANCEL);

        assertFalse(lookup(".umbrella-bar .status-line").queryAs(Labeled.class).getText().startsWith("Stopping"));
        assertEquals(EDIT, editor().getText());
    }
}
