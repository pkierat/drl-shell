package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-2}/{@code T-3} of {@code docs/tasks/M18/us-42-us-43.adoc}: {@link
 * CommandAvailability#evaluate} turns a command's own declarations into one of three answers,
 * with no {@code Shell} involved at all - the point of extracting it as a pure function.
 */
class CommandAvailabilityTest {

    private record FakeCommand(Set<Primitive> requires, boolean needsLocalContent) implements ShellCommand {
        @Override public String name() {
            return "fake";
        }
        @Override public String syntax() {
            return "/fake";
        }
        @Override public String help() {
            return "test double";
        }
        @Override public String topic() {
            return "Test";
        }
        @Override public String example() {
            return "/fake";
        }
        @Override public Outcome execute(String arguments) {
            throw new UnsupportedOperationException("never reached by this test");
        }
        @Override public Set<Primitive> requires() {
            return requires;
        }
        @Override public boolean needsLocalContent() {
            return needsLocalContent;
        }
    }

    private static final class SupportsEverything implements Engine {
        @Override public boolean supports(Primitive primitive) {
            return true;
        }
    }

    private static final class SupportsNothing implements Engine {}

    @Test
    void aCommandWithNoDeclarationsIsAlwaysAvailable() {
        FakeCommand command = new FakeCommand(Set.of(), false);

        assertThat(CommandAvailability.evaluate(command, new SupportsNothing(), false))
                .isEqualTo(new CommandAvailability.Result.Available());
    }

    @Test
    void everyRequiredPrimitiveSupportedIsAvailable() {
        FakeCommand command = new FakeCommand(Set.of(Primitive.INSERT, Primitive.FACTS), false);

        assertThat(CommandAvailability.evaluate(command, new SupportsEverything(), false))
                .isEqualTo(new CommandAvailability.Result.Available());
    }

    @Test
    void aMissingPrimitiveIsReportedByName() {
        FakeCommand command = new FakeCommand(Set.of(Primitive.INSERT), false);

        assertThat(CommandAvailability.evaluate(command, new SupportsNothing(), true))
                .isEqualTo(new CommandAvailability.Result.UnsupportedPrimitives(Set.of(Primitive.INSERT)));
    }

    @Test
    void needingLocalContentWithoutItIsRefusedEvenWhenTheEngineSupportsEverything() {
        FakeCommand command = new FakeCommand(Set.of(), true);

        assertThat(CommandAvailability.evaluate(command, new SupportsEverything(), false))
                .isEqualTo(new CommandAvailability.Result.NeedsLocalContent());
    }

    @Test
    void needingLocalContentAndHavingItIsAvailable() {
        FakeCommand command = new FakeCommand(Set.of(), true);

        assertThat(CommandAvailability.evaluate(command, new SupportsNothing(), true))
                .isEqualTo(new CommandAvailability.Result.Available());
    }
}
