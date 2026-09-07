package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.KieServices;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.Message;
import org.kie.api.builder.ReleaseId;

/**
 * {@code M3} of {@code docs/tasks/M15/milestone-nothing-left-undecided.adoc}: what the engine's
 * three compile-error message shapes actually look like, measured before {@code US-53}'s caret
 * was written. This is that story's real deliverable - the caret is the smaller half - and it is
 * what closes open question 11.
 *
 * <p>Like every test in this package it asserts how <em>Drools</em> behaves, not how this
 * project's code behaves, and it is the regression suite for the next engine upgrade. When one
 * of these fails, the engine's wording has changed and {@code DiagnosticMapper}'s caret needs
 * revisiting - do not adjust the assertion to make it pass.
 *
 * <p><b>What was measured, and what follows from it.</b> Only the unresolved-type shape carries a
 * single-quoted identifier, so only it can produce a caret under {@code US-53}'s rule. The
 * unresolved-field shape carries none - it names the method it could not resolve inside a
 * multi-line MVEL report that already draws its own caret under the offending expression - and
 * the syntax-error shape quotes a punctuation token rather than an identifier. Both therefore
 * fall back to today's line-only diagnostic, which is exactly what the story's second scenario
 * specifies and why it could ship while this answer is partial.
 */
class CompileMessageShapeContractTest {

    /** {@code US-53}'s own extraction: every single-quoted run in the message. */
    private static final Pattern QUOTED = Pattern.compile("'([^']*)'");

    private static List<Message> errorsFor(String drl) {
        KieServices kieServices = KieServices.get();
        ReleaseId releaseId = kieServices.newReleaseId(
                "dev.kierat.test", "message-shape-" + System.nanoTime(), "1.0.0");
        KieFileSystem fileSystem = kieServices.newKieFileSystem();
        fileSystem.generateAndWritePomXML(releaseId);
        fileSystem.write("src/main/resources/shell/snippet-1.drl", drl);
        return kieServices.newKieBuilder(fileSystem).buildAll().getResults()
                .getMessages(Message.Level.ERROR);
    }

    private static List<String> quotedRunsIn(String text) {
        Matcher matcher = QUOTED.matcher(text);
        return matcher.results().map(result -> result.group(1)).toList();
    }

    @Test
    @DisplayName("unresolved type: one message, no column, and exactly one single-quoted "
            + "identifier - the shape US-53's caret is actually built on")
    void unresolvedTypeCarriesExactlyOneQuotedIdentifier() {
        List<Message> errors = errorsFor("""
                package shell;
                rule "adult"
                when Persn(age > 18)
                then
                end
                """);

        assertThat(errors).singleElement().satisfies(message -> {
            assertThat(message.getText()).isEqualTo("Unable to resolve ObjectType 'Persn'");
            assertThat(message.getLine()).as("the line is reported").isEqualTo(3);
            assertThat(message.getColumn())
                    .as("open question 11's original measurement, asserted rather than recalled")
                    .isZero();
            assertThat(quotedRunsIn(message.getText())).containsExactly("Persn");
        });
    }

    @Test
    @DisplayName("unresolved field: a multi-line MVEL report with NO single-quoted identifier, "
            + "which is why this shape gets no caret and keeps today's diagnostic")
    void unresolvedFieldCarriesNoQuotedIdentifier() {
        List<Message> errors = errorsFor("""
                package shell;
                declare Person
                    age : int
                end
                rule "adult"
                when Person(agee > 18)
                then
                end
                """);

        assertThat(errors).singleElement().satisfies(message -> {
            assertThat(message.getText())
                    .startsWith("Unable to Analyse Expression agee > 18:")
                    .contains("unable to resolve method using strict-mode: shell.Person.agee()")
                    .as("the engine draws its own caret inside the message, under a [Near] echo "
                            + "of the expression - the author is not left without a pointer")
                    .contains("[Near : {... agee > 18 ....}]");
            assertThat(message.getColumn()).isZero();
            assertThat(quotedRunsIn(message.getText()))
                    .as("no single-quoted identifier: the field name appears only as part of a "
                            + "fully-qualified method reference, and reaching into that would be "
                            + "parsing the sentence rather than extracting a token")
                    .isEmpty();
        });
    }

    @Test
    @DisplayName("syntax error: two messages, and the quoted run is a punctuation token rather "
            + "than an identifier - no word-boundary match, so no caret")
    void syntaxErrorQuotesAPunctuationToken() {
        List<Message> errors = errorsFor("""
                package shell;
                rule "broken"
                when Person(age > )
                then
                end
                """);

        assertThat(errors).hasSize(2);
        assertThat(errors.getFirst().getText())
                .startsWith("[ERR 101]")
                .contains("no viable alternative at input ')'");
        assertThat(errors.getFirst().getColumn()).isZero();
        assertThat(quotedRunsIn(errors.getFirst().getText()))
                .as("the offending token is quoted, but it is ')' - a word-boundary scan cannot "
                        + "match it, so US-53's rule degrades to no caret rather than guessing")
                .containsExactly(")");
        assertThat(errors.getLast().getText())
                .as("and the follow-up message names no position in the author's text at all")
                .isEqualTo("Parser returned a null Package");
        assertThat(errors.getLast().getLine()).isZero();
    }
}
