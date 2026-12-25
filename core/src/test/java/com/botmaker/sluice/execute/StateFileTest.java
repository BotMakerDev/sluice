// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Version;
import com.botmaker.sluice.execute.ReleaseState.Entry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StateFileTest {

    @TempDir
    Path tmp;

    private static ReleaseState at(Stage stage) {
        return new ReleaseState(ReleaseState.Status.RUNNING,
                List.of(new Entry("a", new Version(1, 0, 1), stage, "")));
    }

    /** The file already there is never written into, so a kill leaves it whole: a second name still reads it. */
    @Test
    void aStateIsReplacedWhole() throws Exception {
        Path file = tmp.resolve("releases/2026-12-25-1000.json");
        StateFile.write(file, at(Stage.TAGGED));
        Path before = Files.createLink(tmp.resolve("before.json"), file);

        StateFile.write(file, at(Stage.PUSHED));

        assertEquals(Stage.TAGGED, StateFile.read(before).modules().getFirst().stage());
        assertEquals(Stage.PUSHED, StateFile.read(file).modules().getFirst().stage());
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList(), "nothing is left beside it");
        }
    }
}
