// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import com.botmaker.sluice.decide.Decision;
import com.botmaker.sluice.decide.Plan;
import com.botmaker.sluice.execute.Event;
import com.botmaker.sluice.execute.Release;
import com.botmaker.sluice.gate.GateVerdict;

import java.util.ArrayList;
import java.util.List;

/**
 * A run's events as the command prints them, line for line, so the window's output and a terminal's read the
 * same and one can be checked against the other.
 */
final class ConsoleText {

    private ConsoleText() {
    }

    static List<String> event(Event event) {
        return switch (event) {
            case Event.Decided decided -> decided(decided.plan());
            case Event.Verdict verdict -> verdict(verdict.verdict());
            case Event.Reached reached -> List.of(reached.module() + ": " + reached.stage().label());
            case Event.Stopped stopped -> List.of(stopped.text());
            case Event.Line line -> List.of(line.text());
        };
    }

    /** A preview as the command's preview prints it: the plan, then each gate. */
    static List<String> preview(Release.Preview preview) {
        List<String> lines = new ArrayList<>(decided(preview.plan()));
        preview.verdicts().forEach(verdict -> lines.addAll(verdict(verdict)));
        return lines;
    }

    static String ended(Release.Status status) {
        return switch (status) {
            case DONE -> "done";
            case PREVIEWED -> "previewed: nothing was written";
            case REFUSED -> "refused: nothing was tagged";
            case STOPPED -> "stopped partway: Resume goes on from here";
        };
    }

    static List<String> decided(Plan plan) {
        List<String> lines = new ArrayList<>(List.of("decided:"));
        for (Decision decision : plan.decisions()) {
            String why = decision.unasked() ? "  (" + decision.reason() + ")" : "";
            if (decision.releasing()) {
                lines.add("  " + decision.module() + " " + decision.base() + " -> " + decision.release().get() + why);
            } else if (decision.unasked()) {
                lines.add("  " + decision.module() + " " + decision.base() + ", not released" + why);
            }
        }
        return lines;
    }

    static List<String> verdict(GateVerdict verdict) {
        List<String> lines = new ArrayList<>(List.of("[" + verdict.status() + "] " + verdict.gate() + ": "
                + verdict.line()));
        verdict.repair().forEach(line -> lines.add("    " + line));
        return lines;
    }
}
