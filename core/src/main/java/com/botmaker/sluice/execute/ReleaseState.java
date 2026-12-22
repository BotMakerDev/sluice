// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Version;

import java.util.List;
import java.util.Optional;

/**
 * What a run has done, as its state file records it.
 *
 * @param modules each module the run releases, in tag order
 */
public record ReleaseState(Status status, List<Entry> modules) {

    public ReleaseState {
        modules = List.copyOf(modules);
    }

    /** Where a run is. */
    public enum Status {
        /** Under way, or killed under way: resumable. */
        RUNNING,
        /** Every module done. */
        DONE,
        /** Stopped partway: resumable. */
        STOPPED
    }

    /**
     * One module.
     *
     * @param module its path in the umbrella
     * @param detail why it stopped there, when it did
     * @param steps  how many of its {@code after-tag} steps are done, so a resume runs none twice
     */
    public record Entry(String module, Version version, Stage stage, String detail, int steps) {

        public Entry(String module, Version version, Stage stage, String detail) {
            this(module, version, stage, detail, 0);
        }

        /** How the detail of a stop begins when somebody's edit caused it, before the run changed any file. */
        static final String EDITED = "edited during the run: ";

        /**
         * Whether the run stopped inside this module's step, so its tree may hold that step half done, uncommitted.
         * An edit of somebody else's found before the step began ({@link #EDITED}) is not the run's own work.
         */
        boolean halfDone() {
            return !detail.isEmpty() && !detail.startsWith(EDITED);
        }

        Entry at(Stage next, String why) {
            return new Entry(module, version, next, why, steps);
        }

        Entry stepsDone(int done) {
            return new Entry(module, version, stage, detail, done);
        }
    }

    public Optional<Entry> entry(String module) {
        return modules.stream().filter(e -> e.module().equals(module)).findFirst();
    }
}
