package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.Connector;
import dev.kierat.drlshell.spi.Engine;

/**
 * {@code T-7} of {@code docs/tasks/M18/us-42-us-43.adoc}, {@code US-42}'s first four scenarios:
 * {@code /connect} mints an attached session through {@link SessionRegistry}, never {@link
 * Shell} directly ({@code D-attached}). Driven against {@link FakeConnector} ({@code Q-14}) - no
 * real connector exists in this repository.
 */
class SessionRouterConnectTest {

    private static SessionRouter newRouter() {
        return new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES));
    }

    private static final class CountingEngine implements Engine {
    }

    @Test
    void attachingMidSessionAddsASessionAndLeavesTheCurrentOneUntouched() {
        try (SessionRouter router = newRouter()) {
            router.execute("declare Person\n    age : int\nend");
            router.execute("/insert Person(age = 30)");
            SessionId original = router.registry().current();

            router.registry().context().registerConnector(FakeConnector.attaching("fake", new CountingEngine()));
            Outcome result = router.execute("/connect host:1234 --mode read-write").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Attached.class, attached -> {
                assertThat(attached.connectorName()).isEqualTo("fake");
                assertThat(attached.mode()).isEqualTo(Connector.Mode.READ_WRITE);
            });
            assertThat(router.registry().current()).as("attaching adds a session, never switches to it")
                    .isEqualTo(original);
            assertThat(router.registry().size()).isEqualTo(2);
            assertThat(router.registry().shellOf(original).orElseThrow()
                    .ruleBase().session().getFactCount())
                    .as("the session being worked in keeps its own definitions and facts")
                    .isEqualTo(1);
        }
    }

    @Test
    void anAliasGivenAtConnectTimeAddressesTheAttachment() {
        try (SessionRouter router = newRouter()) {
            router.registry().context().registerConnector(FakeConnector.attaching("fake", new CountingEngine()));

            Outcome result = router.execute("/connect host:1234 --mode read-only --alias api").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.Attached.class,
                    attached -> assertThat(attached.alias()).contains("api"));
            assertThat(router.registry().resolve("api")).isPresent();
        }
    }

    @Test
    void anAliasAlreadyTakenIsRefusedBeforeAnythingIsAttached() {
        try (SessionRouter router = newRouter()) {
            router.registry().create(Optional.of("api"));
            AtomicInteger attachCalls = new AtomicInteger();
            Connector countingConnector = countingRefusalConnector(attachCalls);
            router.registry().context().registerConnector(countingConnector);
            int before = router.registry().size();

            Outcome result = router.execute("/connect host:1234 --mode read-only --alias api").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.SessionAliasRefused.class);
            assertThat(attachCalls).as("no connection was opened").hasValue(0);
            assertThat(router.registry().size()).as("nothing was attached").isEqualTo(before);
        }
    }

    @Test
    void anAliasThatLooksLikeASessionIdIsRefusedBeforeAnythingIsAttached() {
        try (SessionRouter router = newRouter()) {
            AtomicInteger attachCalls = new AtomicInteger();
            router.registry().context().registerConnector(countingRefusalConnector(attachCalls));

            Outcome result = router.execute("/connect host:1234 --mode read-only --alias 42").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.SessionAliasRefused.class);
            assertThat(attachCalls).hasValue(0);
        }
    }

    @Test
    void anAliasNamingASessionSubcommandIsRefusedBeforeAnythingIsAttached() {
        try (SessionRouter router = newRouter()) {
            AtomicInteger attachCalls = new AtomicInteger();
            router.registry().context().registerConnector(countingRefusalConnector(attachCalls));

            Outcome result = router.execute("/connect host:1234 --mode read-only --alias new").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.SessionAliasRefused.class);
            assertThat(attachCalls).hasValue(0);
        }
    }

    @Test
    void connectRequiresAMode() {
        try (SessionRouter router = newRouter()) {
            router.registry().context().registerConnector(FakeConnector.attaching("fake", new CountingEngine()));

            Outcome result = router.execute("/connect host:1234").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("--mode"));
        }
    }

    private static Connector countingRefusalConnector(AtomicInteger attachCalls) {
        return new Connector() {
            @Override public String name() {
                return "counting";
            }
            @Override public Set<Mode> supportedModes() {
                return Set.of(Mode.READ_ONLY, Mode.READ_WRITE);
            }
            @Override public AttachResult attach(String address, Mode mode) {
                attachCalls.incrementAndGet();
                return new AttachResult.Refused("should never be reached in this test");
            }
        };
    }
}
