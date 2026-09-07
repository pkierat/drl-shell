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

        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(classes);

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

        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(classes);

        assertThat(result).isInstanceOfSatisfying(ConnectorDiscovery.Result.Discovered.class, discovered -> {
            assertThat(discovered.connectors()).extracting(Connector::name).containsExactly("real");
            assertThat(discovered.skipped()).isNotEmpty();
        });
    }

    @Test
    void aPathThatDoesNotExistIsRefusedCleanly() {
        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(tempDir.resolve("no-such-path"));

        assertThat(result).isInstanceOfSatisfying(ConnectorDiscovery.Result.Refused.class,
                refused -> assertThat(refused.reason()).contains("no such path"));
    }

    @Test
    void aPathWithNoRegisteredConnectorAtAllIsDiscoveredAsEmptyNotRefused() {
        ConnectorDiscovery.Result result = ConnectorDiscovery.discover(tempDir);

        assertThat(result).isEqualTo(new ConnectorDiscovery.Result.Discovered(List.of(), List.of()));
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
