package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.Primitive;

/**
 * D-attached ({@code T-7} of {@code docs/tasks/M18/us-42-us-43.adoc}): a {@link Shell} with an
 * {@link Engine} and no rule base of its own. Every command declaring {@code
 * needsLocalContent()} is refused above dispatch (T-3); a bare DRL construct - which never goes
 * through {@code CommandRegistry} at all - is refused too, before it can reach the null field.
 */
class AttachedShellTest {

    private static final class EmptyEngine implements Engine {
    }

    /** {@code M24 T-2}: records whether {@link #cancel()} was ever called. */
    private static final class CancelRecordingEngine implements Engine {
        private boolean cancelled;

        @Override
        public void cancel() {
            cancelled = true;
        }
    }

    private static final class SupportsGlobalsEngine implements Engine {
        @Override public boolean supports(Primitive primitive) {
            return primitive == Primitive.GLOBALS;
        }
        @Override public java.util.List<GlobalDescriptor> globals() {
            return java.util.List.of();
        }
    }

    private static Shell attachedShell() {
        return new Shell(new ShellContext(), new EmptyEngine());
    }

    @Test
    void hasLocalContentAnswersFalse() {
        try (Shell shell = attachedShell()) {
            assertThat(shell.hasLocalContent()).isFalse();
        }
    }

    @Test
    void ruleBaseThrowsRatherThanReturningNullSilently() {
        try (Shell shell = attachedShell()) {
            assertThatThrownBy(shell::ruleBase).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aLocalContentCommandIsRefusedNeverReachingTheNullRuleBase() {
        try (Shell shell = attachedShell()) {
            Outcome result = shell.execute("/classpath").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.CommandUnavailable.class);
        }
    }

    @Test
    void aBareDeclareIsRefusedRatherThanThrowing() {
        try (Shell shell = attachedShell()) {
            Optional<Outcome> result = shell.execute("declare Person\n    age : int\nend");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.Rejected.class,
                    rejected -> assertThat(rejected.diagnostics().get(0).message())
                            .contains("no rule base of its own"));
        }
    }

    @Test
    void haltFiringRoutesToTheAttachedEngineRatherThanNoOpping() {
        CancelRecordingEngine engine = new CancelRecordingEngine();
        try (Shell shell = new Shell(new ShellContext(), engine)) {
            shell.haltFiring();

            assertThat(engine.cancelled).isTrue();
        }
    }

    @Test
    void closingReleasesTheEngineNeverTouchingTheAbsentRuleBase() {
        Shell shell = attachedShell();

        shell.close();
    }

    @Test
    void anSpiOnlyCommandStillWorksWhenTheEngineSupportsIt() {
        try (Shell shell = new Shell(new ShellContext(), new SupportsGlobalsEngine())) {
            Outcome result = shell.execute("/globals").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.GlobalsListed.class);
        }
    }
}
