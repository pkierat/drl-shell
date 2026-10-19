package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.LimitedFacts;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@code /facts --limit <n>}: the limit is handed to the engine's own read rather than applied to
 * what an unlimited read returned, and a limit that is not a positive count is refused before
 * anything is read. Driven against an attached session whose engine records every read it is
 * asked for.
 */
class FactsLimitTest {

    /** Five live {@code Person} facts; records each read as {@code facts(type)} or {@code facts(type, limit)}. */
    private static final class RecordingEngine implements Engine {
        final List<String> reads = new ArrayList<>();

        @Override
        public boolean supports(Primitive primitive) {
            return primitive == Primitive.TYPES || primitive == Primitive.FACTS || primitive == Primitive.FACT;
        }

        @Override
        public List<TypeDescriptor> types() {
            return List.of(new TypeDescriptor("Person", List.of()));
        }

        @Override
        public List<FactSnapshot> facts(@Nullable String typeName) {
            reads.add("facts(" + typeName + ")");
            return persons(5);
        }

        @Override
        public LimitedFacts facts(@Nullable String typeName, int limit) {
            reads.add("facts(" + typeName + ", " + limit + ")");
            return new LimitedFacts(persons(Math.min(5, limit)), 5);
        }

        @Override
        public Optional<FactSnapshot> fact(FactRef ref) {
            reads.add("fact(" + ref.id() + ")");
            return Optional.of(persons(1).get(0));
        }

        private static List<FactSnapshot> persons(int count) {
            return IntStream.rangeClosed(1, count)
                    .mapToObj(id -> new FactSnapshot(new FactRef(id, 0), "Person",
                            List.of(new FactSnapshot.Field("age", "int", String.valueOf(id * 10)))))
                    .toList();
        }
    }

    private final RecordingEngine engine = new RecordingEngine();
    private final Shell attached = new Shell(new ShellContext(), engine);

    @AfterEach
    void close() {
        attached.close();
    }

    @Test
    void aLimitIsHandedToTheEnginesOwnRead() {
        Outcome result = attached.execute("/facts --limit 2").orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).hasSize(2));
        assertThat(engine.reads).containsExactly("facts(null, 2)");
    }

    @Test
    void aLimitedListingCarriesHowManyItLeftOut() {
        Outcome result = attached.execute("/facts --limit 2").orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.notListed()).isEqualTo(3));
    }

    @Test
    void aListingUnderItsLimitLeavesNothingOut() {
        Outcome result = attached.execute("/facts Person --limit 20").orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class, listed -> {
            assertThat(listed.rows()).hasSize(5);
            assertThat(listed.notListed()).isZero();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"/facts Person --limit 2", "/facts --limit 2 Person"})
    void aLimitNarrowsByTypeInEitherPosition(String line) {
        Outcome result = attached.execute(line).orElseThrow();

        assertThat(result).isInstanceOf(Outcome.FactsListed.class);
        assertThat(engine.reads).containsExactly("facts(Person, 2)");
    }

    @Test
    void anUndeclaredTypeIsCheckedForWithoutAnUnlimitedRead() {
        attached.execute("/facts String --limit 2").orElseThrow();

        assertThat(engine.reads).allMatch(read -> read.endsWith(", 1)") || read.endsWith(", 2)"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/facts --limit 0", "/facts --limit -3", "/facts --limit abc", "/facts --limit 2.5",
            "/facts Person --limit 0", "/facts --limit"})
    void aLimitThatIsNotAPositiveCountIsRefusedAndNothingIsRead(String line) {
        Outcome result = attached.execute(line).orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                refused -> assertThat(refused.explanation()).contains("--limit").contains("positive whole number"));
        assertThat(engine.reads).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/facts $1 --limit 2", "/facts Person(age > 10) --limit 2"})
    void aLimitIsRefusedWhereItCouldNotBoundTheRead(String line) {
        Outcome result = attached.execute(line).orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class, refused -> assertThat(refused.explanation())
                .startsWith("--limit applies to a listing of every fact or of one type"));
        assertThat(engine.reads).isEmpty();
    }

    @Test
    void theSameSpellingWorksOnALocalSession() {
        Shell local = new Shell();
        try {
            local.execute("declare Order\n    total : int\nend");
            for (int i = 0; i < 25; i++) {
                local.execute("/insert Order(total = " + i + ")");
            }

            Outcome result = local.execute("/facts Order --limit 20").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class, listed -> {
                assertThat(listed.rows()).hasSize(20);
                assertThat(listed.notListed()).isEqualTo(5);
            });
        } finally {
            local.close();
        }
    }
}
