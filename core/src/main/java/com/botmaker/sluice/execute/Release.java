// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Git;
import com.botmaker.sluice.PinMoves;
import com.botmaker.sluice.Proc;
import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.Runner;
import com.botmaker.sluice.Version;
import com.botmaker.sluice.config.Config;
import com.botmaker.sluice.config.Config.Place;
import com.botmaker.sluice.config.Config.StepPoint;
import com.botmaker.sluice.config.ConfigLoader;
import com.botmaker.sluice.decide.Cause;
import com.botmaker.sluice.decide.ChangeKind;
import com.botmaker.sluice.decide.Decider;
import com.botmaker.sluice.decide.Decision;
import com.botmaker.sluice.decide.Dependents;
import com.botmaker.sluice.decide.Plan;
import com.botmaker.sluice.decide.Requests;
import com.botmaker.sluice.decide.Tags;
import com.botmaker.sluice.execute.ReleaseState.Entry;
import com.botmaker.sluice.gate.BuildsAtPinsGate;
import com.botmaker.sluice.gate.ChangelogGate;
import com.botmaker.sluice.gate.CiGate;
import com.botmaker.sluice.Changelog;
import com.botmaker.sluice.gate.CleanGate;
import com.botmaker.sluice.gate.GateVerdict;
import com.botmaker.sluice.gate.Gates;
import com.botmaker.sluice.github.GitHub;
import com.botmaker.sluice.github.GitHub.Repo;
import com.botmaker.sluice.layout.UmbrellaLayout;
import com.botmaker.sluice.model.Edge;
import com.botmaker.sluice.model.Graph;
import com.botmaker.sluice.model.Module;
import com.botmaker.sluice.model.Pin;
import com.botmaker.sluice.model.TagOrder;
import com.botmaker.sluice.spi.Facts;
import com.botmaker.sluice.spi.Gate;
import com.botmaker.sluice.spi.GateContext;
import com.botmaker.sluice.spi.PublishTarget;
import com.botmaker.sluice.target.Targets;
import com.botmaker.sluice.target.Waits;
import com.botmaker.sluice.target.Waits.Published;
import com.botmaker.sluice.target.Waits.Sleeper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * A release: decide, gate, then for each module in tag order — release commit, tag, push, wait for its target when
 * a later module resolves it, back to the next snapshot with its dependents' pins following — and one umbrella
 * pointer commit at the end.
 *
 * <p>Without {@link Options#execute} the same run happens on a dry runner: every command is echoed, none runs, and
 * nothing is written, not even the log. With it, a lock keeps a second run out, and the state file under
 * {@code releases/} records each module's stage after every step, so a stopped run resumes where it stopped
 * ({@link #resume}). Each step is safe to redo: a resumed run may repeat the one it was killed in.
 */
public final class Release {

    private Release() {
    }

    /**
     * How a run goes.
     *
     * @param execute        release, rather than preview
     * @param force          turn each gate's refusal into a forced verdict
     * @param dependents     what to do with each dependent a release owes; empty: what {@code sluice.yml}'s
     *                       {@code owed} says
     * @param waitForTargets wait for each target a later module of the run resolves from
     * @param stash          stash each released module's uncommitted tracked changes for the run and give them back
     *                       at its end, rather than refuse them
     */
    public record Options(boolean execute, boolean force, Optional<Dependents> dependents, boolean waitForTargets,
                          boolean stash) {

        /** A run that stashes nothing. */
        public Options(boolean execute, boolean force, Optional<Dependents> dependents, boolean waitForTargets) {
            this(execute, force, dependents, waitForTargets, false);
        }

        /** What this run does with an owed dependent under {@code config}. */
        public Dependents dependents(Config config) {
            return dependents.orElse(Dependents.of(config.owed()));
        }
    }

    /** How a run ended. */
    public enum Status {
        /** Every module released. */
        DONE,
        /** A preview that would release. */
        PREVIEWED,
        /** A gate refused: nothing was tagged. */
        REFUSED,
        /** Stopped partway: resumable. */
        STOPPED
    }

    /**
     * @param log   the run's log, when it wrote one
     * @param state the run's state, when it wrote one
     */
    public record Outcome(Status status, Optional<Path> log, Optional<Path> state) {
    }

    private static final String NO_STATE = StateFile.DIR + "/ holds no release's state";
    private static final String SYNCED = "pins synced to their upstreams' main";

    /** A run's state and the file that holds it. */
    public record Saved(Path file, ReleaseState state) {
    }

    /**
     * The newest run's state under {@code releases/}; empty when no run left one.
     *
     * @throws Refusal when there is one and it cannot be read
     */
    public static Optional<Saved> newest(Path umbrella) {
        return StateFile.newest(umbrella).map(at -> new Saved(at, StateFile.read(at)));
    }

    /** The state in {@code file}, or the newest run's under {@code releases/} when it is empty. */
    public static Saved state(Path umbrella, Optional<Path> file) {
        Path at = file.or(() -> StateFile.newest(umbrella)).orElseThrow(() -> new Refusal(NO_STATE));
        if (!Files.isRegularFile(at)) {
            throw new Refusal(at + ": no such file");
        }
        return new Saved(at, StateFile.read(at));
    }

    /** What a run reaches outside itself, so a test can put local stand-ins there. */
    record Wiring(Function<Config, Function<Module, PublishTarget>> targets, Supplier<Optional<GitHub>> github,
                  Function<BooleanSupplier, Sleeper> sleeper, Function<Runner, PinMoves.Goals> goals, Clock clock,
                  AssetPins.Fetch fetch, Function<Function<Module, PublishTarget>, AtPins> atPins,
                  Function<Module, Optional<Repo>> repos) {

        static Wiring real() {
            return new Wiring(Targets::of, GitHub::fromEnvironment, Sleeper::real,
                    runner -> PinMoves.Goals.maven(runner, List.of()),
                    Clock.systemDefaultZone(), AssetPins.Fetch.real(), targets -> new BuildsAtPinsGate(targets,
                            List.of(), Optional.of(BuildsAtPinsGate.lastingRepository()))::build,
                    module -> Repo.ofCheckout(module.dir().dir()));
        }
    }

    /** A module's {@code HEAD} built with the pins its release commit gives it; empty when none could be made. */
    @FunctionalInterface
    interface AtPins {

        Optional<GateVerdict> build(Module module, Map<Pin, String> pins, Graph graph);
    }

    /**
     * Releases {@code requests}, or previews it.
     *
     * @param stop asked between steps and while waiting: true stops the run where it is, resumable
     */
    public static Outcome run(Path umbrella, Requests requests, Options options, BooleanSupplier stop,
                              Consumer<Event> events) {
        return run(umbrella, requests, options, stop, events, Wiring.real());
    }

    /**
     * Releases {@code requests} as a person agreed to it: refused before anything changes when it would cut other
     * tags than {@code agreed}, which {@link Preview#cuts} gave.
     */
    public static Outcome run(Path umbrella, Requests requests, Options options, Cuts agreed, BooleanSupplier stop,
                              Consumer<Event> events) {
        return run(umbrella, requests, options, Optional.of(agreed), stop, events, Wiring.real());
    }

    static Outcome run(Path umbrella, Requests requests, Options options, BooleanSupplier stop,
                       Consumer<Event> events, Wiring wiring) {
        return run(umbrella, requests, options, Optional.empty(), stop, events, wiring);
    }

    static Outcome run(Path umbrella, Requests requests, Options options, Optional<Cuts> agreed,
                       BooleanSupplier stop, Consumer<Event> events, Wiring wiring) {
        return alone(umbrella, options, events,
                () -> stashing(umbrella, requests, options, agreed, stop, events, wiring));
    }

    /**
     * Runs {@code work} with the umbrella's lock held from before it reads anything to after it gave back what it
     * stashed; a preview, which writes nothing, takes none.
     */
    private static Outcome alone(Path umbrella, Options options, Consumer<Event> events, Supplier<Outcome> work) {
        if (!options.execute()) {
            return work.get();
        }
        try (Lock ignored = Lock.take(umbrella, line -> events.accept(new Event.Line(line)))) {
            return work.get();
        }
    }

    /** A preview, which takes no lock, says nothing while a release runs: the stash is that one's, not left. */
    private static void sayStashesLeft(Path umbrella, Graph graph, Options options, Consumer<Event> events) {
        if (options.execute() || !Lock.held(umbrella)) {
            Stash.sayLeft(graph.modules(), new Runner(true, line -> events.accept(new Event.Line(line))));
        }
    }

    private static Outcome stashing(Path umbrella, Requests requests, Options options, Optional<Cuts> agreed,
                                    BooleanSupplier stop, Consumer<Event> events, Wiring wiring) {
        Config config = ConfigLoader.load(umbrella);
        Graph graph = Graph.build(UmbrellaLayout.of(umbrella), config);
        sayStashesLeft(umbrella, graph, options, events);
        Plan plan = Decider.decide(graph, config, requests, options.dependents(config));
        Cuts decided = Cuts.of(plan, config.tagPattern());
        if (agreed.isPresent() && !agreed.get().equals(decided)) {
            throw new Refusal("what the release would cut changed since the preview, from " + agreed.get() + " to "
                    + decided + ": preview again, then release");
        }
        if (!options.execute() || !options.stash() || plan.releasing().isEmpty()) {
            return run(umbrella, requests, options, stop, events, wiring, config, graph, plan);
        }
        // Stashed before the repair, which changes only a clean module, and given back however the run ends.
        Runner runner = new Runner(false, line -> events.accept(new Event.Line(line)));
        try (Stash ignored = Stash.hold(plan.releasing().keySet(), runner)) {
            return run(umbrella, requests, options, stop, events, wiring, config, graph, plan);
        }
    }

    private static Outcome run(Path umbrella, Requests requests, Options options, BooleanSupplier stop,
                               Consumer<Event> events, Wiring wiring, Config config, Graph graph, Plan plan) {
        if (options.execute() && !plan.releasing().isEmpty()) {
            Runner runner = new Runner(false, line -> events.accept(new Event.Line(line)), stop);
            if (repair(umbrella, graph, config, plan, runner, wiring)) {
                // What the repair committed or pulled may change what is decided: decide again. A tag is final,
                // so a plan other than the one previewed is not cut: the operator previews it first.
                config = ConfigLoader.load(umbrella);
                graph = Graph.build(UmbrellaLayout.of(umbrella), config);
                Cuts previewed = Cuts.of(plan, config.tagPattern());
                plan = Decider.decide(graph, config, requests, options.dependents(config));
                Cuts now = Cuts.of(plan, config.tagPattern());
                if (!now.equals(previewed)) {
                    throw new Refusal("what the run repaired changed what it would cut, from " + previewed
                            + " to " + now + ": preview again, then release");
                }
            }
        }
        Session session = new Session(umbrella, config, graph, plan, options, stop, events, wiring);
        List<Entry> entries = plan.releasing().entrySet().stream()
                .map(e -> new Entry(e.getKey().name(), e.getValue(), Stage.DECIDED, "")).toList();
        // A run stashed its changes already: one its stash missed is refused, not said to be stashed.
        CiGate ci = new CiGate(session.github, wiring.repos());
        return session.release(Gates.standard(config, session.targets, ci, wiring.repos(),
                options.stash() && !options.execute()), ci, plan, entries);
    }

    /**
     * What a run would release and what its gates say of it, for a person to read before releasing.
     *
     * @param cuts     the tags the plan cuts: what a run is given to cut those and no other
     * @param verdicts empty when the plan releases nothing: a run then gates nothing either
     */
    public record Preview(Plan plan, Cuts cuts, List<GateVerdict> verdicts) {

        public Preview(Plan plan, String tagPattern, List<GateVerdict> verdicts) {
            this(plan, Cuts.of(plan, tagPattern), verdicts);
        }

        public Preview {
            verdicts = List.copyOf(verdicts);
        }

        /** Whether a run of the same request would stop at its gates. */
        public boolean refused() {
            return Gates.refused(verdicts);
        }
    }

    /**
     * Decides {@code requests} and runs every gate over the plan, as a run would before its first tag, and stops
     * there: no step is echoed, nothing is written or tagged. {@link Options#execute} is not read.
     */
    public static Preview preview(Path umbrella, Requests requests, Options options) {
        return preview(umbrella, requests, options, Wiring.real());
    }

    static Preview preview(Path umbrella, Requests requests, Options options, Wiring wiring) {
        Config config = ConfigLoader.load(umbrella);
        Graph graph = Graph.build(UmbrellaLayout.of(umbrella), config);
        Plan plan = Decider.decide(graph, config, requests, options.dependents(config));
        if (plan.releasing().isEmpty()) {
            return new Preview(plan, config.tagPattern(), List.of());
        }
        GateContext ctx = new GateContext(umbrella, graph, plan, config, new Runner(true, line -> {
        }), options.force());
        return new Preview(plan, config.tagPattern(), Gates.run(ctx, Gates.standard(config,
                wiring.targets().apply(config), new CiGate(wiring.github().get(), wiring.repos()), wiring.repos(),
                options.stash())));
    }

    /**
     * Goes on with the newest run under {@code releases/} that did not finish: each module from the stage it
     * reached. A module whose target failed to build its tag is released again at its next patch, since a tag is
     * final. The stale pom pins of a clean module not yet released are synced first, as a run does; then only the
     * clean-tree and CI gates run again, and the changelog's for a module released again: the rest held when the
     * run started.
     */
    public static Outcome resume(Path umbrella, Options options, BooleanSupplier stop, Consumer<Event> events) {
        return resume(umbrella, options, stop, events, Wiring.real());
    }

    static Outcome resume(Path umbrella, Options options, BooleanSupplier stop, Consumer<Event> events,
                          Wiring wiring) {
        return alone(umbrella, options, events, () -> stashing(umbrella, options, stop, events, wiring));
    }

    private static Outcome stashing(Path umbrella, Options options, BooleanSupplier stop, Consumer<Event> events,
                                    Wiring wiring) {
        // The same run sluice status shows.
        Saved saved = newest(umbrella).orElseThrow(() -> new Refusal("nothing to resume: " + NO_STATE));
        Path file = saved.file();
        ReleaseState state = saved.state();
        if (state.status() == ReleaseState.Status.DONE) {
            events.accept(new Event.Line("nothing to resume: the release of " + file.getFileName() + " is done"));
            return new Outcome(Status.DONE, Optional.empty(), Optional.of(file));
        }
        Config config = ConfigLoader.load(umbrella);
        Graph graph = Graph.build(UmbrellaLayout.of(umbrella), config);
        sayStashesLeft(umbrella, graph, options, events);
        if (!options.execute() || !options.stash()) {
            return resume(umbrella, options, stop, events, wiring, file, state, config, graph);
        }
        // Only a module the stopped run never touched: one it stopped in may hold its own half step uncommitted.
        Set<String> untouched = state.modules().stream()
                .filter(entry -> entry.stage() == Stage.DECIDED)
                .map(Entry::module).collect(Collectors.toSet());
        List<Module> stashed = graph.modules().stream().filter(m -> untouched.contains(m.name())).toList();
        try (Stash ignored = Stash.hold(stashed, new Runner(false, line -> events.accept(new Event.Line(line))))) {
            return resume(umbrella, options, stop, events, wiring, file, state, config, graph);
        }
    }

    private static Outcome resume(Path umbrella, Options options, BooleanSupplier stop, Consumer<Event> events,
                                  Wiring wiring, Path file, ReleaseState state, Config config, Graph graph) {
        Repaired repaired = repair(umbrella, graph, config, state, options, stop, events, wiring);
        if (repaired.changed()) {
            graph = Graph.build(UmbrellaLayout.of(umbrella), config);
        }
        List<Entry> entries = new ArrayList<>();
        List<Decision> decisions = new ArrayList<>();
        List<Decision> undecided = new ArrayList<>();
        Set<String> touched = new HashSet<>();
        Map<String, Version> replaced = new HashMap<>();
        for (Entry entry : state.modules()) {
            if (entry.stage() == Stage.SNAPSHOT) {
                // Done, but kept: the umbrella's pointer commit may not have run.
                entries.add(entry);
                continue;
            }
            Module module = graph.modules().stream().filter(m -> m.name().equals(entry.module())).findFirst()
                    .orElseThrow(() -> new Refusal(file + " names " + entry.module()
                            + ", which the umbrella no longer has"));
            Entry next = entry.resumed();
            String why = entry.stage() == Stage.FAILED
                    ? "its target failed to build " + entry.version() + ", a final tag: its next patch"
                    : "resumed at: " + entry.stage().label();
            entries.add(next);
            Version base = Tags.known(module, config.tagPattern()).stream().max(Version::compareTo)
                    .orElse(Version.ZERO);
            Decision decision = new Decision(module, base, Optional.of(next.version()), ChangeKind.CHANGED,
                    Cause.RESUMED, why);
            decisions.add(decision);
            if (next.uncommitted()) {
                undecided.add(decision);
                next.replaces().ifPresent(failed -> replaced.put(entry.module(), failed));
                if (next.halfDone()) {
                    touched.add(next.module());
                }
            }
        }
        Session session = new Session(umbrella, config, graph, new Plan(decisions, List.of()), options, stop,
                events, wiring);
        // Only a module the run never touched must be clean: the one it stopped in may hold half a step. Every
        // module before its release commit has its CI judged again: the stopped run may have left it pending or red.
        // A preview moved no pin, so CI on the HEAD it would replace says nothing.
        CiGate ci = new CiGate(session.github, wiring.repos(),
                options.execute() ? Set.<String>of() : repaired.repinned());
        return session.release(List.of(new CleanGate(touched, options.stash() && !options.execute()),
                new ChangelogGate(replaced), ci), ci, new Plan(undecided, List.of()), entries);
    }

    /**
     * Moves every pom pin to its upstream's version on {@code main}: the repair for pins a release left behind.
     * One local commit per module it moves, never pushed.
     */
    public static Status syncPins(Path umbrella, boolean execute, Consumer<Event> events) {
        return syncPins(umbrella, execute, events, Wiring.real());
    }

    static Status syncPins(Path umbrella, boolean execute, Consumer<Event> events, Wiring wiring) {
        Config config = ConfigLoader.load(umbrella);
        Graph graph = Graph.build(UmbrellaLayout.of(umbrella), config);
        Runner runner = new Runner(!execute, line -> events.accept(new Event.Line(line)));
        if (!execute) {
            return syncPins(graph, runner, wiring);
        }
        try (Lock ignored = Lock.take(umbrella, runner::say)) {
            return syncPins(graph, runner, wiring);
        }
    }

    /**
     * What a run mends before it gates, rather than refusing for it: a module it releases that is clean on its
     * branch and only behind its origin is fast-forwarded; the stale pom pins of a clean module it releases are
     * moved and committed, locally: the {@code ci} gate pushes them, once the gates that cannot be repaired have
     * passed. A module it does not release is left alone; what is not clean, or diverged, is left for the gates to
     * refuse.
     *
     * @return whether anything changed
     */
    private static boolean repair(Path umbrella, Graph graph, Config config, Plan plan, Runner runner,
                                  Wiring wiring) {
        String branch = config.branch();
        boolean changed = false;
        for (Module module : plan.releasing().keySet()) {
            changed |= fastForward(module, branch, runner);
        }
        // Pins are read from the fast-forwarded poms: an upstream pulled forward is at its origin's version now.
        Graph pulled = changed ? Graph.build(UmbrellaLayout.of(umbrella), ConfigLoader.load(umbrella)) : graph;
        Set<String> releasing = plan.releasing().keySet().stream().map(Module::name).collect(Collectors.toSet());
        Synced synced = sync(pulled, runner, wiring, module -> releasing.contains(module.name())
                && CleanGate.repairable(module.dir().dir(), branch), Module::version);
        return changed || !synced.moved().isEmpty();
    }

    /** Fast-forwards {@code module} when it is clean on {@code branch} and only behind its origin; says whether. */
    private static boolean fastForward(Module module, String branch, Runner runner) {
        Path dir = module.dir().dir();
        if (CleanGate.repairable(dir, branch) && runner.git(dir, "fetch", "--quiet", "origin", branch).ok()
                && CleanGate.fastForwards(dir, branch)) {
            runner.say(module + ": behind origin/" + branch + ", fast-forwarding it");
            return runner.git(dir, "merge", "-q", "--ff-only", "refs/remotes/origin/" + branch).ok();
        }
        return false;
    }

    /**
     * What a resume's repair did.
     *
     * @param changed  whether anything was pulled or committed, so the graph is read again
     * @param repinned the modules whose pins moved, or in a preview would move, by name
     */
    private record Repaired(boolean changed, Set<String> repinned) {
    }

    /**
     * What a resume repairs before it gates, in each clean module not yet released: it is fast-forwarded when only
     * behind its origin, and its stale pom pins are synced. No pin moves to an upstream off the release branch or
     * with changes of its own, nor to one the run stopped between its release commit and its next snapshot, which
     * holds its release version. A preview says what it would move.
     */
    private static Repaired repair(Path umbrella, Graph graph, Config config, ReleaseState state, Options options,
                                   BooleanSupplier stop, Consumer<Event> events, Wiring wiring) {
        Set<String> unreleased = new HashSet<>();
        Set<String> releasing = new HashSet<>();
        for (Entry entry : state.modules()) {
            if (entry.uncommitted()) {
                unreleased.add(entry.module());
            } else if (entry.stage() != Stage.SNAPSHOT) {
                releasing.add(entry.module());
            }
        }
        Runner runner = new Runner(!options.execute(), line -> events.accept(new Event.Line(line)), stop);
        String branch = config.branch();
        Predicate<Module> which = module -> unreleased.contains(module.name())
                && CleanGate.repairable(module.dir().dir(), branch);
        Function<Module, Optional<String>> main = upstream -> {
            if (releasing.contains(upstream.name())) {
                return Optional.empty();
            }
            if (!CleanGate.repairable(upstream.dir().dir(), branch)) {
                runner.say(upstream + " is not clean on " + branch + ": no pin is moved to it");
                return Optional.empty();
            }
            return upstream.version();
        };
        if (runner.dryRun()) {
            return repaired(false, sync(graph, runner, wiring, which, main));
        }
        boolean pulled = false;
        for (Module module : graph.modules()) {
            if (unreleased.contains(module.name())) {
                pulled |= fastForward(module, branch, runner);
            }
        }
        // Pins are read from the fast-forwarded poms, as in a run's repair.
        Graph read = pulled ? Graph.build(UmbrellaLayout.of(umbrella), config) : graph;
        return repaired(pulled, sync(read, runner, wiring, which, main));
    }

    private static Repaired repaired(boolean pulled, Synced synced) {
        Set<String> repinned = synced.moved().stream().map(Module::name).collect(Collectors.toSet());
        return new Repaired(pulled || !repinned.isEmpty(), repinned);
    }

    private static Status syncPins(Graph graph, Runner runner, Wiring wiring) {
        Synced synced = sync(graph, runner, wiring, module -> true, Module::version);
        return !synced.all() ? Status.STOPPED : runner.dryRun() ? Status.PREVIEWED : Status.DONE;
    }

    /**
     * The modules whose pins moved, and whether every one {@code which} picks that needed it was moved.
     */
    private record Synced(List<Module> moved, boolean all) {
    }

    private static Synced sync(Graph graph, Runner runner, Wiring wiring, Predicate<Module> which,
                               Function<Module, Optional<String>> mainOf) {
        PinMoves moves = new PinMoves(runner, wiring.goals().apply(runner));
        boolean all = true;
        List<Module> moved = new ArrayList<>();
        for (Module module : graph.modules()) {
            if (!which.test(module)) {
                continue;
            }
            List<Move> stale = stale(graph, module, runner, mainOf);
            if (stale.isEmpty()) {
                continue;
            }
            try {
                Session.moveAll(moves, stale);
                if (Session.commitFiles(runner, module, stale, SYNCED)) {
                    moved.add(module);
                }
            } catch (Refusal refusal) {
                // One module's pins failing is no reason to leave the others stale.
                runner.say(module + ": its pins were not synced: " + refusal.getMessage());
                all = false;
            }
        }
        return new Synced(moved, all);
    }

    /**
     * The moves that bring {@code module}'s pom pins to {@code mainOf} their upstream, each one said; an upstream
     * it answers nothing for keeps its pins.
     */
    private static List<Move> stale(Graph graph, Module module, Runner runner,
                                    Function<Module, Optional<String>> mainOf) {
        List<Move> stale = new ArrayList<>();
        for (Edge edge : graph.upstreams(module)) {
            Optional<String> main = mainOf.apply(edge.upstream());
            for (Pin pin : edge.pins()) {
                if (pin instanceof Pin.Text || main.isEmpty()) {
                    continue;
                }
                Optional<String> held = PinMoves.held(pin);
                if (!held.equals(main)) {
                    runner.say(module + ": its pin of " + edge.upstream() + " holds "
                            + held.orElse("nothing") + ", moving it to " + main.get());
                    stale.add(new Move(pin, main.get()));
                }
            }
        }
        return stale;
    }

    /** One pin and the value it moves to. */
    private record Move(Pin pin, String value) {
    }

    /** One run. */
    private static final class Session {

        private final Path umbrella;
        private final Config config;
        private final Graph graph;
        private final Plan plan;
        private final Options options;
        private final Consumer<Event> events;
        private final Wiring wiring;
        private final ReleaseLog log = new ReleaseLog();
        private final Runner runner;
        private final PinMoves moves;
        private final StepRunner steps;
        private final Function<Module, PublishTarget> targets;
        private final Optional<GitHub> github;
        private final Sleeper sleeper;
        private final AtPins atPins;
        private final Map<Module, Version> released;
        /** The modules this run waits on until their target serves them: only those can be built against. */
        private Set<Module> awaited = Set.of();
        /** The modules a resumed run had already finished, at the version it released. */
        private final Map<Module, Version> finished = new HashMap<>();
        private final Map<Module, Optional<Version>> tagged = new HashMap<>();
        private final Set<Module> moved = new LinkedHashSet<>();
        private final List<Entry> entries = new ArrayList<>();
        private Optional<Path> base = Optional.empty();

        Session(Path umbrella, Config config, Graph graph, Plan plan, Options options, BooleanSupplier stop,
                Consumer<Event> events, Wiring wiring) {
            this.umbrella = umbrella;
            this.config = config;
            this.graph = graph;
            this.plan = plan;
            this.options = options;
            this.events = events;
            this.wiring = wiring;
            this.runner = new Runner(!options.execute(), line -> {
                log.line(line);
                events.accept(new Event.Line(line));
            }, stop);
            this.moves = new PinMoves(runner, wiring.goals().apply(runner));
            this.steps = new StepRunner(config);
            this.targets = wiring.targets().apply(config);
            this.github = wiring.github().get();
            this.sleeper = wiring.sleeper().apply(stop);
            this.atPins = wiring.atPins().apply(targets);
            this.released = plan.releasing();
            log.decided(plan, config.tagPattern());
            events.accept(new Event.Decided(plan));
        }

        /**
         * Gates {@code gated}'s modules, then takes each entry as far as it goes.
         *
         * @param ci the one of {@code gates} asked again about each module whose CI it left pending
         */
        Outcome release(List<Gate> gates, CiGate ci, Plan gated, List<Entry> initial) {
            if (initial.isEmpty()) {
                runner.say("nothing to release");
                return new Outcome(options.execute() ? Status.DONE : Status.PREVIEWED, Optional.empty(),
                        Optional.empty());
            }
            return gated(gates, ci, gated, initial);
        }

        /** Says the run stopped at {@code module}, and why. */
        private void stoppedAt(Module module, String why) {
            Event.Stopped stopped = new Event.Stopped(module, why);
            log.line(stopped.text());
            events.accept(stopped);
        }

        private Outcome gated(List<Gate> gates, CiGate ci, Plan gated, List<Entry> initial) {
            entries.addAll(initial);
            initial.stream().filter(e -> e.stage() == Stage.SNAPSHOT).forEach(e -> moved.add(module(e.module())));
            GateContext context = new GateContext(umbrella, graph, gated, config, runner, options.force());
            List<GateVerdict> verdicts = Gates.run(context, gates);
            verdicts.forEach(verdict -> {
                log.verdict(verdict);
                events.accept(new Event.Verdict(verdict));
            });
            if (Gates.refused(verdicts)) {
                if (!options.execute()) {
                    return new Outcome(Status.REFUSED, Optional.empty(), Optional.empty());
                }
                Path at = StateFile.base(umbrella, wiring.clock());
                Path md = sibling(at, ".md");
                log.write(md, title(), Status.REFUSED, new ReleaseState(ReleaseState.Status.STOPPED, entries));
                return new Outcome(Status.REFUSED, Optional.of(md), Optional.empty());
            }
            if (options.execute()) {
                base = Optional.of(StateFile.base(umbrella, wiring.clock()));
                save(ReleaseState.Status.RUNNING);
            }
            Set<Module> owed = Waits.owed(plan, graph, TagOrder.of(graph, config), targets);
            awaited = new HashSet<>(options.waitForTargets() ? owed : Set.of());
            // A module a resumed run already finished is out of its plan, but published (waited on, if the run
            // waits): what pins it builds against it.
            for (Entry entry : entries) {
                if (entry.stage() == Stage.SNAPSHOT) {
                    Module module = module(entry.module());
                    finished.put(module, entry.version());
                    if (options.waitForTargets()) {
                        awaited.add(module);
                    }
                }
            }
            boolean done = true;
            // A module its target has not served yet holds back only what needs it; the rest goes on.
            Set<Module> stuck = new LinkedHashSet<>();
            Set<Module> waiting = new HashSet<>();
            // So does a module whose CI on HEAD is still running (the ci gate's pending): each pass releases what
            // does not need one, and the next pass, 30 s on, asks again. Each module waits up to ci-wait from its
            // first ask, by the clock and by the count of asks, whichever ends first: a pass that builds and
            // publishes others takes longer than 30 s, and a dependent first asked late still gets its time.
            long asks = Math.max(1, config.ciWait().toSeconds() / CiGate.EVERY.toSeconds());
            Map<Module, Long> asked = new HashMap<>();
            Map<Module, Instant> deadline = new HashMap<>();
            boolean halted = false;
            while (!halted) {
                Set<Module> held = new LinkedHashSet<>();
                for (int at = 0; at < entries.size(); at++) {
                    if (entries.get(at).stage() == Stage.SNAPSHOT) {
                        continue;
                    }
                    Module module = module(entries.get(at).module());
                    if (stuck.contains(module) || waiting.contains(module)) {
                        continue;
                    }
                    if (held.stream().anyMatch(upstream -> needs(module, upstream))) {
                        held.add(module);
                        continue;
                    }
                    Optional<Module> waitsFor = stuck.stream().filter(upstream -> needs(module, upstream)).findFirst();
                    if (waitsFor.isPresent()) {
                        runner.say(module + ": waits for " + waitsFor.get() + ", not published yet");
                        entries.set(at, entries.get(at).at(entries.get(at).stage(), "waits for " + waitsFor.get()
                                + ": resume goes on"));
                        waiting.add(module);
                        done = false;
                        continue;
                    }
                    try {
                        if (entries.get(at).uncommitted() && ci.pending().contains(module)) {
                            repin(module);
                            Instant now = wiring.clock().instant();
                            long ask = asked.merge(module, 1L, Long::sum);
                            boolean last = ask >= asks || !now.isBefore(
                                    deadline.computeIfAbsent(module, m -> now.plus(config.ciWait())));
                            Optional<GateVerdict> settled = ci.settle(context, module, last);
                            if (settled.isEmpty()) {
                                if (ask == 1) {
                                    runner.say(module + ": CI on its HEAD is still running: releasing what does "
                                            + "not need it first");
                                }
                                held.add(module);
                                continue;
                            }
                            GateVerdict verdict = options.force() ? settled.get().forced() : settled.get();
                            log.verdict(verdict);
                            events.accept(new Event.Verdict(verdict));
                            if (verdict.stops()) {
                                stoppedAt(module, verdict.refusal());
                                entries.set(at, entries.get(at).at(entries.get(at).stage(), verdict.refusal()));
                                done = false;
                                halted = true;
                                break;
                            }
                        }
                        Stage reached = advance(at, module, owed.contains(module));
                        if (reached == Stage.PUSHED && !runner.stopping()) {
                            stuck.add(module);
                            done = false;
                        } else if (reached != Stage.SNAPSHOT) {
                            done = false;
                            halted = true;
                            break;
                        }
                    } catch (Refusal refusal) {
                        stoppedAt(module, refusal.getMessage());
                        entries.set(at, entries.get(at).at(entries.get(at).stage(), refusal.getMessage()));
                        done = false;
                        halted = true;
                        break;
                    }
                }
                if (halted || held.isEmpty()) {
                    break;
                }
                if (runner.stopping() || !sleeper.sleep(CiGate.EVERY)) {
                    for (int at = 0; at < entries.size(); at++) {
                        Module module = module(entries.get(at).module());
                        if (held.contains(module)) {
                            runner.say(module + ": stopped while its CI ran: resume goes on");
                            entries.set(at, entries.get(at).at(entries.get(at).stage(),
                                    "stopped while its CI ran: resume goes on"));
                        }
                    }
                    done = false;
                    break;
                }
            }
            ReleaseState.Status status = done ? ReleaseState.Status.DONE : ReleaseState.Status.STOPPED;
            // Only what was tagged: a stopped run names no tag that does not exist.
            String tags = entries.stream().filter(e -> e.stage().compareTo(Stage.TAGGED) >= 0)
                    .map(e -> e.module() + " " + e.version().tag(config.tagPattern()))
                    .collect(Collectors.joining(", "));
            String message = (done ? "release: " : "release (stopped): ") + (tags.isEmpty() ? "nothing tagged" : tags);
            Status outcome = done ? (options.execute() ? Status.DONE : Status.PREVIEWED) : Status.STOPPED;
            // Only a run that is done: a stopped one pins when its resume is, without waiting on it now.
            List<String> pinned = List.of();
            if (done) {
                Map<Module, Version> pushed = new LinkedHashMap<>();
                entries.forEach(e -> pushed.put(module(e.module()), e.version()));
                pinned = AssetPins.pin(runner, umbrella, config, pushed, wiring.fetch(), sleeper);
            }
            // Before the log is written, which says what is left out.
            List<Module> recorded = moved.stream().filter(this::pushed).toList();
            if (base.isPresent()) {
                save(status);
                log.write(sibling(base.get(), ".md"), title(), outcome, new ReleaseState(status, entries));
            }
            PointerCommit.commit(runner, umbrella, recorded, pinned, base, message);
            return new Outcome(outcome, base.map(b -> sibling(b, ".md")), base.map(b -> sibling(b, ".json")));
        }

        /**
         * Whether {@code module}'s {@code HEAD} is on its origin: only a commit a clone can fetch is one the
         * umbrella's pointer may name. A stopped run may leave a release or snapshot commit of its own unpushed.
         */
        private boolean pushed(Module module) {
            if (runner.dryRun()) {
                return true;
            }
            Proc.Result unpushed = Git.run(module.dir().dir(), "rev-list", "-1", "HEAD", "--not", "--remotes=origin");
            if (unpushed.ok() && unpushed.out().isBlank()) {
                return true;
            }
            runner.say("    " + module + ": its HEAD is not on its origin, so the umbrella's pointer stays");
            return false;
        }

        /**
         * Syncs and pushes the pom pins of {@code module}, whose CI is still waited on: that CI builds its
         * upstreams' branches, which this run's releases moved past the pins, so it is judged on a {@code HEAD}
         * that follows them. A stopped run, a tree with changes of its own or off the branch, and one its origin has
         * commits beyond, are left alone; no pin moves to an upstream outside the run that is not clean on the branch.
         */
        private void repin(Module module) {
            Path dir = module.dir().dir();
            String branch = config.branch();
            if (runner.dryRun() || runner.stopping() || !CleanGate.repairable(dir, branch)) {
                return;
            }
            Function<Module, Optional<String>> main = upstream -> released.containsKey(upstream)
                    || CleanGate.repairable(upstream.dir().dir(), branch) ? mainValue(upstream) : Optional.empty();
            List<Move> stale = stale(graph, module, runner, main);
            if (stale.isEmpty() || !runner.git(dir, "fetch", "--quiet", "origin", branch).ok()
                    || !Git.line(dir, "rev-list", "--count", "HEAD..refs/remotes/origin/" + branch)
                    .equals(Optional.of("0"))) {
                return;
            }
            moveAll(moves, stale);
            if (commitFiles(runner, module, stale, SYNCED)) {
                must(runner.git(dir, "push", "-q", "origin", branch), module + ": the push");
                moved.add(module);
            }
        }

        /**
         * Builds {@code module} at the pins its release commit gives it, when an upstream it pins in a pom is
         * released by this run: the gate could not, the upstream not published then. A build that fails stops the
         * run before the release commit; resume builds again.
         */
        private void buildAtPins(Module module) {
            List<Edge> pinned = graph.upstreams(module).stream().filter(Edge::pinnedInAPom).toList();
            Map<Module, Version> ours = new HashMap<>(finished);
            ours.putAll(released);
            if (runner.dryRun() || module.pom().isEmpty()
                    || pinned.stream().noneMatch(edge -> ours.containsKey(edge.upstream()))) {
                return;
            }
            // An upstream not waited on (--no-wait, or a target this module does not resolve from) may not be
            // served yet: a build against it would fail for that alone.
            Optional<Module> unserved = pinned.stream().map(Edge::upstream)
                    .filter(upstream -> ours.containsKey(upstream) && !awaited.contains(upstream)).findFirst();
            if (unserved.isPresent()) {
                runner.say("    " + module + ": not built at its pins (" + unserved.get() + " was not waited on)");
                return;
            }
            // An upstream outside the run is built at its newest release, as the release commit pins it: a resumed
            // run holds no decision for it.
            Map<Pin, String> pins = BuildsAtPinsGate.pins(pinned, upstream -> ours.containsKey(upstream)
                    ? ours.get(upstream)
                    : releaseVersion(upstream).orElse(Version.ZERO), targets, config.tagPattern());
            runner.say(module + ": building at its pins");
            Optional<GateVerdict> built = atPins.build(module, pins, graph);
            if (built.isEmpty()) {
                runner.say("    " + module + ": not built at its pins (no build could be made)");
            } else if (built.get().status() == GateVerdict.Status.REFUSED) {
                throw new Refusal(built.get().refusal());
            }
        }

        /**
         * Whether {@code module} must wait for {@code upstream}: it depends on it, or {@code sluice.yml} places it
         * after it, or last, directly or through other modules.
         */
        private boolean needs(Module module, Module upstream) {
            Set<Module> seen = new HashSet<>();
            List<Module> next = new ArrayList<>(List.of(module));
            while (!next.isEmpty()) {
                Module at = next.removeLast();
                Optional<Place> place = config.module(at.name()).place();
                if (place.filter(Place.Last.class::isInstance).isPresent()) {
                    return true;
                }
                List<Module> before = new ArrayList<>(graph.upstreams(at).stream().map(Edge::upstream).toList());
                place.filter(Place.After.class::isInstance)
                        .flatMap(p -> graph.module(((Place.After) p).module())).ifPresent(before::add);
                for (Module earlier : before) {
                    if (earlier.equals(upstream)) {
                        return true;
                    }
                    if (seen.add(earlier)) {
                        next.add(earlier);
                    }
                }
            }
            return false;
        }

        /** Takes one module from the stage it is at as far as it goes; the stage it ends at. */
        private Stage advance(int at, Module module, boolean owed) {
            Version version = entries.get(at).version();
            Map<String, String> facts = Facts.of(umbrella, released, module, config.tagPattern(), runner.dryRun());
            Stage stage = entries.get(at).stage();
            moved.add(module);
            if (entries.get(at).uncommitted()) {
                stopIfAsked();
                buildAtPins(module);
                releaseCommit(at, module, version, facts);
                stage = reach(at, Stage.RELEASE_COMMITTED, "");
            }
            if (stage == Stage.RELEASE_COMMITTED) {
                stopIfAsked();
                tag(module, version, entries.get(at).commit());
                stage = reach(at, Stage.TAGGED, "");
            }
            if (stage == Stage.TAGGED) {
                stopIfAsked();
                must(runner.git(module.dir().dir(), "push", "-q", "--atomic", "origin", config.branch(),
                        "refs/tags/" + version.tag(config.tagPattern())), module + ": the push");
                GitHubRelease.create(runner, github, config, module, version, facts);
                steps.run(StepPoint.AFTER_TAG, module, facts, runner, entries.get(at).steps(), done -> {
                    entries.set(at, entries.get(at).stepsDone(done));
                    save(ReleaseState.Status.RUNNING);
                });
                stage = reach(at, Stage.PUSHED, "");
            }
            if (stage == Stage.PUSHED) {
                Published published = publish(module, version, owed);
                switch (published.outcome()) {
                    case PUBLISHED -> stage = reach(at, Stage.PUBLISHED, "");
                    case FAILED -> {
                        return reach(at, Stage.FAILED, published.detail());
                    }
                    case TIMEOUT, STOPPED -> {
                        entries.set(at, entries.get(at).at(Stage.PUSHED, "not published yet: resume waits again"));
                        save(ReleaseState.Status.RUNNING);
                        return Stage.PUSHED;
                    }
                }
            }
            if (stage == Stage.PUBLISHED || stage == Stage.SNAPSHOT_COMMITTING) {
                stopIfAsked();
                snapshot(at, module, version, facts);
                follow(module, version);
                stage = reach(at, Stage.SNAPSHOT, "");
            }
            return stage;
        }

        private void releaseCommit(int at, Module module, Version version, Map<String, String> facts) {
            Set<Path> written = pinFiles(module);
            written.add(module.dir().dir().resolve(Changelog.FILE));
            Others others = others(entries.get(at), module, written);
            reach(at, Stage.COMMITTING, "");
            recording(at, module, others, () -> releaseFiles(at, module, version, facts, others));
            commit(module, "release: " + module + " " + version, others);
            Optional<String> hash = runner.dryRun() ? Optional.empty()
                    : Git.line(module.dir().dir(), "rev-parse", "HEAD");
            if (!runner.dryRun() && hash.isEmpty()) {
                throw new Refusal(module + ": git did not say which commit the release is\n     Then: sluice resume");
            }
            entries.set(at, entries.get(at).released(hash).holding(Set.of()));
        }

        /** Changes every file the release commit holds. */
        private void releaseFiles(int at, Module module, Version version, Map<String, String> facts, Others others) {
            List<Move> pins = new ArrayList<>();
            Map<Edge, Version> pinnedAt = new LinkedHashMap<>();
            for (Edge edge : graph.upstreams(module)) {
                for (Pin pin : edge.pins()) {
                    Optional<String> value = releaseValue(edge.upstream(), pin);
                    if (value.isEmpty()) {
                        runner.say("    " + edge.upstream() + " was never released: its pin in "
                                + umbrella.relativize(pin.file().toAbsolutePath()) + " stays as it is");
                    } else {
                        pins.add(new Move(pin, value.get()));
                        pinnedAt.put(edge, releaseVersion(edge.upstream()).orElseThrow());
                    }
                }
            }
            if (config.changelog().enabled()) {
                // Before the pins' lines, which open [Unreleased] when there is none.
                entries.get(at).replaces().ifPresent(failed ->
                        ChangelogStamp.reopen(runner, module, failed, version));
            }
            if (config.changelog().enabled() && config.changelog().pins()) {
                Optional<String> tag = tagged.computeIfAbsent(module, m -> Tags.newest(m, config.tagPattern()))
                        .map(v -> v.tag(config.tagPattern()));
                PinNotes.write(runner, module, PinNotes.lines(module, pinnedAt, tag, config.tagPattern()));
                record(at, module, others);
            }
            // The parent first: every goal of versions:set resolves the parent the pom names.
            pins.stream().filter(m -> m.pin() instanceof Pin.Parent).forEach(m -> moves.move(m.pin(), m.value()));
            pomOf(module).ifPresent(pom -> moves.version(pom, version.toString()));
            pins.stream().filter(m -> !(m.pin() instanceof Pin.Parent)).forEach(m -> moves.move(m.pin(), m.value()));
            if (config.changelog().enabled()) {
                ChangelogStamp.stamp(runner, module, version, LocalDate.now(wiring.clock()));
            }
            record(at, module, others);
            steps.run(StepPoint.BEFORE_RELEASE_COMMIT, module, facts, runner, 0, done -> record(at, module, others));
        }

        /**
         * Runs {@code work}, which changes the files of one of {@code module}'s commits; a refusal inside it leaves
         * them uncommitted, so what they are is recorded for the resume.
         */
        private void recording(int at, Module module, Others others, Runnable work) {
            try {
                work.run();
            } catch (Refusal refusal) {
                record(at, module, others);
                throw refusal;
            }
        }

        /** Records which files the commit under way has changed or created so far: a kill leaves no later word. */
        private void record(int at, Module module, Others others) {
            if (runner.dryRun()) {
                return;
            }
            Path dir = module.dir().dir();
            Set<String> own = new LinkedHashSet<>(Git.edited(dir));
            own.removeAll(others.edited());
            Set<String> created = Git.untracked(dir);
            created.stream().filter(file -> !others.untracked().contains(file)).forEach(own::add);
            entries.set(at, entries.get(at).holding(own));
            save(ReleaseState.Status.RUNNING);
        }

        /** Every file that holds one of {@code module}'s pins. */
        private Set<Path> pinFiles(Module module) {
            return graph.upstreams(module).stream().flatMap(edge -> edge.pins().stream()).map(Pin::file)
                    .collect(Collectors.toCollection(HashSet::new));
        }

        /** What a release commit pins {@code upstream} at: this run's version of it, else its newest tag. */
        private Optional<String> releaseValue(Module upstream, Pin pin) {
            return releaseVersion(upstream).map(v -> (pin instanceof Pin.Text text ? text.spelling()
                    : targets.apply(upstream).spelling()).spell(v, config.tagPattern()));
        }

        /** The version a release commit pins {@code upstream} at, unspelled. */
        private Optional<Version> releaseVersion(Module upstream) {
            return released.containsKey(upstream) ? Optional.of(released.get(upstream))
                    : tagged.computeIfAbsent(upstream, u -> Tags.newest(u, config.tagPattern()));
        }

        /** Tags {@code commit}, the release commit the run made; a preview made none. */
        private void tag(Module module, Version version, Optional<String> commit) {
            Path dir = module.dir().dir();
            String tag = version.tag(config.tagPattern());
            Optional<String> existing = Git.line(dir, "rev-parse", "-q", "--verify", "refs/tags/" + tag + "^{commit}");
            if (!runner.dryRun() && commit.isEmpty() && existing.isEmpty()) {
                throw new Refusal(module + ": the run's state does not say which commit is the release of " + version
                        + "\n     Tag it yourself as " + tag + ", then: sluice resume");
            }
            // A state that names no commit goes by the tag somebody made.
            Optional<String> release = commit.or(() -> existing);
            // --force releases from another branch, as it does past the clean gate.
            if (!options.force() && release.isPresent() && !Git.run(dir, "merge-base", "--is-ancestor", release.get(),
                    "refs/heads/" + config.branch()).ok()) {
                throw new Refusal(module + ": its release commit " + release.get() + " is not on " + config.branch()
                        + "\n     Put it back there, then: sluice resume");
            }
            if (existing.isPresent()) {
                if (existing.equals(release)) {
                    runner.say("    " + module + " " + tag + " is on its release commit already");
                    return;
                }
                throw new Refusal(module + ": the tag " + tag + " is on another commit already; a tag is final, so "
                        + "release the next version");
            }
            List<String> args = new ArrayList<>(List.of("tag", "-a", tag, "-m", "release: " + module + " " + version));
            commit.ifPresent(args::add);
            must(runner.git(dir, args.toArray(String[]::new)), module + ": the tag");
        }

        private Published publish(Module module, Version version, boolean owed) {
            if (!owed) {
                runner.say("    " + Waits.notWaiting(module));
                return new Published(Waits.Outcome.PUBLISHED, "");
            }
            if (!options.waitForTargets()) {
                runner.say("    not waiting on " + module + " (--no-wait)");
                return new Published(Waits.Outcome.PUBLISHED, "");
            }
            return Waits.await(targets.apply(module), module, version, config, runner, sleeper);
        }

        private void snapshot(int at, Module module, Version version, Map<String, String> facts) {
            Others others = others(entries.get(at), module, pinFiles(module));
            reach(at, Stage.SNAPSHOT_COMMITTING, "");
            pomOf(module).ifPresent(pom -> recording(at, module, others, () -> snapshotFiles(module, version, pom)));
            commit(module, "back to snapshot: " + module + " " + version.nextSnapshot(), others);
            // Committed, so the tree holds nothing of the run's: an edit found by a resume from here is somebody's.
            entries.set(at, entries.get(at).at(Stage.PUBLISHED, "").holding(Set.of()));
            save(ReleaseState.Status.RUNNING);
            steps.run(StepPoint.AFTER_SNAPSHOT, module, facts, runner);
            must(runner.git(module.dir().dir(), "push", "-q", "origin", config.branch()), module + ": the push");
        }

        /** Moves {@code module}'s poms to its next snapshot and its upstreams' versions on their branch. */
        private void snapshotFiles(Module module, Version version, Path pom) {
            List<Move> mains = new ArrayList<>();
            for (Edge edge : graph.upstreams(module)) {
                Optional<String> main = mainValue(edge.upstream());
                edge.pins().stream().filter(pin -> !(pin instanceof Pin.Text))
                        .forEach(pin -> main.ifPresent(value -> mains.add(new Move(pin, value))));
            }
            moves.version(pom, version.nextSnapshot());
            // Every goal before the parent moves: once it names a snapshot, no goal can resolve it.
            AfterRelease.set(runner, moves, config, module, pom, version);
            moveAll(moves, mains);
        }

        /** Each dependent this run does not release follows {@code module} to its next snapshot; never fatal. */
        private void follow(Module module, Version version) {
            String next = version.nextSnapshot();
            for (Edge edge : graph.dependents(module)) {
                Module dependent = edge.downstream();
                List<Move> pins = edge.pins().stream().filter(pin -> !(pin instanceof Pin.Text))
                        .map(pin -> new Move(pin, next)).toList();
                if (released.containsKey(dependent) || pins.isEmpty() || pomOf(dependent).isEmpty()) {
                    continue;
                }
                Path dir = dependent.dir().dir();
                if (!runner.dryRun() && !Git.branch(dir).equals(Optional.of(config.branch()))) {
                    runner.say("    " + dependent + " is not on " + config.branch() + ": its pin of " + module
                            + " stays");
                    continue;
                }
                // Its commit and push must carry the pin only: never the author's own work.
                if (!runner.dryRun() && (Git.changed(dir) || !Git.run(dir, "rev-list", "origin/" + config.branch()
                        + "..HEAD").out().isBlank())) {
                    runner.say("    " + dependent + " has uncommitted or unpushed work: its pin of " + module
                            + " stays");
                    continue;
                }
                try {
                    moveAll(moves, pins);
                    if (commitFiles(runner, dependent, pins, "pin " + module + " " + next)) {
                        must(runner.git(dir, "push", "-q", "origin", config.branch()), dependent + ": the push");
                    }
                    moved.add(dependent);
                } catch (Refusal refusal) {
                    runner.say("    " + dependent + " keeps its pin of " + module + ": " + refusal.getMessage());
                }
            }
        }

        /** {@code upstream}'s version on its branch once this run is done with it. */
        private Optional<String> mainValue(Module upstream) {
            return released.containsKey(upstream) ? Optional.of(released.get(upstream).nextSnapshot())
                    : upstream.version();
        }

        /** Moves each pin, the parent last. */
        static void moveAll(PinMoves moves, List<Move> pins) {
            pins.stream().filter(m -> !(m.pin() instanceof Pin.Parent)).forEach(m -> moves.move(m.pin(), m.value()));
            pins.stream().filter(m -> m.pin() instanceof Pin.Parent).forEach(m -> moves.move(m.pin(), m.value()));
        }

        /** Commits only the files the moves touched; whether there was anything to commit. */
        static boolean commitFiles(Runner runner, Module module, List<Move> pins, String message) {
            Path dir = module.dir().dir();
            List<String> args = new ArrayList<>(List.of("commit", "-q", "-m", message, "--"));
            pins.stream().map(m -> m.pin().file().toAbsolutePath().toString()).distinct().forEach(args::add);
            List<String> status = new ArrayList<>(List.of("status", "--porcelain", "--"));
            status.addAll(args.subList(5, args.size()));
            if (!runner.dryRun() && Git.run(dir, status.toArray(String[]::new)).out().isBlank()) {
                return false;
            }
            must(runner.git(dir, args.toArray(String[]::new)), module + ": the commit");
            return true;
        }

        /**
         * What a module's tree held that is not the release's when a commit's own work began.
         *
         * @param untracked the files git did not track: an editor's, a build's, another step's
         * @param edited    the tracked files somebody changed since the run found the tree clean
         */
        private record Others(Set<String> untracked, Set<String> edited) {
        }

        /**
         * What {@code module}'s tree holds of somebody else's, read before a commit's own work changes any file.
         * An edit is left out of the commit, which so holds what was built at its pins; one in a file the commit
         * must write itself ({@code written}, or any pom) cannot be told from the release's own, and is refused.
         *
         * @param entry how far the run got: when it stopped inside this very work, the files it recorded are its own,
         *              and so are those the commit must write, which a kill leaves changed and not recorded
         */
        private Others others(Entry entry, Module module, Set<Path> written) {
            Path dir = module.dir().dir();
            if (runner.dryRun()) {
                return new Others(Git.untracked(dir), Set.of());
            }
            Set<Path> own = written.stream().map(file -> file.toAbsolutePath().normalize())
                    .collect(Collectors.toSet());
            Set<String> edited = new LinkedHashSet<>(Git.edited(dir));
            Set<String> untracked = new LinkedHashSet<>(Git.untracked(dir));
            if (entry.halfDone()) {
                edited.removeAll(entry.files());
                untracked.removeAll(entry.files());
            }
            List<String> clash = edited.stream().filter(file -> Path.of(file).endsWith("pom.xml")
                    || own.contains(dir.resolve(file).toAbsolutePath().normalize())).toList();
            if (entry.halfDone()) {
                if (!clash.isEmpty()) {
                    runner.say("    " + module + ": takes " + String.join(", ", clash)
                            + " as the stopped run's, which writes there");
                    clash.forEach(edited::remove);
                }
                Set<String> unknown = new LinkedHashSet<>(edited);
                unknown.addAll(untracked);
                // A step may write any file: left out, a killed step's work would be missing under a final tag.
                if (entry.stage() == Stage.COMMITTING && !unknown.isEmpty()
                        && steps.any(StepPoint.BEFORE_RELEASE_COMMIT, module)) {
                    throw new Refusal(module + " holds " + String.join(", ", unknown) + ", which may be the stopped "
                            + "step's or somebody's\n     Commit, stash, move or undo them (the step runs again), "
                            + "then: sluice resume");
                }
            } else if (!clash.isEmpty()) {
                throw new Refusal("edited during the run: " + module + " has uncommitted changes in "
                        + String.join(", ", clash) + ", which the release writes too\n     Commit or stash them, "
                        + "then: sluice resume");
            }
            if (!edited.isEmpty()) {
                runner.say("    " + module + ": leaves out " + String.join(", ", edited)
                        + ", edited since the run began");
            }
            if (entry.halfDone() && !untracked.isEmpty()) {
                runner.say("    " + module + ": leaves out " + String.join(", ", untracked)
                        + ", not tracked, and not recorded as the stopped run's");
            }
            return new Others(untracked, edited);
        }

        /**
         * Commits what the release changed, and nothing of the {@code others}': each tracked file it edited, and
         * each file its steps created, which is named, since the push publishes it.
         */
        private void commit(Module module, String message, Others others) {
            Path dir = module.dir().dir();
            List<String> created = Git.untracked(dir).stream().filter(f -> !others.untracked().contains(f)).toList();
            if (!created.isEmpty()) {
                runner.say("    " + module + ": adds " + String.join(", ", created) + ", created by this commit's steps");
                List<String> add = new ArrayList<>(List.of("add", "--"));
                add.addAll(created);
                must(runner.git(dir, add.toArray(String[]::new)), module + ": staging");
            }
            List<String> args = new ArrayList<>(List.of("commit", "-q", "-m", message));
            if (!runner.dryRun()) {
                List<String> files = Git.edited(dir).stream().filter(f -> !others.edited().contains(f)).toList();
                if (files.isEmpty()) {
                    runner.say("    " + module + ": nothing to commit");
                    return;
                }
                // By path: what somebody staged meanwhile stays staged, and out.
                args.add("--");
                args.addAll(files);
            }
            must(runner.git(dir, args.toArray(String[]::new)), module + ": the commit");
        }

        private Optional<Path> pomOf(Module module) {
            return module.kind() == Module.Kind.MAVEN ? module.pom().map(pom -> pom.file()) : Optional.empty();
        }

        private Stage reach(int at, Stage stage, String detail) {
            entries.set(at, entries.get(at).at(stage, detail));
            events.accept(new Event.Reached(module(entries.get(at).module()), stage));
            save(ReleaseState.Status.RUNNING);
            return stage;
        }

        private void save(ReleaseState.Status status) {
            base.ifPresent(b -> StateFile.write(sibling(b, ".json"), new ReleaseState(status, entries)));
        }

        private void stopIfAsked() {
            if (runner.stopping()) {
                throw new Refusal("stopped by the operator");
            }
        }

        private Module module(String name) {
            return graph.modules().stream().filter(m -> m.name().equals(name)).findFirst().orElseThrow();
        }

        private String title() {
            return "Release " + entries.stream().map(e -> e.module() + " " + e.version())
                    .collect(Collectors.joining(", "));
        }

        private static Path sibling(Path base, String extension) {
            return base.resolveSibling(base.getFileName() + extension);
        }

        private static void must(Proc.Result result, String what) {
            if (!result.ok()) {
                throw new Refusal(what + " failed (exit " + result.exit() + ")\n     " + result.out().strip());
            }
        }
    }
}
