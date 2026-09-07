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
 * No file in this module imports {@code org.kie} or {@code org.drools} - the bar M16's own
 * extraction plan ({@code docs/tasks/M16/spi-extraction.adoc}) set for T-9, closed in that
 * task, and now enforced structurally as well: {@code drlshell-cli}'s own dependency on
 * {@code drlshell-spi} carries no such package to import in the first place.
 *
 * <p>Before the module split (D-25 in {@code docs/solution-design.adoc}) this test was a
 * ratchet scanning the whole single-module tree, with an {@code engine/}/{@code memory/}
 * carve-out and an explicit, shrinking allow-list - the mechanism T-1 through T-9 used to track
 * the extraction's own progress. Both are gone now: {@code engine/} and {@code memory/} are a
 * different module entirely, not a subdirectory this one can see, and the allow-list emptied out
 * in T-9's own commit. What is left is a plain regression guard - this module compiles against
 * {@code drlshell-engine} for the reasons {@code docs/solution-design.adoc} (D-25) records,
 * but none of that need ever mean naming a {@code kie-api}/{@code drools} type directly here
 * again.
 */
class ImportGuardTest {

    private static final Pattern ENGINE_IMPORT = Pattern.compile("^import org\\.(kie|drools)\\.");

    @Test
    void noFileInThisModuleImportsTheEngineDirectly() {
        assertThat(findOffenders())
                .as("files importing org.kie/org.drools directly - this module addresses the "
                        + "engine only through drlshell-spi or drlshell-engine's own, "
                        + "non-kie-api classes (RuleBase, FactCodec, QueryRunner, ...)")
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
