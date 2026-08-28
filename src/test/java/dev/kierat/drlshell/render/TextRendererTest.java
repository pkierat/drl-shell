package dev.kierat.drlshell.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * T7's US-07 subset: {@code TextRenderer} turns each of the four {@code Outcome} cases into
 * exactly what the stories transcribe, with no stream writes (D-7) — every assertion here is
 * on the returned {@code String}, never on captured output.
 */
class TextRendererTest {

    private static final TextRenderer.Options PLAIN = new TextRenderer.Options(false, false);

    @Nested
    @DisplayName("Defined")
    class DefinedRendering {

        @Test
        @DisplayName("renders exactly the US-07 transcript line for a two-field declaration")
        void rendersTheUs07TranscriptLine() {
            Outcome.Defined defined = new Outcome.Defined(1, SnippetKind.DECLARE, "Person", List.of(
                    new Outcome.FieldSpec("name", "String"),
                    new Outcome.FieldSpec("age", "int")));

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .contains("Declared type Person(name: String, age: int)");
        }

        @Test
        @DisplayName("the field list renders in declaration order, not sorted")
        void fieldsRenderInDeclarationOrder() {
            Outcome.Defined defined = new Outcome.Defined(1, SnippetKind.DECLARE, "Person", List.of(
                    new Outcome.FieldSpec("zip", "String"),
                    new Outcome.FieldSpec("age", "int")));

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .contains("Person(zip: String, age: int)");
        }

        @Test
        @DisplayName("T6's own first failing test: a rule renders the US-08 transcript line, "
                + "quoted name and snippet id, no field list")
        void rendersTheUs08TranscriptLineForARule() {
            Outcome.Defined defined = new Outcome.Defined(4, SnippetKind.RULE, "adult", List.of());

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .isEqualTo("Defined rule \"adult\"  [snippet 4]");
        }

        @Test
        @DisplayName("an anonymous rule's generated name renders exactly like any other "
                + "rule's — nothing here knows it was generated (task T3)")
        void anAnonymousRulesGeneratedNameRendersLikeAnyOther() {
            Outcome.Defined defined = new Outcome.Defined(4, SnippetKind.RULE, "$anon$4", List.of());

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .isEqualTo("Defined rule \"$anon$4\"  [snippet 4]");
        }
    }

    @Nested
    @DisplayName("Replaced")
    class ReplacedRendering {

        @Test
        @DisplayName("names both the new and the previous snippet")
        void namesBothSnippets() {
            Outcome.Replaced replaced = new Outcome.Replaced(7, 2, SnippetKind.DECLARE, "Person", List.of(
                    new Outcome.FieldSpec("name", "String")));

            assertThat(TextRenderer.render(replaced, PLAIN).orElseThrow())
                    .contains("Replaced type Person  [snippet 7, was snippet 2]");
        }

        @Test
        @DisplayName("a rule renders the US-14 transcript line, with a quoted name")
        void rendersTheUs14TranscriptLineForARule() {
            Outcome.Replaced replaced = new Outcome.Replaced(6, 4, SnippetKind.RULE, "adult", List.of());

            assertThat(TextRenderer.render(replaced, PLAIN).orElseThrow())
                    .isEqualTo("Replaced rule \"adult\"  [snippet 6, was snippet 4]");
        }
    }

    @Nested
    @DisplayName("Rejected")
    class RejectedRendering {

        @Test
        @DisplayName("a located diagnostic quotes the offending line, with no caret when the "
                + "engine gave no column (the US-15 transcript's own example)")
        void aLocatedDiagnosticWithNoColumnHasNoCaret() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(Optional.of(new SnippetId(2)),
                    "unable to resolve type 'Persn'", 3, OptionalInt.empty(),
                    "    $p : Persn(age >= 18)");

