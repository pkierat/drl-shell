package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.LimitedFacts;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@code /facts <Type>} for a type the rule base does not declare: working memory can still hold
 * facts of it, so the listing decides whether the type is unknown, and that listing is the only
 * read. On an attached session every read is a pause of the service, so a second one is a cost the
 * author pays for nothing. Driven against an attached session whose engine counts its reads.
 */
class FactsUndeclaredTypeTest {

    private static final class CountingEngine implements Engine {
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
            reads.add("all of " + typeName);
            return live(typeName);
        }

        @Override
        public LimitedFacts facts(@Nullable String typeName, int limit) {
            reads.add(limit + " of " + typeName);
            List<FactSnapshot> live = live(typeName);
            return new LimitedFacts(live.subList(0, Math.min(limit, live.size())), live.size());
        }

        @Override
        public Optional<FactSnapshot> fact(FactRef ref) {
            return Optional.empty();
        }

        private static List<FactSnapshot> live(@Nullable String typeName) {
            return "String".equals(typeName)
                    ? List.of(new FactSnapshot(new FactRef(1, 0), "String", List.of()),
                            new FactSnapshot(new FactRef(2, 0), "String", List.of()))
                    : List.of();
        }
    }

    private final CountingEngine engine = new CountingEngine();
    private final Shell attached = new Shell(new ShellContext(), engine);

    @AfterEach
    void close() {
        attached.close();
    }

    @Test
    void aLiveUndeclaredTypeIsListedInOneRead() {
        Outcome result = attached.execute("/facts String").orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).hasSize(2));
        assertThat(engine.reads).containsExactly("all of String");
    }

    @Test
    void aLimitedListingOfALiveUndeclaredTypeIsOneRead() {
        Outcome result = attached.execute("/facts --limit 1 String").orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class, listed -> {
            assertThat(listed.rows()).hasSize(1);
            assertThat(listed.notListed()).isEqualTo(1);
        });
        assertThat(engine.reads).containsExactly("1 of String");
    }

    @Test
    void anUndeclaredTypeWithNoLiveFactsIsUnknownAfterOneRead() {
        Outcome result = attached.execute("/facts Ghost").orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                refused -> assertThat(refused.explanation()).isEqualTo("unknown type 'Ghost'"));
        assertThat(engine.reads).containsExactly("all of Ghost");
    }

    @Test
    void aDeclaredTypeWithNoLiveFactsIsAnEmptyListing() {
        Outcome result = attached.execute("/facts Person").orElseThrow();

        assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).isEmpty());
        assertThat(engine.reads).containsExactly("all of Person");
    }
}
