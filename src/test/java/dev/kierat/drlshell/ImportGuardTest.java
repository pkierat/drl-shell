package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * No file outside {@code engine/} and {@code memory/} imports {@code org.kie} or
 * {@code org.drools} - the bar M16's own extraction plan ({@code docs/tasks/M16/
 * spi-extraction.adoc}) set for T-9, its last task, to close. Started as a ratchet: every
 * offending file had to be named on {@link #ALLOWED_TO_OFFEND}, shrunk by one entry in the same
 * commit that flipped its command to the SPI, so the list's shrinking size was the refactor's own
 * progress bar (T-1 through T-9). {@link #ALLOWED_TO_OFFEND} stays, now permanently empty, rather
 * than deleting the machinery around it: the second assertion below still catches a name left on
 * the list after its file stops offending, and reusing the same shape costs nothing if a future
 * refactor of this kind ever needs the ratchet again.
 */
class ImportGuardTest {

    private static final String ROOT_PACKAGE = "dev/kierat/drlshell/";

    private static final Set<String> EXEMPT_PACKAGES = Set.of(
            ROOT_PACKAGE + "engine/",
            ROOT_PACKAGE + "memory/");

    private static final Set<String> ALLOWED_TO_OFFEND = Set.of();

    private static final Pattern ENGINE_IMPORT = Pattern.compile("^import org\\.(kie|drools)\\.");

    @Test
    void noFileOutsideEngineAndMemoryImportsTheEngine() {
        Set<String> offenders = findOffenders();

        Set<String> notActuallyOffending = new TreeSet<>(ALLOWED_TO_OFFEND);
        notActuallyOffending.removeAll(offenders);

        Set<String> unlisted = new TreeSet<>(offenders);
        unlisted.removeAll(ALLOWED_TO_OFFEND);

        assertThat(unlisted)
                .as("files importing org.kie/org.drools outside engine/ and memory/ that are not"
                        + " on the allow-list - a new offender, or the guard's own scope changed")
                .isEmpty();
        assertThat(notActuallyOffending)
                .as("files on the allow-list that no longer import org.kie/org.drools - shorten"
                        + " ALLOWED_TO_OFFEND in the same commit that cleaned them up")
                .isEmpty();
    }

    private static Set<String> findOffenders() {
        Path srcRoot = Path.of("src", "main", "java");
        Set<String> offenders = new TreeSet<>();
        try (Stream<Path> files = Files.walk(srcRoot)) {
            files.filter(path -> path.toString().endsWith(".java"))
                    .forEach(path -> {
                        String relative = srcRoot.relativize(path).toString().replace('\\', '/');
                        if (isExempt(relative)) {
                            return;
                        }
                        if (importsTheEngine(path)) {
                            offenders.add(relative);
                        }
                    });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return offenders;
    }

    private static boolean isExempt(String relativePath) {
        return EXEMPT_PACKAGES.stream().anyMatch(relativePath::startsWith);
    }

    private static boolean importsTheEngine(Path javaFile) {
        try {
            return Files.lines(javaFile).anyMatch(line -> ENGINE_IMPORT.matcher(line).find());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
