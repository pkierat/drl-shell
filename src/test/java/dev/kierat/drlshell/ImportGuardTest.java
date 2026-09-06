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
 * A ratchet, not a gate: every file outside {@code engine/} and {@code memory/} that imports
 * {@code org.kie} or {@code org.drools} must be named on {@link #ALLOWED_TO_OFFEND}, and every
 * name on that list must still offend. The second half is what the M16 extraction plan
 * ({@code docs/tasks/M16/spi-extraction.adoc}) needs: as each command is flipped to the SPI, its
 * entry is removed from this list in the same commit, so the list's shrinking size is the
 * refactor's own progress bar. A name left on the list after its file stops importing the engine
 * would hide a regression the opposite direction could otherwise reintroduce silently.
 */
class ImportGuardTest {

    private static final String ROOT_PACKAGE = "dev/kierat/drlshell/";

    private static final Set<String> EXEMPT_PACKAGES = Set.of(
            ROOT_PACKAGE + "engine/",
            ROOT_PACKAGE + "memory/");

    private static final Set<String> ALLOWED_TO_OFFEND = Set.of(
            ROOT_PACKAGE + "Shell.java",
            ROOT_PACKAGE + "PatternAddress.java",
            ROOT_PACKAGE + "command/AgendaCommand.java",
            ROOT_PACKAGE + "command/DeleteCommand.java",
            ROOT_PACKAGE + "command/FactAddressing.java",
            ROOT_PACKAGE + "command/FactsCommand.java",
            ROOT_PACKAGE + "command/FireCommand.java",
            ROOT_PACKAGE + "command/GlobalCommand.java",
            ROOT_PACKAGE + "command/GlobalsCommand.java",
            ROOT_PACKAGE + "command/InsertCommand.java",
            ROOT_PACKAGE + "command/UpdateCommand.java");

    private static final Pattern ENGINE_IMPORT = Pattern.compile("^import org\\.(kie|drools)\\.");

    @Test
    void onlyTheNamedFilesImportTheEngineOutsideEngineAndMemory() {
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
