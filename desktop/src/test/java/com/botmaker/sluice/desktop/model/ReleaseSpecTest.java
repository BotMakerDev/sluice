// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.desktop.model;

import com.botmaker.sluice.Level;
import com.botmaker.sluice.decide.Dependents;
import com.botmaker.sluice.desktop.model.ReleaseSpec.DependentsFlag;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseSpecTest {

    @Test
    void theCommandLineSpellsEveryFlagAsTheCommandTakesIt() {
        Map<String, String> picked = new LinkedHashMap<>();
        picked.put("core", "1.2.0");
        picked.put("cli", " minor ");
        ReleaseSpec spec = new ReleaseSpec(Optional.of(Level.PATCH), picked, true, DependentsFlag.WITH, true, true,
                true);

        assertEquals("sluice preview --all patch --module core=1.2.0 --module cli=minor --with-dependents "
                + "--with-upstreams --force --no-wait --stash", spec.commandLine());
        assertEquals(spec.commandLine().replace("sluice preview", "sluice release"), spec.executeCommandLine());
        assertEquals("sluice resume --force --no-wait --stash", spec.resumeCommandLine(),
                "a resume takes no dependents and no upstreams");
    }

    @Test
    void aRowIsALevelOrAVersion() {
        assertTrue(ReleaseSpec.wellFormed("major"));
        assertTrue(ReleaseSpec.wellFormed("2.0.0"));
        assertFalse(ReleaseSpec.wellFormed("soon"));
        assertFalse(plain(Optional.empty(), Map.of("a", "soon"), DependentsFlag.CONFIG).wellFormed());
    }

    @Test
    void noWaitIsNotWaitingForTargets() {
        ReleaseSpec spec = new ReleaseSpec(Optional.empty(), Map.of("a", "patch"), false, DependentsFlag.CONFIG, true,
                false, false);

        assertFalse(spec.options(true).waitForTargets());
        assertTrue(spec.options(true).execute());
        assertFalse(spec.options(false).execute());
        assertFalse(spec.empty());
        assertTrue(plain(Optional.empty(), Map.of(), DependentsFlag.CONFIG).empty());
    }

    @Test
    void stashAndWithUpstreamsReachTheRun() {
        ReleaseSpec spec = new ReleaseSpec(Optional.empty(), Map.of("a", "minor"), false, DependentsFlag.CONFIG, false,
                true, true);

        assertTrue(spec.options(true).stash());
        assertTrue(spec.requests().withUpstreams());
        ReleaseSpec without = plain(Optional.empty(), Map.of("a", "minor"), DependentsFlag.CONFIG);
        assertFalse(without.options(true).stash());
        assertFalse(without.requests().withUpstreams());
    }

    @Test
    void noDependentsIsSpelledAndLeavesThem() {
        ReleaseSpec spec = plain(Optional.empty(), Map.of("a", "patch"), DependentsFlag.WITHOUT);

        assertEquals("sluice preview --module a=patch --no-dependents", spec.commandLine());
        assertEquals(Optional.of(Dependents.LEAVE), spec.options(false).dependents());
        assertEquals(Optional.empty(), plain(Optional.empty(), Map.of(), DependentsFlag.CONFIG)
                .options(false).dependents());
    }

    @Test
    void equalSpecsAreEqual() {
        assertEquals(plain(Optional.of(Level.MINOR), Map.of("a", "patch"), DependentsFlag.WITH),
                plain(Optional.of(Level.MINOR), Map.of("a", "patch"), DependentsFlag.WITH));
    }

    private static ReleaseSpec plain(Optional<Level> all, Map<String, String> picked, DependentsFlag dependents) {
        return new ReleaseSpec(all, picked, false, dependents, false, false, false);
    }
}
