package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code US-56}'s {@code T-6}: {@code ConfirmationRequired} implements {@code
 * SessionAttributable}, so {@code SessionRouter} names which session is asking exactly as it
 * already does for {@code CommandUnavailable} - a no-op in a one-session shell, and the session's
 * id/alias once more than one session is live.
 */
class ConfirmationNamingTest {

    private static final class MutableEngine implements Engine {
        private final Map<Integer, FactSnapshot> facts = new LinkedHashMap<>();

        void insert(int id, String name) {
            facts.put(id, new FactSnapshot(new FactRef(id, 0), "Person",
                    List.of(new FactSnapshot.Field("name", "String", "\"" + name + "\""))));
        }

        @Override public boolean supports(Primitive primitive) {
            return primitive == Primitive.FACT || primitive == Primitive.DELETE;
        }

        @Override public OptionalLong engineGeneration() {
            return OptionalLong.of(0);
        }

        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            return Optional.ofNullable(facts.get(ref.id()));
        }

        @Override public boolean delete(FactRef ref) {
            return facts.remove(ref.id()) != null;
        }
    }

    private static SessionRouter newRouter() {
        return new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES));
    }

    @Test
    void withMoreThanOneSessionLiveTheQuestionNamesWhichOneIsAsking() {
        try (SessionRouter router = newRouter()) {
            MutableEngine engine = new MutableEngine();
            engine.insert(1, "Ann");
            router.registry().context().registerConnector(FakeConnector.attaching("fake", engine));
            router.execute("/connect host:1 --mode read-write --alias api");

            Outcome result = router.execute("/delete --session api $1").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                    confirmation -> assertThat(confirmation.sessionAlias()).contains("api"));
        }
    }

    @Test
    void anAttachedSessionsQuestionSaysItIsAttached() {
        try (SessionRouter router = newRouter()) {
            MutableEngine engine = new MutableEngine();
            engine.insert(1, "Ann");
            router.registry().context().registerConnector(FakeConnector.attaching("fake", engine));
            router.execute("/connect host:1 --mode read-write --alias api");

            Outcome result = router.execute("/delete --session api $1").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                    confirmation -> assertThat(confirmation.attached()).isTrue());
        }
    }

    @Test
    void aLocalSessionsQuestionIsNotMarkedAttached() {
        try (SessionRouter router = newRouter()) {
            router.execute("/set ask all");
            router.execute("declare Person\n    name : String\nend");
            router.execute("/insert --force Person(name = \"Ann\")");

            Outcome result = router.execute("/delete $1").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                    confirmation -> assertThat(confirmation.attached()).isFalse());
        }
    }

    @Test
    void withOneSessionOnlyTheQuestionNamesNoSession() {
        try (SessionRouter router = newRouter()) {
            router.execute("/set ask all");
            router.execute("declare Person\n    name : String\nend");
            router.execute("/insert --force Person(name = \"Ann\")");

            Outcome result = router.execute("/delete $1").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                    confirmation -> {
                        assertThat(confirmation.session()).isEmpty();
                        assertThat(confirmation.sessionAlias()).isEmpty();
                    });
        }
    }
}
