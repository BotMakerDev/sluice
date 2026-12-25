// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import com.botmaker.sluice.Version;
import com.botmaker.sluice.desktop.model.Io;
import com.botmaker.sluice.desktop.model.Links;
import com.botmaker.sluice.desktop.model.Umbrella;
import com.botmaker.sluice.github.GitHub;
import com.botmaker.sluice.model.Module;
import com.botmaker.sluice.spi.PublishTarget;
import com.botmaker.sluice.status.ModuleStatus;
import com.botmaker.sluice.status.ModuleStatus.PinState;
import com.botmaker.sluice.target.Targets;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Every module of the umbrella and where it stands: its version on the branch, its newest tag, CI, whether its
 * publish target serves that tag, and whether its pins name its upstreams' versions. Each cell fills when its
 * answer comes; nothing here changes anything.
 */
public final class ModulesTab extends BorderPane {

    /** What a cell's text says of the state, for its colour. */
    enum Tone {
        OK("cell--ok"), BROKEN("cell--broken"), PENDING("cell--pending"), DIM("cell--dim");

        private final String styleClass;

        Tone(String styleClass) {
            this.styleClass = styleClass;
        }

        String styleClass() {
            return styleClass;
        }
    }

    /** A cell's words and colour. */
    record Cell(String text, Tone tone, String detail) {
        static final Cell ASKING = new Cell("…", Tone.DIM, "");
    }

    static final class Row {
        final Module module;
        /** Read off the FX thread with the other cells: none until then. */
        Optional<Links> links = Optional.empty();
        final StringProperty onMain = new SimpleStringProperty("");
        Cell tag = Cell.ASKING;
        Cell ci = Cell.ASKING;
        Cell build = Cell.ASKING;
        Cell pins = Cell.ASKING;

        Row(Module module) {
            this.module = module;
            onMain.set(module.version().orElse("—"));
        }
    }

    private Umbrella umbrella;
    private BooleanSupplier blocked = () -> false;
    private final Consumer<String> open;
    private final TableView<Row> table = new TableView<>();
    private final TableColumn<Row, String> onMain = new TableColumn<>();
    private final Label status = new Label();
    private final Button refresh = new Button("Refresh");
    /** Which reading of the umbrella is the newest: an earlier one's answer is ignored. */
    private long refreshes;

