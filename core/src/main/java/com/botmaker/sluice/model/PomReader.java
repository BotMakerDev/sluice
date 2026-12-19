// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.model;

import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.model.PomFile.Parent;
import com.botmaker.sluice.model.PomFile.Reference;
import com.botmaker.sluice.model.PomFile.Where;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Reads a pom's raw text through the JDK's DOM: its coordinate, parent, properties and every versioned coordinate
 * it names (dependencies, managed dependencies, plugins and their dependencies, in {@code <build>} and its
 * {@code <pluginManagement>}). Profiles are not read: a pin inside one is not one sluice moves.
 */
public final class PomReader {

    /** The groupId Maven gives a plugin that names none. */
    static final String DEFAULT_PLUGIN_GROUP = "org.apache.maven.plugins";

    /** The spellings of a pom's own groupId. */
    static final Set<String> OWN_GROUP = Set.of("${project.groupId}", "${pom.groupId}");

    private PomReader() {
    }

    /** The pom at {@code pom}, refused when it is not a readable pom. */
    public static PomFile read(Path pom) {
        Path file = pom.toAbsolutePath().normalize();
        return read(file, parse(file, new InputSource(file.toUri().toString())));
    }

    /** {@code text} read as the pom {@code pom} was at another commit: what a tag holds of it. */
    public static PomFile read(Path pom, String text) {
        Path file = pom.toAbsolutePath().normalize();
        return read(file, parse(file, text));
    }

    /**
     * The urls of the repositories {@code pom} declares itself, outside any profile, without a trailing slash.
     * An unreadable pom declares none.
     */
    public static List<String> repositories(Path pom) {
        Path file = pom.toAbsolutePath().normalize();
        try {
            Element project = parse(file, new InputSource(file.toUri().toString()));
            return child(project, "repositories").map(PomReader::children).orElse(List.of()).stream()
                    .map(repository -> text(repository, "url"))
                    .flatMap(Optional::stream)
                    .map(PomReader::withoutSlash)
                    .toList();
        } catch (Refusal unreadable) {
            return List.of();
        }
    }

    /**
     * The poms of the modules {@code pom}'s {@code <modules>} lists, outside any profile, each a directory's
     * {@code pom.xml} or the file named. An unreadable pom lists none.
     */
    public static List<Path> modules(Path pom) {
        Path file = pom.toAbsolutePath().normalize();
        try {
            Element project = parse(file, new InputSource(file.toUri().toString()));
            return child(project, "modules").map(PomReader::children).orElse(List.of()).stream()
                    .map(module -> module.getTextContent().strip())
                    .filter(name -> !name.isEmpty())
                    .map(name -> file.getParent().resolve(name).normalize())
                    .map(path -> Files.isDirectory(path) ? path.resolve("pom.xml") : path)
                    .toList();
        } catch (Refusal unreadable) {
            return List.of();
        }
    }

    /** A repository's url as two spellings of it compare equal. */
    public static String withoutSlash(String url) {
        String stripped = url.strip();
        return stripped.endsWith("/") ? stripped.substring(0, stripped.length() - 1) : stripped;
    }

    /** The root element of {@code text}, a byte-order mark before it left out. */
    static Element parse(Path file, String text) {
        return parse(file, new InputSource(new StringReader(text.startsWith("﻿") ? text.substring(1) : text)));
    }

