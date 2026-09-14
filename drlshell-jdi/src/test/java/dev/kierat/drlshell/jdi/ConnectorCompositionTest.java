package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.kierat.drlshell.spi.Connector;

/**
 * {@code T-11} / {@code d-nodist}: a connector built on this machinery, loaded exactly the way
 * {@code ConnectorDiscovery} loads one - a child {@code URLClassLoader} whose parent is the
 * discovering code's own loader, never {@code SessionClassLoader}. Proves the one packaging
 * mistake that fails silently: a connector jar that bundles its own copy of {@code
 * drlshell-spi} (a shaded/fat jar, easy to produce by accident) still resolves {@code
 * Connector}/{@code Engine} to the <em>parent's</em> copy when the child loader is built the
 * right way, and fails - loudly, at least, once caught by hand the way this test does rather than
 * by {@code ConnectorDiscovery}'s own per-provider guard - when it is not.
 *
 * <p>Found and fixed while writing this: {@link JdiEngine}'s own public constructor took a
 * {@link Capability.Mode}, but {@code Capability} itself was package-private, making that
 * constructor uncallable from the external-package connector this test compiles. Composition,
 * proved rather than assumed, is what caught it - exactly the failure mode this task exists to
 * catch, one layer up from the classloading question itself.
 */
class ConnectorCompositionTest {

    private static final String SERVICE_FILE = "META-INF/services/dev.kierat.drlshell.spi.Connector";
    private static final String CONNECTOR_SOURCE = """
            package com.example;

            import java.time.Duration;
            import java.util.EnumSet;
            import java.util.Set;

            import dev.kierat.drlshell.spi.Connector;
            import dev.kierat.drlshell.spi.Engine;
            import dev.kierat.drlshell.spi.Primitive;
            import dev.kierat.drlshell.jdi.AttachOutcome;
            import dev.kierat.drlshell.jdi.Capability;
            import dev.kierat.drlshell.jdi.JdiAttachment;
            import dev.kierat.drlshell.jdi.JdiEngine;

            public final class TestFixtureConnector implements Connector {
                public String name() { return "test-fixture"; }
                public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY, Mode.READ_WRITE); }
                public AttachResult attach(String address, Mode mode) {
                    String[] parts = address.split(":");
                    AttachOutcome outcome = JdiAttachment.attach(parts[0], Integer.parseInt(parts[1]),
                            Duration.ofSeconds(1));
                    if (outcome instanceof AttachOutcome.Attached(var attachment)) {
                        Capability.Mode capMode = mode == Mode.READ_WRITE
                                ? Capability.Mode.READ_WRITE : Capability.Mode.READ_ONLY;
                        Engine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), capMode);
                        return new AttachResult.Attached(engine, mode);
                    }
                    return new AttachResult.Refused(((AttachOutcome.Refused) outcome).reason());
                }
            }
            """;

    @TempDir
    Path tempDir;

    @Test
    void aConnectorBundlingItsOwnSpiCopyStillResolvesToTheParentsTypesWhenBuiltCorrectly() throws Exception {
        Path classes = compileConnectorWithDuplicatedSpi();

        URLClassLoader child = new URLClassLoader(new URL[] {classes.toUri().toURL()},
                ConnectorCompositionTest.class.getClassLoader());

        List<Connector> connectors = ServiceLoader.load(Connector.class, child).stream()
                .map(ServiceLoader.Provider::get)
                .toList();

        // Two providers now, not one: this module's own built-in connector (US-59) is registered
        // in the parent, and ServiceLoader over a child loader sees the parent's providers too.
        // What this test is about is the external one, so it is selected by name rather than by
        // position - a count assertion here would only ever pin how many connectors happen to
        // exist, which is not this test's claim.
        assertThat(connectors).extracting(Connector::name).contains("jdi", "test-fixture");
        Connector connector = connectors.stream()
                .filter(candidate -> "test-fixture".equals(candidate.name()))
                .findFirst()
                .orElseThrow();
        assertThat(connector.getClass().getClassLoader()).isEqualTo(child);
        // The whole point: the loaded provider's own Connector supertype is this test's own
        // Connector.class, from the parent - not the duplicated copy sitting in the child's own
        // classpath, which is only ever reachable if parent delegation is bypassed.
        assertThat(connector).isInstanceOf(Connector.class);
    }

    @Test
    void theIdenticalPackagingMistakeFailsWithTheWrongParent() throws Exception {
        Path classes = compileConnectorWithDuplicatedSpi();

        // The mistake this test exists to catch: built without the shell's own loader as
        // parent, so parent delegation for Connector/Engine fails, and the child's own
        // duplicated copies are what get used - a different Connector type than the one this
        // test (and ConnectorDiscovery's own caller) already holds a reference to.
        URLClassLoader child = new URLClassLoader(new URL[] {classes.toUri().toURL()},
                ClassLoader.getPlatformClassLoader());

        assertThatThrownBy(() -> ServiceLoader.load(Connector.class, child).stream().toList())
                .isInstanceOf(ServiceConfigurationError.class)
                .hasMessageContaining("not a subtype");
    }

    /**
     * Compiles {@link #CONNECTOR_SOURCE}, writes its service-provider file, and copies the
     * {@code drlshell-spi} classes {@code Connector}/{@code Engine} into the identical
     * output directory - the shape a shaded connector jar takes, reproduced without needing to
     * actually build one.
     */
    private Path compileConnectorWithDuplicatedSpi() throws Exception {
        Path classes = tempDir.resolve("connector-classes");
        Files.createDirectories(classes);

        Path sourceFile = classes.resolve("com/example/TestFixtureConnector.java");
        Files.createDirectories(sourceFile.getParent());
        Files.writeString(sourceFile, CONNECTOR_SOURCE);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int result = compiler.run(null, null, null, "-d", classes.toString(), sourceFile.toString());
        if (result != 0) {
            throw new IllegalStateException("connector fixture did not compile");
        }

        Path serviceFile = classes.resolve(SERVICE_FILE);
        Files.createDirectories(serviceFile.getParent());
        Files.writeString(serviceFile, "com.example.TestFixtureConnector\n", StandardOpenOption.CREATE);

        Path spiJar = Path.of(Connector.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        copyFromJar(spiJar, classes, "dev/kierat/drlshell/spi/Connector.class");
        copyFromJar(spiJar, classes, "dev/kierat/drlshell/spi/Engine.class");

        return classes;
    }

    private static void copyFromJar(Path jarPath, Path toDir, String relativePath) throws Exception {
        Path to = toDir.resolve(relativePath);
        Files.createDirectories(to.getParent());
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            JarEntry entry = jar.getJarEntry(relativePath);
            try (var in = jar.getInputStream(entry)) {
                Files.copy(in, to, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
