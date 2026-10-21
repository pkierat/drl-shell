package dev.kierat.drlshell.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.SessionId;
import dev.kierat.drlshell.engine.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;

/**
 * {@code TextRenderer} turns each {@code Outcome} case into exactly what the stories transcribe,
 * with no stream writes - every assertion here is on the returned
 * {@code String}, never on captured output. {@code Defined}/{@code Replaced}/{@code Rejected}/
 * {@code NoOp} are the declaration and rule subset; {@code Inserted}/{@code InsertedMany} are the
 * insert subset.
 */
class TextRendererTest {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);
    private static final TextRenderer.Options COLOR_ENABLED =
            new TextRenderer.Options(true, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    @Nested
    @DisplayName("Defined")
    class DefinedRendering {

        @Test
        @DisplayName("renders exactly the story's transcript line for a two-field declaration")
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
        @DisplayName("a rule renders the story's transcript line: quoted name and snippet id, no field list")
        void rendersTheUs08TranscriptLineForARule() {
            Outcome.Defined defined = new Outcome.Defined(4, SnippetKind.RULE, "adult", List.of());

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .isEqualTo("Defined rule \"adult\"  [snippet 4]");
        }

        @Test
        @DisplayName("an anonymous rule's generated name renders exactly like any other "
                + "rule's - nothing here knows it was generated")
        void anAnonymousRulesGeneratedNameRendersLikeAnyOther() {
            Outcome.Defined defined = new Outcome.Defined(4, SnippetKind.RULE, "$anon$4", List.of());

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .isEqualTo("Defined rule \"$anon$4\"  [snippet 4]");
        }

        @Test
        @DisplayName("a function renders its parameter list using the field-list "
                + "'name: type' convention, bare name, no quotes")
        void rendersAFunctionsSignature() {
            Outcome.Defined defined = new Outcome.Defined(6, SnippetKind.FUNCTION, "twice",
                    List.of(new Outcome.FieldSpec("n", "int")));

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .isEqualTo("Defined function twice(n: int)  [snippet 6]");
        }

        @Test
        @DisplayName("a query renders the story's own transcript line exactly - "
                + "quoted name, raw 'type name' parameter order, no colons")
        void rendersTheUs10TranscriptLineForAQuery() {
            Outcome.Defined defined = new Outcome.Defined(5, SnippetKind.QUERY, "adults",
                    List.of(new Outcome.FieldSpec("minAge", "int")));

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .isEqualTo("Defined query \"adults\"(int minAge)  [snippet 5]");
        }

        @Test
        @DisplayName("a parameterless query renders empty parens, not an omitted pair")
        void aParameterlessQueryRendersEmptyParens() {
            Outcome.Defined defined = new Outcome.Defined(5, SnippetKind.QUERY, "everyone", List.of());

            assertThat(TextRenderer.render(defined, PLAIN).orElseThrow())
                    .isEqualTo("Defined query \"everyone\"()  [snippet 5]");
        }

        @Test
        @DisplayName("IMPORT and GLOBAL are unreachable through Defined today, but the "
                + "switch is exhaustive and degrades honestly rather than throwing")
        void importAndGlobalDegradeHonestlyRatherThanThrowing() {
            Outcome.Defined importDefined = new Outcome.Defined(1, SnippetKind.IMPORT, "com.acme.Order", List.of());
            Outcome.Defined globalDefined = new Outcome.Defined(2, SnippetKind.GLOBAL, "auditLog", List.of());

            assertThat(TextRenderer.render(importDefined, PLAIN).orElseThrow())
                    .isEqualTo("Defined import com.acme.Order");
            assertThat(TextRenderer.render(globalDefined, PLAIN).orElseThrow())
                    .isEqualTo("Defined global auditLog");
        }
    }

    @Nested
    @DisplayName("Replaced (RULE, FUNCTION and QUERY - DECLARE renders as TypeRedefined)")
    class ReplacedRendering {

        @Test
        @DisplayName("a rule renders the redefinition transcript line, with a quoted name")
        void rendersTheUs14TranscriptLineForARule() {
            Outcome.Replaced replaced = new Outcome.Replaced(6, 4, SnippetKind.RULE, "adult", List.of());

            assertThat(TextRenderer.render(replaced, PLAIN).orElseThrow())
                    .isEqualTo("Replaced rule \"adult\"  [snippet 6, was snippet 4]");
        }

        @Test
        @DisplayName("a function renders a bare, unquoted name")
        void rendersAReplacedFunctionWithABareName() {
            Outcome.Replaced replaced = new Outcome.Replaced(3, 1, SnippetKind.FUNCTION, "twice", List.of());

            assertThat(TextRenderer.render(replaced, PLAIN).orElseThrow())
                    .isEqualTo("Replaced function twice  [snippet 3, was snippet 1]");
        }

        @Test
        @DisplayName("a query renders a quoted name, like a rule's")
        void rendersAReplacedQueryWithAQuotedName() {
            Outcome.Replaced replaced = new Outcome.Replaced(7, 5, SnippetKind.QUERY, "adults", List.of());

            assertThat(TextRenderer.render(replaced, PLAIN).orElseThrow())
                    .isEqualTo("Replaced query \"adults\"  [snippet 7, was snippet 5]");
        }

        @Test
        @DisplayName("DECLARE, IMPORT and GLOBAL are unreachable through Replaced today, "
                + "but the switch is exhaustive and degrades honestly rather than throwing")
        void declareImportAndGlobalDegradeHonestlyRatherThanThrowing() {
            Outcome.Replaced declareReplaced = new Outcome.Replaced(2, 1, SnippetKind.DECLARE, "Person", List.of());
            Outcome.Replaced importReplaced =
                    new Outcome.Replaced(2, 1, SnippetKind.IMPORT, "com.acme.Order", List.of());
            Outcome.Replaced globalReplaced = new Outcome.Replaced(2, 1, SnippetKind.GLOBAL, "auditLog", List.of());

            assertThat(TextRenderer.render(declareReplaced, PLAIN).orElseThrow())
                    .isEqualTo("Replaced type Person  [snippet 2, was snippet 1]");
            assertThat(TextRenderer.render(importReplaced, PLAIN).orElseThrow())
                    .isEqualTo("Replaced import com.acme.Order  [snippet 2, was snippet 1]");
            assertThat(TextRenderer.render(globalReplaced, PLAIN).orElseThrow())
                    .isEqualTo("Replaced global auditLog  [snippet 2, was snippet 1]");
        }
    }

    @Nested
    @DisplayName("a redefinition that keeps facts")
    class KeptFactsRendering {

        @Test
        @DisplayName("names how many facts it kept on its first line")
        void namesTheKeptCount() {
            Outcome.TypeRedefined redefined = new Outcome.TypeRedefined(7, 2, "Person", List.of(), List.of(), 3);

            assertThat(TextRenderer.render(redefined, PLAIN).orElseThrow())
                    .isEqualTo("Replaced type Person  [snippet 7, was snippet 2]. Kept 3 fact(s).");
        }

        @Test
        @DisplayName("lists what it retracted under the kept count, and the refresh under both")
        void listsRetractedFactsAndTheRefresh() {
            Outcome.TypeRedefined redefined = new Outcome.TypeRedefined(8, 7, "Person", List.of(),
                    List.of(new Outcome.FactRow(1, "Person", List.of(
                            new Outcome.FieldValue("name", "\"Ann\""),
                            new Outcome.FieldValue("age", "31")))), 1);
            Outcome refreshed = new Outcome.WorkingMemoryRefreshed(redefined, 1,
                    Outcome.WorkingMemoryRefreshed.Reason.REDEFINITION);

            assertThat(TextRenderer.render(refreshed, PLAIN).orElseThrow()).isEqualTo(
                    """
                    Replaced type Person  [snippet 8, was snippet 7]. Kept 1 fact(s).
                    Retracted 1 fact(s) - a type change invalidates them:
                      Person(name="Ann", age=31)
                    Copy the values above to re-insert them.
                    Working memory refreshed for the redefinition - 1 live fact(s) carried over and \
                    eligible to match and fire again.""");
        }

        @Test
        @DisplayName("the agenda-group refresh keeps its own wording")
        void theAgendaGroupRefreshKeepsItsWording() {
            Outcome refreshed = new Outcome.WorkingMemoryRefreshed(
                    new Outcome.Defined(3, SnippetKind.RULE, "grouped", List.of()), 2,
                    Outcome.WorkingMemoryRefreshed.Reason.NEW_AGENDA_GROUP);

            assertThat(TextRenderer.render(refreshed, PLAIN).orElseThrow()).endsWith(
                    "Working memory refreshed for the new agenda group - 2 live fact(s) carried over and "
                            + "eligible to match and fire again.");
        }
    }

    @Nested
    @DisplayName("TypeRedefined")
    class TypeRedefinedRendering {

        @Test
        @DisplayName("no facts retracted renders exactly the "
                + "same first line Replaced used to, and nothing more")
        void namesBothSnippetsWithNoFactsRetracted() {
            Outcome.TypeRedefined redefined = new Outcome.TypeRedefined(7, 2, "Person",
                    List.of(new Outcome.FieldSpec("name", "String")), List.of(), 0);

            assertThat(TextRenderer.render(redefined, PLAIN).orElseThrow())
                    .isEqualTo("Replaced type Person  [snippet 7, was snippet 2]");
        }

        @Test
        @DisplayName("retracted facts are listed underneath, in the assignment notation, "
                + "with the story transcript's own wording")
        void retractedFactsAreListedUnderneath() {
            Outcome.TypeRedefined redefined = new Outcome.TypeRedefined(7, 2, "Person", List.of(),
                    List.of(
                            new Outcome.FactRow(1, "Person", List.of(
                                    new Outcome.FieldValue("name", "\"Ann\""),
                                    new Outcome.FieldValue("age", "31"))),
                            new Outcome.FactRow(2, "Person", List.of(
                                    new Outcome.FieldValue("name", "\"Bob\""),
                                    new Outcome.FieldValue("age", "12")))), 0);

            assertThat(TextRenderer.render(redefined, PLAIN).orElseThrow()).isEqualTo(
                    """
                    Replaced type Person  [snippet 7, was snippet 2]
                    Retracted 2 fact(s) - a type change invalidates them:
                      Person(name="Ann", age=31)
                      Person(name="Bob", age=12)
                    Copy the values above to re-insert them.""");
        }

        @Test
        @DisplayName("retracted rows of more than one type render each in its own "
                + "type - the header names no single type, since it may not have one")
        void retractedFactsOfMoreThanOneTypeRenderEachInItsOwnType() {
            Outcome.TypeRedefined redefined = new Outcome.TypeRedefined(7, 2, "Person", List.of(),
                    List.of(
                            new Outcome.FactRow(1, "Person", List.of(
                                    new Outcome.FieldValue("name", "\"Ann\""))),
                            new Outcome.FactRow(2, "Order", List.of(
                                    new Outcome.FieldValue("total", "9.99")))), 0);

            assertThat(TextRenderer.render(redefined, PLAIN).orElseThrow()).isEqualTo(
                    """
                    Replaced type Person  [snippet 7, was snippet 2]
                    Retracted 2 fact(s) - a type change invalidates them:
                      Person(name="Ann")
                      Order(total=9.99)
                    Copy the values above to re-insert them.""");
        }
    }

    @Nested
    @DisplayName("TypeRedefinitionFailed")
    class TypeRedefinitionFailedRendering {

        @Test
        @DisplayName("states the redefinition failed, the "
                + "previous type remains in force, and lists what could not be restored")
        void statesTheFailureAndListsWhatCouldNotBeRestored() {
            Outcome.TypeRedefinitionFailed failed = new Outcome.TypeRedefinitionFailed(
                    List.of(new Outcome.Diagnostic(null, "unable to resolve type 'Bogus'", 3, null, "")),
                    "Person",
                    List.of(new Outcome.FactRow(1, "Person", List.of(
                            new Outcome.FieldValue("name", "\"Ann\""),
                            new Outcome.FieldValue("age", "31")))), 0);

            String rendered = TextRenderer.render(failed, PLAIN).orElseThrow();

            assertThat(rendered).contains("unable to resolve type 'Bogus'");
            assertThat(rendered).contains("Person");
            assertThat(rendered).contains("Person(name=\"Ann\", age=31)");
            assertThat(rendered)
                    .as("must not claim the ordinary no-corruption promise a plain Rejected makes, "
                            + "since here it did not hold")
                    .doesNotContain("Rule base and working memory unchanged");
            assertThat(rendered)
                    .as("'the shell states plainly that this command could not fully "
                            + "honor its usual guarantee' - positively, not merely by omission")
                    .contains("could not be restored")
                    .contains("remains in force");
        }

        @Test
        @DisplayName("names how many facts it put back, and lists nothing when it put back every one")
        void namesWhatItPutBack() {
            Outcome.TypeRedefinitionFailed failed = new Outcome.TypeRedefinitionFailed(
                    List.of(new Outcome.Diagnostic(null, "boom", 1, null, "")), "Person", List.of(), 2);
            Outcome refreshed = new Outcome.WorkingMemoryRefreshed(failed, 3,
                    Outcome.WorkingMemoryRefreshed.Reason.REJECTED_REDEFINITION);

            String rendered = TextRenderer.render(refreshed, PLAIN).orElseThrow();

            assertThat(rendered)
                    .contains("Snippet rejected. The previous definition of Person remains in force.\n"
                            + "Put back 2 fact(s) under the restored definitions.\n"
                            + "Working memory refreshed for the rejected redefinition - 3 live fact(s) carried "
                            + "over and eligible to match and fire again.")
                    .doesNotContain("could not be restored")
                    .doesNotContain("Copy the values");
        }

        @Test
        @DisplayName("names what it put back above what it could not")
        void namesWhatItPutBackAboveWhatItCouldNot() {
            Outcome.TypeRedefinitionFailed failed = new Outcome.TypeRedefinitionFailed(
                    List.of(new Outcome.Diagnostic(null, "boom", 1, null, "")), "Person",
                    List.of(new Outcome.FactRow(3, "Order", List.of(new Outcome.FieldValue("total", "9.99")))), 1);

            assertThat(TextRenderer.render(failed, PLAIN).orElseThrow())
                    .contains("""
                            Snippet rejected. The previous definition of Person remains in force.
                            Put back 1 fact(s) under the restored definitions.
                            Retracted 1 fact(s)""")
                    .contains("could not be restored");
        }

        @Test
        @DisplayName("never suppressed by --quiet, the same discipline every error already follows")
        void neverSuppressedByQuiet() {
            Outcome.TypeRedefinitionFailed failed = new Outcome.TypeRedefinitionFailed(
                    List.of(new Outcome.Diagnostic(null, "broken", 1, null, "")),
                    "Person", List.of(new Outcome.FactRow(1, "Person", List.of())), 0);

            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(failed, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("Rejected")
    class RejectedRendering {

        @Test
        @DisplayName("a located diagnostic quotes the offending line, with no caret when the "
                + "engine gave no column - the story transcript's own example")
        void aLocatedDiagnosticWithNoColumnHasNoCaret() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(new SnippetId(2),
                    "unable to resolve type 'Persn'", 3, null,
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
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(new SnippetId(5),
                    "cannot resolve supertype 'Mammal'", 1, 21,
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
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(new SnippetId(9),
                    "some obscure engine complaint", -4, null, "");

            String rendered = TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)), PLAIN)
                    .orElseThrow();

            assertThat(rendered)
                    .contains("Error: some obscure engine complaint")
                    .doesNotContain("at line")
                    .contains("Snippet rejected. Rule base and working memory unchanged.");
        }

        @Test
        @DisplayName("several independent errors are all reported, not truncated")
        void severalErrorsAreAllReported() {
            Outcome.Diagnostic first = new Outcome.Diagnostic(new SnippetId(1), "first problem",
                    1, null, "one");
            Outcome.Diagnostic second = new Outcome.Diagnostic(new SnippetId(1), "second problem",
                    2, null, "two");

            String rendered = TextRenderer.render(new Outcome.Rejected(List.of(first, second)), PLAIN)
                    .orElseThrow();

            assertThat(rendered).contains("first problem").contains("second problem");
        }

        @Test
        @DisplayName("--quiet does not suppress errors")
        void quietDoesNotSuppressErrors() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(new SnippetId(1), "broken",
                    1, null, "x");

            assertThat(TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)),
                    new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH)))
                    .isPresent();
        }

        @Test
        @DisplayName("color, when enabled, marks the error text without changing its content")
        void colorWrapsWithoutChangingContent() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(new SnippetId(1), "broken",
                    1, null, "x");

            String plain = TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)), PLAIN)
                    .orElseThrow();
            String colored = TextRenderer.render(new Outcome.Rejected(List.of(diagnostic)),
                    new TextRenderer.Options(true, false, TextRenderer.DEFAULT_TABLE_WIDTH)).orElseThrow();

            assertThat(plain).doesNotContain("[");
            assertThat(colored).contains("[").contains("broken");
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
    @DisplayName("Inserted")
    class InsertedRendering {

        @Test
        @DisplayName("renders exactly the story's transcript line")
        void rendersTheUs16TranscriptLine() {
            Outcome.Inserted inserted = new Outcome.Inserted(1, "Person", List.of(
                    new Outcome.FieldValue("name", "\"Ann\""),
                    new Outcome.FieldValue("age", "30")));

            assertThat(TextRenderer.render(inserted, PLAIN).orElseThrow())
                    .isEqualTo("$1  Person(name=\"Ann\", age=30)");
        }

        @Test
        @DisplayName("fields render in the order FactCodec.fieldsOf reports them, not sorted")
        void fieldsRenderInDeclarationOrder() {
            Outcome.Inserted inserted = new Outcome.Inserted(2, "Person", List.of(
                    new Outcome.FieldValue("age", "12"),
                    new Outcome.FieldValue("name", "\"Bob\"")));

            assertThat(TextRenderer.render(inserted, PLAIN).orElseThrow())
                    .isEqualTo("$2  Person(age=12, name=\"Bob\")");
        }

        @Test
        @DisplayName("a null field renders as the literal text null, not blank")
        void aNullFieldRendersAsLiteralNull() {
            Outcome.Inserted inserted = new Outcome.Inserted(3, "Person",
                    List.of(new Outcome.FieldValue("name", "null")));

            assertThat(TextRenderer.render(inserted, PLAIN).orElseThrow())
                    .isEqualTo("$3  Person(name=null)");
        }
    }

    @Nested
    @DisplayName("InsertedMany: several facts from one \"/insert a; b\"")
    class InsertedManyRendering {

        @Test
        @DisplayName("renders one Inserted-shaped line per fact, in order")
        void rendersOneLinePerFact() {
            Outcome.InsertedMany many = new Outcome.InsertedMany(List.of(
                    new Outcome.Inserted(1, "Person", List.of(new Outcome.FieldValue("name", "\"Ann\""))),
                    new Outcome.Inserted(2, "Person", List.of(new Outcome.FieldValue("name", "\"Bob\"")))));

            assertThat(TextRenderer.render(many, PLAIN).orElseThrow())
                    .isEqualTo("$1  Person(name=\"Ann\")\n$2  Person(name=\"Bob\")");
        }
    }

    @Nested
    @DisplayName("FactReplaced")
    class FactReplacedRendering {

        @Test
        @DisplayName("renders exactly the story's transcript line - same shape as Inserted, no verb prefix")
        void rendersTheUs17TranscriptLine() {
            Outcome.FactReplaced replaced = new Outcome.FactReplaced(1, "Person", List.of(
                    new Outcome.FieldValue("name", "\"Ann\""),
                    new Outcome.FieldValue("age", "31")));

            assertThat(TextRenderer.render(replaced, PLAIN).orElseThrow())
                    .isEqualTo("$1  Person(name=\"Ann\", age=31)");
        }

        @Test
        @DisplayName("a field dropped from the update renders as the literal text null")
        void aDroppedFieldRendersAsLiteralNull() {
            Outcome.FactReplaced replaced = new Outcome.FactReplaced(1, "Person", List.of(
                    new Outcome.FieldValue("name", "null"),
                    new Outcome.FieldValue("age", "31")));

            assertThat(TextRenderer.render(replaced, PLAIN).orElseThrow())
                    .isEqualTo("$1  Person(name=null, age=31)");
        }
    }

    @Nested
    @DisplayName("FactReplacedMany: several facts from one \"/update --all\"")
    class FactReplacedManyRendering {

        @Test
        @DisplayName("renders one FactReplaced-shaped line per fact, in order")
        void rendersOneLinePerFact() {
            Outcome.FactReplacedMany many = new Outcome.FactReplacedMany(List.of(
                    new Outcome.FactReplaced(1, "Person", List.of(new Outcome.FieldValue("name", "\"Ann\""))),
                    new Outcome.FactReplaced(3, "Person", List.of(new Outcome.FieldValue("name", "\"Cid\"")))));

            assertThat(TextRenderer.render(many, PLAIN).orElseThrow())
                    .isEqualTo("$1  Person(name=\"Ann\")\n$3  Person(name=\"Cid\")");
        }
    }

    @Nested
    @DisplayName("Retracted")
    class RetractedRendering {

        @Test
        @DisplayName("renders the retracted fact prefixed "
                + "\"Retracted\", same field-value shape as Inserted")
        void rendersTheRetractedFactPrefixed() {
            Outcome.Retracted retracted = new Outcome.Retracted(2, "Person", List.of(
                    new Outcome.FieldValue("name", "\"Bob\""),
                    new Outcome.FieldValue("age", "12")));

            assertThat(TextRenderer.render(retracted, PLAIN).orElseThrow())
                    .isEqualTo("Retracted $2  Person(name=\"Bob\", age=12)");
        }
    }

    @Nested
    @DisplayName("RetractedMany: several facts from one \"/delete $1 $3\"")
    class RetractedManyRendering {

        @Test
        @DisplayName("renders one Retracted-shaped line per fact, in order")
        void rendersOneLinePerFact() {
            Outcome.RetractedMany many = new Outcome.RetractedMany(List.of(
                    new Outcome.Retracted(1, "Person", List.of(new Outcome.FieldValue("name", "\"Ann\""))),
                    new Outcome.Retracted(3, "Person", List.of(new Outcome.FieldValue("name", "\"Cid\"")))));

            assertThat(TextRenderer.render(many, PLAIN).orElseThrow())
                    .isEqualTo("Retracted $1  Person(name=\"Ann\")\nRetracted $3  Person(name=\"Cid\")");
        }
    }

    @Nested
    @DisplayName("AllRetracted: \"/delete --all\"")
    class AllRetractedRendering {

        @Test
        @DisplayName("renders the count only, in the same \"N fact(s)\" convention /facts uses")
        void rendersTheCountOnly() {
            assertThat(TextRenderer.render(new Outcome.AllRetracted(2), PLAIN).orElseThrow())
                    .isEqualTo("Retracted 2 fact(s).");
        }

        @Test
        @DisplayName("zero facts still renders, not suppressed")
        void rendersZeroToo() {
            assertThat(TextRenderer.render(new Outcome.AllRetracted(0), PLAIN).orElseThrow())
                    .isEqualTo("Retracted 0 fact(s).");
        }
    }

    @Nested
    @DisplayName("NoOp")
    class NoOpRendering {

        @Test
        @DisplayName("renders the explanation verbatim - a no-op has to say so")
        void rendersTheExplanation() {
            assertThat(TextRenderer.render(new Outcome.NoOp("nothing to cancel"), PLAIN).orElseThrow())
                    .contains("nothing to cancel");
        }

        @Test
        @DisplayName("marked 'Warning: ', the warning "
                + "channel - plain text, no ANSI, when color is disabled")
        void isMarkedAsAWarning() {
            String rendered = TextRenderer.render(
                    new Outcome.NoOp("'pattern' matches 0 facts"), PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("Warning: 'pattern' matches 0 facts");
        }

        @Test
        @DisplayName("colored yellow under colorEnabled")
        void isColoredYellowWhenColorEnabled() {
            String rendered = TextRenderer.render(
                    new Outcome.NoOp("'pattern' matches 0 facts"), COLOR_ENABLED).orElseThrow();

            assertThat(rendered).contains("[33m").contains("Warning: 'pattern' matches 0 facts").contains("[0m");
        }
    }

    @Nested
    @DisplayName("FactsListed")
    class FactsListedRendering {

        @Test
        @DisplayName("an aligned table, id/type/fact columns "
                + "each padded to their own widest value plus a fixed gap, followed by the "
                + "count - the story's own example data, though not its exact hand-typed "
                + "spacing (its two columns are not reproducible from a single uniform gap; "
                + "see the code comment on COLUMN_GAP)")
        void rendersAnAlignedTable() {
            Outcome.FactsListed listed = new Outcome.FactsListed(List.of(
                    new Outcome.FactRow(1, "Person", List.of(
                            new Outcome.FieldValue("name", "\"Anna\""),
                            new Outcome.FieldValue("age", "31"))),
                    new Outcome.FactRow(3, "Order", List.of(
                            new Outcome.FieldValue("buyer", "\"Anna\""),
                            new Outcome.FieldValue("total", "120.00")))));

            assertThat(TextRenderer.render(listed, PLAIN).orElseThrow()).isEqualTo(
                    """
                             id   type     fact
                             $1   Person   Person(name="Anna", age=31)
                             $3   Order    Order(buyer="Anna", total=120.00)
                            2 fact(s)""");
        }

        @Test
        @DisplayName("an empty listing renders the literal text 'no facts', not an empty table "
                + "(the story's own scenario)")
        void anEmptyListingRendersNoFacts() {
            assertThat(TextRenderer.render(new Outcome.FactsListed(List.of()), PLAIN).orElseThrow())
                    .isEqualTo("no facts");
        }

        @Test
        @DisplayName("the count printed is the real row count, never truncated")
        void theCountIsTheRealRowCount() {
            Outcome.FactsListed listed = new Outcome.FactsListed(List.of(
                    new Outcome.FactRow(1, "Person", List.of()),
                    new Outcome.FactRow(2, "Person", List.of()),
                    new Outcome.FactRow(3, "Person", List.of())));

            assertThat(TextRenderer.render(listed, PLAIN).orElseThrow()).endsWith("3 fact(s)");
        }

        @Test
        @DisplayName("a listing a limit cut short says how many it left out, and never that it took the first ones")
        void aLimitedListingSaysHowManyItLeftOut() {
            Outcome.FactsListed listed = new Outcome.FactsListed(List.of(
                    new Outcome.FactRow(4, "Order", List.of()),
                    new Outcome.FactRow(9, "Order", List.of())), null, 498);

            assertThat(TextRenderer.render(listed, PLAIN).orElseThrow())
                    .endsWith("2 of 500 fact(s) listed, in no particular order; 498 not listed");
        }

        @Test
        @DisplayName("a limited listing that left nothing out renders as any other listing")
        void aLimitedListingThatLeftNothingOutSaysNothingAboutIt() {
            Outcome.FactsListed listed = new Outcome.FactsListed(List.of(
                    new Outcome.FactRow(1, "Order", List.of())), null, 0);

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();
            assertThat(rendered).endsWith("1 fact(s)");
            assertThat(rendered).doesNotContain("not listed");
        }
    }

    @Nested
    @DisplayName("FactInspected")
    class FactInspectedRendering {

        @Test
        @DisplayName("every field renders on its own line, with its declared type")
        void everyFieldRendersWithItsDeclaredType() {
            Outcome.FactInspected inspected = new Outcome.FactInspected(1, "Person", List.of(
                    new Outcome.FactField("name", "String", "\"Ann\""),
                    new Outcome.FactField("age", "int", "30")));

            String rendered = TextRenderer.render(inspected, PLAIN).orElseThrow();

            assertThat(rendered)
                    .contains("$1  Person")
                    .contains("name: String = \"Ann\"")
                    .contains("age: int = 30");
        }

        @Test
        @DisplayName("the round trip: the trailing line is the bare value notation /insert <value> and /update $N <value> "
                + "accept - no '$N ' handle prefix, since that prefix is not itself part of a pasteable value")
        void trailingLineIsThePasteBackNotation() {
            Outcome.FactInspected inspected = new Outcome.FactInspected(1, "Person", List.of(
                    new Outcome.FactField("name", "String", "\"Ann\""),
                    new Outcome.FactField("age", "int", "30")));

            String rendered = TextRenderer.render(inspected, PLAIN).orElseThrow();

            assertThat(rendered.lines().toList()).last().isEqualTo("Person(name=\"Ann\", age=30)");
        }
    }

    @Nested
    @DisplayName("--quiet suppresses confirmations, never errors")
    class QuietMode {

        private final TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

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
            Outcome.Replaced replaced = new Outcome.Replaced(6, 4, SnippetKind.RULE, "adult", List.of());

            assertThat(TextRenderer.render(replaced, quiet)).isEmpty();
        }

        @Test
        @DisplayName("suppresses TypeRedefined")
        void suppressesTypeRedefined() {
            Outcome.TypeRedefined redefined = new Outcome.TypeRedefined(7, 2, "Person",
                    List.of(new Outcome.FieldSpec("name", "String")), List.of(), 0);

            assertThat(TextRenderer.render(redefined, quiet)).isEmpty();
        }

        @Test
        @DisplayName("suppresses NoOp")
        void suppressesNoOp() {
            assertThat(TextRenderer.render(new Outcome.NoOp("nothing changed"), quiet)).isEmpty();
        }

        @Test
        @DisplayName("suppresses Inserted, exactly as it does Defined/Replaced")
        void suppressesInserted() {
            Outcome.Inserted inserted = new Outcome.Inserted(1, "Person",
                    List.of(new Outcome.FieldValue("name", "\"Ann\"")));

            assertThat(TextRenderer.render(inserted, quiet)).isEmpty();
        }

        @Test
        @DisplayName("suppresses InsertedMany")
        void suppressesInsertedMany() {
            Outcome.InsertedMany many = new Outcome.InsertedMany(
                    List.of(new Outcome.Inserted(1, "Person", List.of())));

            assertThat(TextRenderer.render(many, quiet)).isEmpty();
        }

        @Test
        @DisplayName("does not suppress FactsListed - it is /facts' entire answer, not a "
                + "confirmation of a mutation")
        void doesNotSuppressFactsListed() {
            Outcome.FactsListed listed = new Outcome.FactsListed(
                    List.of(new Outcome.FactRow(1, "Person", List.of())));

            assertThat(TextRenderer.render(listed, quiet)).isPresent();
        }

        @Test
        @DisplayName("does not suppress FactInspected, for the same reason")
        void doesNotSuppressFactInspected() {
            Outcome.FactInspected inspected = new Outcome.FactInspected(1, "Person", List.of());

            assertThat(TextRenderer.render(inspected, quiet)).isPresent();
        }

        @Test
        @DisplayName("does not suppress RulesFired, for the same reason")
        void doesNotSuppressRulesFired() {
            Outcome.RulesFired fired =
                    new Outcome.RulesFired(1, List.of(new Outcome.RuleFiring("adult", 1)), false, "");

            assertThat(TextRenderer.render(fired, quiet)).isPresent();
        }

        @Test
        @DisplayName("does not suppress FireFailed, for the same reason")
        void doesNotSuppressFireFailed() {
            Outcome.FireFailed failed = new Outcome.FireFailed(0, List.of(), "boom", "kaboom", null, "");

            assertThat(TextRenderer.render(failed, quiet)).isPresent();
        }

        @Test
        @DisplayName("does not suppress QueryResult - it is /query's entire answer")
        void doesNotSuppressQueryResult() {
            Outcome.QueryResult result = new Outcome.QueryResult(List.of("$n"), List.of(), Outcome.Layout.TABLE);

            assertThat(TextRenderer.render(result, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("RulesFired")
    class RulesFiredRendering {

        @Test
        @DisplayName("the story's own two-rule transcript block")
        void rendersTheStorysOwnTwoRuleBlock() {
            Outcome.RulesFired fired = new Outcome.RulesFired(2, List.of(
                    new Outcome.RuleFiring("adult", 1),
                    new Outcome.RuleFiring("audit-customer", 1)), false, "");

            assertThat(TextRenderer.render(fired, PLAIN).orElseThrow()).isEqualTo("""
                    2 rule(s) fired:
                      "adult"           1
                      "audit-customer"  1""");
        }

        @Test
        @DisplayName("total == 0 renders the story's own literal wording, word for word")
        void zeroRendersTheStorysOwnWording() {
            Outcome.RulesFired fired = new Outcome.RulesFired(0, List.of(), false, "");

            assertThat(TextRenderer.render(fired, PLAIN).orElseThrow()).isEqualTo("0 rule(s) fired");
        }

        @Test
        @DisplayName("limitReached appends a line stating the bound was reached - never that "
                + "activations remain, which the boolean alone cannot verify (milestone review F4)")
        void limitReachedAppendsALine() {
            Outcome.RulesFired fired =
                    new Outcome.RulesFired(1, List.of(new Outcome.RuleFiring("adult", 1)), true, "");

            String rendered = TextRenderer.render(fired, PLAIN).orElseThrow();

            assertThat(rendered).contains("1 rule(s) fired:").contains("\"adult\"");
            assertThat(rendered).containsIgnoringCase("limit").containsIgnoringCase("reached");
            assertThat(rendered)
                    .as("limitReached==true does not mean something genuinely remains - the "
                            + "boolean cannot tell that case apart from an exactly-exhausted "
                            + "bound without a second, speculative fire, so the wording must not "
                            + "claim a remainder")
                    .doesNotContainIgnoringCase("remain");
        }

        @Test
        @DisplayName("a rule firing more than once is counted correctly, not re-derived from byRule.size()")
        void aRuleFiringMoreThanOnceIsCountedCorrectly() {
            Outcome.RulesFired fired =
                    new Outcome.RulesFired(3, List.of(new Outcome.RuleFiring("adult", 3)), false, "");

            assertThat(TextRenderer.render(fired, PLAIN).orElseThrow())
                    .isEqualTo("3 rule(s) fired:\n  \"adult\"  3");
        }

        @Test
        @DisplayName("captured consequence output is framed '> ', shown before the "
                + "summary - matching the story's own worked transcript order")
        void consequenceOutputIsFramedBeforeTheSummary() {
            Outcome.RulesFired fired = new Outcome.RulesFired(
                    1, List.of(new Outcome.RuleFiring("adult", 1)), false, "Anna is an adult");

            assertThat(TextRenderer.render(fired, PLAIN).orElseThrow()).isEqualTo("""
                    > Anna is an adult
                    1 rule(s) fired:
                      "adult"  1""");
        }

        @Test
        @DisplayName("no consequence output produces no frame at all, not an empty one")
        void noConsequenceOutputProducesNoFrame() {
            Outcome.RulesFired fired =
                    new Outcome.RulesFired(1, List.of(new Outcome.RuleFiring("adult", 1)), false, "");

            assertThat(TextRenderer.render(fired, PLAIN).orElseThrow())
                    .isEqualTo("1 rule(s) fired:\n  \"adult\"  1");
        }

        @Test
        @DisplayName("the frame is colored cyan under colorEnabled")
        void frameIsColoredCyan() {
            Outcome.RulesFired fired = new Outcome.RulesFired(
                    1, List.of(new Outcome.RuleFiring("adult", 1)), false, "Anna is an adult");

            String rendered = TextRenderer.render(fired, COLOR_ENABLED).orElseThrow();

            assertThat(rendered).contains("[36m").contains("> Anna is an adult").contains("[0m");
        }
    }

    @Nested
    @DisplayName("FireInterrupted")
    class FireInterruptedRendering {

        @Test
        @DisplayName("states the interruption first, then the wrapped outcome's own rendering "
                + "in full - \"reports the interruption and how many activations had fired\"")
        void statesInterruptionThenTheWrappedOutcome() {
            Outcome.RulesFired inner = new Outcome.RulesFired(
                    3, List.of(new Outcome.RuleFiring("looper", 3)), false, "");

            String rendered = TextRenderer.render(new Outcome.FireInterrupted(inner), PLAIN).orElseThrow();

            assertThat(rendered).containsIgnoringCase("interrupted")
                    .contains("3 rule(s) fired:")
                    .contains("\"looper\"  3");
            assertThat(rendered.indexOf("interrupted", 0))
                    .as("the interruption is stated before the fired count, not after")
                    .isLessThan(rendered.indexOf("3 rule(s) fired"));
        }

        @Test
        @DisplayName("never suppressed by --quiet - the fired count must always be visible, "
                + "the same reasoning RulesFired's own rendering already follows")
        void neverSuppressedByQuiet() {
            Outcome.RulesFired inner = new Outcome.RulesFired(
                    1, List.of(new Outcome.RuleFiring("looper", 1)), false, "");
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(new Outcome.FireInterrupted(inner), quiet)).isPresent();
        }

        @Test
        @DisplayName("wraps AgendaGroupFired the same way, naming the focused group")
        void wrapsAgendaGroupFiredTheSameWay() {
            Outcome.AgendaGroupFired inner = new Outcome.AgendaGroupFired(
                    "validate", 2, List.of(new Outcome.RuleFiring("validate", 2)), false, "");

            String rendered = TextRenderer.render(new Outcome.FireInterrupted(inner), PLAIN).orElseThrow();

            assertThat(rendered).containsIgnoringCase("interrupted").contains("validate");
        }
    }

    @Nested
    @DisplayName("FireFailed")
    class FireFailedRendering {

        @Test
        @DisplayName("names the rule and the exception's own message")
        void namesTheRuleAndMessage() {
            Outcome.FireFailed failed = new Outcome.FireFailed(0, List.of(), "boom", "kaboom", null, "");

            String rendered = TextRenderer.render(failed, PLAIN).orElseThrow();

            assertThat(rendered).contains("boom").contains("kaboom");
        }

        @Test
        @DisplayName("activations that fired before the throw are still reported, per-rule")
        void activationsBeforeTheThrowAreStillReported() {
            Outcome.FireFailed failed = new Outcome.FireFailed(
                    1, List.of(new Outcome.RuleFiring("increment", 1)), "boom", "kaboom", null, "");

            String rendered = TextRenderer.render(failed, PLAIN).orElseThrow();

            assertThat(rendered).contains("\"increment\"").contains("boom").contains("kaboom");
        }

        @Test
        @DisplayName("is colorised like a Rejected diagnostic, under the same colorEnabled option")
        void isColorisedLikeARejectedDiagnostic() {
            Outcome.FireFailed failed = new Outcome.FireFailed(0, List.of(), "boom", "kaboom", null, "");
            TextRenderer.Options colorEnabled = new TextRenderer.Options(true, false, TextRenderer.DEFAULT_TABLE_WIDTH);

            String rendered = TextRenderer.render(failed, colorEnabled).orElseThrow();

            assertThat(rendered).contains("[31m").contains("[0m");
        }

        @Test
        @DisplayName("with fire.stack-trace off (the default), the cause's stack trace "
                + "is not appended, unchanged from before this fragment existed")
        void stackTraceIsNotAppendedByDefault() {
            RuntimeException cause = new RuntimeException("kaboom");
            Outcome.FireFailed failed = new Outcome.FireFailed(0, List.of(), "boom", "kaboom", cause, "");

            String rendered = TextRenderer.render(failed, PLAIN).orElseThrow();

            assertThat(rendered).doesNotContain(getClass().getPackageName())
                    .doesNotContain("\tat ");
        }

        @Test
        @DisplayName("with fire.stack-trace on, the cause's own stack trace is appended")
        void stackTraceIsAppendedOnRequest() {
            RuntimeException cause = new RuntimeException("kaboom");
            Outcome.FireFailed failed = new Outcome.FireFailed(0, List.of(), "boom", "kaboom", cause, "");
            TextRenderer.Options stackTraceOnRequest =
                    new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH, true);

            String rendered = TextRenderer.render(failed, stackTraceOnRequest).orElseThrow();

            assertThat(rendered).contains("kaboom").contains("\tat ")
                    .contains(RuntimeException.class.getName());
        }

        @Test
        @DisplayName("with fire.stack-trace on but no cause carried, nothing is appended")
        void noStackTraceAppendedWhenCauseIsNull() {
            Outcome.FireFailed failed = new Outcome.FireFailed(0, List.of(), "boom", "kaboom", null, "");
            TextRenderer.Options stackTraceOnRequest =
                    new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH, true);

            String rendered = TextRenderer.render(failed, stackTraceOnRequest).orElseThrow();

            assertThat(rendered).doesNotContain("\tat ");
        }
    }

    @Nested
    @DisplayName("Shell.execute's own backstop, Outcome.InternalError")
    class InternalErrorRendering {

        @Test
        @DisplayName("is failure-shaped: never suppressed, always an Error:")
        void isFailureShapedAndNamesTheInput() {
            Outcome.InternalError error = new Outcome.InternalError("/reset", new IllegalArgumentException("boom"));

            assertThat(error.isFailure()).isTrue();
            String rendered = TextRenderer.render(error, PLAIN).orElseThrow();
            assertThat(rendered).contains("Error:").contains("/reset").contains("boom");
        }

        @Test
        @DisplayName("with fire.stack-trace off (the default), no stack trace is appended")
        void stackTraceIsNotAppendedByDefault() {
            Outcome.InternalError error = new Outcome.InternalError("/reset", new RuntimeException("boom"));

            String rendered = TextRenderer.render(error, PLAIN).orElseThrow();

            assertThat(rendered).doesNotContain("\tat ");
        }

        @Test
        @DisplayName("with fire.stack-trace on, the cause's own stack trace is appended - the "
                + "same opt-in toggle FireFailed already uses")
        void stackTraceIsAppendedOnRequest() {
            RuntimeException cause = new RuntimeException("boom");
            Outcome.InternalError error = new Outcome.InternalError("/reset", cause);
            TextRenderer.Options stackTraceOnRequest =
                    new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH, true);

            String rendered = TextRenderer.render(error, stackTraceOnRequest).orElseThrow();

            assertThat(rendered).contains("\tat ").contains(RuntimeException.class.getName());
        }
    }

    @Nested
    @DisplayName("QueryResult")
    class QueryResultRendering {

        @Test
        @DisplayName("the story's own three-column transcript block")
        void rendersTheStorysOwnTranscriptBlock() {
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n", "$a", "$t"),
                    List.of(new Outcome.QueryRow(List.of(
                            new Outcome.FieldValue("$n", "\"Anna\""),
                            new Outcome.FieldValue("$a", "31"),
                            new Outcome.FieldValue("$t", "120.00")))),
                    Outcome.Layout.TABLE);

            assertThat(TextRenderer.render(result, PLAIN).orElseThrow()).isEqualTo("""
                     $n       $a   $t
                     "Anna"   31   120.00
                    1 row(s)""");
        }

        @Test
        @DisplayName("columns are aligned to the widest value each holds, header included")
        void columnsAlignToTheWidestValue() {
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n"),
                    List.of(new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", "\"Christopher\""))),
                            new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", "\"Bo\"")))),
                    Outcome.Layout.TABLE);

            String rendered = TextRenderer.render(result, PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("""
                     $n
                     "Christopher"
                     "Bo"
                    2 row(s)""");
        }

        @Test
        @DisplayName("the row count is the real row count, printed as \"N row(s)\"")
        void theRowCountIsTheRealRowCount() {
            Outcome.QueryResult result = new Outcome.QueryResult(List.of("$n"),
                    List.of(new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", "1"))),
                            new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", "2"))),
                            new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", "3")))),
                    Outcome.Layout.TABLE);

            assertThat(TextRenderer.render(result, PLAIN).orElseThrow()).endsWith("3 row(s)");
        }

        @Test
        @DisplayName("an empty result (TABLE) renders the column headers, then \"0 row(s)\", no data rows")
        void anEmptyTableResultRendersHeadersThenZeroRows() {
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n", "$a"), List.of(), Outcome.Layout.TABLE);

            assertThat(TextRenderer.render(result, PLAIN).orElseThrow()).isEqualTo("""
                     $n   $a
                    0 row(s)""");
        }
    }

    @Nested
    @DisplayName("QueryResult truncation and layouts")
    class QueryResultLayouts {

        private static final TextRenderer.Options NARROW = new TextRenderer.Options(false, false, 20);

        @Test
        @DisplayName("TABLE: a value cell wider than the table width is truncated with an ellipsis")
        void tableTruncatesAnOverlongValue() {
            String longValue = "\"" + "x".repeat(30) + "\"";
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n"),
                    List.of(new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", longValue)))),
                    Outcome.Layout.TABLE);

            String rendered = TextRenderer.render(result, NARROW).orElseThrow();

            assertThat(rendered)
                    .as("truncated to tableWidth - 3 (17) characters plus \"...\"")
                    .contains("\"" + "x".repeat(16) + "...")
                    .doesNotContain(longValue);
        }

        @Test
        @DisplayName("TABLE: a header cell is never truncated, only value cells")
        void tableNeverTruncatesAHeaderCell() {
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n"),
                    List.of(new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", "\"short\"")))),
                    Outcome.Layout.TABLE);

            String rendered = TextRenderer.render(result, NARROW).orElseThrow();

            assertThat(rendered).contains("$n").contains("\"short\"").doesNotContain("...");
        }

        @Test
        @DisplayName("WRAP: the same aligned table, but an overlong value is rendered in full")
        void wrapRendersAnOverlongValueInFull() {
            String longValue = "\"" + "x".repeat(30) + "\"";
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n"),
                    List.of(new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", longValue)))),
                    Outcome.Layout.WRAP);

            String rendered = TextRenderer.render(result, NARROW).orElseThrow();

            assertThat(rendered).contains(longValue).doesNotContain("...").contains("1 row(s)");
        }

        @Test
        @DisplayName("VERTICAL: one \"column: value\" line per cell, a blank line between rows, "
                + "values never truncated")
        void verticalRendersColumnValueBlocksSeparatedByABlankLine() {
            String longValue = "\"" + "x".repeat(30) + "\"";
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n", "$a"),
                    List.of(new Outcome.QueryRow(List.of(
                                    new Outcome.FieldValue("$n", longValue),
                                    new Outcome.FieldValue("$a", "31"))),
                            new Outcome.QueryRow(List.of(
                                    new Outcome.FieldValue("$n", "\"Bo\""),
                                    new Outcome.FieldValue("$a", "12")))),
                    Outcome.Layout.VERTICAL);

            String rendered = TextRenderer.render(result, NARROW).orElseThrow();

            assertThat(rendered).isEqualTo(
                    "$n: " + longValue + "\n"
                            + "$a: 31\n"
                            + "\n"
                            + "$n: \"Bo\"\n"
                            + "$a: 12\n"
                            + "\n"
                            + "2 row(s)");
        }

        @Test
        @DisplayName("VERTICAL: an empty result renders \"0 row(s)\" alone, no header")
        void verticalEmptyResultRendersZeroRowsAlone() {
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n"), List.of(), Outcome.Layout.VERTICAL);

            assertThat(TextRenderer.render(result, PLAIN).orElseThrow()).isEqualTo("0 row(s)");
        }
    }

    @Nested
    @DisplayName("CommandsListed")
    class CommandsListedRendering {

        @Test
        @DisplayName("commands are grouped by topic, in "
                + "registration order, not sorted or interleaved")
        void groupsByTopicInRegistrationOrder() {
            Outcome.CommandsListed listed = new Outcome.CommandsListed(List.of(
                    new Outcome.CommandSummary("Working Memory", "insert", "/insert <value>", "insert help",
                            Outcome.CommandAvailabilityMark.AVAILABLE, null),
                    new Outcome.CommandSummary("Querying", "query", "/query <patterns>", "query help",
                            Outcome.CommandAvailabilityMark.AVAILABLE, null),
                    new Outcome.CommandSummary("Working Memory", "delete", "/delete $N", "delete help",
                            Outcome.CommandAvailabilityMark.AVAILABLE, null)));

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();

            int workingMemoryIndex = rendered.indexOf("Working Memory");
            int queryingIndex = rendered.indexOf("Querying");
            assertThat(workingMemoryIndex).isGreaterThanOrEqualTo(0);
            assertThat(queryingIndex).isGreaterThan(workingMemoryIndex);
            assertThat(rendered.indexOf("/insert")).isLessThan(rendered.indexOf("/delete"));
            assertThat(rendered).contains("/query").contains("query help");
        }

        @Test
        @DisplayName("each command's own help text appears on its line")
        void includesEachCommandsHelpText() {
            Outcome.CommandsListed listed = new Outcome.CommandsListed(List.of(
                    new Outcome.CommandSummary("Session Lifecycle", "help", "/help [<command>]",
                            "List every command, or show one command's full syntax and an example.",
                            Outcome.CommandAvailabilityMark.AVAILABLE, null)));

            assertThat(TextRenderer.render(listed, PLAIN).orElseThrow())
                    .contains("/help")
                    .contains("List every command, or show one command's full syntax and an example.");
        }

        @Test
        @DisplayName("never suppressed by --quiet - this is the command's entire answer, not a "
                + "confirmation of a mutation")
        void neverSuppressedByQuiet() {
            Outcome.CommandsListed listed = new Outcome.CommandsListed(
                    List.of(new Outcome.CommandSummary("Working Memory", "insert", "/insert <value>", "help",
                            Outcome.CommandAvailabilityMark.AVAILABLE, null)));
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(listed, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("CommandDetailed")
    class CommandDetailedRendering {

        @Test
        @DisplayName("shows the full syntax, the help text and an example")
        void showsSyntaxHelpAndExample() {
            Outcome.CommandDetailed detailed = new Outcome.CommandDetailed(
                    "insert", "/insert <value>[; <value>]",
                    "Construct and insert one or more facts into working memory.",
                    "/insert Person(name = \"Ann\", age = 30)",
                    Outcome.CommandAvailabilityMark.AVAILABLE, null);

            String rendered = TextRenderer.render(detailed, PLAIN).orElseThrow();

            assertThat(rendered)
                    .contains("/insert <value>[; <value>]")
                    .contains("Construct and insert one or more facts into working memory.")
                    .contains("/insert Person(name = \"Ann\", age = 30)");
        }
    }

    @Nested
    @DisplayName("UnknownCommand")
    class UnknownCommandRendering {

        @Test
        @DisplayName("states the command is unknown, by name")
        void statesTheCommandIsUnknown() {
            Outcome.UnknownCommand unknown = new Outcome.UnknownCommand("nonsense", List.of());

            assertThat(TextRenderer.render(unknown, PLAIN).orElseThrow())
                    .contains("nonsense")
                    .containsIgnoringCase("not a recognized command");
        }

        @Test
        @DisplayName("up to three suggestions are listed when any are close enough")
        void listsSuggestionsWhenPresent() {
            Outcome.UnknownCommand unknown = new Outcome.UnknownCommand("hlep", List.of("help"));

            assertThat(TextRenderer.render(unknown, PLAIN).orElseThrow()).contains("/help");
        }

        @Test
        @DisplayName("no suggestion text is added when there are none")
        void noSuggestionTextWhenEmpty() {
            Outcome.UnknownCommand unknown = new Outcome.UnknownCommand("nonsense", List.of());

            assertThat(TextRenderer.render(unknown, PLAIN).orElseThrow())
                    .doesNotContainIgnoringCase("did you mean");
        }

        @Test
        @DisplayName("never suppressed by --quiet - this is an error, not a confirmation")
        void neverSuppressedByQuiet() {
            Outcome.UnknownCommand unknown = new Outcome.UnknownCommand("nonsense", List.of());
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(unknown, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("SnippetsListed")
    class SnippetsListedRendering {

        @Test
        @DisplayName("an empty listing renders exactly "
                + "\"nothing is defined\", not an empty table")
        void emptyListingRendersNothingIsDefined() {
            Outcome.SnippetsListed listed = new Outcome.SnippetsListed(List.of());

            assertThat(TextRenderer.render(listed, PLAIN).orElseThrow()).isEqualTo("nothing is defined");
        }

        @Test
        @DisplayName("an aligned table with id, kind, status and headline columns, followed "
                + "by the row count")
        void rendersAnAlignedTableFollowedByTheCount() {
            Outcome.SnippetsListed listed = new Outcome.SnippetsListed(List.of(
                    new Outcome.SnippetSummary(1, SnippetKind.DECLARE, SnippetStatus.ACTIVE, "declare Person"),
                    new Outcome.SnippetSummary(2, SnippetKind.RULE, SnippetStatus.ACTIVE, "rule \"adult\"")));

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();

            assertThat(rendered)
                    .contains("1").contains("type").contains("active").contains("declare Person")
                    .contains("2").contains("rule").contains("rule \"adult\"")
                    .contains("2 snippet(s)");
        }

        @Test
        @DisplayName("--all shows overwritten and dropped snippets, each labeled")
        void allShowsOverwrittenAndDroppedSnippetsLabelled() {
            Outcome.SnippetsListed listed = new Outcome.SnippetsListed(List.of(
                    new Outcome.SnippetSummary(1, SnippetKind.DECLARE, SnippetStatus.OVERWRITTEN, "declare Person"),
                    new Outcome.SnippetSummary(2, SnippetKind.DECLARE, SnippetStatus.DROPPED, "declare Order"),
                    new Outcome.SnippetSummary(3, SnippetKind.DECLARE, SnippetStatus.ACTIVE, "declare Person")));

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();

            assertThat(rendered).contains("overwritten").contains("dropped").contains("active");
        }

        @Test
        @DisplayName("never suppressed by --quiet - this is the command's entire answer")
        void neverSuppressedByQuiet() {
            Outcome.SnippetsListed listed = new Outcome.SnippetsListed(List.of());
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(listed, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("SnippetShown")
    class SnippetShownRendering {

        @Test
        @DisplayName("the source reaches the rendered text "
                + "verbatim, character for character")
        void sourceReachesTheRenderedTextVerbatim() {
            String source = "declare Person\n    name : String\n    age  : int\nend";
            Outcome.SnippetShown shown = new Outcome.SnippetShown(4, SnippetKind.DECLARE, SnippetStatus.ACTIVE, source);

            String rendered = TextRenderer.render(shown, PLAIN).orElseThrow();

            assertThat(rendered).as("the exact source block, unaltered").endsWith(source);
        }

        @Test
        @DisplayName("a header identifies the snippet's id, kind and status")
        void headerIdentifiesIdKindAndStatus() {
            Outcome.SnippetShown shown = new Outcome.SnippetShown(4, SnippetKind.RULE, SnippetStatus.OVERWRITTEN, "rule \"adult\"\nwhen\nthen\nend");

            String rendered = TextRenderer.render(shown, PLAIN).orElseThrow();

            assertThat(rendered).contains("4").contains("rule").contains("overwritten");
        }
    }

    @Nested
    @DisplayName("RulesOverview")
    class RulesOverviewRendering {

        @Test
        @DisplayName("an empty rule list renders \"no rules\" "
                + "plus the (all-zero) summary line")
        void emptyRuleListRendersNoRulesPlusSummary() {
            Outcome.RulesOverview overview = new Outcome.RulesOverview(List.of(), 0, 0, 0, 0, 0);

            String rendered = TextRenderer.render(overview, PLAIN).orElseThrow();

            assertThat(rendered).contains("no rules");
        }

        @Test
        @DisplayName("a rule with an explicit agenda group shows it; one with none never "
                + "shows the engine's own default literal")
        void explicitAgendaGroupShownDefaultNever() {
            Outcome.RulesOverview overview = new Outcome.RulesOverview(List.of(
                    new Outcome.RuleSummary(2, "adult", 10, null),
                    new Outcome.RuleSummary(3, "vip", 0, "special")),
                    2, 1, 0, 0, 0);

            String rendered = TextRenderer.render(overview, PLAIN).orElseThrow();

            assertThat(rendered).contains("adult").contains("vip").contains("special");
            assertThat(rendered).doesNotContain("MAIN");
        }

        @Test
        @DisplayName("the summary line reports declared types, queries, functions, globals "
                + "and imports with correct English plurals")
        void summaryLineReportsCountsWithCorrectPlurals() {
            Outcome.RulesOverview overview = new Outcome.RulesOverview(List.of(), 1, 2, 0, 0, 1);

            String rendered = TextRenderer.render(overview, PLAIN).orElseThrow();

            assertThat(rendered).contains("1 declared type").contains("2 queries").contains("1 import");
        }

        @Test
        @DisplayName("never suppressed by --quiet - this is the command's entire answer")
        void neverSuppressedByQuiet() {
            Outcome.RulesOverview overview = new Outcome.RulesOverview(List.of(), 0, 0, 0, 0, 0);
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(overview, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("RuleDetailShown")
    class RuleDetailShownRendering {

        @Test
        @DisplayName("shows the attributes and the verbatim source")
        void showsAttributesAndVerbatimSource() {
            String source = "rule \"adult\"\nwhen\n    Person(age >= 18)\nthen\nend";
            Outcome.RuleDetailShown shown = new Outcome.RuleDetailShown(
                    2, "adult", 10, null, false, true, "java", source);

            String rendered = TextRenderer.render(shown, PLAIN).orElseThrow();

            assertThat(rendered).contains("adult").contains("10").contains("java").endsWith(source);
        }

        @Test
        @DisplayName("an explicit agenda group is shown; none never shows the engine's own "
                + "default literal")
        void explicitAgendaGroupShownDefaultNever() {
            Outcome.RuleDetailShown shown = new Outcome.RuleDetailShown(
                    3, "vip", 0, "special", false, false, "java", "rule \"vip\"\nend");

            assertThat(TextRenderer.render(shown, PLAIN).orElseThrow()).contains("special");
        }
    }

    @Nested
    @DisplayName("TypesListed")
    class TypesListedRendering {

        @Test
        @DisplayName("an empty listing renders \"no types\"")
        void emptyListingRendersNoTypes() {
            Outcome.TypesListed listed = new Outcome.TypesListed(List.of());

            assertThat(TextRenderer.render(listed, PLAIN).orElseThrow()).contains("no types");
        }

        @Test
        @DisplayName("each type's fields render one per line, with its origin")
        void eachTypesFieldsRenderOnePerLineWithOrigin() {
            Outcome.TypesListed listed = new Outcome.TypesListed(List.of(new Outcome.TypeSummary(
                    "Person",
                    List.of(new Outcome.FieldSpec("name", "String"), new Outcome.FieldSpec("age", "int")),
                    Outcome.TypeOrigin.DECLARED)));

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();

            assertThat(rendered).contains("Person").contains("name").contains("String")
                    .contains("age").contains("int").containsIgnoringCase("declared");
        }
    }

    @Nested
    @DisplayName("ConfirmationRequired")
    class ConfirmationRequiredRendering {

        @Test
        @DisplayName("names the action, lists each fact, and "
                + "ends with the yes/no/cancel trailer")
        void namesActionListsFactsAndEndsWithTrailer() {
            Outcome.ConfirmationRequired confirmation = new Outcome.ConfirmationRequired(
                    "drop type \"Person\"",
                    List.of(new Outcome.FactRow(1, "Person", List.of(new Outcome.FieldValue("name", "\"Ann\"")))));

            String rendered = TextRenderer.render(confirmation, PLAIN).orElseThrow();

            assertThat(rendered).contains("drop type \"Person\"")
                    .contains("Person(name=\"Ann\")")
                    .contains("yes").contains("no").contains("/cancel");
        }

        @Test
        @DisplayName("never suppressed by --quiet - this is a question, not a confirmation of "
                + "a mutation that already happened")
        void neverSuppressedByQuiet() {
            Outcome.ConfirmationRequired confirmation = new Outcome.ConfirmationRequired(
                    "drop type \"Person\"",
                    List.of(new Outcome.FactRow(1, "Person", List.of())));
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(confirmation, quiet)).isPresent();
        }

        @Test
        @DisplayName("once attributed, names which session is asking")
        void namesTheSessionOnceAttributed() {
            Outcome.ConfirmationRequired confirmation = new Outcome.ConfirmationRequired(
                    "drop type \"Person\"",
                    List.of(new Outcome.FactRow(1, "Person", List.of())))
                    .withSession(new SessionId(2), "api");

            String rendered = TextRenderer.render(confirmation, PLAIN).orElseThrow();

            assertThat(rendered).contains("api");
        }

        @Test
        @DisplayName("an attached session's question says so - the story's own "
                + "example form names the attachment, and it is the half that says why the "
                + "question is being asked at all")
        void namesTheAttachmentNotOnlyTheSession() {
            Outcome.ConfirmationRequired attached = new Outcome.ConfirmationRequired(
                    "retract 1 fact",
                    List.of(new Outcome.FactRow(1, "Person", List.of())), true)
                    .withSession(new SessionId(2), "api");

            String rendered = TextRenderer.render(attached, PLAIN).orElseThrow();

            assertThat(rendered).contains("api").contains("attached");
        }

        @Test
        @DisplayName("a local session's question is unchanged - naming "
                + "an attachment must not leak into the case that has none")
        void aLocalSessionsQuestionSaysNothingAboutAttachment() {
            Outcome.ConfirmationRequired local = new Outcome.ConfirmationRequired(
                    "retract 1 fact",
                    List.of(new Outcome.FactRow(1, "Person", List.of())))
                    .withSession(new SessionId(2), "scratch");

            String rendered = TextRenderer.render(local, PLAIN).orElseThrow();

            assertThat(rendered).contains("scratch").doesNotContain("attached");
        }

        @Test
        @DisplayName("with no session attributed, the rendering is byte-identical "
                + "to what a one-session shell already produced")
        void unattributedRenderingIsByteIdenticalToBefore() {
            Outcome.ConfirmationRequired confirmation = new Outcome.ConfirmationRequired(
                    "drop type \"Person\"",
                    List.of(new Outcome.FactRow(1, "Person", List.of(new Outcome.FieldValue("name", "\"Ann\"")))));

            String rendered = TextRenderer.render(confirmation, PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("drop type \"Person\"\n  $1  Person(name=\"Ann\")\n"
                    + "Type 'yes' to proceed, 'no' or /cancel to abandon it.");
        }
    }

    @Nested
    @DisplayName("Dropped")
    class DroppedRendering {

        @Test
        @DisplayName("a plain drop (no facts) is one line")
        void plainDropIsOneLine() {
            Outcome.Dropped dropped = new Outcome.Dropped(2, SnippetKind.RULE, "adult", List.of());

            String rendered = TextRenderer.render(dropped, PLAIN).orElseThrow();

            assertThat(rendered).contains("Dropped").contains("rule").contains("adult").contains("2");
        }

        @Test
        @DisplayName("a drop with retracted facts lists each one")
        void dropWithRetractedFactsListsEachOne() {
            Outcome.Dropped dropped = new Outcome.Dropped(1, SnippetKind.DECLARE, "Person",
                    List.of(new Outcome.FactRow(1, "Person", List.of(new Outcome.FieldValue("name", "\"Ann\"")))));

            String rendered = TextRenderer.render(dropped, PLAIN).orElseThrow();

            assertThat(rendered).contains("Person(name=\"Ann\")");
        }
    }

    @Nested
    @DisplayName("DropRefused")
    class DropRefusedRendering {

        @Test
        @DisplayName("names the target and the reason")
        void namesTargetAndReason() {
            Outcome.DropRefused refused = new Outcome.DropRefused(
                    "Person", "rule \"adult\" (snippet 2) uses it - drop it first");

            String rendered = TextRenderer.render(refused, PLAIN).orElseThrow();

            assertThat(rendered).contains("Person").contains("rule \"adult\" (snippet 2) uses it");
        }

        @Test
        @DisplayName("never suppressed by --quiet - an error, not a confirmation")
        void neverSuppressedByQuiet() {
            Outcome.DropRefused refused = new Outcome.DropRefused("Person", "no such snippet");
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(refused, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("Saved")
    class SavedRendering {

        @Test
        @DisplayName("names the path, the count, and states "
                + "plainly that only definitions were saved")
        void namesPathCountAndStatesOnlyDefinitionsWereSaved() {
            Outcome.Saved saved = new Outcome.Saved("rules.drl", 3);

            String rendered = TextRenderer.render(saved, PLAIN).orElseThrow();

            assertThat(rendered).contains("rules.drl").contains("3")
                    .containsIgnoringCase("working memory not included");
        }
    }

    @Nested
    @DisplayName("SaveFailed")
    class SaveFailedRendering {

        @Test
        @DisplayName("names the path and the reason")
        void namesPathAndReason() {
            Outcome.SaveFailed failed = new Outcome.SaveFailed("/no/such/dir/x.drl", "No such file or directory");

            String rendered = TextRenderer.render(failed, PLAIN).orElseThrow();

            assertThat(rendered).contains("/no/such/dir/x.drl").contains("No such file or directory");
        }

        @Test
        @DisplayName("never suppressed by --quiet - an error, not a confirmation")
        void neverSuppressedByQuiet() {
            Outcome.SaveFailed failed = new Outcome.SaveFailed("x.drl", "reason");
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(failed, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("FileLoaded")
    class FileLoadedRendering {

        @Test
        @DisplayName("a clean load names the path and the count")
        void aCleanLoadNamesPathAndCount() {
            Outcome.FileLoaded loaded = new Outcome.FileLoaded("x.drl", 2, 0, List.of());

            String rendered = TextRenderer.render(loaded, PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("Loaded 2 definition(s) from x.drl.");
        }

        @Test
        @DisplayName("a clean load is suppressed by --quiet, like Saved")
        void aCleanLoadIsSuppressedByQuiet() {
            Outcome.FileLoaded loaded = new Outcome.FileLoaded("x.drl", 2, 0, List.of());
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(loaded, quiet)).isEmpty();
        }

        @Test
        @DisplayName("a mixed outcome names the file line separately from the diagnostic's own "
                + "located line, and is never suppressed by --quiet")
        void aMixedOutcomeNamesTheFileLineAndIsNeverSuppressed() {
            Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(null, "unable to resolve type 'Broken'", 1, null, "");
            Outcome.FileLoaded loaded = new Outcome.FileLoaded("x.drl", 1, 1,
                    List.of(new Outcome.FileLoadFailure(5, List.of(diagnostic))));
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            String rendered = TextRenderer.render(loaded, quiet).orElseThrow();

            assertThat(rendered).contains("1 definition(s)").contains("1 failed")
                    .contains("file line 5").contains("unable to resolve type 'Broken'");
        }
    }

    @Nested
    @DisplayName("FileLoadRefused")
    class FileLoadRefusedRendering {

        @Test
        @DisplayName("names the path and the reason")
        void namesPathAndReason() {
            Outcome.FileLoadRefused refused = new Outcome.FileLoadRefused("no-such.drl", "No such file or directory");

            String rendered = TextRenderer.render(refused, PLAIN).orElseThrow();

            assertThat(rendered).contains("no-such.drl").contains("No such file or directory");
        }

        @Test
        @DisplayName("never suppressed by --quiet - an error, not a confirmation")
        void neverSuppressedByQuiet() {
            Outcome.FileLoadRefused refused = new Outcome.FileLoadRefused("x.drl", "reason");
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(refused, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("NonInteractiveConfirmationRefused")
    class NonInteractiveConfirmationRefusedRendering {

        @Test
        @DisplayName("names the question that could not be asked")
        void namesTheQuestion() {
            Outcome.NonInteractiveConfirmationRefused refused =
                    new Outcome.NonInteractiveConfirmationRefused("overwrite rules.drl");

            String rendered = TextRenderer.render(refused, PLAIN).orElseThrow();

            assertThat(rendered).contains("overwrite rules.drl").containsIgnoringCase("confirmation");
        }

        @Test
        @DisplayName("never suppressed by --quiet - an error, not a confirmation")
        void neverSuppressedByQuiet() {
            Outcome.NonInteractiveConfirmationRefused refused =
                    new Outcome.NonInteractiveConfirmationRefused("drop type \"Person\"");
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(refused, quiet)).isPresent();
        }

        @Test
        @DisplayName("a policy-driven refusal names both --force and --ask=none")
        void policyDrivenRefusalNamesBothWaysOut() {
            Outcome.NonInteractiveConfirmationRefused refused =
                    new Outcome.NonInteractiveConfirmationRefused("delete 1 fact", true);

            String rendered = TextRenderer.render(refused, PLAIN).orElseThrow();

            assertThat(rendered).contains("--force").contains("--ask=none");
        }

        @Test
        @DisplayName("a non-policy refusal (/save's overwrite) names only --force")
        void nonPolicyRefusalNamesOnlyForce() {
            Outcome.NonInteractiveConfirmationRefused refused =
                    new Outcome.NonInteractiveConfirmationRefused("overwrite rules.drl");

            String rendered = TextRenderer.render(refused, PLAIN).orElseThrow();

            assertThat(rendered).contains("--force").doesNotContain("--ask=none");
        }
    }

    @Nested
    @DisplayName("OverwriteConfirmationRequired")
    class OverwriteConfirmationRequiredRendering {

        @Test
        @DisplayName("names the path and asks yes/no/cancel")
        void namesPathAndAsksYesNoCancel() {
            Outcome.OverwriteConfirmationRequired confirmation =
                    new Outcome.OverwriteConfirmationRequired("rules.drl");

            String rendered = TextRenderer.render(confirmation, PLAIN).orElseThrow();

            assertThat(rendered).contains("rules.drl").contains("yes").contains("no").contains("/cancel");
        }

        @Test
        @DisplayName("never suppressed by --quiet - a question, not a confirmation of a "
                + "mutation that already happened")
        void neverSuppressedByQuiet() {
            Outcome.OverwriteConfirmationRequired confirmation =
                    new Outcome.OverwriteConfirmationRequired("rules.drl");
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(confirmation, quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("ClasspathListed")
    class ClasspathListedRendering {

        @Test
        @DisplayName("one entry per line, in resolution order")
        void oneEntryPerLineInResolutionOrder() {
            Outcome.ClasspathListed listed =
                    new Outcome.ClasspathListed(List.of("/a/target/classes", "/b/pricing.jar"));

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();

            assertThat(rendered.lines()).containsExactly("/a/target/classes", "/b/pricing.jar");
        }

        @Test
        @DisplayName("an empty classpath is stated, not rendered as a blank listing")
        void anEmptyClasspathIsStated() {
            String rendered = TextRenderer.render(
                    new Outcome.ClasspathListed(List.of()), PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("The session classpath is empty.");
        }

        @Test
        @DisplayName("never suppressed by --quiet - the command's entire answer, not a "
                + "confirmation of a mutation")
        void neverSuppressedByQuiet() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(new Outcome.ClasspathListed(List.of()), quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("ClasspathExtended")
    class ClasspathExtendedRendering {

        @Test
        @DisplayName("the story's transcript - resolved path, "
                + "then what the rebuild found")
        void followsTheStorysTranscript() {
            Outcome.ClasspathExtended extended = new Outcome.ClasspathExtended(
                    "/home/ann/projects/pricing/target/classes", 3, 1, 4);

            String rendered = TextRenderer.render(extended, PLAIN).orElseThrow();

            assertThat(rendered.lines()).containsExactly(
                    "Added: /home/ann/projects/pricing/target/classes",
                    "Rebuilt rule base: 3 rule(s), 1 query(-ies). 4 fact(s) preserved.");
        }

        @Test
        @DisplayName("suppressed by --quiet - it confirms a mutation")
        void suppressedByQuiet() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(
                    new Outcome.ClasspathExtended("/a", 0, 0, 0), quiet)).isEmpty();
        }
    }

    @Nested
    @DisplayName("ClasspathBatchExtended")
    class ClasspathBatchExtendedRendering {

        @Test
        @DisplayName("one confirmation naming how many entries, then the rebuild line a single add prints")
        void namesTheCountThenTheRebuild() {
            String rendered = TextRenderer.render(
                    new Outcome.ClasspathBatchExtended(List.of("/a", "/b", "/c"), 3, 1, 4), PLAIN).orElseThrow();

            assertThat(rendered.lines()).containsExactly(
                    "Added 3 classpath entries.",
                    "Rebuilt rule base: 3 rule(s), 1 query(-ies). 4 fact(s) preserved.");
        }

        @Test
        @DisplayName("suppressed by --quiet - it confirms a mutation")
        void suppressedByQuiet() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(
                    new Outcome.ClasspathBatchExtended(List.of("/a", "/b"), 0, 0, 0), quiet)).isEmpty();
        }
    }

    @Nested
    @DisplayName("ClasspathBatchRejected")
    class ClasspathBatchRejectedRendering {

        @Test
        @DisplayName("every refused entry is named with its own reason, and the batch says nothing was added")
        void namesEveryRefusedEntry() {
            String rendered = TextRenderer.render(new Outcome.ClasspathBatchRejected(List.of(
                    new Outcome.EntryRefusal("/nope", "no such path"),
                    new Outcome.EntryRefusal("/dup", "already on the session classpath")), List.of()),
                    PLAIN).orElseThrow();

            assertThat(rendered.lines()).containsExactly(
                    "Error: Cannot add these classpath entries; none was added:",
                    "  /nope: no such path",
                    "  /dup: already on the session classpath");
        }

        @Test
        @DisplayName("a batch that breaks definitions names each snippet with every reason, and the escape hatch")
        void namesBrokenSnippets() {
            String rendered = TextRenderer.render(new Outcome.ClasspathBatchRejected(List.of(),
                    List.of(new Outcome.BrokenSnippet(1, "Person", List.of("does not include field u")))),
                    PLAIN).orElseThrow();

            assertThat(rendered).contains("Cannot add these classpath entries")
                    .contains("snippet 1 (Person)")
                    .contains("does not include field u")
                    .contains("The session classpath is unchanged. /reset, then add these entries again");
        }

        @Test
        @DisplayName("never suppressed by --quiet - an error")
        void neverSuppressedByQuiet() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(new Outcome.ClasspathBatchRejected(
                    List.of(new Outcome.EntryRefusal("/nope", "no such path")), List.of()), quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("ClasspathRejected")
    class ClasspathRejectedRendering {

        @Test
        @DisplayName("a path that does not exist is named, with no escape-hatch advice to "
                + "clutter it")
        void namesAMissingPathWithoutAdvice() {
            Outcome.ClasspathRejected rejected =
                    new Outcome.ClasspathRejected("/nope", "no such path", List.of());

            String rendered = TextRenderer.render(rejected, PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("Error: Cannot add /nope: no such path");
            assertThat(rendered).doesNotContain("Restart");
        }

        @Test
        @DisplayName("every broken snippet is listed by id and name, with every reason "
                + "the engine gave, and the refusal names the escape hatch")
        void listsEveryBrokenSnippetAndNamesTheEscapeHatch() {
            Outcome.ClasspathRejected rejected = new Outcome.ClasspathRejected(
                    "/rival/classes", "it stops definitions in this session from compiling",
                    List.of(new Outcome.BrokenSnippet(1, "Person",
                                    List.of("does not include field u", "can't declare a different set of fields")),
                            new Outcome.BrokenSnippet(2, "greet",
                                    List.of("Unable to Analyse Expression name != null:"))));

            String rendered = TextRenderer.render(rejected, PLAIN).orElseThrow();

            assertThat(rendered).contains("snippet 1 (Person)")
                    .contains("does not include field u")
                    .contains("can't declare a different set of fields")
                    .contains("snippet 2 (greet)")
                    .contains("Unable to Analyse Expression")
                    .contains("The session classpath is unchanged")
                    .contains("/reset");
        }

        @Test
        @DisplayName("a failure against a path this shell never wrote keeps its raw name and "
                + "claims no snippet id")
        void aFailureWithNoSnippetIdKeepsItsRawName() {
            Outcome.ClasspathRejected rejected = new Outcome.ClasspathRejected("/rival", "reason",
                    List.of(new Outcome.BrokenSnippet(
                            null, "some/other/resource.drl", List.of("boom"))));

            String rendered = TextRenderer.render(rejected, PLAIN).orElseThrow();

            assertThat(rendered).contains("some/other/resource.drl").doesNotContain("snippet ");
        }

        @Test
        @DisplayName("never suppressed by --quiet - an error")
        void neverSuppressedByQuiet() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(
                    new Outcome.ClasspathRejected("/nope", "no such path", List.of()), quiet))
                    .isPresent();
        }
    }

    @Nested
    @DisplayName("Imported / Reimported / ImportRebindingRefused")
    class ImportRendering {

        @Test
        @DisplayName("an import names what it imported and its id")
        void anImportNamesWhatItImported() {
            String rendered = TextRenderer.render(
                    new Outcome.Imported(3, "Order", "com.acme.pricing.Order", false), PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("Imported com.acme.pricing.Order  [snippet 3]");
        }

        @Test
        @DisplayName("a static import says so")
        void aStaticImportSaysSo() {
            String rendered = TextRenderer.render(
                    new Outcome.Imported(4, "max", "java.lang.Math.max", true), PLAIN).orElseThrow();

            assertThat(rendered).contains("static").contains("java.lang.Math.max");
        }

        @Test
        @DisplayName("a re-import says plainly that nothing moved, so an author who typed it "
                + "twice is not left inferring it from a 'replaced' they cannot explain")
        void aReimportSaysNothingChanged() {
            String rendered = TextRenderer.render(
                    new Outcome.Reimported(5, 3, "Order", "com.acme.pricing.Order"), PLAIN).orElseThrow();

            assertThat(rendered).contains("snippet 5, was snippet 3").contains("nothing changed");
        }

        @Test
        @DisplayName("the rebinding refusal names both types, the snippet holding the binding, and the one way out")
        void theRefusalNamesBothTypesAndTheWayOut() {
            String rendered = TextRenderer.render(new Outcome.ImportRebindingRefused(
                    "Order", "com.acme.pricing.Order", 2, "com.acme.billing.Order"), PLAIN).orElseThrow();

            assertThat(rendered)
                    .contains("com.acme.billing.Order")
                    .contains("com.acme.pricing.Order")
                    .contains("snippet 2")
                    .contains("only once in a session")
                    .contains("/reset");
        }

        @Test
        @DisplayName("the refusal names '/reset', not 'restart the shell' - /reset exists now, so naming it is honest")
        void theRefusalNamesTheRealCommand() {
            String rendered = TextRenderer.render(new Outcome.ImportRebindingRefused(
                    "Order", "a.Order", 2, "b.Order"), PLAIN).orElseThrow();

            assertThat(rendered).contains("/reset").doesNotContain("Restart the shell");
        }

        @Test
        @DisplayName("--quiet suppresses the two confirmations and never the refusal")
        void quietSuppressesConfirmationsNeverTheRefusal() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(new Outcome.Imported(1, "Order", "a.Order", false), quiet)).isEmpty();
            assertThat(TextRenderer.render(new Outcome.Reimported(2, 1, "Order", "a.Order"), quiet)).isEmpty();
            assertThat(TextRenderer.render(
                    new Outcome.ImportRebindingRefused("Order", "a.Order", 1, "b.Order"), quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("the caret under a located column")
    class CaretRendering {

        private static Outcome.Rejected rejectedWith(String sourceLine, Integer column) {
            return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    new dev.kierat.drlshell.engine.SnippetId(2),
                    "Unable to resolve ObjectType 'Persn'", 2, column, sourceLine)));
        }

        @Test
        @DisplayName("the caret lands under the token, counting from the renderer's own gutter, "
                + "for a line the author indented")
        void theCaretLandsUnderTheToken() {
            String rendered = TextRenderer.render(rejectedWith("    when Persn(age > 18)", 10), PLAIN)
                    .orElseThrow();

            List<String> lines = rendered.lines().toList();
            int sourceIndex = lines.indexOf("      " + "    when Persn(age > 18)");
            assertThat(sourceIndex).as("the source line is quoted back under its own gutter").isNotNegative();

            String caretLine = lines.get(sourceIndex + 1);
            assertThat(caretLine.indexOf('^'))
                    .as("the caret sits directly under 'Persn' in the line above it")
                    .isEqualTo(lines.get(sourceIndex).indexOf("Persn"));
        }

        @Test
        @DisplayName("no column, no caret - the 1.0.0 diagnostic, unchanged")
        void noColumnMeansNoCaret() {
            assertThat(TextRenderer.render(rejectedWith("when Persn(age > 18)", null), PLAIN).orElseThrow())
                    .doesNotContain("^");
        }

        @Test
        @DisplayName("a source line far wider than the table width is never truncated, so a "
                + "caret cannot drift away from the character it points at")
        void aLongSourceLineIsNeverTruncated() {
            String longLine = "when Persn(name == \"" + "x".repeat(200) + "\")";
            TextRenderer.Options narrow = new TextRenderer.Options(false, false, 40);

            String rendered = TextRenderer.render(rejectedWith(longLine, 6), narrow).orElseThrow();

            assertThat(rendered)
                    .as("truncation is the query-result table's business and reaches no diagnostic")
                    .contains(longLine)
                    .doesNotContain("...");
            List<String> lines = rendered.lines().toList();
            int sourceIndex = lines.indexOf("      " + longLine);
            assertThat(lines.get(sourceIndex + 1).indexOf('^'))
                    .isEqualTo(lines.get(sourceIndex).indexOf("Persn"));
        }
    }

    @Nested
    @DisplayName("ClasspathRemoved / ClasspathRemovalRefused")
    class ClasspathRemovalRendering {

        private static final Outcome.FactRow PERSON = new Outcome.FactRow(1, "Person",
                List.of(new Outcome.FieldValue("age", "40")));

        @Test
        @DisplayName("a removal that cost nothing is a plain confirmation, suppressible by --quiet")
        void aCostlessRemovalIsAConfirmation() {
            Outcome.ClasspathRemoved removed =
                    new Outcome.ClasspathRemoved("/tmp/unused", List.of(), List.of(), 2, 1);

            assertThat(TextRenderer.render(removed, PLAIN).orElseThrow())
                    .contains("Removed: /tmp/unused")
                    .contains("every snippet id unchanged");
            assertThat(TextRenderer.render(removed,
                    new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH))).isEmpty();
        }

        @Test
        @DisplayName("a removal that cost facts names them with their values, and --quiet does "
                + "not suppress it - the same split FileLoaded and SessionReset already use")
        void aRemovalThatCostFactsIsNeverSuppressed() {
            Outcome.ClasspathRemoved removed =
                    new Outcome.ClasspathRemoved("/tmp/unused", List.of(PERSON), List.of(), 0, 0);

            assertThat(TextRenderer.render(removed,
                    new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH)).orElseThrow())
                    .contains("1 fact(s) retracted")
                    .contains("fact ids restart at $1")
                    .contains("Person")
                    .contains("40");
        }

        @Test
        @DisplayName("a lost global value is named, and the global is not claimed to be gone")
        void aLostGlobalValueIsNamed() {
            Outcome.ClasspathRemoved removed = new Outcome.ClasspathRemoved(
                    "/tmp/unused", List.of(), List.of("greeting"), 0, 0);

            assertThat(TextRenderer.render(removed, PLAIN).orElseThrow())
                    .contains("still declared")
                    .contains("greeting");
        }

        @Test
        @DisplayName("a refusal never borrows the add path's wording: it does not say 'Cannot "
                + "add', and it does not point at /reset, which would not help here")
        void aRefusalHasItsOwnWording() {
            Outcome.ClasspathRemovalRefused refused = new Outcome.ClasspathRemovalRefused(
                    "/tmp/orders", "definitions in this session need it",
                    List.of(new Outcome.BrokenSnippet(3, "orders", List.of("Unable to resolve Order"))));

            String rendered = TextRenderer.render(refused, PLAIN).orElseThrow();

            assertThat(rendered)
                    .contains("Cannot remove /tmp/orders")
                    .contains("snippet 3 (orders)")
                    .contains("Unable to resolve Order")
                    .doesNotContain("Cannot add")
                    .doesNotContain("/reset");
        }
    }

    @Nested
    @DisplayName("EditAbandoned")
    class EditAbandonedRendering {

        @Test
        @DisplayName("names the status the editor exited with - what tells this apart from an "
                + "unchanged file at the prompt")
        void namesTheExitStatus() {
            assertThat(TextRenderer.render(new Outcome.EditAbandoned(3), PLAIN).orElseThrow())
                    .contains("abandoned")
                    .contains("status 3");
        }

        @Test
        @DisplayName("a warning, not an error - nothing failed and nothing changed")
        void rendersAsAWarning() {
            assertThat(TextRenderer.render(new Outcome.EditAbandoned(1), PLAIN).orElseThrow())
                    .startsWith("Warning:");
        }

        @Test
        @DisplayName("suppressed by --quiet, exactly as an unchanged edit is - unlike a "
                + "dropped classpath entry, nothing here is irreversible")
        void suppressedByQuiet() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(new Outcome.EditAbandoned(1), quiet)).isEmpty();
        }
    }

    @Nested
    @DisplayName("SessionReset")
    class SessionResetRendering {

        @Test
        @DisplayName("the story's own literal wording, carrying no data")
        void reportsSessionReset() {
            assertThat(TextRenderer.render(new Outcome.SessionReset(List.of()), PLAIN))
                    .contains("Session reset.");
        }

        @Test
        @DisplayName("suppressed by --quiet - a confirmation of a mutation, like Dropped/Saved")
        void suppressedByQuiet() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(new Outcome.SessionReset(List.of()), quiet)).isEmpty();
        }

        @Test
        @DisplayName("a dropped classpath entry is named, alongside 'Session reset.'")
        void namesADroppedClasspathEntry() {
            Outcome.SessionReset reset = new Outcome.SessionReset(
                    List.of(new Outcome.DroppedClasspathEntry("/tmp/gone", "no longer exists")));

            assertThat(TextRenderer.render(reset, PLAIN).orElseThrow())
                    .contains("Session reset.")
                    .contains("/tmp/gone")
                    .contains("no longer exists");
        }

        @Test
        @DisplayName("a drop is never suppressed by --quiet, even though a clean reset is - "
                + "it is a warning, not a confirmation")
        void aDropIsNeverSuppressedByQuiet() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);
            Outcome.SessionReset reset = new Outcome.SessionReset(
                    List.of(new Outcome.DroppedClasspathEntry("/tmp/gone", "no longer exists")));

            assertThat(TextRenderer.render(reset, quiet)).isPresent();
        }

        @Test
        @DisplayName("--quiet still suppresses a reset that dropped nothing - the naive "
                + "'any drops present' check that this guards against would flip that")
        void quietStillSuppressesAResetWithNoDrops() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(new Outcome.SessionReset(List.of()), quiet)).isEmpty();
        }
    }

    @Nested
    @DisplayName("Globals")
    class GlobalsRendering {

        @Test
        @DisplayName("GlobalDeclared with nothing invalidated: no trailing re-fire line")
        void rendersAPlainGlobalDeclaration() {
            Outcome.GlobalDeclared declared =
                    new Outcome.GlobalDeclared(5, "auditLog", "java.util.List", 0, 0);

            assertThat(TextRenderer.render(declared, PLAIN).orElseThrow())
                    .isEqualTo("Declared global java.util.List auditLog  [snippet 5]");
        }

        @Test
        @DisplayName("GlobalDeclared with invalidated rules and queries names both counts")
        void rendersTheInvalidationCount() {
            Outcome.GlobalDeclared declared =
                    new Outcome.GlobalDeclared(5, "auditLog", "java.util.List", 2, 1);

            String rendered = TextRenderer.render(declared, PLAIN).orElseThrow();

            assertThat(rendered).contains("Declared global java.util.List auditLog  [snippet 5]");
            assertThat(rendered).contains("2 rules").contains("1 query").contains("/fire");
        }

        @Test
        @DisplayName("GlobalRedeclared carries the [snippet N, was snippet M] suffix RULE's own wording uses")
        void rendersARedeclaration() {
            Outcome.GlobalRedeclared redeclared =
                    new Outcome.GlobalRedeclared(6, 5, "auditLog", "java.lang.String", 0, 0);

            assertThat(TextRenderer.render(redeclared, PLAIN).orElseThrow())
                    .isEqualTo("Redeclared global java.lang.String auditLog  [snippet 6, was snippet 5]");
        }

        @Test
        @DisplayName("GlobalAssigned renders 'name = value', in the value notation")
        void rendersAnAssignment() {
            Outcome.GlobalAssigned assigned = new Outcome.GlobalAssigned("auditLog", "[]");

            assertThat(TextRenderer.render(assigned, PLAIN).orElseThrow()).isEqualTo("auditLog = []");
        }

        @Test
        @DisplayName("GlobalsListed: an aligned table, one row per declared global")
        void rendersAGlobalsTable() {
            Outcome.GlobalsListed listed = new Outcome.GlobalsListed(List.of(
                    new Outcome.GlobalRow("auditLog", "java.util.List", "null")));

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();

            assertThat(rendered).contains("auditLog").contains("java.util.List").contains("null");
            assertThat(rendered).contains("1 global(s)");
        }

        @Test
        @DisplayName("GlobalsListed with no globals declared says so plainly, not an empty table")
        void rendersNoGlobals() {
            assertThat(TextRenderer.render(new Outcome.GlobalsListed(List.of()), PLAIN).orElseThrow())
                    .isEqualTo("no globals");
        }

        @Test
        @DisplayName("none of the four are suppressed except GlobalDeclared/GlobalRedeclared/"
                + "GlobalAssigned under --quiet, matching Defined/Replaced's own treatment; "
                + "GlobalsListed is the command's entire answer, never suppressed")
        void quietSuppressesOnlyTheConfirmations() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(
                    new Outcome.GlobalDeclared(1, "x", "int", 0, 0), quiet)).isEmpty();
            assertThat(TextRenderer.render(
                    new Outcome.GlobalRedeclared(2, 1, "x", "int", 0, 0), quiet)).isEmpty();
            assertThat(TextRenderer.render(
                    new Outcome.GlobalAssigned("x", "1"), quiet)).isEmpty();
            assertThat(TextRenderer.render(
                    new Outcome.GlobalsListed(List.of()), quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("Settings")
    class SettingsRendering {

        @Test
        @DisplayName("SettingsListed: an aligned table, one row per setting, name/value/default")
        void rendersASettingsTable() {
            Outcome.SettingsListed listed = new Outcome.SettingsListed(List.of(
                    new Outcome.SettingRow("table.max-width", "120", "80")));

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();

            assertThat(rendered).contains("table.max-width").contains("120").contains("80");
        }

        @Test
        @DisplayName("SettingChanged renders 'name = value', GlobalAssigned's own notation")
        void rendersASettingChange() {
            Outcome.SettingChanged changed = new Outcome.SettingChanged("table.max-width", "120");

            assertThat(TextRenderer.render(changed, PLAIN).orElseThrow())
                    .isEqualTo("table.max-width = 120");
        }

        @Test
        @DisplayName("UnknownSetting names the attempted setting and lists every one that exists")
        void rendersAnUnknownSetting() {
            Outcome.UnknownSetting unknown =
                    new Outcome.UnknownSetting("bogus", List.of("table.max-width"));

            String rendered = TextRenderer.render(unknown, PLAIN).orElseThrow();

            assertThat(rendered).contains("bogus").contains("table.max-width");
        }

        @Test
        @DisplayName("SettingChanged is suppressed by --quiet like GlobalAssigned; SettingsListed "
                + "and UnknownSetting are not - the latter because errors are never suppressed'")
        void quietSuppressesOnlyTheConfirmation() {
            TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

            assertThat(TextRenderer.render(
                    new Outcome.SettingChanged("table.max-width", "120"), quiet)).isEmpty();
            assertThat(TextRenderer.render(
                    new Outcome.SettingsListed(List.of()), quiet)).isPresent();
            assertThat(TextRenderer.render(
                    new Outcome.UnknownSetting("bogus", List.of("table.max-width")), quiet)).isPresent();
        }
    }

    @Nested
    @DisplayName("FireFailed's own consumed-activation note")
    class FireFailedConsumedActivation {

        @Test
        @DisplayName("unconditional - present regardless of the failure's own cause")
        void appearsRegardlessOfCause() {
            Outcome.FireFailed failed = new Outcome.FireFailed(0, List.of(), "audit",
                    "Cannot invoke \"java.util.List.add(Object)\" because \"auditLog\" is null", null, "");

            String rendered = TextRenderer.render(failed, PLAIN).orElseThrow();

            assertThat(rendered).contains("re-insert").contains("/update");
        }
    }

    @Nested
    @DisplayName("the error channel, unified across every isFailure()-true outcome")
    class ErrorChannel {

        @Test
        @DisplayName("DropRefused, previously unmarked and "
                + "uncolored, now carries the same 'Error: ' marker Rejected already does")
        void dropRefusedIsMarkedAsAnError() {
            String rendered = TextRenderer.render(
                    new Outcome.DropRefused("declare Person", "a rule still references it"), PLAIN).orElseThrow();

            assertThat(rendered).startsWith("Error: Cannot drop declare Person: a rule still references it");
        }

        @Test
        @DisplayName("DropRefused is colored red under colorEnabled, like Rejected")
        void dropRefusedIsColoredRed() {
            String rendered = TextRenderer.render(
                    new Outcome.DropRefused("declare Person", "a rule still references it"), COLOR_ENABLED).orElseThrow();

            assertThat(rendered).contains("[31m").contains("Error: ").contains("[0m");
        }

        @Test
        @DisplayName("UnknownCommand is marked, existing suggestion wording unchanged")
        void unknownCommandIsMarked() {
            String rendered = TextRenderer.render(
                    new Outcome.UnknownCommand("fi", List.of("fire")), PLAIN).orElseThrow();

            assertThat(rendered).startsWith("Error: ").contains("/fi").contains("/fire");
        }

        @Test
        @DisplayName("SaveFailed is marked")
        void saveFailedIsMarked() {
            String rendered = TextRenderer.render(
                    new Outcome.SaveFailed("rules.drl", "disk full"), PLAIN).orElseThrow();

            assertThat(rendered).startsWith("Error: ").contains("rules.drl").contains("disk full");
        }

        @Test
        @DisplayName("NonInteractiveConfirmationRefused is marked")
        void nonInteractiveConfirmationRefusedIsMarked() {
            String rendered = TextRenderer.render(
                    new Outcome.NonInteractiveConfirmationRefused("Overwrite rules.drl?"), PLAIN).orElseThrow();

            assertThat(rendered).startsWith("Error: ").contains("Overwrite rules.drl?");
        }

        @Test
        @DisplayName("FileLoadRefused is marked")
        void fileLoadRefusedIsMarked() {
            String rendered = TextRenderer.render(
                    new Outcome.FileLoadRefused("missing.drl", "no such file"), PLAIN).orElseThrow();

            assertThat(rendered).startsWith("Error: ").contains("missing.drl").contains("no such file");
        }

        @Test
        @DisplayName("NotADefinition is marked")
        void notADefinitionIsMarked() {
            String rendered = TextRenderer.render(new Outcome.NotADefinition("2 + 2"), PLAIN).orElseThrow();

            assertThat(rendered).startsWith("Error: ").contains("2 + 2").contains("/eval");
        }

        @Test
        @DisplayName("ImportRebindingRefused is marked")
        void importRebindingRefusedIsMarked() {
            String rendered = TextRenderer.render(new Outcome.ImportRebindingRefused(
                    "List", "java.awt.List", 3, "java.util.List"), PLAIN).orElseThrow();

            assertThat(rendered).startsWith("Error: ").contains("java.awt.List").contains("java.util.List");
        }

        @Test
        @DisplayName("UnknownSetting is marked")
        void unknownSettingIsMarked() {
            String rendered = TextRenderer.render(
                    new Outcome.UnknownSetting("tabel.width", List.of("table.max-width")), PLAIN).orElseThrow();

            assertThat(rendered).startsWith("Error: ").contains("tabel.width").contains("table.max-width");
        }

        @Test
        @DisplayName("ClasspathRejected is marked - the one existing exact-match test this "
                + "task must update deliberately, not loosen")
        void classpathRejectedIsMarked() {
            String rendered = TextRenderer.render(
                    new Outcome.ClasspathRejected("/nope", "no such path", List.of()), PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("Error: Cannot add /nope: no such path");
        }

        @Test
        @DisplayName("EvalFailed is deliberately untouched - already colored, already starts "
                + "with 'Error', not rewritten to avoid unrelated regression risk")
        void evalFailedIsUntouched() {
            String rendered = TextRenderer.render(
                    new Outcome.EvalFailed("2 / 0", "division by zero"), COLOR_ENABLED).orElseThrow();

            assertThat(rendered).contains("Error evaluating '2 / 0': division by zero");
        }
    }

    @Nested
    @DisplayName("HistoryListed")
    class HistoryListedRendering {

        @Test
        @DisplayName("each entry renders its sequence number and headline")
        void rendersSequenceNumberAndHeadline() {
            Outcome.HistoryListed listed = new Outcome.HistoryListed(List.of(
                    new Outcome.HistoryRow(1, "declare Person"),
                    new Outcome.HistoryRow(2, "/insert Person(name = \"Ann\")")));

            String rendered = TextRenderer.render(listed, PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("""
                    1  declare Person
                    2  /insert Person(name = "Ann")""");
        }

        @Test
        @DisplayName("an empty session reports plainly, not an empty table")
        void emptySessionReportsPlainly() {
            String rendered = TextRenderer.render(new Outcome.HistoryListed(List.of()), PLAIN).orElseThrow();

            assertThat(rendered).isEqualTo("Nothing has been typed yet this session.");
        }
    }
}
