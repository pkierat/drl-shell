package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.kierat.drlshell.definitions.SnippetId;

/**
 * Pins the resource-path convention the design depends on: the path must mirror the DRL package, or
 * {@code KieBuilder} warns on every single build (established while landing the engine contract
 * tests - see {@code SessionFixture.pathOf} in the
 * {@code engine} test package, which follows the same convention this class now owns).
 */
class ResourceNamerTest {

    @Test
    @DisplayName("a snippet id resolves to a path mirroring the DRL package")
    void pathMirrorsThePackage() {
        assertThat(ResourceNamer.path(new SnippetId(7)))
                .isEqualTo("src/main/resources/shell/snippet-7.drl");
    }

    @Test
    @DisplayName("a declare resource round-trips id -> path -> id")
    void roundTripsIdThroughPath() {
        SnippetId id = new SnippetId(42);

        String path = ResourceNamer.path(id);

        assertThat(ResourceNamer.idFor(path)).contains(id);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 999, 1_000_000})
    @DisplayName("every id round-trips, not just one convenient example")
    void everyIdRoundTrips(int value) {
        SnippetId id = new SnippetId(value);

        assertThat(ResourceNamer.idFor(ResourceNamer.path(id))).contains(id);
    }

    @Test
    @DisplayName("a path outside this convention resolves to no id, rather than guessing")
    void unrecognizedPathHasNoId() {
        assertThat(ResourceNamer.idFor("src/main/resources/shell/pom.xml")).isEmpty();
        assertThat(ResourceNamer.idFor("pom.xml")).isEmpty();
        assertThat(ResourceNamer.idFor("src/main/resources/other/snippet-1.drl")).isEmpty();
        assertThat(ResourceNamer.idFor("src/main/resources/shell/snippet-abc.drl")).isEmpty();
        assertThat(ResourceNamer.idFor("")).isEmpty();
    }

    @Test
    @DisplayName("also resolves the short form Message.getPath() actually reports - "
            + "shell/snippet-<id>.drl, without the src/main/resources prefix")
    void resolvesTheShortFormTheEngineReports() {
        assertThat(ResourceNamer.idFor("shell/snippet-7.drl")).contains(new SnippetId(7));
    }
}
