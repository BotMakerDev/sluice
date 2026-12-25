// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.model;

import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.config.Config;
import com.botmaker.sluice.testing.PlainUmbrella;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.botmaker.sluice.testing.PlainUmbrella.dep;
import static com.botmaker.sluice.testing.PlainUmbrella.pom;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinsTest {

    @TempDir
    Path tmp;

    private Edge onlyEdge(PlainUmbrella umbrella) {
        List<Edge> edges = Graph.build(umbrella.layout(), Config.defaults()).edges();
        assertEquals(1, edges.size(), edges.toString());
        return edges.getFirst();
    }

    private Path pomOf(String module) {
        return tmp.resolve(module).resolve("pom.xml").toAbsolutePath().normalize();
    }

    @Test
    void propertyPinFound() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "1.0.0-SNAPSHOT",
                        "  <properties><a.version>1.0.0-SNAPSHOT</a.version></properties>\n"
                                + dep("a", "${a.version}")));

        Edge edge = onlyEdge(umbrella);

        assertEquals("a", edge.upstream().name());
        assertEquals("b", edge.downstream().name());
        assertEquals(List.of(new Pin.Property(pomOf("b"), "a.version")), edge.pins());
    }

    @Test
    void pinOnAMavenModuleOfAModuleFound() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .module("a", pom("a", "1.0.0-SNAPSHOT", "  <packaging>pom</packaging>\n"
                        + "  <modules><module>a-plugin</module><module>nested</module></modules>\n"))
                .file("a/a-plugin/pom.xml", pom("a-plugin", "1.0.0-SNAPSHOT", ""))
                .file("a/nested/pom.xml", pom("nested", "1.0.0-SNAPSHOT",
                        "  <packaging>pom</packaging>\n  <modules><module>deep</module></modules>\n"))
                .file("a/nested/deep/pom.xml", pom("deep", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "1.0.0-SNAPSHOT",
                        "  <properties><plugin.version>1.0.0-SNAPSHOT</plugin.version></properties>\n"
                                + dep("a-plugin", "${plugin.version}")))
                .module("c", pom("c", "1.0.0-SNAPSHOT", dep("deep", "1.0.0-SNAPSHOT")));

        List<Edge> edges = Graph.build(umbrella.layout(), Config.defaults()).edges();

        assertEquals(2, edges.size(), edges.toString());
        Edge plugin = edges.stream().filter(e -> e.downstream().name().equals("b")).findFirst().orElseThrow();
        assertEquals("a", plugin.upstream().name());
        assertEquals(List.of(new Pin.Property(pomOf("b"), "plugin.version")), plugin.pins());
        Edge deep = edges.stream().filter(e -> e.downstream().name().equals("c")).findFirst().orElseThrow();
        assertEquals("a", deep.upstream().name());
        assertEquals(List.of(new Pin.Literal(pomOf("c"), new Coordinate("g", "deep"))), deep.pins());
    }

    @Test
    void literalPinFound() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "1.0.0-SNAPSHOT", dep("a", "1.0.0-SNAPSHOT")));

        assertEquals(List.of(new Pin.Literal(pomOf("b"), new Coordinate("g", "a"))), onlyEdge(umbrella).pins());
    }

    /** {@code b} with one Maven module, {@code b/part}, whose pom is {@code part}. */
    private PlainUmbrella withPart(String part) {
        return new PlainUmbrella(tmp)
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "1.0.0-SNAPSHOT", "  <packaging>pom</packaging>\n"
                        + "  <properties><a.version>1.0.0-SNAPSHOT</a.version></properties>\n"
                        + "  <modules><module>part</module></modules>\n" + dep("a", "${a.version}")))
                .file("b/part/pom.xml", part);
    }

    private void refusedNamingThePart(PlainUmbrella umbrella) {
        Refusal refusal = assertThrows(Refusal.class, () -> Graph.build(umbrella.layout(), Config.defaults()));
        assertTrue(refusal.getMessage().startsWith(tmp.resolve("b/part/pom.xml").toAbsolutePath().normalize()
                + ": "), refusal.getMessage());
    }

    @Test
    void aMavenModuleGivingAnUpstreamsVersionItselfRefused() {
        refusedNamingThePart(withPart(pom("part", "1.0.0-SNAPSHOT", dep("a", "1.0.0-SNAPSHOT"))));
    }

    @Test
    void aMavenModulePinningAnUpstreamByItsOwnPropertyRefused() {
        refusedNamingThePart(withPart(pom("part", "1.0.0-SNAPSHOT",
                "  <properties><own.version>1.0.0-SNAPSHOT</own.version></properties>\n"
                        + dep("a", "${own.version}"))));
    }

    @Test
    void aMavenModuleGivingAnUpstreamItsOwnVersionRefused() {
        refusedNamingThePart(withPart(pom("part", "1.0.0-SNAPSHOT", dep("a", "${project.version}"))));
    }

    @Test
    void aMavenModuleWhoseParentIsAnUpstreamRefused() {
        refusedNamingThePart(withPart("<project><modelVersion>4.0.0</modelVersion>"
                + "<parent><groupId>g</groupId><artifactId>a</artifactId><version>1.0.0-SNAPSHOT</version>"
                + "<relativePath/></parent><artifactId>part</artifactId></project>"));
    }

    /** The version its module's root pom gives, or its own module's, is moved with the root pom. */
    @Test
    void aMavenModuleTakingItsVersionsFromItsModuleIsLeftAlone() {
        PlainUmbrella umbrella = withPart("<project><modelVersion>4.0.0</modelVersion>"
                + "<parent><groupId>g</groupId><artifactId>b</artifactId><version>1.0.0-SNAPSHOT</version></parent>"
                + "<artifactId>part</artifactId><dependencies>"
                + "<dependency><groupId>g</groupId><artifactId>a</artifactId><version>${a.version}</version></dependency>"
                + "<dependency><groupId>g</groupId><artifactId>b</artifactId><version>${project.version}</version>"
                + "</dependency></dependencies></project>");

        assertEquals(List.of(new Pin.Property(pomOf("b"), "a.version")), onlyEdge(umbrella).pins());
    }

    private static String copied(String artifactId, String version) {
        return "  <build><plugins><plugin><artifactId>maven-dependency-plugin</artifactId><executions><execution>"
                + "<configuration><artifactItems><artifactItem><groupId>g</groupId><artifactId>" + artifactId
                + "</artifactId><version>" + version + "</version><type>zip</type></artifactItem></artifactItems>"
                + "</configuration></execution></executions></plugin></plugins></build>\n";
    }

    @Test
    void artifactItemPropertyPinFound() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "1.0.0-SNAPSHOT",
                        "  <properties><a.version>1.0.0-SNAPSHOT</a.version></properties>\n"
                                + copied("a", "${a.version}")));

        Edge edge = onlyEdge(umbrella);

        assertEquals("a", edge.upstream().name());
        assertEquals(List.of(new Pin.Property(pomOf("b"), "a.version")), edge.pins());
        assertTrue(edge.why().contains("an artifact a plugin copies"), edge.why());
    }

    @Test
    void artifactItemLiteralRefused() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "1.0.0-SNAPSHOT", copied("a", "1.0.0-SNAPSHOT")));

        Refusal refusal = assertThrows(Refusal.class, () -> Graph.build(umbrella.layout(), Config.defaults()));
        assertTrue(refusal.getMessage().contains("${property}"), refusal.getMessage());
    }

    @Test
    void parentPinFound() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .module("parent", pom("parent", "1.0.0-SNAPSHOT", "  <packaging>pom</packaging>\n"))
                .module("child", "<project><modelVersion>4.0.0</modelVersion>"
                        + "<parent><groupId>g</groupId><artifactId>parent</artifactId><version>1.0.0-SNAPSHOT</version>"
                        + "<relativePath>../parent/pom.xml</relativePath></parent>"
                        + "<artifactId>child</artifactId><version>2.0.0-SNAPSHOT</version></project>");

        Edge edge = onlyEdge(umbrella);

        assertEquals("parent", edge.upstream().name());
        assertEquals(List.of(new Pin.Parent(pomOf("child"))), edge.pins());
    }

    @Test
    void propertyDeclaredInParentIsMovedThere() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", "<project><modelVersion>4.0.0</modelVersion>"
                        + "<parent><groupId>g</groupId><artifactId>b-parent</artifactId><version>1</version>"
                        + "<relativePath>build/pom.xml</relativePath></parent>"
                        + "<artifactId>b</artifactId><version>1.0.0-SNAPSHOT</version>"
                        + dep("a", "${a.version}") + "</project>")
                .file("b/build/pom.xml", pom("b-parent", "1",
                        "  <packaging>pom</packaging>\n  <properties><a.version>1.0.0</a.version></properties>\n"));

        Edge edge = onlyEdge(umbrella);

        Path parent = tmp.resolve("b/build/pom.xml").toAbsolutePath().normalize();
        assertEquals(List.of(new Pin.Property(parent, "a.version")), edge.pins());
    }

    @Test
    void propertyDeclaredOutsideEveryModuleRefused() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .file("pom.xml", pom("root", "1", "  <properties><a.version>1.0.0</a.version></properties>\n"))
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("b", "<project><modelVersion>4.0.0</modelVersion>"
                        + "<parent><groupId>g</groupId><artifactId>root</artifactId><version>1</version></parent>"
                        + "<artifactId>b</artifactId><version>1.0.0-SNAPSHOT</version>"
                        + dep("a", "${a.version}") + "</project>");

        Refusal refusal = assertThrows(Refusal.class, () -> Graph.build(umbrella.layout(), Config.defaults()));

        assertTrue(refusal.getMessage().contains("in no module"), refusal.getMessage());
    }

    @Test
    void onePropertyPinningTwoUpstreamsRefused() {
        PlainUmbrella umbrella = new PlainUmbrella(tmp)
                .module("a", pom("a", "1.0.0-SNAPSHOT", ""))
                .module("c", pom("c", "1.0.0-SNAPSHOT", ""))
                .module("b", pom("b", "1.0.0-SNAPSHOT",
                        "  <properties><shared.version>1.0.0</shared.version></properties>\n"
                                + "  <dependencies>"
                                + "<dependency><groupId>g</groupId><artifactId>a</artifactId><version>${shared.version}</version></dependency>"
                                + "<dependency><groupId>g</groupId><artifactId>c</artifactId><version>${shared.version}</version></dependency>"
                                + "</dependencies>\n"));

        Refusal refusal = assertThrows(Refusal.class, () -> Graph.build(umbrella.layout(), Config.defaults()));

        assertTrue(refusal.getMessage().contains("shared.version"), refusal.getMessage());
    }
}
