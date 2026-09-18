package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.command.CommandRegistry;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-3} of {@code docs/tasks/M18/us-42-us-43.adoc}: the {@code d-requires} gate refuses a
 * command whose declarations {@code CommandAvailability} finds unsatisfied <em>above</em> {@link
 * ShellCommand#execute} - it never runs, so nothing half-changes, by construction rather than by the
 * command's own discipline. Driven through {@link Shell}'s own test seam against a fake {@link
 * Engine} that declines everything, since no real {@code Connector} exists before {@code T-6}.
 */
class ShellCommandGateTest {

    private static final class SupportsNothing implements Engine {}

    private record CountingCommand(String name, Set<Primitive> requires, AtomicInteger invocations)
            implements ShellCommand {
        @Override public String syntax() {
            return "/" + name;
        }
        @Override public String help() {
            return "test double";
        }
        @Override public String topic() {
            return "Test";
        }
        @Override public String example() {
            return "/" + name;
        }
        @Override public Outcome execute(String arguments) {
            invocations.incrementAndGet();
            return new Outcome.NoOp("ran " + name);
        }
        @Override public Set<Primitive> requires() {
            return requires;
        }
    }

    @Test
    void aCommandNeedingAnUnsupportedPrimitiveNeverRuns() {
        AtomicInteger invocations = new AtomicInteger();
        CountingCommand gated = new CountingCommand("gated", Set.of(Primitive.INSERT), invocations);
        Shell shell = new Shell(new CommandRegistry(List.of(gated)), new SupportsNothing());
        try {
            Optional<Outcome> result = shell.execute("/gated some arguments");

            assertThat(invocations).as("the command's own execute must never run").hasValue(0);
            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.CommandUnavailable.class,
                    unavailable -> {
                        assertThat(unavailable.commandName()).isEqualTo("gated");
                        assertThat(unavailable.reason()).contains("insert");
                    });
        } finally {
            shell.close();
        }
    }

    @Test
    void unavailableNamesWhatIsAvailableInstead() {
        AtomicInteger gatedCount = new AtomicInteger();
        AtomicInteger freeCount = new AtomicInteger();
        CountingCommand gated = new CountingCommand("gated", Set.of(Primitive.INSERT), gatedCount);
        CountingCommand free = new CountingCommand("free", Set.of(), freeCount);
        Shell shell = new Shell(new CommandRegistry(List.of(gated, free)), new SupportsNothing());
        try {
            Outcome result = shell.execute("/gated").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.CommandUnavailable.class,
                    unavailable -> assertThat(unavailable.availableInstead()).containsExactly("free"));
        } finally {
            shell.close();
        }
    }

    @Test
    void aCommandWithNoDeclarationsRunsAgainstAnEngineThatSupportsNothing() {
        AtomicInteger invocations = new AtomicInteger();
        CountingCommand free = new CountingCommand("free", Set.of(), invocations);
        Shell shell = new Shell(new CommandRegistry(List.of(free)), new SupportsNothing());
        try {
            Outcome result = shell.execute("/free").orElseThrow();

            assertThat(invocations).hasValue(1);
            assertThat(result).isEqualTo(new Outcome.NoOp("ran free"));
        } finally {
            shell.close();
        }
    }

    @Test
    void aRealShellsSingleSessionWordingIsUnchanged() {
        // LocalEngine.supports answers true unconditionally, so every real command's own
        // declarations - however classified in T-2 - are satisfied on an ordinary, single-session
        // Shell: this is the "no user-visible change" half of T-3's own Definition of Done.
        Shell shell = new Shell();
        try {
            for (ShellCommand command : shell.commandRegistry().all()) {
                if (command.name().equals("watch")) {
                    // M24 T-7 / d-local: the one deliberate exception - see
                    // CommandCapabilityDeclarationsTest.watchIsTheOneCommandALocalSessionDeclines.
                    continue;
                }
                Outcome result = shell.execute("/" + command.name()).orElseThrow();

                assertThat(result).as(command.name() + " must never be gated on an ordinary local session")
                        .isNotInstanceOf(Outcome.CommandUnavailable.class);
            }
        } finally {
            shell.close();
        }
    }
}
