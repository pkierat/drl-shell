package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code US-56}'s {@code T-5}: {@code /update} routes its mutation through {@code
 * ConfirmationGate} exactly as {@code /delete} does - an attached session asks under the default
 * policy, a local one does not, {@code --force} skips the question, and answering "no" leaves the
 * session exactly as it was ({@code P-6}).
 */
class UpdateConfirmationTest {

    /** A minimal, mutable, in-memory attached engine supporting FACT/UPDATE. */
    private static final class MutableEngine implements Engine {
        private final Map<Integer, FactSnapshot> facts = new LinkedHashMap<>();
        private int nextId = 1;

        int insertPerson(String name, int age) {
            int id = nextId++;
            facts.put(id, new FactSnapshot(new FactRef(id, 0), "Person", List.of(
                    new FactSnapshot.Field("name", "String", "\"" + name + "\""),
                    new FactSnapshot.Field("age", "int", String.valueOf(age)))));
            return id;
        }

        String nameOf(int id) {
            return facts.get(id).fields().get(0).renderedValue();
        }

        @Override public boolean supports(Primitive primitive) {
            return primitive == Primitive.FACT || primitive == Primitive.UPDATE;
        }

        @Override public OptionalLong engineGeneration() {
            return OptionalLong.of(0);
        }

        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            return Optional.ofNullable(facts.get(ref.id()));
        }

        @Override public Optional<FactSnapshot> update(FactRef ref, String expression) {
            if (!facts.containsKey(ref.id())) {
                return Optional.empty();
            }
            FactSnapshot updated = new FactSnapshot(ref, "Person", List.of(
                    new FactSnapshot.Field("name", "String", "\"Zed\""),
                    new FactSnapshot.Field("age", "int", "99")));
            facts.put(ref.id(), updated);
            return Optional.of(updated);
        }
    }

    private static Shell attachedShell(MutableEngine engine) {
        return new Shell(new ShellContext(), engine);
    }

    @Test
    void anAttachedSessionAsksUnderTheDefaultPolicy() {
        MutableEngine engine = new MutableEngine();
        int id = engine.insertPerson("Ann", 30);
        try (Shell shell = attachedShell(engine)) {
            Outcome outcome = shell.execute("/update $" + id + " Person(name = \"Zed\", age = 99)").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.ConfirmationRequired.class);
            assertThat(engine.nameOf(id)).as("nothing has changed until answered").isEqualTo("\"Ann\"");
        }
    }

    @Test
    void answeringYesCompletesTheUpdate() {
        MutableEngine engine = new MutableEngine();
        int id = engine.insertPerson("Ann", 30);
        try (Shell shell = attachedShell(engine)) {
            shell.execute("/update $" + id + " Person(name = \"Zed\", age = 99)");

            Outcome outcome = shell.execute("yes").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.FactReplaced.class);
            assertThat(engine.nameOf(id)).isEqualTo("\"Zed\"");
        }
    }

    @Test
    void answeringNoLeavesTheSessionExactlyAsItWas() {
        MutableEngine engine = new MutableEngine();
        int id = engine.insertPerson("Ann", 30);
        try (Shell shell = attachedShell(engine)) {
            shell.execute("/update $" + id + " Person(name = \"Zed\", age = 99)");

            Outcome outcome = shell.execute("no").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.NoOp.class);
            assertThat(engine.nameOf(id)).as("P-6: a refused confirmation leaves the session untouched")
                    .isEqualTo("\"Ann\"");
        }
    }

    @Test
    void forceAnswersYesWithoutAsking() {
        MutableEngine engine = new MutableEngine();
        int id = engine.insertPerson("Ann", 30);
        try (Shell shell = attachedShell(engine)) {
            Outcome outcome = shell.execute("/update --force $" + id + " Person(name = \"Zed\", age = 99)")
                    .orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.FactReplaced.class);
            assertThat(engine.nameOf(id)).isEqualTo("\"Zed\"");
        }
    }

    @Test
    void aLocalSessionDoesNotAskUnderTheDefaultPolicy() {
        try (Shell shell = new Shell()) {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            // --force on the setup insert: US-57 made /insert answer to the same standing
            // policy, and what this test is about is the question the command under test asks.
            shell.execute("/insert --force Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/update $1 Person(name = \"Zed\", age = 99)").orElseThrow();

            assertThat(outcome)
                    .as("M17 survival: a shell holding one local session behaves byte for byte as 1.1.0 does")
                    .isInstanceOf(Outcome.FactReplaced.class);
        }
    }

    @Test
    void askEqualsAllAsksEvenOnALocalSession() {
        try (Shell shell = new Shell()) {
            shell.changeSetting("ask", "all");
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            // --force on the setup insert: US-57 made /insert answer to the same standing
            // policy, and what this test is about is the question the command under test asks.
            shell.execute("/insert --force Person(name = \"Ann\", age = 30)");

            Outcome outcome = shell.execute("/update $1 Person(name = \"Zed\", age = 99)").orElseThrow();

            assertThat(outcome).isInstanceOf(Outcome.ConfirmationRequired.class);
        }
    }
}
