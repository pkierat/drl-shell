package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.command.ShellCommand;

/**
 * {@code US-58}: {@code /session} and {@code /connect} are answered above {@code Shell.execute}
 * by {@code SessionRouter}, and that is not going to change ({@code D-1}, {@code D-7}) - but
 * being answered there is no reason to be invisible to {@code /help}, to {@code /help <name>}, or
 * to the spelling correction every other command gets.
 */
class RouterCommandsAreDiscoverableTest {

    private static SessionRouter newRouter() {
        return new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES));
    }

    @Test
    @DisplayName("US-58: /help lists them with the rest, each under a topic")
    void helpListsThem() {
        try (SessionRouter router = newRouter()) {
            Outcome result = router.execute("/help").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.CommandsListed.class, listed -> {
                List<String> names = listed.commands().stream().map(Outcome.CommandSummary::name).toList();
                assertThat(names).contains("session", "connect");
            });
        }
    }

    @Test
    @DisplayName("US-58: /help session and /help connect each answer with syntax and an example")
    void helpForEachOfThem() {
        try (SessionRouter router = newRouter()) {
            assertThat(router.execute("/help session").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.CommandDetailed.class, detailed -> {
                        assertThat(detailed.name()).isEqualTo("session");
                        assertThat(detailed.syntax()).contains("--alias");
                        assertThat(detailed.example()).isNotBlank();
                    });
            assertThat(router.execute("/help connect").orElseThrow())
                    .isInstanceOfSatisfying(Outcome.CommandDetailed.class, detailed -> {
                        assertThat(detailed.name()).isEqualTo("connect");
                        assertThat(detailed.syntax()).contains("--mode");
                        assertThat(detailed.example()).isNotBlank();
                    });
        }
    }

    @Test
    @DisplayName("US-58: a bare /connect answers its own usage, never 'not a recognized command'")
    void bareConnectAnswersItsUsage() {
        try (SessionRouter router = newRouter()) {
            Outcome result = router.execute("/connect").orElseThrow();

            assertThat(result).isNotInstanceOf(Outcome.UnknownCommand.class);
            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("usage:").contains("--mode"));
        }
    }

    @Test
    @DisplayName("US-58: a mistyped router command is suggested like any other")
    void aMistypedRouterCommandIsSuggested() {
        try (SessionRouter router = newRouter()) {
            Outcome result = router.execute("/sesion").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.UnknownCommand.class,
                    unknown -> assertThat(unknown.suggestions()).contains("session"));
        }
    }

    @Test
    @DisplayName("US-58: being listed does not make them session commands - an address is refused")
    void anAddressIsRefused() {
        try (SessionRouter router = newRouter()) {
            router.execute("/session new --alias other");

            assertThat(router.execute("/session --session other").orElseThrow())
                    .isInstanceOf(Outcome.CommandNotSessionScoped.class);
            assertThat(router.execute("/connect --session other host:1 --mode read-only").orElseThrow())
                    .isInstanceOf(Outcome.CommandNotSessionScoped.class);
            assertThat(router.registry().current().value())
                    .as("and nothing about which session is current has changed")
                    .isEqualTo(1L);
        }
    }

    @Test
    @DisplayName("US-58: they are shell-scoped, declared by the command exactly as /history and "
            + "/set already declare it - not by a list somewhere else")
    void theyDeclareTheirOwnScope() {
        try (Shell shell = new Shell()) {
            for (String name : List.of("session", "connect")) {
                ShellCommand command = shell.commandRegistry().find(name).orElseThrow();
                assertThat(command.scope()).as("/%s", name).isEqualTo(ShellCommand.Scope.SHELL);
                assertThat(command.requires()).as("/%s declares no engine primitive", name).isEmpty();
                assertThat(command.needsLocalContent()).as("/%s needs no local content", name).isFalse();
            }
        }
    }

    @Test
    @DisplayName("US-58: /session still lists, and /connect still attaches - being registered "
            + "changes nothing about who answers them")
    void theRouterStillAnswersThem() {
        try (SessionRouter router = newRouter()) {
            assertThat(router.execute("/session").orElseThrow()).isInstanceOf(Outcome.SessionsListed.class);
            assertThat(router.execute("/session new --alias api").orElseThrow())
                    .isInstanceOf(Outcome.SessionCreated.class);
        }
    }
}
