package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.OperationBoundary;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code M24 T-6} (US-61): the single-action boundary trigger, wired into {@code /facts}. The
 * real breakpoint mechanism is {@code drlshell-jdi}'s own {@code AwaitBoundaryIT}; this
 * proves the command-layer wiring around {@link Engine#await}/{@link Engine#resume()} - deadline
 * resolution, the two refusals, and that a trigger runs the ordinary command while an untriggered
 * wait does not - against a fake {@link Engine}, no real JVM needed.
 */
class FactsBoundaryTriggerTest {

    private static final class FakeAwaitEngine implements Engine {
        private final AwaitResult result;
        private boolean resumed;
        private @Nullable OperationBoundary lastBoundary;
        private @Nullable Duration lastDeadline;

        FakeAwaitEngine(AwaitResult result) {
            this.result = result;
        }

        @Override
        public boolean supports(Primitive primitive) {
            return true;
        }

        @Override
        public List<FactSnapshot> facts(@Nullable String typeName) {
            return List.of();
        }

        @Override
        public AwaitResult await(OperationBoundary trigger, Duration deadline) {
            lastBoundary = trigger;
            lastDeadline = deadline;
            return result;
        }

        @Override
        public void resume() {
            resumed = true;
        }
    }

    @Test
    void triggeredRunsTheOrdinaryCommandAndResumes() {
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            Outcome outcome = shell.execute("/facts --wait 5s --after=fire").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.FactsListed.class);
            assertThat(engine.resumed).as("a trigger must be resumed once the action ran").isTrue();
            assertThat(engine.lastBoundary).isEqualTo(
                    new OperationBoundary(OperationBoundary.OperationType.FIRE, OperationBoundary.Phase.AFTER));
            assertThat(engine.lastDeadline).isEqualTo(Duration.ofSeconds(5));
        }
    }

    @Test
    void notTriggeredReportsPlainlyAndNeverResumes() {
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.NOT_TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            Outcome outcome = shell.execute("/facts --wait 1s --after=fire").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("not triggered"));
            assertThat(engine.resumed).as("nothing was ever held, so there is nothing to resume").isFalse();
        }
    }

    @Test
    void aLocalSessionRefusesSinceAwaitIsUnsupported() {
        try (Shell shell = new Shell()) {
            Outcome outcome = shell.execute("/facts --after=fire").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("does not support"));
        }
    }

    @Test
    void scriptModeWithNoExplicitWaitIsRefused() {
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            shell.disableConfirmations();

            Outcome outcome = shell.execute("/facts --after=fire").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("explicit --wait"));
        }
    }

    @Test
    void anUnrecognisedOperationIsRefused() {
        try (Shell shell = new Shell()) {
            Outcome outcome = shell.execute("/facts --after=nonsense").orElseThrow();

            assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("not a recognised operation"));
        }
    }

    @Test
    void beforeParsesAndReachesTheEngineUnrefusedAtThisLayer() {
        // M24 T-8 unblocked Phase.BEFORE at the JDI layer; this proves BoundaryFlag itself never
        // hardcoded any phase-specific refusal - both phases were always reachable through the
        // command layer, and only JdiEngine's own gate (now removed) had ever said otherwise.
        FakeAwaitEngine engine = new FakeAwaitEngine(AwaitResult.TRIGGERED);
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            Outcome outcome = shell.execute("/facts --wait 5s --before=insert").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.FactsListed.class);
            assertThat(engine.lastBoundary).isEqualTo(
                    new OperationBoundary(OperationBoundary.OperationType.INSERT, OperationBoundary.Phase.BEFORE));
        }
    }
}
