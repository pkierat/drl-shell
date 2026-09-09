package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.command.CommandAvailability;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.FireReport;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code US-57}: every command that declares one of the engine's write primitives asks before it
 * changes an engine this shell does not own - not only the three {@code US-56} happened to name.
 * The last test here is the one that matters most: it enumerates the registry rather than a list
 * of command names, so a mutating command added later cannot quietly escape the policy.
 */
class WriteConfirmationTest {

    private static final class WritableEngine implements Engine {
        private final Map<Integer, FactSnapshot> facts = new LinkedHashMap<>();
        private final Map<String, String> globals = new LinkedHashMap<>();
        private int nextId = 1;
        private int fires;

        WritableEngine() {
            globals.put("tax", "null");
        }

        int fires() {
            return fires;
        }

        Map<String, String> globalValues() {
            return globals;
        }

        @Override public boolean supports(Primitive primitive) {
            return true;
        }

        @Override public OptionalLong engineGeneration() {
            return OptionalLong.of(0);
        }

        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            return Optional.ofNullable(facts.get(ref.id()));
        }

        @Override public List<FactSnapshot> facts(String typeName) {
            return List.copyOf(facts.values());
        }

        @Override public List<GlobalDescriptor> globals() {
            return globals.entrySet().stream()
                    .map(entry -> new GlobalDescriptor(entry.getKey(), "String", entry.getValue()))
                    .toList();
        }

        @Override public Optional<FactSnapshot> insert(String expression) {
            int id = nextId++;
            FactSnapshot snapshot = new FactSnapshot(new FactRef(id, 0), "Person",
                    List.of(new FactSnapshot.Field("name", "String", "\"Ann\"")));
            facts.put(id, snapshot);
            return Optional.of(snapshot);
        }

        @Override public Optional<FactSnapshot> update(FactRef ref, String expression) {
            return Optional.ofNullable(facts.get(ref.id()));
        }

        @Override public boolean delete(FactRef ref) {
            return facts.remove(ref.id()) != null;
        }

        @Override public Optional<FireReport> fire(int bound) {
            fires++;
            return Optional.of(new FireReport.Completed(0, List.of(), false, ""));
        }

        @Override public Optional<FireReport> fireAgendaGroup(String group) {
            fires++;
            return Optional.of(new FireReport.Completed(0, List.of(), false, ""));
        }

