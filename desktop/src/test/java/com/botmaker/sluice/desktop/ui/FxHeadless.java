// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.testfx.framework.junit5.ApplicationTest;
import org.testfx.util.WaitForAsyncUtils;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * The base of every test here that draws: TestFX over Monocle's Headless platform, so no display is needed. The
 * properties are set by Surefire; the static block repeats them for a run from an IDE. {@link #show} puts a node
 * in a scene carrying the real stylesheet and a theme class.
 */
public abstract class FxHeadless extends ApplicationTest {

    static {
        System.setProperty("testfx.robot", "glass");
        System.setProperty("testfx.headless", "true");
        System.setProperty("glass.platform", "Monocle");
        System.setProperty("monocle.platform", "Headless");
        System.setProperty("prism.order", "sw");
        System.setProperty("prism.text", "t2k");
        System.setProperty("java.awt.headless", "true");
    }

    protected Stage stage;

    @Override
    public void start(Stage stage) {
        this.stage = stage;
    }

    /** Shows {@code root} in a themed 1100×720 scene. Call from the FX thread, as {@code interact} does. */
    protected void show(Parent root) {
        Scene scene = new Scene(root, 1100, 720);
        scene.getStylesheets().add(Themed.STYLESHEET);
        root.getStyleClass().addAll("app-root", "theme-dark");
        stage.setScene(scene);
        stage.show();
    }

    /** Runs {@code action} on the FX thread without waiting for it: one that asks returns once {@link #answer} did. */
    protected static void later(Runnable action) {
        Platform.runLater(action);
    }

    /** Presses {@code button} in the dialog on screen, once there is one, and waits for it to close. */
    protected void answer(ButtonType button) {
        AtomicReference<DialogPane> asked = new AtomicReference<>();
        waitFor(() -> {
            interact(() -> asked.set(Window.getWindows().stream().filter(Window::isShowing).map(Window::getScene)
                    .filter(Objects::nonNull).map(Scene::getRoot).filter(DialogPane.class::isInstance)
                    .map(DialogPane.class::cast).findFirst().orElse(null)));
            return asked.get() != null;
        });
        Window dialog = asked.get().getScene().getWindow();
        interact(() -> ((Button) asked.get().lookupButton(button)).fire());
        waitFor(() -> !dialog.isShowing());
    }

    protected static void waitFor(BooleanSupplier condition) {
        try {
            WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, condition::getAsBoolean);
        } catch (TimeoutException e) {
            throw new AssertionError("timed out", e);
        }
        WaitForAsyncUtils.waitForFxEvents();
    }
}
