package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code ScriptRunner} is the replay primitive US-30 builds ahead of US-35 reusing it
 * (`docs/tasks/M6/us-30.adoc` task T4). Driven against a real {@link Shell}, the same
 * discipline {@code ShellTest} already follows for {@code Shell.execute} itself — assertions
 * are on {@link ScriptRunner.Result} and on {@code Shell.factType}, never on internals
 * neither class exposes.
 */
class ScriptRunnerTest {

    private final Shell shell = new Shell();

    @AfterEach
    void closeShell() {
        shell.close();
    }

    @Test
    @DisplayName("T4's own first failing test: a three-line declare block counts as one "
            + "succeeded definition, and the type is actually registered")
    void aMultiLineDefinitionCountsAsOneSuccess() {
        ScriptRunner.Result result = ScriptRunner.run(
                List.of("declare Person", "    age : int", "end"), shell::execute, shell::isPending);

        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(shell.factType("Person")).isNotNull();
    }

    @Test
    @DisplayName("a failing definition does not stop the remaining ones from loading")
    void aFailingDefinitionDoesNotStopTheRest() {
        ScriptRunner.Result result = ScriptRunner.run(List.of(
                "declare Person",
                "    age : int",
                "end",
                "declare Broken",
                "    age : notAType",
                "end",
                "declare Order",
                "    total : double",
                "end"), shell::execute, shell::isPending);

        assertThat(result.succeeded()).isEqualTo(2);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(shell.factType("Person")).isNotNull();
        assertThat(shell.factType("Order")).isNotNull();
    }

    @Test
    @DisplayName("a failure names the file line the failing definition began on, not the "
            + "line the diagnostic itself points to")
    void aFailureNamesTheDefinitionsOwnStartLine() {
        ScriptRunner.Result result = ScriptRunner.run(List.of(
                "// a leading comment, so the start line and line 1 cannot coincide by accident",
                "",
                "declare Broken",
                "    age : notAType",
                "end"), shell::execute, shell::isPending);

        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.failures().get(0).fileLine()).isEqualTo(3);
    }

    @Test
    @DisplayName("a command line's own outcome is not tallied as a succeeded or failed "
            + "definition, but it still runs")
    void aCommandLinesOutcomeIsNotTallied() {
        ScriptRunner.Result result = ScriptRunner.run(List.of(
                "declare Person",
                "    age : int",
                "end",
                "/insert Person(age = 30)",
                "/nonsense"), shell::execute, shell::isPending);

        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(shell.session().getFactCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("an unterminated definition at end of input is reported as a failure, and "
            + "leaves no pending buffer behind")
    void anUnterminatedDefinitionAtEndOfInputIsReportedAndCleaned() {
        ScriptRunner.Result result = ScriptRunner.run(
                List.of("declare Person", "    age : int"), shell::execute, shell::isPending);

        assertThat(result.failed()).isEqualTo(1);
        assertThat(shell.isPending()).isFalse();

        // The shell must accept a fresh definition immediately afterward, not treat it as a
        // continuation of the abandoned one.
        assertThat(shell.execute("declare Order")).isEmpty();
        assertThat(shell.execute("    total : double")).isEmpty();
        assertThat(shell.execute("end").orElseThrow()).isInstanceOf(Outcome.Defined.class);
    }
}
