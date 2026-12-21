// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.cli;

import com.botmaker.sluice.decide.Decider;
import com.botmaker.sluice.decide.Decision;
import com.botmaker.sluice.decide.Plan;
import com.botmaker.sluice.execute.Event;
import com.botmaker.sluice.execute.Release.Outcome;
import com.botmaker.sluice.execute.ReleaseState;
import com.botmaker.sluice.gate.GateVerdict;
import com.botmaker.sluice.gate.GateVerdict.Status;
import com.botmaker.sluice.model.Edge;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * A release's events as terminal lines. Gate verdicts are held until the gates are done, then said refusals first,
 * then forced, then skipped, and the passes as one count by gate; verbose says each as it comes.
 */
final class Console implements Consumer<Event> {

    /** The order held verdicts are said in; passes are counted, not listed. */
    private static final List<Status> SAID = List.of(Status.REFUSED, Status.FORCED, Status.SKIPPED);

    private final PrintWriter out;
    private final boolean why;
    private final boolean verbose;
    private final List<GateVerdict> held = new ArrayList<>();

    /** @param why also say why each module is released or left, and which dependents a release owes */
    Console(PrintWriter out, boolean why) {
        this(out, why, false);
    }

    /** @param verbose say every verdict, passes included, in the order the gates give them */
    Console(PrintWriter out, boolean why, boolean verbose) {
        this.out = out;
        this.why = why;
        this.verbose = verbose;
    }

    @Override
    public void accept(Event event) {
        if (!(event instanceof Event.Verdict)) {
            sayHeld();
        }
        switch (event) {
            case Event.Decided decided -> decided(decided.plan());
            case Event.Verdict verdict when verbose -> verdict(verdict.verdict());
            case Event.Verdict verdict -> held.add(verdict.verdict());
            case Event.Reached reached -> out.println(reached.module() + ": " + words(reached.stage().name()));
            case Event.Line line -> out.println(line.text());
        }
        out.flush();
    }

    /** The verdicts held since the last other event: refusals first, the passes as one line. */
    private void sayHeld() {
        if (held.isEmpty()) {
            return;
        }
        for (Status status : SAID) {
            held.stream().filter(v -> v.status() == status).forEach(this::verdict);
        }
        Map<String, Long> passed = held.stream().filter(v -> v.status() == Status.OK)
                .collect(Collectors.groupingBy(GateVerdict::gate, LinkedHashMap::new, Collectors.counting()));
        if (!passed.isEmpty()) {
            out.println("[OK] " + passed.values().stream().mapToLong(Long::longValue).sum() + " checks passed: "
                    + passed.entrySet().stream().map(e -> e.getKey() + (e.getValue() > 1 ? " x" + e.getValue() : ""))
                    .collect(Collectors.joining(", ")) + " (--verbose says each)");
        }
        held.clear();
    }

    private void decided(Plan plan) {
        out.println("decided:");
        for (Decision decision : plan.decisions()) {
            // A module nobody named, added or left because a release owes it, is always said with its reason.
            boolean owed = decision.reason().startsWith(Decider.ADDED) || decision.reason().startsWith(Decider.LEFT);
            if (decision.releasing()) {
                out.println("  " + decision.module() + " " + decision.base() + " -> " + decision.release().get()
                        + (why || owed ? "  (" + decision.reason() + ")" : ""));
            } else if (why || owed) {
                out.println("  " + decision.module() + " " + decision.base() + ", not released  ("
                        + decision.reason() + ")");
            }
        }
        if (why) {
            for (Edge edge : plan.owedUnrequested()) {
                out.println("  owed, not requested: " + edge);
            }
        }
    }

    private void verdict(GateVerdict verdict) {
        out.println("[" + verdict.status() + "] " + verdict.gate() + ": " + verdict.line());
        verdict.repair().forEach(line -> out.println("    " + line));
    }

    /** The run's last lines: how it ended and where its files are. */
    void ended(Outcome outcome) {
        sayHeld();
        out.println(switch (outcome.status()) {
            case DONE -> "done";
            case PREVIEWED -> "previewed: nothing was written; sluice release, with the same flags, releases it";
            case REFUSED -> "refused: nothing was tagged";
            case STOPPED -> "stopped partway: sluice resume goes on from here";
        });
        outcome.log().ifPresent(log -> out.println("log: " + log));
        outcome.state().ifPresent(state -> out.println("state: " + state));
        out.flush();
    }

    /** A state file, one line per module. */
    void state(ReleaseState state) {
        out.println("status: " + words(state.status().name()));
        for (ReleaseState.Entry entry : state.modules()) {
            out.println("  " + entry.module() + " " + entry.version() + ": " + words(entry.stage().name())
                    + (entry.detail().isEmpty() ? "" : " (" + entry.detail() + ")"));
        }
        out.flush();
    }

    /** {@code RELEASE_COMMITTED} as {@code release committed}. */
    private static String words(String constant) {
        return constant.toLowerCase().replace('_', ' ');
    }
}
