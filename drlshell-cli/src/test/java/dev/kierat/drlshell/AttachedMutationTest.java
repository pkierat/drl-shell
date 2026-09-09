package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * The post-M19 whole-tree review's own finding {@code Y1}: {@code /insert}, {@code /delete
 * <pattern>}, {@code /delete --all} and {@code /update <pattern>} all reached {@code
 * Shell.ruleBase()} against a session that has none, so every one of them answered {@code
 * Outcome.InternalError} - the shell reporting its own bug to the author - on any attachment.
 *
 * <p>The repair degrades them the way {@code /facts <pattern>} already degrades ({@code US-43}'s
 * third state, {@code ReducedPatternFilter}): the pattern is matched here, over {@link
 * Engine#facts}'s own enumeration, and the answer says so. {@code /insert} is not reduced at all -
 * it stops constructing the value locally and lets {@link Engine#insert} do it, which is what the
 * SPI's own contract already said ("construction against session classes is this engine's own
 * business, never something a caller above this boundary performs itself").
 */
class AttachedMutationTest {

    /**
     * A fake engine that genuinely holds facts and mutates them - enough to tell "the command
     * ran" from "the command threw", which a read-only double cannot. Construction is this
     * engine's own business, exactly as {@link Engine#insert}'s contract says, so it parses the
     * author's value text itself and refuses what it cannot parse.
     */
    private static final class FactStore implements Engine {
        private static final Pattern VALUE =
                Pattern.compile("^([A-Za-z_]\\w*)\\s*\\(\\s*name\\s*=\\s*\"([^\"]*)\"\\s*\\)$");

        private final Map<Integer, FactSnapshot> facts = new LinkedHashMap<>();
        private int nextId = 1;

        int insertDirectly(String typeName, String name) {
            int id = nextId++;
            facts.put(id, snapshot(id, typeName, name));
            return id;
        }

        private static FactSnapshot snapshot(int id, String typeName, String name) {
            return new FactSnapshot(new FactRef(id, 0), typeName,
                    List.of(new FactSnapshot.Field("name", "String", "\"" + name + "\"")));
        }

        private static FactSnapshot construct(int id, String expression) {
            Matcher matched = VALUE.matcher(expression.strip());
            if (!matched.matches()) {
                throw new EngineRefusedException("'" + expression.strip() + "' is not a value this engine "
                        + "can construct - expected Type(name = \"…\")");
            }
            return snapshot(id, matched.group(1), matched.group(2));
        }

        List<Integer> liveIds() {
            return List.copyOf(facts.keySet());
        }

        @Override public boolean supports(Primitive primitive) {
            return primitive == Primitive.FACT || primitive == Primitive.FACTS
                    || primitive == Primitive.TYPES || primitive == Primitive.DELETE
                    || primitive == Primitive.UPDATE || primitive == Primitive.INSERT;
        }

        @Override public OptionalLong engineGeneration() {
            return OptionalLong.of(0);
        }

        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            return Optional.ofNullable(facts.get(ref.id()));
        }

        @Override public List<FactSnapshot> facts(String typeName) {
            List<FactSnapshot> matching = new ArrayList<>();
            for (FactSnapshot snapshot : facts.values()) {
                if (typeName == null || snapshot.typeName().equals(typeName)) {
                    matching.add(snapshot);
                }
            }
            return matching;
        }

        @Override public boolean delete(FactRef ref) {
            return facts.remove(ref.id()) != null;
        }

        @Override public Optional<FactSnapshot> insert(String expression) {
            int id = nextId++;
            FactSnapshot constructed = construct(id, expression);
            facts.put(id, constructed);
            return Optional.of(constructed);
        }

        @Override public Optional<FactSnapshot> update(FactRef ref, String expression) {
            if (!facts.containsKey(ref.id())) {
                throw new EngineRefusedException("the handle $" + ref.id() + " is unknown or has been retracted");
            }
            FactSnapshot constructed = construct(ref.id(), expression);
            facts.put(ref.id(), constructed);
            return Optional.of(constructed);
        }
    }

    /** A shell holding one attachment, addressed as {@code api}, pre-loaded with {@code names}. */
    private record Attached(SessionRouter router, FactStore engine) implements AutoCloseable {
        @Override public void close() {
            router.close();
        }

        Outcome run(String line) {
            return router.execute(line).orElseThrow();
        }
    }

    private static Attached attachedWith(String... names) {
        FactStore engine = new FactStore();
        for (String name : names) {
            engine.insertDirectly("Person", name);
        }
        SessionRouter router = new SessionRouter(new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES));
        router.registry().context().registerConnector(FakeConnector.attaching("fake", engine));
        router.execute("/connect host:1 --mode read-write --alias api");
        // /connect mints a session without switching to it (US-55), so every line below would
        // otherwise be answered by the local session #1 this shell started with.
        router.execute("/session api");
        // The policy's own question is not what this class is about - US-56 already proves it.
        router.execute("/set ask none");
        return new Attached(router, engine);
    }

    @Test
    @DisplayName("Y1: /delete <pattern> matches here rather than in the engine, retracts what "
            + "matched, and says the match was this shell's")
    void deleteByPatternDegradesInsteadOfCrashing() {
        try (Attached attached = attachedWith("Ann", "Bo")) {
            Outcome result = attached.run("/delete Person(name == \"Ann\")");

            assertThat(result).isInstanceOfSatisfying(Outcome.Retracted.class,
                    retracted -> assertThat(retracted.reducedNote()).isPresent());
            assertThat(attached.engine().liveIds()).containsExactly(2);
        }
    }

    @Test
    @DisplayName("Y1: a pattern matching more than one fact without --all is refused, and "
            + "nothing is retracted - the local path's own rule, kept")
    void ambiguousPatternIsRefusedAndRetractsNothing() {
        try (Attached attached = attachedWith("Ann", "Ann")) {
            Outcome result = attached.run("/delete Person(name == \"Ann\")");

            assertThat(result).isNotInstanceOf(Outcome.Retracted.class);
            assertThat(attached.engine().liveIds()).containsExactly(1, 2);
        }
    }

    @Test
    @DisplayName("Y1: /delete --all <pattern> retracts every match and leaves the rest")
    void deleteAllByPatternDegrades() {
        try (Attached attached = attachedWith("Ann", "Ann", "Bo")) {
            Outcome result = attached.run("/delete --all Person(name == \"Ann\")");

            assertThat(result).isInstanceOfSatisfying(Outcome.AllRetracted.class, all -> {
                assertThat(all.count()).isEqualTo(2);
                assertThat(all.reducedNote()).isPresent();
            });
            assertThat(attached.engine().liveIds()).containsExactly(3);
        }
    }

    @Test
    @DisplayName("Y1: bare /delete --all retracts every fact the engine enumerates - no local "
            + "registry, and no note, since nothing was matched here")
    void bareDeleteAllDegrades() {
        try (Attached attached = attachedWith("Ann", "Bo")) {
            Outcome result = attached.run("/delete --all");

            assertThat(result).isInstanceOfSatisfying(Outcome.AllRetracted.class, all -> {
                assertThat(all.count()).isEqualTo(2);
                assertThat(all.reducedNote()).isEmpty();
            });
            assertThat(attached.engine().liveIds()).isEmpty();
        }
    }

    @Test
    @DisplayName("Y1: /update <pattern> <value> replaces the one match, and says the match "
            + "was this shell's")
    void updateByPatternDegrades() {
        try (Attached attached = attachedWith("Ann", "Bo")) {
            Outcome result = attached.run("/update Person(name == \"Ann\") Person(name = \"Cy\")");

            assertThat(result).isInstanceOfSatisfying(Outcome.FactReplaced.class,
                    replaced -> assertThat(replaced.reducedNote()).isPresent());
            assertThat(attached.engine().fact(new FactRef(1, 0)).orElseThrow().fields().getFirst().renderedValue())
                    .isEqualTo("\"Cy\"");
        }
    }

    @Test
    @DisplayName("Y1: /update --all <pattern> <value> replaces every match")
    void updateAllByPatternDegrades() {
        try (Attached attached = attachedWith("Ann", "Ann", "Bo")) {
            Outcome result = attached.run("/update --all Person(name == \"Ann\") Person(name = \"Cy\")");

            assertThat(result).isInstanceOfSatisfying(Outcome.FactReplacedMany.class, many -> {
                assertThat(many.replaced()).hasSize(2);
                assertThat(many.reducedNote()).isPresent();
            });
            assertThat(attached.engine().facts("Person").stream()
                    .map(snapshot -> snapshot.fields().getFirst().renderedValue()))
                    .containsExactly("\"Cy\"", "\"Cy\"", "\"Bo\"");
        }
    }

    @Test
    @DisplayName("Y1: a pattern this shell cannot filter is reported as such, and changes "
            + "nothing (P-6)")
    void anUnfilterablePatternChangesNothing() {
        try (Attached attached = attachedWith("Ann")) {
            Outcome result = attached.run("/delete Person(name == \"Ann\") and Order()");

            assertThat(result).isInstanceOf(Outcome.Rejected.class);
            assertThat(attached.engine().liveIds()).containsExactly(1);
        }
    }

    @Test
    @DisplayName("Y1: /insert constructs through the engine, never through a local FactCodec - "
            + "the SPI's own contract, and the only thing an attachment can honour")
    void insertGoesThroughTheEngine() {
        try (Attached attached = attachedWith("Ann")) {
            Outcome result = attached.run("/insert Person(name = \"Bo\")");

            assertThat(result).isInstanceOf(Outcome.Inserted.class);
            assertThat(attached.engine().facts("Person")).hasSize(2);
        }
    }

    @Test
    @DisplayName("Y1: a value the engine refuses is reported as a refusal, never as an "
            + "internal error, and nothing is inserted")
    void aRefusedInsertIsReportedAsARefusal() {
        try (Attached attached = attachedWith()) {
            Outcome result = attached.run("/insert not a value at all");

            assertThat(result).isInstanceOf(Outcome.Rejected.class);
            assertThat(attached.engine().liveIds()).isEmpty();
        }
    }

    @Test
    @DisplayName("Y1: a multi-value insert this session cannot pre-validate says so when a "
            + "later value is refused - the values already inserted are named, not silently kept")
    void aPartiallyRefusedMultiValueInsertNamesWhatSurvived() {
        try (Attached attached = attachedWith()) {
            Outcome result = attached.run("/insert Person(name = \"Ann\"); rubbish");

            assertThat(result).isInstanceOfSatisfying(Outcome.Rejected.class, rejected ->
                    assertThat(rejected.diagnostics().getFirst().message()).contains("$1"));
            assertThat(attached.engine().liveIds()).containsExactly(1);
        }
    }
}
