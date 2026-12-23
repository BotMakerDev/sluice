// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice;

import com.botmaker.sluice.model.Coordinate;
import com.botmaker.sluice.model.Pin;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinMovesTest {

    @TempDir
    Path tmp;

    @Test
    void eachPinKindMovedByItsGoal() {
        List<String> said = new ArrayList<>();
        PinMoves moves = new PinMoves(new Runner(true, said::add), List.of("-o"));
        Path pom = tmp.resolve("pom.xml");

        moves.version(pom, "1.2.3");
        moves.move(new Pin.Property(pom, "a.version"), "v1.0.0");
        moves.move(new Pin.Literal(pom, new Coordinate("g", "a")), "v1.0.0");
        moves.move(new Pin.Parent(pom), "2.0.0");
        moves.move(new Pin.Text(tmp.resolve("V.java"), Pattern.compile("V = \"([^\"]+)\""), Spelling.VERSION), "1.0.0");

        assertEquals(5, said.size(), String.join("\n", said));
        assertTrue(said.get(0).contains("mvn -B -q -o -f " + Runner.quoted(pom.toString()) + " " + PinMoves.PLUGIN
                + ":set -DnewVersion=1.2.3 -DgenerateBackupPoms=false"), said.get(0));
        assertTrue(said.get(1).contains(":set-property -Dproperty=a.version -DnewVersion=v1.0.0"), said.get(1));
        assertTrue(said.get(2).contains(":use-dep-version -Dincludes=g:a -DdepVersion=v1.0.0 -DforceVersion=true"),
                said.get(2));
        assertTrue(said.get(3).contains("$ replace") && said.get(3).contains("<parent>"), said.get(3));
        assertTrue(said.get(4).contains("$ replace group 1"), said.get(4));
    }

    /**
     * Maven's goal reads the umbrella's pom above the module's, and would move the {@code <parent>} of every other
     * repository that names it: an edit the release then takes for somebody's, and stops at.
     */
    @Test
    @Tag("slow")
    void aParentPomsVersionLeavesTheReposThatNameItAlone() throws IOException {
        Files.writeString(tmp.resolve("pom.xml"), project("<groupId>g</groupId><artifactId>umbrella</artifactId>"
                + "<version>1</version><packaging>pom</packaging>"
                + "<modules><module>parent</module><module>child</module></modules>"));
        Path parent = Files.createDirectories(tmp.resolve("parent")).resolve("pom.xml");
        Files.writeString(parent, project("<groupId>g</groupId><artifactId>parent</artifactId>"
                + "<version>0.1.0-SNAPSHOT</version><packaging>pom</packaging>"));
        Path child = Files.createDirectories(tmp.resolve("child")).resolve("pom.xml");
        String before = project("<parent><groupId>g</groupId><artifactId>parent</artifactId>"
                + "<version>0.1.0-SNAPSHOT</version><relativePath>../parent/pom.xml</relativePath></parent>"
                + "<artifactId>child</artifactId><version>5</version>");
        Files.writeString(child, before);

        new PinMoves(new Runner(false, line -> { }), List.of()).version(parent, "0.1.0");

        assertTrue(Files.readString(parent).contains("<version>0.1.0</version>"), Files.readString(parent));
        assertEquals(before, Files.readString(child));
    }

    /** A repository's own modules name its pom as their parent, and move with it. */
    @Test
    @Tag("slow")
    void aMultiModulePomsVersionMovesItsModules() throws IOException {
        Path pom = tmp.resolve("pom.xml");
        Files.writeString(pom, project("<groupId>g</groupId><artifactId>repo</artifactId>"
                + "<version>0.1.0-SNAPSHOT</version><packaging>pom</packaging><modules><module>lib</module></modules>"));
        Path lib = Files.createDirectories(tmp.resolve("lib")).resolve("pom.xml");
        Files.writeString(lib, project("<parent><groupId>g</groupId><artifactId>repo</artifactId>"
                + "<version>0.1.0-SNAPSHOT</version></parent><artifactId>lib</artifactId>"));

        new PinMoves(new Runner(false, line -> { }), List.of()).version(pom, "0.1.0");

        assertTrue(Files.readString(lib).contains("<version>0.1.0</version></parent>"), Files.readString(lib));
    }

    private static String project(String body) {
        return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>" + body
                + "</project>\n";
    }

    @Test
    void everyPluginRunSortsWithTheLegacySortOnce() {
        assertEquals(Map.of("MAVEN_OPTS", PinMoves.LEGACY_SORT), PinMoves.mavenEnv(Optional.empty()));
        assertEquals(Map.of("MAVEN_OPTS", "-Xmx1g " + PinMoves.LEGACY_SORT), PinMoves.mavenEnv(Optional.of(" -Xmx1g ")));
        assertEquals(Map.of("MAVEN_OPTS", "-Xmx1g " + PinMoves.LEGACY_SORT),
                PinMoves.mavenEnv(Optional.of("-Xmx1g " + PinMoves.LEGACY_SORT)));
    }

    @Test
    void parentAndTextMovedAsTextAndReadBack() throws IOException {
        Path pom = tmp.resolve("pom.xml");
        Files.writeString(pom, "<project><parent><groupId>g</groupId><artifactId>p</artifactId>\n"
                + "  <version>1.0.0-SNAPSHOT</version></parent><artifactId>b</artifactId>"
                + "<version>0.1.0</version></project>\n");
        Path text = tmp.resolve("V.java");
        Files.writeString(text, "String V = \"1.0.0\"; // V = \"keep\"\n");
        PinMoves moves = new PinMoves(new Runner(false, line -> { }), List.of());

        moves.move(new Pin.Parent(pom), "v1.0.0");
        moves.move(new Pin.Text(text, Pattern.compile("V = \"([^\"]+)\""), Spelling.VERSION), "1.1.0");

        assertTrue(Files.readString(pom).contains("<version>v1.0.0</version></parent>"), Files.readString(pom));
        assertTrue(Files.readString(pom).contains("<version>0.1.0</version></project>"), Files.readString(pom));
        assertEquals("String V = \"1.1.0\"; // V = \"keep\"\n", Files.readString(text));
    }

    @Test
    void textPinThatMatchesNothingRefused() throws IOException {
        Path text = tmp.resolve("V.java");
        Files.writeString(text, "nothing here\n");
        PinMoves moves = new PinMoves(new Runner(false, line -> { }), List.of());

        assertThrows(Refusal.class,
                () -> moves.move(new Pin.Text(text, Pattern.compile("V = \"([^\"]+)\""), Spelling.VERSION), "1"));
    }
}
