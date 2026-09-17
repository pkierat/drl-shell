package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.OperationBoundary;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code M24 T-7} (US-62): {@code /watch ... /end} - the new buffer mode, its four refusal
 * rules, the single confirmation, and the triggered run. {@code drlshell-jdi}'s own
 * {@code AwaitBoundaryIT} proves the real breakpoint mechanism {@link Engine#await} rests on;
 * this proves the command-layer state machine against a fake {@link Engine}.
 */
class WatchBlockTest {

    private static final class FakeAwaitEngine implements Engine {
        private final AwaitResult result;
        private boolean resumed;
        private int insertCalls;
        private int factsCalls;

        FakeAwaitEngine(AwaitResult result) {
            this.result = result;
        }

        @Override public boolean supports(Primitive primitive) {
            return true;
        }

        @Override public List<FactSnapshot> facts(@Nullable String typeName) {
            factsCalls++;
            return List.of();
        }

        @Override public Optional<FactSnapshot> insert(String expression) {
            insertCalls++;
            return Optional.of(new FactSnapshot(new dev.kierat.drlshell.spi.FactRef(1, 0),
                    "Person", List.of()));
        }

        @Override public AwaitResult await(OperationBoundary trigger, Duration deadline) {
            return result;
        }

        @Override public void resume() {
            resumed = true;
        }
    }

    @Test
    void openingArmsPendingStateAndBlocksOrdinaryLines() {
        try (Shell shell = new Shell(new ShellContext(), new FakeAwaitEngine(AwaitResult.TRIGGERED))) {
            Outcome opened = shell.execute("/watch --wait 5s").orElseThrow();

            assertThat(opened).isInstanceOf(Outcome.NoOp.class);
            assertThat(shell.isPending()).isTrue();
        }
    }

    @Test
    void anUnknownCommandLineIsRefusedAndTheBlockStaysOpen() {
        try (Shell shell = new Shell(new ShellContext(), new FakeAwaitEngine(AwaitResult.TRIGGERED))) {
            shell.execute("/watch --wait 5s");

            Outcome refused = shell.execute("declare Person end").orElseThrow();

            assertThat(refused).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("only commands"));
            assertThat(shell.isPending()).as("the block remains open, unaffected").isTrue();
        }
    }

    @Test
    void cancelDiscardsTheBlock() {
        try (Shell shell = new Shell(new ShellContext(), new FakeAwaitEngine(AwaitResult.TRIGGERED))) {
            shell.execute("/watch --wait 5s");
            shell.execute("/facts --after=fire");

            Outcome cancelled = shell.execute("/cancel").orElseThrow();

            assertThat(cancelled).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("Cancelled"));
            assertThat(shell.isPending()).isFalse();
        }
    }

    @Test
    void endWithNoActionsIsRefused() {
        try (Shell shell = new Shell(new ShellContext(), new FakeAwaitEngine(AwaitResult.TRIGGERED))) {
            shell.execute("/watch --wait 5s");

            Outcome result = shell.execute("/end").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("no actions"));
            assertThat(shell.isPending()).isFalse();
        }
    }

    @Test
    void aLineWithNoTriggerIsRefusedAtEnd() {
        try (Shell shell = new Shell(new ShellContext(), new FakeAwaitEngine(AwaitResult.TRIGGERED))) {
            shell.execute("/watch --wait 5s");
            shell.execute("/facts");

            Outcome result = shell.execute("/end").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("has no --after"));
        }
    }

    @Test
    void mixedOperationTypesAreRefusedAtEnd() {
        try (Shell shell = new Shell(new ShellContext(), new FakeAwaitEngine(AwaitResult.TRIGGERED))) {
            shell.execute("/watch --wait 5s");
            shell.execute("/facts --after=fire");
            shell.execute("/globals --after=insert");

            Outcome result = shell.execute("/end").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("one operation"));
        }
    }

    /** {@code M24 T-8} unblocked {@code Phase.BEFORE} - a block sharing it alone now arms and runs. */
    @Test
    void aSharedBeforePhaseArmsAndRuns() {
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            shell.execute("/watch --wait 5s");
            shell.execute("/facts --before=fire");

            Outcome result = shell.execute("/end").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.WatchCompleted.class);
            assertThat(engine.resumed).isTrue();
        }
    }

    /**
     * {@code T-8} unblocked the primitive; this block still shares one hold and so one trigger -
     * spanning from before an occurrence through its own after is a larger feature not built here.
     */
    @Test
    void mixedPhasesOnTheIdenticalOperationAreRefusedAtEnd() {
        try (Shell shell = new Shell(new ShellContext(), new FakeAwaitEngine(AwaitResult.TRIGGERED))) {
            shell.execute("/watch --wait 5s");
            shell.execute("/facts --before=fire");
            shell.execute("/globals --after=fire");

            Outcome result = shell.execute("/end").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("one operation and one phase"));
        }
    }

    @Test
    void aTriggeredBlockRunsEveryActionAndResumes() {
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            shell.execute("/watch --wait 5s");
            shell.execute("/facts --after=fire");
            shell.execute("/globals --after=fire");

            Outcome result = shell.execute("/end").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.WatchCompleted.class, completed -> {
                assertThat(completed.operation()).isEqualTo("--after=fire");
                assertThat(completed.results()).hasSize(2);
                assertThat(completed.releasedByBudget()).isFalse();
            });
            assertThat(engine.resumed).isTrue();
            assertThat(engine.factsCalls).isEqualTo(1);
            assertThat(shell.isPending()).isFalse();
        }
    }

    @Test
    void aNotTriggeredWaitReportsPlainly() {
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.NOT_TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            shell.execute("/watch --wait 5s");
            shell.execute("/facts --after=fire");

            Outcome result = shell.execute("/end").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.WatchNotTriggered.class,
                    notTriggered -> assertThat(notTriggered.operation()).isEqualTo("--after=fire"));
            assertThat(engine.resumed).as("nothing was ever held").isFalse();
        }
    }

    @Test
    void aMutatingActionAsksOnceAndDoesNotAskAgainOnReplay() {
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            shell.execute("/watch --wait 5s");
            shell.execute("/insert --after=fire Person(name = \"Ann\")");

            Outcome asked = shell.execute("/end").orElseThrow();
            assertThat(asked).isInstanceOf(Outcome.ConfirmationRequired.class);
            assertThat(engine.insertCalls).as("nothing committed until confirmed").isZero();

            Outcome confirmed = shell.execute("yes").orElseThrow();
            assertThat(confirmed).isInstanceOf(Outcome.WatchCompleted.class);
            assertThat(engine.insertCalls).as("the replay must run exactly once, never asked again").isEqualTo(1);
        }
    }

    @Test
    void aPurelyReadingBlockNeverAsks() {
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            shell.execute("/watch --wait 5s");
            shell.execute("/facts --after=fire");

            Outcome result = shell.execute("/end").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.WatchCompleted.class);
        }
    }

    @Test
    void aLocalSessionRefusesWatchOutright() {
        try (Shell shell = new Shell()) {
            Outcome result = shell.execute("/watch").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.CommandUnavailable.class);
        }
    }
}
