package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
import dev.kierat.drlshell.spi.ReadBudget;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@code /facts --max-facts <n>}: the budget is raised for the one command that names it, as the
 * ambient {@link ReadBudget} a transport reads, and is gone again for the next command. Driven
 * against an attached session whose engine records the budget in effect at each read.
 */
class FactsMaxFactsTest {

    private static final class RecordingEngine implements Engine {
        final List<String> budgetsSeen = new ArrayList<>();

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
            budgetsSeen.add(ReadBudget.current().isPresent() ? String.valueOf(ReadBudget.current().getAsInt()) : "none");
            return List.of(new FactSnapshot(new FactRef(1, 0), "Person", List.of()));
        }

        @Override
        public LimitedFacts facts(@Nullable String typeName, int limit) {
            budgetsSeen.add("limited, budget " + (ReadBudget.current().isPresent() ? "set" : "none"));
            return new LimitedFacts(List.of(), 0);
        }

        @Override
        public Optional<FactSnapshot> fact(FactRef ref) {
            return Optional.empty();
        }
    }

    private final RecordingEngine engine = new RecordingEngine();
    private final Shell attached = new Shell(new ShellContext(), engine);

    @AfterEach
    void close() {
        attached.close();
        ReadBudget.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/facts --max-facts 5000", "/facts Person --max-facts 5000", "/facts --max-facts 5000 Person"})
    void theRaisedBudgetIsInEffectForTheListingThatNamesIt(String line) {
        Outcome result = attached.execute(line).orElseThrow();

        assertThat(result).isInstanceOf(Outcome.FactsListed.class);
        assertThat(engine.budgetsSeen).containsExactly("5000");
    }

    @Test
    void theRaiseLastsForOneCommand() {
        attached.execute("/facts --max-facts 5000").orElseThrow();
        attached.execute("/facts").orElseThrow();

        assertThat(engine.budgetsSeen).containsExactly("5000", "none");
        assertThat(ReadBudget.current()).isEmpty();
    }

    @Test
    void aLimitWinsOverARaisedBudget() {
        attached.execute("/facts --limit 3 --max-facts 5000").orElseThrow();

        assertThat(engine.budgetsSeen).containsExactly("limited, budget none");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/facts --max-facts 0", "/facts --max-facts -1", "/facts --max-facts lots",
            "/facts --max-facts"})
    void aBudgetThatIsNotAPositiveCountIsRefusedAndNothingIsRead(String line) {
        Outcome result = attached.execute(line).orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class, refused -> assertThat(refused.explanation())
                .contains("--max-facts").contains("a positive whole number of facts"));
        assertThat(engine.budgetsSeen).isEmpty();
    }
}
