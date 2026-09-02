package dev.kierat.drlshell.definitions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.engine.RuleBase;

/**
 * T6: turns {@code RuleBase.BuildFailure} - raw engine coordinates, by that class's own
 * design - into an {@code Outcome.Diagnostic} located in the text the user actually typed.
 * The fixture values below are not invented: they mirror the exact line/column pairs
 * {@code RuleBaseTest} independently verified the engine (and {@code RuleBase}'s own C-7
 * pre-check) actually produce, so this test is pinned to observed behaviour, not a guess.
 */
class DiagnosticMapperTest {

    @Test
    @DisplayName("a Message-based failure's line is translated by subtracting the preamble's "
            + "line count (C-4); its path resolves through ResourceNamer's short form, since "
            + "that is what Message.getPath() actually reports")
    void translatesAMessageBasedFailureByThePreambleCount() {
        // Mirrors RuleBaseTest's "Persn" fixture: package (1 line) + this text, engine
        // reports line 3 for the pattern on the snippet's own line 2.
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 3, null);
        String verbatimSource = "rule \"broken\"\nwhen $p : Persn()\nthen end\n";

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, verbatimSource);

        assertThat(diagnostic.snippetId()).isEqualTo(new SnippetId(2));
        assertThat(diagnostic.message()).isEqualTo("Unable to resolve ObjectType 'Persn'");
        assertThat(diagnostic.line()).isEqualTo(2);
        assertThat(diagnostic.sourceLine()).isEqualTo("when $p : Persn()");
        assertThat(diagnostic.column()).as("Message.getColumn() is verified always 0 for this "
                + "class of error - unusable, so it must not reach the user as a real column")
                .isNull();
    }

    @Test
    @DisplayName("RuleBase's manufactured C-7 diagnostic reports line 1 when the user typed "
            + "the bad text on line 1, with a two-line preamble in the resource - and its "
            + "column, unlike a Message-based failure's, survives the translation intact")
    void translatesTheManufacturedSupertypeDiagnostic() {
        // Mirrors RuleBaseTest.carriesTheExactPositionOfTheOffendingName: "Mammal" is the
        // 21st column of "declare Dog extends Mammal", the resource's line 3 once a
        // two-line preamble (package + one import) precedes it.
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "cannot resolve supertype 'Mammal': it is not a declared type and is not "
                        + "resolvable on the classpath",
                "src/main/resources/shell/snippet-5.drl", 3, 21);
        String verbatimSource = "declare Dog extends Mammal\n    breed : String\nend\n";

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 2, verbatimSource);

        assertThat(diagnostic.snippetId()).isEqualTo(new SnippetId(5));
        assertThat(diagnostic.line()).isEqualTo(1);
        assertThat(diagnostic.sourceLine()).isEqualTo("declare Dog extends Mammal");
        assertThat(diagnostic.column()).as("a column computed from the regex match itself, "
                + "not read from the engine, and unaffected by the line offset since it is "
                + "intra-line").isEqualTo(21);
    }

    @Test
    @DisplayName("a mapped line outside the snippet's own text degrades to no source line and "
            + "no column, rather than inventing either")
    void degradesGracefullyWhenTheMappedLineIsOutOfRange() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "some obscure engine complaint", "shell/snippet-9.drl", 1, 4);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 5, "declare Ghost\nend\n");

        assertThat(diagnostic.message()).isEqualTo("some obscure engine complaint");
        assertThat(diagnostic.sourceLine()).isEmpty();
        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("a path this shell never wrote is an internal invariant violation, not "
            + "user input to degrade gracefully around")
    void rejectsAPathOutsideTheResourceNamerConvention() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "irrelevant", "not/a/shell/resource.drl", 1, null);

        assertThatThrownBy(() -> DiagnosticMapper.map(failure, 0, ""))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("post-M9 review T14: an empty path - RuleBase.probeContent's own "
            + "internal-error fallback, which blames no one resource when the whole candidate "
            + "build itself threw - degrades to an unlocated diagnostic instead of throwing, "
            + "unlike a genuinely unrecognized non-empty path above")
    void degradesGracefullyForAnEmptyPathRatherThanThrowing() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "an internal error occurred rebuilding the session for this agenda group: boom",
                "", 0, null);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 0, "");

        assertThat(diagnostic.snippetId()).isNull();
        assertThat(diagnostic.message()).contains("boom");
        assertThat(diagnostic.sourceLine()).isEmpty();
        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("mapAgainstSnippet (US-11): a failure against a candidate rewrite reads the "
            + "currently active snippet's own text and reports its real, already-installed id - "
            + "never a phantom candidate id nobody could look up")
    void mapAgainstSnippetReadsTheGivenSnippetsOwnTextAndRealId() {
        SnippetStore snippetStore = new SnippetStore();
        String ruleSource = "rule \"r\"\nwhen $p : Persn()\nthen end\n";
        SnippetStore.InstallResult install =
                snippetStore.installRule("r", ruleSource, ResourceNamer.path(new SnippetId(1)));

        // The failure is reported against a *candidate* path (snippet 7) this rewrite would
        // have taken had the batch not been refused - never installed, so SnippetStore has
        // never heard of it. mapAgainstSnippet is handed the currently active snippet directly
        // instead of deriving one from this path.
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", ResourceNamer.path(new SnippetId(7)), 3, null);

        Outcome.Diagnostic diagnostic =
                DiagnosticMapper.mapAgainstSnippet(failure, 1, install.installed());

        assertThat(diagnostic.snippetId()).isEqualTo(install.installed().id());
        assertThat(diagnostic.line()).isEqualTo(2);
        assertThat(diagnostic.sourceLine()).isEqualTo("when $p : Persn()");
    }
}
