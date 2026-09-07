package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.command.CommandRegistry;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.EngineIdleException;

/**
 * {@code T-9} of {@code docs/tasks/M18/us-42-us-43.adoc}, {@code US-42}'s fifth and eighth
 * scenarios: the two refusals a service earns for reasons that are its own, not this shell's -
 * more than one user, and a service too idle to offer a quiescent instant within its own bound.
 */
class ConnectorRefusalsTest {

    private static SessionRouter newRouter() {
        return new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES));
    }

    @Test
    void aServiceWithMoreThanOneUserIsRefusedAndNothingIsAttached() {
        try (SessionRouter router = newRouter()) {
            router.registry().context().registerConnector(
                    FakeConnector.refusing("fake", "the session already has another user"));
            int before = router.registry().size();

            Outcome result = router.execute("/connect host:1 --mode read-only").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.ConnectRefused.class,
                    refused -> assertThat(refused.reason()).contains("another user"));
            assertThat(router.registry().size())
                    .as("no command is served against that service - no session was minted")
                    .isEqualTo(before);
        }
    }

    private record ThrowingCommand(RuntimeException toThrow) implements ShellCommand {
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
            throw toThrow;
        }
    }

    @Test
    void aServiceThatNeverReachesQuiescenceIsReportedIdleNeverAsAnInternalErrorOrAHang() {
        Shell shell = new Shell(new CommandRegistry(List.of(
                new ThrowingCommand(new EngineIdleException("no traffic reached the park point within 2000ms")))));
        try {
            Outcome result = shell.execute("/boom").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.EngineIdle.class,
                    idle -> assertThat(idle.message()).contains("2000ms"));
        } finally {
            shell.close();
        }
    }
}
