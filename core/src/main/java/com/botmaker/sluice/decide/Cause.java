// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.decide;

/** Why a module is in a plan the way it is. {@link Decision#reason} says it in words, which nothing reads back. */
public enum Cause {
    /** The run was asked for it, by name or by {@code --all}. */
    REQUESTED,
    /** A stopped run goes on with it. */
    RESUMED,
    /** Nobody named it: released because a release owes it one, or as a changed upstream of a module named. */
    ADDED,
    /** Nobody named it: owed a release, and left with its branch's pin following ({@link Dependents#LEAVE}). */
    LEFT,
    /** Nobody named it: owed a release, for a gate to refuse. */
    OWED,
    /** Nobody named it, and nothing owes it a release. */
    NOT_REQUESTED
}
