package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.command.CommandRegistry;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.EngineUnavailableException;
import dev.kierat.drlshell.spi.IncompatibleEngineException;

/**
 * {@code Q-7}'s guarded call site, the {@code Shell.execute} half: a command that lets one of
 * the three SPI exception types escape uncaught must reach the author as itself, never as
 * {@link Outcome.InternalError}. A fake {@link ShellCommand} that throws directly stands in for
 * "a fake Engine that throws each one" - {@code Shell.execute}'s backstop reacts identically
 * whether the exception originated in a real {@code Engine} call or, as here, straight out of
 * the command dispatched to, since nothing between the two is exception-type-aware.
 *
 * <p>{@code EngineRefusedException} already had two callers (GlobalCommand, UpdateCommand) that
 * translate it into their own {@code Outcome.Rejected} before it ever reaches this method - this
 * test is about the other six engine-reading commands, none of which did, before this fix,
 * leaving the failure to reach the generic {@code RuntimeException} backstop and be rendered as
 * an internal error.
 */
class ShellEngineExceptionHandlingTest {

    @Test
    void anUncaughtEngineRefusalIsReportedAsRejectedNeverAsAnInternalError() {
        withThrowingCommand(new EngineRefusedException("the engine declined this"), shell -> {
            Optional<Outcome> result = shell.execute("/boom argument text");

            assertThat(result.orElseThrow())
                    .isInstanceOfSatisfying(Outcome.Rejected.class, rejected -> assertThat(
                            rejected.diagnostics().get(0).message()).isEqualTo("the engine declined this"));
        });
    }

    @Test
    void anUncaughtDroppedConnectionIsReportedNotSwallowed() {
        withThrowingCommand(new EngineUnavailableException("the connection was dropped"), shell -> {
            Optional<Outcome> result = shell.execute("/boom");

            assertThat(result.orElseThrow()).isEqualTo(new Outcome.EngineUnavailable("the connection was dropped"));
        });
    }

    @Test
    void anUncaughtVersionMismatchIsReportedAsIncompatibleNeverAsAnInternalError() {
        withThrowingCommand(new IncompatibleEngineException("stale connector", new AbstractMethodError()), shell -> {
            Optional<Outcome> result = shell.execute("/boom");

            assertThat(result.orElseThrow()).isEqualTo(new Outcome.IncompatibleEngine("stale connector"));
        });
    }

    private void withThrowingCommand(RuntimeException toThrow, java.util.function.Consumer<Shell> assertion) {
        Shell shell = new Shell(new CommandRegistry(List.of(new ThrowingCommand(toThrow))));
        try {
            assertion.accept(shell);
        } finally {
            shell.close();
        }
    }

    private record ThrowingCommand(RuntimeException toThrow) implements ShellCommand {

        @Override
        public String name() {
            return "boom";
        }

        @Override
        public String syntax() {
            return "/boom <arguments>";
        }

        @Override
        public String help() {
            return "stub command that throws";
        }

        @Override
        public String topic() {
            return "Test";
        }

        @Override
        public String example() {
            return "/boom";
        }

        @Override
        public Outcome execute(String arguments) {
            throw toThrow;
        }
    }
}
