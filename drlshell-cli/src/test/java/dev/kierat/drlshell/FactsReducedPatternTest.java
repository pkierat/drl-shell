package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.TypeDescriptor;
import dev.kierat.drlshell.spi.Engine;

/**
 * {@code T-5} of {@code docs/tasks/M18/us-42-us-43.adoc}, {@code US-43}'s second scenario: with
 * no local rule base, {@code /facts <pattern>} degrades to filtering the shell's own way over
 * {@link Engine#facts}, and says so. Driven through {@code Shell}'s own attached-session
 * constructor (D-attached, T-7), which is what gives {@link Shell#hasLocalContent()} a genuine
 * {@code false} to answer here.
 */
class FactsReducedPatternTest {

    private static final class FakeEngine implements Engine {
        @Override public boolean supports(Primitive primitive) {
            return primitive == Primitive.TYPES || primitive == Primitive.FACTS || primitive == Primitive.FACT;
        }
        @Override public java.util.List<TypeDescriptor> types() {
            return List.of(new TypeDescriptor("Person", List.of()));
        }
        @Override public List<FactSnapshot> facts(@Nullable String typeName) {
            if (!"Person".equals(typeName)) {
                return List.of();
            }
            return List.of(
                    snapshot(1, "Ann", 30),
                    snapshot(2, "Bob", 12));
        }
        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            return facts(null).stream().findFirst();
        }
        private static FactSnapshot snapshot(int id, String name, int age) {
            return new FactSnapshot(new FactRef(id, 0), "Person", List.of(
                    new FactSnapshot.Field("name", "String", "\"" + name + "\""),
                    new FactSnapshot.Field("age", "int", String.valueOf(age))));
        }
    }

    @Test
    void withNoLocalContentThePatternIsFilteredByTheShellAndSaysSo() {
        Shell shell = new Shell(new ShellContext(), new FakeEngine());
        try {
            Outcome result = shell.execute("/facts Person(age > 18)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class, listed -> {
                assertThat(listed.rows()).extracting(Outcome.FactRow::handleId).containsExactly(1);
                assertThat(listed.reducedNote()).isPresent();
            });
        } finally {
            shell.close();
        }
    }

    @Test
    void theCommandIsNotRefusedItStillAnswers() {
        Shell shell = new Shell(new ShellContext(), new FakeEngine());
        try {
            Outcome.CommandDetailed detailed = (Outcome.CommandDetailed) shell.execute("/help facts").orElseThrow();

            assertThat(detailed.availability()).isEqualTo(Outcome.CommandAvailabilityMark.REDUCED);
        } finally {
            shell.close();
        }
    }

    @Test
    void withLocalContentThereIsNoReducedNote() {
        Shell shell = new Shell();
        try {
            shell.execute("declare Person\n    name : String\n    age : int\nend");
            shell.execute("/insert Person(name = \"Ann\", age = 30)");

            Outcome result = shell.execute("/facts Person(age > 18)").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.FactsListed.class,
                    listed -> assertThat(listed.reducedNote()).isEmpty());
        } finally {
            shell.close();
        }
    }
}