            String rendered = TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)), PLAIN)
                    .orElseThrow();

            assertThat(rendered)
                    .contains("Error: unable to resolve type 'Persn'")
                    .contains("at line 3")
                    .contains("$p : Persn(age >= 18)")
                    .doesNotContain("^")
                    .contains("Snippet rejected. Rule base and working memory unchanged.");
        }

        @Test
        @DisplayName("a diagnostic with a column draws a caret aligned under the offending "
                + "position")
        void aDiagnosticWithAColumnDrawsAnAlignedCaret() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(Optional.of(new SnippetId(5)),
                    "cannot resolve supertype 'Mammal'", 1, OptionalInt.of(21),
                    "declare Dog extends Mammal");

            String rendered = TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)), PLAIN)
                    .orElseThrow();
            List<String> lines = rendered.lines().toList();
            int sourceLineIndex = indexOfLineContaining(lines, "declare Dog extends Mammal");
            String caretLine = lines.get(sourceLineIndex + 1);

            assertThat(caretLine.indexOf('^') - lines.get(sourceLineIndex).indexOf('d'))
                    .as("the caret sits under 'Mammal' (column 21), not the start of the line")
                    .isEqualTo(20);
        }

        @Test
        @DisplayName("a diagnostic the mapper could not locate reports the message alone, "
                + "inventing neither a line nor a quoted line")
        void anUnlocatedDiagnosticReportsTheMessageAlone() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(Optional.of(new SnippetId(9)),
                    "some obscure engine complaint", -4, OptionalInt.empty(), "");

            String rendered = TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)), PLAIN)
                    .orElseThrow();

            assertThat(rendered)
                    .contains("Error: some obscure engine complaint")
                    .doesNotContain("at line")
                    .contains("Snippet rejected. Rule base and working memory unchanged.");
        }

        @Test
        @DisplayName("several independent errors are all reported, not truncated (US-15)")
        void severalErrorsAreAllReported() {
            Outcome.Diagnostic first = new Outcome.Diagnostic(Optional.of(new SnippetId(1)), "first problem",
                    1, OptionalInt.empty(), "one");
            Outcome.Diagnostic second = new Outcome.Diagnostic(Optional.of(new SnippetId(1)), "second problem",
                    2, OptionalInt.empty(), "two");

            String rendered = TextRenderer.render(new Outcome.Rejected(List.of(first, second)), PLAIN)
                    .orElseThrow();

            assertThat(rendered).contains("first problem").contains("second problem");
        }

        @Test
        @DisplayName("--quiet does not suppress errors (P-7)")
        void quietDoesNotSuppressErrors() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(Optional.of(new SnippetId(1)), "broken",
                    1, OptionalInt.empty(), "x");

            assertThat(TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)),
                    new TextRenderer.Options(false, true)))
                    .isPresent();
        }

        @Test
        @DisplayName("colour, when enabled, marks the error text without changing its content")
        void colourWrapsWithoutChangingContent() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(Optional.of(new SnippetId(1)), "broken",
                    1, OptionalInt.empty(), "x");

            String plain = TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)), PLAIN)
                    .orElseThrow();
            String coloured = TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)),
                    new TextRenderer.Options(true, false)).orElseThrow();

            assertThat(plain).doesNotContain("[");
            assertThat(coloured).contains("[").contains("broken");
        }

        private int indexOfLineContaining(List<String> lines, String text) {
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).contains(text)) {
                    return i;
                }
            }
            throw new AssertionError("no line contains: " + text);
        }
    }

    @Nested
    @DisplayName("NoOp")
    class NoOpRendering {

        @Test
        @DisplayName("renders the explanation verbatim — P-7 requires a no-op to say so")
        void rendersTheExplanation() {
            assertThat(TextRenderer.render(new Outcome.NoOp("nothing to cancel"), PLAIN).orElseThrow())
                    .contains("nothing to cancel");
        }
    }

    @Nested
    @DisplayName("--quiet (P-7: suppresses confirmations, never errors)")
    class QuietMode {

        private final TextRenderer.Options quiet = new TextRenderer.Options(false, true);

        @Test
        @DisplayName("suppresses Defined")
        void suppressesDefined() {
            Outcome.Defined defined = new Outcome.Defined(1, SnippetKind.DECLARE, "Person",
                    List.of(new Outcome.FieldSpec("name", "String")));

            assertThat(TextRenderer.render(defined, quiet)).isEmpty();
        }

        @Test
        @DisplayName("suppresses Replaced")
        void suppressesReplaced() {
            Outcome.Replaced replaced = new Outcome.Replaced(7, 2, SnippetKind.DECLARE, "Person",
                    List.of(new Outcome.FieldSpec("name", "String")));

            assertThat(TextRenderer.render(replaced, quiet)).isEmpty();
        }

        @Test
        @DisplayName("suppresses NoOp")
        void suppressesNoOp() {
            assertThat(TextRenderer.render(new Outcome.NoOp("nothing changed"), quiet)).isEmpty();
        }
    }
}
