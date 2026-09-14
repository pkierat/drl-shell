package dev.kierat.drlshell.connector;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.kierat.drlshell.fixtures.CompiledClasses;
import dev.kierat.drlshell.spi.Connector;

/**
 * {@code T-6} of {@code docs/tasks/M18/us-42-us-43.adoc}: a connector jar (or directory - both
 * are valid {@link java.net.URLClassLoader} roots, and this class special-cases neither) can be
 * discovered through a child classloader, and one bad provider must not stop discovery of the
 * rest ({@code Q-7}'s third guard).
 */
class ConnectorDiscoveryTest {

    private static final String SERVICE_FILE = "META-INF/services/dev.kierat.drlshell.spi.Connector";

    @TempDir
    Path tempDir;

    @Test
    void aWellFormedConnectorIsDiscovered() throws Exception {
        Path classes = compileFixtureConnector("com.example.OkConnector", """
                package com.example;
                import java.util.Set;
                import dev.kierat.drlshell.spi.Connector;
                import dev.kierat.drlshell.spi.Engine;
                public final class OkConnector implements Connector {
                    @Override public String name() { return "ok"; }
                    @Override public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY); }
                    @Override public AttachResult attach(String address, Mode mode) {
                        return new AttachResult.Refused("test fixture never attaches for real");
                    }
                }
                """);
        writeServiceFile(classes, "com.example.OkConnector");

        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(List.of(classes));

        assertThat(result).isInstanceOfSatisfying(ConnectorDiscovery.Result.Discovered.class, discovered -> {
            assertThat(discovered.connectors()).extracting(Connector::name).containsExactly("ok");
            assertThat(discovered.skipped()).isEmpty();
        });
    }

    @Test
    void aProviderNamingAClassThatDoesNotExistIsSkippedNotFatal() throws Exception {
        Path classes = compileFixtureConnector("com.example.RealConnector", """
                package com.example;
                import java.util.Set;
                import dev.kierat.drlshell.spi.Connector;
                import dev.kierat.drlshell.spi.Engine;
                public final class RealConnector implements Connector {
                    @Override public String name() { return "real"; }
                    @Override public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY); }
                    @Override public AttachResult attach(String address, Mode mode) {
                        return new AttachResult.Refused("test fixture never attaches for real");
                    }
                }
                """);
        // A provider-configuration line naming a class that was never compiled - the shape a
        // broken/mismatched connector jar takes on this side.
        writeServiceFile(classes, "com.example.RealConnector\ncom.example.DoesNotExist");

        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(List.of(classes));

        assertThat(result).isInstanceOfSatisfying(ConnectorDiscovery.Result.Discovered.class, discovered -> {
            assertThat(discovered.connectors()).extracting(Connector::name).containsExactly("real");
            assertThat(discovered.skipped()).isNotEmpty();
        });
    }

    @Test
    void aPathThatDoesNotExistIsRefusedCleanly() {
        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(List.of(tempDir.resolve("no-such-path")));

        assertThat(result).isInstanceOfSatisfying(ConnectorDiscovery.Result.Refused.class,
                refused -> assertThat(refused.reason()).contains("no such path"));
    }

    @Test
    void aPathWithNoRegisteredConnectorAtAllIsDiscoveredAsEmptyNotRefused() {
        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(List.of(tempDir));

        assertThat(result).isEqualTo(new ConnectorDiscovery.Result.Discovered(List.of(), List.of()));
    }

    @Test
    void everyEntryOnThePathIsSearched() throws Exception {
        Path alpha = compileFixtureConnector("com.example.AlphaConnector", connectorSource("AlphaConnector", "alpha"));
        writeServiceFile(alpha, "com.example.AlphaConnector");
        Path beta = compileFixtureConnector("com.example.BetaConnector", connectorSource("BetaConnector", "beta"));
        writeServiceFile(beta, "com.example.BetaConnector");

        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(List.of(alpha, beta));

        assertThat(result).isInstanceOfSatisfying(ConnectorDiscovery.Result.Discovered.class, discovered ->
                assertThat(discovered.connectors()).extracting(Connector::name).containsExactly("alpha", "beta"));
    }

