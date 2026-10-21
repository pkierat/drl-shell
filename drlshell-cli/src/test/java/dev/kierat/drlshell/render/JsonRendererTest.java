package dev.kierat.drlshell.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * {@code JsonRenderer} - the envelope every {@code Outcome} gets, and the documented, stated subset
 * that gets real structured fields on top. Every assertion here is on the returned {@code String};
 * no JSON parser is on this project's classpath (the "hand written, not Jackson" reasoning), so a
 * hand-rolled parser to verify a hand-rolled writer would only prove the two agree with each other,
 * not that either produces valid JSON - the escaping/structure tests below assert on the literal
 * characters this class must produce.
 */
class JsonRendererTest {

    @Nested
    @DisplayName("the generic envelope - v/ok/kind/message")
    class GenericEnvelope {

        @Test
        @DisplayName("a successful outcome: ok=true, kind names the record, message is the "
                + "identical text TextRenderer would print")
        void successfulOutcomeEnvelope() {
            Outcome.Defined defined = new Outcome.Defined(1, SnippetKind.DECLARE, "Person", List.of());

            String json = JsonRenderer.render(defined);

            assertThat(json).contains("\"v\":1")
                    .contains("\"ok\":true")
                    .contains("\"kind\":\"Defined\"")
                    .contains("Declared type Person()");
        }

        @Test
        @DisplayName("a redefinition that keeps facts is the generic refresh envelope, its message both lines")
        void aRedefinitionThatKeepsFactsIsTheRefreshEnvelope() {
            Outcome refreshed = new Outcome.WorkingMemoryRefreshed(
                    new Outcome.TypeRedefined(7, 2, "Person", List.of(), List.of(), 2), 3,
                    Outcome.WorkingMemoryRefreshed.Reason.REDEFINITION);

            String json = JsonRenderer.render(refreshed);

            assertThat(json).contains("\"ok\":true")
                    .contains("\"kind\":\"WorkingMemoryRefreshed\"")
                    .contains("Replaced type Person  [snippet 7, was snippet 2]. Kept 2 fact(s).")
                    .contains("Working memory refreshed for the redefinition - 3 live fact(s)");
        }

        @Test
        @DisplayName("a failing outcome: ok=false")
        void failingOutcomeEnvelopeIsFalse() {
            Outcome.SaveFailed failed = new Outcome.SaveFailed("out.drl", "disk full");

            String json = JsonRenderer.render(failed);

            assertThat(json).contains("\"ok\":false").contains("\"kind\":\"SaveFailed\"");
        }

        @Test
        @DisplayName("message is present even for an outcome TextRenderer would suppress "
                + "under --quiet - JSON is never suppressed - the stated boundary")
        void messageIsNeverSuppressed() {
            Outcome.NoOp noOp = new Outcome.NoOp("nothing matched");

            String json = JsonRenderer.render(noOp);

            assertThat(json).contains("nothing matched");
        }

        @Test
        @DisplayName("an outcome TextRenderer renders as empty for a reason "
                + "unrelated to --quiet still produces a complete envelope, never a throw")
        void anOutcomeRenderingEmptyStillProducesAnEnvelope() {
            // TextRenderer.render returns Optional.empty() for an EditSubmitted whose inner results
            // all render empty - a second empty path, with nothing to do with the --quiet
            // suppression JsonRenderer's own Javadoc used to cite as the only one. EditCommand
            // never builds this shape today; JsonRenderer must not depend on that, since it runs
            // after Shell.execute has returned, past the execute-path backstop.
            Outcome.EditSubmitted empty = new Outcome.EditSubmitted(List.of());

            String json = JsonRenderer.render(empty);

            assertThat(json).contains("\"v\":1")
                    .contains("\"kind\":\"EditSubmitted\"")
                    .contains("\"message\":\"\"");
        }

