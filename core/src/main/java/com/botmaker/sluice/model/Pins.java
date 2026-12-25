// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.model;

import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.model.PomFile.Parent;
import com.botmaker.sluice.model.PomFile.Reference;
import com.botmaker.sluice.model.PomFile.Where;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The edges the poms say: every place a module's pom names another module's coordinate, and the pin that moves it.
 * One edge per reference here; {@link Graph} merges them.
 */
final class Pins {

    /** A version that is exactly one property. */
    private static final Pattern PROPERTY = Pattern.compile("^\\$\\{([^}]+)}$");

    private final List<Module> modules;
    private final Map<Path, PomFile> read = new LinkedHashMap<>();
    /** Every coordinate a module releases: its pom's, and each of its Maven modules', nested ones too. */
    private final Map<Coordinate, Module> released = new LinkedHashMap<>();

    private Pins(List<Module> modules) {
        this.modules = modules;
        modules.forEach(m -> m.pom().ifPresent(p -> read.put(p.file(), p)));
        modules.forEach(m -> m.pom().ifPresent(p -> releases(m, p, new HashSet<>())));
    }

    private void releases(Module module, PomFile pom, Set<Path> seen) {
        if (!seen.add(pom.file())) {
            return;
        }
        released.putIfAbsent(pom.coordinate(), module);
        for (Path child : PomReader.modules(pom.file())) {
            if (Files.isRegularFile(child)) {
                readOnce(child).ifPresent(childPom -> releases(module, childPom, seen));
            }
        }
    }

    /** Every edge {@code modules}' poms say, in the order found. */
    static List<Edge> of(List<Module> modules) {
        Pins pins = new Pins(modules);
        pins.refuseSharedProperties();
        List<Edge> edges = new ArrayList<>();
        for (Module down : modules) {
            down.pom().ifPresent(pom -> pins.edges(down, pom, edges));
            down.pom().ifPresent(pom -> pins.refuseOwnVersions(down, pom, new HashSet<>(Set.of(pom.file()))));
        }
        return edges;
    }

    /**
     * An edge is read from a module's root pom, and a release moves only that one: a Maven module under it that
     * gives another module's version itself would keep building against the old one.
     *
     * @param pom the pom whose Maven modules are looked at, and theirs
     */
    private void refuseOwnVersions(Module down, PomFile pom, Set<Path> seen) {
        for (Path file : PomReader.modules(pom.file())) {
            Optional<PomFile> read = Files.isRegularFile(file) && seen.add(file) ? readOnce(file) : Optional.empty();
            if (read.isEmpty()) {
                continue;
            }
            PomFile child = read.get();
            child.parent().flatMap(parent -> byCoordinate(parent.coordinate())).filter(up -> up != down)
                    .ifPresent(up -> {
                        throw new Refusal(child.file() + ": its parent is " + up + "; sluice moves a parent's version "
                                + "only in " + root(down) + ": name that parent there, and that pom here");
                    });
            for (Reference reference : child.references()) {
                byCoordinate(reference.coordinate()).filter(up -> up != down)
                        .filter(up -> reference.version().filter(version -> own(down, child, version)).isPresent())
                        .ifPresent(up -> {
                            throw new Refusal(child.file() + ": " + reference.where().spelling() + " on " + up
                                    + " has the version " + reference.version().get() + "; sluice moves only the "
                                    + "versions in " + root(down) + ": give it there, as a property or in "
                                    + "dependencyManagement");
                        });
            }
            refuseOwnVersions(down, child, seen);
        }
    }

    /** Whether {@code version}, given in {@code child}, is one the root pom of {@code down} does not give. */
    private boolean own(Module down, PomFile child, String version) {
        Matcher property = PROPERTY.matcher(version);
        // ${project.version} is the child's own version, never the upstream's.
        if (!property.matches() || mavens(property.group(1))) {
            return true;
        }
        return declaring(child, property.group(1)).map(PomFile::file)
                .filter(file -> !file.equals(root(down)) && owner(file).filter(down::equals).isPresent()).isPresent();
    }

    /** Whether {@code property} is one Maven sets itself. */
    private static boolean mavens(String property) {
        return property.startsWith("project.") || property.startsWith("pom.");
    }

    /** The one pom of {@code module} a release moves versions in. */
    private static Path root(Module module) {
        return module.pom().orElseThrow().file();
    }

