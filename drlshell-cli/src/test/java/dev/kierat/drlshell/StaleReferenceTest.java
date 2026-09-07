package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.command.CommandRegistry;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.spi.EngineStaleReferenceException;

/**
 * {@code T-10} of {@code docs/tasks/M18/us-42-us-43.adoc}, {@code d-stale}, {@code US-42}'s own
 * last scenario: a {@code $N} minted under a generation this engine no longer holds is reported
 * stale, never as an ordinary retracted fact.
 *
 * <p>The local reproduction drives the exact mechanism {@code C-19}'s own live-session swap uses
 * ({@code FactHandleRegistry.bumpGeneration}, exposed already through {@code
 * Shell.factHandleRegistry()}) rather than engineering the precise Drools-level conditions that
 * would trigger a real swap with an orphaned handle - {@code FactHandleRegistryTest}'s own
 * {@code aRemappedIdIsTaggedWithTheNewGeneration}/{@code anOrphanedIdKeepsItsOldGenerationAfterASwap}
 * already pin that mechanism directly; this test is what proves the whole pipeline reaches it.
 */
class StaleReferenceTest {

    @Test
    void aFactMintedUnderAGenerationTheSwapLeftBehindIsReportedStaleNotUnknown() {
        Shell shell = new Shell();
        try {
            shell.execute("declare Person\n    age : int\nend");
            shell.execute("/insert Person(age = 30)");

            // The C-19 swap itself, simulated at the one seam LocalEngine.install already uses -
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
