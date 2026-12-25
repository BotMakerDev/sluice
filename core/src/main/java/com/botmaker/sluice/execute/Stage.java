// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

/** How far one module's release has gone, in order. The state file records it after every step. */
public enum Stage {
    /** Decided; nothing done yet. */
    DECIDED("waiting"),
    /** Its files being changed for the release commit, which is not made: its tree may hold them uncommitted. */
    COMMITTING("committing"),
    /** Its release version, pins and changelog committed. */
    RELEASE_COMMITTED("committed"),
    /** Its release commit tagged, locally. */
    TAGGED("tagged"),
    /** Its branch and tag pushed. */
    PUSHED("pushed"),
    /** Its publish target serves it, or nothing in the run waits for it. */
    PUBLISHED("published"),
    /** Its files being changed for its next snapshot's commit, which is not made: as {@link #COMMITTING}. */
    SNAPSHOT_COMMITTING("committing its next snapshot"),
    /** Back on its next snapshot, its dependents' pins moved, pushed: done. */
    SNAPSHOT("done"),
    /** Its target failed to build the tag: final, so its next patch repairs it. */
    FAILED("failed");

    private final String label;

    Stage(String label) {
        this.label = label;
    }

    /** The stage in a person's words, the same in a terminal and in the window. */
    public String label() {
        return label;
    }
}
