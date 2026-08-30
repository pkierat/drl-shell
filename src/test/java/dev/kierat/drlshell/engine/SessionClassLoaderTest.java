package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link SessionClassLoader} (US-04, D-11) — the bookkeeping around
 * {@code URLClassLoader}, not classloading itself, which {@code RuleBaseTest} and
 * {@code SessionClasspathContractTest} exercise for real.
 */
class SessionClassLoaderTest {

    @Test
    @DisplayName("a directory entry's URL ends in '/' — without it URLClassLoader treats it "
            + "as a jar and silently resolves nothing")
    void aDirectoryEntrysUrlEndsInASlash(@TempDir Path temp) throws Exception {
        Path directory = Files.createDirectory(temp.resolve("classes"));

        try (SessionClassLoader loader = new SessionClassLoader(getClass().getClassLoader())) {
            loader.append(directory);

            assertThat(Arrays.stream(loader.getURLs()).map(URL::toString))
                    .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                    .endsWith("/");
        }
    }

    @Test
    @DisplayName("a jar entry's URL is left exactly as it is")
    void aJarEntrysUrlIsLeftAlone(@TempDir Path temp) throws Exception {
        Path jar = Files.createFile(temp.resolve("pricing.jar"));

        try (SessionClassLoader loader = new SessionClassLoader(getClass().getClassLoader())) {
            loader.append(jar);

            assertThat(Arrays.stream(loader.getURLs()).map(URL::toString))
                    .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                    .endsWith("pricing.jar");
        }
    }

    @Test
    @DisplayName("entries are resolved to absolute, normalized paths, in resolution order")
    void entriesAreResolvedAndOrdered(@TempDir Path temp) throws Exception {
        Path first = Files.createDirectory(temp.resolve("first"));
        Path second = Files.createDirectory(temp.resolve("second"));

        try (SessionClassLoader loader = new SessionClassLoader(getClass().getClassLoader())) {
            loader.append(second.resolve("..").resolve("second"));
            loader.append(first);

            assertThat(loader.entries()).containsExactly(second.toString(), first.toString());
            assertThat(loader.contains(first)).isTrue();
        }
    }

    @Test
    @DisplayName("an entry that does not exist is refused outright — an append cannot be "
            + "taken back, so it must not happen by accident (C-18)")
    void aMissingEntryIsRefused(@TempDir Path temp) throws Exception {
        try (SessionClassLoader loader = new SessionClassLoader(getClass().getClassLoader())) {
            assertThatThrownBy(() -> loader.append(temp.resolve("nope")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("nope");

            assertThat(loader.entries()).isEmpty();
        }
    }
}
