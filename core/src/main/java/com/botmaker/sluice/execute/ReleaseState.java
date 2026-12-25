// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Level;
import com.botmaker.sluice.Version;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
     * @param commit its release commit's hash, once made: what the tag goes on
     * @param files  the files the commit under way has changed or created so far, named from the module's directory:
     *               what a resume takes for the run's own
     * @param replaces the version before this one whose target failed to build it, when this one is released in its
     *               place: its notes are this one's
     */
    public record Entry(String module, Version version, Stage stage, String detail, int steps,
                        Optional<String> commit, Set<String> files, Optional<Version> replaces) {

        public Entry {
            files = Collections.unmodifiableSet(new LinkedHashSet<>(files));
        }

        public Entry(String module, Version version, Stage stage, String detail) {
            this(module, version, stage, detail, 0, Optional.empty(), Set.of(), Optional.empty());
        }

        /**
         * This module as a resume goes on with it: released again at its next patch when its target failed to build
         * its version, since a tag is final, and as it is otherwise.
         */
        public Entry resumed() {
            return stage == Stage.FAILED ? new Entry(module, version.bump(Level.PATCH), Stage.DECIDED, "", 0,
                    Optional.empty(), Set.of(), Optional.of(version)) : this;
        }

        /** Whether the run stopped inside one of this module's commits, so its tree may hold that work uncommitted. */
        boolean halfDone() {
            return stage == Stage.COMMITTING || stage == Stage.SNAPSHOT_COMMITTING;
        }

        /** Whether its release commit is still to be made. */
        boolean uncommitted() {
            return stage.compareTo(Stage.RELEASE_COMMITTED) < 0;
        }

        Entry at(Stage next, String why) {
            return new Entry(module, version, next, why, steps, commit, files, replaces);
        }

        Entry stepsDone(int done) {
            return new Entry(module, version, stage, detail, done, commit, files, replaces);
        }

        Entry released(Optional<String> hash) {
            return new Entry(module, version, stage, detail, steps, hash, files, replaces);
        }

        Entry holding(Set<String> changed) {
            return new Entry(module, version, stage, detail, steps, commit, changed, replaces);
        }
    }

    /** Each module a resume goes on with, where the run left it; {@link Entry#resumed} is what it then cuts. */
    public List<Entry> left() {
        return modules.stream().filter(entry -> entry.stage() != Stage.SNAPSHOT).toList();
    }

    public Optional<Entry> entry(String module) {
        return modules.stream().filter(e -> e.module().equals(module)).findFirst();
    }
}
