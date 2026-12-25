// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

/** How far one module's release has gone, in order. The state file records it after every step. */
public enum Stage {
    /** Decided; nothing done yet. */
    DECIDED,
    /** Its files being changed for the release commit, which is not made: its tree may hold them uncommitted. */
    COMMITTING,
    /** Its release version, pins and changelog committed. */
    RELEASE_COMMITTED,
    /** Its release commit tagged, locally. */
    TAGGED,
    /** Its branch and tag pushed. */
    PUSHED,
    /** Its publish target serves it, or nothing in the run waits for it. */
    PUBLISHED,
    /** Its files being changed for its next snapshot's commit, which is not made: as {@link #COMMITTING}. */
    SNAPSHOT_COMMITTING,
    /** Back on its next snapshot, its dependents' pins moved, pushed: done. */
    SNAPSHOT,
    /** Its target failed to build the tag: final, so its next patch repairs it. */
    FAILED
}
