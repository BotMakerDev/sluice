// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.gate;

import com.botmaker.sluice.Version;
import com.botmaker.sluice.decide.Tags;
import com.botmaker.sluice.github.GitHub.Repo;
import com.botmaker.sluice.model.Module;
import com.botmaker.sluice.spi.Gate;
import com.botmaker.sluice.spi.GateContext;
import com.botmaker.sluice.update.SelfUpdate;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * The sluice that runs is not older than the one the umbrella releases. When one of the umbrella's modules is
 * sluice's own repository, an install older than that module's newest release would release by rules it has since
 * changed: refused, so {@code sluice update} (or the module's own jar) runs instead. An IDE run, a jar that names no
 * repository, or an umbrella without sluice in it has nothing to check.
 */
public final class ToolGate implements Gate {

    private static final String SNAPSHOT = "-SNAPSHOT";

    private final Running running;
    private final Function<Module, Optional<Repo>> repos;

    /**
     * What runs: its version and its home repository, as its jar's manifest says.
     *
     * @param version the jar's version, a {@code -SNAPSHOT} build counted as the release it leads to
     */
    public record Running(Optional<String> version, Optional<Repo> home) {

        /** The sluice {@code anchor}'s jar holds. */
        public static Running of(Class<?> anchor) {
            return new Running(Optional.ofNullable(anchor.getPackage().getImplementationVersion()),
                    SelfUpdate.home(anchor));
        }

        Optional<Version> release() {
            return version.map(v -> v.endsWith(SNAPSHOT) ? v.substring(0, v.length() - SNAPSHOT.length()) : v)
                    .flatMap(Version::parse);
        }
    }

    public ToolGate(Running running, Function<Module, Optional<Repo>> repos) {
        this.running = running;
        this.repos = repos;
    }

    @Override
    public String name() {
        return "tool";
    }

    @Override
    public List<GateVerdict> check(GateContext ctx) {
        Optional<Version> version = running.release();
        if (version.isEmpty() || running.home().isEmpty()) {
            return List.of();
        }
        Optional<Module> own = ctx.graph().modules().stream()
                .filter(m -> repos.apply(m).equals(running.home())).findFirst();
        if (own.isEmpty()) {
            return List.of();
        }
        Module module = own.get();
        Optional<Version> newest = Tags.known(module, ctx.config().tagPattern()).stream().max(Version::compareTo);
        if (newest.isEmpty() || version.get().compareTo(newest.get()) >= 0) {
            return List.of(ok("sluice " + running.version().get() + " runs, at or above " + module
                    + newest.map(v -> "'s newest release " + v).orElse(", never released")));
        }
        return List.of(refused("sluice " + running.version().get() + " runs, older than " + module
                        + "'s newest release " + newest.get() + ": it would release by rules the newer one changed",
                "     Run sluice update, or the module's own build: java -jar " + module
                        + "/cli/target/sluice-cli-*-all.jar"));
    }
}
