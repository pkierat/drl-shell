package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.command.CommandAvailability;
import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.Connector;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * {@code T-8} of {@code docs/tasks/M18/us-42-us-43.adoc}, {@code d-mode}, {@code US-42}'s sixth
 * and seventh scenarios: the mode is chosen when the connection is made, and a write against a
 * read-only attachment is refused naming what would permit it - reconnecting in read-write,
 * where the connector offers it at all.
 */
class ReadOnlyAttachmentTest {

    /** Answers every read; declines every write - a read-only engine's own shape. */
    private static class ReadOnlyEngine implements Engine {
        @Override public boolean supports(Primitive primitive) {
            return primitive != Primitive.INSERT;
        }
        @Override public List<FactSnapshot> facts(@Nullable String typeName) {
            return List.of();
        }
        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            return Optional.empty();
        }
        @Override public java.util.List<dev.kierat.drlshell.spi.TypeDescriptor> types() {
            return List.of();
        }
    }

    private static SessionRouter newRouter() {
        return new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES));
    }

    @Test
    void attachingReadOnlySaysSoInTheConfirmation() {
        try (SessionRouter router = newRouter()) {
            router.registry().context().registerConnector(
                    FakeConnector.readOnlyOnly("fake", new ReadOnlyEngine()));

            Outcome result = router.execute("/connect host:1 --mode read-only").orElseThrow();

            String rendered = TextRenderer.render(result, new TextRenderer.Options(false, false, 80))
                    .orElseThrow();
            assertThat(rendered).contains("read-only");
        }
    }

    @Test
    void aWriteAgainstAReadOnlyAttachmentIsRefusedNamingReconnectWhenReadWriteIsOffered() {
        try (SessionRouter router = newRouter()) {
            // Offers both modes, but this particular attach asked for read-only.
            router.registry().context().registerConnector(FakeConnector.attaching("fake", new ReadOnlyEngine()));
            router.execute("/connect host:1 --mode read-only --alias api");

            Outcome result = router.execute("/insert --session api Person(name = \"Ann\")").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.CommandUnavailable.class,
                    unavailable -> assertThat(unavailable.reason())
                            .contains("read-only").contains("--mode read-write"));
        }
    }

    @Test
    void aWriteAgainstAReadOnlyAttachmentNamesThatReadWriteIsNotOfferedAtAllWhenTrue() {
        try (SessionRouter router = newRouter()) {
            router.registry().context().registerConnector(
                    FakeConnector.readOnlyOnly("fake", new ReadOnlyEngine()));
            router.execute("/connect host:1 --mode read-only --alias api");

            Outcome result = router.execute("/insert --session api Person(name = \"Ann\")").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.CommandUnavailable.class,
                    unavailable -> assertThat(unavailable.reason())
                            .contains("read-only")
                            .contains("not a mode this connector offers at all")
                            .doesNotContain("--mode read-write"));
        }
    }

    @Test
    void modeContextPassesThroughToTheHelpMarkingIdentically() {
        CommandAvailability.Result unsupported =
                new CommandAvailability.Result.UnsupportedPrimitives(Set.of(Primitive.INSERT));
        CommandAvailability.ModeContext readOnlyBothOffered =
                new CommandAvailability.ModeContext(Optional.of(Connector.Mode.READ_ONLY),
                        Set.of(Connector.Mode.READ_ONLY, Connector.Mode.READ_WRITE));

        assertThat(CommandAvailability.reasonFor(unsupported, readOnlyBothOffered)).isPresent().get()
                .asString().contains("reconnect with --mode read-write to allow it");
    }

    @Test
    void aMixOfReadAndWritePrimitivesMissingFallsBackToThePlainListing() {
        CommandAvailability.Result mixed = new CommandAvailability.Result.UnsupportedPrimitives(
                Set.of(Primitive.INSERT, Primitive.TYPES));
        CommandAvailability.ModeContext readOnly = new CommandAvailability.ModeContext(
                Optional.of(Connector.Mode.READ_ONLY), Set.of(Connector.Mode.READ_WRITE));

        assertThat(CommandAvailability.reasonFor(mixed, readOnly)).isPresent().get()
                .asString().contains("the engine does not support").doesNotContain("read-only");
    }
}