    private void edges(Module down, PomFile pom, List<Edge> into) {
        pom.parent().ifPresent(parent -> byCoordinate(parent.coordinate()).filter(up -> up != down)
                .ifPresent(up -> into.add(new Edge(up, down, List.of(new Pin.Parent(pom.file())), "its parent"))));
        for (Reference reference : pom.references()) {
            Optional<Module> found = byCoordinate(reference.coordinate()).filter(up -> up != down);
            if (found.isEmpty()) {
                continue;
            }
            Module up = found.get();
            String where = reference.where().spelling();
            if (reference.version().isEmpty()) {
                into.add(new Edge(up, down, List.of(), where + ", its version from its parent"));
                continue;
            }
            String version = reference.version().get();
            Matcher property = PROPERTY.matcher(version);
            if (property.matches()) {
                into.add(propertyEdge(up, down, pom, property.group(1), where));
            } else if (version.contains("${")) {
                throw new Refusal(pom.file() + ": " + where + " on " + up + " has the version " + version
                        + "; sluice moves a literal version or exactly one ${property}");
            } else if (reference.where() == Where.ARTIFACT_ITEM) {
                // use-dep-version moves a dependency's version, never one in a plugin's configuration.
                throw new Refusal(pom.file() + ": " + where + " on " + up + " has the literal version " + version
                        + "; sluice moves an artifact item's version only through one ${property}");
            } else {
                into.add(new Edge(up, down, List.of(new Pin.Literal(pom.file(), reference.coordinate())), where));
            }
        }
    }

    private Edge propertyEdge(Module up, Module down, PomFile pom, String name, String where) {
        if (mavens(name)) {
            throw new Refusal(pom.file() + ": " + where + " on " + up + " has the version ${" + name
                    + "}, a property Maven sets itself; sluice moves a literal version or a declared property");
        }
        PomFile declaring = declaring(pom, name).orElseThrow(() -> new Refusal(pom.file() + ": " + where + " on "
                + up + " has the version ${" + name + "}, which no pom of the project declares"));
        Optional<Module> owner = owner(declaring.file());
        if (owner.isEmpty()) {
            throw new Refusal(pom.file() + ": " + where + " on " + up + " has the version ${" + name
                    + "}, declared in " + declaring.file() + ", which is in no module sluice releases");
        }
        if (owner.get() != down) {
            return new Edge(up, down, List.of(), where + ", its version ${" + name + "} from " + owner.get());
        }
        return new Edge(up, down, List.of(new Pin.Property(declaring.file(), name)), where);
    }

    /**
     * A property pinning a module must pin nothing else: moving it to the module's release would move the other
     * coordinate too.
     */
    private void refuseSharedProperties() {
        Map<Pin.Property, Set<Coordinate>> uses = new LinkedHashMap<>();
        for (PomFile pom : modules.stream().flatMap(m -> m.pom().stream()).toList()) {
            for (Reference reference : pom.references()) {
                Matcher property = PROPERTY.matcher(reference.version().orElse(""));
                if (property.matches()) {
                    String name = property.group(1);
                    declaring(pom, name).ifPresent(d -> uses.computeIfAbsent(new Pin.Property(d.file(), name),
                            k -> new LinkedHashSet<>()).add(reference.coordinate()));
                }
            }
        }
        uses.forEach((property, coordinates) -> {
            if (coordinates.size() > 1 && coordinates.stream().anyMatch(c -> byCoordinate(c).isPresent())) {
                throw new Refusal(property.pom() + ": the property " + property.name() + " is the version of "
                        + coordinates.stream().map(Coordinate::toString).toList()
                        + "; give each module its own property, so its release moves only it");
            }
        });
    }

    /** The pom declaring {@code name} for {@code pom}: itself, else up its parents. */
    private Optional<PomFile> declaring(PomFile pom, String name) {
        Set<Path> seen = new HashSet<>();
        Optional<PomFile> current = Optional.of(pom);
        while (current.isPresent() && seen.add(current.get().file())) {
            PomFile here = current.get();
            if (here.properties().containsKey(name)) {
                return current;
            }
            current = here.parent().flatMap(parent -> parentPom(here, parent));
        }
        return Optional.empty();
    }

    /** The parent beside the pom when its coordinate matches, else the module that has it. */
    private Optional<PomFile> parentPom(PomFile child, Parent parent) {
        Optional<PomFile> beside = parent.file(child.file()).filter(Files::isRegularFile).flatMap(this::readOnce)
                .filter(p -> p.coordinate().equals(parent.coordinate()));
        return beside.or(() -> byCoordinate(parent.coordinate()).flatMap(Module::pom));
    }

    /** The pom at {@code file}, read once; empty when it is not one, as a stray file at a relativePath may be. */
    private Optional<PomFile> readOnce(Path file) {
        if (!read.containsKey(file)) {
            try {
                read.put(file, PomReader.read(file));
            } catch (Refusal notAPom) {
                return Optional.empty();
            }
        }
        return Optional.of(read.get(file));
    }

    /** The module releasing {@code coordinate}: its own pom's, or one of its Maven modules'. */
    private Optional<Module> byCoordinate(Coordinate coordinate) {
        return Optional.ofNullable(released.get(coordinate));
    }

    /** The module whose directory holds {@code file}. */
    private Optional<Module> owner(Path file) {
        return Graph.owner(modules, file);
    }
}
