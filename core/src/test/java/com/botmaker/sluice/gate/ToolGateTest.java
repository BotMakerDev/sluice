// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.gate;

import com.botmaker.sluice.config.Config;
import com.botmaker.sluice.gate.GateVerdict.Status;
import com.botmaker.sluice.github.GitHub.Repo;
import com.botmaker.sluice.testing.FixtureUmbrella;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static com.botmaker.sluice.testing.GateFixture.check;
import static com.botmaker.sluice.testing.GateFixture.only;
import static com.botmaker.sluice.testing.PlainUmbrella.pom;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolGateTest {

    private static final Repo HOME = new Repo("someone", "tool");

    @TempDir
    Path tmp;

    private FixtureUmbrella umbrella;

    /** {@code tool}, the release tool's own repository, released at 0.8.0; {@code a} beside it. */
    @BeforeEach
    void create() {
        umbrella = FixtureUmbrella.create(tmp)
                .module("tool", pom("tool", "0.8.1-SNAPSHOT", "")).tag("tool", "v0.8.0")
                .module("a", pom("a", "1.0.0", "")).commit("a", "src/A.java", "class A {}\n");
    }

    private List<GateVerdict> running(String version, Optional<Repo> home) {
        ToolGate gate = new ToolGate(new ToolGate.Running(Optional.of(version), home),
                m -> m.name().equals("tool") ? Optional.of(HOME) : Optional.empty());
        return check(gate, umbrella, Config.defaults(), "a");
    }

    @Test
    void anInstallOlderThanTheUmbrellasReleaseIsRefused() {
        GateVerdict verdict = only(running("0.6.0", Optional.of(HOME)));

        assertEquals(Status.REFUSED, verdict.status());
        assertTrue(verdict.line().startsWith("sluice 0.6.0 runs, older than tool's newest release 0.8.0"),
                verdict.line());
        assertTrue(verdict.refusal().contains("sluice update"), verdict.refusal());
    }

    @Test
    void theNewestReleaseOrABuildAboveItPasses() {
        assertEquals(Status.OK, only(running("0.8.0", Optional.of(HOME))).status());
        assertEquals(Status.OK, only(running("0.8.1-SNAPSHOT", Optional.of(HOME))).status());
    }

    @Test
    void nothingToCheckWithoutTheToolInTheUmbrellaOrAHome() {
        assertEquals(List.of(), running("0.6.0", Optional.of(new Repo("someone", "else"))));
        assertEquals(List.of(), running("0.6.0", Optional.empty()));
        assertEquals(List.of(), running("(dev)", Optional.of(HOME)));
    }
}
