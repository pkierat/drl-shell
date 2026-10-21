package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.engine.SnippetId;

/**
 * {@code ScriptRunner} is the replay primitive /open builds ahead of script mode reusing it .
 * Driven against a real {@link Shell}, the same discipline {@code ShellTest} already follows for
 * {@code Shell.execute} itself - assertions are on {@link ScriptRunner.Result} and on {@code
 * Shell.factType}, never on internals neither class exposes.
 */
class ScriptRunnerTest {

    private final Shell shell = new Shell();

    @AfterEach
    void closeShell() {
        shell.close();
    }

    @Test
    @DisplayName("a three-line declare block counts as one "
            + "succeeded definition, and the type is actually registered")
    void aMultiLineDefinitionCountsAsOneSuccess() {
        ScriptRunner.Result result = ScriptRunner.run(
                List.of("declare Person", "    age : int", "end"), shell::execute, shell::isPending);

        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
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
        assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        assertThat(shell.ruleBase().factType("Order").orElse(null)).isNotNull();
    }

    @Test
    @DisplayName("a failed redefinition reported with a refresh keeps its own located diagnostic")
    void aRefreshedFailureKeepsItsDiagnostic() {
        Outcome.Diagnostic diagnostic = new Outcome.Diagnostic(new SnippetId(5), "boom", 2, null, "");
        Outcome refreshed = new Outcome.WorkingMemoryRefreshed(
                new Outcome.TypeRedefinitionFailed(List.of(diagnostic), "Person", List.of(), 1), 2,
                Outcome.WorkingMemoryRefreshed.Reason.REJECTED_REDEFINITION);

        ScriptRunner.Result result = ScriptRunner.run(List.of("declare Person end"),
                line -> Optional.of(refreshed), () -> false);

        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.failures().get(0).diagnostics()).containsExactly(diagnostic);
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
        assertThat(shell.ruleBase().session().getFactCount()).isEqualTo(1);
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

    @Test
    @DisplayName("a confirmation left pending by the last /command at end "
            + "of input is cancelled, never reported as an unterminated definition - the "
            + "/command's own outcome already ran, correctly, and is left uncounted like any "
            + "other command line")
    void aTrailingConfirmationAtEndOfInputIsNotReportedAsAnUnterminatedDefinition() {
        ScriptRunner.Result result = ScriptRunner.run(List.of(
                "declare Person",
                "    age : int",
                "end",
                "/insert Person(age = 30)",
                "/drop type Person"), shell::execute, shell::isPending);

        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(shell.isPending()).isFalse();
        // The confirmation was genuinely cancelled, not silently answered - the type is
        // still declared.
        assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
    }

    @Test
    @DisplayName("a line that is neither a command nor a recognized DRL "
            + "construct is tallied a failure, not a success - run()'s own two-case check "
            + "(Rejected/TypeRedefinitionFailed) predates Outcome.isFailure() and never "
            + "took it on, so every other isFailure()-true outcome, including NotADefinition, "
            + "fell through to succeeded++")
    void aLineThatIsNeitherACommandNorADefinitionIsTalliedAsFailed() {
        ScriptRunner.Result result = ScriptRunner.run(List.of(
                "declare Person",
                "    age : int",
                "end",
                "this is not drl at all"), shell::execute, shell::isPending);

        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.failures()).singleElement().satisfies(failure -> {
            assertThat(failure.fileLine()).isEqualTo(4);
            assertThat(failure.diagnostics()).singleElement().satisfies(
                    d -> assertThat(d.message()).contains("this is not drl at all"));
        });
    }

    @Nested
    @DisplayName("replay - additive to run(), never changes it")
    class Replay {

        @Test
        @DisplayName("a handler that always stops sees exactly "
                + "one unit, and nothing after it ran")
        void aHandlerThatStopsSeesExactlyOneUnit() {
            List<Outcome> seen = new ArrayList<>();

            ScriptRunner.replay(List.of(
                    "declare Broken",
                    "    age : notAType",
                    "end",
                    "declare Person",
                    "    age : int",
                    "end"), shell::execute, shell::isPending, (fileLine, outcome) -> {
                seen.add(outcome);
                return false;
            });

            assertThat(seen).hasSize(1);
            assertThat(seen.get(0)).isInstanceOf(Outcome.Rejected.class);
            assertThat(shell.ruleBase().factType("Person").orElse(null)).as("never reached").isNull();
        }

        @Test
        @DisplayName("a handler that always continues sees every unit, in order, with the "
                + "correct start line each time")
        void aHandlerThatContinuesSeesEveryUnitWithItsStartLine() {
            record Seen(int fileLine, Class<? extends Outcome> type) {
            }
            List<Seen> seen = new ArrayList<>();

            ScriptRunner.replay(List.of(
                    "declare Person",
                    "    age : int",
                    "end",
                    "/insert Person(age = 30)",
                    "declare Broken",
                    "    age : notAType",
                    "end"), shell::execute, shell::isPending, (fileLine, outcome) -> {
                seen.add(new Seen(fileLine, outcome.getClass()));
                return true;
            });

            assertThat(seen).containsExactly(
                    new Seen(1, Outcome.Defined.class),
                    new Seen(4, Outcome.Inserted.class),
                    new Seen(5, Outcome.Rejected.class));
        }

        @Test
        @DisplayName("an unterminated definition at end of input is reported once, as a "
                + "failure, and leaves no pending buffer behind")
        void anUnterminatedDefinitionIsReportedAndCleaned() {
            List<Outcome> seen = new ArrayList<>();

            ScriptRunner.replay(List.of("declare Person", "    age : int"),
                    shell::execute, shell::isPending, (fileLine, outcome) -> {
                seen.add(outcome);
                return true;
            });

            assertThat(seen).hasSize(1);
            assertThat(seen.get(0)).isInstanceOf(Outcome.Rejected.class);
            assertThat(shell.isPending()).isFalse();
            assertThat(shell.execute("declare Order")).isEmpty();
            assertThat(shell.execute("    total : double")).isEmpty();
            assertThat(shell.execute("end").orElseThrow()).isInstanceOf(Outcome.Defined.class);
        }

        @Test
        @DisplayName("replay's own end-of-input check has the identical "
                + "fix - a trailing confirmation is cancelled, not reported as an unterminated "
                + "definition")
        void replayDoesNotReportATrailingConfirmationAsAnUnterminatedDefinition() {
            List<Outcome> seen = new ArrayList<>();

            ScriptRunner.replay(List.of(
                    "declare Person",
                    "    age : int",
                    "end",
                    "/insert Person(age = 30)",
                    "/drop type Person"), shell::execute, shell::isPending, (fileLine, outcome) -> {
                seen.add(outcome);
                return true;
            });

            assertThat(seen).hasSize(3);
            assertThat(seen.get(2)).isInstanceOf(Outcome.ConfirmationRequired.class);
            assertThat(shell.isPending()).isFalse();
            assertThat(shell.ruleBase().factType("Person").orElse(null)).isNotNull();
        }

        @Test
        @DisplayName("run() itself is unchanged - its own suite still passes")
        void runItselfStillWorksUnchanged() {
            ScriptRunner.Result result = ScriptRunner.run(
                    List.of("declare Person", "    age : int", "end"), shell::execute, shell::isPending);

            assertThat(result.succeeded()).isEqualTo(1);
            assertThat(result.failed()).isZero();
        }
    }
}
