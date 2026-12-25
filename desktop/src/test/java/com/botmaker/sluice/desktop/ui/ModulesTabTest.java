// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import com.botmaker.sluice.desktop.Fixtures;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.scene.control.TableView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModulesTabTest extends FxHeadless {

    @TempDir
    Path tmp;

    /** A list that notes each thread other than JavaFX's that reads it. */
    private static final class Watched<T> extends ArrayList<T> {
        private final List<String> readers = new CopyOnWriteArrayList<>();

        Watched(Collection<T> items) {
            super(items);
        }

        @Override
        public T get(int index) {
            if (!Platform.isFxApplicationThread()) {
                readers.add(Thread.currentThread().toString());
            }
            return super.get(index);
        }
    }

    @Test
    void theTablesRowsAreReadOnTheFxThreadOnly() {
        List<Watched<Object>> rows = new ArrayList<>();
        interact(() -> {
            ModulesTab tab = new ModulesTab(Fixtures.open(Fixtures.pinned(tmp)), url -> {
            });
            show(tab);
            @SuppressWarnings("unchecked")
            TableView<Object> table = lookup(".table-view").queryAs(TableView.class);
            rows.add(new Watched<>(table.getItems()));
            table.setItems(FXCollections.observableList(rows.getFirst()));
        });
        waitFor(() -> !lookup("Refresh").queryButton().isDisabled());

        assertEquals(List.of(), rows.getFirst().readers);
    }
}
