package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Connector;

/**
 * {@code US-59}: the connector is only reachable if it is <em>in the jar</em> and discoverable
 * the way the shell discovers it. This runs against the packaged artifact - the same claim
 * {@code ShadedJarIT} makes for the distributable, made here for the one jar an author is told to
 * name on {@code --connector-path}.
 *
 * <p>The child loader is built exactly as {@code ConnectorDiscovery} builds it: the shell's own
 * loader as parent, so {@code Connector} resolves to the parent's copy rather than to a duplicate
 * inside the child - the property {@code T-11}'s own composition test proved is load-bearing.
 */
class ConnectorPackagingIT {

    private static final String SERVICE_ENTRY =
            "META-INF/services/dev.kierat.drlshell.spi.Connector";

    @Test
    @DisplayName("US-59: the built jar carries both halves of the registration - the provider "
            + "file and the class it names - since a shell only ever sees this artifact")
    void thePackagedJarCarriesTheProviderRegistration() throws Exception {
        try (JarFile jar = new JarFile(moduleJar().toFile())) {
            JarEntry service = jar.getJarEntry(SERVICE_ENTRY);
            assertThat(service).as("the provider file inside the jar").isNotNull();
            String registered = new String(jar.getInputStream(service).readAllBytes(), StandardCharsets.UTF_8);
            assertThat(registered).contains(JdiConnector.class.getName());
            assertThat(jar.getJarEntry("dev/kierat/drlshell/jdi/JdiConnector.class"))
                    .as("the class the provider file names").isNotNull();
        }
    }

    @Test
    @DisplayName("US-59: ServiceLoader over a child loader built the shell's own way - the "
            + "shell's loader as parent, so Connector resolves to the parent's copy (T-11) - "
            + "finds the connector by name")
    void aChildLoaderOverTheJarDiscoversTheConnector() throws Exception {
        URLClassLoader child = new URLClassLoader(new URL[] {moduleJar().toUri().toURL()},
                ConnectorPackagingIT.class.getClassLoader());
        try (child) {
            List<Connector> discovered = ServiceLoader.load(Connector.class, child).stream()
                    .map(ServiceLoader.Provider::get)
                    .toList();

            assertThat(discovered).extracting(Connector::name).contains("jdi");
        }
    }

    /** The artifact this module just packaged - failsafe runs after {@code package}, so it exists. */
    private static Path moduleJar() throws Exception {
        try (Stream<Path> jars = Files.list(Path.of("target"))) {
            return jars.filter(path -> path.getFileName().toString().startsWith("drlshell-jdi")
                            && path.getFileName().toString().endsWith(".jar"))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("no packaged jar under target/"));
        }
    }
}
