// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.gate;

import com.botmaker.sluice.Changelog;
import com.botmaker.sluice.Proc;
import com.botmaker.sluice.Version;
import com.botmaker.sluice.config.Config.Command;
import com.botmaker.sluice.decide.ChangeKind;
import com.botmaker.sluice.decide.Decision;
import com.botmaker.sluice.model.Module;
import com.botmaker.sluice.spi.Gate;
import com.botmaker.sluice.spi.GateContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Every module released says what its release holds: its {@code CHANGELOG.md} has notes under the version, or
 * under {@code [Unreleased]}, which the release stamps. The notes become the release's page, and a pushed tag
 * cannot be edited. Off unless the configuration turns the changelog on.
 *
 * <p>With the changelog's {@code pins} on, a module released with no change of its own (only for its upstreams)
 * needs no notes: its release commit writes them, one line per pin it moves.
 *
 * <p>A configured extractor replaces the built-in reader: the command, given the version as its last argument,
 * prints the notes and exits 0, or the module has none.
 */
public final class ChangelogGate implements Gate {

    /** A resume's: only these modules, each with the version its release replaces. Empty: every module released. */
    private final Optional<Map<String, Version>> replaced;

    public ChangelogGate() {
        this.replaced = Optional.empty();
    }

    /**
     * The gate of a resume, over the modules released again since their target failed to build a version: the notes
     * of that version count, since the release commit gives them to the new one.
     *
     * @param replaced the failed version by module name
     */
    public ChangelogGate(Map<String, Version> replaced) {
        this.replaced = Optional.of(Map.copyOf(replaced));
    }

    @Override
    public String name() {
        return "changelog";
    }

    @Override
    public List<GateVerdict> check(GateContext ctx) {
        if (!ctx.config().changelog().enabled()) {
            return List.of();
        }
        Optional<Command> extractor = ctx.config().changelog().extractor();
        List<GateVerdict> verdicts = new ArrayList<>();
        ctx.plan().releasing().forEach((module, version) -> {
            Optional<Version> failed = replaced.map(versions -> versions.get(module.name()));
            if (replaced.isPresent() && failed.isEmpty()) {
                return;
            }
            verdicts.add(pinsOnly(ctx, module)
                    ? ok(module + ": no change of its own; its notes are the pins its release commit moves")
                    : extractor.isPresent()
                    ? extracted(ctx, extractor.get(), module, version, failed)
                    : read(module, version, failed));
        });
        return verdicts;
    }

    /**
     * Whether the release writes the module's notes: the changelog's {@code pins} is on, nothing of its own
     * changed, and an upstream it pins was released since its tag or is released by this run.
     */
    private static boolean pinsOnly(GateContext ctx, Module module) {
        if (!ctx.config().changelog().pins()) {
            return false;
        }
        Optional<ChangeKind> change = ctx.plan().decisions().stream().filter(d -> d.module().equals(module))
                .map(Decision::change).findFirst();
        if (change.isEmpty() || change.get() == ChangeKind.CHANGED) {
            return false;
        }
        return change.get() == ChangeKind.UPSTREAMS || ctx.graph().upstreams(module).stream()
                .anyMatch(edge -> ctx.plan().releasing().containsKey(edge.upstream()));
    }

    private GateVerdict read(Module module, Version version, Optional<Version> failed) {
        Path file = module.dir().dir().resolve(Changelog.FILE);
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            return refused(module + " has no readable " + Changelog.FILE,
                    "     Add one with a '## [" + Changelog.UNRELEASED + "]' section saying what " + version
                            + " holds.");
        }
        List<String> names = new ArrayList<>(List.of(version.toString(), Changelog.UNRELEASED));
        failed.map(Version::toString).ifPresent(names::add);
        for (String name : names) {
            Optional<String> section = Changelog.section(text, name);
            if (section.filter(Changelog::hasNotes).isPresent()) {
                return ok(module + ": " + Changelog.FILE + " has notes under [" + name + "]");
            }
        }
        return refused(module + ": " + Changelog.FILE + " has no notes for " + version,
                "     Write them under '## [" + Changelog.UNRELEASED + "]' in " + module + "/" + Changelog.FILE
                        + ": the release stamps that heading with the version.");
    }

    private GateVerdict extracted(GateContext ctx, Command extractor, Module module, Version version,
                                  Optional<Version> failed) {
        GateVerdict verdict = extracted(ctx, extractor, module, version);
        return verdict.status() != GateVerdict.Status.REFUSED ? verdict
                : failed.map(older -> extracted(ctx, extractor, module, older))
                .filter(older -> older.status() == GateVerdict.Status.OK).orElse(verdict);
    }

    private GateVerdict extracted(GateContext ctx, Command extractor, Module module, Version version) {
        Optional<List<String>> command = extractor.argv(List.of(version.toString()));
        if (command.isEmpty()) {
            return skipped(module + ": the changelog extractor has no command for this system");
        }
        List<String> argv = command.get();
        Proc.Result run = Proc.run(module.dir().dir(), argv, ctx.facts(module));
        if (run.ok() && !run.out().isBlank()) {
            return ok(module + ": the changelog extractor gave notes for " + version);
        }
        return refused(module + ": the changelog extractor gave no notes for " + version,
                "     $ " + String.join(" ", argv) + "\n" + Gates.quoted(run.out()));
    }
}
