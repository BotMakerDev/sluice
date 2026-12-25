// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.decide.Plan;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The tags a plan cuts, for comparing two plans: what a person agreed to and what a run decides.
 *
 * @param tags each module released, by name, and its tag, in tag order
 */
public record Cuts(Map<String, String> tags) {

    public Cuts {
        tags = Collections.unmodifiableMap(new LinkedHashMap<>(tags));
    }

    static Cuts of(Plan plan, String tagPattern) {
        Map<String, String> tags = new LinkedHashMap<>();
        plan.releasing().forEach((module, version) -> tags.put(module.name(), version.tag(tagPattern)));
        return new Cuts(tags);
    }

    @Override
    public String toString() {
        return tags.toString();
    }
}
