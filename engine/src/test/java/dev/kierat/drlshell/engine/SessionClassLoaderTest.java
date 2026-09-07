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
 * Tests {@link SessionClassLoader} - the bookkeeping around
 * {@code URLClassLoader}, not classloading itself, which {@code RuleBaseTest} and
 * {@code SessionClasspathContractTest} exercise for real.
 */
class SessionClassLoaderTest {

    @Test
    @DisplayName("a directory entry's URL ends in '/' - without it URLClassLoader treats it "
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
    @DisplayName("an entry that does not exist is refused outright - an append cannot be "
            + "taken back, so it must not happen by accident")
    void aMissingEntryIsRefused(@TempDir Path temp) throws Exception {
        try (SessionClassLoader loader = new SessionClassLoader(getClass().getClassLoader())) {
            assertThatThrownBy(() -> loader.append(temp.resolve("nope")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("nope");

            assertThat(loader.entries()).isEmpty();
        }
    }

    @Test
    @DisplayName("without(entry) builds a candidate carrying every other entry, in resolution "
            + "order, and leaves the receiver exactly as it was")
    void withoutBuildsANarrowerCandidateAndLeavesTheReceiverAlone(@TempDir Path temp) throws Exception {
        Path first = Files.createDirectory(temp.resolve("first"));
        Path second = Files.createDirectory(temp.resolve("second"));
        Path third = Files.createDirectory(temp.resolve("third"));

        try (SessionClassLoader loader = new SessionClassLoader(getClass().getClassLoader())) {
            loader.append(first);
            loader.append(second);
            loader.append(third);

            try (java.net.URLClassLoader candidate = loader.without(second)) {
                assertThat(Arrays.stream(candidate.getURLs()).map(URL::toString))
                        .as("order is preserved and only the named entry is gone")
                        .hasSize(2)
                        .allSatisfy(url -> assertThat(url).doesNotContain("/second"));
                assertThat(candidate.getParent()).isEqualTo(loader.getParent());
            }

            assertThat(loader.entries())
                    .as("a candidate is a question, never a mutation - C-18 means the live "
                            + "loader cannot give an entry back, so nothing here tries")
                    .hasSize(3);
        }
    }

    @Test
    @DisplayName("without(entry) resolves its argument the same way append and contains do, so a "
            + "relative or unnormalized path names the same entry")
    void withoutResolvesItsArgumentLikeAppendDoes(@TempDir Path temp) throws Exception {
        Path only = Files.createDirectory(temp.resolve("only"));

        try (SessionClassLoader loader = new SessionClassLoader(getClass().getClassLoader())) {
            loader.append(only);

            try (java.net.URLClassLoader candidate = loader.without(only.resolve("..").resolve("only"))) {
                assertThat(candidate.getURLs()).isEmpty();
            }
        }
    }
}
