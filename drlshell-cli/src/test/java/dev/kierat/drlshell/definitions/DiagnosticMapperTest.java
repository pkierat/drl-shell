package dev.kierat.drlshell.definitions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.engine.ResourceNamer;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.SnippetId;

/**
 * turns {@code RuleBase.BuildFailure} - raw engine coordinates, by that class's own design - into
 * an {@code Outcome.Diagnostic} located in the text the user actually typed. The fixture values
 * below are not invented: they mirror the exact line/column pairs
 * {@code RuleBaseTest} independently verified the engine (and {@code RuleBase}'s own extends-clause
 * pre-check) actually produce, so this test is pinned to observed behavior, not a guess.
 */
class DiagnosticMapperTest {

    @Test
    @DisplayName("a Message-based failure's line is translated by subtracting the preamble's "
            + "line count; its path resolves through ResourceNamer's short form, since "
            + "that is what Message.getPath() actually reports")
    void translatesAMessageBasedFailureByThePreambleCount() {
        // Mirrors RuleBaseTest's "Persn" fixture: package (1 line) + this text, engine
        // reports line 3 for the pattern on the snippet's own line 2.
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 3, null, 2);
        String verbatimSource = "rule \"broken\"\nwhen $p : Persn()\nthen end\n";

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, verbatimSource);

        assertThat(diagnostic.snippetId()).isEqualTo(new SnippetId(2));
        assertThat(diagnostic.message()).isEqualTo("Unable to resolve ObjectType 'Persn'");
        assertThat(diagnostic.line()).isEqualTo(2);
        assertThat(diagnostic.sourceLine()).isEqualTo("when $p : Persn()");
        assertThat(diagnostic.column()).as("US-53: Message.getColumn() is still 0 for this class "
                + "of error, but the message's own quoted identifier occurs exactly once in the "
                + "author's line, so the column is located rather than read - 'Persn' starts at "
                + "column 11 of \"when $p : Persn()\"")
                .isEqualTo(11);
    }

    @Test
    @DisplayName("the manufactured extends-clause diagnostic reports line 1 when the user typed "
            + "the bad text on line 1, with a two-line preamble in the resource - and its "
            + "column, unlike a Message-based failure's, survives the translation intact")
    void translatesTheManufacturedSupertypeDiagnostic() {
        // Mirrors RuleBaseTest.carriesTheExactPositionOfTheOffendingName: "Mammal" is the
        // 21st column of "declare Dog extends Mammal", the resource's line 3 once a
        // two-line preamble (package + one import) precedes it.
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "cannot resolve supertype 'Mammal': it is not a declared type and is not "
                        + "resolvable on the classpath",
                "src/main/resources/shell/snippet-5.drl", 3, 21, 5);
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
                "some obscure engine complaint", "shell/snippet-9.drl", 1, 4, 9);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 5, "declare Ghost\nend\n");

        assertThat(diagnostic.message()).isEqualTo("some obscure engine complaint");
        assertThat(diagnostic.sourceLine()).isEmpty();
        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("a failure with no resolvable snippet id but a non-empty path is an internal "
            + "invariant violation, not user input to degrade gracefully around")
    void rejectsAFailureWithNoResolvableSnippetId() {
        // RuleBase itself is what would refuse to resolve a snippetId for a path outside
        // ResourceNamer's convention (T-7: this class no longer inverts the path itself) - the
        // fixture states that outcome directly rather than a path shaped to provoke it.
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure("irrelevant", "not-a-shell-path", 1, null, null);

        assertThatThrownBy(() -> DiagnosticMapper.map(failure, 0, ""))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("an empty path - RuleBase.probeContent's own "
            + "internal-error fallback, which blames no one resource when the whole candidate "
            + "build itself threw - degrades to an unlocated diagnostic instead of throwing, "
            + "unlike a genuinely unrecognized non-empty path above")
    void degradesGracefullyForAnEmptyPathRatherThanThrowing() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "an internal error occurred rebuilding the session for this agenda group: boom",
                "", 0, null, null);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 0, "");

        assertThat(diagnostic.snippetId()).isNull();
        assertThat(diagnostic.message()).contains("boom");
        assertThat(diagnostic.sourceLine()).isEmpty();
        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("mapAgainstSnippet: a failure against a candidate rewrite reads the "
            + "currently active snippet's own text and reports its real, already-installed id - "
            + "never a phantom candidate id nobody could look up")
    void mapAgainstSnippetReadsTheGivenSnippetsOwnTextAndRealId() {
        SnippetStore snippetStore = new SnippetStore();
        String ruleSource = "rule \"r\"\nwhen $p : Persn()\nthen end\n";
        SnippetStore.InstallResult install =
                snippetStore.installRule("r", ruleSource, ResourceNamer.path(new SnippetId(1)));

        // The failure is reported against a *candidate* path (snippet 7) this rewrite would
        // have taken had the batch not been refused - never installed, so SnippetStore has
        // never heard of it, even though RuleBase resolves the id (7) just fine since the path
        // still follows ResourceNamer's own convention. mapAgainstSnippet is handed the
        // currently active snippet directly instead of reading that id.
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", ResourceNamer.path(new SnippetId(7)), 3, null, 7);

        Outcome.Diagnostic diagnostic =
                DiagnosticMapper.mapAgainstSnippet(failure, 1, install.installed());

        assertThat(diagnostic.snippetId()).isEqualTo(install.installed().id());
        assertThat(diagnostic.line()).isEqualTo(2);
        assertThat(diagnostic.sourceLine()).isEqualTo("when $p : Persn()");
    }

    // ------------------------------------------------------------------ US-53: locating a column

    /**
     * The ambiguity cases come first, and deliberately: they are what make a partial answer safe
     * to ship. Every one of them must degrade to exactly the {@code 1.0.0} diagnostic - a line,
     * a quoted source line, and no caret at all.
     */
    @Test
    @DisplayName("no quoted identifier in the message: no column, exactly as before")
    void aMessageWithNoQuotedIdentifierGetsNoColumn() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to Analyse Expression agee > 18", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, "when Person(agee > 18)");

        assertThat(diagnostic.column()).isNull();
        assertThat(diagnostic.sourceLine()).isEqualTo("when Person(agee > 18)");
    }

    @Test
    @DisplayName("the quoted identifier is not in the source line at all: no column, no guess")
    void anIdentifierAbsentFromTheLineGetsNoColumn() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Elsewhere'", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, "when Person(age > 18)");

        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("the identifier occurs twice in the line: no column - a caret under the wrong "
            + "occurrence is worse than none, since it is actionable-looking and wrong")
    void anIdentifierTwiceInTheLineGetsNoColumn() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(
                failure, 1, "when Persn(age > 18) and Persn(age < 60)");

        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("the identifier's only occurrence is inside a comment on that line: no column - "
            + "the scan runs over masked text, so it never points at text the compiler never read")
    void anIdentifierOnlyInsideACommentGetsNoColumn() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(
                failure, 1, "when Person(age > 18) // fix Persn later");

        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("an occurrence inside a string literal does not count either, so a real "
            + "occurrence elsewhere on the line stays unambiguous")
    void anOccurrenceInsideAStringLiteralDoesNotCount() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(
                failure, 1, "when Persn(name == \"Persn\")");

        assertThat(diagnostic.column())
                .as("the literal's own 'Persn' is masked away, leaving exactly one real match")
                .isEqualTo(6);
    }

    @Test
    @DisplayName("a source line containing a tab: no column - a character index cannot be "
            + "rendered as a caret position under a tab the shell cannot measure")
    void aLineContainingATabGetsNoColumn() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, "\twhen Persn(age > 18)");

        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("two quoted identifiers, one of which occurs exactly once in the line: that one "
            + "wins - a message routinely names the rule as well as the type")
    void twoQuotedIdentifiersResolveToTheUniqueOne() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn' in rule 'adult'", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, "when Persn(age > 18)");

        assertThat(diagnostic.column()).isEqualTo(6);
    }

    @Test
    @DisplayName("two quoted identifiers, both unique in the line: no column, because there is "
            + "no way to tell which one the engine meant")
    void twoQuotedIdentifiersBothPresentGiveNoColumn() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn' in rule 'adult'", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, "rule adult when Persn()");

        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("a quoted punctuation token - the syntax-error shape - matches no word and so "
            + "gets no column")
    void aQuotedPunctuationTokenGetsNoColumn() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "[ERR 101] Line 3:18 no viable alternative at input ')'", "shell/snippet-2.drl", 2, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, "when Person(age > )");

        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("C-4: the column indexes the author's own line, whatever the preamble's size - "
            + "the same identifier, the same answer, at two different offsets")
    void theColumnIndexesTheAuthorsOwnLineWhateverThePreamble() {
        String verbatimSource = "rule \"adult\"\nwhen Persn(age > 18)\nthen end";

        Outcome.Diagnostic shortPreamble = DiagnosticMapper.map(new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 3, null, 2), 1, verbatimSource);
        Outcome.Diagnostic longPreamble = DiagnosticMapper.map(new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 9, null, 2), 7, verbatimSource);

        assertThat(shortPreamble.line()).isEqualTo(2);
        assertThat(longPreamble.line()).isEqualTo(2);
        assertThat(shortPreamble.column()).isEqualTo(6);
        assertThat(longPreamble.column())
                .as("a column is intra-line, so the preamble never shifts it - but it must be "
                        + "located in the line the preamble arithmetic actually resolved to")
                .isEqualTo(6);
    }

    @Test
    @DisplayName("a column the engine or RuleBase already reported is never replaced by an "
            + "inferred one - checkExtendsClause knows its position, this technique guesses at it")
    void aReportedColumnIsNeverOverwritten() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve 'Persn' as a supertype", "shell/snippet-2.drl", 2, 27, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, "declare Employee extends Persn");

        assertThat(diagnostic.column()).isEqualTo(27);
    }

    @Test
    @DisplayName("a line that could not be located gets no column either, since there is no line "
            + "to locate one in")
    void anUnlocatableLineStillGetsNoColumn() {
        RuleBase.BuildFailure failure = new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-2.drl", 1, null, 2);

        Outcome.Diagnostic diagnostic = DiagnosticMapper.map(failure, 1, "when Persn()");

        assertThat(diagnostic.line()).isZero();
        assertThat(diagnostic.sourceLine()).isEmpty();
        assertThat(diagnostic.column()).isNull();
    }

    @Test
    @DisplayName("mapSyntheticQuery and mapAgainstSnippet locate a column under the same rule - "
            + "/query, /facts <pattern> and the global-invalidation batch reach diagnostics "
            + "through those two, not through map")
    void theOtherTwoEntryPointsLocateAColumnToo() {
        Outcome.Diagnostic synthetic = DiagnosticMapper.mapSyntheticQuery(new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/query-1.drl", 3, null, null),
                1, "Persn(age > 18)");
        assertThat(synthetic.column()).isEqualTo(1);

        Snippet snippet = new Snippet.Rule(new SnippetId(4), "adult", "when Persn(age > 18)",
                "src/main/resources/shell/snippet-4.drl", SnippetStatus.ACTIVE);
        Outcome.Diagnostic againstSnippet = DiagnosticMapper.mapAgainstSnippet(new RuleBase.BuildFailure(
                "Unable to resolve ObjectType 'Persn'", "shell/snippet-4.drl", 2, null, 4), 1, snippet);
        assertThat(againstSnippet.column()).isEqualTo(6);
    }
}
