// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui.widgets;

import com.botmaker.sluice.desktop.model.Links;
import com.botmaker.sluice.desktop.model.ReleaseProgress;
import com.botmaker.sluice.desktop.model.ReleaseProgress.Lane;
import com.botmaker.sluice.desktop.model.ReleaseProgress.NodeState;
import com.botmaker.sluice.desktop.model.ReleaseProgress.Step;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * One module of a release: its name, its tag's pages, a stepper of its five steps and its time; under it, when a
 * step failed, what stopped it. A running step's ring pulses while the board is on screen.
 */
public final class ModuleLane extends VBox {

    private final Consumer<String> open;

    private final Label module = new Label();
    private final Hyperlink chip = new Hyperlink();
    private final Hyperlink treeChip = new Hyperlink("Tree ↗");
    private final Label stage = new Label();
    private final Label elapsed = new Label();
    private final Map<Step, StackPane> nodes = new EnumMap<>(Step.class);
    private final Map<Step, Label> marks = new EnumMap<>(Step.class);
    private final Map<Step, Region> rings = new EnumMap<>(Step.class);
    private final Map<Step, Region> connectors = new EnumMap<>(Step.class);

    private final VBox details = new VBox(6);
    private final TextArea errorText = new TextArea();

    private final Timeline pulse = new Timeline();
    private boolean animated = true;
    private Lane lane;
    private Optional<Links> links = Optional.empty();
    private Set<Step> pulsed = EnumSet.noneOf(Step.class);

    public ModuleLane(Consumer<String> open) {
        super(6);
        this.open = open;
        getStyleClass().add("module-lane");

        module.getStyleClass().add("lane-module");
        module.setMinWidth(190);
        chip.getStyleClass().add("tag-chip");
        chip.setOnAction(e -> links.ifPresent(l -> open.accept(l.release(lane.tag()))));
        treeChip.getStyleClass().add("tag-chip");
        treeChip.setOnAction(e -> links.ifPresent(l -> open.accept(l.tree(lane.tag()))));
        stage.getStyleClass().add("lane-stage");
        elapsed.getStyleClass().add("lane-elapsed");

        HBox stepper = new HBox(6);
        stepper.setAlignment(Pos.CENTER_LEFT);
        stepper.getStyleClass().add("stepper");
        Step[] steps = Step.values();
        for (int i = 0; i < steps.length; i++) {
            Step step = steps[i];
            Region ring = new Region();
            ring.getStyleClass().add("step-ring");
            ring.setMouseTransparent(true);
            ring.setManaged(false);
            ring.resizeRelocate(0, 0, 18, 18);
            Label mark = new Label();
            mark.getStyleClass().add("step-mark");
            StackPane node = new StackPane(ring, mark);
            node.getStyleClass().add("step-node");
            node.setMinSize(18, 18);
            node.setMaxSize(18, 18);
            Label name = new Label(step.label());
            name.getStyleClass().add("step-label");
            nodes.put(step, node);
            marks.put(step, mark);
            rings.put(step, ring);
            stepper.getChildren().addAll(name, node);
            if (i + 1 < steps.length) {
                Region connector = new Region();
                connector.getStyleClass().add("step-connector");
                connector.setMinSize(22, 2);
                connector.setMaxSize(22, 2);
                connectors.put(step, connector);
                stepper.getChildren().add(connector);
            }
        }

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(10, module, chip, treeChip, stepper, spacer, stage, elapsed);
        header.setAlignment(Pos.CENTER_LEFT);

        errorText.setEditable(false);
        errorText.setWrapText(true);
        errorText.setPrefRowCount(4);
        errorText.getStyleClass().addAll("error-text", "lane-error");
        CopyButton copy = new CopyButton("Copy error", () -> lane == null ? ""
                : lane.module() + " " + lane.tag() + " — " + lane.stage().label() + "\n\n" + errorText.getText());
        details.getChildren().addAll(errorText, new HBox(8, copy));
        details.getStyleClass().add("lane-details");
        showDetails(false);

        getChildren().addAll(header, details);
        pulse.setCycleCount(Animation.INDEFINITE);
    }

