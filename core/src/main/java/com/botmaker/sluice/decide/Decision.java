// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.decide;

import com.botmaker.sluice.Version;
import com.botmaker.sluice.model.Module;

import java.util.Optional;

/**
 * What a run does with one module.
 *
 * @param base    its newest released version, {@link Version#ZERO} when it was never tagged
 * @param release the version this run cuts; empty when it cuts none
 * @param change  what changed in it since {@code base}
 * @param cause   why it is released or not
 * @param reason  the same, in words
 */
public record Decision(Module module, Version base, Optional<Version> release, ChangeKind change, Cause cause,
                       String reason) {

    public boolean releasing() {
        return release.isPresent();
    }

    /** Whether the run decided it for a module nobody named: its reason is always said. */
    public boolean unasked() {
        return cause == Cause.ADDED || cause == Cause.LEFT;
    }
}
