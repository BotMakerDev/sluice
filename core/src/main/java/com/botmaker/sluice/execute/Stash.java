// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Git;
import com.botmaker.sluice.Proc;
import com.botmaker.sluice.Runner;
import com.botmaker.sluice.model.Module;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The uncommitted tracked changes a run with {@code --stash} holds aside: each module it releases that has some is
 * stashed before the run repairs or gates, and given back when the run ends, however it ends. Untracked files stay
 * where they are: the release commits only what it changes. A change that cannot be given back stays in the
 * module's {@code git stash list}, under {@link #MESSAGE}, and the run says so.
 */
final class Stash implements AutoCloseable {

    /** The message each stash carries, by which it is found again. */
    static final String MESSAGE = "sluice: held during a release";

    private final Runner runner;
    private final List<Module> held;

    private Stash(Runner runner, List<Module> held) {
        this.runner = runner;
        this.held = List.copyOf(held);
    }

    /** Stashes each of {@code modules} with tracked changes; a stash that fails is left for the clean gate. */
    static Stash hold(Collection<Module> modules, Runner runner) {
        List<Module> held = new ArrayList<>();
        for (Module module : modules) {
            Path dir = module.dir().dir();
            Proc.Result status = Git.run(dir, "status", "--porcelain", "--untracked-files=no");
            if (!status.ok() || status.lines().isEmpty()) {
                continue;
            }
            runner.say(module + ": " + status.lines().size() + " uncommitted file(s), stashed for the run");
            if (runner.git(dir, "stash", "push", "-m", MESSAGE).ok()) {
                held.add(module);
            }
        }
        return new Stash(runner, held);
    }

    /** Says each of {@code modules} whose changes a run that was killed never gave back. */
    static void sayLeft(Collection<Module> modules, Runner runner) {
        for (Module module : modules) {
            // Oldest first: giving one back renumbers those older than it, so each command said stays right.
            refs(module.dir().dir()).orElse(List.of()).reversed().forEach(ref -> runner.say(module
                    + ": an earlier run left its uncommitted changes in " + ref + " (git -C " + module
                    + " stash list); git -C " + module + " stash pop " + ref + " gives them back"));
        }
    }

    /** The modules stashed. */
    List<Module> held() {
        return held;
    }

    /** Gives each stashed change back. */
    @Override
    public void close() {
        for (Module module : held) {
            Path dir = module.dir().dir();
            Optional<List<String>> refs = refs(dir);
            if (refs.isEmpty()) {
                runner.say(module + ": the stashes could not be listed; its uncommitted changes are still in \""
                        + MESSAGE + "\" (git -C " + module + " stash list)");
                continue;
            }
            Optional<String> ref = refs.get().stream().findFirst();
            if (ref.isEmpty()) {
                runner.say(module + ": its stash \"" + MESSAGE + "\" is gone, nothing to give back");
            } else if (runner.git(dir, "stash", "pop", ref.get()).ok()) {
                runner.say(module + ": its uncommitted changes are back");
            } else {
                runner.say(module + ": its uncommitted changes did not apply cleanly; they stay in "
                        + ref.get() + " (git -C " + module + " stash list)");
            }
        }
    }

    /** The stashes of {@code dir} this class made, newest first; empty when git cannot list them. */
    private static Optional<List<String>> refs(Path dir) {
        Proc.Result list = Git.run(dir, "stash", "list", "--format=%gd %s");
        if (!list.ok()) {
            return Optional.empty();
        }
        return Optional.of(list.lines().stream().filter(line -> line.endsWith(MESSAGE))
                .map(line -> line.substring(0, line.indexOf(' '))).toList());
    }
}