    public void show(Lane lane, Optional<Links> links) {
        elapsed.setText(lane.elapsed().map(ReleaseProgress::clock).orElse(""));
        // Redrawn each tick: only the clock moves unless its stage, steps, errors or links did.
        boolean same = this.lane != null && links.equals(this.links) && this.lane.tag().equals(lane.tag())
                && this.lane.stage() == lane.stage() && this.lane.steps().equals(lane.steps())
                && this.lane.errors().equals(lane.errors());
        this.lane = lane;
        if (same) {
            return;
        }
        this.links = links;
        module.setText(lane.module());
        chip.setText(lane.tag());
        chip.setDisable(links.isEmpty() || !lane.tagged());
        showChip(treeChip, links.isPresent() && lane.tagged());
        stage.setText(lane.stage().label());

        for (Step step : Step.values()) {
            NodeState state = lane.state(step);
            StackPane node = nodes.get(step);
            for (NodeState any : NodeState.values()) {
                node.getStyleClass().remove(any.styleClass());
            }
            node.getStyleClass().add(state.styleClass());
            marks.get(step).setText(switch (state) {
                case OK -> "✓";
                case FAILED -> "✕";
                case SKIPPED -> "–";
                case PENDING, RUNNING -> "";
            });
            Region connector = connectors.get(step);
            if (connector != null) {
                connector.getStyleClass().remove("step-connector--filled");
                if (state.settled()) {
                    connector.getStyleClass().add("step-connector--filled");
                }
            }
        }

        getStyleClass().remove("module-lane--failed");
        if (lane.failed()) {
            getStyleClass().add("module-lane--failed");
        }
        errorText.setText(lane.errors().isEmpty() ? "Stopped here; the run said no more about why."
                : String.join("\n\n", lane.errors()));
        showDetails(lane.failed());
        // Redrawn every second: the pulse restarts only when another step starts running, else it never ends.
        Set<Step> running = EnumSet.noneOf(Step.class);
        lane.steps().forEach((step, state) -> {
            if (state == NodeState.RUNNING) {
                running.add(step);
            }
        });
        if (!running.equals(pulsed)) {
            pulsed = running;
            restartPulse();
        }
    }

    public void setAnimated(boolean animated) {
        this.animated = animated;
        restartPulse();
    }

    boolean pulsing() {
        return pulse.getStatus() == Animation.Status.RUNNING;
    }

    StackPane node(Step step) {
        return nodes.get(step);
    }

    VBox details() {
        return details;
    }

    TextArea errorText() {
        return errorText;
    }

    private static void showChip(Hyperlink chip, boolean show) {
        chip.setVisible(show);
        chip.setManaged(show);
    }

    private void showDetails(boolean show) {
        details.setVisible(show);
        details.setManaged(show);
    }

    private void restartPulse() {
        pulse.stop();
        pulse.getKeyFrames().clear();
        for (Region ring : rings.values()) {
            ring.setScaleX(1);
            ring.setScaleY(1);
            ring.setOpacity(1);
        }
        if (!animated || lane == null) {
            return;
        }
        for (Step step : Step.values()) {
            if (lane.state(step) == NodeState.RUNNING) {
                Region ring = rings.get(step);
                pulse.getKeyFrames().addAll(
                        new KeyFrame(Duration.ZERO,
                                new KeyValue(ring.scaleXProperty(), 1),
                                new KeyValue(ring.scaleYProperty(), 1),
                                new KeyValue(ring.opacityProperty(), 0.9)),
                        new KeyFrame(Duration.millis(1100),
                                new KeyValue(ring.scaleXProperty(), 1.7),
                                new KeyValue(ring.scaleYProperty(), 1.7),
                                new KeyValue(ring.opacityProperty(), 0)));
            }
        }
        if (!pulse.getKeyFrames().isEmpty()) {
            pulse.play();
        }
    }
}
