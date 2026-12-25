// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.ui;

import com.botmaker.sluice.desktop.model.ReleaseSpec;
import com.botmaker.sluice.execute.Cuts;
import com.botmaker.sluice.execute.Event;
import com.botmaker.sluice.execute.Release;
import com.botmaker.sluice.execute.ReleaseState;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * What the Release tab asks of the library, so a test can answer instead. {@link #REAL} is the library itself:
 * the same calls the command makes of the same flags.
 */
interface ReleaseBackend {

    Release.Preview preview(Path umbrella, ReleaseSpec spec);

    /** Cuts {@code agreed}, the tags the confirmation listed, or refuses. */
    Release.Outcome run(Path umbrella, ReleaseSpec spec, Cuts agreed, BooleanSupplier stop, Consumer<Event> events);

    Release.Outcome resume(Path umbrella, ReleaseSpec spec, BooleanSupplier stop, Consumer<Event> events);

    /**
     * The newest run's state when it did not finish, so a run of it can go on; empty when no run left one.
     *
     * @throws com.botmaker.sluice.Refusal when there is one and it cannot be read
     */
    Optional<ReleaseState> resumable(Path umbrella);

    ReleaseBackend REAL = new ReleaseBackend() {
        @Override
        public Release.Preview preview(Path umbrella, ReleaseSpec spec) {
            return Release.preview(umbrella, spec.requests(), spec.options(false));
        }

        @Override
        public Release.Outcome run(Path umbrella, ReleaseSpec spec, Cuts agreed, BooleanSupplier stop,
                                   Consumer<Event> events) {
            return Release.run(umbrella, spec.requests(), spec.options(true), agreed, stop, events);
        }

        @Override
        public Release.Outcome resume(Path umbrella, ReleaseSpec spec, BooleanSupplier stop,
                                      Consumer<Event> events) {
            return Release.resume(umbrella, spec.options(true), stop, events);
        }

        @Override
        public Optional<ReleaseState> resumable(Path umbrella) {
            return Release.newest(umbrella).map(Release.Saved::state)
                    .filter(state -> state.status() != ReleaseState.Status.DONE);
        }
    };
}
