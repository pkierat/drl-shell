package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.command.CommandRegistry;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.spi.EngineStaleReferenceException;

/**
 * A {@code $N} minted under a generation this engine no longer holds is reported
 * stale, never as an ordinary retracted fact.
 *
 * <p>The first test drives the mechanism alone ({@code FactHandleRegistry.bumpGeneration},
 * through {@code Shell.factHandleRegistry()}). Two more drive a real replacement of the working
 * memory, by a rule carrying an agenda group and by a global rewriting one, with an id whose fact
 * a rule's own consequence retracted before the swap: the simulation alone passed for a long time
 * while neither real path advanced the generation at all.
 */
class StaleReferenceTest {

    @Test
    void aFactMintedUnderAGenerationTheSwapLeftBehindIsReportedStaleNotUnknown() {
        Shell shell = new Shell();
        try {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/insert Person(age = 30)");

            // The swap itself, simulated at the one seam LocalEngine.install already uses -
            // bump first, so this id's own recorded generation (0) now trails currentGeneration
            // (1), exactly as an orphaned handle's would after a real agenda-group swap.
            shell.factHandleRegistry().bumpGeneration();

            Outcome result = shell.execute("/facts $1").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.StaleReference.class,
                    stale -> assertThat(stale.message()).contains("$1"));
        } finally {
            shell.close();
        }
    }

    @Test
    void anIdARuleRetractedBeforeARealWorkingMemoryReplacementIsReportedStale() {
        Shell shell = new Shell();
        try {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("rule \"retire\"\nwhen\n    $p : Person(age < 0)\nthen\n    delete($p);\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Old\", age = -1)");
            shell.execute("/fire");

            Outcome grouped = shell.execute("""
                    rule "grouped"
                        agenda-group "g"
                    when
                        Person()
                    then
                    end
                    """).orElseThrow();

            assertThat(grouped).as("the working memory was replaced")
                    .isInstanceOf(Outcome.WorkingMemoryRefreshed.class);
            assertThat(shell.execute("/facts $2").orElseThrow()).isInstanceOfSatisfying(Outcome.StaleReference.class,
                    stale -> assertThat(stale.message()).contains("$2"));
            assertThat(shell.execute("/facts $1").orElseThrow())
                    .as("a carried-over fact keeps its id")
                    .isInstanceOf(Outcome.FactInspected.class);
        } finally {
            shell.close();
        }
    }

    @Test
    void aGlobalThatRewritesAGroupedRuleReplacesTheWorkingMemoryToo() {
        Shell shell = new Shell();
        try {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("rule \"retire\"\nwhen\n    $p : Person(age < 0)\nthen\n    delete($p);\nend");
            shell.execute("rule \"grouped\"\n    agenda-group \"g\"\nwhen\n    Person()\nthen\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");
            shell.execute("/insert Person(name = \"Old\", age = -1)");
            shell.execute("/fire");

            Outcome global = shell.execute("global java.util.List seen").orElseThrow();

            assertThat(global).as("rewriting the grouped rule replaced the working memory")
                    .isInstanceOf(Outcome.WorkingMemoryRefreshed.class);
            assertThat(shell.execute("/facts $2").orElseThrow()).isInstanceOf(Outcome.StaleReference.class);
            assertThat(shell.execute("/facts $1").orElseThrow()).isInstanceOf(Outcome.FactInspected.class);
        } finally {
            shell.close();
        }
    }

    @Test
    void aLiveFactInTheCurrentGenerationIsUnaffected() {
        Shell shell = new Shell();
        try {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/insert Person(age = 30)");

            Outcome result = shell.execute("/facts $1").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.FactInspected.class);
        } finally {
            shell.close();
        }
    }

    @Test
    void anUncaughtStaleReferenceFromAnyCommandIsReportedNeverAsAnInternalError() {
        Shell shell = new Shell(new CommandRegistry(List.of(new ThrowingCommand())));
        try {
            Optional<Outcome> result = shell.execute("/boom");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.StaleReference.class,
                    stale -> assertThat(stale.message()).contains("no longer holds"));
        } finally {
            shell.close();
        }
    }

    private record ThrowingCommand() implements ShellCommand {
        @Override public String name() {
            return "boom";
        }
        @Override public String syntax() {
            return "/boom";
        }
        @Override public String help() {
            return "test double";
        }
        @Override public String topic() {
            return "Test";
        }
        @Override public String example() {
            return "/boom";
        }
        @Override public Outcome execute(String arguments) {
            throw new EngineStaleReferenceException("$9 is from a generation this engine no longer holds");
        }
    }
}