    /**
     * The entries are one classloader, not one per entry - which is the whole reason a connector
     * may arrive as a jar with its dependencies beside it. The fixture's own {@code name()} is
     * answered by a class compiled into a <em>different</em> entry, so nothing but a single
     * loader over the whole path can satisfy it.
     */
    @Test
    void aConnectorReachesAClassFromAnotherEntryOnTheSamePath() throws Exception {
        Path together = CompiledClasses.intoDirectory(tempDir, "classes-together", List.of(
                new CompiledClasses.Unit("com.example.dep.Greeting", """
                        package com.example.dep;
                        public final class Greeting {
                            public static String text() { return "from-the-sibling-entry"; }
                        }
                        """),
                new CompiledClasses.Unit("com.example.DependentConnector", """
                        package com.example;
                        import java.util.Set;
                        import dev.kierat.drlshell.spi.Connector;
                        import com.example.dep.Greeting;
                        public final class DependentConnector implements Connector {
                            @Override public String name() { return Greeting.text(); }
                            @Override public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY); }
                            @Override public AttachResult attach(String address, Mode mode) {
                                return new AttachResult.Refused("test fixture never attaches for real");
                            }
                        }
                        """)));
        // Split what was compiled together across two entries: the connector on one, the class it
        // needs on the other. Moved rather than compiled apart, so the split is the only thing
        // under test and not the fixture compiler's own classpath.
        Path dependency = Files.createDirectories(tempDir.resolve("classes-dependency"));
        Path moved = dependency.resolve("com/example/dep/Greeting.class");
        Files.createDirectories(moved.getParent());
        Files.move(together.resolve("com/example/dep/Greeting.class"), moved);
        writeServiceFile(together, "com.example.DependentConnector");

        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(List.of(together, dependency));

        assertThat(result).isInstanceOfSatisfying(ConnectorDiscovery.Result.Discovered.class, discovered ->
                assertThat(discovered.connectors()).extracting(Connector::name)
                        .containsExactly("from-the-sibling-entry"));
    }

    @Test
    void anEntryThatDoesNotExistIsRefusedByNameEvenBesideAGoodOne() throws Exception {
        Path alpha = compileFixtureConnector("com.example.AlphaConnector", connectorSource("AlphaConnector", "alpha"));
        writeServiceFile(alpha, "com.example.AlphaConnector");
        Path missing = tempDir.resolve("no-such-path");

        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(List.of(alpha, missing));

        assertThat(result).isInstanceOfSatisfying(ConnectorDiscovery.Result.Refused.class, refused ->
                assertThat(refused.reason()).contains("no such path").contains(missing.toString()));
    }

    @Test
    void anEmptyPathDiscoversNothingRatherThanRefusing() {
        assertThat(ConnectorDiscovery.discover(List.of()))
                .isEqualTo(new ConnectorDiscovery.Result.Discovered(List.of(), List.of()));
    }

    private static String connectorSource(String simpleName, String connectorName) {
        return """
                package com.example;
                import java.util.Set;
                import dev.kierat.drlshell.spi.Connector;
                public final class %s implements Connector {
                    @Override public String name() { return "%s"; }
                    @Override public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY); }
                    @Override public AttachResult attach(String address, Mode mode) {
                        return new AttachResult.Refused("test fixture never attaches for real");
                    }
                }
                """.formatted(simpleName, connectorName);
    }

    private Path compileFixtureConnector(String binaryName, String source) {
        return CompiledClasses.intoDirectory(tempDir, "classes-" + binaryName, List.of(
                new CompiledClasses.Unit(binaryName, source)));
    }

    private void writeServiceFile(Path classesDir, String content) throws Exception {
        Path serviceFile = classesDir.resolve(SERVICE_FILE);
        Files.createDirectories(serviceFile.getParent());
        Files.writeString(serviceFile, content + "\n", StandardOpenOption.CREATE);
    }
}
