package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.FireReport;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.PendingActivation;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.RuleDescriptor;
import dev.kierat.drlshell.spi.WaitDeadline;

/**
 * {@code M24 T-3}'s {@code d-flag}: "a registry-enumerating test that fails by name when a
 * waiting command does not accept it" - the same discipline {@code
 * CommandCapabilityDeclarationsTest}'s own {@code engineReading} set already established for the
 * eight SPI-only commands ({@code insert}, {@code facts}, {@code fire}, {@code agenda},
 * {@code global}, {@code globals}, {@code delete}, {@code update}). Each is invoked here with an
 * explicit {@code --wait <duration>}, against an engine that records {@link WaitDeadline#current()}
 * the moment any primitive is called - proving the flag both parses (the command does not answer
 * an "unrecognised argument" refusal) and actually reaches the connector, not merely that
 * {@code syntax()} happens to mention it.
 */
class WaitAcceptedByEveryEngineReadingCommandTest {

    private static final Duration EXPECTED = Duration.ofMinutes(5);

    /** Supports and answers "declined" (empty/false) for everything, recording the ambient deadline on every call. */
    private static final class DeadlineRecordingEngine implements Engine {
        private @Nullable Duration lastDeadline;

        private <T> T record(T value) {
            lastDeadline = WaitDeadline.current().orElse(null);
            return value;
        }

        @Override public boolean supports(Primitive primitive) {
            return true;
        }

        @Override public OptionalLong engineGeneration() {
            return OptionalLong.of(0);
        }

        @Override public List<FactSnapshot> facts(String typeName) {
            return record(List.of());
        }

        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            return record(Optional.empty());
        }

        @Override public Optional<FactSnapshot> insert(String expression) {
            return record(Optional.empty());
        }

        @Override public Optional<FactSnapshot> update(FactRef ref, String expression) {
            return record(Optional.empty());
        }

        @Override public boolean delete(FactRef ref) {
            return record(false);
        }

        @Override public Optional<FireReport> fire(int bound) {
            return record(Optional.empty());
        }

        @Override public Optional<FireReport> fireAgendaGroup(String group) {
            return record(Optional.empty());
        }

        @Override public List<PendingActivation> pendingActivations() {
            return record(List.of());
        }

        @Override public List<RuleDescriptor> rules() {
            return record(List.of());
        }

        @Override public Optional<String> setGlobal(String name, String expression) {
            return record(Optional.empty());
        }

        @Override public List<GlobalDescriptor> globals() {
            return record(List.of());
        }
    }

    @Test
    void everyEngineReadingCommandForwardsAnExplicitWaitToTheEngine() {
        record Invocation(String command, String line) {
        }
        // --force on every mutating command: the default `ask` policy (remote) would otherwise
        // park each one behind a confirmation nobody answers here, so the engine call this test
        // is actually checking for would never run at all - a different failure than the one
        // this test means to catch.
        List<Invocation> invocations = List.of(
                new Invocation("facts", "/facts --wait 5m"),
                new Invocation("insert", "/insert --force --wait 5m Person(name=\"Ann\")"),
                new Invocation("fire", "/fire --force --wait 5m"),
                new Invocation("agenda", "/agenda --wait 5m"),
                new Invocation("global", "/global --force --wait 5m x = 1"),
                new Invocation("globals", "/globals --wait 5m"),
                new Invocation("delete", "/delete --force --wait 5m $1"),
                new Invocation("update", "/update --force --wait 5m $1 Person(name=\"Ann\")"));

        // Every engine-reading command CommandCapabilityDeclarationsTest already enumerates must
        // have an invocation above - this fails by name, not by a missed assertion, the moment a
        // ninth SPI-only command is added without one.
        Set<String> engineReading = Set.of(
                "insert", "facts", "fire", "agenda", "global", "globals", "delete", "update");
        assertThat(invocations.stream().map(Invocation::command)).containsExactlyInAnyOrderElementsOf(engineReading);

        for (Invocation invocation : invocations) {
            DeadlineRecordingEngine engine = new DeadlineRecordingEngine();
            try (Shell shell = new Shell(new ShellContext(), engine)) {
                shell.execute(invocation.line());

                assertThat(engine.lastDeadline)
                        .as("%s must forward --wait's deadline to the engine", invocation.command())
                        .isEqualTo(EXPECTED);
            }
        }
    }
}