    private static PomFile read(Path file, Element project) {
        if (!"project".equals(name(project))) {
            throw new Refusal(file + ": not a pom, its root element is <" + name(project) + ">");
        }
        Optional<Parent> parent = child(project, "parent").map(p -> new Parent(
                new Coordinate(text(p, "groupId").orElse(""), text(p, "artifactId").orElse("")),
                text(p, "version").orElse(""),
                child(p, "relativePath").map(r -> r.getTextContent().strip()).orElse(Parent.DEFAULT_PATH)));
        String groupId = text(project, "groupId")
                .or(() -> parent.map(p -> p.coordinate().groupId()))
                .orElseThrow(() -> new Refusal(file + ": no <groupId>, and no <parent> to inherit one from"));
        String artifactId = text(project, "artifactId")
                .orElseThrow(() -> new Refusal(file + ": no <artifactId>"));

        List<Reference> found = new ArrayList<>();
        child(project, "dependencies").ifPresent(d -> dependencies(d, Where.DEPENDENCY, found));
        child(project, "dependencyManagement").flatMap(m -> child(m, "dependencies"))
                .ifPresent(d -> dependencies(d, Where.MANAGED, found));
        child(project, "build").ifPresent(build -> {
            child(build, "plugins").ifPresent(p -> plugins(p, found));
            child(build, "pluginManagement").flatMap(m -> child(m, "plugins")).ifPresent(p -> plugins(p, found));
        });
        // A sibling named by ${project.groupId} is still a sibling: only the groupId is resolved, never a version.
        List<Reference> references = found.stream().map(r -> OWN_GROUP.contains(r.coordinate().groupId())
                ? new Reference(new Coordinate(groupId, r.coordinate().artifactId()), r.version(), r.where())
                : r).toList();

        Map<String, String> properties = new LinkedHashMap<>();
        child(project, "properties").ifPresent(p -> children(p).forEach(e -> properties.put(name(e), e.getTextContent().strip())));
        return new PomFile(file, new Coordinate(groupId, artifactId), text(project, "version"), parent, references,
                properties);
    }

    private static void dependencies(Element list, Where where, List<Reference> into) {
        for (Element dependency : children(list)) {
            if ("dependency".equals(name(dependency))) {
                Where as = where == Where.MANAGED && text(dependency, "scope").filter("import"::equals).isPresent()
                        ? Where.IMPORTED : where;
                into.add(new Reference(new Coordinate(text(dependency, "groupId").orElse(""),
                        text(dependency, "artifactId").orElse("")), text(dependency, "version"), as));
            }
        }
    }

    private static void plugins(Element list, List<Reference> into) {
        for (Element plugin : children(list)) {
            if (!"plugin".equals(name(plugin))) {
                continue;
            }
            into.add(new Reference(new Coordinate(text(plugin, "groupId").orElse(DEFAULT_PLUGIN_GROUP),
                    text(plugin, "artifactId").orElse("")), text(plugin, "version"), Where.PLUGIN));
            child(plugin, "dependencies").ifPresent(d -> dependencies(d, Where.PLUGIN_DEPENDENCY, into));
            child(plugin, "configuration").ifPresent(c -> artifactItems(c, into));
            child(plugin, "executions").ifPresent(executions -> children(executions).forEach(execution ->
                    child(execution, "configuration").ifPresent(c -> artifactItems(c, into))));
        }
    }

    private static void artifactItems(Element configuration, List<Reference> into) {
        child(configuration, "artifactItems").ifPresent(items -> children(items).stream()
                .filter(item -> "artifactItem".equals(name(item)))
                .forEach(item -> into.add(new Reference(new Coordinate(text(item, "groupId").orElse(""),
                        text(item, "artifactId").orElse("")), text(item, "version"), Where.ARTIFACT_ITEM))));
    }

    /** The root element of {@code source}; {@code file} names it in a refusal. */
    static Element parse(Path file, InputSource source) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(source).getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new Refusal(file + ": not a readable pom (" + e.getMessage() + ")");
        }
    }

    /** The groupId {@code project} has: its own, else its parent's; empty when it has neither. */
    static Optional<String> groupId(Element project) {
        return text(project, "groupId").or(() -> child(project, "parent").flatMap(p -> text(p, "groupId")));
    }

    static String name(Element element) {
        return element.getLocalName() != null ? element.getLocalName() : element.getNodeName();
    }

    static List<Element> children(Element parent) {
        List<Element> elements = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                elements.add(element);
            }
        }
        return elements;
    }

    static Optional<Element> child(Element parent, String name) {
        return children(parent).stream().filter(e -> name.equals(name(e))).findFirst();
    }

    static Optional<String> text(Element parent, String name) {
        return child(parent, name).map(e -> e.getTextContent().strip()).filter(s -> !s.isEmpty());
    }
}