        @Test
        @DisplayName("a classpath batch is a generic envelope too - ok separates the two, "
                + "and message carries the same text as the text renderer")
        void classpathBatchOutcomesGetGenericEnvelopes() {
            assertThat(JsonRenderer.render(new Outcome.ClasspathBatchExtended(List.of("/a", "/b"), 3, 1, 4)))
                    .contains("\"ok\":true")
                    .contains("\"kind\":\"ClasspathBatchExtended\"")
                    .contains("Added 2 classpath entries.");
            assertThat(JsonRenderer.render(new Outcome.ClasspathBatchRejected(
                    List.of(new Outcome.EntryRefusal("/nope", "no such path")), List.of())))
                    .contains("\"ok\":false")
                    .contains("\"kind\":\"ClasspathBatchRejected\"")
                    .contains("/nope: no such path");
        }

        @Test
        @DisplayName("a completed removal is a success envelope, a refused one is not, "
                + "and both are deliberately left generic")
        void classpathRemovalOutcomesGetGenericEnvelopes() {
            assertThat(JsonRenderer.render(new Outcome.ClasspathRemoved(
                    "/tmp/unused", List.of(), List.of(), 1, 0)))
                    .contains("\"ok\":true")
                    .contains("\"kind\":\"ClasspathRemoved\"");
            assertThat(JsonRenderer.render(new Outcome.ClasspathRemovalRefused(
                    "/tmp/orders", "definitions in this session need it", List.of())))
                    .contains("\"ok\":false")
                    .contains("\"kind\":\"ClasspathRemovalRefused\"");
        }

        @Test
        @DisplayName("an abandoned edit is a success envelope naming the status, and is "
                + "deliberately left generic - kind is what a consumer tells it apart by")
        void abandonedEditGetsAGenericSuccessEnvelope() {
            String json = JsonRenderer.render(new Outcome.EditAbandoned(3));

            assertThat(json).contains("\"v\":1")
                    .contains("\"ok\":true")
                    .contains("\"kind\":\"EditAbandoned\"")
                    .contains("status 3");
        }

        @Test
        @DisplayName("an unstructured variant (not among the documented subset) still gets a "
                + "complete envelope - never left looking like an oversight")
        void unstructuredVariantStillGetsACompleteEnvelope() {
            String json = JsonRenderer.render(new Outcome.SessionReset(List.of()));

            assertThat(json).contains("\"v\":1").contains("\"ok\":true").contains("\"kind\":\"SessionReset\"");
        }

        @Test
        @DisplayName("SessionReset stays generic - dropped classpath entries appear in "
                + "message, not as their own structured field")
        void sessionResetDroppedEntriesAppearInMessage() {
            Outcome.SessionReset reset = new Outcome.SessionReset(
                    List.of(new Outcome.DroppedClasspathEntry("/tmp/gone", "no longer exists")));

            String json = JsonRenderer.render(reset);

            assertThat(json).contains("\"kind\":\"SessionReset\"")
                    .contains("/tmp/gone")
                    .contains("no longer exists")
                    .doesNotContain("\"dropped\"");
        }

        @Test
        @DisplayName("FireInterrupted is a deliberate generic-tail case, not structured "
                + "- message still carries the interruption and the wrapped fired count in full")
        void fireInterruptedIsGenericTail() {
            Outcome.RulesFired inner = new Outcome.RulesFired(
                    5, List.of(new Outcome.RuleFiring("looper", 5)), false, "");

            String json = JsonRenderer.render(new Outcome.FireInterrupted(inner));

            assertThat(json).contains("\"kind\":\"FireInterrupted\"")
                    .contains("Interrupted")
                    .contains("5 rule(s) fired");
        }

        @Test
        @DisplayName("special characters in a message are escaped into valid JSON string content")
        void specialCharactersAreEscaped() {
            Outcome.NoOp noOp = new Outcome.NoOp("a \"quoted\" line\nwith a backslash \\ and a tab\t");

            String json = JsonRenderer.render(noOp);

            assertThat(json).contains("a \\\"quoted\\\" line\\nwith a backslash \\\\ and a tab\\t");
        }
    }