    public ModulesTab(Umbrella umbrella, Consumer<String> open) {
        this.umbrella = umbrella;
        this.open = open;
        getStyleClass().add("modules-tab");

        TableColumn<Row, String> name = new TableColumn<>("Module");
        name.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().module.name()));
        name.setPrefWidth(220);
        TableColumn<Row, String> kind = new TableColumn<>("Kind");
        kind.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().module.kind().id()));
        onMain.setText(onBranch(umbrella));
        onMain.setCellValueFactory(c -> c.getValue().onMain);
        onMain.setPrefWidth(130);
        table.getColumns().setAll(List.of(name, kind, onMain,
                stateColumn("Newest tag", row -> row.tag, 120),
                stateColumn("CI", row -> row.ci, 110),
                stateColumn("Target build", row -> row.build, 140),
                stateColumn("Pins", row -> row.pins, 110),
                linksColumn()));
        table.setPlaceholder(new Label("No module in sluice.yml's umbrella."));
        umbrella.modules().forEach(module -> table.getItems().add(new Row(module)));

        refresh.setOnAction(e -> refresh());
        status.getStyleClass().add("status-line");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bar = new HBox(8, refresh, spacer, status);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(8, 10, 8, 10));
        setTop(bar);
        setCenter(table);
        refresh();
    }

    /** Reads the umbrella again, its versions and pins as they are now, then asks every cell again. */
    public void refresh() {
        if (blocked.getAsBoolean()) {
            // The run moves what this reads; its end refreshes the tab.
            status.setText("A release is running: the modules are read again when it ends.");
            return;
        }
        refresh.setDisable(true);
        status.setText("Reading the umbrella…");
        Path root = umbrella.root();
        long current = ++refreshes;
        Io.async(() -> Umbrella.open(root)).whenComplete((reread, unreadable) -> Platform.runLater(() -> {
            if (current != refreshes) {
                return;
            }
            if (unreadable == null) {
                umbrella = reread;
                onMain.setText(onBranch(reread));
                table.getItems().setAll(reread.modules().stream().map(Row::new).toList());
                ask(reread, List.copyOf(table.getItems()), current);
            } else {
                refresh.setDisable(false);
                status.setText("Could not read the umbrella again: " + Io.message(unreadable));
            }
        }));
    }

    private static String onBranch(Umbrella umbrella) {
        return "On " + umbrella.config().branch();
    }

    /**
     * Fills each of {@code rows}, whose cells are asking already. Called on the FX thread with what it reads off it:
     * the table and the umbrella may be another refresh's by then.
     */
    private void ask(Umbrella umbrella, List<Row> rows, long current) {
        status.setText("Asking each module's remote, CI and target…");
        Function<Module, PublishTarget> targets = Targets.of(umbrella.config());
        Io.async(GitHub::fromEnvironment).whenComplete((github, error) -> {
            Optional<GitHub> gh = error == null ? github : Optional.empty();
            List<CompletableFuture<Void>> asked = rows.stream().map(row -> Io.run(() -> {
                Optional<Links> links = Links.of(row.module);
                Cell pins = pins(umbrella, row.module);
                post(() -> {
                    row.links = links;
                    row.pins = pins;
                });
                Cell ci = ci(ModuleStatus.ci(row.module, umbrella.config(), gh));
                post(() -> row.ci = ci);
                Optional<Version> tag = ModuleStatus.latestTag(row.module, umbrella.config());
                Cell tagCell = tag.map(v -> new Cell(v.tag(umbrella.config().tagPattern()), Tone.OK, ""))
                        .orElse(new Cell("never tagged", Tone.DIM, ""));
                Cell build = tag.map(v -> build(ModuleStatus.build(row.module, v, umbrella.config(),
                                targets.apply(row.module))))
                        .orElse(new Cell("—", Tone.DIM, ""));
                post(() -> {
                    row.tag = tagCell;
                    row.build = build;
                });
            }).exceptionally(failure -> {
                Cell broken = new Cell("failed", Tone.BROKEN, Io.message(failure));
                post(() -> {
                    if (row.tag == Cell.ASKING) {
                        row.tag = broken;
                    }
                    if (row.ci == Cell.ASKING) {
                        row.ci = broken;
                    }
                    if (row.build == Cell.ASKING) {
                        row.build = broken;
                    }
                    if (row.pins == Cell.ASKING) {
                        row.pins = broken;
                    }
                });
                return null;
            })).toList();
            CompletableFuture.allOf(asked.toArray(CompletableFuture[]::new))
                    .whenComplete((done, failed) -> Platform.runLater(() -> {
                        if (current != refreshes) {
                            return;
                        }
                        refresh.setDisable(false);
                        status.setText(gh.isEmpty() ? "No GitHub token (GITHUB_TOKEN, or gh auth token): CI is unknown."
                                : "");
                    }));
        });
    }

    /** While this says so, Refresh reads nothing: a release is moving what it would read. */
    public void setBlocked(BooleanSupplier blocked) {
        this.blocked = blocked;
    }

    Row row(String module) {
        return table.getItems().stream().filter(r -> r.module.name().equals(module)).findFirst().orElseThrow();
    }

    private void post(Runnable change) {
        Platform.runLater(() -> {
            change.run();
            table.refresh();
        });
    }

    private static Cell pins(Umbrella umbrella, Module module) {
        List<PinState> pins = ModuleStatus.pins(umbrella.graph(), module);
        if (pins.isEmpty()) {
            return new Cell("—", Tone.DIM, "pins no upstream");
        }
        List<PinState> behind = pins.stream().filter(pin -> !pin.current()).toList();
        if (behind.isEmpty()) {
            return new Cell("current", Tone.OK, pins.size() + " pin(s) at their upstreams' versions");
        }
        return new Cell(behind.size() + " behind", Tone.PENDING, String.join("\n", behind.stream()
                .map(pin -> pin.edge().upstream().name() + ": " + pin.held().orElse("?") + ", its version "
                        + pin.upstreamVersion().orElse("?")).toList()));
    }

    private static Cell ci(ModuleStatus.Ci ci) {
        Tone tone = switch (ci.state()) {
            case GREEN -> Tone.OK;
            case RED -> Tone.BROKEN;
            case UNKNOWN -> Tone.DIM;
        };
        String text = ci.state().name().toLowerCase() + (ci.running() ? " ⟳" : "");
        return new Cell(text, tone, ci.line());
    }

    private static Cell build(ModuleStatus.TargetBuild build) {
        Tone tone = switch (build.state()) {
            case SERVED -> Tone.OK;
            case FAILED -> Tone.BROKEN;
            case NOT_YET -> Tone.PENDING;
            case UNREACHABLE, NOT_PUBLISHED -> Tone.DIM;
        };
        return new Cell(build.state().name().toLowerCase().replace('_', ' '), tone, build.line());
    }

    private static TableColumn<Row, Cell> stateColumn(String title, Function<Row, Cell> cell, double width) {
        TableColumn<Row, Cell> column = new TableColumn<>(title);
        column.setCellValueFactory(c -> new SimpleObjectProperty<>(cell.apply(c.getValue())));
        column.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Cell item, boolean empty) {
                super.updateItem(item, empty);
                for (Tone tone : Tone.values()) {
                    getStyleClass().remove(tone.styleClass());
                }
                if (empty || item == null) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                setText(item.text());
                getStyleClass().add(item.tone().styleClass());
                setTooltip(item.detail().isBlank() ? null : new Tooltip(item.detail()));
            }
        });
        column.setPrefWidth(width);
        return column;
    }

    private TableColumn<Row, Row> linksColumn() {
        TableColumn<Row, Row> column = new TableColumn<>("Links");
        column.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue()));
        column.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Row row, boolean empty) {
                super.updateItem(row, empty);
                if (empty || row == null || row.links.isEmpty()) {
                    setGraphic(null);
                    setText(empty || row == null ? null : "not on GitHub");
                    return;
                }
                HBox box = new HBox(6);
                box.getStyleClass().add("link-bar");
                for (Links.Link link : row.links.get().forModule(umbrella.config().branch())) {
                    Hyperlink button = new Hyperlink(link.label());
                    button.getStyleClass().add("link-button");
                    button.setOnAction(e -> open.accept(link.url()));
                    box.getChildren().add(button);
                }
                setText(null);
                setGraphic(box);
            }
        });
        column.setPrefWidth(200);
        return column;
    }
}
