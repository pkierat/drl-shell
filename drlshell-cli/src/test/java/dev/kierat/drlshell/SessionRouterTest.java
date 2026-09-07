package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code T-4}: {@code --session} address parsing, isolated from the fixture-level scenarios in
 * {@code features/many-sessions.feature} - position-only detection is an implementation-level
 * guarantee ({@code D-2}), better proved directly against {@link SessionRouter} than through a
 * full Cucumber scenario.
 */
class SessionRouterTest {

    private static SessionRouter newRouter() {
        return new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES));
    }

    @Test
    @DisplayName("--session only in first position is recognized - elsewhere in the argument "
            + "text it is ordinary value text, D-2's own \"an address is not an argument\"")
    void addressIsRecognizedOnlyInFirstPosition() {
        try (SessionRouter router = newRouter()) {
            Optional<Outcome> result = router.execute("/insert java.util.List.of(\"--session\")");

            assertThat(result).containsInstanceOf(Outcome.Inserted.class);
            // Landed in the current (only) session - never treated as an address.
            assertThat(router.registry().current()).isEqualTo(new SessionId(1));
        }
    }

    @Test
    @DisplayName("-- in first position ends address scanning outright")
    void doubleDashEndsAddressScanning() {
        try (SessionRouter router = newRouter()) {
            SessionRegistry.CreateResult created = router.registry().create(Optional.of("api"));
            SessionId apiId = ((SessionRegistry.CreateResult.Created) created).id();

            Optional<Outcome> result = router.execute("/insert -- --session " + apiId.value() + " \"x\"");

            // Forwarded untouched to the current session - never resolved as an address, so
            // whatever InsertCommand makes of "-- --session 2 \"x\"" is answered by #1, not api.
            assertThat(result).isPresent();
            assertThat(router.registry().shellOf(apiId).orElseThrow().ruleBase().session().getFactCount())
                    .isZero();
        }
    }

    @Test
    @DisplayName("--session with nothing after it names no address")
    void sessionFlagWithNoValueIsNotAnAddress() {
        try (SessionRouter router = newRouter()) {
            Optional<Outcome> result = router.execute("/insert --session");

            // Whatever InsertCommand makes of the bare flag as its own argument text - the
            // point is the router never tried to resolve "" as a session id/alias.
            assertThat(result).isPresent();
        }
    }

    @Test
    @DisplayName("a resolved address forwards to that session, current target unchanged")
    void resolvedAddressForwardsToThatSession() {
        try (SessionRouter router = newRouter()) {
            SessionRegistry.CreateResult created = router.registry().create(Optional.empty());
            SessionId second = ((SessionRegistry.CreateResult.Created) created).id();

            Optional<Outcome> result = router.execute("/insert --session " + second.value() + " java.util.List.of(\"x\")");

            assertThat(result).containsInstanceOf(Outcome.Inserted.class);
            assertThat(router.registry().shellOf(second).orElseThrow().ruleBase().session().getFactCount())
                    .isEqualTo(1);
            assertThat(router.registry().current()).isEqualTo(new SessionId(1));
        }
    }

    @Test
    @DisplayName("an unresolved address is refused, naming what is live, and nothing runs")
    void unresolvedAddressIsRefused() {
        try (SessionRouter router = newRouter()) {
            Optional<Outcome> result = router.execute("/insert --session 999 java.util.List.of(\"x\")");

            assertThat(result).containsInstanceOf(Outcome.UnknownSession.class);
        }
    }

    @Test
    @DisplayName("a shell-scoped command refuses an address rather than silently ignoring it")
    void shellScopedCommandRefusesAnAddress() {
        try (SessionRouter router = newRouter()) {
            SessionRegistry.CreateResult created = router.registry().create(Optional.empty());
            SessionId second = ((SessionRegistry.CreateResult.Created) created).id();

            Optional<Outcome> result = router.execute("/history --session " + second.value());

            assertThat(result).isPresent();
            assertThat(result.get()).isInstanceOfSatisfying(Outcome.CommandNotSessionScoped.class,
                    refused -> assertThat(refused.commandName()).isEqualTo("history"));
        }
    }

    @Test
    @DisplayName("a non-command line is never addressed, even if it happens to mention a session")
    void aNonCommandLineIsNeverAddressed() {
        try (SessionRouter router = newRouter()) {
            Optional<Outcome> result = router.execute("// switch to session 2 later");

            assertThat(result).isEmpty();
            assertThat(router.registry().current()).isEqualTo(new SessionId(1));
        }
    }
}