    @Nested
    @DisplayName("the documented, structured subset")
    class StructuredSubset {

        @Test
        @DisplayName("QueryResult: columns and rows as plain arrays, one row per match")
        void queryResultIsStructured() {
            Outcome.QueryResult result = new Outcome.QueryResult(
                    List.of("$n"),
                    List.of(new Outcome.QueryRow(List.of(new Outcome.FieldValue("$n", "\"Ann\"")))),
                    Outcome.Layout.TABLE);

            String json = JsonRenderer.render(result);

            assertThat(json).contains("\"columns\":[\"$n\"]").contains("\"rows\":[[\"\\\"Ann\\\"\"]]");
        }

        @Test
        @DisplayName("RulesFired: total, byRule, limitReached, consequenceOutput")
        void rulesFiredIsStructured() {
            Outcome.RulesFired fired = new Outcome.RulesFired(2,
                    List.of(new Outcome.RuleFiring("adult", 2)), false, "hello");

            String json = JsonRenderer.render(fired);

            assertThat(json).contains("\"total\":2")
                    .contains("\"byRule\":[{\"rule\":\"adult\",\"count\":2}]")
                    .contains("\"limitReached\":false")
                    .contains("\"consequenceOutput\":\"hello\"");
        }

        @Test
        @DisplayName("FireFailed: firedBeforeFailure, byRule, ruleName, exception, consequenceOutput")
        void fireFailedIsStructured() {
            Outcome.FireFailed failed = new Outcome.FireFailed(1, List.of(), "boom", "kaboom", null, "");

            String json = JsonRenderer.render(failed);

            assertThat(json).contains("\"firedBeforeFailure\":1")
                    .contains("\"ruleName\":\"boom\"")
                    .contains("\"exception\":\"kaboom\"");
        }

        @Test
        @DisplayName("AgendaGroupFired: group, plus RulesFired's own shape")
        void agendaGroupFiredIsStructured() {
            Outcome.AgendaGroupFired fired = new Outcome.AgendaGroupFired("validate", 1,
                    List.of(new Outcome.RuleFiring("validate", 1)), false, "");

            String json = JsonRenderer.render(fired);

            assertThat(json).contains("\"group\":\"validate\"").contains("\"total\":1");
        }

        @Test
        @DisplayName("AgendaGroupFireFailed: group, plus FireFailed's own shape")
        void agendaGroupFireFailedIsStructured() {
            Outcome.AgendaGroupFireFailed failed =
                    new Outcome.AgendaGroupFireFailed("validate", 0, List.of(), "boom", "kaboom", null, "");

            String json = JsonRenderer.render(failed);

            assertThat(json).contains("\"group\":\"validate\"").contains("\"exception\":\"kaboom\"");
        }

        @Test
        @DisplayName("Rejected: diagnostics as an array of {message, line, column, sourceLine} - "
                + "a null column serializes as JSON null, not the string \"null\"")
        void rejectedIsStructuredWithANullableColumn() {
            Outcome.Rejected rejected = new Outcome.Rejected(List.of(
                    new Outcome.Diagnostic(null, "unresolvable type 'Bogus'", 3, null, "Bogus(x == 1)")));

            String json = JsonRenderer.render(rejected);

            assertThat(json).contains("\"message\":\"unresolvable type 'Bogus'\"")
                    .contains("\"line\":3")
                    .contains("\"column\":null")
                    .contains("\"sourceLine\":\"Bogus(x == 1)\"");
        }
    }

    @Nested
    @DisplayName("source/line - ScriptDriver's own two-argument form")
    class SourceAndLine {

        @Test
        @DisplayName("adds source and line as structured fields, never a text-style prefix")
        void addsSourceAndLineFields() {
            String json = JsonRenderer.render(new Outcome.NoOp("nothing to do"), "scenario.dsh", 7);

            assertThat(json).contains("\"source\":\"scenario.dsh\"").contains("\"line\":7");
        }
    }
}
