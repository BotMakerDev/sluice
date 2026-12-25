// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import com.botmaker.sluice.decide.Decider;
import com.botmaker.sluice.decide.Dependents;
import com.botmaker.sluice.decide.Requests;
import com.botmaker.sluice.desktop.Fixtures;
import com.botmaker.sluice.desktop.model.Umbrella;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsoleTextTest {

    @TempDir
    Path tmp;

    /** {@code b} depends on {@code a}, which alone is asked for. */
    private List<String> decided(Dependents dependents) {
        Umbrella umbrella = Fixtures.open(Fixtures.pinned(tmp));
        return ConsoleText.decided(Decider.decide(umbrella.graph(), umbrella.config(),
                Requests.parse(List.of("a=1.0.1"), Optional.empty()), dependents));
    }

    @Test
    void aDependentTheRunAddsSaysWhy() {
        List<String> lines = decided(Dependents.ADD);

        assertEquals("  a 1.0.0 -> 1.0.1", lines.get(1));
        assertTrue(lines.get(2).startsWith("  b 0.1.0 -> 0.1.1  (added, owed a release: "), lines.toString());
    }

    @Test
    void aDependentTheRunLeavesIsSaid() {
        List<String> lines = decided(Dependents.LEAVE);

        assertTrue(lines.get(2).startsWith("  b 0.1.0, not released  (left, owed a release: "), lines.toString());
    }
}
