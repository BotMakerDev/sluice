// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.cli;

import com.botmaker.sluice.execute.Event;
import com.botmaker.sluice.gate.GateVerdict;
import com.botmaker.sluice.gate.GateVerdict.Status;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsoleTest {

    private static final List<GateVerdict> GATES = List.of(
            new GateVerdict("clean", Status.OK, "a clean", ""),
            new GateVerdict("ci", Status.SKIPPED, "b: CI was not checked", ""),
            new GateVerdict("clean", Status.OK, "b clean", ""),
            new GateVerdict("changelog", Status.REFUSED, "c has no notes", "c has no notes\n    write them"),
            new GateVerdict("pins", Status.OK, "c pins at main", ""));

    private static String said(boolean verbose) {
        StringWriter text = new StringWriter();
        Console console = new Console(new PrintWriter(text), false, verbose);
        GATES.forEach(v -> console.accept(new Event.Verdict(v)));
        console.accept(new Event.Line("after the gates"));
        return text.toString().replace(System.lineSeparator(), "\n");
    }

    @Test
    void refusalsThenSkipsThenPassesCounted() {
        assertEquals("""
                [REFUSED] changelog: c has no notes
                        write them
                [SKIPPED] ci: b: CI was not checked
                [OK] 3 checks passed: clean x2, pins (--verbose says each)
                after the gates
                """, said(false));
    }

    @Test
    void verboseSaysEachAsItComes() {
        assertEquals("""
                [OK] clean: a clean
                [SKIPPED] ci: b: CI was not checked
                [OK] clean: b clean
                [REFUSED] changelog: c has no notes
                        write them
                [OK] pins: c pins at main
                after the gates
                """, said(true));
    }
}
