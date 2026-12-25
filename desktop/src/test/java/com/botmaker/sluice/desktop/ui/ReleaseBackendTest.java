// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.execute.ReleaseState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseBackendTest {

    private static final String STATE = """
            {"status": "%s", "modules": [{"module": "a", "version": "1.0.1", "stage": "DECIDED", "detail": ""}]}
            """;

    @TempDir
    Path umbrella;

    private void state(String text) throws IOException {
        Files.writeString(Files.createDirectories(umbrella.resolve("releases")).resolve("2026-12-25-1000.json"), text);
    }

    @Test
    void noRunLeavesNothingToResume() {
        assertEquals(Optional.empty(), ReleaseBackend.REAL.resumable(umbrella));
    }

    @Test
    void onlyARunThatDidNotFinishResumes() throws IOException {
        state(STATE.formatted("STOPPED"));
        assertEquals(ReleaseState.Status.STOPPED, ReleaseBackend.REAL.resumable(umbrella).orElseThrow().status());

        state(STATE.formatted("DONE"));
        assertEquals(Optional.empty(), ReleaseBackend.REAL.resumable(umbrella));
    }

    @Test
    void aStateThatDoesNotReadIsSaid() throws IOException {
        state("{\"status\": \"STOP");

        Refusal refusal = assertThrows(Refusal.class, () -> ReleaseBackend.REAL.resumable(umbrella));
        assertTrue(refusal.getMessage().contains("2026-12-25-1000.json"), refusal.getMessage());
    }
}
