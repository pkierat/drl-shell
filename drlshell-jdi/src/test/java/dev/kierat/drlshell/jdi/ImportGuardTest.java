package dev.kierat.drlshell.jdi;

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
 * {@code d-strings} of {@code docs/tasks/M20/jdi-machinery.adoc}: this module never loads a
 * Drools class - every engine type it touches lives in another process and arrives as a JDI
 * mirror looked up by name, held as a string constant in {@link DroolsInternals} alone. Drools is
 * a test-scope dependency for the fixture service ({@code d-real}), which is exactly why this
 * guard scans only {@code src/main/java}.
 */
class ImportGuardTest {

    private static final Pattern ENGINE_IMPORT = Pattern.compile("^import org\\.(kie|drools)\\.");

    @Test
    void noFileInSrcMainImportsTheEngineDirectly() {
        assertThat(findOffenders())
                .as("files importing org.kie/org.drools directly - every Drools type this module "
                        + "touches lives in another process and is reached by name, held in "
                        + "DroolsInternals alone")
                .isEmpty();
    }

    private static Set<String> findOffenders() {
        Path srcRoot = Path.of("src", "main", "java");
        Set<String> offenders = new TreeSet<>();
        try (Stream<Path> files = Files.walk(srcRoot)) {
            files.filter(path -> path.toString().endsWith(".java"))
                    .forEach(path -> {
                        if (importsTheEngine(path)) {
                            offenders.add(srcRoot.relativize(path).toString().replace('\\', '/'));
                        }
                    });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return offenders;
    }

    private static boolean importsTheEngine(Path javaFile) {
        try {
            return Files.lines(javaFile).anyMatch(line -> ENGINE_IMPORT.matcher(line).find());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