        @Override public Optional<String> setGlobal(String name, String expression) {
            globals.put(name, expression);
            return Optional.of(expression);
        }
    }

    private record Attached(SessionRouter router, WritableEngine engine) implements AutoCloseable {
        @Override public void close() {
            router.close();
        }

        Outcome run(String line) {
            return router.execute(line).orElseThrow();
        }
    }

    private static Attached attached() {
        WritableEngine engine = new WritableEngine();
        SessionRouter router = new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES));
        router.registry().context().registerConnector(FakeConnector.attaching("fake", engine));
        router.execute("/connect host:1 --mode read-write --alias api");
        router.execute("/session api");
        return new Attached(router, engine);
    }

    @Test
    @DisplayName("US-57: inserting into an attached session asks first, and the question names "
            + "the value about to be inserted")
    void insertAsksFirst() {
        try (Attached attached = attached()) {
            Outcome result = attached.run("/insert Person(name = \"Ann\")");

            assertThat(result).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class, confirmation -> {
                assertThat(confirmation.action()).contains("Person(name = \"Ann\")");
                assertThat(confirmation.attached()).isTrue();
            });
            assertThat(attached.engine().facts(null)).as("nothing until I answer").isEmpty();
        }
    }

    @Test
    @DisplayName("US-57: answering yes inserts exactly what the question named")
    void answeringYesInserts() {
        try (Attached attached = attached()) {
            attached.run("/insert Person(name = \"Ann\")");

            Outcome result = attached.run("yes");

            assertThat(result).isInstanceOf(Outcome.Inserted.class);
            assertThat(attached.engine().facts(null)).hasSize(1);
        }
    }

    @Test
    @DisplayName("US-57: firing an attached session asks first, and nothing fires until I answer")
    void fireAsksFirst() {
        try (Attached attached = attached()) {
            Outcome result = attached.run("/fire");

            assertThat(result).isInstanceOf(Outcome.ConfirmationRequired.class);
            assertThat(attached.engine().fires()).isZero();

            attached.run("yes");
            assertThat(attached.engine().fires()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("US-57: /fire --agenda-group asks too - the bounded and grouped forms are the "
            + "same write")
    void fireAgendaGroupAsksFirst() {
        try (Attached attached = attached()) {
            Outcome result = attached.run("/fire --agenda-group audit");

            assertThat(result).isInstanceOf(Outcome.ConfirmationRequired.class);
            assertThat(attached.engine().fires()).isZero();
        }
    }

    @Test
    @DisplayName("US-57: assigning a global on an attached session asks first, naming the "
            + "global and the value")
    void globalAsksFirst() {
        try (Attached attached = attached()) {
            Outcome result = attached.run("/global tax = 0.2");

            assertThat(result).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                    confirmation -> assertThat(confirmation.action()).contains("tax").contains("0.2"));
            assertThat(attached.engine().globalValues()).containsEntry("tax", "null");
        }
    }

    @Test
    @DisplayName("US-57: --force runs a write without a question, exactly as /delete's does")
    void forceSkipsTheQuestion() {
        try (Attached attached = attached()) {
            Outcome result = attached.run("/insert --force Person(name = \"Ann\")");

            assertThat(result).isInstanceOf(Outcome.Inserted.class);
            assertThat(attached.engine().facts(null)).hasSize(1);
        }
    }

    @Test
    @DisplayName("US-57: --ask=none runs every write without a question")
    void askNoneSkipsTheQuestion() {
        try (Attached attached = attached()) {
            attached.run("/set ask none");

            assertThat(attached.run("/insert Person(name = \"Ann\")")).isInstanceOf(Outcome.Inserted.class);
            assertThat(attached.run("/fire")).isInstanceOf(Outcome.RulesFired.class);
            assertThat(attached.run("/global tax = 0.2")).isInstanceOf(Outcome.GlobalAssigned.class);
        }
    }

    @Test
    @DisplayName("US-57: a read against an attached session never asks")
    void readsNeverAsk() {
        try (Attached attached = attached()) {
            assertThat(attached.run("/facts")).isNotInstanceOf(Outcome.ConfirmationRequired.class);
            assertThat(attached.run("/globals")).isNotInstanceOf(Outcome.ConfirmationRequired.class);
            assertThat(attached.run("/agenda")).isNotInstanceOf(Outcome.ConfirmationRequired.class);
        }
    }

    @Test
    @DisplayName("US-57: a local session is unchanged under the default policy - inserting, "
            + "firing and assigning all happen immediately, exactly as before this story")
    void aLocalSessionNeverAsksUnderTheDefaultPolicy() {
        try (SessionRouter router = new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES))) {
            router.execute("declare Person\n    name : String\nend");

            Outcome inserted = router.execute("/insert Person(name = \"Ann\")").orElseThrow();
            Outcome fired = router.execute("/fire").orElseThrow();

            assertThat(inserted).isInstanceOf(Outcome.Inserted.class);
            assertThat(fired).isInstanceOf(Outcome.RulesFired.class);
        }
    }

    @Test
    @DisplayName("US-57: the gate is the primitive, not the command name - every registered "
            + "command declaring a write primitive asks on an attached session under --ask=all, "
            + "and this test enumerates the registry so a new one cannot escape the policy")
    void everyCommandDeclaringAWritePrimitiveAsks() {
        // One representative invocation per mutating command. A command added to the registry
        // with a write primitive and no line here fails this test by name, which is the point:
        // the reminder is automatic, not a list somebody has to remember to update.
        Map<String, String> invocations = new LinkedHashMap<>();
        invocations.put("insert", "/insert Person(name = \"Ann\")");
        invocations.put("update", "/update $1 Person(name = \"Bo\")");
        invocations.put("delete", "/delete $1");
        invocations.put("fire", "/fire");
        invocations.put("global", "/global tax = 0.2");

        Set<String> mutating = new LinkedHashSet<>();
        List<String> unasked = new ArrayList<>();
        try (Attached attached = attached()) {
            attached.run("/set ask all");
            attached.run("/insert --force Person(name = \"Ann\")");
            for (ShellCommand command : attached.router().registry().currentShell().commandRegistry().all()) {
                Set<Primitive> writes = new LinkedHashSet<>(command.requires());
                writes.retainAll(CommandAvailability.WRITE_PRIMITIVES);
                if (writes.isEmpty()) {
                    continue;
                }
                mutating.add(command.name());
                String line = invocations.get(command.name());
                assertThat(line).as("no representative invocation for /%s - add one", command.name()).isNotNull();
                if (!(attached.run(line) instanceof Outcome.ConfirmationRequired)) {
                    unasked.add(command.name());
                } else {
                    attached.run("no");
                }
            }
        }

        assertThat(mutating).as("the registry's own mutating commands").isEqualTo(invocations.keySet());
        assertThat(unasked).as("mutating commands that did not ask").isEmpty();
    }
}
