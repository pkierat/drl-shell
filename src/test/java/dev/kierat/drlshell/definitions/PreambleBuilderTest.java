package dev.kierat.drlshell.definitions;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins the generated preamble (solution-design.adoc D-3, C-1, C-4): {@code package} plus
 * every active import and global, prepended to rule, query and function resources so a
 * consequence can see a global declared in a sibling snippet.
 *
 * <p>This class has no notion of "declare" — it does not know, and must not know, that
 * declare resources are handled differently. D-13 makes that a policy decision for whoever
 * assembles a declare resource's preamble (task T5's {@code RuleBase}): pass a snapshot of
 * imports taken at declaration time, and always an empty globals list, since a declaration
 * can never reference one. {@link #declareResourcesGetNoGlobalsByCallerConvention()} below
 * documents that boundary; it cannot enforce it.
 */
class PreambleBuilderTest {

    @Test
    @DisplayName("T4's first failing test: with nothing active, the preamble is just the "
            + "package line, and its reported line count matches")
    void withNothingActiveThePreambleIsJustThePackageLine() {
        PreambleBuilder.Preamble preamble = PreambleBuilder.build(List.of(), List.of());

        assertThat(preamble.text()).isEqualTo("package shell;\n");
        assertThat(preamble.lineCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("each active import and global contributes exactly one line, package first")
    void importsAndGlobalsEachContributeOneLine() {
        PreambleBuilder.Preamble preamble = PreambleBuilder.build(
                List.of("import java.util.List;", "import java.util.Map;"),
                List.of("global java.util.List sink;"));

        assertThat(preamble.text()).isEqualTo("""
                package shell;
                import java.util.List;
                import java.util.Map;
                global java.util.List sink;
                """);
        assertThat(preamble.lineCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("the reported line count is measured, not guessed: it always matches the "
            + "text's own line count (DiagnosticOffsetTest depends on this not drifting)")
    void lineCountMatchesTheTextItself() {
        PreambleBuilder.Preamble preamble = PreambleBuilder.build(
                List.of("import java.util.List;", "import java.util.Map;", "import java.util.Set;"),
                List.of("global java.util.List sink;"));

        assertThat(preamble.text().lines().count()).isEqualTo(preamble.lineCount());
    }

    @Test
    @DisplayName("an import or global source with incidental leading or trailing whitespace "
            + "still contributes exactly one line")
    void whitespaceAroundAnEntryDoesNotDistortTheLineCount() {
        PreambleBuilder.Preamble preamble =
                PreambleBuilder.build(List.of("  import java.util.List;  "), List.of());

        assertThat(preamble.text()).isEqualTo("package shell;\nimport java.util.List;\n");
        assertThat(preamble.lineCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("declare resources use this same builder with an empty globals list "
            + "(D-13 — the caller's responsibility, not this class's)")
    void declareResourcesGetNoGlobalsByCallerConvention() {
        PreambleBuilder.Preamble preamble =
                PreambleBuilder.build(List.of("import java.util.List;"), List.of());

        assertThat(preamble.text()).doesNotContain("global");
    }
}
